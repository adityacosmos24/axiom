package app.tracklap

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale
import org.json.JSONObject

/** Practice tools: record on your own, map a track by walking, and check or share recordings. */
class ToolsActivity : Screen() {
    private lateinit var title: TextView
    private lateinit var detail: TextView
    private lateinit var sensors: TextView
    private lateinit var ready: Button
    private lateinit var now: Button
    private lateinit var list: LinearLayout
    private lateinit var tracks: LinearLayout
    private var maps = emptyList<TrackMap>()
    private var shown: List<String>? = null
    private val busy = HashSet<String>()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        title = text(28f)
        detail = text(16f, GREY)
        sensors = text(15f, GREY)
        list = column()
        ready = button("Get ready", primary = true) { record(if (RecorderService.status.on) RecorderService.STOP else RecorderService.READY) }
        now = button("Start recording now") { record(RecorderService.START) }
        tracks = column()
        page(
            title,
            detail,
            ready,
            now,
            sensors,
            button("Stop Android from closing the app") { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
            button("Live timer") { startActivity(Intent(this, LiveActivity::class.java)) },
            button("Leaderboard: you and your friends") { startActivity(Intent(this, app.tracklap.ui.BoardActivity::class.java)) },
            card(
                text(20f, words = "Tracks"),
                tracks,
                button("Map a new track") { startActivity(Intent(this, SurveyActivity::class.java)) },
            ),
            card(text(20f, words = "Recordings"), list),
        )
    }

    override fun onResume() {
        super.onResume()
        shown = null
        showTracks()
        refresh.run()
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(refresh)
    }

    private val refresh =
        object : Runnable {
            override fun run() {
                show(RecorderService.status)
                showFiles()
                main.postDelayed(this, 500)
            }
        }

    private fun show(s: Status) {
        title.text =
            if (!s.on) "Not recording"
            else if (s.survey != null) "Mapping a track"
            else if (s.recording) "Recording  %d:%02d".format(s.seconds / 60, s.seconds % 60) else "Ready"
        detail.text =
            s.problem
                ?: if (s.survey != null) "Tap Map a new track to carry on."
                else if (!s.on) "Tap Get ready, lock the phone and zip it into a tight pocket, best on your chest."
                else if (s.recording) "Stops by itself 3 minutes after you park."
                else "Stand still for 10 seconds, then drive. Recording starts by itself."
        detail.setTextColor(if (s.problem != null) AMBER else GREY)
        ready.text = if (s.on) "Stop" else "Get ready"
        now.visibility = if (s.recording) View.GONE else View.VISIBLE
        fun rate(k: Int, good: Int) =
            (s.rates[k] ?: 0).let { if (it == 0) "no data" else "$it per second" + if (it < good) ", slow" else "" }
        sensors.text =
            if (!s.on) ""
            else
                listOf(
                        "Accelerometer: ${rate(Chunks.ACCEL, 90)}",
                        "Gyroscope: ${rate(Chunks.GYRO, 90)}",
                        "Barometer: ${rate(Chunks.PRESSURE, 1)}",
                        "Magnetometer: ${rate(Chunks.MAGNET, 1)}",
                        "GPS: " +
                            (s.gpsAccuracy?.let { "±%.0f m, %.0f km/h".format(it, s.speed * 3.6f) }
                                ?: "searching. Wait outside, under open sky"),
                        "Satellites: ${s.satellites}" + if (s.dualFrequency) ", dual-frequency" else "",
                    )
                    .joinToString("\n")
    }

    private fun showFiles() {
        val files = RecorderService.sessions(this).listFiles { f -> f.extension == "trk" }?.sortedByDescending { it.name } ?: emptyList()
        val live = if (RecorderService.status.recording && RecorderService.status.survey == null) files.firstOrNull() else null
        val key = files.map { it.name + (it == live) + busy.contains(it.name) + report(it).exists() }
        if (key == shown) return
        shown = key
        list.removeAllViews()
        if (files.isEmpty()) list.addView(text(15f, GREY).apply { text = "None yet." })
        for (f in files) {
            list.addView(
                text(17f).apply {
                    text = f.name.take(10) + " " + f.name.substring(11, 16).replace('-', ':')
                    setPadding(0, dp(12), 0, 0)
                }
            )
            if (f == live) {
                list.addView(text(15f, AMBER).apply { text = "Recording now" })
                continue
            }
            list.addView(
                text(15f, GREY).apply { text = if (report(f).exists()) summary(report(f)) else "%.1f MB".format(f.length() / 1e6) }
            )
            list.addView(
                row(
                    button("Laps") { laps(f) },
                    button(if (f.name in busy) "Checking…" else "Check") { check(f) }.apply { isEnabled = f.name !in busy },
                    button("Share") { share(f) },
                    button("Delete") { delete(f) },
                )
            )
        }
    }

    private fun report(f: File) = File(f.path + ".check.json")

    private fun showTracks() {
        maps = TrackMap.all(this)
        tracks.removeAllViews()
        if (maps.isEmpty()) tracks.addView(text(15f, GREY, "Map a track once to see lap times."))
        for (m in maps) {
            tracks.addView(text(17f, words = m.name).apply { setPadding(0, dp(12), 0, 0) })
            tracks.addView(text(15f, GREY, "%.0f m long, %.1f m wide".format(Locale.US, m.length, m.width)))
            tracks.addView(
                row(
                    button("View") {
                        AlertDialog.Builder(this).setTitle(m.name).setView(MapView(this, m)).setPositiveButton("Close", null).show()
                    },
                    button("Delete") {
                        confirm("Delete the map of ${m.name}? You would have to walk the track again.", "Delete", "Keep") {
                            m.file.delete()
                            showTracks()
                        }
                    },
                )
            )
        }
    }

    private fun laps(f: File) {
        fun open(m: TrackMap) =
            startActivity(Intent(this, LapsActivity::class.java).putExtra("recording", f.name).putExtra("track", m.file.name))
        when (maps.size) {
            0 -> say("Map the track first. Tap Map a new track when the track is closed to karts.")
            1 -> open(maps[0])
            else ->
                AlertDialog.Builder(this)
                    .setTitle("Which track?")
                    .setItems(maps.map { it.name }.toTypedArray()) { _, i -> open(maps[i]) }
                    .show()
        }
    }

    private fun check(f: File) {
        busy += f.name
        later({ Engine.report(f, null, report(f)) }) { r ->
            busy -= f.name
            shown = null
            r.onFailure { say(it.message ?: "The recording could not be checked.") }
        }
    }

    private fun summary(f: File): String =
        runCatching {
                val j = JSONObject(f.readText())
                val hz = { k: String -> j.getJSONObject(k).getDouble("per_second") }
                val s = j.getDouble("duration_s").toInt()
                val head =
                    "%d:%02d, motion %.0f per second, GPS %.1f per second"
                        .format(Locale.US, s / 60, s % 60, minOf(hz("accelerometer"), hz("gyroscope")), hz("gps"))
                val gap =
                    maxOf(
                        j.getJSONObject("accelerometer").getDouble("longest_gap_s"),
                        j.getJSONObject("gyroscope").getDouble("longest_gap_s"),
                    )
                val p = j.optJSONObject("path")
                head +
                    (if (gap > .05) "\nLongest motion gap: %.2f s".format(Locale.US, gap) else "") +
                    "\n" +
                    if (p != null)
                        "%.2f km, top speed %.0f km/h, expected position error ±%.1f m without a track map"
                            .format(
                                Locale.US,
                                p.getDouble("distance_m") / 1000,
                                p.getDouble("top_speed_kmh"),
                                p.getDouble("mean_position_sd_m"),
                            )
                    else "Path not solved: ${j.optString("path_error")}"
            }
            .getOrElse { "Could not read the check result" }

    private fun share(f: File) =
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND)
                    .setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(this, "$packageName.files", f))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                "Share recording",
            )
        )

    private fun delete(f: File) =
        confirm("Delete this recording? It cannot be recovered.", "Delete", "Keep") {
            for (e in listOf(".check.json", ".laps.json", ".laps.track")) File(f.path + e).delete()
            f.delete()
            shown = null
        }
}
