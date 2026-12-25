package app.vela.ui.map

import android.content.Context
import app.vela.core.data.ClosureDetour
import app.vela.core.data.QuebecRoadEvents
import app.vela.core.data.RoadEvent
import app.vela.core.data.RoadEventAlerts
import app.vela.core.data.RoadEventAlerts.OnRoute
import app.vela.core.data.RoadEventSources
import app.vela.core.data.RoadNames
import app.vela.core.data.RoutingPrefs
import app.vela.core.data.ValhallaRouter
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.nav.RouteProjection
import app.vela.ui.RoadFeedKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** The question "[road] is closed on your route. Go around?": [road] is null when the route has no
 *  name for it, and [untilMs] is the end the notice gives. [line] is the route on the route screen
 *  it is about; null during a drive. */
data class ClosedRoad(val road: String?, val untilMs: Long?, val key: String, val line: List<LatLng>? = null) {
    constructor(c: OnRoute, line: List<LatLng>? = null) : this(c.road, c.event?.untilMs, ClosureDetour.key(c), line)
}

/** Closed roads on a route, from the road agencies' files, and the way around them. */
internal class ClosedRoads(private val context: Context, private val http: okhttp3.OkHttpClient, private val data: app.vela.core.data.MapDataSource) {
    private val prefs get() = context.getSharedPreferences("closed_roads", Context.MODE_PRIVATE)

    init { kept = kept + stillOn(prefs.getStringSet(KEY_KEPT, null).orEmpty(), System.currentTimeMillis()) }

    /** "Keep this route": a notice can say "closed" for years at a site that cars drive past every
     *  day, so the answer holds until the notice ends. It stays on the phone. */
    fun keep(key: String) {
        kept = kept + key
        val all = stillOn(prefs.getStringSet(KEY_KEPT, null).orEmpty(), System.currentTimeMillis()) + key
        prefs.edit().putStringSet(KEY_KEPT, all).apply()
    }

    /** What the agencies along [route] say. The files are whole areas, so no position leaves the
     *  phone, and each is used until its own time runs out. */
    suspend fun load(route: Route): List<RoadEvent> = coroutineScope {
        val poly = route.polyline
        val quebec = if (poly.none { QuebecRoadEvents.inQuebec(it) }) null
            else async(Dispatchers.IO) { QuebecRoadEvents.load(http, radars = false, works = true) }
        val sources = withContext(Dispatchers.IO) { RoadEventSources.forRoute(poly, names(route), listOfNotNull(RoadFeedKeys.kept(context))) }
        RoadEventSources.load(http, sources).events + quebec?.await().orEmpty()
    }

    /** The way from [from] through [stops] to [to] that meets none of the closed roads [route] has
     *  after [aheadOfM], except the ones the driver keeps, and the points that hold a drive to it
     *  ([ClosureDetour.plan]). Null when the router finds none. The trip goes to that router, as
     *  other requests for directions do (with Home and Work hidden); the notices do not. */
    suspend fun around(
        route: Route, events: List<RoadEvent>, nowMs: Long, from: LatLng, to: LatLng, stops: List<LatLng>,
        headingDeg: Double? = null, aheadOfM: Double = 0.0,
    ): Pair<Route, List<LatLng>>? = withContext(Dispatchers.IO) {
        fun closed(r: Route) = on(r, events, nowMs, stops).filter { ClosureDetour.key(it) !in kept }
        val way = ClosureDetour.find(route, closed(route).filter { it.atM > aheadOfM }, ::closed) { out ->
            if (!isActive) null else data.hidingHome(from, stops, to, headingDeg) { a, through, b ->
                listOfNotNull(
                    ValhallaRouter.driveRoute(
                        http, listOf(a) + through + b,
                        RoutingPrefs.avoidTollsNow, RoutingPrefs.avoidHighwaysNow, RoutingPrefs.avoidFerriesNow,
                        headingDeg = headingDeg.takeIf { a == from }, closed = out,
                    ),
                )
            }.firstOrNull()
        }
        val plan = way?.let { ClosureDetour.plan(it.polyline, route.polyline, stops) }.orEmpty()
        if (way == null || plan.isEmpty()) null else way to plan
    }

    companion object {
        /** The closed roads not to ask about: kept by the driver ([keep]), or left with no answer or
         *  no way around since the app was opened. */
        @Volatile var kept: Set<String> = emptySet()

        /** Google knows most closures, and which "closed" sites cars still drive through. A route
         *  with its live traffic is trusted; the open router and the phone's own know neither. */
        fun asksOn(route: Route): Boolean = !route.hasLiveTraffic

        /** The answers of [keys] whose notice has not ended ([ClosureDetour.key] ends with it). */
        internal fun stillOn(keys: Set<String>, nowMs: Long): Set<String> =
            keys.filter { k -> (k.substringAfterLast('|').toLongOrNull() ?: Long.MAX_VALUE) > nowMs }.toSet()

        /** The closed roads of [events] on [route] that a trip with [stops] can go around. */
        fun on(route: Route, events: List<RoadEvent>, nowMs: Long, stops: List<LatLng>): List<OnRoute> {
            val poly = route.polyline
            if (poly.size < 2) return emptyList()
            val cum = RouteProjection.cumulative(poly)
            val closed = RoadEventAlerts.closures(poly, events, nowMs, RoadNames.along(route, cum.last()))
            return ClosureDetour.avoidable(closed, cum.last(), stops.mapNotNull { RouteProjection.alongMeters(poly, cum, it, STOP_OFF_M) })
        }

        private fun names(route: Route) = RoadNames.along(route, RouteProjection.cumulative(route.polyline).last())

        private const val STOP_OFF_M = 250.0
        private const val KEY_KEPT = "kept"
    }
}
