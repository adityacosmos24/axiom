package axiom

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import java.io.File
import kotlin.test.*
import kotlinx.serialization.json.*

/** The whole server against a real PostgreSQL (docker compose up -d db) and the real engine. */
class FlowTest {
    private val data = File(System.getenv("TEST_DATA") ?: "../core/tests/data")

    private fun db() =
        Db(env("TEST_DB_URL", "jdbc:postgresql://localhost:5432/axiom_test"), "axiom", "axiom").also { d ->
            d.use { it.createStatement().execute("drop schema public cascade; create schema public") }
        }

    private fun config() =
        Config(
            seed = false,
            data = kotlin.io.path.createTempDirectory("axiom").toFile(),
            trackCore = System.getenv("TRACK_CORE") ?: "track-core",
            weatherUrl = "http://127.0.0.1:9/none",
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

    private val JsonElement.o
        get() = jsonObject

    private fun JsonElement.s(k: String) = jsonObject[k]!!.jsonPrimitive.content

    @Test
    fun ownerRunsASessionAndRidersGetResultsAndReplay() = testApplication {
        val db = db()
        application { axiom(config(), db) }
        suspend fun register(email: String, role: String) =
            call(
                    HttpMethod.Post,
                    "/api/auth/register",
                    body = obj("email" to email, "password" to "password-123", "name" to email.substringBefore('@'), "role" to role),
                )
                .also { assertEquals(HttpStatusCode.Created, it.first, "${it.second}") }
                .second
                .s("token")
        val owner = register("owner@t.test", "owner")
        val a = register("a@t.test", "rider")
        val b = register("b@t.test", "rider")
        val stranger = register("c@t.test", "rider")
        assertEquals(
            HttpStatusCode.Conflict,
            call(
                    HttpMethod.Post,
                    "/api/auth/register",
                    body = obj("email" to "a@t.test", "password" to "password-123", "name" to "a", "role" to "rider"),
                )
                .first,
        )
        assertEquals(
            HttpStatusCode.Unauthorized,
            call(HttpMethod.Post, "/api/auth/login", body = obj("email" to "a@t.test", "password" to "wrong-pass")).first,
        )
        assertEquals(
            HttpStatusCode.OK,
            call(HttpMethod.Post, "/api/auth/login", body = obj("email" to "a@t.test", "password" to "password-123")).first,
        )
        assertEquals(HttpStatusCode.Unauthorized, call(HttpMethod.Get, "/api/me").first)

        // track from a file; a broken file is explained
        val (st, track) =
            call(HttpMethod.Post, "/api/tracks/import?name=Test%20Ring&city=Pune", owner, File(data, "two_laps.json").readBytes())
        assertEquals(HttpStatusCode.Created, st, "$track")
        assertTrue(
            call(HttpMethod.Post, "/api/tracks/import?name=x", owner, "nonsense".toByteArray()).second.s("error").contains("No track found")
        )
        val trackId = track.s("id")
        // the imported track, next to the surveyed ones every server has (Aruani Grid)
        assertEquals(1, call(HttpMethod.Get, "/api/tracks", a).second.jsonArray.count { it.jsonObject["name"]?.jsonPrimitive?.content == "Test Ring" })

        // session, joined by code and by email
        val (_, s) = call(HttpMethod.Post, "/api/sessions", owner, obj("trackId" to trackId, "title" to "Heat 1"))
        val sid = s.s("id")
        val code = s.s("code")
        assertEquals("track", s.s("kind"))
        assertEquals("axiom://join/$code", s.s("joinUrl"))
        assertEquals(
            HttpStatusCode.OK,
            call(HttpMethod.Post, "/api/sessions/join", a, obj("code" to "axiom://join/${code.lowercase()}")).first,
        )
        assertEquals(2 - 1, call(HttpMethod.Get, "/api/sessions/$sid", owner).second.o["riders"]!!.jsonArray.size)
        call(HttpMethod.Post, "/api/sessions/$sid/riders", owner, obj("email" to "b@t.test")).also {
            assertEquals(2, it.second.o["riders"]!!.jsonArray.size)
        }
        assertEquals(HttpStatusCode.Forbidden, call(HttpMethod.Get, "/api/sessions/$sid", stranger).first)
        assertEquals(HttpStatusCode.Forbidden, call(HttpMethod.Post, "/api/sessions/$sid/end", a).first)
        call(HttpMethod.Post, "/api/sessions/$sid/start", owner)

        // live timing reaches the owner
        call(
            HttpMethod.Post,
            "/api/sessions/$sid/live",
            a,
            buildJsonObject {
                put("lap", 3)
                put("best", 48.9)
            },
        )
        assertEquals(1, call(HttpMethod.Get, "/api/sessions/$sid/live", owner).second.o.size)

        // recordings are processed by the engine
        for (t in listOf(a, b)) assertEquals(
            HttpStatusCode.Accepted,
            call(HttpMethod.Put, "/api/sessions/$sid/recording", t, File(data, "two_laps.trk").readBytes()).first,
        )
        var riders = JsonArray(emptyList())
        repeat(120) {
            riders = call(HttpMethod.Get, "/api/sessions/$sid", owner).second.o["riders"]!!.jsonArray
            if (riders.all { it.s("status") in setOf("processed", "failed") }) return@repeat
            Thread.sleep(500)
        }
        assertTrue(riders.all { it.s("status") == "processed" }, "$riders")
        assertEquals(1, riders[0].s("position").toInt())
        assertEquals(47.48, riders[0].o["bestLap"]!!.jsonPrimitive.double, 0.2) // lap 2 of the test recording
        // the summary carries the corners of the best lap and the ideal line's worth
        for (r in riders) {
            val sm = r.o["summary"]!!.o
            assertTrue(sm["best_corners"]!!.jsonArray.isNotEmpty(), "$sm")
            assertTrue(sm["ideal"]!!.o["gain"]!!.jsonPrimitive.double >= 0.0, "$sm")
            assertTrue(sm["kerbs"] is JsonArray)
        }

        // the owner ends it; the weather falls back to a clear day when it cannot be reached
        val ended = call(HttpMethod.Post, "/api/sessions/$sid/end", owner).second
        assertEquals("finished", ended.s("status"))
        assertEquals("default", ended.o["weather"]!!.s("source"))
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, "/api/sessions/join", stranger, obj("code" to code)).first)

        val replay = call(HttpMethod.Get, "/api/sessions/$sid/replay", b).second.o
        assertEquals(2, replay["racers"]!!.jsonArray.size)
        assertTrue(replay["track"]!!.o["centre"]!!.jsonArray.size > 500)
        assertTrue(replay["track"]!!.o["corners"]!!.jsonArray.isNotEmpty())
        // the engine's ideal line comes with the track, one offset per centre point
        assertEquals(replay["track"]!!.o["centre"]!!.jsonArray.size, replay["track"]!!.o["ideal"]!!.jsonArray.size)
        assertTrue(replay["racers"]!!.jsonArray.all { it.o["kerbs"] is JsonArray })
        assertTrue(replay["weather"]!!.o["sun"]!!.o.containsKey("elevation"))
        assertEquals(1, call(HttpMethod.Get, "/api/tracks/$trackId/sessions", owner).second.jsonArray.size)
        assertEquals(0, call(HttpMethod.Get, "/api/tracks/$trackId/sessions", stranger).second.jsonArray.size)
        assertEquals(2, call(HttpMethod.Get, "/api/tracks/$trackId/leaderboard", stranger).second.jsonArray.size)

        // friends: a room, a session in it, joined by code
        val room = call(HttpMethod.Post, "/api/rooms", a, obj("name" to "Crew")).second
        call(HttpMethod.Post, "/api/rooms/join", b, obj("code" to room.s("code")))
        assertEquals(2, call(HttpMethod.Get, "/api/rooms/${room.s("id")}", b).second.o["members"]!!.jsonArray.size)
        val fs = call(HttpMethod.Post, "/api/sessions", a, obj("trackId" to trackId, "roomId" to room.s("id"))).second
        assertEquals("friends", fs.s("kind"))
        assertEquals(1, fs.o["riders"]!!.jsonArray.size)
        assertEquals(
            HttpStatusCode.Forbidden,
            call(HttpMethod.Post, "/api/sessions", stranger, obj("trackId" to trackId, "roomId" to room.s("id"))).first,
        )
    }

    @Test
    fun coachingNeverInventsNumbers() {
        val c = Coach(null)
        val laps = buildJsonArray { listOf(50.34, 47.17, 48.01).forEach { t -> add(buildJsonObject { put("time", t) }) } }
        val tips = buildJsonArray {
            add(
                buildJsonObject {
                    put("corner", 2)
                    put("lap", 3)
                    put("loss", 0.84)
                    put("reasons", buildJsonArray { add("braked 6 m earlier") })
                }
            )
        }
        val f = c.facts("Aditya", laps, tips)
        assertTrue(f.any { it == "Best lap: lap 2, 47.17 s" }, "$f")
        val (text, source) = c.words(f)
        assertEquals("rules", source)
        assertTrue(text.contains("47.17") && text.contains("Turn 2"), text)
        assertTrue(Coach.checked(text, f), text)
        assertTrue(Coach.checked("Your best lap was 47.17 s, on lap 2.", f))
        assertFalse(Coach.checked("Your best lap was 47.2 s.", f))
        assertFalse(Coach.checked("Brake 10 m later.", f))
        // with the ideal line: its numbers become facts, and the rules mention it
        val ideal = buildJsonObject {
            put("gain", 1.24)
            put("ideal_time", 45.93)
            put("corners", buildJsonArray { add(buildJsonObject { put("corner", 15); put("gain", 0.44) }) })
        }
        val g = c.facts("Aditya", laps, tips, ideal)
        assertTrue(g.contains("Ideal line: about 1.2 s a lap, a 45.9 s lap is possible") && g.contains("Line at turn 15: 0.44 s"), "$g")
        val t2 = c.rules(g)
        assertTrue(t2.contains("turn 15") && Coach.checked(t2, g), t2)
    }

    @Test
    fun sunAndPasswordsAreSane() {
        val (el, az) = Replay.sun(12.97, 77.59, 1798250000.0) // 2026-12-26 01:53 UTC = 07:23 in Bengaluru: sun low in the south-east
        assertTrue(el in 3.0..20.0, "$el")
        assertTrue(az in 100.0..150.0, "$az")
        val h = Passwords.hash("secret-pass")
        assertTrue(Passwords.check("secret-pass", h))
        assertFalse(Passwords.check("secret-pasS", h))
    }

    @Test
    fun everyRecordingIsKeptWorkedOutAndGivenBack() = testApplication {
        val db = db()
        application { axiom(config(), db) }
        suspend fun register(email: String) =
            call(HttpMethod.Post, "/api/auth/register", body = obj("email" to email, "password" to "password-123", "name" to "r"))
                .second
                .s("token")
        val a = register("rec-a@t.test")
        val b = register("rec-b@t.test")
        assertEquals(HttpStatusCode.Created, call(HttpMethod.Post, "/api/tracks/import?name=Test%20Ring&city=Pune", a, File(data, "two_laps.json").readBytes()).first)
        val trk = File(data, "two_laps.trk").readBytes()
        val name = "2026-01-02_10-00-00_test"
        // uploaded once, with its track by name; again changes nothing
        val (st, up) = call(HttpMethod.Put, "/api/recordings/$name?track=Test%20Ring", a, trk)
        assertEquals(HttpStatusCode.Accepted, st, "$up")
        assertEquals(trk.size.toLong(), up.o["bytes"]!!.jsonPrimitive.long)
        var row: JsonObject = JsonObject(emptyMap())
        repeat(120) {
            row = call(HttpMethod.Get, "/api/recordings/$name", a).second.o
            if (row.s("status") in setOf("processed", "failed")) return@repeat
            Thread.sleep(500)
        }
        assertEquals("processed", row.s("status"), "$row")
        assertEquals(47.48, row["bestLap"]!!.jsonPrimitive.double, 0.2)
        assertEquals("Test Ring", row.s("trackName"))
        assertEquals(HttpStatusCode.Accepted, call(HttpMethod.Put, "/api/recordings/$name?track=Test%20Ring", a, trk).first)
        assertEquals("processed", call(HttpMethod.Get, "/api/recordings/$name", a).second.s("status")) // not worked out again
        // listed; the whole telemetry and the file itself come back
        assertEquals(listOf(name), call(HttpMethod.Get, "/api/recordings", a).second.jsonArray.map { it.s("name") })
        assertTrue(call(HttpMethod.Get, "/api/recordings/$name/report", a).second.o["trace"] != null)
        val back = client.get("/api/recordings/$name/file") { header(HttpHeaders.Authorization, "Bearer $a") }.readRawBytes()
        assertContentEquals(trk, back)
        // only yours; names stay names
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Get, "/api/recordings/$name", b).first)
        assertEquals(0, call(HttpMethod.Get, "/api/recordings", b).second.jsonArray.size)
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Put, "/api/recordings/..%2Fx", a, trk).first)
        assertEquals(HttpStatusCode.Unauthorized, call(HttpMethod.Get, "/api/recordings").first)
        // deleted
        assertEquals(HttpStatusCode.OK, call(HttpMethod.Delete, "/api/recordings/$name", a).first)
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Get, "/api/recordings/$name", a).first)
    }

    @Test
    fun theHostAddsARecordingForADriverWhoCouldNot() = testApplication {
        val db = db()
        application { axiom(config(), db) }
        suspend fun register(email: String) =
            call(HttpMethod.Post, "/api/auth/register", body = obj("email" to email, "password" to "password-123", "name" to email.substringBefore('@')))
                .second
                .s("token")
        val host = register("host@t.test")
        val rider = register("rider@t.test")
        val other = register("other@t.test")
        val riderId = call(HttpMethod.Get, "/api/me", rider).second.s("id")
        val otherId = call(HttpMethod.Get, "/api/me", other).second.s("id")
        val trackId = call(HttpMethod.Post, "/api/tracks/import?name=Test%20Ring&city=Pune", host, File(data, "two_laps.json").readBytes()).second.s("id")
        val sid = call(HttpMethod.Post, "/api/sessions", host, obj("trackId" to trackId, "title" to "Heat")).second.s("id")
        call(HttpMethod.Post, "/api/sessions/$sid/riders", host, obj("email" to "rider@t.test"))
        val trk = File(data, "two_laps.trk").readBytes()
        val name = "2026-01-02_10-00-00_added"
        val path = "/api/sessions/$sid/riders/$riderId/recording?name=$name"
        suspend fun rider() =
            call(HttpMethod.Get, "/api/sessions/$sid", host).second.o["riders"]!!.jsonArray.first { it.s("userId") == riderId }.o
        suspend fun settle(): JsonObject {
            repeat(120) {
                val r = rider()
                if (r.s("status") in setOf("processed", "failed")) return r
                Thread.sleep(500)
            }
            return rider()
        }
        // only the host, only for a driver in the race
        assertEquals(HttpStatusCode.Forbidden, call(HttpMethod.Put, path, rider, trk).first)
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Put, "/api/sessions/$sid/riders/$otherId/recording?name=$name", host, trk).first)
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Put, "/api/sessions/$sid/riders/$riderId/recording?name=..", host, trk).first)
        // a recording from another day is not this race's
        assertEquals(HttpStatusCode.Accepted, call(HttpMethod.Put, path, host, trk).first)
        val wrong = settle()
        assertEquals("failed", wrong.s("status"), "$wrong")
        assertTrue(wrong.s("error").contains("different time"))
        // the race as it was when the recording was made: worked out, the rider's laps, on the rider's account
        val began = call(HttpMethod.Get, "/api/recordings/$name", rider).second.s("startedAt")
        db.exec("update sessions set created_at = ?::timestamptz - interval '5 minutes' where id = ?", began, java.util.UUID.fromString(sid))
        assertEquals(HttpStatusCode.Accepted, call(HttpMethod.Put, path, host, trk).first)
        val done = settle()
        assertEquals("processed", done.s("status"), "$done")
        assertEquals(47.48, done["bestLap"]!!.jsonPrimitive.double, 0.2)
        assertEquals("host", done.s("addedBy"))
        val mine = call(HttpMethod.Get, "/api/recordings", rider).second.jsonArray.single().o
        assertEquals(name, mine.s("name"))
        assertEquals("host", mine.s("addedBy"))
        assertEquals(sid, mine.s("sessionId"))
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Get, "/api/recordings/$name", host).first) // not the host's
        // the rider's own copy makes it theirs; then the host cannot replace it
        assertEquals(HttpStatusCode.Accepted, call(HttpMethod.Put, "/api/recordings/$name?track=Test%20Ring", rider, trk).first)
        assertTrue(call(HttpMethod.Get, "/api/recordings/$name", rider).second.o["addedBy"] is JsonNull)
        assertEquals(HttpStatusCode.Conflict, call(HttpMethod.Put, path, host, trk).first)
    }

    @Test
    fun friendsAreInvitedGetReadyAndRaceTogether() = testApplication {
        val db = db()
        application { axiom(config(), db) }
        suspend fun register(email: String) =
            call(HttpMethod.Post, "/api/auth/register", body = obj("email" to email, "password" to "password-123", "name" to email.substringBefore('@')))
                .second
                .s("token")
        val host = register("ana@t.test")
        val bo = register("bo@t.test")
        val cy = register("cy@t.test")
        val boId = call(HttpMethod.Get, "/api/me", bo).second.s("id")
        val cyId = call(HttpMethod.Get, "/api/me", cy).second.s("id")
        // friends by email, both ways; not yourself, not nobody
        assertEquals(HttpStatusCode.Created, call(HttpMethod.Post, "/api/friends", host, obj("email" to "BO@t.test")).first)
        assertEquals(listOf("ana"), call(HttpMethod.Get, "/api/friends", bo).second.jsonArray.map { it.s("name") })
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, "/api/friends", host, obj("email" to "ana@t.test")).first)
        assertEquals(HttpStatusCode.NotFound, call(HttpMethod.Post, "/api/friends", host, obj("email" to "nobody@t.test")).first)
        // a race: friends invited by name, strangers not
        val trackId = call(HttpMethod.Post, "/api/tracks/import?name=Test%20Ring&city=Pune", host, File(data, "two_laps.json").readBytes()).second.s("id")
        val sid = call(HttpMethod.Post, "/api/sessions", host, obj("trackId" to trackId, "title" to "Friday")).second.s("id")
        assertEquals(
            HttpStatusCode.Forbidden,
            call(HttpMethod.Post, "/api/sessions/$sid/riders", host, buildJsonObject { put("userIds", buildJsonArray { add(cyId) }) }).first,
        )
        call(HttpMethod.Post, "/api/sessions/$sid/riders", host, buildJsonObject { put("userIds", buildJsonArray { add(boId) }) })
        // the invite is on bo's dashboard
        val invite = call(HttpMethod.Get, "/api/sessions", bo).second.jsonArray.single().o
        assertEquals("joined", invite.s("myStatus"))
        assertEquals("ana", invite.s("hostName"))
        assertEquals(0, invite["ready"]!!.jsonPrimitive.int)
        // everyone ready; a stranger cannot be
        call(HttpMethod.Post, "/api/sessions/$sid/ready", host, buildJsonObject { put("ready", true) })
        assertEquals(HttpStatusCode.Forbidden, call(HttpMethod.Post, "/api/sessions/$sid/ready", cy, buildJsonObject { put("ready", true) }).first)
        val r = call(HttpMethod.Post, "/api/sessions/$sid/ready", bo, buildJsonObject { put("ready", true) }).second
        assertEquals(listOf("ready", "ready"), r.o["riders"]!!.jsonArray.map { it.s("status") })
        assertEquals(2, call(HttpMethod.Get, "/api/sessions", host).second.jsonArray.single().o["ready"]!!.jsonPrimitive.int)
        // not ready after all, then ready again
        call(HttpMethod.Post, "/api/sessions/$sid/ready", bo, buildJsonObject { put("ready", false) })
        assertEquals("joined", call(HttpMethod.Get, "/api/sessions", bo).second.jsonArray.single().s("myStatus"))
        call(HttpMethod.Post, "/api/sessions/$sid/ready", bo, buildJsonObject { put("ready", true) })
        // raced together: cy and bo are suggested to each other once cy has raced with bo
        call(HttpMethod.Post, "/api/sessions/$sid/riders", host, obj("email" to "cy@t.test"))
        assertEquals(listOf("bo"), call(HttpMethod.Get, "/api/friends/suggestions", cy).second.jsonArray.filter { it.s("name") == "bo" }.map { it.s("name") })
        assertEquals(HttpStatusCode.Created, call(HttpMethod.Post, "/api/friends", cy, obj("userId" to boId)).first)
        // cy leaves before the start; the host starts and ends
        assertEquals(HttpStatusCode.OK, call(HttpMethod.Delete, "/api/sessions/$sid/riders/$cyId", cy).first)
        assertEquals("live", call(HttpMethod.Post, "/api/sessions/$sid/start", host).second.s("status"))
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Delete, "/api/sessions/$sid/riders/$boId", host).first)
        assertEquals("finished", call(HttpMethod.Post, "/api/sessions/$sid/end", host).second.s("status"))
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, "/api/sessions/$sid/ready", bo, buildJsonObject { put("ready", true) }).first)
        // unfriended both ways
        call(HttpMethod.Delete, "/api/friends/$boId", host)
        assertEquals(0, call(HttpMethod.Get, "/api/friends", bo).second.jsonArray.count { it.s("name") == "ana" })
    }
}
