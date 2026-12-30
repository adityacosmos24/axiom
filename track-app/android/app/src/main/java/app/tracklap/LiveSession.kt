package app.tracklap

import android.content.Context
import android.location.Location
import android.os.Handler
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Live timing inside the recorder. GPS notices the end of a lap; the accuracy engine then works through the last lap with every sensor, and
 * its time is the one spoken. Runs on the recorder's thread, apart from the engine itself.
 */
class LiveSession(private val context: Context, private val handler: Handler, private val changed: () -> Unit) {
    companion object {
        private const val BEFORE = 25.0
        private const val KEEP = 330.0 // seconds of recording
        private const val PATIENCE = 4000L // then say the GPS time

        /** File name of the track to time, or null to pick the one being driven on. */
        fun chosen(c: Context): String? = c.getSharedPreferences("app", Context.MODE_PRIVATE).getString("live_track", null)

        fun choose(c: Context, name: String?) =
            c.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putString("live_track", name).apply()
    }

    private val work = Executors.newSingleThreadExecutor { r -> Thread(r, "refine") }
    private var maps = emptyList<TrackMap>()
    private var map: TrackMap? = null
    private var timer: LiveTimer? = null
    private var voice: Announcer? = null
    private var course = Course()
    private var codriver: Codriver? = null
    private var checked = 0.0
    private var call: String? = null
    private var shift = 0.0 to 0.0
    private var delay = 0.0
    private val recent = ArrayDeque<Pair<Double, ByteArray>>()

    fun begin() {
        val only = chosen(context)
        val all = TrackMap.all(context)
        maps = all.filter { it.file.name == only }.ifEmpty { all }
        map = null
        timer = null
        course = Course()
        shift = 0.0 to 0.0
        delay = 0.0
        recent.clear()
        if (maps.isNotEmpty() && (Announcer.mode(context) != Announcer.Mode.OFF || Announcer.calls(context))) voice = Announcer(context)
    }

    fun end() {
        timer = null
        map = null
        codriver = null
        call = null
        shift = 0.0 to 0.0
        delay = 0.0
        recent.clear()
        voice?.close()
        voice = null
    }

    /** A motion reading at [t]: time to check for a turn call, about 20 times a second, between GPS fixes. */
    fun motion(t: Double) {
        if (t - checked < 0.05) return
        checked = t
        // a GPS position is [delay] seconds old when it arrives, by the engine's measure: carry it on to now
        val c = codriver ?: return
        val now = timer ?: return
        val (raw, _) = now.position(t + delay) ?: return
        val s = onTrack(now, raw)
        // the kart's own speed, not speed along the centre line: that runs high on the inside of a corner, and the call is for the straight
        // after it
        val rate = now.speed
        val corner = c.at(t, s, rate, now.track.length) ?: return
        call = corner.call
        Log.i(
            "LiveTimer",
            "call ${corner.number} at $t s=${"%.1f".format(s)} rate=${"%.2f".format(rate)} ${c.explain(corner, s, rate, now.track.length)}: ${corner.call}",
        )
        if (Announcer.calls(context)) voice?.call(corner.call)
        changed()
    }

    fun close() {
        end()
        work.shutdown()
    }

    /** [t]: when the chunk was completed. */
    fun chunk(t: Double, b: ByteArray) {
        if (maps.isEmpty()) return
        recent.addLast(t to b)
        while (t - recent.first().first > KEEP) recent.removeFirst()
    }

    fun fix(l: Location, flush: () -> Unit) {
        val any = maps.firstOrNull() ?: return
        val t = l.elapsedRealtimeNanos / 1e9
        val (ax, ay) = (map ?: any).live.local(l.latitude, l.longitude)
        val (vx, vy) =
            course.fix(t, ax, ay, l.speed.toDouble(), if (l.hasBearing()) Math.toRadians(l.bearing.toDouble()) else null) ?: return
        if (timer == null) {
            if (l.speed < AutoRecorder.MOVING) return
            map =
                maps
                    .mapNotNull { m ->
                        val (x, y) = m.live.local(l.latitude, l.longitude)
                        m.live.find(x, y, vx, vy)?.let { m to it.outside }
                    }
                    .filter { it.second < 15 }
                    .minByOrNull { it.second }
                    ?.first ?: return
            timer = LiveTimer(map!!.live)
            course = Course() // positions are now measured from this track
            codriver = runCatching { Engine.codriver(map!!.file) }.onFailure { Log.w("LiveTimer", "corners: ${it.message}") }.getOrNull()
        }
        val now = timer!!
        val (x, y) = now.track.local(l.latitude, l.longitude)
        val events = now.fix(t, x, y, vx, vy)
        val along = now.position(t)?.let { (raw, _) -> onTrack(now, raw).also { codriver?.learn(it, now.speed, now.track.length) } }
        // for the pit wall, when in a session; at most once a second
        app.tracklap.net.SessionLink.live(context, view(), l.speed, along?.let { it / now.track.length }, t)
        if (events.isEmpty()) return
        for (e in events) when (e) {
            is LiveTimer.Started -> say("Timing started")
            is LiveTimer.Sector -> if (Announcer.mode(context) == Announcer.Mode.ALL) say(Words.sector(e.number, e.time, e.gain))
            is LiveTimer.Finished -> {
                flush()
                finished(now, e)
            }
        }
        changed()
    }

    /**
     * Where the kart really is, metres round the lap. Lap times ignore a fixed GPS error, as it cancels out; turn calls cannot, as it moves
     * positions along the track by different amounts each way round.
     */
    private fun onTrack(now: LiveTimer, raw: Double) = (raw - now.track.along(raw, shift.first, shift.second)).mod(now.track.length)

    private fun say(words: String) {
        Log.i("LiveTimer", words)
        if (Announcer.mode(context) != Announcer.Mode.OFF) voice?.say(words)
    }

    private fun finished(now: LiveTimer, e: LiveTimer.Finished) {
        var told = false
        val n = e.lap.number
        fun tell() {
            if (told || timer !== now) return
            told = true
            val l = now.laps[n - 1]
            say(Words.lap(l, now.gain(l)))
            changed()
        }
        if (!e.lap.good || recent.isEmpty() || recent.first().first > e.lap.start - 5) {
            tell()
            return
        }
        val out = ByteArrayOutputStream()
        for ((t, b) in recent) if (t > e.lap.start - BEFORE) out.write(b)
        val file = map!!.file
        handler.postDelayed(::tell, PATIENCE)
        work.execute {
            val began = System.nanoTime()
            val got =
                runCatching { Engine.laps(out.toByteArray(), file) }.onFailure { Log.w("LiveTimer", "engine: ${it.message}") }.getOrNull()
            val r = got?.laps?.minByOrNull { kotlin.math.abs(it.first - e.lap.time) }
            handler.post {
                val used = timer === now && r != null && now.refine(n, r.first, r.second)
                if (used) {
                    got?.shift?.takeIf { kotlin.math.hypot(it.first, it.second) < 15 }?.let { shift = it }
                    codriver?.learn(got!!.profile, now.track.length)
                    delay = got.delay.coerceIn(0.0, 0.5)
                }
                Log.i(
                    "LiveTimer",
                    "lap $n gps ${lapTime(e.lap.time)} engine ${r?.let { lapTime(it.first) }} used $used shift ${"%.1f, %.1f".format(shift.first, shift.second)} in ${(System.nanoTime() - began) / 1_000_000} ms",
                )
                tell()
                changed()
            }
        }
    }

    fun view(): Live? = timer?.let { Live(map!!.name, it.lapStart, it.laps.toList(), it.best, it.delta, call) }
}
