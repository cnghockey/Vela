package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.HomeShield
import app.vela.core.data.RouteEngine
import app.vela.core.diag.DiagLog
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
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.URLDecoder
import java.util.Collections

/**
 * The whole data source with a Home saved: every request is read. None to Google may hold a point
 * near that home, and none at all to anybody when the phone has the streets there. A made-up grid in Davis: the home at 0,0, its stand-in 500 m north-east,
 * the trips along the x axis. The fake routers drive east-west first, then north-south.
 */
class HomeShieldRequestsTest {
    private val lat0 = 38.55
    private val lng0 = -121.70
    private val perLng = 111_194.93 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_194.93, lng0 + e / perLng)
    private fun xy(p: LatLng) = (p.lng - lng0) * perLng to (p.lat - lat0) * 111_194.93

    private val home = pt(0.0, 0.0)
    private val standIn = pt(400.0, 300.0)
    private val far = pt(8_000.0, 0.0)

    /** Every point Google was sent, and the requests that held them. */
    private val sent = Collections.synchronizedList(ArrayList<Pair<String, LatLng>>())
    /** Requests to Google with any number in the address or the headers within 100 m of the home's longitude. */
    private val close = Collections.synchronizedList(ArrayList<String>())
    private val open = Collections.synchronizedList(ArrayList<String>())
    /** The same for every other server. */
    private val closeElsewhere = Collections.synchronizedList(ArrayList<String>())
    private var openUp = true
    /** The phone has the region's roads. */
    private var phone = false
    /** The open router's own route for a trip runs on the street 600 m north. */
    private var openElsewhere = false

    @Before fun save() {
        HomeShield.store = object : HomeShield.Store {
            override fun places() = listOf(home)
            override fun standIns() = listOf(HomeShield.StandIn(home, standIn))
            override fun keep(all: List<HomeShield.StandIn>) = error("there is one already")
        }
    }
    @After fun reset() = HomeShield.reset()

    private fun run(vararg c: LatLng): List<LatLng> = c.toList().map(::xy).zipWithNext().flatMapIndexed { i, (a, b) ->
        val n = (Math.hypot(b.first - a.first, b.second - a.second) / 20.0).toInt().coerceAtLeast(1)
        ((if (i == 0) 0 else 1)..n).map { pt(a.first + (b.first - a.first) * it / n, a.second + (b.second - a.second) * it / n) }
    }
    /** Along the x axis and up or down at the end with the smaller x. */
    private fun way(pts: List<LatLng>): List<LatLng> {
        val corners = ArrayList<LatLng>()
        for ((a, b) in pts.zipWithNext()) {
            val (ax, ay) = xy(a); val (bx, by) = xy(b)
            if (corners.isEmpty()) corners += a
            if (kotlin.math.abs(ay - by) > 1.0 && kotlin.math.abs(ax - bx) > 1.0) corners += if (ax < bx) pt(ax, by) else pt(bx, ay)
            corners += b
        }
        return run(*corners.toTypedArray())
    }
    private fun len(l: List<LatLng>) = RouteProjection.cumulative(l).last()

    private fun arr(size: Int, vararg at: Pair<Int, String>): String {
        val m = at.toMap()
        return (0 until size).joinToString(",", "[", "]") { m[it] ?: "null" }
    }

    private fun googleReply(pts: List<LatLng>): String {
        val line = way(pts)
        var la = 0L; var ln = 0L
        val dLat = line.map { p -> val v = Math.round(p.lat * 1e7); (v - la).also { la = v } }
        val dLng = line.map { p -> val v = Math.round(p.lng * 1e7); (v - ln).also { ln = v } }
        fun summary(m: Double) = arr(11, 2 to "[$m]", 3 to "[${m / 10}]", 10 to "[[${m / 8},\"now\"]]")
        return "[" + arr(8, 1 to "[${arr(8, 0 to summary(len(line)))}]", 7 to "[[[${dLat.joinToString(",")}],[${dLng.joinToString(",")}]]]") + "]"
    }

    private fun openReply(pts: List<LatLng>): String {
        val trip = pts.zipWithNext().any { (a, b) -> a.distanceTo(b) > 3_000.0 }
        val line = if (openElsewhere && trip) run(pts.first(), pt(xy(pts.first()).first, 600.0), pt(xy(pts.last()).first, 600.0), pts.last()) else way(pts)
        val m = len(line)
        fun step(type: String, at: LatLng, d: Double) =
            """{"maneuver":{"type":"$type","location":[${at.lng},${at.lat}]},"name":"Russell Boulevard","mode":"driving","distance":$d,"duration":${d / 14},"intersections":[{}]}"""
        return """{"code":"Ok","routes":[{"geometry":"${PolylineCodec.encode(line, 6).replace("\\", "\\\\")}","distance":$m,"duration":${m / 14},""" +
            """"legs":[{"steps":[${step("depart", line.first(), m)},${step("arrive", line.last(), 0.0)}]}]}]}"""
    }

    /** The points of a `pb`: `!2d<lng>!3d<lat>` in a map view, `!3d<lat>!4d<lng>` on a trip. */
    private fun pointsOf(url: String): Pair<List<LatLng>, List<LatLng>> {
        val u = URLDecoder.decode(url, "UTF-8")
        val views = Regex("""!2d(-?[0-9.]+)!3d(-?[0-9.]+)""").findAll(u).map { LatLng(it.groupValues[2].toDouble(), it.groupValues[1].toDouble()) }.toList()
        val ends = Regex("""!3d(-?[0-9.]+)!4d(-?[0-9.]+)""").findAll(u).map { LatLng(it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }.toList()
        return views to ends
    }

    private fun reply(r: Request, code: Int, body: String = ""): Response =
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()

    private val source: GoogleMapsDataSource by lazy {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val path = r.url.encodedPath
            fun nearHome(text: String) = Regex("-?[0-9]+[.][0-9]+").findAll(text).any { Math.abs(Math.abs(it.value.toDouble()) + lng0) * perLng < 100.0 }
            // Its latitude and longitude side by side, in either order: a road may well pass north of it.
            fun homeIn(text: String) = Regex("-?[0-9]+[.][0-9]+").findAll(text).map { it.value.toDouble() }.toList().zipWithNext()
                .any { (a, b) -> Math.abs(minOf(a, b) - lng0) * perLng < 200.0 && Math.abs(maxOf(a, b) - lat0) * 111_194.93 < 200.0 }
            if (r.url.host.endsWith("google.com")) {
                val (views, ends) = pointsOf(r.url.toString())
                (views + ends).forEach { sent += path to it }
                val all = URLDecoder.decode(r.url.toString(), "UTF-8") + " " + r.headers.joinToString(" ") { it.second }
                if (nearHome(all)) close += path
                if (path == "/maps/preview/directions") reply(r, 200, googleReply(ends)) else reply(r, 200, ")]}'\n[]")
            } else if ({
                    val body = r.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
                    if (homeIn(URLDecoder.decode(r.url.toString() + " " + body.replace("%", ""), "UTF-8"))) closeElsewhere += r.url.host + path
                    "/route/v1/driving/" in path
                }() && r.url.queryParameter("steps") == "true") {
                val pts = path.substringAfterLast('/').split(';').map { it.split(',').let { (x, y) -> LatLng(y.toDouble(), x.toDouble()) } }
                open += "${pts.size} " + pts.joinToString(" ") { p -> xy(p).let { "${it.first.toInt()},${it.second.toInt()}" } }
                if (openUp) reply(r, 200, openReply(pts)) else reply(r, 503)
            } else reply(r, 503)
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-home-shield").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), engine)
    }

    private fun context(dir: File): Context {
        val prefs: SharedPreferences = LiveGoogle.stub(SharedPreferences::class.java, SharedPreferences.Editor::class.java)
        return object : ContextWrapper(null) {
            override fun getFilesDir() = dir
            override fun getCacheDir() = dir
            override fun getSharedPreferences(name: String?, mode: Int) = prefs
        }
    }

    private var onPhone = 0
    private val engine = object : RouteEngine {
        override fun isReady(mode: TravelMode) = phone
        override fun covers(origin: LatLng, destination: LatLng, mode: TravelMode) = phone
        override fun route(origin: LatLng, destination: LatLng, mode: TravelMode, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, departBearingDeg: Double?, maxMs: Long?): List<Route> {
            if (!phone) return emptyList()
            onPhone++
            val line = way(listOf(origin, destination))
            val m = len(line)
            fun step(t: ManeuverType, at: LatLng, d: Double) = Maneuver(t, "", at, d, d / 6, road = "Russell Boulevard")
            return listOf(Route(line, listOf(RouteLeg(m, m / 6, null, listOf(step(ManeuverType.DEPART, line.first(), m), step(ManeuverType.ARRIVE, line.last(), 0.0)))), m, m / 6, null))
        }
    }

    /** No point Google got is nearer the home than its stand-in, and [asked] says it was asked at all. */
    private fun assertHidden(asked: Boolean = true) {
        assertEquals("google asked: $sent", asked, sent.isNotEmpty())
        sent.forEach { (path, p) ->
            val fromStandIn = p.distanceTo(standIn)
            assertTrue("$path got ${xy(p)}", fromStandIn < 1.0 || fromStandIn > HomeShield.ZONE_M)
        }
        assertEquals("a number close to the home's longitude", emptyList<String>(), close.toList())
        if (phone) assertEquals("nor to any other server", emptyList<String>(), closeElsewhere.toList())
    }

    private fun drive(from: LatLng, to: LatLng, stops: List<LatLng> = emptyList(), urgent: Boolean = false, heading: Double? = null) = runBlocking {
        source.directions(from, to, TravelMode.DRIVE, stops, false, false, false, urgent, heading, if (urgent) 16_000L else null, emptyList(), null)
    }

    private fun assertReal(r: Route, from: LatLng, to: LatLng) {
        assertTrue("starts ${xy(r.polyline.first())}", r.polyline.first().distanceTo(from) < 5.0)
        assertTrue("ends ${xy(r.polyline.last())}", r.polyline.last().distanceTo(to) < 5.0)
        assertTrue("not by the stand-in", r.polyline.minOf { it.distanceTo(standIn) } > 250.0)
        assertEquals(ManeuverType.DEPART, r.maneuvers.first().type)
        assertEquals(ManeuverType.ARRIVE, r.maneuvers.last().type)
        assertEquals(len(r.polyline), r.maneuvers.sumOf { it.distanceMeters }, len(r.polyline) * 0.02)
    }

    @Test fun `a drive home keeps google's traffic and never tells it where home is`() {
        val r = drive(far, home).first()
        assertHidden()
        assertReal(r, far, home)
        assertTrue(r.hasLiveTraffic)
        assertEquals("google's 8 m/s", 1_000.0, r.durationInTrafficSeconds!!, 60.0)
        // With no roads on the phone the open router is asked for the last streets, and gets the home there alone.
        assertEquals("$open", 2, open.size)
        assertEquals("2 8000,0 399,300", open[0])
        assertTrue("${open[1]}", open[1].startsWith("2 135") && open[1].endsWith(" 0,0"))
    }

    @Test fun `a drive from home, and one from a street nearby`() {
        assertReal(drive(home, far).first(), home, far)
        val corner = pt(600.0, 0.0)
        assertReal(drive(corner, far).first(), corner, far)
        assertHidden()
    }

    @Test fun `where the open router goes another way it is asked for the last streets`() {
        openElsewhere = true
        val routes = drive(far, home)
        assertHidden()
        assertEquals("$open", 2, open.size)
        assertTrue("${open[1]}", open[1].startsWith("2 135") && open[1].endsWith(" 0,0"))
        // Google's own road, not the open router's 600 m north.
        val r = routes.first { it.hasLiveTraffic && it.polyline.none { p -> xy(p).second > 100.0 } }
        assertReal(r, far, home)
    }

    @Test fun `a drive through stops, one of them near home`() {
        val town = pt(4_000.0, 0.0)
        val shop = pt(700.0, 0.0)
        val r = drive(far, home, listOf(town, shop)).first()
        assertHidden()
        assertReal(r, far, home)
        assertTrue(r.hasLiveTraffic)
        assertTrue("google knows the far stop alone", sent.any { it.second.distanceTo(town) < 1.0 } && sent.none { it.second.distanceTo(shop) < 1.0 })
    }

    @Test fun `during a drive the position is not sent once near home`() {
        assertReal(drive(pt(3_000.0, 0.0), home, urgent = true, heading = 270.0).first(), pt(3_000.0, 0.0), home)
        assertHidden()
        sent.clear()
        val near = drive(pt(1_100.0, 0.0), home, urgent = true, heading = 270.0).first()
        assertTrue(near.polyline.last().distanceTo(home) < 5.0)
        assertHidden(asked = false)
        // Leaving, still in the zone: the stand-in again.
        drive(pt(900.0, 0.0), far, urgent = true, heading = 90.0)
        assertHidden()
    }

    @Test fun `the route list's first look, the chip's time and the walk`() {
        val first = runBlocking { source.firstRoutes(far, home, false, false, false) }.first()
        assertTrue(first.polyline.last().distanceTo(home) < 5.0)
        assertEquals(1_000.0, runBlocking { source.driveEta(far, home, emptyList(), false, false, false) }!!, 60.0)
        assertHidden()
        sent.clear()
        runBlocking { source.directions(home, pt(2_000.0, 0.0), TravelMode.WALK, emptyList(), false, false, false, false, null, null, emptyList(), null) }
        assertHidden(asked = false)
    }

    @Test fun `with the open router down google's route still gets home`() {
        openUp = false
        val r = drive(far, home).first()
        assertHidden()
        assertTrue(r.polyline.first().distanceTo(far) < 5.0)
        assertTrue(r.polyline.last().distanceTo(home) < 5.0)
        assertNotNull(r.durationInTrafficSeconds)
    }

    @Test fun `searches, suggestions, places on the map and a pin at home`() {
        runBlocking {
            runCatching { source.search("pizza", home, 1_200.0, home, null) }
            runCatching { source.search("pizza", pt(3_000.0, 0.0), 8_000.0, home, null) }
            runCatching { source.suggest("piz", pt(-300.0, 0.0), 1_200.0, null) }
            runCatching { source.searchMore("pizza", home, 1_200.0, home, 1, 1) }
            runCatching { source.nearbyPlaces(home, 800.0, null) }
        }
        assertEquals("$sent", setOf("/search", "/s"), sent.map { it.first }.toSet())
        assertTrue("all five asked: $sent", sent.size >= 5)
        assertHidden()
        sent.clear()
        runBlocking { source.reverseGeocode(home) }
        assertHidden(asked = false)
        runBlocking { source.reverseGeocode(far) }
        assertTrue("a pin elsewhere still goes to google", sent.isNotEmpty())
    }

    @Test fun `with the roads on the phone no server gets the home, from it, to it or by it`() {
        phone = true
        val r = drive(far, home).first()
        assertReal(r, far, home)
        assertTrue("google's traffic", r.hasLiveTraffic)
        assertEquals(1_000.0, r.durationInTrafficSeconds!!, 60.0)
        assertTrue("the open router was asked too", open.isNotEmpty())
        assertHidden()
        assertReal(drive(home, far).first(), home, far)
        assertReal(drive(far, home, listOf(pt(4_000.0, 0.0), pt(700.0, 0.0))).first(), far, home)
        assertReal(drive(pt(3_000.0, 0.0), home, urgent = true, heading = 270.0).first(), pt(3_000.0, 0.0), home)
        // Home as a stop on the way: two trips, each hidden.
        val through = drive(far, pt(-8_000.0, 0.0), listOf(home)).first()
        // The fake Google leaves the stand-in on the street 300 m north.
        assertEquals(16_600.0, through.distanceMeters, 100.0)
        assertTrue(through.polyline.any { it.distanceTo(home) < 5.0 })
        assertHidden()
        runBlocking {
            val named = source.nameRoute(r, far, home, TravelMode.DRIVE, false, false, false, null, false)
            assertReal(named, far, home)
            val around = source.hidingHome(far, emptyList(), home) { a, stops, b -> source.directions(a, b, TravelMode.DRIVE, stops, false, false, false, false, null, null, emptyList(), null) }
            assertReal(around.first(), far, home)
            source.driveEta(far, home, emptyList(), false, false, false)
            source.firstRoutes(home, far, false, false, false)
            source.reverseGeocode(home)
        }
        assertHidden()
    }

    @Test fun `on foot, by bicycle and down the street the phone goes alone`() {
        phone = true
        for (mode in listOf(TravelMode.WALK, TravelMode.BICYCLE)) {
            val r = runBlocking { source.directions(home, pt(2_000.0, 0.0), mode, emptyList(), false, false, false, false, null, null, emptyList(), null) }.first()
            assertEquals(2_000.0, r.distanceMeters, 20.0)
        }
        assertEquals(700.0, drive(home, pt(700.0, 0.0)).first().distanceMeters, 10.0)
        assertHidden(asked = false)
        assertEquals(emptyList<String>(), open.toList())
    }

    @Test fun `during a drive home the last streets are worked out once`() {
        phone = true
        drive(far, home)
        val first = onPhone
        repeat(3) { drive(pt(6_000.0 - it * 500.0, 0.0), home) }
        assertTrue("$first, then $onPhone", onPhone - first <= 6)
    }
}
