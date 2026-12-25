package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.model.destinationPoint
import app.vela.core.model.distanceTo
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Google may see of a trip or a search near Home or Work. The home is a made-up one in Davis. */
class HomeShieldTest {
    private val home = LatLng(38.55, -121.70)
    private val work = home.destinationPoint(9_000.0, 90.0)
    private val far = home.destinationPoint(20_000.0, 45.0)

    private class Kept(var places: List<LatLng>, var all: List<HomeShield.StandIn> = emptyList()) : HomeShield.Store {
        override fun places() = places
        override fun standIns() = all
        override fun keep(all: List<HomeShield.StandIn>) { this.all = all }
    }

    private var asked = 0

    /** An open router that moves a point by nothing and drives 1.3 times the straight way, or 9 times
     *  it to the points [bad] picks. */
    private fun router(up: Boolean = true, bad: (Int) -> Boolean = { false }): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val r = chain.request()
        assertTrue(r.url.encodedPath, "/routed-car/route/v1/driving/" in r.url.encodedPath)
        val n = asked++
        val pts = r.url.encodedPath.substringAfterLast('/').split(';').map { it.split(',').let { (x, y) -> LatLng(y.toDouble(), x.toDouble()) } }
        assertEquals(pts.first(), pts.last())
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(if (up) 200 else 503).message("").body(roundTrip(pts[0], pts[1], if (bad(n)) 9.0 else 1.3).toResponseBody()).build()
    }.build()

    /** The phone's router, with roads within [reachM] of the home. It drives 1.3 times the straight way. */
    private inner class Phone(private val reachM: Double, private val roadOffM: Double = 0.0) : RouteEngine {
        var asked = 0
        override fun isReady(mode: TravelMode) = reachM > 0.0
        override fun covers(origin: LatLng, destination: LatLng, mode: TravelMode) = maxOf(origin.distanceTo(home), destination.distanceTo(home)) <= reachM
        override fun route(origin: LatLng, destination: LatLng, mode: TravelMode, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, departBearingDeg: Double?, maxMs: Long?): List<Route> {
            asked++
            val m = origin.distanceTo(destination) * 1.3
            return listOf(Route(listOf(origin.destinationPoint(roadOffM, 0.0), destination), emptyList(), m, m / 10, null))
        }
    }
    private val bare = Phone(0.0)

    private fun roundTrip(place: LatLng, at: LatLng, out: Double, back: Double = out): String {
        val m = place.distanceTo(at)
        fun point(p: LatLng) = """{"location":[${p.lng},${p.lat}]}"""
        return """{"code":"Ok","routes":[{"legs":[{"distance":${m * out}},{"distance":${m * back}}]}],"waypoints":[${point(place)},${point(at)},${point(place)}]}"""
    }

    private fun with(vararg places: LatLng) = Kept(places.toList()).also { HomeShield.store = it }

    @After fun reset() = HomeShield.reset()

    @Test fun `with no home saved a trip goes out as it is, and nothing is asked`() {
        with()
        val t = HomeShield.trip(router(), bare, home, listOf(work), far)!!
        assertEquals(listOf(home, far, listOf(work)), listOf(t.from, t.to, t.stops))
        assertNull(t.start); assertNull(t.end)
        assertEquals(0, asked)
    }

    @Test fun `a trip home ends at a stand-in, the same one every time`() {
        val kept = with(home)
        val http = router()
        val t = HomeShield.trip(http, bare, far, emptyList(), home)!!
        assertEquals(far, t.from)
        assertTrue("${t.to.distanceTo(home)}", t.to.distanceTo(home) in 295.0..605.0)
        assertEquals(listOf(home), t.end!!.real)
        repeat(20) { assertEquals(t.to, HomeShield.trip(http, bare, far, emptyList(), home)!!.to) }
        assertEquals("one request for good", 1, asked)
        // The other way, and from anywhere on the block.
        assertEquals(t.to, HomeShield.trip(http, bare, home, emptyList(), far)!!.from)
        assertEquals(t.to, HomeShield.trip(http, bare, home.destinationPoint(120.0, 10.0), emptyList(), far)!!.from)
        assertEquals(1, kept.all.size)
    }

    @Test fun `a home cleared and saved again a door away keeps its stand-in`() {
        val kept = with(home)
        val first = HomeShield.trip(router(), bare, far, emptyList(), home)!!.to
        kept.places = emptyList()
        assertEquals(home, HomeShield.trip(router(), bare, far, emptyList(), home)!!.to)
        val door = home.destinationPoint(40.0, 200.0)
        kept.places = listOf(door)
        assertEquals(first, HomeShield.trip(router(), bare, far, emptyList(), door)!!.to)
        assertEquals(1, asked)
    }

    @Test fun `stand-ins are drawn all round the home, not on a circle`() {
        val at = List(200) { HomeShield.reset(); with(home); HomeShield.trip(router(), bare, far, emptyList(), home)!!.to }
        assertTrue(at.map { it.distanceTo(home) }.let { d -> d.min() < 360.0 && d.max() > 560.0 })
        for (east in listOf(false, true)) for (north in listOf(false, true))
            assertTrue("$east $north", at.count { (it.lng > home.lng) == east && (it.lat > home.lat) == north } in 25..80)
    }

    @Test fun `the zone is round the stand-in, so its middle is not the home`() {
        val s = home.destinationPoint(550.0, 90.0)
        Kept(listOf(home), listOf(HomeShield.StandIn(home, s))).also { HomeShield.store = it }
        fun from(p: LatLng) = HomeShield.trip(router(), bare, p, emptyList(), far)!!.from
        // 900 m east of the stand-in is 1,450 m from the home, and hidden; 900 m west of the home is
        // 1,450 m from the stand-in, and not.
        assertEquals(s, from(s.destinationPoint(900.0, 90.0)))
        val west = home.destinationPoint(900.0, 270.0)
        assertEquals(west, from(west))
        assertEquals(s, from(home))
    }

    @Test fun `no road report leaves the zone round the stand-in, whose middle is not the home`() {
        assertFalse(HomeShield.silent(home))
        val kept = with(home)
        fun ring(c: LatLng, m: Double) = (0 until 360 step 15).map { c.destinationPoint(m, it.toDouble()) }
        // No stand-in yet: a wider zone round a corner of the grid, the home well inside.
        assertTrue((ring(home, 900.0) + home).all(HomeShield::silent))
        assertTrue(ring(HomeShield.roughly(home), 2_500.0).all(HomeShield::silent))
        assertTrue(ring(HomeShield.roughly(home), 2_700.0).none(HomeShield::silent))
        val at = home.destinationPoint(500.0, 70.0)
        kept.all = listOf(HomeShield.StandIn(home, at))
        assertTrue((ring(home, 240.0) + home + ring(at, 980.0)).all(HomeShield::silent))
        assertTrue(ring(at, 1_020.0).none(HomeShield::silent))
    }

    @Test fun `a trip that stays near home is not asked at all`() {
        with(home)
        assertNull(HomeShield.trip(router(), bare, home, emptyList(), home.destinationPoint(200.0, 0.0)))
        val s = HomeShield.trip(router(), bare, far, emptyList(), home)!!.to
        assertNull(HomeShield.trip(router(), bare, s.destinationPoint(800.0, 90.0), emptyList(), home))
        assertNull(HomeShield.trip(router(), bare, home, listOf(s.destinationPoint(300.0, 0.0)), s.destinationPoint(800.0, 90.0)))
    }

    @Test fun `stops near home stay with it, the others go out, and home as a stop asks nothing`() {
        val s = home.destinationPoint(400.0, 0.0)
        Kept(listOf(home), listOf(HomeShield.StandIn(home, s))).also { HomeShield.store = it }
        val shop = s.destinationPoint(500.0, 0.0)
        val town = home.destinationPoint(6_000.0, 45.0)
        val back = HomeShield.trip(router(), bare, far, listOf(town, shop), home)!!
        assertEquals(listOf(town), back.stops); assertEquals(listOf(shop, home), back.end!!.real)
        val out = HomeShield.trip(router(), bare, home, listOf(shop, town), far)!!
        assertEquals(listOf(town), out.stops); assertEquals(listOf(home, shop), out.start!!.real)
        assertNull(HomeShield.trip(router(), bare, far, listOf(home), work))
        // Passing the shop on the way from one far place to another says nothing about the home.
        assertEquals(listOf(shop), HomeShield.trip(router(), bare, far, listOf(shop), work)!!.stops)
    }

    @Test fun `from home to work both ends are stand-ins`() {
        val kept = with(home, work)
        val t = HomeShield.trip(router(), bare, home, emptyList(), work)!!
        assertEquals(2, kept.all.size)
        assertEquals(kept.all.map { it.at }, listOf(t.from, t.to))
        assertTrue(HomeShield.hides(home, far)); assertTrue(HomeShield.hides(far, work)); assertFalse(HomeShield.hides(far, town()))
    }

    private fun town() = home.destinationPoint(5_000.0, 200.0)

    @Test fun `with no answer from the open router google is not asked, and the router not hammered`() {
        with(home)
        val http = router(up = false)
        repeat(5) { assertNull(HomeShield.trip(http, bare, far, emptyList(), home)) }
        assertEquals("one more try, then a minute's rest", 2, asked)
    }

    @Test fun `a point across the river is not taken, the next one is drawn`() {
        val kept = with(home)
        HomeShield.trip(router { it < 3 }, bare, far, emptyList(), home)!!
        assertEquals(4, asked)
        assertEquals(1, kept.all.size)
        val near = home.destinationPoint(450.0, 90.0)
        assertTrue(HomeShield.pick(roundTrip(home, near, 1.3), home)!!.distanceTo(near) < 1.0)
        assertNull("no short way back", HomeShield.pick(roundTrip(home, near, 1.3, 9.0), home))
        // Moved to the home's own street front, or far away, by the router.
        assertNull(HomeShield.pick(roundTrip(home, home.destinationPoint(100.0, 0.0), 1.3), home))
        assertNull(HomeShield.pick(roundTrip(home, home.destinationPoint(900.0, 0.0), 1.3), home))
        assertNull("no road there", HomeShield.pick("""{"code":"NoRoute","message":"Impossible route between points"}""", home))
    }

    @Test fun `with no point that will do it stops drawing`() {
        with(home)
        assertNull(HomeShield.trip(router { true }, bare, far, emptyList(), home))
        assertEquals(8, asked)
    }

    @Test fun `the last check stops home, work and any position near them, and lets the stand-in by`() {
        val s = home.destinationPoint(400.0, 0.0)
        Kept(listOf(home, work), listOf(HomeShield.StandIn(home, s))).also { HomeShield.store = it }
        assertFalse(HomeShield.leaks(far, emptyList(), town()))
        assertFalse(HomeShield.leaks(s, emptyList(), far))
        assertFalse(HomeShield.leaks(far, emptyList(), s))
        assertTrue(HomeShield.leaks(home, emptyList(), far))
        assertTrue(HomeShield.leaks(s.destinationPoint(700.0, 90.0), emptyList(), far))
        assertTrue(HomeShield.leaks(far, emptyList(), home))
        assertTrue(HomeShield.leaks(far, listOf(home), town()))
        assertTrue("no stand-in yet", HomeShield.leaks(work, emptyList(), far))
    }

    @Test fun `a search from home is centered on the stand-in and still covers the view`() {
        val s = home.destinationPoint(400.0, 0.0)
        Kept(listOf(home), listOf(HomeShield.StandIn(home, s))).also { HomeShield.store = it }
        assertEquals(s to 3_000.0, HomeShield.window(router(), bare, home, 1_000.0))
        assertEquals(s to 12_000.0, HomeShield.window(router(), bare, home, 12_000.0))
        assertEquals(s to null, HomeShield.window(router(), bare, home, null))
        assertEquals(far to 1_000.0, HomeShield.window(router(), bare, far, 1_000.0))
        assertEquals(0, asked)
    }

    @Test fun `with no stand-in to be had a search says only a corner of the 2 km grid`() {
        with(home)
        val a = HomeShield.window(router(up = false), bare, home, 1_000.0).first
        val b = HomeShield.window(router(up = false), bare, home.destinationPoint(60.0, 10.0), 1_000.0).first
        assertEquals(a, b)
        assertNotEquals(home, a)
        assertTrue(a.distanceTo(home) < 1_500.0)
        // The made-up home lies on the line between two corners: a step off it changes nothing.
        assertEquals(1, listOf(0.0, 90.0, 180.0, 270.0).map { HomeShield.window(router(up = false), bare, home.destinationPoint(60.0, it), 1_000.0).first }.toSet().size)
    }

    @Test fun `with the streets on the phone no server is asked for the stand-in`() {
        val kept = with(home)
        val phone = Phone(3_000.0)
        val t = HomeShield.trip(router(), phone, far, emptyList(), home)!!
        assertTrue(t.to.distanceTo(home) in 295.0..605.0)
        assertEquals(1, kept.all.size)
        assertEquals(0, asked)
        assertTrue(HomeShield.onPhone(phone, listOf(home, far)))
        val before = phone.asked
        repeat(5) { HomeShield.onPhone(phone, home) }
        assertEquals("asked of the router once", before, phone.asked)
        assertFalse("not for a place outside", HomeShield.onPhone(phone, listOf(home, work).also { kept.places = it }))
        assertFalse("the region is gone", HomeShield.onPhone(bare, home))
    }

    @Test fun `a region whose roads end a kilometer off does not hold the home`() {
        with(home)
        assertFalse(HomeShield.onPhone(Phone(3_000.0, roadOffM = 1_000.0), home))
        assertFalse(HomeShield.keeps(listOf(home, far)))
        HomeShield.trip(router(), Phone(3_000.0, roadOffM = 1_000.0), far, emptyList(), home)
        assertEquals("the open router draws it", 1, asked)
    }

    @Test fun `an open router gets no trip from or to a place whose streets the phone has`() {
        with(home, work)
        assertFalse("nothing known of the phone's roads", HomeShield.keeps(listOf(home, far)))
        HomeShield.onPhone(Phone(3_000.0), home)
        assertTrue(HomeShield.keeps(listOf(home, far)))
        assertTrue(HomeShield.keeps(listOf(far, town(), home.destinationPoint(100.0, 0.0))))
        assertFalse(HomeShield.keeps(listOf(far, home, town())))
        assertFalse(HomeShield.keeps(listOf(far, work)))
        assertFalse("work's streets must come from somewhere", HomeShield.keeps(listOf(home, work)))
        assertFalse(HomeShield.keeps(emptyList()))
    }

    @Test fun `a server asked about a road gets it without its end at home, and the zone in its place`() {
        val s = home.destinationPoint(400.0, 0.0)
        Kept(listOf(home), listOf(HomeShield.StandIn(home, s))).also { HomeShield.store = it }
        val road = (0..60).map { home.destinationPoint(6_000.0 - it * 100.0, 90.0) }
        val out = HomeShield.outside(road)
        assertEquals(road.first(), out.first())
        assertTrue(out.minOf { it.distanceTo(s) } > HomeShield.ZONE_M)
        assertTrue(out.size in 45..55)
        val zone = HomeShield.zones(road).single()
        assertTrue(home in zone && s in zone)
        assertEquals("its middle is the stand-in", s.lat, (zone.south + zone.north) / 2, 1e-6)
        assertEquals(s.lng, (zone.west + zone.east) / 2, 1e-6)
        assertEquals(out.size + 2, HomeShield.shown(road).size)
        // All of a road by the home is in the zone.
        assertEquals(emptyList<LatLng>(), HomeShield.outside(road.takeLast(5)))
        assertEquals(2, HomeShield.shown(road.takeLast(5)).size)
        val away = road.map { it.destinationPoint(9_000.0, 0.0) }
        assertEquals(away, HomeShield.shown(away))
    }

    @Test fun `a view's box goes out on a grid, the same one from the next street`() {
        fun box(p: LatLng, m: Double) = HomeShield.Box(p.destinationPoint(m, 180.0).lat, p.destinationPoint(m, 270.0).lng, p.destinationPoint(m, 0.0).lat, p.destinationPoint(m, 90.0).lng)
        val at = LatLng(38.5551, -121.7049)
        val asked = box(at, 900.0).onGrid()
        for (p in listOf(at, at.destinationPoint(50.0, 30.0), at.destinationPoint(50.0, 210.0))) assertEquals(asked, box(p, 900.0).onGrid())
        val b = box(at, 900.0)
        assertTrue(asked.south <= b.south && asked.west <= b.west && asked.north >= b.north && asked.east >= b.east)
        assertTrue(asked.north - asked.south < b.north - b.south + 0.0201)
    }
}
