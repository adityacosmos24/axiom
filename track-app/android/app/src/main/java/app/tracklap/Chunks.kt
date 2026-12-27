package app.tracklap

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * Turns readings into the recording format (described in core/src/format.rs): chunks of about one second, each with a length and a
 * checksum, so a crash can only lose the last second. Use from one thread.
 */
class Chunks(private val out: (ByteArray) -> Unit) {
    private var b = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
    private var start = 0L

    private fun record(kind: Int, t: Long, size: Int) {
        if (b.position() > 0 && t - start > 1_000_000_000L) flush()
        if (b.position() == 0) start = t
        if (b.remaining() < size + 9) {
            b.flip()
            b = ByteBuffer.allocate(b.capacity() * 2 + size + 9).order(ByteOrder.LITTLE_ENDIAN).put(b)
        }
        b.put(kind.toByte()).putLong(t)
    }

    fun vector(kind: Int, t: Long, x: Float, y: Float, z: Float) {
        record(kind, t, 12)
        b.putFloat(x).putFloat(y).putFloat(z)
    }

    fun pressure(t: Long, hPa: Float) {
        record(PRESSURE, t, 4)
        b.putFloat(hPa)
    }

    fun gps(t: Long, lat: Double, lon: Double, alt: Double, speed: Float, bearing: Float, accuracy: Float, speedAccuracy: Float) {
        record(GPS, t, 40)
        b.putDouble(lat).putDouble(lon).putDouble(alt).putFloat(speed).putFloat(bearing).putFloat(accuracy).putFloat(speedAccuracy)
    }

    fun clock(t: Long, utcMs: Long) {
        record(CLOCK, t, 8)
        b.putLong(utcMs)
    }

    /** Metadata JSON or raw satellite data. */
    fun bytes(kind: Int, t: Long, d: ByteArray) {
        require(d.size < 65536)
        record(kind, t, 2 + d.size)
        b.putShort(d.size.toShort()).put(d)
    }

    fun flush() {
        val n = b.position()
        if (n == 0) return
        val crc = CRC32().apply { update(b.array(), 0, n) }.value.toInt()
        out(ByteBuffer.allocate(12 + n).order(ByteOrder.LITTLE_ENDIAN).put(MAGIC).putInt(n).putInt(crc).put(b.array(), 0, n).array())
        b.clear()
    }

    companion object {
        const val ACCEL = 1
        const val GYRO = 2
        const val MAGNET = 3
        const val PRESSURE = 4
        const val GPS = 5
        const val META = 6
        const val CLOCK = 7
        const val RAW_GNSS = 8
        const val MARK = 9
        private val MAGIC = "TKC1".toByteArray()
    }
}
