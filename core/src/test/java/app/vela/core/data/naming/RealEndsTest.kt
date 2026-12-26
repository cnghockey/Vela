package app.vela.core.data.naming

import app.vela.core.model.ExitSign
import app.vela.core.model.LatLng
import app.vela.core.model.LegTime
import app.vela.core.model.LimitSpan
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteClock
import app.vela.core.model.RouteLeg
import app.vela.core.model.TrafficSpan
import app.vela.core.model.distanceTo
import app.vela.core.nav.RouteProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Google's route between stand-ins made into the route between the real places. A made-up grid in Davis. */
class RealEndsTest {
    private val lat0 = 38.55
    private val lng0 = -121.70
    private val perLng = 111_194.93 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_194.93, lng0 + e / perLng)
    private fun path(vararg c: Pair<Double, Double>): List<LatLng> = c.toList().zipWithNext().flatMapIndexed { i, (a, b) ->
        val n = (Math.hypot(b.first - a.first, b.second - a.second) / 20.0).toInt().coerceAtLeast(1)
        ((if (i == 0) 0 else 1)..n).map { pt(a.first + (b.first - a.first) * it / n, a.second + (b.second - a.second) * it / n) }
    }
    private fun len(l: List<LatLng>) = RouteProjection.cumulative(l).last()
    private fun step(t: ManeuverType, at: LatLng, m: Double, s: Double, road: String?) = Maneuver(t, road ?: "", at, m, s, road = road)

    // Google: 8 km along Main, then 300 m up to the stand-in. The last kilometer is slow.
    private val standIn = pt(8_000.0, 300.0)
    private val line = path(0.0 to 0.0, 8_000.0 to 0.0, 8_000.0 to 300.0)
    private val google = Route(
        polyline = line,
        legs = listOf(RouteLeg(8_300.0, 800.0, 900.0, listOf(
            step(ManeuverType.DEPART, line.first(), 3_000.0, 200.0, "Main"),
            step(ManeuverType.STRAIGHT, pt(3_000.0, 0.0), 5_000.0, 540.0, "Main"),
            step(ManeuverType.TURN_LEFT, pt(8_000.0, 0.0), 300.0, 60.0, "Oak"),
            step(ManeuverType.ARRIVE, standIn, 0.0, 0.0, null),
        ))),
        distanceMeters = 8_300.0, durationSeconds = 800.0, durationInTrafficSeconds = 900.0,
        trafficSpans = listOf(TrafficSpan(2, 2_000.0, 1_000.0), TrafficSpan(1, 6_900.0, 600.0)),
        clock = RouteClock(doubleArrayOf(0.0, 7_000.0, 8_300.0), doubleArrayOf(0.0, 700.0, 900.0)),
        legTimes = listOf(LegTime(3_000.0, 200.0, 240.0), LegTime(5_300.0, 600.0, 660.0)),
        exitSigns = listOf(ExitSign(pt(2_500.0, 0.0), "4", null), ExitSign(pt(7_990.0, 0.0), "9", null)),
        stepPoints = listOf(pt(3_000.0, 0.0), pt(8_000.0, 0.0)),
        googleLegSides = listOf("left", "right"), googleLegEnds = listOf(pt(3_000.0, 0.0), standIn),
        typicalLowSeconds = 700.0, typicalHighSeconds = 1_000.0,
    )

    // The other router's way from the cut, home at (7600, -400): along Main to 7600 and 400 m down Elm.
    private val home = pt(7_600.0, -400.0)
    private val cutM = 8_000.0 - Math.sqrt(1_000.0 * 1_000.0 - 300.0 * 300.0) // where Main comes into the zone
    private val mainM = 7_600.0 - cutM
    private val open = path(cutM to 0.0, 7_600.0 to 0.0, 7_600.0 to -400.0).let {
        Route(it, listOf(RouteLeg(mainM + 400.0, mainM / 15.2 + 60.0, null, listOf(
            step(ManeuverType.DEPART, it.first(), mainM, mainM / 15.2, "Main"),
            step(ManeuverType.TURN_RIGHT, pt(7_600.0, 0.0), 400.0, 60.0, "Elm"),
            step(ManeuverType.ARRIVE, home, 0.0, 0.0, null),
        ))), mainM + 400.0, mainM / 15.2 + 60.0, null)
    }

    private fun home(): Route {
        val to = RealEnds.into(line, standIn)!!
        return RealEnds.join(google, null, 0.0, RealEnds.paced(open, byPhone = false), to)
    }

    @Test fun `google's line is cut where it comes into the zone`() {
        assertEquals(cutM, RealEnds.into(line, standIn)!!, 1.0)
        assertEquals(1_300.0 - (cutM - 7_000.0), RealEnds.out(line.reversed(), standIn)!!, 1.0)
        assertNull("never comes in", RealEnds.into(line, pt(20_000.0, 0.0)))
        assertNull("never comes out", RealEnds.out(path(0.0 to 0.0, 500.0 to 0.0), pt(0.0, 0.0)))
    }

    @Test fun `the joined route ends at the home and never goes by the stand-in`() {
        val r = home()
        assertTrue(r.polyline.last().distanceTo(home) < 1.0)
        assertTrue(r.polyline.minOf { it.distanceTo(standIn) } > 400.0)
        assertEquals(8_000.0, r.distanceMeters, 5.0)
        assertEquals(r.distanceMeters, len(r.polyline), 5.0)
        assertTrue("no jump at the joint", r.polyline.zipWithNext().maxOf { (a, b) -> a.distanceTo(b) } < 45.0)
    }

    @Test fun `its steps tile the line, with one departure and one arrival`() {
        val r = home()
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.STRAIGHT, ManeuverType.TURN_RIGHT, ManeuverType.ARRIVE), r.maneuvers.map { it.type })
        assertEquals(8_000.0, r.maneuvers.sumOf { it.distanceMeters }, 5.0)
        assertEquals(4_600.0, r.maneuvers[1].distanceMeters, 5.0)
        assertEquals("Main" to null, r.maneuvers[1].roadAt(4_500.0))
        assertEquals(listOf("Main", "Main", "Elm"), r.maneuvers.dropLast(1).map { it.road })
    }

    @Test fun `the new end takes the open router's time, lights and corners added`() {
        val r = home()
        // Google's clock: 900 s in all, the last 1,300 m at 6.5 m/s.
        val gone = (8_300.0 - cutM) / 6.5
        val tail = 1.2 * (mainM / 15.2 + 60.0)
        assertEquals(900.0 - gone + tail, r.durationInTrafficSeconds!!, 2.0)
        assertEquals(800.0 - gone / 900.0 * 800.0 + tail, r.durationSeconds, 2.0)
        assertEquals(r.durationSeconds, r.legTimes.sumOf { it.typicalSeconds }, 1.0)
        assertEquals(r.durationInTrafficSeconds!!, r.legTimes.sumOf { it.trafficSeconds!! }, 1.0)
        assertEquals(r.distanceMeters, r.legTimes.sumOf { it.distanceMeters }, 5.0)
        assertEquals(LegTime(3_000.0, 200.0, 240.0).typicalSeconds, r.legTimes[0].typicalSeconds, 0.1)
        assertEquals(r.typicalHighSeconds!! - r.durationSeconds, 200.0, 0.1)
    }

    @Test fun `traffic, clock and exits stay where they are, and those past the cut go`() {
        val r = home()
        assertEquals(2, r.trafficSpans.size)
        assertEquals(2_000.0, r.trafficSpans[0].startMeters, 5.0)
        assertEquals("ends at the cut", cutM, r.trafficSpans[1].let { it.startMeters + it.lengthMeters }, 5.0)
        assertEquals(listOf("4"), r.exitSigns.map { it.number })
        assertEquals(r.distanceMeters, r.clock!!.lengthM, 5.0)
        assertEquals(300.0 / r.clock!!.totalS, r.timeShare(0.0, 3_000.0, 8_000.0), 0.01)
        assertTrue("the open router's turn is one of the steps", r.stepPoints.any { it.distanceTo(pt(7_600.0, 0.0)) < 1.0 })
        assertEquals(listOf("left", null), r.googleLegSides)
        assertEquals(null, r.googleLegEnds.last())
    }

    @Test fun `leaving home, everything google says moves by the new start`() {
        // Google from the stand-in: 300 m down Oak, 8 km along Main the other way.
        val back = google.copy(
            polyline = line.reversed(), trafficSpans = listOf(TrafficSpan(2, 5_300.0, 1_000.0)), legTimes = emptyList(),
            legs = listOf(RouteLeg(8_300.0, 800.0, 900.0, listOf(
                step(ManeuverType.DEPART, standIn, 300.0, 60.0, "Oak"),
                step(ManeuverType.TURN_RIGHT, pt(8_000.0, 0.0), 8_000.0, 740.0, "Main"),
                step(ManeuverType.ARRIVE, pt(0.0, 0.0), 0.0, 0.0, null),
            ))), clock = null,
        )
        val ours = open.polyline.reversed().let {
            Route(it, listOf(RouteLeg(mainM + 400.0, mainM / 15.2 + 60.0, null, listOf(
                step(ManeuverType.DEPART, home, 400.0, 60.0, "Elm"), step(ManeuverType.TURN_LEFT, pt(7_600.0, 0.0), mainM, mainM / 15.2, "Main"),
                step(ManeuverType.ARRIVE, it.last(), 0.0, 0.0, null),
            ))), mainM + 400.0, mainM / 15.2 + 60.0, null)
        }
        val from = RealEnds.out(back.polyline, standIn)!!
        val r = RealEnds.join(back, RealEnds.paced(ours, byPhone = false), from, null, 0.0)
        assertTrue(r.polyline.first().distanceTo(home) < 1.0)
        assertTrue(r.polyline.last().distanceTo(pt(0.0, 0.0)) < 1.0)
        assertEquals(8_000.0, r.distanceMeters, 5.0)
        // The jam sits at 3,000 to 2,000 m from the far end, on the same road as before.
        assertEquals(5_000.0, r.trafficSpans.single().startMeters, 6.0)
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE), r.maneuvers.map { it.type })
        assertEquals(8_000.0, r.maneuvers.sumOf { it.distanceMeters }, 6.0)
        assertEquals(1, r.maneuvers.count { it.road == "Main" })
        assertEquals(listOf("left", "right"), r.googleLegSides)
    }

    @Test fun `a finished route keeps its limits and its line to draw`() {
        val done = google.copy(
            limitSpans = listOf(LimitSpan(0.0, 6_000.0, 90.0), LimitSpan(6_000.0, 2_300.0, 50.0)),
            drawPolyline = line.map { LatLng(it.lat + 5.0 / 111_194.93, it.lng) },
        )
        val r = RealEnds.join(done, null, 0.0, open.copy(limitSpans = listOf(LimitSpan(mainM, 400.0, 30.0))), RealEnds.into(line, standIn)!!)
        assertEquals(listOf(90.0, 50.0, 30.0), r.limitSpans.map { it.kmh })
        assertEquals("the second ends at the cut", cutM, r.limitSpans[1].let { it.startMeters + it.lengthMeters }, 1.0)
        assertEquals(8_000.0, r.limitSpans[2].let { it.startMeters + it.lengthMeters }, 1.0)
        val drawn = r.drawPolyline!!
        assertTrue(drawn.last().distanceTo(home) < 1.0 && drawn.first().distanceTo(done.drawPolyline!!.first()) < 1.0)
        assertTrue(drawn.minOf { it.distanceTo(standIn) } > 400.0)
    }

    @Test fun `a route that google's line follows still says so with its real ends`() {
        val on = google.copy(source = app.vela.core.model.RouteSource.OSRM, followsGoogle = true)
        assertTrue(RealEnds.join(on, null, 0.0, open, RealEnds.into(line, standIn)!!)!!.followsGoogle)
    }

    @Test fun `with no router a straight line ends the trip`() {
        val r = RealEnds.join(google, null, 0.0, RealEnds.straight(listOf(standIn, home)), len(line))
        assertTrue(r.polyline.last().distanceTo(home) < 1.0)
        assertEquals(8_300.0 + standIn.distanceTo(home), r.distanceMeters, 5.0)
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.STRAIGHT, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE), r.maneuvers.map { it.type })
        assertEquals(r.distanceMeters, r.maneuvers.sumOf { it.distanceMeters }, 5.0)
    }
}
