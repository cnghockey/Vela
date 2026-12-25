package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import app.vela.core.nav.RouteProjection
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Where the phone's last streets take over from the asked route. A made-up road in Davis: the
 *  asked route runs west along the x axis to the stand-in, and the home is 400 m south of that. */
class HomeTripsTest {
    private val lat0 = 38.55
    private val lng0 = -121.70
    private val perLng = 111_194.93 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_194.93, lng0 + e / perLng)
    private fun x(p: LatLng) = (p.lng - lng0) * perLng

    private val standIn = pt(0.0, 0.0)
    private val home = pt(0.0, -400.0)
    private val far = pt(12_000.0, 0.0)
    private val notes = ArrayList<String>()
    private val asked = ArrayList<List<LatLng>>()

    /** The phone's seconds for a way that starts at x = [Double] meters and ends at the home. */
    private var homeS: (Double) -> Double? = { it / 10 + 60 }
    /** The way home from there sets off the other way. */
    private var back: (Double) -> Boolean = { false }

    private fun line(vararg c: LatLng): List<LatLng> = c.toList().zipWithNext().flatMapIndexed { i, (a, b) ->
        val n = (a.distanceTo(b) / 20.0).toInt().coerceAtLeast(1)
        ((if (i == 0) 0 else 1)..n).map { LatLng(a.lat + (b.lat - a.lat) * it / n, a.lng + (b.lng - a.lng) * it / n) }
    }
    private fun route(l: List<LatLng>, s: Double): Route {
        val m = RouteProjection.cumulative(l).last()
        return Route(l, listOf(RouteLeg(m, s, null, listOf(
            Maneuver(ManeuverType.DEPART, "", l.first(), m, s), Maneuver(ManeuverType.ARRIVE, "", l.last(), 0.0, 0.0),
        ))), m, s, null)
    }

    private fun drive(points: List<LatLng>): Route? {
        asked += points
        val (a, b) = points
        if (b != home) return route(line(a, b), a.distanceTo(b) / 10)
        val s = homeS(x(a)) ?: return null
        return route(if (back(x(a))) line(a, pt(x(a) + 300.0, 0.0), pt(x(a) + 300.0, -400.0), home) else line(a, pt(0.0, 0.0), home), s)
    }

    private val phone = object : RouteEngine {
        override fun isReady(mode: TravelMode) = true
        override fun covers(origin: LatLng, destination: LatLng, mode: TravelMode) = true
        override fun route(origin: LatLng, destination: LatLng, mode: TravelMode, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, departBearingDeg: Double?, maxMs: Long?) =
            listOf(route(line(origin, destination), origin.distanceTo(destination) / 10))
    }
    private val trips = HomeTrips(OkHttpClient.Builder().addInterceptor { error("a request") }.build(), phone, chain = { p, _, _, _ -> drive(p) }, say = { notes += it })

    @Before fun save() {
        HomeShield.store = object : HomeShield.Store {
            override fun places() = listOf(home)
            override fun standIns() = listOf(HomeShield.StandIn(home, standIn))
            override fun keep(all: List<HomeShield.StandIn>) = error("there is one already")
        }
    }
    @After fun reset() = HomeShield.reset()

    private fun home() = runBlocking {
        trips.routes(far, emptyList(), home, TravelMode.DRIVE, null) { t ->
            assertEquals(standIn, t.to)
            listOf(route(line(t.from, t.to), 1_200.0))
        }
    }.single()
    private val joint get() = asked.last { it.last() == home }.first()

    @Test fun `the phone takes over where the route comes into the zone`() {
        val r = home()
        assertTrue(r.polyline.last().distanceTo(home) < 1.0)
        assertTrue(asked.any { Math.abs(x(it.first()) - 1_000.0) < 5.0 && it.last() == home })
        assertFalse(notes.single(), "further out" in notes.single())
        assertEquals(12_400.0, r.distanceMeters, 5.0)
    }

    @Test fun `and further out when that saves most of a minute`() {
        // From 1 km a long way round; from 4 km there is the right exit.
        homeS = { if (it < 1_500.0) 1_500.0 else 400.0 }
        val r = home()
        assertTrue(notes.single(), "1 joined further out" in notes.single())
        assertEquals(4_000.0, x(joint), 5.0)
        assertTrue(r.polyline.last().distanceTo(home) < 1.0)
    }

    @Test fun `not for a few seconds, which would cost the traffic there`() {
        homeS = { if (it < 1_500.0) 200.0 else 450.0 }
        home()
        assertFalse(notes.single(), "further out" in notes.single())
    }

    @Test fun `a way that turns the car round at the joint is not taken when the other does not`() {
        back = { it < 1_500.0 }
        home()
        assertTrue(notes.single(), "1 joined further out" in notes.single())
    }

    @Test fun `but it is when there is no other, before a straight line`() {
        back = { true }
        val r = home()
        assertFalse(notes.single(), "straight" in notes.single())
        assertTrue(r.polyline.last().distanceTo(home) < 1.0)
        homeS = { null }
        trips.apply { notes.clear() }
        HomeTrips(OkHttpClient(), phone, chain = { p, _, _, _ -> drive(p) }, say = { notes += it }).let { fresh ->
            val s = runBlocking { fresh.routes(far, emptyList(), home, TravelMode.DRIVE, null) { t -> listOf(route(line(t.from, t.to), 1_200.0)) } }.single()
            assertTrue(notes.single(), "1 straight" in notes.single())
            assertTrue(s.polyline.last().distanceTo(home) < 1.0)
        }
    }
}
