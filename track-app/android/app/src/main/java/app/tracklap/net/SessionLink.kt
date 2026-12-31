package app.tracklap.net

import android.content.Context
import android.util.Log
import app.tracklap.Live
import app.tracklap.LiveSession
import app.tracklap.RecorderService
import app.tracklap.TrackMap
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * Ties the recorder to a session on the server: the session's track is the one timed, live timing goes to the server about once a second
 * (for the pit wall and friends), and the recording is uploaded when the driver finishes.
 */
object SessionLink {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var sent = 0L

    fun current(c: Context) = c.getSharedPreferences("link", Context.MODE_PRIVATE).getString("session", null)

    private fun since(c: Context) = c.getSharedPreferences("link", Context.MODE_PRIVATE).getLong("since", 0)

    /** Before driving: the session's track becomes the one timed. */
    suspend fun prepare(c: Context, session: String, trackId: String, trackName: String) {
        val map = Api.get(c).trackMap(trackId)
        val f = File(RecorderService.tracks(c).apply { mkdirs() }, "session-$trackId.json")
        f.writeText(map)
        // the phone's own copy of the same track, when it has one: one Aruani Grid, not two
        val own = TrackMap.files(c).firstOrNull { !it.name.startsWith("session-") && TrackMap.name(it) == TrackMap.name(f) }
        LiveSession.choose(c, (own ?: f).name)
        c.getSharedPreferences("link", Context.MODE_PRIVATE)
            .edit()
            .putString("session", session)
            .putLong("since", System.currentTimeMillis())
            .apply()
        Log.i("SessionLink", "ready for $session at $trackName")
        follow(c)
    }

    /** Called by the live timer when something changes. */
    fun live(c: Context, v: Live?, speed: Float, along: Double? = null, t: Double? = null) {
        val s = current(c) ?: return
        val now = System.currentTimeMillis()
        if (v == null || now - sent < 1000) return
        sent = now
        val j =
            JSONObject()
                .put("lap", v.laps.size + (if (v.start != null) 1 else 0))
                .put("speed", speed.toDouble())
                .put("best", v.best?.time ?: JSONObject.NULL)
                .put("last", v.laps.lastOrNull()?.time ?: JSONObject.NULL)
                .put("delta", v.delta ?: JSONObject.NULL)
                .put("laps", JSONArray(v.laps.map { it.time }))
                .put("along", along ?: JSONObject.NULL) // 0 at the finish line, round to 1
                .put("running", if (t != null && v.start != null) t - v.start else JSONObject.NULL) // this lap so far, seconds
                .put("track", v.track)
        scope.launch { runCatching { Api.get(c).live(s, j) }.onFailure { Log.w("SessionLink", "live: ${it.message}") } }
    }

    /** After driving: stop the recorder and upload what was recorded since getting ready. Returns a message for the driver. */
    suspend fun finish(c: Context): String {
        val s = current(c) ?: return "Not in a session."
        RecorderService.send(c, RecorderService.STOP)
        delay(2500) // the recorder saves its last second
        val files =
            RecorderService.sessions(c)
                .listFiles { f -> f.extension == "trk" && f.lastModified() >= since(c) - 5000 }
                ?.sortedBy { it.lastModified() } ?: emptyList()
        val f = files.maxByOrNull { it.length() } ?: return "Nothing was recorded. Did you drive with the app ready?"
        Api.get(c).upload(s, f)
        clear(c)
        return "Uploaded ${"%.1f".format(f.length() / 1e6)} MB. Your results are being worked out."
    }

    private var following: Job? = null

    /** What following the race last did, for the race screen; null when there is nothing to say. */
    @Volatile var note: String? = null
        private set

    /**
     * While this phone is on a race's grid, it follows the race by itself: recording from the moment the host starts it, and stopping
     * and uploading the laps when the host ends it. Nothing to tap with a phone zipped in a pocket.
     */
    fun follow(c: Context) {
        val app = c.applicationContext
        if (current(app) == null || following?.isActive == true) return
        following =
            scope.launch {
                var started = false
                while (isActive) {
                    val s = current(app) ?: break
                    val st = runCatching { Api.get(app).session(s).optString("status") }.getOrNull()
                    if (st == "live" && !started) {
                        started = true
                        if (!RecorderService.status.recording) RecorderService.send(app, RecorderService.START)
                        note = "The race is on: recording"
                    }
                    if (st == "finished") {
                        val r = runCatching { finish(app) }
                        if (r.isSuccess) {
                            note = r.getOrNull()
                            clear(app) // also when nothing was recorded: the race is over
                            break
                        }
                        note = "Couldn't upload yet: trying again"
                    }
                    delay(if (st == null) 6000 else 3000)
                }
            }
    }

    fun clear(c: Context) {
        c.getSharedPreferences("link", Context.MODE_PRIVATE).edit().clear().apply()
        LiveSession.choose(c, null)
    }
}
