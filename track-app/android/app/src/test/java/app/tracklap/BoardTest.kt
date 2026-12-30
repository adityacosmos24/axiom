package app.tracklap

import app.tracklap.Board.Driver
import app.tracklap.Board.Lap
import app.tracklap.Board.Result
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardTest {
    private val me = Driver("a1b2c3d4e5f6", "Swapnil", "7", 0)
    private val friend = Driver("ffeeddccbbaa", "Aditya", "12", 1)

    private fun session(d: Driver, name: String, day: String, base: Double, n: Int = 8, seed: Int = 1): Result {
        val r = Random(seed)
        val laps =
            List(n) {
                val s = listOf(base * .32 + r.nextDouble(0.0, .8), base * .35 + r.nextDouble(0.0, .8), base * .33 + r.nextDouble(0.0, .8))
                Lap(Math.round(s.sum() * 100) / 100.0, s.map { Math.round(it * 100) / 100.0 }, off = it == 3)
            }
        return Result(d, name, "Aruani Grid", day, laps, base - 1.2, 5)
    }

    @Test
    fun resultsSurviveTheQrCode() {
        val r = session(me, "2026-12-30_11-02-10", "2026-12-30", 65.0)
        val text = Board.encode(r)
        assertTrue(text.startsWith(Board.QR_PREFIX))
        val back = Board.decode(text)
        assertNotNull(back)
        assertEquals(r.driver, back!!.driver)
        assertEquals(r.laps.size, back.laps.size)
        for ((a, b) in r.laps.zip(back.laps)) {
            assertEquals(a.time, b.time, 0.006)
            assertEquals(a.off, b.off)
            for ((x, y) in a.sectors.zip(b.sectors)) assertEquals(x, y, 0.006)
        }
        assertEquals(r.ideal!!, back.ideal!!, 0.006)
        assertNull(Board.decode("axiom://join/ABC123"))
        assertNull(Board.decode(Board.QR_PREFIX + "not-base64!!"))
    }

    @Test
    fun aLongSessionStillFitsOneCode() {
        val r = session(me, "2026-12-30_11-02-10", "2026-12-30", 65.0, n = 200)
        val text = Board.encode(r)
        assertTrue("${text.length} characters", text.length <= 2000)
        val back = Board.decode(text)!!
        // the fastest lap is always kept
        assertEquals(r.laps.minOf { it.time }, back.laps.minOf { it.time }, 0.006)
        // a normal session goes whole, with room to spare
        assertTrue(Board.encode(session(me, "x", "2026-12-30", 65.0, n = 40)).length < 1200)
    }

    @Test
    fun scanningTwiceAddsNothing() {
        val a = session(me, "s1", "2026-12-30", 65.0)
        val b = session(friend, "s9", "2026-12-30", 64.0)
        val once = Board.merge(listOf(a), listOf(b))
        val twice = Board.merge(once, listOf(b))
        assertEquals(2, twice.size)
        // a renamed driver shows the new name on old results too
        val renamed = friend.copy(name = "Adi")
        val again = Board.merge(twice, listOf(session(renamed, "s10", "2026-12-31", 63.0)))
        assertEquals(setOf("Adi"), again.filter { it.driver.id == friend.id }.map { it.driver.name }.toSet())
        // and a whole board goes through a file unchanged
        assertEquals(again.map { it.key }, Board.import(Board.export(again)).map { it.key })
    }

    @Test
    fun standings() {
        val all =
            listOf(
                session(me, "s1", "2026-12-30", 65.0, seed = 1),
                session(me, "s2", "2026-12-30", 64.5, seed = 2),
                session(friend, "f1", "2026-12-30", 64.0, seed = 3),
                session(friend, "f0", "2026-12-26", 66.0, seed = 4),
            )
        val days = Board.days(all, "Aruani Grid")
        assertEquals(listOf("2026-12-30", "2026-12-26"), days.map { it.day })
        val today = days[0]
        assertEquals(2, today.rows.size)
        assertTrue(today.rows[0].best <= today.rows[1].best)
        val mine = today.rows.first { it.driver.id == me.id }
        assertEquals(16, mine.laps)
        // the best lap is the fastest one, as the engine reports it, even when flagged possibly off track
        val laps = all.filter { it.driver.id == me.id && it.day == "2026-12-30" }.flatMap { it.laps }
        assertEquals(laps.minOf { it.time }, mine.best, 1e-9)
        // best sectors add up to no more than the best lap
        assertTrue(mine.possible!! <= mine.best + 1e-9)
        assertEquals(3, today.sectorKings.size)
        for ((i, k) in today.sectorKings.withIndex()) assertEquals(today.rows.minOf { it.bestSectors[i] }, k.second, 1e-9)
        val ever = Board.allTime(all, "Aruani Grid")
        assertEquals(2, ever.size)
        assertEquals(ever.minOf { it.best }, ever[0].best, 1e-9)
    }

    @Test
    fun theLongestCodeScans() {
        val text = Board.encode(session(me, "2026-12-30_11-02-10", "2026-12-30", 65.0, n = 200))
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L))
        val px = 4
        val w = m.width * px
        val pixels = IntArray(w * w) { i -> if (m[i % w / px, i / w / px]) 0xFF000000.toInt() else -1 }
        val read = MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, w, pixels))))
        assertEquals(text, read.text)
        assertNotNull(Board.decode(read.text))
        println("longest results code: ${text.length} characters, ${m.width - 8} modules")
    }
}
