package app.vela.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A route's running clock ([RouteClock]): 2 km of highway in 80 s, then 1 km of town in 220 s. */
class RouteClockTest {
    private val clock = RouteClock(doubleArrayOf(0.0, 1000.0, 2000.0, 3000.0), doubleArrayOf(0.0, 40.0, 80.0, 300.0))

    private fun route(c: RouteClock?, distance: Double = 3000.0) =
        Route(listOf(LatLng(38.55, -121.70), LatLng(38.577, -121.70)), emptyList(), distance, 300.0, null, clock = c)

    @Test fun `the parts of a line add up to the whole`() {
        val cuts = listOf(0.0, 700.0, 1950.0, 2000.0, 2990.0, 3010.0)
        assertEquals(1.0, cuts.zipWithNext { a, b -> clock.share(a, b, 3010.0) }.sum(), 1e-9)
        assertEquals(80.0 / 300.0, clock.share(0.0, 2000.0, 3000.0), 1e-9)
    }

    @Test fun `a line of another length is scaled onto it`() {
        assertEquals(80.0 / 300.0, clock.share(0.0, 2020.0, 3030.0), 1e-9)
    }

    @Test fun `a piece starts from zero, in the line's meters`() {
        val town = clock.slice(1500.0, 2500.0, 3000.0)!!
        assertEquals(1000.0, town.lengthM, 1e-9)
        assertEquals(130.0, town.totalS, 1e-9)
        assertEquals(20.0 / 130.0, town.share(0.0, 500.0, 1000.0), 1e-9)
        assertNull(clock.slice(1000.0, 1000.0, 3000.0))
    }

    @Test fun `a way round spliced in moves the rest on`() {
        val c = clock.spliced(1000.0, 1100.0, extraM = 400.0, extraS = 60.0, lineM = 3000.0)
        assertEquals(3400.0, c.lengthM, 1e-9)
        assertEquals(360.0, c.totalS, 1e-9)
        assertEquals(64.0 / 360.0, c.share(1000.0, 1500.0, 3400.0), 1e-9)
        assertEquals(220.0 / 360.0, c.share(2400.0, 3400.0, 3400.0), 1e-9)
    }

    @Test fun `with no clock, or one of another line, the time goes by length`() {
        assertEquals(220.0 / 300.0, route(clock).timeShare(2000.0, 3000.0, 3000.0), 1e-9)
        assertEquals(1.0 / 3.0, route(null).timeShare(2000.0, 3000.0, 3000.0), 1e-9)
        assertEquals(1.0 / 3.0, route(clock, distance = 600.0).timeShare(2000.0, 3000.0, 3000.0), 1e-9)
        assertEquals(0.0, route(clock).timeShare(0.0, 0.0, 0.0), 0.0)
    }
}
