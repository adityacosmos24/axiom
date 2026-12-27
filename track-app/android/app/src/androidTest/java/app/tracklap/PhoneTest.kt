package app.tracklap

import android.Manifest
import android.content.Intent
import android.location.Location
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneTest {
    @get:Rule
    val allow: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    private val test = InstrumentationRegistry.getInstrumentation()
    private val app = test.targetContext

    private fun asset(n: String) =
        File(app.cacheDir, n).also { f -> test.context.assets.open(n).use { i -> f.outputStream().use(i::copyTo) } }

    @Test
    fun engineFindsTheSameLapsAsOnTheComputer() {
        val out = File(app.cacheDir, "r.json")
        Engine.report(asset("two_laps.trk"), asset("two_laps.json"), out)
        val laps = JSONObject(out.readText()).getJSONArray("laps")
        assertEquals(2, laps.length())
        println("laps " + laps.getJSONObject(0).getDouble("time") + " " + laps.getJSONObject(1).getDouble("time"))
    }

    @Test
    fun engineExplainsABadFile() {
        val bad = File(app.cacheDir, "bad.trk").apply { writeText("nonsense") }
        try {
            Engine.report(bad, null, File(app.cacheDir, "r2.json"))
            fail()
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("no motion data"))
        }
    }

    @Test
    fun recordsRealSensorsThenStops() {
        val dir = RecorderService.sessions(app)
        val old = dir.list()?.toSet() ?: emptySet()
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        SystemClock.sleep(1500)
        RecorderService.send(app, RecorderService.START)
        SystemClock.sleep(12_000)
        assertTrue(RecorderService.status.toString(), RecorderService.status.recording)
        RecorderService.send(app, RecorderService.STOP)
        SystemClock.sleep(2000)
        assertFalse(RecorderService.status.on)
        val f = File(dir, (dir.list()!!.toSet() - old).single())
        val out = File(app.cacheDir, "r3.json")
        Engine.report(f, null, out)
        val j = JSONObject(out.readText())
        assertTrue(j.toString(), j.getJSONObject("accelerometer").getDouble("per_second") > 40)
        assertTrue(j.getJSONObject("gyroscope").getInt("readings") > 100)
        assertEquals(0, j.getJSONObject("file").getInt("damaged_bytes"))
        assertEquals(0, j.getJSONObject("file").getInt("rejected_records"))
        f.delete()
    }

    /** Replays a recording into the live timer. Options: rec and map (files in the app's folder), speed, seconds. */
    @Test
    fun liveLapsAreRefinedByTheEngine() {
        val o = InstrumentationRegistry.getArguments()
        val rec = o.getString("rec")?.let { File(app.filesDir, it) } ?: asset("two_laps.trk")
        val speed = (o.getString("speed") ?: "4").toDouble()
        val most = (o.getString("seconds") ?: "999").toDouble()
        val map = File(RecorderService.tracks(app).apply { mkdirs() }, "live-test.json")
        (o.getString("map")?.let { File(app.filesDir, it) } ?: asset("two_laps.json")).copyTo(map, true)
        val old = LiveSession.chosen(app)
        LiveSession.choose(app, map.name)
        val thread = HandlerThread("live").apply { start() }
        val h = Handler(thread.looper)
        lateinit var live: LiveSession
        var end: Live? = null
        val began = SystemClock.elapsedRealtimeNanos()
        fun publish() {
            live.view()?.let { v ->
                end = v
                RecorderService.status = Status(on = true, recording = true, live = v)
            }
        }
        live = LiveSession(app, h) { publish() }
        h.post { live.begin() }
        if (o.getString("show") != null) app.startActivity(Intent(app, LiveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            val b = ByteBuffer.wrap(rec.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            var first = 0L
            var motion = 0L
            var now = 0L
            val chunks = Chunks { live.chunk(now / 1e9, it) }
            while (b.hasRemaining()) {
                if ((SystemClock.elapsedRealtimeNanos() - began) / 1e9 * speed > most) break
                b.int
                val stop =
                    b.int.let { n ->
                        b.int
                        b.position() + n
                    }
                while (b.position() < stop) {
                    val k = b.get().toInt()
                    val t0 = b.long
                    if (first == 0L) first = t0
                    if (motion == 0L && (k == 1 || k == 2)) motion = t0
                    val t = t0 - first + began
                    val s = (t0 - first) / 1e9 / speed
                    while ((SystemClock.elapsedRealtimeNanos() - began) / 1e9 < s) SystemClock.sleep(5)
                    val late = s * speed > most
                    when (k) {
                        1,
                        2,
                        3 -> {
                            val x = b.float
                            val y = b.float
                            val z = b.float
                            if (!late)
                                h.post {
                                    now = t
                                    chunks.vector(k, t, x, y, z)
                                    if (k == 1) live.motion(t / 1e9)
                                }
                        }
                        4 -> {
                            val p = b.float
                            if (!late)
                                h.post {
                                    now = t
                                    chunks.pressure(t, p)
                                }
                        }
                        5 -> {
                            val lat = b.double
                            val lon = b.double
                            val alt = b.double
                            val v = b.float
                            val d = b.float
                            val acc = b.float
                            val sd = b.float
                            if (!late)
                                h.post {
                                    now = t
                                    chunks.gps(t, lat, lon, alt, v, d, acc, sd)
                                    live.fix(
                                        Location("gps").apply {
                                            latitude = lat
                                            longitude = lon
                                            this.speed = v
                                            bearing = d
                                            accuracy = acc
                                            elapsedRealtimeNanos = t
                                        }
                                    ) {
                                        chunks.flush()
                                    }
                                    publish()
                                }
                        }
                        7 -> b.long
                        else -> {
                            val n = b.short.toInt() and 0xffff
                            b.position(b.position() + n)
                        }
                    }
                }
            }
            // engine time = phone time - (began - first + motion), in seconds
            SystemClock.sleep(5000)
            Log.i("LiveTimer", "REPLAY engine offset ${(began - first + motion) / 1e9}")
            val laps = end!!.laps
            assertTrue(laps.isNotEmpty())
            for (l in laps) Log.i("LiveTimer", "RESULT $l")
            assertTrue("$laps", laps.all { it.exact })
            if (o.getString("rec") == null) assertEquals(48.892, laps[0].time, 0.1)
        } finally {
            h.post { live.close() }
            thread.quitSafely()
            LiveSession.choose(app, old)
            map.delete()
            RecorderService.status = Status()
        }
    }
}
