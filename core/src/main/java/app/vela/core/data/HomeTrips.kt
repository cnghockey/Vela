package app.vela.core.data

import app.vela.core.data.google.lineKey
import app.vela.core.data.naming.RealEnds
import app.vela.core.data.naming.StopLegs
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import app.vela.core.nav.RouteProjection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import kotlin.math.abs

/**
 * Trips from or to the saved Home and Work. The routers on the internet are asked for a trip between
 * stand-ins ([HomeShield]), and the first and last streets are worked out here, by the phone's own
 * router. So no caller has to know, and no server is told the real place.
 *
 * Where the phone has no roads for it, the open router is asked for those streets, as it is for any
 * trip. That one request holds the real place.
 *
 * [chain] is the phone's way through some points, in one route, and [finish] the last look at a
 * route with its real ends.
 */
class HomeTrips(
    private val http: OkHttpClient,
    private val phone: RouteEngine,
    private val chain: (points: List<LatLng>, mode: TravelMode, headingDeg: Double?, maxMs: Long?) -> Route?,
    private val finish: (Route) -> Route = { it },
    private val say: (String) -> Unit = {},
) {
    /** A route as it was asked for, before it got its real ends. */
    private class Asked(val route: Route, val trip: HomeShield.Trip)
    private val given = object : LinkedHashMap<Long, Asked>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Asked>?) = size > GIVEN_KEPT
    }

    /**
     * The routes [ask] finds, for the trip from [origin] through [stops] to [destination]. [ask]
     * gets the trip as a server may see it. It is not called at all for a trip the phone does alone:
     * one that stays near Home or Work, and one on foot or by bicycle from or to them.
     */
    suspend fun routes(
        origin: LatLng, stops: List<LatLng>, destination: LatLng, mode: TravelMode, headingDeg: Double?,
        ask: suspend (HomeShield.Trip) -> List<Route>,
    ): List<Route> {
        val all = listOf(origin) + stops + destination
        val trip = io { HomeShield.trip(http, phone, origin, stops, destination) }
        if (trip != null && trip.start == null && trip.end == null) return ask(trip)
        val here = io { HomeShield.onPhone(phone, all) }
        if (trip != null && mode == TravelMode.DRIVE) {
            val routes = io { real(ask(trip), trip, headingDeg) }
            // Nothing of the asked route is left between two places close to each other.
            return if (routes.isEmpty() && here) alone(all, mode, headingDeg) else routes
        }
        if (!here) return ask(HomeShield.Trip(origin, destination, stops, null, null))
        if (mode != TravelMode.DRIVE || stops.none(HomeShield::isPlace)) return alone(all, mode, headingDeg)
        // Home or Work on the way: from stop to stop, each a trip of its own.
        val legs = coroutineScope {
            all.zipWithNext().mapIndexed { i, (a, b) -> async { routes(a, emptyList(), b, mode, headingDeg.takeIf { i == 0 }, ask).firstOrNull() } }.awaitAll()
        }.filterNotNull()
        if (legs.size != stops.size + 1) return emptyList()
        val whole = legs.first().copy(
            distanceMeters = legs.sumOf { it.distanceMeters }, clock = null, limitSpans = emptyList(), exitSigns = emptyList(), stepNames = emptyList(), stepHeads = emptyList(),
            stepPoints = emptyList(), googleLegSides = emptyList(), googleLegEnds = emptyList(), typicalLowSeconds = null, typicalHighSeconds = null, durationInTrafficSeconds = null,
        )
        return listOfNotNull(StopLegs.join(whole, legs)?.copy(source = whole.source, offline = legs.all { it.offline }))
    }

    private suspend fun alone(points: List<LatLng>, mode: TravelMode, headingDeg: Double?): List<Route> = io {
        val r = chain(points, mode, headingDeg, ALONE_MS)
        say("home or work: the phone alone, ${if (r == null) "no route" else "one route"}")
        listOfNotNull(if (mode == TravelMode.DRIVE) r?.let { finish(RealEnds.paced(it, byPhone = true)) } else r)
    }

    /** [route], one that was handed out here, after [work] on it as it was asked for. Null when it
     *  is not one of them. */
    suspend fun again(route: Route, headingDeg: Double?, work: suspend (Route, HomeShield.Trip) -> Route): Route? {
        val was = synchronized(given) { given[lineKey(route.polyline)] } ?: return null
        val done = work(was.route, was.trip)
        return io { real(listOf(done), was.trip, headingDeg).firstOrNull() }
    }

    /** One end's new way, and where along the asked line it takes over. */
    private class Piece(val way: Route, val atM: Double)

    /** A way that was asked for, leaving [fromDeg]. Null when there was none. */
    private class Way(val points: List<LatLng>, val fromDeg: Double?, val route: Route?) {
        fun answers(p: List<LatLng>, deg: Double?) = p.size == points.size && p.indices.all { p[it].distanceTo(points[it]) <= SAME_JOINT_M } &&
            (deg == fromDeg || (deg != null && fromDeg != null && abs(RouteGeometry.bearingDelta(deg, fromDeg)) <= SAME_WAY_DEG))
    }

    /** What was asked for one answer. Its routes often share an end. */
    private class Ways {
        val asked = ArrayList<Way>()
        var moved = 0
        var straight = 0
    }

    /** The phone's ways of late: every new answer during a drive home ends with the same streets. */
    private val late = ArrayDeque<Way>()
    private var lateFor = Triple(false, false, false)

    private fun lately(points: List<LatLng>, deg: Double?): Way? = synchronized(late) {
        val avoid = Triple(RoutingPrefs.avoidTollsNow, RoutingPrefs.avoidHighwaysNow, RoutingPrefs.avoidFerriesNow)
        if (avoid != lateFor) { late.clear(); lateFor = avoid }
        late.firstOrNull { it.answers(points, deg) }
    }

    /** [routes] between stand-ins as routes between the real places. Blocking. */
    fun real(routes: List<Route>, trip: HomeShield.Trip, headingDeg: Double?): List<Route> {
        if (routes.isEmpty() || (trip.start == null && trip.end == null)) return routes
        val ways = Ways()
        val made = routes.mapNotNull { r ->
            runCatching { ends(r, trip, headingDeg, ways)?.let(finish) }.getOrNull()?.also { synchronized(given) { given[lineKey(it.polyline)] = Asked(r, trip) } }
        }
        say(
            "home or work: asked with a stand-in, ${made.size} of ${routes.size} route(s) got their real ends, ${ways.asked.size} way(s) from the " +
                (if (listOfNotNull(trip.start, trip.end).all { HomeShield.onPhone(phone, it.place) }) "phone" else "open router") +
                (if (ways.moved > 0) ", ${ways.moved} joined further out" else "") + (if (ways.straight > 0) ", ${ways.straight} straight" else ""),
        )
        return made
    }

    private fun ends(r: Route, trip: HomeShield.Trip, headingDeg: Double?, ways: Ways): Route? {
        val line = r.polyline
        if (line.size < 2) return null
        val cum = RouteProjection.cumulative(line)
        val from = trip.start?.let { RealEnds.out(line, it.standIn) ?: return null } ?: 0.0
        val to = trip.end?.let { RealEnds.into(line, it.standIn) ?: return null } ?: cum.last()
        if (to - from < MIDDLE_M) return null
        // A joint does not move past a stop, nor past the other joint.
        val room = if (trip.stops.isNotEmpty()) 0.0 else (to - from - MIDDLE_M) / listOfNotNull(trip.start, trip.end).size
        fun piece(end: HomeShield.End, m: Double, before: Boolean): Piece? = piece(end, line, cum, m, before, room >= FURTHER_M, headingDeg, ways)
        val head = trip.start?.let { piece(it, from, true) }
        val tail = trip.end?.let { piece(it, to, false) }
        // No way at all from the router: the line runs on to the stand-in, and a straight one ends it.
        fun straight(points: List<LatLng>) = RealEnds.straight(points).also { ways.straight++ }
        // Stops left out with an end: the figures per leg are no longer the trip's.
        val whole = if ((trip.start?.real?.size ?: 1) + (trip.end?.real?.size ?: 1) == 2) r else r.copy(legTimes = emptyList(), googleLegSides = emptyList(), googleLegEnds = emptyList())
        return RealEnds.join(
            whole,
            trip.start?.let { head?.way ?: straight(it.real + line.first()) }, head?.atM ?: 0.0,
            trip.end?.let { tail?.way ?: straight(listOf(line.last()) + it.real) }, tail?.atM ?: cum.last(),
        )
    }

    /**
     * The way between an [end]'s real place and the asked route's [line], from [m] along it. The
     * right way home can leave that line sooner than the way to the stand-in does, at an exit before
     * its exit, say. So a second joint is tried [FURTHER_M] further out, and taken when it saves
     * [SAVES_S]. What it costs is the traffic on that stretch. On 38 trips of about 26 minutes to
     * random points of Montréal (2026-12-24, the open router's times) the whole trip was longer
     * than the direct one by 12 s in the middle, 43 s at nine in ten, 96 s at most. With the first
     * joint alone: 13, 89 and 408 s.
     */
    private fun piece(end: HomeShield.End, line: List<LatLng>, cum: DoubleArray, m: Double, before: Boolean, mayMove: Boolean, headingDeg: Double?, ways: Ways): Piece? {
        val byPhone = HomeShield.onPhone(phone, end.place)
        fun at(x: Double) = RouteProjection.pointAt(line, cum, x)
        fun course(x: Double) = RouteProjection.bearingAt(line, cum, x)
        var turned: Piece? = null // ways that turn off the line at the joint: better than none
        fun joined(x: Double): Route? {
            val points = if (before) end.real + at(x) else listOf(at(x)) + end.real
            val way = way(points, if (before) headingDeg else course(x), if (before) course(x) else null, byPhone, ways)
            // The car goes over the joint the way it was going, or there is a turn that nobody says.
            if (way != null && turned == null) turned = Piece(way, x)
            return way?.takeIf { w ->
                val c = RouteProjection.cumulative(w.polyline)
                abs(RouteGeometry.bearingDelta(RouteProjection.bearingAt(w.polyline, c, if (before) c.last() - JOINT_LOOK_M else JOINT_LOOK_M), course(x))) <= SAME_WAY_DEG
            }
        }
        val near = joined(m)
        if (!mayMove) return near?.let { Piece(it, m) } ?: turned
        // The open router is asked again only when its way is a long one round.
        val crow = (if (before) end.real + at(m) else listOf(at(m)) + end.real).zipWithNext().sumOf { (a, b) -> a.distanceTo(b) }
        if (near != null && !byPhone && near.distanceMeters <= crow * 3.0 + 800.0) return Piece(near, m)
        val x = if (before) m + FURTHER_M else m - FURTHER_M
        val far = joined(x) ?: return near?.let { Piece(it, m) } ?: turned
        if (near != null) {
            // The same router's time from one joint to the other. The phone's cannot be told which way
            // to arrive, and by the wrong side of a highway its answer is long: so it is asked from
            // both joints to the end of the line, and the difference is the stretch between.
            fun toEnd(from: Double) = way(listOf(at(from), line.last()), course(from), null, byPhone, ways)?.durationSeconds
            val between = when {
                before -> way(listOf(at(m), at(x)), course(m), course(x), byPhone, ways)?.durationSeconds
                byPhone -> toEnd(x)?.let { a -> toEnd(m)?.let { b -> a - b } }
                else -> way(listOf(at(x), at(m)), course(x), course(m), byPhone, ways)?.durationSeconds
            } ?: return Piece(near, m)
            if (near.durationSeconds + between - far.durationSeconds < SAVES_S) return Piece(near, m)
        }
        ways.moved++
        return Piece(far, x)
    }

    /** A router's way through [points], leaving [fromDeg] and arriving [toDeg]. */
    private fun way(points: List<LatLng>, fromDeg: Double?, toDeg: Double?, byPhone: Boolean, ways: Ways): Route? {
        (ways.asked.firstOrNull { it.answers(points, fromDeg) } ?: if (byPhone) lately(points, fromDeg) else null)?.let { return it.route }
        val route = when {
            byPhone -> chain(points, TravelMode.DRIVE, fromDeg, WAY_MS)
            OpenServiceDials.openRouterOff() -> null
            else -> RouteGeometry.routeVia(
                http, points, TravelMode.DRIVE, tries = 1, callTimeoutMs = WAY_MS,
                waypointBearings = points.indices.map { if (it == 0) fromDeg else if (it == points.lastIndex) toDeg else null },
            ).firstOrNull()
        }?.let { RealEnds.paced(it, byPhone) }
        val way = Way(points, fromDeg, route)
        ways.asked += way
        if (byPhone && route != null) synchronized(late) { late.addFirst(way); while (late.size > GIVEN_KEPT) late.removeLast() }
        return route
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    private companion object {
        const val GIVEN_KEPT = 24
        /** Less than this of the asked route between its two ends is not worth the join. */
        const val MIDDLE_M = 300.0
        const val WAY_MS = 2_500L
        const val ALONE_MS = 20_000L
        const val SAME_JOINT_M = 30.0
        const val JOINT_LOOK_M = 15.0
        const val SAME_WAY_DEG = 60.0
        const val FURTHER_M = 3_000.0
        const val SAVES_S = 45.0
    }
}
