package app.vela.ui

import app.vela.core.data.NoGoogle
import app.vela.core.data.RoutingPrefs
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.net.GoogleViaTor
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the chooser says a route has no live traffic because of Tor. */
class HideAddressTest {
    private val traffic = RoutingPrefs.googleTraffic

    @After fun back() { GoogleViaTor.on = false; NoGoogle.enabled = false; RoutingPrefs.googleTraffic = traffic }

    private fun route(inTraffic: Double?, offline: Boolean = false) =
        Route(polyline = emptyList(), legs = emptyList(), distanceMeters = 1000.0, durationSeconds = 100.0, durationInTrafficSeconds = inTraffic, offline = offline)

    @Test fun saidOnlyWhenTheSettingIsWhyTheTrafficIsMissing() {
        val bare = listOf(route(null))
        RoutingPrefs.googleTraffic = true
        assertFalse("setting off", HideAddress.missedTraffic(TravelMode.DRIVE, bare))
        GoogleViaTor.on = true
        assertTrue(HideAddress.missedTraffic(TravelMode.DRIVE, bare))
        assertFalse("one has it", HideAddress.missedTraffic(TravelMode.DRIVE, bare + route(120.0)))
        assertFalse("no route", HideAddress.missedTraffic(TravelMode.DRIVE, emptyList()))
        assertFalse("on foot", HideAddress.missedTraffic(TravelMode.WALK, bare))
        assertFalse("planned on the phone", HideAddress.missedTraffic(TravelMode.DRIVE, listOf(route(null, offline = true))))
        RoutingPrefs.googleTraffic = false
        assertFalse("traffic only when asked for", HideAddress.missedTraffic(TravelMode.DRIVE, bare))
        RoutingPrefs.googleTraffic = true
        NoGoogle.enabled = true
        assertFalse("Google is off altogether", HideAddress.missedTraffic(TravelMode.DRIVE, bare))
    }
}
