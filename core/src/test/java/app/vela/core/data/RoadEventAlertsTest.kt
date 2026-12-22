package app.vela.core.data

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class RoadEventAlertsTest {
    // North along one meridian: 0.2 degree of latitude, about 22 km. 0.01 degree is about 1.1 km.
    private val route = listOf(LatLng(38.0, -121.0), LatLng(38.1, -121.0), LatLng(38.2, -121.0))
    private val noon = ZonedDateTime.of(2026, 11, 3, 12, 0, 0, 0, QuebecRoadEvents.ZONE).toInstant().toEpochMilli() // a Tuesday

    private fun along(vararg ev: RoadEvent, at: Long = noon) = RoadEventAlerts.onRoute(route, ev.toList(), at)

    private fun radar(lat: Double, lng: Double, vararg dirs: Compass) =
        RoadEvent(RoadEventKind.PHOTO_RADAR, listOf(LatLng(lat, lng)), dirs.toSet())

    private fun line(kind: RoadEventKind, lat1: Double, lat2: Double, lng: Double = -121.0001, vararg dirs: Compass) =
        RoadEvent(kind, listOf(LatLng(lat1, lng), LatLng(lat2, lng)), dirs.toSet())

    @Test
    fun aRadarSiteOnTheRoadIsOnTheRouteAtItsDistance() {
        val out = along(radar(38.1, -121.0003))
        assertEquals(1, out.size)
        assertEquals(RoadEventKind.PHOTO_RADAR, out[0].kind)
        assertEquals(11_130.0, out[0].atM, 60.0)
    }

    @Test
    fun aRadarSiteOneHundredMetersOffIsNotOnTheRoute() {
        assertTrue(along(radar(38.1, -120.9988)).isEmpty())
    }

    @Test
    fun aRadarSiteForTheOtherDirectionIsLeftOut() {
        // The route runs north.
        assertEquals(1, along(radar(38.1, -121.0003, Compass.NORTH)).size)
        assertTrue(along(radar(38.1, -121.0003, Compass.SOUTH)).isEmpty())
        assertEquals(1, along(radar(38.1, -121.0003, Compass.SOUTH, Compass.NORTH)).size)
        // An east-west site is 90 degrees off, inside the tolerance.
        assertEquals(1, along(radar(38.1, -121.0003, Compass.EAST)).size)
    }

    @Test
    fun aWorkZoneAlongTheRoadIsOnTheRouteWithItsLength() {
        val out = along(line(RoadEventKind.WORK, 38.05, 38.06))
        assertEquals(1, out.size)
        assertEquals(5_565.0, out[0].atM, 60.0)
        assertEquals(1_113.0, out[0].lengthM, 60.0)
    }

    @Test
    fun aRoadThatOnlyCrossesTheRouteIsNotOnIt() {
        // East-west across the route, 350 m long: it touches the line at three steps.
        val crossing = RoadEvent(RoadEventKind.CLOSURE, listOf(LatLng(38.1, -121.002), LatLng(38.1, -120.998)))
        assertTrue(along(crossing).isEmpty())
    }

    @Test
    fun aWorkZoneForTheOtherDirectionIsLeftOut() {
        assertTrue(along(line(RoadEventKind.WORK, 38.05, 38.06, dirs = arrayOf(Compass.SOUTH))).isEmpty())
        assertEquals(1, along(line(RoadEventKind.WORK, 38.05, 38.06, dirs = arrayOf(Compass.NORTH))).size)
    }

    @Test
    fun aZoneThatIsNotInForceIsLeftOut() {
        val over = line(RoadEventKind.WORK, 38.05, 38.06).copy(untilMs = noon - 1)
        val weekdays = line(RoadEventKind.WORK, 38.05, 38.06).copy(schedule = Schedule.WEEKDAYS)
        val saturday = ZonedDateTime.of(2026, 11, 7, 12, 0, 0, 0, QuebecRoadEvents.ZONE).toInstant().toEpochMilli()
        assertTrue(along(over).isEmpty())
        assertEquals(1, along(weekdays).size)
        assertTrue(along(weekdays, at = saturday).isEmpty())
    }

    @Test
    fun zonesTheMinistryCutIntoPiecesAreOneAnnouncement() {
        val out = along(line(RoadEventKind.WORK, 38.05, 38.06), line(RoadEventKind.WORK, 38.0605, 38.07))
        assertEquals(1, out.size)
        assertEquals(5_565.0, out[0].atM, 60.0)
        assertEquals(2_226.0, out[0].lengthM, 120.0)
    }

    @Test
    fun differentKindsAreNotMerged() {
        val out = along(line(RoadEventKind.WORK, 38.05, 38.06), line(RoadEventKind.CLOSURE, 38.0605, 38.07))
        assertEquals(listOf(RoadEventKind.WORK, RoadEventKind.CLOSURE), out.map { it.kind })
    }

    @Test
    fun eventsComeInOrderAlongTheRoute() {
        val out = along(radar(38.15, -121.0003), line(RoadEventKind.WORK, 38.02, 38.03))
        assertEquals(listOf(RoadEventKind.WORK, RoadEventKind.PHOTO_RADAR), out.map { it.kind })
        assertTrue(out[0].atM < out[1].atM)
    }

    @Test
    fun aRouteWithoutALineHasNoEvents() {
        assertTrue(RoadEventAlerts.onRoute(listOf(LatLng(38.0, -121.0)), listOf(radar(38.0, -121.0)), noon).isEmpty())
    }

    private val work = RoadEventAlerts.OnRoute(RoadEventKind.WORK, 5_000.0, 800.0)
    private val cam = RoadEventAlerts.OnRoute(RoadEventKind.PHOTO_RADAR, 5_000.0, 0.0)

    @Test
    fun aWorkZoneIsAnnouncedAboutFortyFiveSecondsAhead() {
        // 28 m/s: a lead of 1,260 m.
        assertNull(RoadEventAlerts.due(listOf(work), 3_600.0, 28.0, emptySet()))
        assertEquals(0, RoadEventAlerts.due(listOf(work), 3_800.0, 28.0, emptySet()))
    }

    @Test
    fun aRadarSiteIsAnnouncedWithTheCameraLead() {
        // 28 m/s: a lead of 336 m.
        assertNull(RoadEventAlerts.due(listOf(cam), 4_500.0, 28.0, emptySet()))
        assertEquals(0, RoadEventAlerts.due(listOf(cam), 4_700.0, 28.0, emptySet()))
    }

    @Test
    fun theLeadOfAWorkZoneIsHeldBetweenFiveHundredMetersAndTwoAndAHalfKilometers() {
        assertEquals(500.0, RoadEventAlerts.leadM(RoadEventKind.WORK, 3.0), 0.01)
        assertEquals(2_500.0, RoadEventAlerts.leadM(RoadEventKind.CLOSURE, 60.0), 0.01)
    }

    @Test
    fun anEventIsAnnouncedOnceAndNotWhenPassedOrWhenStopped() {
        val key = RoadEventAlerts.key(work)
        assertNull(RoadEventAlerts.due(listOf(work), 3_800.0, 28.0, setOf(key)))
        assertNull(RoadEventAlerts.due(listOf(work), 5_100.0, 28.0, emptySet()))
        assertNull(RoadEventAlerts.due(listOf(work), 3_800.0, 1.0, emptySet()))
    }

    @Test
    fun theNearestEventDueGoesFirst() {
        val near = RoadEventAlerts.OnRoute(RoadEventKind.CLOSURE, 4_200.0, 100.0)
        assertEquals(1, RoadEventAlerts.due(listOf(work, near), 3_800.0, 28.0, emptySet()))
    }

    @Test
    fun theKeyIsStableAcrossAFewMetersOfDrift() {
        assertEquals(RoadEventAlerts.key(work.copy(atM = 5_002.0)), RoadEventAlerts.key(work.copy(atM = 4_998.0)))
        assertTrue(RoadEventAlerts.key(work) != RoadEventAlerts.key(cam))
    }

    // --- the other agencies' files ---------------------------------------------------------------

    @Test
    fun aStretchGivenByItsTwoEndsNeedsBothOnTheRoute() {
        val on = RoadEvent(RoadEventKind.WORK, listOf(LatLng(38.06, -121.0001), LatLng(38.05, -121.0001)), endsOnly = true)
        val out = along(on).single()
        assertEquals(5_565.0, out.atM, 60.0)
        assertEquals(1_113.0, out.lengthM, 60.0)
        assertTrue(along(on.copy(line = listOf(LatLng(38.05, -121.0001), LatLng(38.06, -121.01)))).isEmpty())
    }

    @Test
    fun aOneWayLineCountsOnlyForItsOwnTraffic() {
        val north = RoadEvent(RoadEventKind.WORK, listOf(LatLng(38.05, -121.0001), LatLng(38.06, -121.0001)), oneWay = true)
        assertEquals(1, along(north).size)
        assertTrue(along(north.copy(line = north.line.reversed())).isEmpty())
    }

    @Test
    fun aPointOnACrossingRoadIsLeftOutByItsDirection() {
        val point = RoadEvent(RoadEventKind.WORK, listOf(LatLng(38.05, -121.0001)), setOf(Compass.NORTH))
        assertEquals(1, along(point).size)
        assertTrue(along(point.copy(directions = setOf(Compass.EAST))).isEmpty())
    }

    @Test
    fun aPointThatNamesItsStreetCountsOnlyOnThatStreet() {
        val e = RoadEvent(RoadEventKind.CLOSURE, listOf(LatLng(38.05, -121.0001)), roads = listOf("Bank"))
        fun on(name: String?) = RoadEventAlerts.onRoute(route, listOf(e), noon) { name to null }.size
        assertEquals(1, on("Bank Street"))
        assertEquals(0, on("Riverside Drive")) // the closed street only crosses the one driven
        assertEquals(0, on(null))
        // With a direction to go by, an unknown road does not drop a work zone. It does a closure.
        fun unknown(kind: RoadEventKind) =
            RoadEventAlerts.onRoute(route, listOf(e.copy(kind = kind, directions = setOf(Compass.NORTH))), noon) { null to null }.size
        assertEquals(1, unknown(RoadEventKind.WORK))
        assertEquals(0, unknown(RoadEventKind.CLOSURE))
    }

    @Test
    fun aLongRouteGivesTheSameMetersAsItsStretchNearTheEvent() {
        val long = (0..4000).map { LatLng(38.0 + it * 0.001, -121.0) }
        val e = line(RoadEventKind.WORK, 41.0, 41.01)
        val out = RoadEventAlerts.onRoute(long, listOf(e), noon).single()
        assertEquals(333_900.0, out.atM, 700.0)
        assertEquals(1_113.0, out.lengthM, 60.0)
    }
}
