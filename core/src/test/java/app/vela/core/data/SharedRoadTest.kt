package app.vela.core.data

import app.vela.core.data.google.PolylineCodec
import app.vela.core.data.naming.HybridRoute
import app.vela.core.data.naming.StopLegs
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.RouteSource
import app.vela.core.model.SharedRoad
import app.vela.core.nav.RouteProjection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A road with two numbers ("US 34; I 180") answers to both for the agencies' road events, and
 *  keeps its first one for everything the driver sees and hears. */
class SharedRoadTest {
    // North along one meridian, 0.01 degrees (about 1.1 km) a step.
    private val at = (0..4).map { LatLng(38.54 + it * 0.01, -121.74) }

    private fun step(type: String, i: Int, ref: String?, name: String = ""): String {
        val line = if (i < at.lastIndex) listOf(at[i], at[i + 1]) else listOf(at[i], at[i])
        val m = if (i < at.lastIndex) at[i].let { 1112.0 } else 0.0
        return """{"geometry":${Json.encodeToString(PolylineCodec.encode(line, 6))},"distance":$m,"duration":${m / 25},"name":"$name",${ref?.let { "\"ref\":\"$it\"," } ?: ""}
            "maneuver":{"type":"$type","modifier":"left","location":[${at[i].lng},${at[i].lat}],"bearing_before":0,"bearing_after":0}}"""
    }

    private fun osrm(vararg refs: String?): Route {
        val steps = refs.mapIndexed { i, r -> step(if (i == 0) "depart" else "turn", i, r, "Road $i") } + step("arrive", at.lastIndex, null)
        val line = Json.encodeToString(PolylineCodec.encode(at, 6))
        return RouteGeometry.parseOsrmRoute(Json.parseToJsonElement("""{"geometry":$line,"distance":4448,"duration":178,"legs":[{"steps":[${steps.joinToString()}]}]}""").jsonObject)!!
    }

    private val route = osrm("US 34; I 180; I 80 Alt", "US 34;I 180;I 80 Alt", "US 34", "US 30 Business;US 77")

    private fun ref(r: Route, m: Double) = RoadNames.along(r, RouteProjection.cumulative(r.polyline).last())(m).second

    @Test fun `every number of the road, where it has them`() {
        assertEquals("neighbors with the same numbers are one stretch", listOf(3, 2), route.sharedRoads.map { it.line.size })
        assertEquals("US 34;I 180", ref(route, 500.0))
        assertEquals("US 34;I 180", ref(route, 1700.0))
        assertEquals("one number past the split", "US 34", ref(route, 2800.0))
        assertEquals("a business line's number is not the highway's", "US 30 Business;US 77", ref(route, 3900.0))
        assertEquals("the shield and the voice keep the first", listOf("US 34", "US 34", "US 34", "US 30 Business"), route.maneuvers.dropLast(1).map { it.ref })
    }

    @Test fun `works filed under the second number are met, and only where the road carries it`() {
        fun met(road: String, i: Int) = RoadEventAlerts.onRoute(
            route.polyline, listOf(RoadEvent(RoadEventKind.WORK, listOf(at[i].copy(lat = at[i].lat + 0.002), at[i].copy(lat = at[i].lat + 0.007)), endsOnly = true, roads = listOf(road))),
            0L, RoadNames.along(route, RouteProjection.cumulative(route.polyline).last()),
        ).size
        assertEquals(1, met("US 34", 0))
        assertEquals(1, met("I-180", 0))
        assertEquals("I-80 runs a mile away: only its alternate line is here", 0, met("I-80", 0))
        assertEquals(0, met("I-180", 2))
        assertEquals(1, met("US 77", 3))
        assertEquals(0, met("US 30", 1))
    }

    @Test fun `a road crossed or beside the route does not lend its numbers`() {
        val across = SharedRoad(listOf(LatLng(38.545, -121.75), LatLng(38.545, -121.73)), listOf("I 5", "CA 99"))
        val r = osrm("US 34", "US 34", "US 34", "US 34").copy(sharedRoads = listOf(across))
        assertEquals("US 34", ref(r, 556.0))
        val unnamed = r.copy(legs = r.legs.map { l -> l.copy(maneuvers = l.maneuvers.map { it.copy(road = null, ref = null) }) })
        assertNull(ref(unnamed, 556.0))
    }

    @Test fun `the numbers stay with the route when its steps go on Google's line and through stops`() {
        val google = Route(route.polyline, emptyList(), route.distanceMeters, 200.0, 220.0, source = RouteSource.GOOGLE_NAMED)
        val hybrid = HybridRoute.stitch(google, route, emptyList())!!
        assertEquals("US 34;I 180", ref(hybrid, 500.0))
        val cut = StopLegs.openLegs(route, listOf(1600.0))!!
        assertEquals("US 34;I 180", ref(cut[0], 500.0))
        assertEquals("after the stop, in the same stretch", "US 34;I 180", ref(cut[1], 300.0))
        assertEquals("US 34", ref(cut[1], 1200.0))
    }

    @Test fun `the other open router's list`() {
        val shape = Json.encodeToString(PolylineCodec.encode(at.take(3), 6))
        val r = ValhallaRouter.parse(
            """{"trip":{"legs":[{"shape":$shape,"maneuvers":[
            {"type":1,"street_names":["Purple Heart Highway","US 34 East","I 180 North"],"begin_shape_index":0,"end_shape_index":1,"length":1.112,"time":40},
            {"type":15,"street_names":["Oak Avenue"],"begin_shape_index":1,"end_shape_index":2,"length":1.112,"time":40,"bearing_before":0,"bearing_after":270},
            {"type":4,"begin_shape_index":2,"end_shape_index":2,"length":0,"time":0}]}]}}""",
        ).single()
        assertEquals(listOf(listOf("US 34 East", "I 180 North")), r.sharedRoads.map { it.numbers })
        assertTrue(RoadNames.same("I-180", null, ref(r, 500.0)) == true)
        assertNull(ref(r, 1500.0))
    }
}
