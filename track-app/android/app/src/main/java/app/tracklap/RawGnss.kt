package app.tracklap

import android.location.GnssMeasurementsEvent
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One raw satellite epoch, little-endian. Everything needed to correct positions later against a base station: u8 version=1 | u8 clock
 * flags (1 full bias, 2 bias, 4 drift) | i64 time ns | i64 full bias ns | f64 bias ns | f64 drift ns/s | i32 clock resets | u8 satellites
 * per satellite: u8 system | u8 number | u8 has frequency | u8 multipath | u8 code letter | i32 state | i64 sent time ns | i64 its error ns
 * | f64 time offset ns | f32 strength dB-Hz | f64 range rate m/s | f32 its error | i32 phase state | f64 phase range m | f32 its error |
 * f32 carrier Hz
 */
object RawGnss {
    private const val SATELLITE = 5 + 4 + 8 + 8 + 8 + 4 + 8 + 4 + 4 + 8 + 4 + 4

    fun encode(e: GnssMeasurementsEvent): ByteArray {
        val c = e.clock
        val m = e.measurements.take(255)
        val b = ByteBuffer.allocate(39 + m.size * SATELLITE).order(ByteOrder.LITTLE_ENDIAN)
        b.put(1)
            .put(
                ((if (c.hasFullBiasNanos()) 1 else 0) + (if (c.hasBiasNanos()) 2 else 0) + (if (c.hasDriftNanosPerSecond()) 4 else 0))
                    .toByte()
            )
        b.putLong(c.timeNanos)
            .putLong(if (c.hasFullBiasNanos()) c.fullBiasNanos else 0)
            .putDouble(if (c.hasBiasNanos()) c.biasNanos else 0.0)
        b.putDouble(if (c.hasDriftNanosPerSecond()) c.driftNanosPerSecond else 0.0)
            .putInt(c.hardwareClockDiscontinuityCount)
            .put(m.size.toByte())
        for (s in m) {
            val code = if (Build.VERSION.SDK_INT >= 29 && s.hasCodeType()) s.codeType.firstOrNull() ?: ' ' else ' '
            b.put(s.constellationType.toByte())
                .put(s.svid.toByte())
                .put(if (s.hasCarrierFrequencyHz()) 1 else 0)
                .put(s.multipathIndicator.toByte())
                .put(code.code.toByte())
            b.putInt(s.state)
                .putLong(s.receivedSvTimeNanos)
                .putLong(s.receivedSvTimeUncertaintyNanos)
                .putDouble(s.timeOffsetNanos)
                .putFloat(s.cn0DbHz.toFloat())
            b.putDouble(s.pseudorangeRateMetersPerSecond).putFloat(s.pseudorangeRateUncertaintyMetersPerSecond.toFloat())
            b.putInt(s.accumulatedDeltaRangeState)
                .putDouble(s.accumulatedDeltaRangeMeters)
                .putFloat(s.accumulatedDeltaRangeUncertaintyMeters.toFloat())
            b.putFloat(if (s.hasCarrierFrequencyHz()) s.carrierFrequencyHz else 0f)
        }
        return b.array()
    }
}
