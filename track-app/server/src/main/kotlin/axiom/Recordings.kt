package axiom

import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ExecutorService
import kotlinx.serialization.json.*

/**
 * Every recording a rider makes, kept on the server with what the engine made of it: the phone uploads each one once, and a new phone
 * gets them all back. A recording made during a race you drove in also becomes your laps in that race. When the engine changes, every
 * recording is worked out again, so old lap times never linger.
 */
class Recordings(
    private val db: Db,
    private val engine: Engine,
    private val data: File,
    binary: String,
    private val work: ExecutorService,
    private val trackFile: (UUID) -> File,
    private val race: (session: UUID, rider: UUID, rec: File) -> Unit,
) {
    val version = fingerprint(binary)

    fun dir(user: UUID) = File(data, "recordings/$user").apply { mkdirs() }

    fun file(user: UUID, name: String) = File(dir(user), "$name.trk")

    fun report(user: UUID, name: String) = File(dir(user), "$name.json")

    /** A recording's name, as the phone gives it (2026-12-31_14-27-34_5038d411): nothing that could reach outside its folder. */
    fun name(s: String?): String = s?.takeIf { Regex("[A-Za-z0-9_.-]{1,80}").matches(it) && !it.startsWith(".") } ?: bad("Not a recording name.")

    fun track(name: String?): UUID? =
        name?.let {
            db.one(
                "select t.id from tracks t join users u on u.id = t.owner_id where t.name = ? order by (u.role = 'owner') desc, t.created_at limit 1",
                it,
            )
        }?.str("id")?.let(UUID::fromString)

    /** Work out [name] for [user] in the background: laps, summary, and the race it belongs to. */
    fun process(user: UUID, name: String) =
        work.execute {
            val row = db.one("select track_id, session_id from recordings where user_id = ? and name = ?", user, name) ?: return@execute
            val track = row.str("trackId")?.let(UUID::fromString)
            val pinned = row.str("sessionId")?.let(UUID::fromString) // the race it was added to, or found for, before
            if (track == null) {
                db.exec("update recordings set status = 'stored', engine = ? where user_id = ? and name = ?", version, user, name)
                return@execute
            }
            runCatching {
                    val rep = engine.process(file(user, name), trackFile(track))
                    report(user, name).writeText(rep.toString())
                    val laps = rep["laps"]!!.jsonArray.map { it.jsonObject }
                    val racing = laps.filter { it["pit"]?.jsonPrimitive?.booleanOrNull != true }
                    val best = racing.mapNotNull { it["time"]?.jsonPrimitive?.doubleOrNull }.minOrNull()
                    val (start, end) = span(rep)
                    db.exec(
                        "update recordings set status = 'processed', best_lap = ?, laps = ?, summary = ?, started_at = ?, ended_at = ?, engine = ?, error = null where user_id = ? and name = ?",
                        best,
                        JsonArray(laps),
                        summary(rep),
                        start,
                        end,
                        version,
                        user,
                        name,
                    )
                    link(user, name, track, start, end, pinned)
                }
                .onFailure { e ->
                    db.exec(
                        "update recordings set status = 'failed', error = ?, engine = ? where user_id = ? and name = ?",
                        e.message ?: "failed",
                        version,
                        user,
                        name,
                    )
                    if (pinned != null) // the race shows why, and the host can add another
                        db.exec(
                            "update session_riders set status = 'failed', error = ? where session_id = ? and user_id = ? and status = 'uploaded'",
                            e.message ?: "failed",
                            pinned,
                            user,
                        )
                }
        }

    /** When the recording ran, from the report's clock: (phone time, unix ms) pairs. */
    private fun span(rep: JsonObject): Pair<Instant?, Instant?> {
        val c = rep["clock"] as? JsonArray ?: return null to null
        val first = c.firstOrNull()?.jsonArray ?: return null to null
        val t = rep["trace"]?.jsonObject?.get("t")?.jsonArray
        val zero = first[1].jsonPrimitive.double - first[0].jsonPrimitive.double * 1000
        val last = t?.lastOrNull()?.jsonPrimitive?.double ?: 0.0
        return Instant.ofEpochMilli(zero.toLong()) to Instant.ofEpochMilli((zero + last * 1000).toLong())
    }

    /**
     * A recording made during a race you were driving in, at its track, is your recording for that race (if none was uploaded to it): the
     * race's results then need no upload tap. One already given its race (by the host, or found before) stays with it, if it was made
     * while that race ran.
     */
    private fun link(user: UUID, name: String, track: UUID, start: Instant?, end: Instant?, pinned: UUID?) {
        if (start == null || end == null) return
        val s =
            if (pinned != null)
                db.one(
                    "select s.id from sessions s where s.id = ? and coalesce(s.started_at, s.created_at) - interval '30 minutes' < ? and coalesce(s.ended_at, now()) > ?",
                    pinned,
                    end,
                    start,
                ) ?: throw IllegalArgumentException("This recording was made at a different time from the race.")
            else
                db.one(
                    "select s.id from sessions s join session_riders r on r.session_id = s.id and r.user_id = ? where s.track_id = ? and r.status in ('joined','ready','driving','failed') and coalesce(s.started_at, s.created_at) < ? and coalesce(s.ended_at, now()) > ? and coalesce(s.started_at, s.created_at) > ? order by s.created_at desc limit 1",
                    user,
                    track,
                    end,
                    start,
                    start.minusSeconds(12 * 3600), // a race left open for days takes no later recordings
                ) ?: return
        val id = UUID.fromString(s.str("id"))
        val to = File(data, "sessions/$id/$user.trk").apply { parentFile.mkdirs() }
        file(user, name).copyTo(to, overwrite = true)
        db.exec("update session_riders set status = 'uploaded' where session_id = ? and user_id = ?", id, user)
        db.exec("update recordings set session_id = ? where user_id = ? and name = ?", id, user, name)
        race(id, user, to)
    }

    /** After a new engine: every recording it has not worked out yet. */
    fun catchUp() {
        for (r in db.rows("select user_id, name from recordings where engine is distinct from ? and status <> 'uploading'", version))
            process(UUID.fromString(r.str("userId")), r.str("name")!!)
    }

    companion object {
        /** The engine's own fingerprint: a new build means new laps. */
        fun fingerprint(binary: String): String =
            runCatching {
                    val f =
                        File(binary).takeIf { it.isFile }
                            ?: File(ProcessBuilder("sh", "-c", "command -v $binary").start().inputStream.bufferedReader().readText().trim())
                    MessageDigest.getInstance("SHA-256").digest(f.readBytes()).take(6).joinToString("") { "%02x".format(it) }
                }
                .getOrDefault("unknown")

        /** The short summary every list needs, from a full report. */
        fun summary(report: JsonObject): JsonObject {
            val laps = report["laps"]?.jsonArray.orEmpty().map { it.jsonObject }
            val sp = report["trace"]?.jsonObject?.get("speed")?.jsonArray.orEmpty().map { it.jsonPrimitive.double }
            return buildJsonObject {
                put("top_kmh", (sp.maxOrNull() ?: 0.0) * 3.6)
                put("laps", laps.count { it["pit"]?.jsonPrimitive?.booleanOrNull != true })
                put("pit_laps", laps.count { it["pit"]?.jsonPrimitive?.booleanOrNull == true })
                put("tips", report["tips"] ?: JsonArray(emptyList()))
                put("quality", report["quality"] ?: JsonNull)
                put("ideal", Insight.ideal(report))
                put("kerbs", Insight.kerbs(report))
                put("best_corners", Insight.bestCorners(report))
            }
        }
    }
}
