package app.tracklap

import org.junit.Assert.*
import org.junit.Test

class CodriverTest {
    private val corners =
        listOf(
            Codriver.Corner(1, 100.0, "Right 3"),
            Codriver.Corner(2, 250.0, "Left 2, into right 4"),
            Codriver.Corner(3, 262.0, "Right 4, long"),
        )

    /** Drives round at [speed] m/s from [from] metres, checking 20 times a second. Returns (time, corner) for every call. */
    private fun drive(c: Codriver, speed: Double, seconds: Double, from: Double = 0.0, lap: Double = 400.0) =
        (0..(seconds * 20).toInt()).mapNotNull { i ->
            val t = i / 20.0
            c.at(t, (from + speed * t).mod(lap), speed, lap)?.let { t to it.number }
        }

    @Test
    fun wordsEndAboutOneAndAHalfSecondsBeforeTheCorner() {
        val calls = drive(Codriver(corners, 400.0), 15.0, 26.0)
        val (t, n) = calls.first()
        assertEquals(1, n)
        val ready = 100.0 / 15 - t - corners[0].talk
        assertEquals(1.6, ready, 0.06)
    }

    @Test
    fun aCornerChainedIntoTheOneBeforeIsNotCalledAgain() {
        val said = drive(Codriver(corners, 400.0), 15.0, 26.0).map { it.second }
        assertEquals(listOf(1, 2), said)
    }

    @Test
    fun everyLapGetsItsCalls() {
        val said = drive(Codriver(corners, 400.0), 15.0, 3 * 400 / 15.0).map { it.second }
        assertEquals(listOf(1, 2, 1, 2, 1, 2), said)
    }

    @Test
    fun nothingWhenSlowOrTooLateToFinishTheWords() {
        assertTrue(drive(Codriver(corners, 400.0), 3.0, 30.0).isEmpty())
        // starts 20 m before corner 1: at 15 m/s that is 1.3 s, too little for 0.55 s of words and half a second to spare
        assertEquals(listOf(2), drive(Codriver(corners, 400.0), 15.0, 12.0, from = 80.0).map { it.second })
    }

    @Test
    fun learnsHowTheDriverSpeedsUpTowardsACorner() {
        // 12 m/s out of the last corner, up to 20 m/s by the next one at 100 m; GPS once a second, checks 20 times a second
        val c = Codriver(listOf(Codriver.Corner(1, 100.0, "Right 3")), 400.0)
        fun v(s: Double) = if (s < 100) 12 + 8 * s / 100 else 20.0
        var s = 0.0
        var t = 0.0
        val calls = ArrayList<Pair<Double, Double>>()
        var total = 0.0
        val talk = c.corners[0].talk
        while (t < 3 * 22.0) {
            if ((t * 20).toInt() % 20 == 0) c.learn(s, v(s))
            c.at(t, s, v(s))?.let { calls += t to total }
            val ds = v(s) * 0.05
            s = (s + ds).mod(400.0)
            total += ds
            t += 0.05
        }
        fun ready(call: Pair<Double, Double>): Double {
            var d = call.second
            var tt = call.first
            val end = (Math.floor(d / 400) * 400 + 100).let { if (it < d) it + 400 else it }
            while (d < end) {
                d += v(d.mod(400.0)) * 0.001
                tt += 0.001
            }
            return tt - call.first - talk
        }
        assertTrue("first lap, nothing learned: late", ready(calls[0]) < 1.45)
        for (k in calls.drop(1)) assertEquals(1.6, ready(k), 0.1)
        // the engine's profile after a lap, with the braking that GPS fixes miss, is trusted over them
        val e = Codriver(listOf(Codriver.Corner(1, 100.0, "Right 3")), 400.0)
        e.learn(400.0, 30.0)
        e.learn(60.0, 30.0) // wild GPS speeds
        e.learn((0 until 4000).map { it / 10.0 to v(it / 10.0) })
        var call: Pair<Double, Double>? = null
        s = 0.0
        t = 0.0
        total = 0.0
        while (call == null && t < 20) {
            e.at(t, s, v(s))?.let { call = t to total }
            val ds = v(s) * 0.05
            s += ds
            total += ds
            t += 0.05
        }
        assertEquals(1.6, ready(call!!), 0.1)
    }

    @Test
    fun cornersFollowALapOfADifferentLength() {
        // the live map measures the lap as 404 m: corner 1 then sits at 101 m
        val (t, _) = drive(Codriver(corners, 400.0), 15.0, 10.0, lap = 404.0).first()
        assertEquals(1.6, 101.0 / 15 - t - corners[0].talk, 0.06)
    }
}
