package app.tracklap

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.Locale

/** What has been walked so far, worked out from the buttons pressed. */
data class Progress(val open: String?, val left: Int, val right: Int) {
    companion object {
        fun of(marks: List<String>): Progress {
            var open: String? = null
            var l = 0
            var r = 0
            for (m in marks) when (m) {
                "left",
                "right" -> open = m
                "cancel" -> open = null
                "end" -> {
                    if (open == "left") l++ else if (open == "right") r++
                    open = null
                }
            }
            return Progress(open, l, r)
        }
    }
}

/** Guides someone round both edges of a track, then makes the map. The survey keeps running if this screen closes. */
class SurveyActivity : Screen() {
    private lateinit var title: TextView
    private lateinit var help: TextView
    private lateinit var gps: TextView
    private lateinit var name: EditText
    private lateinit var width: EditText
    private lateinit var first: Button
    private lateinit var second: Button
    private lateinit var third: Button
    private lateinit var preview: LinearLayout
    private var making = false
    private var draft: File? = null
    private var since = 0L
    private var lastMarks = 0
    private val memory by lazy { getSharedPreferences("survey", MODE_PRIVATE) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        title = text(26f)
        help = text(16f, GREY)
        gps = text(15f, GREY)
        name =
            EditText(this).apply {
                hint = "Track name"
                setText(memory.getString("name", ""))
                maxLines = 1
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            }
        width =
            EditText(this).apply {
                hint = "Width in metres, only if measured"
                setText(memory.getString("width", ""))
                maxLines = 1
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            }
        first = button("") {}
        second = button("") {}
        third = button("") {}
        preview = column()
        page(title, help, name, width, first, second, third, gps, preview)
    }

    override fun onResume() {
        super.onResume()
        refresh.run()
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(refresh)
        memory.edit().putString("name", name.text.toString()).putString("width", width.text.toString()).apply()
    }

    private val refresh =
        object : Runnable {
            override fun run() {
                show()
                main.postDelayed(this, 300)
            }
        }

    private fun set(b: Button, label: String?, on: Boolean = true, click: () -> Unit = {}) {
        b.visibility = if (label == null) View.GONE else View.VISIBLE
        b.isEnabled = on
        if (label != null) {
            b.text = label
            b.setOnClickListener { click() }
        }
    }

    private fun mark(what: String) {
        RecorderService.mark(this, what)
        for (b in listOf(first, second, third)) b.isEnabled = false
    }

    private fun show() {
        val s = RecorderService.status
        val p = Progress.of(s.marks)
        val live = s.survey != null
        name.visibility = if (live || draft != null) View.GONE else View.VISIBLE
        width.visibility = name.visibility
        if (s.marks.size != lastMarks || since == 0L) {
            lastMarks = s.marks.size
            since = System.currentTimeMillis()
        }
        gps.text =
            if (!live) s.problem ?: ""
            else
                s.problem
                    ?: s.gpsAccuracy?.let { "GPS ±%.0f m, %d satellites".format(it, s.satellites) }
                    ?: "Waiting for GPS. Stay under open sky."
        if (making) {
            title.text = "Making the map…"
            help.text = "This takes a few seconds."
            set(first, null)
            set(second, null)
            set(third, null)
            return
        }
        if (draft != null) return
        if (!live) {
            title.text = "Map a new track"
            help.text =
                "You will go once round the left edge and once round the right edge, always in the driving direction. Only do this when the track is closed to karts.\n\nHold the phone steady at your chest and stay right on the edge of the track. Walking is best. Doing each edge twice makes a better map."
            set(first, "Start") { start() }
            set(second, null)
            set(third, null)
            return
        }
        val settled = s.gpsAccuracy != null && s.seconds >= 10
        if (p.open != null) {
            title.text = if (p.open == "left") "Left edge" else "Right edge"
            help.text =
                "Follow the ${p.open} edge all the way round in the driving direction. Back at the finish line, stand still at the same spot and press the button."
            set(first, "Back at the finish line", System.currentTimeMillis() - since > 20_000) { mark("end") }
            set(second, "I am at a sector line") { mark("sector") }
            set(third, "Start this edge again") { mark("cancel") }
            return
        }
        val done = p.left > 0 && p.right > 0
        title.text = if (p.left == 0) "Go to the finish line" else if (p.right == 0) "Now the right edge" else "Both edges done"
        help.text =
            when {
                p.left == 0 ->
                    "Stand on the left edge at the finish line, looking in the driving direction. Stand still for 10 seconds, then press the button and go."
                p.right == 0 -> "Cross to the right edge at the finish line. Stand still for 10 seconds, then press the button and go."
                else -> "Make the map now, or go round again for a better one. Laps so far: ${p.left} left, ${p.right} right."
            }
        when {
            p.left == 0 -> {
                set(first, "Start left edge", settled) { mark("left") }
                set(second, null)
            }
            p.right == 0 -> {
                set(first, "Start right edge", settled) { mark("right") }
                set(second, "Left edge again", settled) { mark("left") }
            }
            else -> {
                set(first, "Make the map") { make(s.survey) }
                set(second, "Left edge again", settled) { mark("left") }
            }
        }
        if (done) set(third, "Right edge again", settled) { mark("right") } else set(third, "Stop") { stop() }
    }

    private fun start() {
        if (name.text.isBlank()) {
            say("Give the track a name first.")
            return
        }
        val w = width.text.toString()
        if (w.isNotBlank() && (w.toDoubleOrNull() ?: 0.0) !in 2.0..40.0) {
            say("The width must be between 2 and 40 metres. Leave it empty if you did not measure it.")
            return
        }
        if (RecorderService.status.recording) {
            say("Stop the current recording first.")
            return
        }
        memory.edit().putString("name", name.text.toString().trim()).putString("width", w).apply()
        record(RecorderService.SURVEY)
    }

    private fun stop() =
        confirm("Stop mapping this track? The edges walked so far will not be used.", "Stop", "Keep going") {
            RecorderService.send(this, RecorderService.STOP)
        }

    /** The survey keeps recording until the map is accepted, so a bad edge can simply be walked again. */
    private fun make(survey: File) {
        making = true
        show()
        val f = File(cacheDir, "draft.json")
        val label = memory.getString("name", null) ?: "Track"
        val w = memory.getString("width", "")?.toDoubleOrNull() ?: 0.0
        later({
            Thread.sleep(1500)
            Engine.survey(survey, label, w, f)
            TrackMap(f)
        }) { r ->
            making = false
            r.onFailure { say(it.message ?: "The map could not be made.") }.onSuccess { offer(f, it) }
        }
    }

    private fun offer(f: File, m: TrackMap) {
        draft = f
        title.text = m.name
        help.text =
            "%.0f m long, %.1f m wide on average. Does the shape look right? The white line is the finish."
                .format(Locale.US, m.length, m.width)
        preview.removeAllViews()
        preview.addView(MapView(this, m))
        set(first, "Save this track") {
            val to =
                File(
                    RecorderService.tracks(this).apply { mkdirs() },
                    RecorderService.status.survey?.nameWithoutExtension.orEmpty().ifEmpty { "track-${System.currentTimeMillis()}" } +
                        ".json",
                )
            f.copyTo(to, true)
            memory.edit().clear().apply()
            name.setText("")
            width.setText("")
            RecorderService.send(this, RecorderService.STOP)
            finish()
        }
        set(second, "Improve it with another lap") {
            draft = null
            preview.removeAllViews()
            show()
        }
        set(third, null)
    }
}
