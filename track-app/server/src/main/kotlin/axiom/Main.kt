package axiom

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.auth.jwt.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.calllogging.*
import io.ktor.server.plugins.cors.routing.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.jvm.javaio.*
import java.io.File
import java.time.Instant
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.serialization.json.*

class Config(
    val dbUrl: String = env("DB_URL", "jdbc:postgresql://localhost:5432/axiom"),
    val dbUser: String = env("DB_USER", "axiom"),
    val dbPassword: String = env("DB_PASSWORD", "axiom"),
    val jwtSecret: String = env("JWT_SECRET", "dev-only-secret-change-me"),
    val data: File = File(env("DATA_DIR", "build/data")),
    val trackCore: String = env("TRACK_CORE", "track-core"),
    val weatherUrl: String = env("WEATHER_URL", "https://api.open-meteo.com/v1/forecast"),
    val seed: Boolean = env("SEED", "true") == "true",
    val port: Int = env("PORT", "8080").toInt(),
    val production: Boolean = env("AXIOM_ENV", "development") == "production",
    val maxRecording: Long = env("MAX_RECORDING_MB", "400").toLong() * 1_000_000,
)

fun env(k: String, d: String) = System.getenv(k)?.takeIf { it.isNotBlank() } ?: d

fun main() {
    val c = Config()
    embeddedServer(Netty, port = c.port, host = "0.0.0.0") { axiom(c) }.start(wait = true)
}

class ApiError(val status: HttpStatusCode, message: String) : Exception(message)

fun bad(m: String): Nothing = throw ApiError(HttpStatusCode.BadRequest, m)

fun notFound(m: String = "Not found."): Nothing = throw ApiError(HttpStatusCode.NotFound, m)

fun forbidden(m: String = "You cannot do that."): Nothing = throw ApiError(HttpStatusCode.Forbidden, m)

suspend fun ApplicationCall.json(v: JsonElement, status: HttpStatusCode = HttpStatusCode.OK) =
    respondText(v.toString(), ContentType.Application.Json, status)

suspend fun ApplicationCall.body(): JsonObject =
    runCatching { Json.parseToJsonElement(receiveText()).jsonObject }.getOrElse { bad("Send a JSON object.") }

fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull

fun JsonObject.need(k: String) = str(k)?.trim()?.takeIf { it.isNotEmpty() } ?: bad("$k is missing.")

fun ApplicationCall.me(): UUID = UUID.fromString(principal<JWTPrincipal>()!!.subject)

fun ApplicationCall.role(): String = principal<JWTPrincipal>()!!.payload.getClaim("role").asString()

fun uuid(s: String?): UUID = runCatching { UUID.fromString(s) }.getOrElse { notFound() }

fun Application.axiom(c: Config, db: Db = Db(c.dbUrl, c.dbUser, c.dbPassword), guard: SignInGuard = SignInGuard()) {
    c.checkForProduction()
    db.migrate()
    c.data.mkdirs()
    val engine = Engine(c.trackCore)
    val engineVersion = Recordings.fingerprint(c.trackCore)
    val weather = Weather(c.weatherUrl)
    val work = Executors.newFixedThreadPool(2)
    val coach = Coach()
    val live = ConcurrentHashMap<UUID, ConcurrentHashMap<UUID, JsonObject>>() // session -> rider -> latest live state
    val algorithm = Algorithm.HMAC256(c.jwtSecret)
    fun token(id: UUID, role: String) =
        JWT.create()
            .withIssuer("axiom")
            .withSubject(id.toString())
            .withClaim("role", role)
            .withExpiresAt(Date(System.currentTimeMillis() + 30L * 86400_000))
            .sign(algorithm)
    fun user(id: Any) = db.one("select id, email, name, role, kart, colour, created_at from users where id = ?", id)
    fun dir(session: UUID) = File(c.data, "sessions/$session").apply { mkdirs() }
    fun trackFile(id: UUID) =
        File(c.data, "tracks/$id.json").also { f ->
            if (!f.exists()) {
                f.parentFile.mkdirs()
                f.writeText(db.one("select map from tracks where id = ?", id)!!["map"].toString())
            }
        }

    install(CallLogging)
    install(CORS) {
        anyHost()
        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
        HttpMethod.DefaultMethods.forEach { allowMethod(it) }
    }
    install(StatusPages) {
        exception<ApiError> { call, e -> call.json(buildJsonObject { put("error", e.message) }, e.status) }
        exception<IllegalArgumentException> { call, e ->
            call.json(buildJsonObject { put("error", e.message ?: "That did not work.") }, HttpStatusCode.BadRequest)
        }
        exception<Throwable> { call, e ->
            call.application.log.error("failed", e)
            call.json(buildJsonObject { put("error", "Something went wrong on the server.") }, HttpStatusCode.InternalServerError)
        }
    }
    install(Authentication) {
        jwt {
            verifier(JWT.require(algorithm).withIssuer("axiom").build())
            validate { cred -> cred.payload.subject?.let { JWTPrincipal(cred.payload) } }
        }
    }

    // --- sessions: who may see and change them ---
    fun session(id: UUID) =
        db.one(
            "select s.*, t.name as track_name, t.lat, t.lon, t.length_m, t.owner_id as track_owner, u.name as host_name from sessions s join tracks t on t.id = s.track_id join users u on u.id = s.host_id where s.id = ?",
            id,
        ) ?: notFound("No such session.")
    fun riders(id: UUID) =
        db.rows(
            "select r.user_id, u.name, r.kart, r.status, r.best_lap, r.laps, r.summary, r.error, r.joined_at, (select a.name from recordings x join users a on a.id = x.added_by where x.session_id = r.session_id and x.user_id = r.user_id limit 1) as added_by from session_riders r join users u on u.id = r.user_id where r.session_id = ? order by r.best_lap nulls last, r.joined_at",
            id,
        )
    fun canSee(s: JsonObject, me: UUID) =
        s.str("hostId") == "$me" ||
            s.str("trackOwner") == "$me" ||
            db.one("select 1 from session_riders where session_id = ? and user_id = ?", uuid(s.str("id")), me) != null ||
            db.one("select 1 from session_watchers where session_id = ? and user_id = ?", uuid(s.str("id")), me) != null ||
            s.str("roomId")?.let { r -> db.one("select 1 from room_members where room_id = ? and user_id = ?", uuid(r), me) } != null
    fun host(s: JsonObject, me: UUID) {
        if (s.str("hostId") != "$me") forbidden("Only the person who started this session can do that.")
    }
    fun full(id: UUID, me: UUID): JsonObject {
        val s = session(id)
        if (!canSee(s, me)) forbidden()
        val r = riders(id)
        val best = r.mapNotNull { it["bestLap"]?.jsonPrimitive?.doubleOrNull }.minOrNull()
        return buildJsonObject {
            s.forEach { (k, v) -> put(k, v) }
            put("joinUrl", "axiom://join/${s.str("code")}")
            put("watchers", JsonArray(db.rows("select w.user_id, u.name from session_watchers w join users u on u.id = w.user_id where w.session_id = ? order by w.joined_at", id)))
            put(
                "riders",
                JsonArray(
                    r.mapIndexed { i, x ->
                        buildJsonObject {
                            x.forEach { (k, v) -> put(k, v) }
                            put("position", i + 1)
                            x["bestLap"]?.jsonPrimitive?.doubleOrNull?.let { b -> put("gap", best?.let { b - it }) }
                            put("live", live[id]?.get(uuid(x.str("userId"))) ?: JsonNull)
                        }
                    }
                ),
            )
        }
    }

    fun process(session: UUID, rider: UUID, rec: File) =
        work.execute {
            runCatching {
                    val s = session(session)
                    val report = engine.process(rec, trackFile(uuid(s.str("trackId"))))
                    File(dir(session), "$rider.json").writeText(report.toString())
                    File(dir(session), "$rider.engine").writeText(engineVersion)
                    val laps = report["laps"]!!.jsonArray
                    val best =
                        laps.filter { it.jsonObject["pit"]?.jsonPrimitive?.booleanOrNull != true }
                            .mapNotNull { it.jsonObject["time"]?.jsonPrimitive?.doubleOrNull }
                            .minOrNull() // a pit lap is never the best
                    val summary = Recordings.summary(report)
                    db.exec(
                        "update session_riders set status = 'processed', best_lap = ?, laps = ?, summary = ?, error = null where session_id = ? and user_id = ?",
                        best,
                        laps,
                        summary,
                        session,
                        rider,
                    )
                    File(dir(session), "replay.json").delete()
                }
                .onFailure { e ->
                    db.exec(
                        "update session_riders set status = 'failed', error = ? where session_id = ? and user_id = ?",
                        e.message ?: "failed",
                        session,
                        rider,
                    )
                }
        }

    Seed(db, engine, weather, c, ::process).let { if (c.seed) it.run() else it.tracks() } // the surveyed tracks always; test accounts only when seeding
    val recordings = Recordings(db, engine, c.data, c.trackCore, work, ::trackFile, ::process)
    recordings.catchUp() // a new engine: every recording worked out again
    // races too: laps from an older engine are worked out again from their recordings
    for (r in db.rows("select session_id, user_id from session_riders r where status in ('processed','failed') and not exists (select 1 from recordings x where x.session_id = r.session_id and x.user_id = r.user_id)")) { // those from a recording come back through it
        val sid = uuid(r.str("sessionId")); val uid = uuid(r.str("userId"))
        val f = File(dir(sid), "$uid.trk")
        val rep = File(dir(sid), "$uid.json")
        val stamp = File(dir(sid), "$uid.engine")
        if (f.exists() && (!rep.exists() || !stamp.exists() || stamp.readText() != engineVersion)) {
            stamp.writeText(engineVersion)
            process(sid, uid, f)
        }
    }

    routing {
        get("/") { call.respondText("Axiom server") }
        get("/health") { call.json(buildJsonObject { put("ok", true) }) }
        route("/api") {
            post("/auth/register") {
                val b = call.body()
                val email = b.need("email").lowercase()
                val pw = b.need("password")
                val role = b.str("role")?.takeIf { it.isNotBlank() } ?: "rider" // one kind of account now; owner stays for old apps
                if (role !in setOf("owner", "rider")) bad("role must be owner or rider.")
                if (pw.length < 8) bad("The password must be at least 8 characters.")
                if (!email.contains('@')) bad("That is not an email address.")
                if (db.one("select 1 from users where email = ?", email) != null)
                    throw ApiError(HttpStatusCode.Conflict, "An account with that email already exists.")
                val u =
                    db.one(
                        "insert into users(email, name, role, pass_hash) values (?, ?, ?, ?) returning id, email, name, role",
                        email,
                        b.need("name"),
                        role,
                        Passwords.hash(pw),
                    )!!
                call.json(
                    buildJsonObject {
                        put("token", token(uuid(u.str("id")), role))
                        put("user", u)
                    },
                    HttpStatusCode.Created,
                )
            }
            post("/auth/login") {
                val b = call.body()
                val email = b.need("email").lowercase()
                guard.check(email)
                val u = db.one("select * from users where email = ?", email)
                if (u == null || !Passwords.check(b.need("password"), u.str("passHash")!!)) {
                    guard.failed(email)
                    throw ApiError(HttpStatusCode.Unauthorized, "Wrong email or password.")
                }
                guard.succeeded(email)
                call.json(
                    buildJsonObject {
                        put("token", token(uuid(u.str("id")), u.str("role")!!))
                        put("user", user(uuid(u.str("id")))!!)
                    }
                )
            }
            authenticate {
                get("/me") { call.json(user(call.me()) ?: notFound()) }
                put("/me") { // the driver profile: name, kart number and colour, the same on every phone you sign in on
                    val b = call.body()
                    val name = b.str("name")?.trim().orEmpty()
                    val kart = b.str("kart")?.trim().orEmpty()
                    val colour = b.str("colour")?.toIntOrNull() ?: 0
                    if (name.isEmpty() || name.length > 40) bad("A name of 1 to 40 characters, please.")
                    if (kart.length > 6) bad("A kart number of up to 6 characters, please.")
                    if (colour !in 0..5) bad("colour must be 0 to 5.")
                    db.one("update users set name = ?, kart = ?, colour = ? where id = ? returning id", name, kart, colour, call.me())
                    call.json(user(call.me()) ?: notFound())
                }

                // --- tracks ---
                get("/tracks") {
                    call.json(
                        JsonArray(
                            db.rows(
                                "select t.id, t.name, t.city, t.lat, t.lon, t.length_m, t.width_m, t.source, t.owner_id, u.name as owner_name, u.role = 'owner' as official, (select count(*) from sessions s where s.track_id = t.id) as sessions from tracks t join users u on u.id = t.owner_id order by official desc, t.name"
                            )
                        )
                    )
                }
                post("/tracks/import") {
                    val q = call.request.queryParameters
                    val name = q["name"]?.trim()?.takeIf { it.isNotEmpty() } ?: bad("name is missing.")
                    val tmp = File.createTempFile("track", ".upload")
                    call.receiveChannel().toInputStream().use { it.saveAtMost(tmp, 20_000_000, "track file") }
                    if (tmp.length() == 0L) bad("The file is empty.")
                    val map =
                        try {
                            engine.import(tmp, name, q["width"]?.toDoubleOrNull(), q["direction"]?.let { it == "clockwise" })
                        } finally {
                            tmp.delete()
                        }
                    val imp = map["import"]?.jsonObject
                    val o = map["origin"]!!.jsonArray
                    val row =
                        db.one(
                            "insert into tracks(owner_id, name, city, lat, lon, length_m, width_m, source, map) values (?,?,?,?,?,?,?,?,?) returning id, name, city, lat, lon, length_m, width_m, source",
                            call.me(),
                            name,
                            q["city"] ?: "",
                            o[0].jsonPrimitive.double,
                            o[1].jsonPrimitive.double,
                            imp?.get("length_m")?.jsonPrimitive?.double ?: 0.0,
                            imp?.get("width_m")?.jsonPrimitive?.double ?: 0.0,
                            imp?.str("source") ?: "track",
                            map,
                        )!!
                    call.json(row, HttpStatusCode.Created)
                }
                get("/tracks/{id}") {
                    call.json(
                        db.one(
                            "select id, name, city, lat, lon, length_m, width_m, source, owner_id from tracks where id = ?",
                            uuid(call.parameters["id"]),
                        ) ?: notFound()
                    )
                }
                get("/tracks/{id}/map") {
                    call.json(db.one("select map from tracks where id = ?", uuid(call.parameters["id"]))?.get("map") ?: notFound())
                }
                get("/tracks/{id}/sessions") { // previous races at this track: the owner sees all of them, others their own
                    val t = uuid(call.parameters["id"])
                    val own = db.one("select 1 from tracks where id = ? and owner_id = ?", t, call.me()) != null
                    call.json(
                        JsonArray(
                            db.rows(
                                "select s.id, s.title, s.kind, s.status, s.code, s.created_at, s.ended_at, s.weather, (select count(*) from session_riders r where r.session_id = s.id) as riders, (select min(best_lap) from session_riders r where r.session_id = s.id) as best_lap from sessions s where s.track_id = ? and (? or s.host_id = ? or exists (select 1 from session_riders r where r.session_id = s.id and r.user_id = ?)) order by s.created_at desc",
                                t,
                                own,
                                call.me(),
                                call.me(),
                            )
                        )
                    )
                }
                get("/tracks/{id}/leaderboard") {
                    call.json(
                        JsonArray(
                            db.rows(
                                "select u.name, min(r.best_lap) as best_lap, count(distinct r.session_id) as sessions from session_riders r join sessions s on s.id = r.session_id join users u on u.id = r.user_id where s.track_id = ? and r.best_lap is not null group by u.name order by best_lap limit 50",
                                uuid(call.parameters["id"]),
                            )
                        )
                    )
                }

                // --- sessions ---
                post("/sessions") {
                    val b = call.body()
                    val t = uuid(b.need("trackId"))
                    db.one("select 1 from tracks where id = ?", t) ?: notFound("No such track.")
                    val room =
                        b.str("roomId")
                            ?.let { uuid(it) }
                            ?.also { r ->
                                db.one("select 1 from room_members where room_id = ? and user_id = ?", r, call.me())
                                    ?: forbidden("You are not in that room.")
                            }
                    val driving = b["driving"]?.jsonPrimitive?.booleanOrNull ?: (call.role() != "owner") // or watching from the pit wall
                    val kind = if (driving) "friends" else "track"
                    val s =
                        db.one(
                            "insert into sessions(kind, host_id, track_id, room_id, code, title) values (?,?,?,?,?,?) returning id",
                            kind,
                            call.me(),
                            t,
                            room,
                            Codes.next(),
                            b.str("title")?.takeIf { it.isNotBlank() } ?: "Session",
                        )!!
                    val id = uuid(s.str("id"))
                    if (driving) db.exec("insert into session_riders(session_id, user_id) values (?, ?)", id, call.me())
                    call.json(full(id, call.me()), HttpStatusCode.Created)
                }
                get("/sessions") {
                    call.json(
                        JsonArray(
                            db.rows(
                                "select s.id, s.title, s.kind, s.status, s.code, s.created_at, s.ended_at, t.name as track_name, s.track_id, s.host_id = ? as hosting, (select count(*) from session_riders r where r.session_id = s.id) as riders, (select best_lap from session_riders r where r.session_id = s.id and r.user_id = ?) as my_best, (select count(*) from session_riders r where r.session_id = s.id and r.status = 'ready') as ready, (select status from session_riders r where r.session_id = s.id and r.user_id = ?) as my_status, (select 1 + count(*) from session_riders a join session_riders b on b.session_id = a.session_id and b.user_id = ? where a.session_id = s.id and a.best_lap < b.best_lap) as my_place, u.name as host_name from sessions s join tracks t on t.id = s.track_id join users u on u.id = s.host_id where s.host_id = ? or exists (select 1 from session_riders r where r.session_id = s.id and r.user_id = ?) or exists (select 1 from session_watchers w where w.session_id = s.id and w.user_id = ?) or exists (select 1 from room_members m where m.room_id = s.room_id and m.user_id = ?) order by s.created_at desc limit 100",
                                call.me(),
                                call.me(),
                                call.me(),
                                call.me(),
                                call.me(),
                                call.me(),
                                call.me(),
                                call.me(),
                            )
                        )
                    )
                }
                get("/sessions/{id}") { call.json(full(uuid(call.parameters["id"]), call.me())) }
                post("/sessions/join") {
                    val b = call.body()
                    val s = when {
                        b.str("id") != null -> db.one("select id, status, room_id from sessions where id = ?", uuid(b.str("id")))
                            ?.also { if (!canSee(session(uuid(it.str("id"))), call.me())) forbidden() }
                        else -> db.one("select id, status, room_id from sessions where code = ?", b.need("code").uppercase().removePrefix("AXIOM://JOIN/").trim())
                    } ?: notFound("No session with that code.")
                    if (s.str("status") == "finished") bad("That session has ended.")
                    val watch = b["watch"]?.jsonPrimitive?.booleanOrNull == true // the pit wall: sees everyone live, drives no laps
                    if (watch) db.exec("insert into session_watchers(session_id, user_id) values (?, ?) on conflict do nothing", uuid(s.str("id")), call.me())
                    else {
                        db.exec("insert into session_riders(session_id, user_id) values (?, ?) on conflict do nothing", uuid(s.str("id")), call.me())
                        db.exec("delete from session_watchers where session_id = ? and user_id = ?", uuid(s.str("id")), call.me())
                    }
                    call.json(full(uuid(s.str("id")), call.me()))
                }
                post("/sessions/{id}/riders") { // the host invites friends (userIds), or anyone by email
                    val id = uuid(call.parameters["id"])
                    val s = session(id)
                    host(s, call.me())
                    if (s.str("status") == "finished") bad("That race has ended.")
                    val b = call.body()
                    val ids =
                        b["userIds"]?.jsonArray?.map { uuid(it.jsonPrimitive.content) }?.onEach {
                            db.one("select 1 from friends where user_id = ? and friend_id = ?", call.me(), it) ?: forbidden("Only your friends can be invited by name.")
                        }
                            ?: listOf(
                                uuid(
                                    (db.one("select id from users where email = ?", b.need("email").lowercase())
                                            ?: notFound("Nobody has an Axiom account with that email."))
                                        .str("id")
                                )
                            )
                    for (u in ids) db.exec("insert into session_riders(session_id, user_id) values (?, ?) on conflict do nothing", id, u)
                    call.json(full(id, call.me()))
                }
                delete("/sessions/{id}/riders/{user}") { // the host takes someone off the grid, or a rider leaves, before the start
                    val id = uuid(call.parameters["id"])
                    val s = session(id)
                    val u = uuid(call.parameters["user"])
                    if (u != call.me()) host(s, call.me())
                    if (s.str("status") != "open") bad("The race has started.")
                    db.exec("delete from session_riders where session_id = ? and user_id = ?", id, u)
                    call.json(buildJsonObject { put("ok", true) })
                }
                post("/sessions/{id}/ready") { // a driver on the grid: armed and waiting for the start, or not
                    val id = uuid(call.parameters["id"])
                    val s = session(id)
                    if (s.str("status") == "finished") bad("That race has ended.")
                    val ready = call.body()["ready"]?.jsonPrimitive?.booleanOrNull ?: true
                    val n =
                        db.exec(
                            "update session_riders set status = ? where session_id = ? and user_id = ? and status in ('joined','ready')",
                            if (ready) "ready" else "joined",
                            id,
                            call.me(),
                        )
                    if (n == 0 && db.one("select 1 from session_riders where session_id = ? and user_id = ?", id, call.me()) == null)
                        forbidden("Join the race first.")
                    call.json(full(id, call.me()))
                }
                post("/sessions/{id}/start") {
                    val id = uuid(call.parameters["id"])
                    host(session(id), call.me())
                    db.exec(
                        "update sessions set status = 'live', started_at = coalesce(started_at, now()) where id = ? and status = 'open'",
                        id,
                    )
                    call.json(full(id, call.me()))
                }
                post("/sessions/{id}/end") {
                    val id = uuid(call.parameters["id"])
                    val s = session(id)
                    host(s, call.me())
                    val w =
                        weather.at(
                            s["lat"]!!.jsonPrimitive.double,
                            s["lon"]!!.jsonPrimitive.double,
                            s.str("startedAt")?.let(Instant::parse) ?: Instant.now(),
                        )
                    db.exec(
                        "update sessions set status = 'finished', ended_at = now(), started_at = coalesce(started_at, now()), weather = ? where id = ?",
                        w,
                        id,
                    )
                    call.json(full(id, call.me()))
                }
                post("/sessions/{id}/live") { // a rider's live timing, about once a second
                    val id = uuid(call.parameters["id"])
                    val b = call.body()
                    db.one("select 1 from session_riders where session_id = ? and user_id = ?", id, call.me()) ?: forbidden()
                    live.getOrPut(id) { ConcurrentHashMap() }[call.me()] = buildJsonObject {
                        b.forEach { (k, v) -> put(k, v) }
                        put("at", Instant.now().toString())
                    }
                    db.exec(
                        "update session_riders set status = 'driving' where session_id = ? and user_id = ? and status in ('joined','ready')",
                        id,
                        call.me(),
                    )
                    call.json(buildJsonObject { put("ok", true) })
                }
                get("/sessions/{id}/live") {
                    val id = uuid(call.parameters["id"])
                    if (!canSee(session(id), call.me())) forbidden()
                    val now = Instant.now()
                    call.json(
                        JsonObject(
                            live[id].orEmpty().entries.associate { (k, v) ->
                                k.toString() to buildJsonObject {
                                    v.forEach { (a, b) -> put(a, b) }
                                    put("age", java.time.Duration.between(Instant.parse(v.str("at")), now).toMillis())
                                }
                            }
                        )
                    )
                }
                put("/sessions/{id}/recording") {
                    val id = uuid(call.parameters["id"])
                    db.one("select 1 from session_riders where session_id = ? and user_id = ?", id, call.me())
                        ?: forbidden("Join the session first.")
                    val f = File(dir(id), "${call.me()}.trk")
                    call.receiveChannel().toInputStream().use { it.saveAtMost(f, c.maxRecording, "recording") }
                    if (f.length() < 100) bad("The recording is empty.")
                    db.exec("update session_riders set status = 'uploaded' where session_id = ? and user_id = ?", id, call.me())
                    process(id, call.me(), f)
                    call.json(
                        buildJsonObject {
                            put("ok", true)
                            put("bytes", f.length())
                        },
                        HttpStatusCode.Accepted,
                    )
                }
                put("/sessions/{id}/riders/{user}/recording") { // the host adds a rider's recording for them: a flat phone, an old app
                    val id = uuid(call.parameters["id"])
                    val s = session(id)
                    host(s, call.me())
                    val rider = uuid(call.parameters["user"])
                    val r =
                        db.one("select r.status, u.name from session_riders r join users u on u.id = r.user_id where r.session_id = ? and r.user_id = ?", id, rider)
                            ?: notFound("That driver is not in this race.")
                    val name = recordings.name(call.request.queryParameters["name"])
                    val added = db.one("select 1 from recordings where user_id = ? and session_id = ? and added_by is not null", rider, id) != null
                    val own =
                        db.one("select 1 from recordings where user_id = ? and (session_id = ? or name = ?) and added_by is null", rider, id, name) != null ||
                            (r.str("status") in setOf("uploaded", "processed") && !added)
                    if (own) throw ApiError(HttpStatusCode.Conflict, "${r.str("name")} already has their own recording for this race.")
                    val f = recordings.file(rider, name)
                    val tmp = File(f.parentFile, ".$name.part")
                    call.receiveChannel().toInputStream().use { it.saveAtMost(tmp, c.maxRecording, "recording") }
                    if (tmp.length() < 100) {
                        tmp.delete()
                        bad("The recording is empty.")
                    }
                    // one added recording per rider and race: a second one replaces the first
                    for (old in db.rows("select name from recordings where user_id = ? and session_id = ? and added_by is not null and name <> ?", rider, id, name)) {
                        db.exec("delete from recordings where user_id = ? and name = ?", rider, old.str("name"))
                        recordings.file(rider, old.str("name")!!).delete()
                        recordings.report(rider, old.str("name")!!).delete()
                    }
                    tmp.renameTo(f)
                    db.exec(
                        "insert into recordings(user_id, name, track_id, session_id, bytes, status, added_by) values (?, ?, ?, ?, ?, 'uploaded', ?) on conflict (user_id, name) do update set track_id = excluded.track_id, session_id = excluded.session_id, bytes = excluded.bytes, status = 'uploaded', engine = null, error = null, added_by = excluded.added_by",
                        rider,
                        name,
                        uuid(s.str("trackId")),
                        id,
                        f.length(),
                        call.me(),
                    )
                    db.exec("update session_riders set status = 'uploaded' where session_id = ? and user_id = ?", id, rider)
                    recordings.process(rider, name)
                    call.json(db.one("select name, status, bytes, best_lap from recordings where user_id = ? and name = ?", rider, name)!!, HttpStatusCode.Accepted)
                }
                get("/sessions/{id}/riders/{user}/report") {
                    val id = uuid(call.parameters["id"])
                    if (!canSee(session(id), call.me())) forbidden()
                    val f = File(dir(id), "${uuid(call.parameters["user"])}.json")
                    if (!f.exists()) notFound("Not processed yet.")
                    call.respondFile(f)
                }
                get("/sessions/{id}/coach") { // this rider's session in plain words; kept once written
                    val id = uuid(call.parameters["id"])
                    val r =
                        db.one(
                            "select r.laps, r.summary, u.name from session_riders r join users u on u.id = r.user_id where r.session_id = ? and r.user_id = ?",
                            id,
                            call.me(),
                        ) ?: forbidden()
                    val f = File(dir(id), "coach-${call.me()}.json")
                    if (f.exists()) return@get call.respondFile(f)
                    val facts =
                        coach.facts(
                            r.str("name")!!,
                            r["laps"] as? JsonArray ?: JsonArray(emptyList()),
                            (r["summary"] as? JsonObject)?.get("tips") as? JsonArray ?: JsonArray(emptyList()),
                            (r["summary"] as? JsonObject)?.get("ideal") as? JsonObject,
                        )
                    val (text, source) = coach.words(facts)
                    val out = buildJsonObject {
                        put("text", text)
                        put("source", source)
                        put("facts", JsonArray(facts.map(::JsonPrimitive)))
                    }
                    if (facts.isNotEmpty()) f.writeText(out.toString())
                    call.json(out)
                }
                get("/sessions/{id}/replay") {
                    val id = uuid(call.parameters["id"])
                    val s = session(id)
                    if (!canSee(s, call.me())) forbidden()
                    val f = File(dir(id), "replay.json")
                    if (!f.exists()) {
                        val done =
                            riders(id).filter { it.str("status") == "processed" && File(dir(id), "${it.str("userId")}.json").exists() }
                        if (done.isEmpty()) notFound("No processed recordings yet.")
                        val map = Json.parseToJsonElement(trackFile(uuid(s.str("trackId"))).readText()).jsonObject
                        f.writeText(
                            Replay.build(
                                    s.str("title")!!,
                                    map,
                                    s["weather"],
                                    done.map {
                                        Replay.Rider(
                                            it.str("userId")!!,
                                            it.str("name")!!,
                                            it.str("kart") ?: "",
                                            Json.parseToJsonElement(File(dir(id), "${it.str("userId")}.json").readText()).jsonObject,
                                        )
                                    },
                                )
                                .toString()
                        )
                    }
                    call.respondFile(f)
                }

                // --- recordings: every one a rider makes, kept with its telemetry; the phone syncs them ---
                put("/recordings/{name}") {
                    val name = recordings.name(call.parameters["name"])
                    val me = call.me()
                    val track = recordings.track(call.request.queryParameters["track"])
                    val f = recordings.file(me, name)
                    val tmp = File(f.parentFile, ".$name.part")
                    call.receiveChannel().toInputStream().use { it.saveAtMost(tmp, c.maxRecording, "recording") }
                    if (tmp.length() < 100) {
                        tmp.delete()
                        bad("The recording is empty.")
                    }
                    val have = db.one("select bytes, status from recordings where user_id = ? and name = ?", me, name)
                    if (have != null && have["bytes"]?.jsonPrimitive?.longOrNull == tmp.length() && f.exists()) {
                        tmp.delete() // already here: nothing to do, but it is now the rider's own
                        db.exec("update recordings set added_by = null where user_id = ? and name = ?", me, name)
                    } else {
                        tmp.renameTo(f)
                        db.exec(
                            "insert into recordings(user_id, name, track_id, bytes, status) values (?, ?, ?, ?, 'uploaded') on conflict (user_id, name) do update set track_id = coalesce(excluded.track_id, recordings.track_id), bytes = excluded.bytes, status = 'uploaded', engine = null, added_by = null", // your own copy replaces one the host added
                            me,
                            name,
                            track,
                            f.length(),
                        )
                        recordings.process(me, name)
                    }
                    call.json(db.one("select name, status, bytes, best_lap, track_id from recordings where user_id = ? and name = ?", me, name)!!, HttpStatusCode.Accepted)
                }
                get("/recordings") {
                    call.json(
                        JsonArray(
                            db.rows(
                                "select r.name, r.status, r.bytes, r.best_lap, r.summary, r.started_at, r.ended_at, r.session_id, t.name as track_name, r.created_at, a.name as added_by from recordings r left join tracks t on t.id = r.track_id left join users a on a.id = r.added_by where r.user_id = ? order by r.name desc",
                                call.me(),
                            )
                        )
                    )
                }
                get("/recordings/{name}") {
                    val name = recordings.name(call.parameters["name"])
                    call.json(
                        db.one(
                            "select r.name, r.status, r.bytes, r.best_lap, r.laps, r.summary, r.started_at, r.ended_at, r.session_id, r.error, t.name as track_name, a.name as added_by from recordings r left join tracks t on t.id = r.track_id left join users a on a.id = r.added_by where r.user_id = ? and r.name = ?",
                            call.me(),
                            name,
                        ) ?: notFound()
                    )
                }
                get("/recordings/{name}/report") { // the whole telemetry: every lap, sector, speed, brake and throttle, the line
                    val f = recordings.report(call.me(), recordings.name(call.parameters["name"]))
                    if (!f.exists()) notFound("Not worked out yet.")
                    call.respondFile(f)
                }
                get("/recordings/{name}/file") { // the recording itself, for a new phone
                    val f = recordings.file(call.me(), recordings.name(call.parameters["name"]))
                    if (!f.exists()) notFound()
                    call.respondFile(f)
                }
                delete("/recordings/{name}") {
                    val name = recordings.name(call.parameters["name"])
                    db.exec("delete from recordings where user_id = ? and name = ?", call.me(), name)
                    recordings.file(call.me(), name).delete()
                    recordings.report(call.me(), name).delete()
                    call.json(buildJsonObject { put("ok", true) })
                }

                // --- friends: who you race with; added once, both ways ---
                get("/friends") {
                    call.json(
                        JsonArray(
                            db.rows(
                                "select u.id, u.name, u.kart, u.colour, (select count(*) from session_riders a join session_riders b on b.session_id = a.session_id where a.user_id = f.user_id and b.user_id = u.id) as races from friends f join users u on u.id = f.friend_id where f.user_id = ? order by u.name",
                                call.me(),
                            )
                        )
                    )
                }
                get("/friends/suggestions") { // people you have raced with, not yet friends
                    call.json(
                        JsonArray(
                            db.rows(
                                "select u.id, u.name, u.kart, u.colour, count(*) as races from session_riders a join sessions s on s.id = a.session_id join session_riders b on b.session_id = a.session_id and b.user_id <> a.user_id join users u on u.id = b.user_id where a.user_id = ? and not exists (select 1 from friends f where f.user_id = a.user_id and f.friend_id = u.id) group by u.id order by races desc, u.name limit 20",
                                call.me(),
                            )
                        )
                    )
                }
                post("/friends") { // by email, or someone you have raced with
                    val b = call.body()
                    val them =
                        b.str("userId")?.let { id ->
                            uuid(id).also {
                                db.one(
                                    "select 1 from session_riders a join session_riders b on b.session_id = a.session_id where a.user_id = ? and b.user_id = ?",
                                    call.me(),
                                    it,
                                ) ?: forbidden("Add them by email.")
                            }
                        }
                            ?: uuid(
                                (db.one("select id from users where email = ?", b.need("email").trim().lowercase())
                                        ?: notFound("Nobody has an Axiom account with that email yet."))
                                    .str("id")
                            )
                    if (them == call.me()) bad("That's you.")
                    db.exec("insert into friends(user_id, friend_id) values (?, ?), (?, ?) on conflict do nothing", call.me(), them, them, call.me())
                    call.json(db.one("select id, name, kart, colour from users where id = ?", them)!!, HttpStatusCode.Created)
                }
                delete("/friends/{id}") {
                    val them = uuid(call.parameters["id"])
                    db.exec("delete from friends where (user_id = ? and friend_id = ?) or (user_id = ? and friend_id = ?)", call.me(), them, them, call.me())
                    call.json(buildJsonObject { put("ok", true) })
                }

                // --- rooms: friends who compete over many sessions ---
                post("/rooms") {
                    val r =
                        db.one(
                            "insert into rooms(owner_id, name, code) values (?, ?, ?) returning id",
                            call.me(),
                            call.body().need("name"),
                            Codes.next(),
                        )!!
                    db.exec("insert into room_members(room_id, user_id) values (?, ?)", uuid(r.str("id")), call.me())
                    call.json(room(db, uuid(r.str("id"))), HttpStatusCode.Created)
                }
                post("/rooms/join") {
                    val r =
                        db.one("select id from rooms where code = ?", call.body().need("code").uppercase())
                            ?: notFound("No room with that code.")
                    db.exec("insert into room_members(room_id, user_id) values (?, ?) on conflict do nothing", uuid(r.str("id")), call.me())
                    call.json(room(db, uuid(r.str("id"))))
                }
                get("/rooms") {
                    call.json(
                        JsonArray(
                            db.rows(
                                "select r.id, r.name, r.code, (select count(*) from room_members m where m.room_id = r.id) as members from rooms r join room_members m on m.room_id = r.id where m.user_id = ? order by r.created_at desc",
                                call.me(),
                            )
                        )
                    )
                }
                get("/rooms/{id}") {
                    val id = uuid(call.parameters["id"])
                    db.one("select 1 from room_members where room_id = ? and user_id = ?", id, call.me()) ?: forbidden()
                    call.json(room(db, id))
                }
            }
        }
    }
}

fun room(db: Db, id: UUID) = buildJsonObject {
    val r = db.one("select id, name, code, owner_id from rooms where id = ?", id) ?: notFound()
    r.forEach { (k, v) -> put(k, v) }
    put(
        "members",
        JsonArray(
            db.rows("select u.id, u.name from room_members m join users u on u.id = m.user_id where m.room_id = ? order by m.joined_at", id)
        ),
    )
    put(
        "sessions",
        JsonArray(
            db.rows(
                "select s.id, s.title, s.status, s.created_at, t.name as track_name from sessions s join tracks t on t.id = s.track_id where s.room_id = ? order by s.created_at desc",
                id,
            )
        ),
    )
    put(
        "leaderboard",
        JsonArray(
            db.rows(
                "select u.name, t.name as track_name, min(r.best_lap) as best_lap from session_riders r join sessions s on s.id = r.session_id join users u on u.id = r.user_id join tracks t on t.id = s.track_id where s.room_id = ? and r.best_lap is not null group by u.name, t.name order by t.name, best_lap",
                id,
            )
        ),
    )
}
