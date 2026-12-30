package app.tracklap

import app.tracklap.ui.Pit
import org.junit.Assert.assertEquals
import org.junit.Test

class PitTest {
    // a 100 m square: corners at 0, 25, 50 and 75 m round
    private val x = floatArrayOf(0f, 25f, 25f, 0f)
    private val y = floatArrayOf(0f, 0f, 25f, 25f)
    private val d = Pit.distances(x, y)

    @Test fun lapLength() = assertEquals(100.0, d.last(), 1e-6)

    @Test fun pointsRoundTheLap() {
        assertEquals(0f to 0f, Pit.at(x, y, d, 0.0))
        assertEquals(12.5f to 0f, Pit.at(x, y, d, 0.125))
        assertEquals(25f to 12.5f, Pit.at(x, y, d, 0.375))
        assertEquals(0f to 12.5f, Pit.at(x, y, d, 0.875)) // the last side, back to the finish line
        assertEquals(0f to 0f, Pit.at(x, y, d, 1.0))
    }

    @Test fun carriesOnAtSpeedForAFewSeconds() {
        assertEquals(0.3, Pit.along(0.1, 10.0, 2000, 100.0), 1e-9) // 20 m on
        assertEquals(0.4, Pit.along(0.1, 10.0, 60_000, 100.0), 1e-9) // held to 3 s
        assertEquals(0.05, Pit.along(0.95, 10.0, 1000, 100.0), 1e-9) // over the line
    }

    @Test fun lapClockAndWords() {
        assertEquals(31.5, Pit.running(30.0, 1500), 1e-9)
        assertEquals(38.0, Pit.running(30.0, 60_000), 1e-9)
        assertEquals("−0.31", Pit.delta(-0.31))
        assertEquals("+0.42", Pit.delta(0.42))
        assertEquals(87, Pit.kmh(24.2))
    }
}
