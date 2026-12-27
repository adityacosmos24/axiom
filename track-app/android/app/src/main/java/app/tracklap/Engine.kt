package app.tracklap

import java.io.File

/** The Rust accuracy engine. Slow for long recordings: never call it on the screen's thread. */
object Engine {
    init {
        System.loadLibrary("track_core")
    }

    @JvmStatic private external fun run(recording: String, track: String?, out: String): String?

    @JvmStatic private external fun map(recording: String, name: String, width: Double, out: String): String?

    /** Makes a track map from a survey. [width] in metres, 0 when not measured. Throws with a readable message. */
    fun survey(recording: File, name: String, width: Double, out: File) {
        map(recording.path, name, width, out.path)?.let { throw IllegalStateException(it) }
    }

    @JvmStatic private external fun laps(recording: ByteArray, track: String): String

    /** Lap times (total and sectors) in a short piece of recording, and how far GPS sat from the solved path, east and north in metres. */
    class Refined(
        val laps: List<Pair<Double, List<Double>>>,
        val shift: Pair<Double, Double>?,
        val profile: List<Pair<Double, Double>> = emptyList(),
        val delay: Double = 0.0,
    )

    /** Throws with a readable message. */
    fun laps(recording: ByteArray, track: File): Refined {
        val r = laps(recording, track.path)
        if (r.startsWith("!")) throw IllegalStateException(r.drop(1))
        val j = org.json.JSONObject(r)
        val l = j.getJSONArray("laps")
        val sh = j.optJSONArray("gps_shift")?.takeIf { j.optBoolean("converged") }?.let { it.getDouble(0) to it.getDouble(1) }
        val p = j.optJSONArray("profile")?.takeIf { j.optBoolean("converged") }
        return Refined(
            List(l.length()) { i ->
                val o = l.getJSONObject(i)
                val s = o.getJSONArray("sectors")
                o.getDouble("time") to List(s.length()) { s.getDouble(it) }
            },
            sh,
            List(p?.length() ?: 0) { i ->
                val q = p!!.getJSONArray(i)
                q.getDouble(0) to q.getDouble(1)
            },
            if (j.optBoolean("converged")) j.optDouble("gps_delay_s", 0.0) else 0.0,
        )
    }

    @JvmStatic private external fun corners(track: String): String

    /** A track's corners for live turn calls, placed on a lap of [Codriver.length] metres. Throws with a readable message. */
    fun codriver(track: File): Codriver {
        val r = corners(track.path)
        if (r.startsWith("!")) throw IllegalStateException(r.drop(1))
        val j = org.json.JSONObject(r)
        val c = j.getJSONArray("corners")
        return Codriver(
            List(c.length()) { i ->
                val o = c.getJSONObject(i)
                Codriver.Corner(o.getInt("number"), o.getDouble("start"), o.getString("call"))
            },
            j.getDouble("length"),
        )
    }

    /** Without a track: a quality check. With one: laps, controls and coaching. Throws with a readable message. */
    fun report(recording: File, track: File?, out: File) {
        run(recording.path, track?.path, out.path)?.let { throw IllegalStateException(it) }
    }
}
