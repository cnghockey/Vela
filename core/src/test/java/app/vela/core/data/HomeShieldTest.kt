package app.vela.core.data

import app.vela.core.model.LatLng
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

    private fun roundTrip(place: LatLng, at: LatLng, out: Double, back: Double = out): String {
        val m = place.distanceTo(at)
        fun point(p: LatLng) = """{"location":[${p.lng},${p.lat}]}"""
        return """{"code":"Ok","routes":[{"legs":[{"distance":${m * out}},{"distance":${m * back}}]}],"waypoints":[${point(place)},${point(at)},${point(place)}]}"""
    }

    private fun with(vararg places: LatLng) = Kept(places.toList()).also { HomeShield.store = it }

    @After fun reset() = HomeShield.reset()

    @Test fun `with no home saved a trip goes out as it is, and nothing is asked`() {
        with()
        val t = HomeShield.trip(router(), home, listOf(work), far)!!
        assertEquals(listOf(home, far, listOf(work)), listOf(t.from, t.to, t.stops))
        assertNull(t.start); assertNull(t.end)
        assertEquals(0, asked)
    }

    @Test fun `a trip home ends at a stand-in, the same one every time`() {
        val kept = with(home)
        val http = router()
        val t = HomeShield.trip(http, far, emptyList(), home)!!
        assertEquals(far, t.from)
        assertTrue("${t.to.distanceTo(home)}", t.to.distanceTo(home) in 295.0..605.0)
        assertEquals(listOf(home), t.end!!.real)
        repeat(20) { assertEquals(t.to, HomeShield.trip(http, far, emptyList(), home)!!.to) }
        assertEquals("one request for good", 1, asked)
        // The other way, and from anywhere on the block.
        assertEquals(t.to, HomeShield.trip(http, home, emptyList(), far)!!.from)
        assertEquals(t.to, HomeShield.trip(http, home.destinationPoint(120.0, 10.0), emptyList(), far)!!.from)
        assertEquals(1, kept.all.size)
    }

    @Test fun `a home cleared and saved again a door away keeps its stand-in`() {
        val kept = with(home)
        val first = HomeShield.trip(router(), far, emptyList(), home)!!.to
        kept.places = emptyList()
        assertEquals(home, HomeShield.trip(router(), far, emptyList(), home)!!.to)
        val door = home.destinationPoint(40.0, 200.0)
        kept.places = listOf(door)
        assertEquals(first, HomeShield.trip(router(), far, emptyList(), door)!!.to)
        assertEquals(1, asked)
    }

    @Test fun `stand-ins are drawn all round the home, not on a circle`() {
        val at = List(200) { HomeShield.reset(); with(home); HomeShield.trip(router(), far, emptyList(), home)!!.to }
        assertTrue(at.map { it.distanceTo(home) }.let { d -> d.min() < 360.0 && d.max() > 560.0 })
        for (east in listOf(false, true)) for (north in listOf(false, true))
            assertTrue("$east $north", at.count { (it.lng > home.lng) == east && (it.lat > home.lat) == north } in 25..80)
    }

    @Test fun `the zone is round the stand-in, so its middle is not the home`() {
        val s = home.destinationPoint(550.0, 90.0)
        Kept(listOf(home), listOf(HomeShield.StandIn(home, s))).also { HomeShield.store = it }
        fun from(p: LatLng) = HomeShield.trip(router(), p, emptyList(), far)!!.from
        // 900 m east of the stand-in is 1,450 m from the home, and hidden; 900 m west of the home is
        // 1,450 m from the stand-in, and not.
        assertEquals(s, from(s.destinationPoint(900.0, 90.0)))
        val west = home.destinationPoint(900.0, 270.0)
        assertEquals(west, from(west))
        assertEquals(s, from(home))
    }

    @Test fun `a trip that stays near home is not asked at all`() {
        with(home)
        assertNull(HomeShield.trip(router(), home, emptyList(), home.destinationPoint(200.0, 0.0)))
        val s = HomeShield.trip(router(), far, emptyList(), home)!!.to
        assertNull(HomeShield.trip(router(), s.destinationPoint(800.0, 90.0), emptyList(), home))
        assertNull(HomeShield.trip(router(), home, listOf(s.destinationPoint(300.0, 0.0)), s.destinationPoint(800.0, 90.0)))
    }

    @Test fun `stops near home stay with it, the others go out, and home as a stop asks nothing`() {
        val s = home.destinationPoint(400.0, 0.0)
        Kept(listOf(home), listOf(HomeShield.StandIn(home, s))).also { HomeShield.store = it }
        val shop = s.destinationPoint(500.0, 0.0)
        val town = home.destinationPoint(6_000.0, 45.0)
        val back = HomeShield.trip(router(), far, listOf(town, shop), home)!!
        assertEquals(listOf(town), back.stops); assertEquals(listOf(shop, home), back.end!!.real)
        val out = HomeShield.trip(router(), home, listOf(shop, town), far)!!
        assertEquals(listOf(town), out.stops); assertEquals(listOf(home, shop), out.start!!.real)
        assertNull(HomeShield.trip(router(), far, listOf(home), work))
        // Passing the shop on the way from one far place to another says nothing about the home.
        assertEquals(listOf(shop), HomeShield.trip(router(), far, listOf(shop), work)!!.stops)
    }

    @Test fun `from home to work both ends are stand-ins`() {
        val kept = with(home, work)
        val t = HomeShield.trip(router(), home, emptyList(), work)!!
        assertEquals(2, kept.all.size)
        assertEquals(kept.all.map { it.at }, listOf(t.from, t.to))
        assertTrue(HomeShield.hides(home, far)); assertTrue(HomeShield.hides(far, work)); assertFalse(HomeShield.hides(far, town()))
    }

    private fun town() = home.destinationPoint(5_000.0, 200.0)

    @Test fun `with no answer from the open router google is not asked, and the router not hammered`() {
        with(home)
        val http = router(up = false)
        repeat(5) { assertNull(HomeShield.trip(http, far, emptyList(), home)) }
        assertEquals("one more try, then a minute's rest", 2, asked)
    }

    @Test fun `a point across the river is not taken, the next one is drawn`() {
        val kept = with(home)
        HomeShield.trip(router { it < 3 }, far, emptyList(), home)!!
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
        assertNull(HomeShield.trip(router { true }, far, emptyList(), home))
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
        assertEquals(s to 3_000.0, HomeShield.window(router(), home, 1_000.0))
        assertEquals(s to 12_000.0, HomeShield.window(router(), home, 12_000.0))
        assertEquals(s to null, HomeShield.window(router(), home, null))
        assertEquals(far to 1_000.0, HomeShield.window(router(), far, 1_000.0))
        assertEquals(0, asked)
    }

    @Test fun `with no stand-in to be had a search says only a corner of the 2 km grid`() {
        with(home)
        val a = HomeShield.window(router(up = false), home, 1_000.0).first
        val b = HomeShield.window(router(up = false), home.destinationPoint(60.0, 10.0), 1_000.0).first
        assertEquals(a, b)
        assertNotEquals(home, a)
        assertTrue(a.distanceTo(home) < 1_500.0)
        // The made-up home lies on the line between two corners: a step off it changes nothing.
        assertEquals(1, listOf(0.0, 90.0, 180.0, 270.0).map { HomeShield.window(router(up = false), home.destinationPoint(60.0, it), 1_000.0).first }.toSet().size)
    }
}
