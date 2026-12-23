package app.vela.ui.place

import app.vela.core.data.TollPrice
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TollNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TollChoiceTest {
    private val nothing = TollPrice(emptyList(), complete = true)

    private fun route(seconds: Double, traffic: Double? = null) = Route(
        polyline = listOf(LatLng(38.0, -121.0), LatLng(38.1, -121.0)), legs = emptyList(),
        distanceMeters = 10_000.0, durationSeconds = seconds, durationInTrafficSeconds = traffic,
    )

    @Test fun `the difference is the one between the two times on screen`() {
        // 6 h 32 min 29 s and 6 h 47 min 31 s read "6 h 32 min" and "6 h 48 min".
        assertEquals(16, minutesLonger(route(1.0, traffic = 23_549.0), route(24_451.0)))
        assertEquals(-16, minutesLonger(route(24_451.0), route(23_549.0)))
        assertEquals(0, minutesLonger(route(600.0), route(610.0)))
    }

    @Test fun `with avoid tolls on a drive that kept to it has none`() {
        val r = route(600.0)
        assertEquals(TollNote.NO_TOLLS, tollNote(r, nothing, avoidTolls = true))
        assertNull(tollNote(r, nothing, avoidTolls = false))
        assertNull(tollNote(r.copy(avoidNotHonored = true), nothing, avoidTolls = true))
        assertEquals(TollNote.MAY_HAVE_TOLLS, tollNote(r.copy(tolls = TollNote.MAY_HAVE_TOLLS), nothing, avoidTolls = true))
    }

    @Test fun `a charge with no price here comes before Google's no tolls`() {
        val zone = TollPrice(emptyList(), complete = false)
        val free = route(600.0).copy(tolls = TollNote.NO_TOLLS)
        assertEquals(TollNote.NO_TOLLS, tollNote(free, nothing, avoidTolls = false))
        assertEquals(TollNote.NO_TOLLS, tollNote(free, null, avoidTolls = false))
        assertEquals(TollNote.MAY_HAVE_TOLLS, tollNote(free, zone, avoidTolls = false))
        assertEquals(TollNote.MAY_HAVE_TOLLS, tollNote(route(600.0), zone, avoidTolls = true))
    }
}
