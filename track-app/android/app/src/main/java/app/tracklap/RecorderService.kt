package app.tracklap

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssMeasurementRequest
import android.location.GnssMeasurementsEvent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import org.json.JSONObject

/** What the screen shows. A new copy is published about once a second. */
data class Status(
    val on: Boolean = false,
    val recording: Boolean = false,
    val seconds: Long = 0,
    val speed: Float = 0f,
    val gpsAccuracy: Float? = null,
    val satellites: Int = 0,
    val dualFrequency: Boolean = false,
    val rates: Map<Int, Int> = emptyMap(),
    val worstGapMs: Long = 0,
    val problem: String? = null,
    /** Set while mapping a track: the file, and the buttons pressed so far. */
    val survey: File? = null,
    val marks: List<String> = emptyList(),
    val live: Live? = null,
)

/** The live timer, ready to show. Times are seconds; [start] is on the phone's since-boot clock. */
data class Live(
    val track: String,
    val start: Double?,
    val laps: List<LiveTimer.Lap>,
    val best: LiveTimer.Lap?,
    val delta: Double?,
    val call: String? = null,
)

/**
 * Records every sensor while the phone is locked in a pocket. All readings arrive on one background thread, so nothing here needs locks.
 * Times are nanoseconds on the phone's "since boot" clock for every sensor and for GPS.
 */
class RecorderService : Service(), SensorEventListener, LocationListener {
    companion object {
        const val READY = "ready"
        const val START = "start"
        const val STOP = "stop"
        const val SURVEY = "survey"
        const val MARK = "mark"
        private const val CHANNEL = "recording"
        private const val NOTE = 1
        @Volatile
        var status = Status()
            internal set

        fun sessions(c: Context) = File(c.filesDir, "sessions").also { Bundled.demos(c.applicationContext ?: c, it) }

        fun surveys(c: Context) = File(c.filesDir, "surveys")

        fun tracks(c: Context) = File(c.filesDir, "tracks").also { Bundled.install(c.applicationContext ?: c, it) }

        fun mark(c: Context, what: String) {
            c.startService(Intent(c, RecorderService::class.java).setAction(MARK).putExtra("what", what))
        }

        fun send(c: Context, action: String) {
            val i = Intent(c, RecorderService::class.java).setAction(action)
            if (action == STOP) c.startService(i) else c.startForegroundService(i)
        }

        /** Random name for this phone's driver. Not linked to any account. */
        fun racerId(c: Context): String {
            val p = c.getSharedPreferences("app", MODE_PRIVATE)
            return p.getString("racer", null) ?: UUID.randomUUID().toString().also { p.edit().putString("racer", it).apply() }
        }
    }

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var sensors: SensorManager
    private lateinit var locations: LocationManager
    private lateinit var wake: PowerManager.WakeLock
    private lateinit var file: SessionFile
    private lateinit var auto: AutoRecorder
    private lateinit var chunks: Chunks
    private var survey: File? = null
    private var surveying = false
    private val marks = ArrayList<String>()
    @Volatile private var on = false
    private var problem: String? = null
    private val shift = HashMap<Int, Long>()
    private val bias = HashMap<Int, FloatArray>()
    private val last = HashMap<Int, Long>()
    private val count = HashMap<Int, Int>()
    private var gap = 0L
    private var startedAt = 0L
    private var fix: Location? = null
    private var satellites = 0
    private var dual = false
    private var shownRecording: Boolean? = null

    private val live by lazy { LiveSession(this, handler) { publish() } }
    private var external: ExternalGps? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        thread = HandlerThread("sensors", Process.THREAD_PRIORITY_URGENT_AUDIO).apply { start() }
        handler = Handler(thread.looper)
        sensors = getSystemService(SensorManager::class.java)
        locations = getSystemService(LocationManager::class.java)
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tracklap:recording")
        file =
            SessionFile(::newSession) { m ->
                handler.post {
                    problem = m
                    auto.finish()
                    publish()
                }
            }
        auto = AutoRecorder(file)
        app.tracklap.net.SessionLink.follow(this) // on a race's grid: follow it again after Android restarted the app
        chunks = Chunks {
            auto.chunk(it)
            if (!surveying) live.chunk(SystemClock.elapsedRealtimeNanos() / 1e9, it)
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) {
            STOP -> handler.post(::turnOff)
            MARK -> {
                val at = SystemClock.elapsedRealtimeNanos()
                val what = i.getStringExtra("what") ?: return START_NOT_STICKY
                if (!on) stopSelf(id)
                else
                    handler.post {
                        if (surveying) {
                            chunks.bytes(Chunks.MARK, at, what.toByteArray())
                            chunks.flush()
                            marks += what
                            publish()
                        }
                    }
            }
            READY,
            START,
            SURVEY -> {
                try {
                    if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE, note(false), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                    else startForeground(NOTE, note(false))
                } catch (e: RuntimeException) {
                    status = Status(problem = "Android did not allow recording. Allow precise location, then try again.")
                    stopSelf()
                    return START_NOT_STICKY
                }
                val action = i.action
                handler.post {
                    if (turnOn() && action != READY) {
                        auto.time(SystemClock.elapsedRealtimeNanos())
                        if (action == SURVEY && !surveying) {
                            chunks.flush()
                            auto.finish()
                            surveying = true
                            marks.clear()
                            auto.start(true, 3 * 60 * AutoRecorder.MINUTE)
                        } else auto.start(true)
                    }
                    publish()
                }
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    @SuppressLint(
        "MissingPermission",
        "WakelockTimeout",
    ) // the screen asks for location first; a refusal is caught below. The lock ends with the service.
    private fun turnOn(): Boolean {
        if (on) return true
        problem = null
        if (filesDir.usableSpace < 300_000_000) {
            problem = "Less than 300 MB of free storage. Free some space first."
            turnOff()
            return false
        }
        // Uncalibrated versions never jump in the middle of a session; the engine works out the remaining error itself.
        val a = pick(Sensor.TYPE_ACCELEROMETER_UNCALIBRATED, Sensor.TYPE_ACCELEROMETER)
        val g = pick(Sensor.TYPE_GYROSCOPE_UNCALIBRATED, Sensor.TYPE_GYROSCOPE)
        if (a == null || g == null) {
            problem = "This phone has no gyroscope or accelerometer, so it cannot record a session."
            turnOff()
            return false
        }
        try {
            if (Build.VERSION.SDK_INT >= 31)
                locations.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    LocationRequest.Builder(0).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).setMinUpdateIntervalMillis(0).build(),
                    handler::post,
                    this,
                )
            else locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0f, this, thread.looper)
            if (Build.VERSION.SDK_INT >= 31)
                locations.registerGnssMeasurementsCallback(
                    GnssMeasurementRequest.Builder().setFullTracking(true).build(),
                    handler::post,
                    raw,
                )
            else locations.registerGnssMeasurementsCallback(raw, handler)
        } catch (e: SecurityException) {
            problem = "Precise location is needed to record a session."
            turnOff()
            return false
        } catch (e: IllegalArgumentException) {
            problem = "This phone has no GPS receiver."
            turnOff()
            return false
        }
        on = true
        wake.acquire()
        live.begin()
        external =
            ExternalGps(this, { l -> handler.post { onLocationChanged(l) } }) { p -> handler.post { problem = p } }
                .also { it.start() } // a Bluetooth receiver, if one is chosen
        for (s in listOf(a, g)) sensors.registerListener(this, s, 5_000, 50_000, handler)
        for (s in listOfNotNull(pick(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED, Sensor.TYPE_MAGNETIC_FIELD))) sensors.registerListener(
            this,
            s,
            20_000,
            100_000,
            handler,
        )
        pick(Sensor.TYPE_PRESSURE)?.let { sensors.registerListener(this, it, 100_000, 200_000, handler) }
        handler.postDelayed(tick, 1000)
        return true
    }

    private fun pick(vararg types: Int): Sensor? = types.asSequence().mapNotNull { sensors.getDefaultSensor(it) }.firstOrNull()

    private fun turnOff() {
        handler.removeCallbacks(tick)
        sensors.unregisterListener(this)
        locations.removeUpdates(this)
        locations.unregisterGnssMeasurementsCallback(raw)
        external?.stop()
        external = null
        chunks.flush()
        auto.finish()
        on = false
        surveying = false
        survey = null
        live.end()
        if (wake.isHeld) wake.release()
        status = Status(problem = problem)
        // the recording is closed: save it to the account (signed in), which also puts it in the race it was made in
        val c = applicationContext
        android.os.Handler(mainLooper).postDelayed({ app.tracklap.net.Sync.now(c) }, 3000)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.post { if (on) turnOff() }
        thread.quitSafely()
        thread.join(3000)
        file.shutdown()
        live.close()
    }

    private val tick =
        object : Runnable {
            override fun run() {
                if (!on) return
                if (!auto.time(SystemClock.elapsedRealtimeNanos())) {
                    problem = "Switched off after an hour without driving."
                    turnOff()
                    return
                }
                val now = SystemClock.elapsedRealtimeNanos()
                if (problem == null && last[Chunks.GYRO]?.let { now - it > 5 * AutoRecorder.SECOND } == true)
                    problem = "The motion sensors stopped sending data."
                if (surveying && auto.state == AutoRecorder.State.WAITING) {
                    problem = "The survey ended after three hours."
                    turnOff()
                    return
                }
                publish()
                handler.postDelayed(this, 1000)
            }
        }

    private fun publish() {
        if (!on) return
        val rec = auto.state == AutoRecorder.State.RECORDING
        val now = SystemClock.elapsedRealtimeNanos()
        status =
            Status(
                true,
                rec,
                if (rec) (now - startedAt) / AutoRecorder.SECOND else 0,
                fix?.speed ?: 0f,
                fix?.takeIf { now - it.elapsedRealtimeNanos < 5 * AutoRecorder.SECOND }?.accuracy,
                satellites,
                dual,
                HashMap(count),
                gap / 1_000_000,
                problem,
                survey,
                marks.toList(),
                if (surveying) null else live.view(),
            )
        count.clear()
        if (rec != shownRecording) {
            shownRecording = rec
            getSystemService(NotificationManager::class.java).notify(NOTE, note(rec))
        }
    }

    private fun note(recording: Boolean): Notification {
        val open = PendingIntent.getActivity(
                this,
                0,
                Intent(this, if (app.tracklap.net.Api.get(this).signedIn) MainActivity::class.java else app.tracklap.ui.PracticeActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val stop =
            PendingIntent.getService(this, 1, Intent(this, RecorderService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.icon)
            .setOngoing(true)
            .setContentIntent(open)
            .setContentTitle(
                if (surveying) "Mapping a track" else if (recording) "Recording your session" else "Ready. Recording starts when you drive"
            )
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun newSession(): Pair<File, ByteArray> {
        startedAt = SystemClock.elapsedRealtimeNanos()
        gap = 0
        val id = UUID.randomUUID().toString()
        val info =
            JSONObject()
                .put("racer_id", racerId(this))
                .put("session_id", id)
                .put("app", BuildConfig.VERSION_NAME)
                .put("phone", "${Build.MANUFACTURER} ${Build.MODEL}")
                .put("android", Build.VERSION.SDK_INT)
        val used = JSONObject()
        for (t in
            listOf(
                Sensor.TYPE_ACCELEROMETER_UNCALIBRATED,
                Sensor.TYPE_GYROSCOPE_UNCALIBRATED,
                Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED,
                Sensor.TYPE_PRESSURE,
            )) sensors.getDefaultSensor(t)?.let { used.put(it.stringType.substringAfterLast('.'), "${it.vendor} ${it.name}") }
        lateinit var first: ByteArray
        Chunks { first = it }
            .apply {
                bytes(Chunks.META, startedAt, info.put("sensors", used).toString().toByteArray())
                flush()
            }
        return File(
                if (surveying) surveys(this) else sessions(this),
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")) + "_" + id.take(8) + ".trk",
            )
            .also { survey = if (surveying) it else null } to first
    }

    /** Most phones stamp sensor readings with the "since boot" clock, but some use another one. Work out the difference once. */
    private fun time(type: Int, stamp: Long): Long =
        stamp +
            shift.getOrPut(type) {
                val boot = SystemClock.elapsedRealtimeNanos()
                val up = System.nanoTime()
                when {
                    kotlin.math.abs(boot - stamp) < AutoRecorder.SECOND -> 0L
                    kotlin.math.abs(up - stamp) < AutoRecorder.SECOND -> boot - up
                    else -> boot - stamp
                }
            }

    override fun onSensorChanged(e: SensorEvent) {
        if (!on) return
        val type = e.sensor.type
        val t = time(type, e.timestamp)
        val v = e.values
        val kind =
            when (type) {
                Sensor.TYPE_ACCELEROMETER,
                Sensor.TYPE_ACCELEROMETER_UNCALIBRATED -> Chunks.ACCEL
                Sensor.TYPE_GYROSCOPE,
                Sensor.TYPE_GYROSCOPE_UNCALIBRATED -> Chunks.GYRO
                Sensor.TYPE_PRESSURE -> Chunks.PRESSURE
                else -> Chunks.MAGNET
            }
        last.put(kind, t)?.let { if (kind <= Chunks.GYRO && t - it > gap) gap = t - it }
        count.merge(kind, 1, Int::plus)
        if (kind == Chunks.PRESSURE) {
            chunks.pressure(t, v[0])
            return
        }
        // uncalibrated sensors also report the phone's own estimate of their error: remove the first one, and keep it fixed
        val b = bias.getOrPut(type) { if (v.size >= 6) floatArrayOf(v[3], v[4], v[5]) else FloatArray(3) }
        chunks.vector(kind, t, v[0] - b[0], v[1] - b[1], v[2] - b[2])
        if (kind == Chunks.ACCEL && !surveying) live.motion(t / 1e9)
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onLocationChanged(l: Location) {
        if (!on || !l.hasAccuracy()) return
        if (l.provider != "external" && external?.active() == true)
            return // one GPS stream per recording: the receiver's, while it delivers
        val t = l.elapsedRealtimeNanos
        fix = l
        count.merge(Chunks.GPS, 1, Int::plus)
        // Without a speed or direction only the position is used: the huge speed error tells the engine to ignore the rest.
        val moving = l.hasSpeed() && (l.hasBearing() || l.speed < 0.2f)
        chunks.gps(
            t,
            l.latitude,
            l.longitude,
            if (l.hasAltitude()) l.altitude else 0.0,
            l.speed,
            l.bearing,
            l.accuracy,
            if (!moving) 1000f else if (l.hasSpeedAccuracy()) l.speedAccuracyMetersPerSecond else 0f,
        )
        chunks.clock(t, l.time)
        if (l.hasSpeed() && l.accuracy < 30) auto.fix(t, l.speed)
        if (!surveying && l.accuracy < 30 && l.hasSpeed()) live.fix(l) { chunks.flush() }
    }

    @Deprecated("Needed by Android 9 and older") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}

    override fun onProviderEnabled(p: String) {
        problem = null
    }

    override fun onProviderDisabled(p: String) {
        problem = "Location is switched off in the phone's settings."
    }

    private val raw =
        object : GnssMeasurementsEvent.Callback() {
            override fun onGnssMeasurementsReceived(e: GnssMeasurementsEvent) {
                if (!on) return
                satellites = e.measurements.distinctBy { it.constellationType to it.svid }.size
                dual = dual || e.measurements.any { it.hasCarrierFrequencyHz() && it.carrierFrequencyHz in 1.1e9f..1.3e9f }
                chunks.bytes(Chunks.RAW_GNSS, SystemClock.elapsedRealtimeNanos(), RawGnss.encode(e))
            }
        }
}
