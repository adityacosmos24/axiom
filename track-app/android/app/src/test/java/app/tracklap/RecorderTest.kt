package app.tracklap

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class RecorderTest {
    private class Fake : Sink {
        val log = mutableListOf<String>()
        val data = mutableListOf<ByteArray>()

        override fun open() {
            log += "open"
        }

        override fun write(chunk: ByteArray) {
            data += chunk
        }

        override fun close() {
            log += "close"
        }
    }

    private val s = AutoRecorder.SECOND

    private fun drive(a: AutoRecorder, from: Int, to: Int, speed: Float) {
        for (i in from until to) {
            a.chunk(byteArrayOf(i.toByte()))
            a.fix(i * s, speed)
            a.time(i * s)
        }
    }

    /** Read the engine's own test file, write it again with the app's code: the bytes must be the same records. */
    @Test
    fun formatMatchesTheEngine() {
        val file = javaClass.getResource("/two_laps.trk")!!.readBytes()
        val b = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
        val made = mutableListOf<ByteArray>()
        var chunks = 0
        var same = 0
        while (b.hasRemaining()) {
            val from = b.position()
            b.position(from + 4)
            val n = b.int
            b.int
            val end = b.position() + n
            val c = Chunks { made += it }
            while (b.position() < end) {
                val k = b.get().toInt()
                val t = b.long
                when (k) {
                    1,
                    2,
                    3 -> c.vector(k, t, b.float, b.float, b.float)
                    4 -> c.pressure(t, b.float)
                    5 -> c.gps(t, b.double, b.double, b.double, b.float, b.float, b.float, b.float)
                    7 -> c.clock(t, b.long)
                    else -> {
                        val d = ByteArray(b.short.toInt() and 0xffff)
                        b.get(d)
                        c.bytes(k, t, d)
                    }
                }
            }
            c.flush()
            chunks++
            if (made.size == 1) {
                same++
                assertArrayEquals(file.copyOfRange(from, end), made[0])
            } // same header and checksum too
            assertArrayEquals(file.copyOfRange(from + 12, end), made.map { it.drop(12).toByteArray() }.reduce(ByteArray::plus))
            made.clear()
        }
        assertTrue("$chunks $same", chunks > 60 && same > 10)
    }

    @Test
    fun chunksAreAboutOneSecondAndGrow() {
        val out = mutableListOf<ByteArray>()
        val c = Chunks { out += it }
        for (i in 0 until 1000) c.vector(1, i * 5_000_000L, 0f, 0f, 9.8f)
        c.bytes(8, 5_000_000_000L, ByteArray(60_000))
        c.bytes(8, 5_000_000_001L, ByteArray(60_000))
        c.flush()
        assertTrue(out.size in 5..6)
        assertEquals(1000 * 21 + 2 * 60_011 + out.size * 12, out.sumOf { it.size })
    }

    @Test
    fun startsWhenDrivingAndKeepsTheHalfMinuteBefore() {
        val f = Fake()
        val a = AutoRecorder(f)
        drive(a, 1, 100, 0.3f)
        assertTrue(f.log.isEmpty())
        drive(a, 100, 110, 12f)
        assertEquals(listOf("open"), f.log)
        assertEquals(74, f.data[0][0].toInt())
        assertEquals(36, f.data.size)
    }

    @Test
    fun walkingOrOneBadFixDoesNotStart() {
        val f = Fake()
        val a = AutoRecorder(f)
        drive(a, 1, 50, 1.6f)
        drive(a, 50, 51, 30f)
        drive(a, 51, 90, 0f)
        assertTrue(f.log.isEmpty())
    }

    @Test
    fun stopsThreeMinutesAfterParkingButNotForARedFlag() {
        val f = Fake()
        val a = AutoRecorder(f)
        drive(a, 1, 60, 15f)
        drive(a, 60, 200, 0f)
        assertEquals(listOf("open"), f.log)
        drive(a, 200, 260, 15f)
        drive(a, 260, 445, 0f)
        assertEquals(listOf("open", "close"), f.log)
        drive(a, 445, 460, 15f)
        assertEquals(listOf("open", "close", "open"), f.log)
    }

    @Test
    fun lostGpsDoesNotEndTheSessionEarly() {
        val f = Fake()
        val a = AutoRecorder(f)
        drive(a, 1, 60, 15f)
        for (i in 60..800) a.time(i * s)
        assertEquals(listOf("open"), f.log)
        for (i in 800..970) a.time(i * s)
        assertEquals(listOf("open", "close"), f.log)
    }

    @Test
    fun switchesOffAfterAnHourOfWaiting() {
        val a = AutoRecorder(Fake())
        assertTrue(a.time(s))
        assertTrue(a.time(3000 * s))
        assertFalse(a.time(3700 * s))
    }

    @Test
    fun fileIsSavedInOrderAndErrorsAreReported() {
        val dir =
            File.createTempFile("rec", "").apply {
                delete()
                mkdirs()
            }
        val f = File(dir, "a/x.trk")
        val w = SessionFile({ f to byteArrayOf(9) }) { fail(it) }
        w.open()
        for (i in 0 until 50) w.write(byteArrayOf(i.toByte()))
        w.close()
        w.shutdown()
        assertArrayEquals(byteArrayOf(9) + ByteArray(50) { it.toByte() }, f.readBytes())
        var error: String? = null
        val bad = SessionFile({ File(f, "impossible") to byteArrayOf(1) }) { error = it }
        bad.open()
        bad.write(byteArrayOf(1))
        bad.shutdown()
        assertNotNull(error)
        dir.deleteRecursively()
    }

    @Test
    fun aSurveyAtWalkingSpeedKeepsGoing() {
        val f = Fake()
        val a = AutoRecorder(f)
        a.time(s)
        a.start(true, 100 * AutoRecorder.MINUTE)
        drive(a, 2, 4000, 1.3f)
        assertEquals(listOf("open"), f.log)
        drive(a, 4000, 6100, 1.3f)
        assertEquals(listOf("open", "close"), f.log)
    }

    @Test
    fun surveyProgressFollowsTheButtons() {
        assertEquals(Progress(null, 0, 0), Progress.of(emptyList()))
        assertEquals(Progress("left", 0, 0), Progress.of(listOf("left", "sector")))
        assertEquals(Progress(null, 1, 1), Progress.of(listOf("left", "cancel", "left", "sector", "end", "right", "end")))
        assertEquals(Progress("left", 1, 0), Progress.of(listOf("left", "end", "left")))
    }

    @Test
    fun lapTimesReadWell() {
        assertEquals("0:48.90", lapTime(48.8996))
        assertEquals("1:00.00", lapTime(59.9999))
    }
}
