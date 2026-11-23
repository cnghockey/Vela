package app.vela.core.data

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class QuebecRoadEventsTest {
    private val zone: ZoneId = QuebecRoadEvents.ZONE

    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0): Long =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone).toInstant().toEpochMilli()

    // Trimmed from the ministry's files (ms:radars_photos, ms:chantiers_mtmdet, ms:evenements): the
    // property names and values are the real ones, each line cut to a few points.
    private val radars = """{"type":"FeatureCollection","features":[
        {"type":"Feature","properties":{"region":"Capitale-Nationale","description":"Boulevard Chauveau Ouest, entre la route de l'Aéroport et la bretelle d'accès à l'autoroute Henri-IV, en direction sud","typeAppareil":"Radar photo mobile"},"geometry":{"type":"Point","coordinates":[-71.375034,46.815001]}},
        {"type":"Feature","properties":{"region":"Montréal","description":"Boulevard René-Lévesque (Est et Ouest), entre l'avenue Hope et l'avenue Papineau.","typeAppareil":"Radar photo mobile"},"geometry":{"type":"Point","coordinates":[-73.567297,45.501902]}},
        {"type":"Feature","properties":{"region":"Capitale-Nationale","description":"Route 138, à l'intersection de la rue Casgrain","typeAppareil":"Radar photo fixe et surveillance au feu rouge"},"geometry":{"type":"Point","coordinates":[-71.0942,46.91227]}},
        {"type":"Feature","properties":{"region":"Chaudière-Appalaches","description":"Route 112 en direction nord-est, dénommée boulevard Frontenac Est, à l'intersection du boulevard Ouellet","typeAppareil":"Appareil de surveillance au feu rouge"},"geometry":{"type":"Point","coordinates":[-71.3026,46.1103]}}
    ]}"""

    private val works = """{"type":"FeatureCollection","features":[
        {"type":"Feature","properties":{"entraveType":"Mineure (semaine)","debut":"2026/11/02 07:00:00","fin":"2026/11/02 16:00:00","direction":"Sud et nord","routeAutoroute":""},"geometry":{"type":"LineString","coordinates":[[-72.635019,45.418555],[-72.63455,45.418525],[-72.632918,45.418422]]}},
        {"type":"Feature","properties":{"entraveType":"Majeure (fin de semaine)","debut":"2026/11/01 21:30:00","fin":"2026/11/02 05:00:00","direction":"Nord","routeAutoroute":"15"},"geometry":{"type":"LineString","coordinates":[[-73.610379,45.473198],[-73.610468,45.473231],[-73.610653,45.4733]]}},
        {"type":"Feature","properties":{"entraveType":"Majeure (semaine et fin de semaine)","debut":"2025/02/17 06:00:00","fin":"2029/12/31 23:58:00","direction":"Dans une direction à la fois","routeAutoroute":"15"},"geometry":{"type":"LineString","coordinates":[[-73.452131,45.008858],[-73.452142,45.009445],[-73.452116,45.00953]]}}
    ]}"""

    private val events = """{"type":"FeatureCollection","features":[
        {"type":"Feature","properties":{"entrave":"Fermeture","direction":"OUEST et EST","enVigueurDepuis":"2026-09-09T12:39:00","cause":"Travaux"},"geometry":{"type":"LineString","coordinates":[[-71.645809,48.547063],[-71.643698,48.546082],[-71.64351,48.545582]]}},
        {"type":"Feature","properties":{"entrave":"Circulation en alternance","direction":"OUEST et EST","enVigueurDepuis":"2025-07-30T11:17:00","cause":"Mesures préventives"},"geometry":{"type":"LineString","coordinates":[[-75.644408,45.673633],[-75.643941,45.673896]]}},
        {"type":"Feature","properties":{"entrave":"Pour les mises à jour sur l’état du service de traversier, consultez le site Web de la traverse.","direction":"","enVigueurDepuis":"2026-04-02T11:53:00","cause":""},"geometry":{"type":"LineString","coordinates":[[-69.873068,47.839941],[-69.866205,47.827503]]}},
        {"type":"Feature","properties":{"entrave":"Stationnement des véhicules lourds fermé","direction":"NORD","enVigueurDepuis":"2026-09-28T15:43:00","cause":"Travaux"},"geometry":{"type":"LineString","coordinates":[[-74.067389,45.841821],[-74.067586,45.842259]]}},
        {"type":"Feature","properties":{"entrave":"Fermeture de 1 voie sur 2","direction":"SUD","enVigueurDepuis":"2026-09-02T10:02:00","cause":"Mesures préventives"},"geometry":{"type":"LineString","coordinates":[[-70.78481,46.251958],[-70.781693,46.250157]]}}
    ]}"""

    @Test
    fun theRadarSitesThatWatchSpeedAreKeptAndAPureRedLightCameraIsNot() {
        val out = QuebecRoadEvents.parseRadars(radars)
        assertEquals(3, out.size)
        assertTrue(out.all { it.kind == RoadEventKind.PHOTO_RADAR })
        // The file gives longitude first.
        assertEquals(LatLng(46.815001, -71.375034), out[0].line.single())
        assertEquals(LatLng(46.91227, -71.0942), out[2].line.single())
    }

    @Test
    fun aRadarSiteTakesItsDirectionFromTheWordsAfterEnDirection() {
        val out = QuebecRoadEvents.parseRadars(radars)
        // "Boulevard Chauveau Ouest, ... en direction sud": the street's own "Ouest" is not read.
        assertEquals(setOf(Compass.SOUTH), out[0].directions)
        // "(Est et Ouest)" in brackets.
        assertEquals(setOf(Compass.EAST, Compass.WEST), out[1].directions)
        // No direction stated: every direction.
        assertEquals(emptySet<Compass>(), out[2].directions)
    }

    @Test
    fun aCompassPointInAStreetNameIsNotADirection() {
        assertEquals(emptySet<Compass>(), QuebecRoadEvents.radarDirections("Rue de l'Est, à l'intersection du boulevard Nord"))
        assertEquals(setOf(Compass.NORTH, Compass.EAST), QuebecRoadEvents.radarDirections("Route 112 en direction nord-est, dénommée boulevard Frontenac Est"))
    }

    @Test
    fun ouestIsNotReadAsEst() {
        assertEquals(setOf(Compass.WEST, Compass.EAST), QuebecRoadEvents.directions("Ouest et est"))
        assertEquals(setOf(Compass.SOUTH, Compass.NORTH), QuebecRoadEvents.directions("SUD et NORD"))
        assertEquals(setOf(Compass.WEST), QuebecRoadEvents.directions("OUEST"))
        assertEquals(emptySet<Compass>(), QuebecRoadEvents.directions("Dans une direction à la fois"))
        assertEquals(emptySet<Compass>(), QuebecRoadEvents.directions(""))
    }

    @Test
    fun aWorkZoneCarriesItsScheduleDatesAndDirections() {
        val out = QuebecRoadEvents.parseWorks(works)
        assertEquals(3, out.size)
        assertTrue(out.all { it.kind == RoadEventKind.WORK })
        assertEquals(Schedule.WEEKDAYS, out[0].schedule)
        assertEquals(Schedule.WEEKEND, out[1].schedule)
        assertEquals(Schedule.ALWAYS, out[2].schedule)
        assertEquals(ms(2026, 11, 2, 7), out[0].fromMs)
        assertEquals(ms(2026, 11, 2, 16), out[0].untilMs)
        assertEquals(setOf(Compass.SOUTH, Compass.NORTH), out[0].directions)
        assertEquals(setOf(Compass.NORTH), out[1].directions)
        assertEquals(emptySet<Compass>(), out[2].directions)
        assertEquals(LatLng(45.418555, -72.635019), out[0].line.first())
        assertEquals(3, out[0].line.size)
    }

    @Test
    fun aFullClosureIsAClosureALaneOrAlternatingTrafficIsARestrictionAndNoticesAboutOtherThingsAreDropped() {
        val out = QuebecRoadEvents.parseEvents(events)
        assertEquals(listOf(RoadEventKind.CLOSURE, RoadEventKind.RESTRICTION, RoadEventKind.RESTRICTION), out.map { it.kind })
        assertEquals(ms(2026, 9, 9, 12, 39), out[0].fromMs)
        assertEquals(setOf(Compass.WEST, Compass.EAST), out[0].directions)
        // "Fermeture de 1 voie sur 2" closes a lane, not the road.
        assertEquals(setOf(Compass.SOUTH), out[2].directions)
    }

    @Test
    fun nothingParsesFromAnswerThatIsNotAFeatureCollection() {
        assertEquals(emptyList<RoadEvent>(), QuebecRoadEvents.parseRadars("<html>502</html>"))
        assertEquals(emptyList<RoadEvent>(), QuebecRoadEvents.parseWorks("""{"type":"ExceptionReport"}"""))
        assertEquals(emptyList<RoadEvent>(), QuebecRoadEvents.parseEvents(""))
    }

    private fun event(schedule: Schedule = Schedule.ALWAYS, from: Long? = null, until: Long? = null) =
        RoadEvent(RoadEventKind.WORK, listOf(LatLng(45.0, -73.0)), fromMs = from, untilMs = until, schedule = schedule)

    @Test
    fun anEventIsInForceOnlyBetweenItsDates() {
        val e = event(from = ms(2026, 11, 2, 7), until = ms(2026, 11, 2, 16))
        assertFalse(QuebecRoadEvents.inForce(e, ms(2026, 11, 2, 6, 59)))
        assertTrue(QuebecRoadEvents.inForce(e, ms(2026, 11, 2, 7)))
        assertTrue(QuebecRoadEvents.inForce(e, ms(2026, 11, 2, 16)))
        assertFalse(QuebecRoadEvents.inForce(e, ms(2026, 11, 2, 16, 1)))
        assertTrue(QuebecRoadEvents.inForce(event(), ms(2030, 1, 1, 0)))
    }

    @Test
    fun aWeekdayZoneHoldsFromMondayToFriday() {
        val e = event(Schedule.WEEKDAYS)
        assertTrue(QuebecRoadEvents.inForce(e, ms(2026, 11, 3, 10))) // Tuesday
        assertTrue(QuebecRoadEvents.inForce(e, ms(2026, 11, 6, 23))) // Friday
        assertFalse(QuebecRoadEvents.inForce(e, ms(2026, 11, 7, 10))) // Saturday
        assertFalse(QuebecRoadEvents.inForce(e, ms(2026, 11, 8, 10))) // Sunday
    }

    @Test
    fun aWeekendZoneRunsFromFridayFiveToMondaySix() {
        val e = event(Schedule.WEEKEND)
        assertFalse(QuebecRoadEvents.inForce(e, ms(2026, 11, 6, 16, 59))) // Friday
        assertTrue(QuebecRoadEvents.inForce(e, ms(2026, 11, 6, 17)))
        assertTrue(QuebecRoadEvents.inForce(e, ms(2026, 11, 7, 3))) // Saturday
        assertTrue(QuebecRoadEvents.inForce(e, ms(2026, 11, 8, 22))) // Sunday
        assertTrue(QuebecRoadEvents.inForce(e, ms(2026, 11, 9, 5, 59))) // Monday
        assertFalse(QuebecRoadEvents.inForce(e, ms(2026, 11, 9, 6)))
        assertFalse(QuebecRoadEvents.inForce(e, ms(2026, 11, 11, 12))) // Wednesday
    }

    @Test
    fun theMinisryAnswersOnlyForQuebec() {
        assertTrue(QuebecRoadEvents.inQuebec(LatLng(45.50, -73.57))) // Montreal
        assertTrue(QuebecRoadEvents.inQuebec(LatLng(46.81, -71.21))) // Quebec City
        assertFalse(QuebecRoadEvents.inQuebec(LatLng(38.54, -121.74))) // Davis
        assertFalse(QuebecRoadEvents.inQuebec(LatLng(43.65, -79.38))) // Toronto
        assertNotNull(QuebecRoadEvents.RADARS_URL)
    }
}
