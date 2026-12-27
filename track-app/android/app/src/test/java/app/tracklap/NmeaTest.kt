package app.tracklap

import org.junit.Assert.*
import org.junit.Test

class NmeaTest {
    @Test
    fun readsPositionSpeedAndDirectionFromRmc() {
        val f = Nmea.rmc("\$GNRMC,015320.40,A,1258.2960,N,07735.6760,E,38.88,231.5,261226,,,A*4E") ?: return fail("not read")
        assertEquals(12.97160, f.lat, 1e-5)
        assertEquals(77.59460, f.lon, 1e-5)
        assertEquals(20.0, f.speed!!, .01)
        assertEquals(231.5, f.bearing!!, 1e-9)
        assertEquals(((1 * 3600 + 53 * 60) * 1000 + 20_400).toLong(), f.utcMillisOfDay)
    }

    @Test
    fun ignoresBadChecksumsNoFixAndOtherSentences() {
        assertNull(Nmea.rmc("\$GNRMC,015320.40,A,1258.2960,N,07735.6760,E,38.88,231.5,261226,,,A*00"))
        assertNull(Nmea.rmc("\$GNRMC,015320.40,V,,,,,,,261226,,,N*6E".let { fixSum(it) }))
        assertNull(Nmea.rmc(fixSum("\$GNGSA,A,3,01,02,03,,,,,,,,,,1.2,0.8,0.9*00")))
    }

    @Test
    fun readsHdopAndHeightFromGga() {
        val g = Nmea.gga(fixSum("\$GNGGA,015320.40,1258.2960,N,07735.6760,E,1,14,0.7,912.4,M,-86.2,M,,*00"))!!
        assertEquals(0.7, g.second, 1e-9)
        assertEquals(912.4, g.third!!, 1e-9)
        assertNull(Nmea.gga(fixSum("\$GNGGA,015320.40,,,,,0,00,99.9,,M,,M,,*00")))
    }

    private fun fixSum(s: String): String {
        val body = s.substring(1, s.lastIndexOf('*'))
        return "$" + body + "*%02X".format(body.fold(0) { a, c -> a xor c.code })
    }
}
