package app.tracklap

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class LiveTimerTest {
    private class G(val t: Double, val lat: Double, val lon: Double, val speed: Double, val bearing: Double)

    /** GPS fixes from a recording, in seconds. */
    private fun gps(file: ByteArray): List<G> {
        val b = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
        val out = ArrayList<G>()
        while (b.hasRemaining()) {
            b.int
            val end =
                b.int.let { n ->
                    b.int
                    b.position() + n
                }
            while (b.position() < end) {
                val k = b.get().toInt()
                val t = b.long / 1e9
                when (k) {
                    1,
                    2,
                    3 -> b.position(b.position() + 12)
                    4 -> b.position(b.position() + 4)
                    7 -> b.position(b.position() + 8)
                    5 -> {
                        val lat = b.double
                        val lon = b.double
                        b.double
                        out += G(t, lat, lon, b.float.toDouble(), Math.toRadians(b.float.toDouble()))
                        b.long
                    }
                    else -> {
                        val n = b.short.toInt() and 0xffff
                        b.position(b.position() + n)
                    }
                }
            }
        }
        return out.sortedBy { it.t }
    }

    private fun drive(timer: LiveTimer, g: List<G>) =
        Course().let { c ->
            g.flatMap {
                val (x, y) = timer.track.local(it.lat, it.lon)
                c.fix(it.t, x, y, it.speed, it.bearing)?.let { v -> timer.fix(it.t, x, y, v.first, v.second) } ?: emptyList()
            }
        }

    @Test
    fun agreesWithTheEngine() {
        val timer = LiveTimer(TrackMap(File(javaClass.getResource("/two_laps.json")!!.toURI())).live)
        val g = gps(javaClass.getResource("/two_laps.trk")!!.readBytes())
        val events = drive(timer, g)
        assertTrue(events.first() is LiveTimer.Started)
        assertEquals(1, timer.laps.size) // the recording ends 0.3 s after the line: too soon to be sure of lap 2
        val z = g.last()
        for (i in 1..2) {
            val (x, y) = timer.track.local(z.lat, z.lon)
            val vx = z.speed * sin(z.bearing)
            val vy = z.speed * cos(z.bearing)
            timer.fix(z.t + i, x + vx * i, y + vy * i, vx, vy)
        }
        assertEquals(2, timer.laps.size)
        assertEquals(48.892, timer.laps[0].time, 0.25)
        assertEquals(47.482, timer.laps[1].time, 0.25)
        for (l in timer.laps) {
            assertTrue(l.good)
            assertEquals(3, l.sectors.size)
            assertEquals(l.time, l.sectors.sum(), 1e-6)
        }
        assertEquals(2, timer.best!!.number)
        assertTrue(events.filterIsInstance<LiveTimer.Sector>().size >= 4)
    }

    @Test
    fun missingOrStuckGpsDirectionStillTimesLaps() {
        for (stuck in listOf(null, 0.0)) {
            val timer = LiveTimer(round)
            val c = Course()
            var t = 0.0
            while (t < 200) {
                val a = -0.5 + t * 0.15
                val x = 100 * cos(a)
                val y = 100 * sin(a)
                c.fix(t, x, y, 15.0, stuck)?.let { timer.fix(t, x, y, it.first, it.second) }
                t += 1
            }
            assertTrue("$stuck ${timer.laps}", timer.laps.size >= 3)
            for (l in timer.laps.drop(1)) {
                assertTrue(l.good)
                assertEquals(lap, l.time, 0.1)
            }
        }
    }

    @Test
    fun goodGpsDirectionIsKept() {
        val c = Course()
        for (i in 0 until 100) {
            val a = i * 0.25
            val v = c.fix(i.toDouble(), 60 * cos(a), 60 * sin(a), 15.0, Math.PI / 2 - (a + Math.PI / 2))!!
            assertEquals(-15 * sin(a), v.first, 1e-6)
            assertEquals(15 * cos(a), v.second, 1e-6)
        }
    }

    // a round track: 100 m radius, driven anticlockwise at a chosen speed
    private val round =
        LiveTrack(
            DoubleArray(1256) { 100 * cos(it * 0.005) },
            DoubleArray(1256) { 100 * sin(it * 0.005) },
            DoubleArray(1256) { 4.0 },
            10.0,
            77.0,
            listOf(200.0, 400.0),
        )

    private fun circle(
        timer: LiveTimer,
        from: Double,
        to: Double,
        dt: Double = 1.0,
        skip: (Double) -> Boolean = { false },
        angle: (Double) -> Double,
    ): List<LiveTimer.Event> {
        val out = ArrayList<LiveTimer.Event>()
        var t = from
        while (t < to) {
            if (!skip(t)) {
                val a = angle(t)
                val v = (angle(t + .01) - angle(t - .01)) / .02 * 100
                out += timer.fix(t, 100 * cos(a), 100 * sin(a), -v * sin(a), v * cos(a))
            }
            t += dt
        }
        return out
    }

    private val lap = 2 * Math.PI * 100 / 15 // seconds at 15 m/s

    @Test
    fun steadyLapsAreExactAndAnnouncedQuickly() {
        val timer = LiveTimer(round)
        val e = circle(timer, 0.0, 200.0) { -0.5 + it * 0.15 }
        assertEquals(4, timer.laps.size)
        for (l in timer.laps) assertEquals(lap, l.time, 0.03)
        val told = circle(LiveTimer(round), 0.0, 60.0) { -0.5 + it * 0.15 }.filterIsInstance<LiveTimer.Finished>().single()
        assertEquals(0.5 / 0.15 + lap, told.t, 0.03)
        assertEquals(9, e.count { it is LiveTimer.Sector })
    }

    @Test
    fun deltaShowsSlowerDriving() {
        val timer = LiveTimer(round)
        circle(timer, 0.0, 65.0) { if (it < 46) -0.5 + it * 0.15 else -0.5 + 46 * 0.15 + (it - 46) * 0.135 }
        assertNotNull(timer.delta)
        assertEquals(1.9, timer.delta!!, 0.5)
    }

    @Test
    fun lostGpsSpoilsOnlyThatLap() {
        val timer = LiveTimer(round)
        circle(timer, 0.0, 200.0, skip = { it in 60.0..68.0 }) { -0.5 + it * 0.15 }
        assertEquals(listOf(true, false, true, true), timer.laps.map { it.good })
        assertTrue(timer.best!!.good)
    }

    @Test
    fun aLongBreakStartsAgain() {
        val timer = LiveTimer(round)
        val e = circle(timer, 0.0, 200.0, skip = { it in 60.0..90.0 }) { -0.5 + it * 0.15 }
        assertEquals(2, e.count { it is LiveTimer.Started })
        assertTrue(timer.laps.all { it.good && abs(it.time - lap) < 0.05 })
    }

    @Test
    fun parkedOrElsewhereNeverCountsLaps() {
        val timer = LiveTimer(round)
        val r = java.util.Random(1)
        for (i in 0 until 600) timer.fix(i.toDouble(), 100 + r.nextGaussian() * 2, r.nextGaussian() * 3, 0.0, 0.0)
        assertTrue("${timer.laps}", timer.laps.isEmpty())
        for (i in 600 until 900) timer.fix(i.toDouble(), 500.0 + i, 0.0, 10.0, 0.0)
        assertTrue(timer.laps.isEmpty())
        assertNull(timer.lapStart)
    }

    @Test
    fun drivingTheWrongWayCountsNothing() {
        val timer = LiveTimer(round)
        circle(timer, 0.0, 200.0) { -it * 0.15 }
        assertTrue(timer.laps.none { it.good })
    }

    @Test
    fun fastReceiverWorksToo() {
        val timer = LiveTimer(round)
        circle(timer, 0.0, 200.0, dt = 0.04) { -0.5 + it * 0.15 }
        assertEquals(4, timer.laps.size)
        for (l in timer.laps) assertEquals(lap, l.time, 0.01)
    }

    @Test
    fun engineTimesReplaceTheFirstEstimate() {
        val timer = LiveTimer(round)
        circle(timer, 0.0, 150.0) { -0.5 + it * 0.15 }
        val l = timer.laps[1]
        assertFalse(timer.refine(2, l.time + 2, l.sectors))
        assertFalse(timer.refine(9, l.time, l.sectors))
        assertFalse(timer.refine(2, l.time, listOf(1.0)))
        assertTrue(timer.refine(2, l.time - 0.3, l.sectors.map { it - 0.1 }))
        assertEquals(2, timer.best!!.number)
        assertTrue(timer.laps[1].exact)
        assertEquals(-0.3, timer.gain(timer.laps[1])!!, 0.05)
        assertNull(timer.gain(timer.laps[0]))
        assertEquals(l.sectors, timer.laps[1].gps)
    }

    @Test
    fun spokenWords() {
        val s = listOf(10.0, 10.0)
        fun lap(n: Int, t: Double, good: Boolean = true) = LiveTimer.Lap(n, 0.0, t, s, good)
        assertEquals("Lap 1. 48.9", Words.lap(lap(1, 48.93), null))
        assertEquals("Lap 2. 47.5. Best lap, by 1.4", Words.lap(lap(2, 47.48), -1.41))
        assertEquals("Lap 3. 1 minute 2.0. 14.5 slower", Words.lap(lap(3, 61.97), 14.49))
        assertEquals("Lap 4. 47.5. Same as your best", Words.lap(lap(4, 47.51), 0.03))
        assertEquals("Lap 5. Not timed, G P S was lost", Words.lap(lap(5, 80.0, false), null))
        assertEquals("Lap 6. 2 minutes 0.0", Words.lap(lap(6, 119.96), null))
        assertEquals("Sector 1. 0.2 faster", Words.sector(1, 15.0, -0.21))
        assertEquals("Sector 2. 15.3", Words.sector(2, 15.31, null))
        assertEquals("Sector 1. Level", Words.sector(1, 15.0, 0.04))
    }

    /** Accuracy on simulated sessions made by prototype/live_data.py. Runs only when LIVE_DIR is set. */
    @Test
    fun accuracy() {
        val dir = System.getenv("LIVE_DIR")
        assumeTrue(dir != null)
        for (kind in listOf("phone-perfect", "phone-walked", "fast-perfect", "fast-walked")) for (wait in listOf(0.5, 1.5, 2.5)) {
            val e = ArrayList<Double>()
            val sec = ArrayList<Double>()
            val gain = ArrayList<Double>()
            var want = 0
            var bad = 0
            for (f in File(dir!!).listFiles { f -> f.name.endsWith("$kind.trk") }!!.sorted()) {
                val timer = LiveTimer(TrackMap(File(f.path.replace(".trk", ".json"))).live, wait)
                drive(timer, gps(f.readBytes()))
                val truth = File(f.path.replace(".trk", ".txt")).readLines().map { l -> l.split(" ").map { it.toDouble() } }
                want += truth.size
                bad += timer.laps.count { !it.good }
                if (timer.laps.size in truth.size..truth.size + 1)
                    timer.laps
                        .zip(truth)
                        .filter { it.first.good }
                        .forEach { (l, q) ->
                            e += abs(l.time - q[0]) * 1000
                            l.sectors.forEachIndexed { i, s ->
                                sec += abs(s - q[i + 1]) * 1000
                                if (l.number > 1)
                                    gain += abs(s - timer.laps[l.number - 2].sectors[i] - q[i + 1] + truth[l.number - 2][i + 1]) * 1000
                            }
                        }
                else println("$f: ${timer.laps.size} laps, expected ${truth.size}")
            }
            e.sort()
            sec.sort()
            println(
                "LIVE %-14s wait %.1f  laps %d/%d bad %d  lap error mean %.0f ms, p95 %.0f, worst %.0f | sector mean %.0f, p95 %.0f, compared with last lap %.0f"
                    .format(
                        kind,
                        wait,
                        e.size,
                        want,
                        bad,
                        e.average(),
                        e[(e.size * .95).toInt()],
                        e.last(),
                        sec.average(),
                        sec[(sec.size * .95).toInt()],
                        gain.average(),
                    )
            )
        }
    }
}
