package app.vela.core.nav

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stops a drive resumed after its process died goes on through (SPEC 4.6, Resume after the app was killed). Davis fixture. */
class ResumeStopsTest {
    @Test fun `the stops ahead come back as they were, the silent ones too`() {
        val stops = listOf(
            NavSession.NavStop(LatLng(38.5449, -121.7405), "Davis Food Co-op, \"G\" St; [2]"),
            NavSession.NavStop(LatLng(38.5531, -121.6947), "", silent = true),
            NavSession.NavStop(LatLng(38.5816, -121.4944), "Sacramento"),
        )
        assertEquals(stops, ResumeStops.decode(ResumeStops.encode(stops)))
    }

    @Test fun `a stop that is a place is that place again after the restart`() {
        val at = LatLng(38.5601, -121.7401)
        app.vela.core.data.DestinationPlaces.clear()
        app.vela.core.data.DestinationPlaces.remember(at, "Gas station, 1 Covell Blvd, Davis", "0x5:0x6")
        val saved = ResumeStops.encode(listOf(NavSession.NavStop(at, "Gas station"), NavSession.NavStop(LatLng(38.5816, -121.4944), "Sacramento")))
        app.vela.core.data.DestinationPlaces.clear() // the process died
        val stops = ResumeStops.decode(saved)
        assertEquals("0x5:0x6", app.vela.core.data.DestinationPlaces.at(stops[0].location)?.featureId)
        assertEquals("Gas station, 1 Covell Blvd, Davis", app.vela.core.data.DestinationPlaces.at(stops[0].location)?.text)
        assertEquals(null, app.vela.core.data.DestinationPlaces.at(stops[1].location))
        app.vela.core.data.DestinationPlaces.clear()
    }

    @Test fun `none, or an unreadable record, is no stops`() {
        assertTrue(ResumeStops.decode(ResumeStops.encode(emptyList())).isEmpty())
        assertTrue(ResumeStops.decode(null).isEmpty())
        assertTrue(ResumeStops.decode("not json").isEmpty())
        assertTrue(ResumeStops.decode("""[{"lat":38.5}]""").isEmpty())
    }
}
