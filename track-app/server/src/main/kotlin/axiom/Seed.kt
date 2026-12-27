package axiom

import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.*

/**
 * Test accounts and sample sessions, so the app can be tried without a track day. Runs once: skipped if the test owner already exists. The
 * accounts are listed in seed/test-accounts.md. Turn off with SEED=false in production.
 */
class Seed(
    private val db: Db,
    private val engine: Engine,
    private val weather: Weather,
    private val c: Config,
    private val process: (UUID, UUID, File) -> Unit,
) {
    data class Account(val email: String, val name: String, val role: String, val password: String)

    companion object {
        val ACCOUNTS =
            listOf(
                Account("owner@axiom.test", "Ring Circuit Ops", "owner", "axiom-owner-2026"),
                Account("aditya@axiom.test", "Aditya", "rider", "axiom-rider-2026"),
                Account("meera@axiom.test", "Meera", "rider", "axiom-rider-2026"),
                Account("kabir@axiom.test", "Kabir", "rider", "axiom-rider-2026"),
            )

        /** Where the sample files are: next to the server in Docker, or in the source tree. */
        fun files(): File = listOf(File(env("SEED_DIR", "seed")), File("server/seed")).first { File(it, "axiom-ring.json").exists() }
    }

    fun run() {
        if (db.one("select 1 from users where email = ?", ACCOUNTS[0].email) != null) return
        val dir =
            runCatching { files() }
                .getOrElse {
                    System.err.println("Seed files not found; skipping sample data.")
                    return
                }
        val id =
            ACCOUNTS.associate { a ->
                a.email to
                    UUID.fromString(
                        db.one(
                                "insert into users(email, name, role, pass_hash) values (?,?,?,?) returning id",
                                a.email,
                                a.name,
                                a.role,
                                Passwords.hash(a.password),
                            )!!
                            .str("id")
                    )
            }
        val (owner, aditya, meera, kabir) = ACCOUNTS.map { id.getValue(it.email) }

        val map = Json.parseToJsonElement(File(dir, "axiom-ring.json").readText()).jsonObject
        val o = map["origin"]!!.jsonArray
        val c0 = map["centre"]!!.jsonArray
        val len =
            c0.indices.sumOf { i ->
                val a = c0[i].jsonArray
                val b = c0[(i + 1) % c0.size].jsonArray
                Math.hypot(b[0].jsonPrimitive.double - a[0].jsonPrimitive.double, b[1].jsonPrimitive.double - a[1].jsonPrimitive.double)
            }
        val track =
            UUID.fromString(
                db.one(
                        "insert into tracks(owner_id, name, city, lat, lon, length_m, width_m, source, map) values (?,?,?,?,?,?,?,?,?) returning id",
                        owner,
                        "Axiom Ring",
                        "Bengaluru",
                        o[0].jsonPrimitive.double,
                        o[1].jsonPrimitive.double,
                        len,
                        8.0,
                        "sample",
                        map,
                    )!!
                    .str("id")
            )

        // a finished race at the track: three riders, as if the owner ran it this afternoon
        val start = Instant.ofEpochMilli(1798250000000)
        val race =
            UUID.fromString(
                db.one(
                        "insert into sessions(kind, host_id, track_id, code, title, status, started_at, ended_at, weather) values ('track',?,?,?,?, 'finished', ?, ?, ?) returning id",
                        owner,
                        track,
                        Codes.next(),
                        "Saturday sprint",
                        start,
                        start.plusSeconds(420),
                        weather.at(o[0].jsonPrimitive.double, o[1].jsonPrimitive.double, start),
                    )!!
                    .str("id")
            )
        listOf(aditya to "71", meera to "72", kabir to "73").forEachIndexed { i, (u, rec) ->
            rider(race, u, "Kart ${i + 4}", File(dir, "rider-$rec.trk"))
        }

        // friends who race each other in a room
        val room =
            UUID.fromString(
                db.one("insert into rooms(owner_id, name, code) values (?, ?, ?) returning id", aditya, "Weekend crew", Codes.next())!!.str(
                    "id"
                )
            )
        listOf(aditya, meera).forEach { db.exec("insert into room_members(room_id, user_id) values (?, ?)", room, it) }
        val friends =
            UUID.fromString(
                db.one(
                        "insert into sessions(kind, host_id, track_id, room_id, code, title, status, started_at, ended_at, weather) values ('friends',?,?,?,?,?, 'finished', ?, ?, ?) returning id",
                        aditya,
                        track,
                        room,
                        Codes.next(),
                        "Evening laps",
                        start.plusSeconds(3600 * 3),
                        start.plusSeconds(3600 * 3 + 420),
                        weather.at(o[0].jsonPrimitive.double, o[1].jsonPrimitive.double, start.plusSeconds(3600 * 3)),
                    )!!
                    .str("id")
            )
        listOf(aditya to "74", meera to "75").forEach { (u, rec) -> rider(friends, u, "", File(dir, "rider-$rec.trk")) }

        // one open session, ready to join by QR
        db.exec(
            "insert into sessions(kind, host_id, track_id, code, title) values ('track', ?, ?, ?, ?)",
            owner,
            track,
            Codes.next(),
            "Open practice",
        )
    }

    private fun rider(session: UUID, user: UUID, kart: String, rec: File) {
        db.exec("insert into session_riders(session_id, user_id, kart, status) values (?, ?, ?, 'uploaded')", session, user, kart)
        val f = File(c.data, "sessions/$session/$user.trk").apply { parentFile.mkdirs() }
        rec.copyTo(f, true)
        process(session, user, f)
    }
}
