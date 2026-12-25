package app.vela.core.data

import app.vela.core.data.RoadEventAlerts.OnRoute
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import app.vela.core.nav.CameraDetour
import app.vela.core.nav.RouteProjection
import app.vela.core.nav.SavedRoutes

/**
 * A way around a closed street that an agency's file puts on the route.
 *
 * The open router and the phone's own know nothing of a city's closures, so without Google a route can
 * lead into one. [find] asks for the trip again with the closed part of the road left out, looks for
 * closures on the answer, and asks once more when it found another. The driver is asked first: a
 * permit can say "closed" for years while the street is open today.
 */
object ClosureDetour {
    /** A closure this near the start, a stop or the end is the trip's own street: no way around. */
    const val OWN_STREET_M = 80.0

    /** A point on the closed part for every this many meters, away from its ends, where the streets
     *  that stay open cross. A long closure gets [POINTS_EACH], wider apart: a way that slips
     *  between two of them is met again on the answer. */
    const val POINT_EVERY_M = 30.0
    const val END_INSET_M = 15.0
    const val POINTS_EACH = 10

    /** The router takes 50 points in one request. */
    const val MAX_POINTS = 50
    const val ROUNDS = 3

    /** The closures of [closures] that a trip [lengthM] long, with stops at [stopsM], can go around. */
    fun avoidable(closures: List<OnRoute>, lengthM: Double, stopsM: List<Double> = emptyList()): List<OnRoute> =
        closures.filter { c -> (stopsM + 0.0 + lengthM).none { it in c.atM - OWN_STREET_M..c.atM + c.lengthM + OWN_STREET_M } }

    /** During a drive the question comes with the time to read it, to get an answer from the router
     *  and to turn off, and not a whole trip ahead. */
    const val ASK_LEAD_S = 30.0
    const val ASK_MIN_M = 400.0
    const val ASK_MAX_M = 15_000.0

    /** The closure of [closures] to ask the driver about now, [traveledM] along the route. */
    fun toAsk(closures: List<OnRoute>, traveledM: Double, speedMps: Double, answered: (String) -> Boolean): OnRoute? =
        closures.firstOrNull { c -> c.atM - traveledM in maxOf(ASK_MIN_M, speedMps * ASK_LEAD_S)..ASK_MAX_M && !answered(key(c)) }

    /** Names a closure in the driver's answers. The notice names it, not its place on one route. */
    fun key(c: OnRoute): String = "${c.event?.roads}|${c.event?.line?.firstOrNull()}|${c.event?.untilMs}"

    /** Points of [route] on the closed parts, for the router to leave out. */
    fun closedPoints(route: List<LatLng>, closures: List<OnRoute>): List<LatLng> {
        val cum = RouteProjection.cumulative(route)
        return closures.flatMap { c ->
            val inset = minOf(END_INSET_M, c.lengthM / 3)
            val from = c.atM + inset; val span = c.lengthM - 2 * inset
            val n = (span / POINT_EVERY_M).toInt().coerceAtMost(POINTS_EACH - 1)
            if (n < 1) listOf(c.atM + c.lengthM / 2) else (0..n).map { from + span * it / n }
        }.map { RouteProjection.pointAt(route, cum, it) }
    }

    /**
     * A route from [ask], given the points to leave out, that none of [closuresOn] is on. Null when
     * the router gives none, or still meets a closure after [ROUNDS] requests.
     */
    inline fun find(route: Route, closures: List<OnRoute>, closuresOn: (Route) -> List<OnRoute>, ask: (List<LatLng>) -> Route?): Route? {
        val out = ArrayList<LatLng>()
        var on = route; var closed = closures
        repeat(ROUNDS) {
            out += closedPoints(on.polyline, closed)
            if (out.size > MAX_POINTS) return null
            on = ask(out.toList()) ?: return null
            closed = closuresOn(on)
            if (closed.isEmpty()) return on
        }
        return null
    }

    /**
     * The trip's points between its ends for a drive that keeps to [around] and not to [route]: its
     * [stops], and silent points where the two part ([Route.detourPlan]). Empty when nothing tells
     * the two apart.
     */
    fun plan(around: List<LatLng>, route: List<LatLng>, stops: List<LatLng>): List<LatLng> {
        val cum = RouteProjection.cumulative(around)
        // One block over for less than a block's length: the point that is farthest from the route.
        val vias = SavedRoutes.viasAgainst(around, route).ifEmpty { listOfNotNull(farthest(around, cum, route)) }
        if (vias.isEmpty()) return emptyList()
        return CameraDetour.mergePlan(
            stops.map { RouteProjection.alongMeters(around, cum, it, STOP_OFF_M) to it },
            vias.map { (RouteProjection.alongMeters(around, cum, it) ?: 0.0) to it },
        )
    }

    private const val STOP_OFF_M = 250.0
    private const val APART_M = 25.0

    private fun farthest(around: List<LatLng>, cum: DoubleArray, route: List<LatLng>): LatLng? {
        val routeCum = RouteProjection.cumulative(route)
        fun off(p: LatLng): Double {
            val m = RouteProjection.alongMeters(route, routeCum, p, Double.MAX_VALUE) ?: return 0.0
            return p.distanceTo(RouteProjection.pointAt(route, routeCum, m))
        }
        return generateSequence(0.0) { it + APART_M }.takeWhile { it < cum.last() }.map { RouteProjection.pointAt(around, cum, it) }
            .maxByOrNull(::off)?.takeIf { off(it) >= APART_M }
    }
}
