package app.vela.core.data.naming

import app.vela.core.data.HomeShield
import app.vela.core.data.RouteGeometry
import app.vela.core.model.LatLng
import app.vela.core.model.LegTime
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.distanceTo
import app.vela.core.nav.RouteProjection
import kotlin.math.abs

/**
 * Google's route between stand-ins ([HomeShield]) made into the route between the real places.
 * Google's line is cut where it comes out of the zone round the stand-in, or into it, and the open
 * router's way takes over there. It never runs to the stand-in itself.
 */
object RealEnds {
    /** An open route is on Google's road at a point when it passes this close, the same way. Wider
     *  would take the service road beside a highway for the highway. */
    private const val ON_ROAD_M = 15.0
    private const val SAME_WAY_DEG = 45.0
    /** The joint is spread over this much of the open router's line: the two lines run some meters
     *  apart, and end to end that step to the side reads as a turn. */
    private const val JOINT_M = 20.0
    /** Google's time for the first or last 800 to 1,500 m of a trip over the open router's for the
     *  same streets: 1.17 in the middle of 32 such ends in Montréal (2026-12-24, at night). At 1.2
     *  the error is 34 s on average. The pace of the streets that lead to the stand-in, in place of
     *  this, was up to 2.5 minutes too slow. */
    private const val CITY_PACE = 1.2

    /** Meters along [line] where it leaves the zone round [center] for the first time. */
    fun out(line: List<LatLng>, center: LatLng): Double? {
        val i = line.indexOfFirst { it.distanceTo(center) > HomeShield.ZONE_M }
        return if (i < 1) null else edge(line, i - 1, i, center)
    }

    /** Meters along [line] where it comes into the zone round [center] for the last time. */
    fun into(line: List<LatLng>, center: LatLng): Double? {
        val i = line.indexOfLast { it.distanceTo(center) > HomeShield.ZONE_M }
        return if (i < 0 || i == line.lastIndex) null else edge(line, i + 1, i, center)
    }

    /** Where the zone's edge crosses the segment from [inside] to [outside]. */
    private fun edge(line: List<LatLng>, inside: Int, outside: Int, center: LatLng): Double {
        val a = line[inside]; val b = line[outside]
        var lo = 0.0; var hi = 1.0
        repeat(20) {
            val f = (lo + hi) / 2
            val p = LatLng(a.lat + (b.lat - a.lat) * f, a.lng + (b.lng - a.lng) * f)
            if (p.distanceTo(center) > HomeShield.ZONE_M) hi = f else lo = f
        }
        val cum = RouteProjection.cumulative(line)
        return cum[inside] + (cum[outside] - cum[inside]) * hi
    }

    /** The part of the first of [open] that passes [at] on the course [courseDeg]: up to there
     *  ([before]), or from there on. */
    fun follow(open: List<Route>, at: LatLng, courseDeg: Double, before: Boolean): Route? = open.firstNotNullOfOrNull { r ->
        val cum = RouteProjection.cumulative(r.polyline)
        val m = RouteProjection.alongMeters(r.polyline, cum, at, ON_ROAD_M) ?: return@firstNotNullOfOrNull null
        if (abs(RouteGeometry.bearingDelta(RouteProjection.bearingAt(r.polyline, cum, m), courseDeg)) > SAME_WAY_DEG) return@firstNotNullOfOrNull null
        val (a, b) = if (before) 0.0 to m else m to cum.last()
        if (b - a < 1.0) return@firstNotNullOfOrNull null
        val steps = steps(r, a, b)
        val seconds = steps.sumOf { it.durationSeconds }
        Route(HybridRoute.slice(r.polyline, a, b), listOf(RouteLeg(b - a, seconds, null, steps)), b - a, seconds, null, source = r.source)
    }

    /** A straight way through [points], for when no router answers. */
    fun straight(points: List<LatLng>): Route {
        val m = points.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) }
        val s = m / 8.0
        val steps = listOf(Maneuver(ManeuverType.DEPART, "", points.first(), m, s), Maneuver(ManeuverType.ARRIVE, "", points.last(), 0.0, 0.0))
        return Route(points, listOf(RouteLeg(m, s, null, steps)), m, s, null)
    }

    /**
     * [google] with [head] in place of its first [fromM] meters and [tail] in place of all after
     * [toM]. A null one leaves that end as it is. Everything Google says along the part that stays
     * (its traffic, clock, exits, street names) moves with it. The new parts have no traffic of
     * their own: they take the open router's time and [CITY_PACE].
     */
    fun join(google: Route, head: Route?, fromM: Double, tail: Route?, toM: Double): Route {
        val total = RouteProjection.cumulative(google.polyline).last()
        val a = if (head == null) 0.0 else fromM
        val b = if (tail == null) total else toM
        val typical = google.durationSeconds
        val live = google.durationInTrafficSeconds
        val before = google.timeShare(0.0, a, total)
        val after = google.timeShare(b, total, total)
        val headM = head?.distanceMeters ?: 0.0
        val tailM = tail?.distanceMeters ?: 0.0
        val headS = head?.let { it.durationSeconds * CITY_PACE } ?: 0.0
        val tailS = tail?.let { it.durationSeconds * CITY_PACE } ?: 0.0
        val kept = StopLegs.googleLegs(google.copy(legTimes = emptyList()), listOfNotNull(a.takeIf { head != null }, b.takeIf { tail != null }))[if (head == null) 0 else 1]

        val line = ArrayList<LatLng>()
        fun add(pts: List<LatLng>) { for (p in pts) if (line.isEmpty() || line.last().distanceTo(p) > 0.05) line += p }
        head?.let { add(if (headM > JOINT_M * 5) HybridRoute.slice(it.polyline, 0.0, headM - JOINT_M) else it.polyline) }
        add(kept.polyline)
        tail?.let { add(if (tailM > JOINT_M * 5) HybridRoute.slice(it.polyline, JOINT_M, Double.MAX_VALUE) else it.polyline) }

        fun paced(r: Route, s: Double) = r.maneuvers.map { it.copy(durationSeconds = if (r.durationSeconds > 0.0) it.durationSeconds * s / r.durationSeconds else 0.0) }
        val steps = fold(listOfNotNull(head?.let { paced(it, headS) }, steps(google, a, b), tail?.let { paced(it, tailS) }))
        val distance = headM + (b - a) + tailM
        val newTypical = typical * (1.0 - before - after) + headS + tailS
        val newLive = live?.let { it * (1.0 - before - after) + headS + tailS }
        val k = if (google.distanceMeters > 0.0) total / google.distanceMeters else 1.0
        fun ends(l: LegTime, first: Boolean, last: Boolean): LegTime {
            val gone = (if (first) before else 0.0) + (if (last) after else 0.0)
            val s = (if (first) headS else 0.0) + (if (last) tailS else 0.0)
            return LegTime(
                l.distanceMeters * k + (if (first) headM - a else 0.0) + (if (last) tailM - (total - b) else 0.0),
                l.typicalSeconds - gone * typical + s, l.trafficSeconds?.let { t -> t - gone * (live ?: typical) + s },
            )
        }
        return google.copy(
            polyline = line,
            legs = listOf(RouteLeg(distance, newTypical, newLive, steps)),
            distanceMeters = distance,
            durationSeconds = newTypical,
            durationInTrafficSeconds = newLive,
            trafficSpans = kept.trafficSpans.map { it.copy(startMeters = it.startMeters + headM) },
            clock = kept.clock?.between(headM, headS, tailM, tailS),
            legTimes = google.legTimes.mapIndexed { i, l -> ends(l, i == 0, i == google.legTimes.lastIndex) },
            typicalLowSeconds = google.typicalLowSeconds?.plus(newTypical - typical),
            typicalHighSeconds = google.typicalHighSeconds?.plus(newTypical - typical),
            exitSigns = kept.exitSigns,
            stepNames = kept.stepNames,
            stepHeads = kept.stepHeads,
            // Every turn of the new parts counts as one of Google's, or it would be left unsaid
            // where Google "has no step".
            stepPoints = if (google.stepPoints.isEmpty()) emptyList() else
                head?.maneuvers.orEmpty().map { it.location } + kept.stepPoints + tail?.maneuvers.orEmpty().map { it.location },
            googleLegSides = if (tail == null || google.googleLegSides.isEmpty()) google.googleLegSides else google.googleLegSides.dropLast(1) + null,
            googleLegEnds = if (tail == null || google.googleLegEnds.isEmpty()) google.googleLegEnds else google.googleLegEnds.dropLast(1) + null,
        )
    }

    /** The steps of [r] from [fromM] to [toM] along its line. The one under way at [fromM] becomes
     *  a departure on the road the car is then on. */
    private fun steps(r: Route, fromM: Double, toM: Double): List<Maneuver> {
        val sum = r.maneuvers.sumOf { it.distanceMeters }
        if (sum <= 0.0) return emptyList()
        val cum = RouteProjection.cumulative(r.polyline)
        val k = cum.last() / sum
        val out = ArrayList<Maneuver>()
        var at = 0.0
        for (m in r.maneuvers) {
            val start = at
            at += m.distanceMeters * k
            if (m.type == ManeuverType.ARRIVE) { if (toM >= cum.last() - 1.0) out += m; continue }
            if (start >= toM || at <= fromM) continue
            val len = (minOf(at, toM) - maxOf(start, fromM)) / k
            val s = m.durationSeconds * len / m.distanceMeters
            val gone = (fromM - start) / k
            out += if (gone <= 0.0) m.copy(distanceMeters = len, durationSeconds = s) else {
                val (road, ref) = m.roadAt(gone)
                m.copy(
                    type = ManeuverType.DEPART, location = RouteProjection.pointAt(r.polyline, cum, fromM), distanceMeters = len, durationSeconds = s,
                    road = road, ref = ref, renames = m.renames.filter { it.atMeters > gone }.map { it.copy(atMeters = it.atMeters - gone) },
                )
            }
        }
        return out
    }

    /** The parts' steps as one trip's: an arrival or a departure at a joint goes into the step before. */
    private fun fold(parts: List<List<Maneuver>>): List<Maneuver> {
        val out = ArrayList<Maneuver>()
        parts.forEachIndexed { i, part ->
            for (m in part) {
                val joint = (m.type == ManeuverType.ARRIVE && i < parts.lastIndex) || (m.type == ManeuverType.DEPART && i > 0)
                if (!joint || out.isEmpty()) out += m else out[out.lastIndex] = RouteGeometry.foldVia(out.last(), m)
            }
        }
        return out
    }
}
