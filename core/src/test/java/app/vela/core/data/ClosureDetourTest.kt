package app.vela.core.data

import app.vela.core.data.RoadEventAlerts.OnRoute
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosureDetourTest {
    // North along one meridian, 0.001 degree of latitude is 111 m. "Main" from 0 to 2.2 km, one long block.
    private fun north(lng: Double, from: Double = 38.0, to: Double = 38.02) = listOf(LatLng(from, lng), LatLng(to, lng))
    private val main = north(-121.0)
    private val onMain: (Double) -> Pair<String?, String?> = { "Main Street" to null }

    private fun box(south: Double, north: Double, west: Double = -121.00005, east: Double = -120.99995) =
        listOf(LatLng(south, west), LatLng(south, east), LatLng(north, east), LatLng(north, west), LatLng(south, west))

    private fun closed(area: List<LatLng>, vararg roads: String = arrayOf("Main"), pin: LatLng = LatLng(38.009, -121.0)) =
        RoadEvent(RoadEventKind.CLOSURE, listOf(pin), roads = roads.toList(), area = area)

    private fun on(route: List<LatLng>, vararg e: RoadEvent, roadAt: (Double) -> Pair<String?, String?> = onMain) =
        RoadEventAlerts.closures(route, e.toList(), 0L, roadAt)

    private fun route(line: List<LatLng>) = Route(line, emptyList(), 0.0, 0.0, null)

    // --- where a closure is on a route ---------------------------------------------------------

    @Test fun `a closed area gives where the route enters it and how long it is closed`() {
        val c = on(main, closed(box(38.008, 38.010))).single()
        assertEquals(890.0, c.atM, 25.0)
        assertEquals(222.0, c.lengthM, 35.0)
        assertEquals("Main Street", c.road)
    }

    @Test fun `a route that uses only the end of the closed part meets it, far from the permit's pin`() {
        // The pin is 330 m from where this route leaves the street; a point alone would be missed.
        val short = north(-121.0, 38.0, 38.006)
        val zone = closed(box(38.005, 38.013))
        assertEquals(1, on(short, zone).size)
        assertTrue(on(short, zone.copy(area = emptyList())).isEmpty())
    }

    @Test fun `a street that crosses the closed one is open`() {
        val crossing = listOf(LatLng(38.009, -121.01), LatLng(38.009, -120.99))
        assertTrue(on(crossing, closed(box(38.008, 38.010)), roadAt = { "Cross Street" to null }).isEmpty())
    }

    @Test fun `the street beside it, or a street with no known name, is not the closed one`() {
        assertTrue(on(north(-120.9990), closed(box(38.008, 38.010))).isEmpty())
        assertTrue(on(main, closed(box(38.008, 38.010)), roadAt = { null to null }).isEmpty())
    }

    @Test fun `a line some meters beside the outline is still the street`() {
        assertEquals(1, on(north(-120.99985), closed(box(38.008, 38.010))).size) // 9 m from its edge
        assertTrue(on(north(-120.9997), closed(box(38.008, 38.010))).isEmpty()) // 22 m
    }

    @Test fun `two closed streets near each other stay two`() {
        val both = arrayOf(closed(box(38.008, 38.009)), closed(box(38.010, 38.011)))
        assertEquals(2, on(main, *both).size)
        assertEquals("one warning for both", 1, RoadEventAlerts.onRoute(main, both.toList(), 0L, onMain).size)
    }

    // --- a way around --------------------------------------------------------------------------

    private fun closure(at: Double, length: Double) = OnRoute(RoadEventKind.CLOSURE, at, length)

    @Test fun `the street the trip starts, stops or ends on is not gone around`() {
        val c = closure(500.0, 200.0)
        assertEquals(listOf(c), ClosureDetour.avoidable(listOf(c), 2000.0))
        assertTrue(ClosureDetour.avoidable(listOf(c), 750.0).isEmpty())
        assertTrue(ClosureDetour.avoidable(listOf(c), 2000.0, stopsM = listOf(600.0)).isEmpty())
        assertTrue(ClosureDetour.avoidable(listOf(closure(30.0, 200.0)), 2000.0).isEmpty())
    }

    @Test fun `the points to leave out lie inside the closed part, off its ends`() {
        val p = ClosureDetour.closedPoints(main, listOf(closure(1000.0, 200.0)))
        assertEquals(6, p.size)
        val m = p.map { (it.lat - 38.0) * 111_195.0 }
        assertTrue("$m", m.all { it in 1010.0..1190.0 })
        assertEquals("a closure that is one point", 1, ClosureDetour.closedPoints(main, listOf(closure(1000.0, 0.0))).size)
    }

    @Test fun `a long closure stays inside what the router takes`() {
        val p = ClosureDetour.closedPoints(main, listOf(closure(100.0, 1900.0)))
        assertEquals(ClosureDetour.POINTS_EACH, p.size)
        assertEquals(1870.0, p.first().distanceTo(p.last()), 5.0)
    }

    @Test fun `during a drive the question comes in time to turn off, once for each notice`() {
        fun notice(at: Double, road: String) = closure(at, 100.0).copy(event = closed(emptyList(), road))
        val near = notice(2_000.0, "Main"); val next = notice(5_000.0, "Elm"); val far = notice(40_000.0, "Oak")
        val all = listOf(near, next, far)
        fun ask(traveled: Double, speed: Double = 14.0, vararg answered: OnRoute) =
            ClosureDetour.toAsk(all, traveled, speed) { k -> answered.any { ClosureDetour.key(it) == k } }
        assertSame(near, ask(0.0))
        assertSame("answered: the next one", next, ask(0.0, 14.0, near))
        assertNull("the last one is a whole trip ahead", ask(0.0, 14.0, near, next))
        assertSame("under 400 m is too late", next, ask(1_700.0))
        assertSame("at 30 m/s, 700 m is too late", next, ask(1_300.0, 30.0))
        assertSame(near, ask(1_300.0, 14.0))
        assertEquals("the same notice on another route", ClosureDetour.key(near), ClosureDetour.key(near.copy(atM = 9.0, road = "Main St")))
    }

    @Test fun `a detour that meets another closure is asked for again with both left out`() {
        val first = route(main); val second = route(north(-120.999)); val third = route(north(-121.001))
        val asked = ArrayList<Int>()
        val way = ClosureDetour.find(first, listOf(closure(1000.0, 0.0)), { if (it === second) listOf(closure(900.0, 0.0)) else emptyList() }) { out ->
            asked += out.size; if (asked.size == 1) second else third
        }
        assertSame(third, way)
        assertEquals(listOf(1, 2), asked)
    }

    @Test fun `no way around is said, not guessed`() {
        val c = listOf(closure(1000.0, 0.0))
        assertNull("the router gives nothing", ClosureDetour.find(route(main), c, { emptyList() }) { null })
        var asks = 0
        assertNull("always closed", ClosureDetour.find(route(main), c, { c }) { asks++; route(main) })
        assertEquals(ClosureDetour.ROUNDS, asks)
        assertNull("too many points", ClosureDetour.find(route(main), (0..5).map { closure(it * 350.0, 340.0) }, { emptyList() }) { route(main) })
    }

    @Test fun `the drive is held to the way around by a point where it leaves the route`() {
        // Around by a street 88 m east, for 220 m.
        val around = listOf(LatLng(38.0, -121.0), LatLng(38.008, -121.0), LatLng(38.008, -120.999), LatLng(38.010, -120.999), LatLng(38.010, -121.0), LatLng(38.02, -121.0))
        val stop = LatLng(38.015, -121.0)
        val plan = ClosureDetour.plan(around, main, listOf(stop))
        assertEquals("$plan", stop, plan.last())
        assertTrue("$plan", plan.size > 1 && plan.dropLast(1).all { it.lng > -120.9995 })
        assertTrue("the same way", ClosureDetour.plan(main, main, emptyList()).isEmpty())
    }

    @Test fun `a short way around, less than a block, still gets its point`() {
        val around = listOf(LatLng(38.0, -121.0), LatLng(38.009, -121.0), LatLng(38.009, -120.9995), LatLng(38.0095, -120.9995), LatLng(38.0095, -121.0), LatLng(38.02, -121.0))
        assertEquals(-120.9995, ClosureDetour.plan(around, main, emptyList()).single().lng, 1e-6)
    }

    @Test fun `the router is told what is closed, and nothing when nothing is`() {
        fun body(closed: List<LatLng>) = ValhallaRouter.driveRouteBody(main, false, false, false, null, closed)
        assertTrue(""""exclude_locations":[{"lat":38.01,"lon":-121.0}]""" in body(listOf(LatLng(38.01, -121.0))))
        assertFalse("exclude" in body(emptyList()))
    }
}
