package app.vela.ui.map

import app.vela.core.data.RoadEvent
import app.vela.core.data.RoadEventKind
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosedRoadsTest {
    // North for 2.2 km on "Rue Berri"; the closed part is 890 m to 1110 m along it.
    private val line = listOf(LatLng(45.50, -73.0), LatLng(45.52, -73.0))
    private fun route(road: String?) = Route(
        line, listOf(RouteLeg(2224.0, 0.0, null, listOf(Maneuver(ManeuverType.CONTINUE, "", line[0], 2224.0, 0.0, road = road)))), 2224.0, 0.0, null,
    )
    private fun closed(road: String, until: Long? = null) = RoadEvent(
        RoadEventKind.CLOSURE, listOf(LatLng(45.509, -73.0)), untilMs = until, roads = listOf(road),
        area = listOf(LatLng(45.508, -73.00005), LatLng(45.508, -72.99995), LatLng(45.510, -72.99995), LatLng(45.510, -73.00005)),
    )

    @Test fun `the question names the road and the end of the notice`() {
        val c = ClosedRoads.on(route("Rue Berri"), listOf(closed("Berri", until = 5_000L)), 1_000L, emptyList()).single()
        val q = ClosedRoad(c, line)
        assertEquals("Rue Berri" to 5_000L, q.road to q.untilMs)
        assertNull("during a drive", ClosedRoad(c).line)
    }

    @Test fun `nothing is asked for a notice that ended, another road, or work that leaves the road open`() {
        val r = route("Rue Berri")
        assertTrue(ClosedRoads.on(r, listOf(closed("Berri", until = 5_000L)), 6_000L, emptyList()).isEmpty())
        assertTrue(ClosedRoads.on(r, listOf(closed("Saint-Hubert")), 0L, emptyList()).isEmpty())
        assertTrue(ClosedRoads.on(r, listOf(closed("Berri").copy(kind = RoadEventKind.WORK)), 0L, emptyList()).isEmpty())
    }

    @Test fun `a trip with a stop on the closed street goes there`() {
        val events = listOf(closed("Berri"))
        assertEquals(1, ClosedRoads.on(route("Rue Berri"), events, 0L, listOf(LatLng(45.515, -73.0))).size)
        assertTrue(ClosedRoads.on(route("Rue Berri"), events, 0L, listOf(LatLng(45.509, -73.0002))).isEmpty())
    }

    @Test fun `a route with Google's traffic is not asked about`() {
        assertTrue(ClosedRoads.asksOn(route("Rue Berri")))
        assertFalse(ClosedRoads.asksOn(route("Rue Berri").copy(durationInTrafficSeconds = 300.0)))
    }

    @Test fun `keep this route holds until the notice ends`() {
        fun key(until: Long?) = ClosedRoad(ClosedRoads.on(route("Rue Berri"), listOf(closed("Berri", until)), 0L, emptyList()).single()).key
        val keys = setOf(key(5_000L), key(9_000L), key(null))
        assertEquals(keys, ClosedRoads.stillOn(keys, 1_000L))
        assertEquals(setOf(key(9_000L), key(null)), ClosedRoads.stillOn(keys, 6_000L))
    }

    @Test fun `two notices on one road are two questions`() {
        val events = listOf(closed("Berri", until = 5_000L), closed("Berri", until = 9_000L))
        assertEquals(2, ClosedRoads.on(route("Rue Berri"), events, 0L, emptyList()).map { ClosedRoad(it).key }.toSet().size)
    }
}
