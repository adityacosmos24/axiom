package app.tracklap

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/** Big live times, for a phone on the pit wall or a glance after the session. The driver listens; the phone stays in the pocket. */
class LiveActivity : Screen() {
    private lateinit var title: TextView
    private lateinit var clock: TextView
    private lateinit var delta: TextView
    private lateinit var times: TextView
    private lateinit var help: TextView
    private lateinit var ready: Button
    private lateinit var voice: Button
    private lateinit var calls: Button
    private lateinit var called: TextView
    private lateinit var track: Button
    private lateinit var list: LinearLayout
    private var shown: Any? = null
    private var speaker: Announcer? = null
    private var trouble: String? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        title = text(20f)
        clock =
            text(64f).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                fontFeatureSettings = "tnum"
            }
        delta = text(28f)
        times = text(20f)
        help = text(16f, GREY)
        list = column()
        ready = button("", primary = true) { record(if (RecorderService.status.on) RecorderService.STOP else RecorderService.READY) }
        voice =
            button("") {
                val next = Announcer.Mode.entries[(Announcer.mode(this).ordinal + 1) % 3]
                Announcer.mode(this, next)
                show()
            }
        track = button("") { pick() }
        called = text(20f, AMBER)
        calls =
            button("") {
                Announcer.calls(this, !Announcer.calls(this))
                show()
            }
        page(
            title,
            clock,
            delta,
            called,
            times,
            list,
            help,
            ready,
            voice,
            calls,
            button("Test the voice") {
                trouble = null
                val s =
                    speaker
                        ?: Announcer(this) { m ->
                                main.post {
                                    trouble = m
                                    show()
                                }
                            }
                            .also { speaker = it }
                s.say("Lap 3. 48.9. Best lap, by 0.4")
            },
            track,
        )
    }

    override fun onResume() {
        super.onResume()
        shown = null
        tick.run()
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(tick)
    }

    override fun onDestroy() {
        super.onDestroy()
        speaker?.close()
    }

    private val tick =
        object : Runnable {
            override fun run() {
                show()
                main.postDelayed(this, 60)
            }
        }

    private fun pick() {
        val maps = TrackMap.all(this)
        if (maps.isEmpty()) {
            say("Map a track first, on the first screen.")
            return
        }
        if (RecorderService.status.on) {
            say("Press Stop first, then change the track.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Which track?")
            .setItems((listOf("Choose automatically") + maps.map { it.name }).toTypedArray()) { _, i ->
                LiveSession.choose(this, if (i == 0) null else maps[i - 1].file.name)
                shown = null
            }
            .show()
    }

    private fun show() {
        val s = RecorderService.status
        val l = s.live
        val start = l?.start
        clock.text = if (start != null) lapTime(SystemClock.elapsedRealtimeNanos() / 1e9 - start).dropLast(1) else "0:00.0"
        clock.setTextColor(if (start != null) Color.WHITE else GREY)
        val d = l?.delta
        delta.text = if (d == null) " " else "%+.1f".format(Locale.US, d)
        delta.setTextColor(if (d != null && d < 0) GREEN else AMBER)
        called.text = l?.call ?: " "
        voice.text = Announcer.mode(this).label
        calls.text = if (Announcer.calls(this)) "Turn calls: on" else "Turn calls: off"
        ready.text = if (s.on) "Stop" else "Get ready"
        help.text =
            trouble
                ?: s.problem
                ?: if (!s.on)
                    "Tap Get ready, lock the phone and put it in your pocket. Times are spoken through your helmet headset or earphones."
                else if (l == null) "Waiting for you to drive on a mapped track."
                else if (start == null) "Timing starts at the finish line." else ""
        help.setTextColor(if (trouble != null || s.problem != null) AMBER else GREY)
        val key = Triple(l?.laps, l?.track, s.on)
        if (key == shown) return
        shown = key
        title.text = l?.track ?: "Live timer"
        track.text =
            "Track: " + (LiveSession.chosen(this)?.let { c -> TrackMap.all(this).firstOrNull { it.file.name == c }?.name } ?: "automatic")
        list.removeAllViews()
        val last = l?.laps?.lastOrNull()
        val best = l?.best
        times.text =
            if (last == null) ""
            else "Last ${if (last.good) lapTime(last.time) else "not timed"}   Best ${best?.let { lapTime(it.time) } ?: "none"}"
        for (q in l?.laps.orEmpty().reversed()) list.addView(
            text(
                16f,
                if (q == best) AMBER else GREY,
                "Lap ${q.number}   " +
                    if (!q.good) "Not timed, GPS was lost"
                    else
                        lapTime(q.time) +
                            "   " +
                            q.sectors.joinToString("  ") { "%.1f".format(Locale.US, it) } +
                            if (q.exact) "" else "   GPS only",
            )
        )
        if (last != null) list.addView(text(13f, GREY, "Live times. Open Laps on the recording afterwards for the most accurate ones."))
    }

    private companion object {
        val GREEN = Color.rgb(98, 200, 130)
    }
}
