package app.tracklap

import android.content.Intent

import android.os.Bundle
import android.util.JsonReader
import android.util.JsonToken
import android.widget.LinearLayout
import java.io.File
import java.util.Locale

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
) {
    data class Lap(val number: Int, val start: Double, val time: Double, val sectors: List<Double>, val best: Boolean, val off: Boolean)

    data class Tip(val lap: Int, val corner: Int, val loss: Double, val why: String)

    /** What the engine's ideal line is worth: a target lap, and the turns (number, seconds) where most of it is. */
    data class Ideal(val time: Double, val gain: Double, val turns: List<Pair<Int, Double>>)

    fun line(l: Lap): Pair<FloatArray, FloatArray> {
        val k = t.indices.filter { t[it] >= l.start && t[it] <= l.start + l.time }
        return FloatArray(k.size) { x[k[it]] } to FloatArray(k.size) { y[k[it]] }
    }

    companion object {
        fun read(f: File): LapReport =
            JsonReader(f.bufferedReader()).use { r ->
                val laps = ArrayList<Lap>()
                val tips = ArrayList<Tip>()
                val a = HashMap<String, FloatArray>()
                var good = false
                var ideal: Ideal? = null
                val kerbs = HashMap<Int, Int>()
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
                                r.each { q ->
                                    when (q) {
                                        "number" -> n = r.nextInt()
                                        "start" -> s = r.nextDouble()
                                        "time" -> time = r.nextDouble()
                                        "sectors" -> r.list { sec += r.nextDouble() }
                                        "best" -> best = r.nextBoolean()
                                        "off_track" -> off = r.nextBoolean()
                                        else -> r.skipValue()
                                    }
                                }
                                laps += Lap(n, s, time, sec, best, off)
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
                                if (q == "t" || q == "x" || q == "y") {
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
                                                r.each { z ->
                                                    when (z) {
                                                        "corner" -> c = r.nextInt()
                                                        "gain" -> g = r.nextDouble()
                                                        else -> r.skipValue()
                                                    }
                                                }
                                                turns += c to g
                                            }
                                        else -> r.skipValue()
                                    }
                                }
                                ideal = Ideal(time, gain, turns.filter { it.second >= 0.05 }.sortedByDescending { it.second })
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
                LapReport(laps, tips, a.getValue("t"), a.getValue("x"), a.getValue("y"), good, ideal, kerbs)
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

/** Lap times for one recording on one track. */
class LapsActivity : Screen() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val rec = File(RecorderService.sessions(this), File(intent.getStringExtra("recording")!!).name)
        val track = File(RecorderService.tracks(this), File(intent.getStringExtra("track")!!).name)
        page(text(26f, words = "Working out your laps…"), text(16f, GREY, "This takes a few seconds."))
        later({
            val out = File(rec.path + ".laps.json")
            val used = File(rec.path + ".laps.track") // keep the result, unless another or a newer map is chosen
            val key = track.name + track.lastModified()
            if (!out.exists() || !used.exists() || used.readText() != key) {
                Engine.report(rec, track, out)
                used.writeText(key)
            }
            val m = TrackMap(track)
            val q = LapReport.read(out)
            runCatching { Board.own(this, rec, m.name, q) } // your laps go on your leaderboard
            m to q
        }) { r ->
            r.onSuccess { (m, q) -> show(m, q, rec) }
                .onFailure {
                    page(
                        text(26f, words = "No lap times"),
                        text(16f, GREY, (it.message ?: "The recording could not be read.").replaceFirstChar { c -> c.uppercase() }),
                    )
                }
        }
    }

    private fun show(m: TrackMap, q: LapReport, rec: File) {
        val best = q.laps.firstOrNull { it.best }
        if (best == null) {
            page(
                text(26f, words = m.name),
                MapView(this, m),
                text(16f, GREY, "No full laps in this recording. A lap counts from one crossing of the finish line to the next."),
            )
            return
        }
        val (x, y) = q.line(best)
        val list = column()
        for (l in q.laps) {
            val color = if (l.best) AMBER else android.graphics.Color.WHITE
            list.addView(
                LinearLayout(this).apply {
                    setPadding(0, dp(6), 0, 0)
                    addView(text(18f, color, "Lap ${l.number}"), LinearLayout.LayoutParams(dp(84), -2))
                    addView(text(18f, color, lapTime(l.time)), LinearLayout.LayoutParams(dp(104), -2))
                    addView(text(15f, GREY, if (l.best) "Best" else "+%.2f".format(Locale.US, l.time - best.time)))
                }
            )
            list.addView(
                text(
                    14f,
                    GREY,
                    "Sectors " + l.sectors.joinToString("  ") { "%.2f".format(Locale.US, it) } + if (l.off) "\nPossibly off track" else "",
                )
            )
        }
        val tips =
            q.tips.take(5).joinToString("\n") {
                "Lap ${it.lap}, turn ${it.corner}: ${"%.2f".format(Locale.US, it.loss)} s lost. ${it.why.replaceFirstChar { c -> c.uppercase() }}."
            }
        page(
            text(26f, words = m.name),
            text(16f, GREY, "Best lap ${lapTime(best.time)}. Its line is shown on the map."),
            card(MapView(this, m, x, y)),
            card(text(20f, words = "Laps"), list),
            *(if (tips.isEmpty()) emptyArray() else arrayOf(card(text(20f, words = "Where time was lost"), text(15f, GREY, tips)))),
            *(q.ideal?.takeIf { it.gain >= 0.05 }?.let { i ->
                arrayOf(card(
                    text(20f, words = "The ideal line"),
                    text(
                        15f,
                        GREY,
                        "About %.1f s a lap: a %s lap is possible.".format(Locale.US, i.gain, lapTime(i.time)) +
                            i.turns.take(3).joinToString("") { (c, g) -> "\nTurn $c: %.2f s".format(Locale.US, g) },
                    ),
                ))
            } ?: emptyArray()),
            *(if (q.kerbs.isEmpty()) emptyArray()
            else
                arrayOf(card(
                    text(20f, words = "Kerb hits"),
                    text(15f, GREY, q.kerbs.entries.sortedByDescending { it.value }.take(5).joinToString("   ") { "Turn ${it.key} ×${it.value}" }),
                ))),
            button(if (Board.me(this) == null) "Compare with friends: make your driver profile" else "Leaderboard and share with friends", primary = true) {
                startActivity(Intent(this, app.tracklap.ui.BoardActivity::class.java).putExtra(app.tracklap.ui.BoardActivity.SHARE, rec.nameWithoutExtension))
            },
            text(
                13f,
                GREY,
                "\nCalculated from phone sensors, not an official timing system." +
                    if (q.converged) "" else " The result for this recording is less certain than usual.",
            ),
        )
    }
}
