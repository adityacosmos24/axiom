package axiom

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import java.io.File
import kotlin.test.*
import kotlinx.serialization.json.*

/** Each route's refusals and limits, against a real PostgreSQL (docker compose up -d db). */
class RouteTest {
    private val data = File(System.getenv("TEST_DATA") ?: "../core/tests/data")

    private fun db() =
        Db(env("TEST_DB_URL", "jdbc:postgresql://localhost:5432/axiom_test"), "axiom", "axiom").also { d ->
            d.use { it.createStatement().execute("drop schema public cascade; create schema public") }
        }

    private fun config(maxRecording: Long = 400_000_000) =
        Config(
            seed = false,
            data = kotlin.io.path.createTempDirectory("axiom").toFile(),
            trackCore = System.getenv("TRACK_CORE") ?: "track-core",
            weatherUrl = "http://127.0.0.1:9/none",
            maxRecording = maxRecording,
        )

    private suspend fun ApplicationTestBuilder.call(
        method: HttpMethod,
        path: String,
        token: String? = null,
        body: Any? = null,
    ): Pair<HttpStatusCode, JsonElement> {
        val r =
            client.request(path) {
                this.method = method
                token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
                when (body) {
                    is JsonObject -> {
                        contentType(ContentType.Application.Json)
                        setBody(body.toString())
                    }
                    is ByteArray -> setBody(body)
                    null -> {}
                }
            }
        val t = r.bodyAsText()
        return r.status to (runCatching { Json.parseToJsonElement(t) }.getOrElse { JsonPrimitive(t) })
    }

    private fun obj(vararg p: Pair<String, String>) = buildJsonObject { p.forEach { (k, v) -> put(k, v) } }

    private suspend fun ApplicationTestBuilder.register(email: String, role: String) =
        call(
                HttpMethod.Post,
                "/api/auth/register",
                body = obj("email" to email, "password" to "password-123", "name" to "N", "role" to role),
            )
            .second
            .jsonObject["token"]!!
            .jsonPrimitive
            .content

    @Test
    fun everyRouteNeedsSignIn() = testApplication {
        application { axiom(config(), db()) }
        val id = "00000000-0000-0000-0000-000000000000"
        for (p in
            listOf(
                "/api/me",
                "/api/tracks",
                "/api/tracks/$id/map",
                "/api/tracks/$id/sessions",
                "/api/sessions",
                "/api/sessions/$id",
                "/api/sessions/$id/live",
                "/api/sessions/$id/replay",
                "/api/sessions/$id/coach",
                "/api/rooms",
            )) assertEquals(HttpStatusCode.Unauthorized, call(HttpMethod.Get, p).first, p)
        assertEquals(HttpStatusCode.Unauthorized, call(HttpMethod.Post, "/api/sessions", body = obj("trackId" to id)).first)
        assertEquals(HttpStatusCode.Unauthorized, call(HttpMethod.Get, "/api/me", "not-a-token").first)
    }

    @Test
    fun wrongCodesMissingThingsAndBigUploadsAreExplained() = testApplication {
        application { axiom(config(maxRecording = 200_000), db()) }
        val owner = register("o@t.test", "owner")
        val rider = register("r@t.test", "rider")
        val stranger = register("s@t.test", "rider")
        val id = "00000000-0000-0000-0000-000000000000"
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Get, "/api/sessions/$id", rider).first)
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Get, "/api/tracks/$id/map", rider).first)
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Get, "/api/sessions/not-a-uuid", rider).first)
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Post, "/api/sessions/join", rider, obj("code" to "ZZZZZZ")).first)
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Post, "/api/rooms/join", rider, obj("code" to "ZZZZZZ")).first)
        assertEquals(
            HttpStatusCode.BadRequest,
            call(
                    HttpMethod.Post,
                    "/api/auth/register",
                    body = obj("email" to "x@t.test", "password" to "short", "name" to "x", "role" to "rider"),
                )
                .first,
        )
        assertEquals(
            HttpStatusCode.BadRequest,
            call(
                    HttpMethod.Post,
                    "/api/auth/register",
                    body = obj("email" to "x@t.test", "password" to "password-123", "name" to "x", "role" to "admin"),
                )
                .first,
        )

        val track =
            call(HttpMethod.Post, "/api/tracks/import?name=T", owner, File(data, "two_laps.json").readBytes())
                .second
                .jsonObject["id"]!!
                .jsonPrimitive
                .content
        val s = call(HttpMethod.Post, "/api/sessions", owner, obj("trackId" to track)).second.jsonObject
        val sid = s["id"]!!.jsonPrimitive.content
        call(HttpMethod.Post, "/api/sessions/join", rider, obj("code" to s["code"]!!.jsonPrimitive.content))
        // uploads: only riders in the session, and not over the limit
        assertEquals(HttpStatusCode.Forbidden, call(HttpMethod.Put, "/api/sessions/$sid/recording", stranger, ByteArray(500)).first)
        val (big, msg) = call(HttpMethod.Put, "/api/sessions/$sid/recording", rider, ByteArray(300_000))
        assertEquals(HttpStatusCode.BadRequest, big)
        assertTrue(msg.jsonObject["error"]!!.jsonPrimitive.content.contains("too big"), "$msg")
        assertEquals(HttpStatusCode.Forbidden, call(HttpMethod.Post, "/api/sessions/$sid/live", stranger, obj("lap" to "1")).first)
        assertEquals(HttpStatusCode.Forbidden, call(HttpMethod.Get, "/api/sessions/$sid/coach", stranger).first)
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Get, "/api/sessions/$sid/replay", rider).first) // nothing processed yet
        // coaching before any laps: plain words, never an error
        val coach = call(HttpMethod.Get, "/api/sessions/$sid/coach", rider).second.jsonObject
        assertEquals("rules", coach["source"]!!.jsonPrimitive.content)
    }

    @Test
    fun repeatedWrongPasswordsLockTheAccountForAWhile() = testApplication {
        var clock = 1_000_000L
        val guard = SignInGuard(limit = 3, window = 60_000) { clock }
        application { axiom(config(), db(), guard) }
        register("g@t.test", "rider")
        repeat(3) {
            assertEquals(
                HttpStatusCode.Unauthorized,
                call(HttpMethod.Post, "/api/auth/login", body = obj("email" to "g@t.test", "password" to "wrong-pass")).first,
            )
        }
        val (locked, msg) = call(HttpMethod.Post, "/api/auth/login", body = obj("email" to "g@t.test", "password" to "password-123"))
        assertEquals(HttpStatusCode.TooManyRequests, locked)
        assertTrue(msg.jsonObject["error"]!!.jsonPrimitive.content.contains("Try again in 1 minute"), "$msg")
        clock += 61_000
        assertEquals(
            HttpStatusCode.OK,
            call(HttpMethod.Post, "/api/auth/login", body = obj("email" to "g@t.test", "password" to "password-123")).first,
        )
    }

    @Test
    fun productionRefusesDeveloperSettings() {
        assertFailsWith<IllegalArgumentException> { Config(production = true, seed = false).checkForProduction() }
        assertFailsWith<IllegalArgumentException> {
            Config(production = true, seed = true, jwtSecret = "x".repeat(40)).checkForProduction()
        }
        Config(production = true, seed = false, jwtSecret = "x".repeat(40)).checkForProduction()
        Config().checkForProduction() // development: anything goes
    }
}
