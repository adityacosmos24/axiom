package app.tracklap

import android.util.JsonReader
import android.util.JsonToken
import java.io.File

/** The parts of the engine's report this screen needs. Read as a stream: an hour's report is several megabytes. */
class LapReport(
    val laps: List<Lap>,
    val tips: List<Tip>,
    private val t: FloatArray,
    private val x: FloatArray,
    private val y: FloatArray,
    val converged: Boolean,
    val ideal: Ideal? = null,
    /** kerb strikes per turn */
    val kerbs: Map<Int, Int> = emptyMap(),
    /** the engine's trace, by name: t, x, y, speed (m/s), distance (m), forward_accel and side_accel (m/s²), throttle_est, brake_est */
    val trace: Map<String, FloatArray> = emptyMap(),
    val corners: List<Corner> = emptyList(),
    val drives: List<Drive> = emptyList(),
    /** the ideal line's slowest speed in each turn, km/h */
    val idealMin: Map<Int, Double> = emptyMap(),
) {
    data class Corner(val number: Int, val side: String, val call: String, val start: Double, val length: Double)

    /** How one turn was driven on one lap. Distances are metres from the turn's start; negative is before it. */
    data class Drive(
        val lap: Int,
        val corner: Int,
        val entry: Double,
        val min: Double,
        val exit: Double,
        val brakeAt: Double?,
        val brakeG: Double,
        val lateralG: Double,
        val coast: Double,
        val lost: Double,
    )

    /** Indices of the trace samples inside lap [l]. */
    fun range(l: Lap): IntRange {
        val a = t.indexOfFirst { it >= l.start }.coerceAtLeast(0)
        val b = t.indexOfLast { it <= l.start + l.time }.coerceAtLeast(a)
        return a..b
    }

    data class Lap(val number: Int, val start: Double, val time: Double, val sectors: List<Double>, val best: Boolean, val off: Boolean, val pit: Boolean = false)

    data class Tip(val lap: Int, val corner: Int, val loss: Double, val why: String)

    /** What the engine's ideal line is worth: a target lap, and the turns (number, seconds) where most of it is. */
    data class Ideal(val time: Double, val gain: Double, val turns: List<Pair<Int, Double>>)

    fun line(l: Lap): Pair<FloatArray, FloatArray> {
        val k = t.indices.filter { t[it] >= l.start && t[it] <= l.start + l.time }
        return FloatArray(k.size) { x[k[it]] } to FloatArray(k.size) { y[k[it]] }
    }

    companion object {
        private val TRACE = setOf("t", "x", "y", "speed", "distance", "forward_accel", "side_accel", "throttle_est", "brake_est")

        fun read(f: File): LapReport =
            JsonReader(f.bufferedReader()).use { r ->
                val laps = ArrayList<Lap>()
                val tips = ArrayList<Tip>()
                val a = HashMap<String, FloatArray>()
                var good = false
                var ideal: Ideal? = null
                val kerbs = HashMap<Int, Int>()
                val corners = ArrayList<Corner>()
                val drives = ArrayList<Drive>()
                val idealMin = HashMap<Int, Double>()
                r.each { k ->
                    when (k) {
                        "laps" ->
                            r.list {
                                var n = 0
                                var s = 0.0
                                var time = 0.0
                                val sec = ArrayList<Double>()
                                var best = false
                                var off = false
                                var pit = false
                                r.each { q ->
                                    when (q) {
                                        "number" -> n = r.nextInt()
                                        "start" -> s = r.nextDouble()
                                        "time" -> time = r.nextDouble()
                                        "sectors" -> r.list { sec += r.nextDouble() }
                                        "best" -> best = r.nextBoolean()
                                        "off_track" -> off = r.nextBoolean()
                                        "pit" -> pit = r.nextBoolean()
                                        else -> r.skipValue()
                                    }
                                }
                                laps += Lap(n, s, time, sec, best, off, pit)
                            }
                        "tips" ->
                            r.list {
                                var l = 0
                                var c = 0
                                var loss = 0.0
                                val why = ArrayList<String>()
                                r.each { q ->
                                    when (q) {
                                        "lap" -> l = r.nextInt()
                                        "corner" -> c = r.nextInt()
                                        "loss" -> loss = r.nextDouble()
                                        "reasons" -> r.list { why += r.nextString() }
                                        else -> r.skipValue()
                                    }
                                }
                                tips += Tip(l, c, loss, why.joinToString(", "))
                            }
                        "trace" ->
                            r.each { q ->
                                if (q in TRACE) {
                                    var v = FloatArray(4096)
                                    var n = 0
                                    r.list {
                                        if (n == v.size) v = v.copyOf(2 * n)
                                        v[n++] = r.nextDouble().toFloat()
                                    }
                                    a[q] = v.copyOf(n)
                                } else r.skipValue()
                            }
                        "quality" -> r.each { q -> if (q == "converged") good = r.nextBoolean() else r.skipValue() }
                        "ideal" ->
                            if (r.peek() == JsonToken.NULL) r.nextNull()
                            else {
                                var time = 0.0
                                var gain = 0.0
                                val turns = ArrayList<Pair<Int, Double>>()
                                r.each { q ->
                                    when (q) {
                                        "ideal_time" -> time = r.nextDouble()
                                        "gain" -> gain = r.nextDouble()
                                        "corners" ->
                                            r.list {
                                                var c = 0
                                                var g = 0.0
                                                var m: Double? = null
                                                r.each { z ->
                                                    when (z) {
                                                        "corner" -> c = r.nextInt()
                                                        "gain" -> g = r.nextDouble()
                                                        "ideal_min_kmh" -> if (r.peek() == JsonToken.NUMBER) m = r.nextDouble() else r.skipValue()
                                                        else -> r.skipValue()
                                                    }
                                                }
                                                m?.let { idealMin[c] = it }
                                                turns += c to g
                                            }
                                        else -> r.skipValue()
                                    }
                                }
                                ideal = Ideal(time, gain, turns.filter { it.second >= 0.05 }.sortedByDescending { it.second })
                            }
                        "corners" ->
                            r.list {
                                var n = 0
                                var side = ""
                                var call = ""
                                var st = 0.0
                                var len = 0.0
                                r.each { q ->
                                    when (q) {
                                        "number" -> n = r.nextInt()
                                        "side" -> side = r.nextString()
                                        "call" -> call = r.nextString()
                                        "start" -> st = r.nextDouble()
                                        "length" -> len = r.nextDouble()
                                        else -> r.skipValue()
                                    }
                                }
                                corners += Corner(n, side, call, st, len)
                            }
                        "corner_drives" ->
                            r.list {
                                val v = HashMap<String, Double>()
                                r.each { q -> if (r.peek() == JsonToken.NUMBER) v[q] = r.nextDouble() else r.skipValue() }
                                drives +=
                                    Drive(
                                        v["lap"]?.toInt() ?: 0,
                                        v["corner"]?.toInt() ?: 0,
                                        v["entry_kmh"] ?: 0.0,
                                        v["min_kmh"] ?: 0.0,
                                        v["exit_kmh"] ?: 0.0,
                                        v["brake_at"],
                                        v["brake_peak_g"] ?: 0.0,
                                        v["lateral_peak_g"] ?: 0.0,
                                        v["coast_s"] ?: 0.0,
                                        v["lost"] ?: 0.0,
                                    )
                            }
                        "kerbs" ->
                            r.list {
                                var c: Int? = null
                                r.each { q -> if (q == "corner" && r.peek() == JsonToken.NUMBER) c = r.nextInt() else r.skipValue() }
                                c?.let { kerbs[it] = (kerbs[it] ?: 0) + 1 }
                            }
                        else -> r.skipValue()
                    }
                }
                LapReport(laps, tips, a.getValue("t"), a.getValue("x"), a.getValue("y"), good, ideal, kerbs, a, corners, drives, idealMin)
            }

        private inline fun JsonReader.each(f: (String) -> Unit) {
            beginObject()
            while (hasNext()) f(nextName())
            endObject()
        }

        private inline fun JsonReader.list(f: () -> Unit) {
            beginArray()
            while (hasNext()) f()
            endArray()
        }
    }
}

