package app.vela.core.data.google

import app.vela.core.data.DestinationPlaces
import app.vela.core.model.LatLng
import app.vela.core.model.TravelMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A destination that is a Google place is asked for as the place. */
class DirectionsPlaceTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val store = LatLng(38.5542886, -121.6997428)
    private val woodland = LatLng(38.6785, -121.7733)

    @After fun reset() = DestinationPlaces.clear()

    @Test fun `a place destination carries its text and id, as the web client sends it`() {
        val ref = DestinationPlaces.Ref("Target, 4601 2nd St, Davis, CA 95618", "0x80852bc9ab269187:0x4df403f6b25b049c")
        val pb = DirectionsPb.build(davis, store, TravelMode.DRIVE, place = ref)
        assertTrue(pb, pb.startsWith("!1m4!3m2!3d38.5449!4d-121.7405!6e2!1m6!1sTarget, 4601 2nd St, Davis, CA 95618!2s0x80852bc9ab269187:0x4df403f6b25b049c!3m2!3d38.5542886!4d-121.6997428!6e0!3m12"))
        // A stop that is no known place stays a bare point before it.
        val via = DirectionsPb.build(davis, store, TravelMode.DRIVE, waypoints = listOf(woodland), place = ref)
        assertTrue(via, "!6e2!1m4!3m2!3d38.6785!4d-121.7733!6e2!1m6!1sTarget" in via)
        // No place: the bare point, as before.
        assertTrue(DirectionsPb.build(davis, store, TravelMode.DRIVE).startsWith("!1m4!3m2!3d38.5449!4d-121.7405!6e2!1m4!3m2!3d38.5542886!4d-121.6997428!6e2!3m12"))
    }

    @Test fun `a stop that is a place is asked for as the place, in trip order`() {
        val gas = LatLng(38.5601, -121.7401)
        val ref = DestinationPlaces.Ref("Gas station, 1 Covell Blvd, Davis", "0x5:0x6")
        val pb = DirectionsPb.build(davis, store, TravelMode.DRIVE, waypoints = listOf(gas, woodland), waypointPlaces = listOf(ref, null))
        assertTrue(
            pb,
            pb.startsWith(
                "!1m4!3m2!3d38.5449!4d-121.7405!6e2!1m6!1sGas station, 1 Covell Blvd, Davis!2s0x5:0x6!3m2!3d38.5601!4d-121.7401!6e0" +
                    "!1m4!3m2!3d38.6785!4d-121.7733!6e2!1m4!3m2!3d38.5542886!4d-121.6997428!6e2!3m12",
            ),
        )
    }

    @Test fun `a trip's stops are remembered as places, and the route calls at their entrances`() {
        fun place(at: LatLng, fid: String?) = app.vela.core.model.Place(id = "x", name = "Gas station", location = at, featureId = fid)
        DestinationPlaces.rememberStops(listOf(place(store, "0x1:0x2"), place(woodland, null)))
        assertEquals("Gas station", DestinationPlaces.at(store)?.text)
        assertNull(DestinationPlaces.at(woodland))
        val entrance = LatLng(store.lat - 0.0012, store.lng) // 130 m south of the pin
        val beside = LatLng(woodland.lat, woodland.lng + 0.0002)
        val stops = listOf(store, woodland)
        assertEquals("the place's entrance, the bare point's pin", listOf(entrance, woodland), DestinationPlaces.stopEnds(listOf(entrance, beside, davis), stops))
        assertEquals("another number of legs says nothing", stops, DestinationPlaces.stopEnds(listOf(entrance, davis), stops))
        val far = LatLng(store.lat - 0.01, store.lng) // 1.1 km off: not this place's entrance
        assertEquals(stops, DestinationPlaces.stopEnds(listOf(far, null, davis), stops))
        assertTrue(DestinationPlaces.reachM(store) > DestinationPlaces.reachM(woodland))
    }

    @Test fun `a separator in the text is escaped`() {
        assertEquals("Yum*21 Cafe *2A2", DirectionsPb.pbText("Yum! Cafe *2"))
    }

    @Test fun `the place is found by its point, and only there`() {
        DestinationPlaces.remember(store, "Target", "0x1:0x2")
        assertEquals("0x1:0x2", DestinationPlaces.at(LatLng(store.lat + 0.00001, store.lng))?.featureId)
        assertNull(DestinationPlaces.at(LatLng(store.lat + 0.001, store.lng)))
        DestinationPlaces.remember(store, "", "0x3:0x4")
        assertEquals("a blank text is not kept", "0x1:0x2", DestinationPlaces.at(store)?.featureId)
        assertFalse(DirectionsPb.withPlace("!1m4!3m2!3d{OLAT}!4d{OLNG}!6e2", DestinationPlaces.at(store), DirectionsPb.DEFAULT_PLACE_GROUP).contains("0x1"))
    }

    @Test fun `the phone and the car remember a place the same way`() {
        DestinationPlaces.rememberPlace(store, "Target", "4601 2nd St, Davis, CA 95618", "0x1:0x2")
        assertEquals(DestinationPlaces.Ref("Target, 4601 2nd St, Davis, CA 95618", "0x1:0x2"), DestinationPlaces.at(store))
        DestinationPlaces.clear()
        DestinationPlaces.rememberPlace(store, "Target", " ", "0x1:0x2")
        assertEquals("a blank address is left out", "Target", DestinationPlaces.at(store)?.text)
        DestinationPlaces.clear()
        DestinationPlaces.rememberPlace(store, "Dropped pin", null, null)
        assertNull("a point with no feature id is asked for as a point", DestinationPlaces.at(store))
    }

    @Test fun `a snapped route to a place ends where Google's line ends, not at the pin`() {
        val entrance = LatLng(store.lat - 0.0009, store.lng) // 100 m south of the pin
        val line = listOf(davis, entrance)
        assertEquals("a bare point keeps the pin", store, DestinationPlaces.routeEnd(line, store))
        DestinationPlaces.remember(store, "Target", "0x1:0x2")
        assertEquals(entrance, DestinationPlaces.routeEnd(line, store))
        val far = LatLng(store.lat - 0.01, store.lng) // 1.1 km off: not this place's entrance
        assertEquals(store, DestinationPlaces.routeEnd(listOf(davis, far), store))
        assertEquals(store, DestinationPlaces.routeEnd(null, store))
    }
}
