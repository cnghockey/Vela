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

/**
 * A route between stand-ins ([HomeShield]) made into the route between the real places. Its line is
 * cut where it comes out of the zone round the stand-in, or into it, and another way takes over
 * there ([app.vela.core.data.HomeTrips]). It never runs to the stand-in itself.
 */
object RealEnds {
    /** The joint is spread over this much of the new end's line: the two lines run some meters
     *  apart, and end to end that step to the side reads as a turn. */
    private const val JOINT_M = 20.0
    /** A junction this close to the part of the line that stays is still on it. */
    private const val ON_LINE_M = 40.0
    /** Google's time for the first or last 800 to 1,500 m of a trip over the open router's for the
     *  same streets: 1.17 in the middle of 32 such ends in Montréal (2026-12-24, at night). At 1.2
     *  the error is 34 s on average. */
    private const val OPEN_PACE = 1.2
    /** The phone's router puts a city street at 1.7 times the open router's time, now more, now
     *  less. This much of its seconds and the rest by length came within 25 s of the open router's
     *  at [OPEN_PACE], in the middle of 24 last legs in Montréal (2026-12-24). */
    private const val PHONE_PACE = 0.35
    private const val PHONE_MPS = 16.0

    /** [r], a way from the phone's router or from the open one, with about the time Google gives
     *  such streets. */
    fun paced(r: Route, byPhone: Boolean): Route {
        val s = if (byPhone) r.durationSeconds * PHONE_PACE + r.distanceMeters / PHONE_MPS else r.durationSeconds * OPEN_PACE
        val k = if (r.durationSeconds > 0.0) s / r.durationSeconds else 0.0
        return r.copy(
            durationSeconds = s,
            legs = r.legs.map { l -> l.copy(durationSeconds = l.durationSeconds * k, maneuvers = l.maneuvers.map { it.copy(durationSeconds = it.durationSeconds * k) }) },
            legTimes = r.legTimes.map { it.copy(typicalSeconds = it.typicalSeconds * k) },
        )
    }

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

    /** A straight way through [points], for when no router answers. */
    fun straight(points: List<LatLng>): Route {
        val m = points.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) }
        val s = m / 8.0
        val steps = listOf(Maneuver(ManeuverType.DEPART, "", points.first(), m, s), Maneuver(ManeuverType.ARRIVE, "", points.last(), 0.0, 0.0))
        return Route(points, listOf(RouteLeg(m, s, null, steps)), m, s, null)
    }

    /**
     * [r] with [head] in place of its first [fromM] meters and [tail] in place of all after [toM].
     * A null one leaves that end as it is. Everything [r] knows along the part that stays (traffic,
     * clock, limits, exits, street names) moves with it. The new parts have no traffic of their own.
     */
    fun join(r: Route, head: Route?, fromM: Double, tail: Route?, toM: Double): Route {
        val total = RouteProjection.cumulative(r.polyline).last()
        val a = if (head == null) 0.0 else fromM
        val b = if (tail == null) total else toM
        val typical = r.durationSeconds
        val live = r.durationInTrafficSeconds
        val before = r.timeShare(0.0, a, total)
        val after = r.timeShare(b, total, total)
        val headM = head?.distanceMeters ?: 0.0
        val tailM = tail?.distanceMeters ?: 0.0
        val headS = head?.durationSeconds ?: 0.0
        val tailS = tail?.durationSeconds ?: 0.0
        val kept = StopLegs.googleLegs(r.copy(legTimes = emptyList()), listOfNotNull(a.takeIf { head != null }, b.takeIf { tail != null }))[if (head == null) 0 else 1]
        val keptCum = RouteProjection.cumulative(kept.polyline)
        fun stays(p: LatLng) = RouteProjection.alongMeters(kept.polyline, keptCum, p, ON_LINE_M) != null

        fun lineOf(middle: List<LatLng>): List<LatLng> {
            val line = ArrayList<LatLng>()
            fun add(pts: List<LatLng>) { for (p in pts) if (line.isEmpty() || line.last().distanceTo(p) > 0.05) line += p }
            head?.let { add(if (headM > JOINT_M * 5) HybridRoute.slice(it.polyline, 0.0, headM - JOINT_M) else it.polyline) }
            add(middle)
            tail?.let { add(if (tailM > JOINT_M * 5) HybridRoute.slice(it.polyline, JOINT_M, Double.MAX_VALUE) else it.polyline) }
            return line
        }
        // The line to draw runs beside the one to drive: it is cut at the same places.
        val drawn = r.drawPolyline?.takeIf { it.size >= 2 }?.let { d ->
            val cum = RouteProjection.cumulative(d)
            val i = if (head == null) 0.0 else RouteProjection.alongMeters(d, cum, kept.polyline.first(), ON_LINE_M)
            val j = if (tail == null) cum.last() else RouteProjection.alongMeters(d, cum, kept.polyline.last(), ON_LINE_M)
            if (i == null || j == null || j <= i) null else lineOf(HybridRoute.slice(d, i, j))
        }

        val steps = fold(listOfNotNull(head?.maneuvers, steps(r, a, b), tail?.maneuvers))
        val k = if (r.distanceMeters > 0.0) total / r.distanceMeters else 1.0
        fun ends(i: Int, of: Int, m: Double, typicalS: Double, liveS: Double?): LegTime {
            val gone = (if (i == 0) before else 0.0) + (if (i == of - 1) after else 0.0)
            val s = (if (i == 0) headS else 0.0) + (if (i == of - 1) tailS else 0.0)
            return LegTime(
                m * k + (if (i == 0) headM - a else 0.0) + (if (i == of - 1) tailM - (total - b) else 0.0),
                typicalS - gone * typical + s, liveS?.let { t -> t - gone * (live ?: typical) + s },
            )
        }
        val newTypical = typical * (1.0 - before - after) + headS + tailS
        val newLive = live?.let { it * (1.0 - before - after) + headS + tailS }
        return r.copy(
            polyline = lineOf(kept.polyline),
            drawPolyline = drawn,
            legs = listOf(RouteLeg(headM + (b - a) + tailM, newTypical, newLive, steps)),
            distanceMeters = headM + (b - a) + tailM,
            durationSeconds = newTypical,
            durationInTrafficSeconds = newLive,
            trafficSpans = kept.trafficSpans.map { it.copy(startMeters = it.startMeters + headM) },
            clock = kept.clock?.between(headM, headS, tailM, tailS),
            legTimes = r.legTimes.mapIndexed { i, l -> ends(i, r.legTimes.size, l.distanceMeters, l.typicalSeconds, l.trafficSeconds) },
            typicalLowSeconds = r.typicalLowSeconds?.plus(newTypical - typical),
            typicalHighSeconds = r.typicalHighSeconds?.plus(newTypical - typical),
            exitSigns = kept.exitSigns,
            stepNames = kept.stepNames,
            stepHeads = kept.stepHeads,
            stepPoints = if (r.stepPoints.isEmpty()) emptyList() else
                head?.maneuvers.orEmpty().map { it.location } + kept.stepPoints + tail?.maneuvers.orEmpty().map { it.location },
            googleLegSides = if (tail == null || r.googleLegSides.isEmpty()) r.googleLegSides else r.googleLegSides.dropLast(1) + null,
            googleLegEnds = if (tail == null || r.googleLegEnds.isEmpty()) r.googleLegEnds else r.googleLegEnds.dropLast(1) + null,
            limitSpans = head?.limitSpans.orEmpty() +
                r.limitSpans.mapNotNull { s ->
                    val from = maxOf(s.startMeters, a)
                    val to = minOf(s.startMeters + s.lengthMeters, b)
                    if (to - from < 1.0) null else s.copy(startMeters = from - a + headM, lengthMeters = to - from)
                } + tail?.limitSpans.orEmpty().map { it.copy(startMeters = it.startMeters + headM + (b - a)) },
            diverges = r.diverges.filter { stays(it.at) },
            passLanes = r.passLanes.filter { stays(it.at) },
            sharedRoads = r.sharedRoads.filter { it.line.any(::stays) } + head?.sharedRoads.orEmpty() + tail?.sharedRoads.orEmpty(),
            roadNamesLatin = head?.roadNamesLatin.orEmpty() + tail?.roadNamesLatin.orEmpty() + r.roadNamesLatin,
        )
    }

    /** [r]'s steps from [fromM] to [toM] along its line. The one under way at [fromM] becomes a
     *  departure on the road the car is then on. */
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
            out += if (gone <= 0.0) m.copy(distanceMeters = len, durationSeconds = s, renames = m.renames.filter { it.atMeters < len }) else {
                val (road, ref) = m.roadAt(gone)
                m.copy(
                    type = ManeuverType.DEPART, location = RouteProjection.pointAt(r.polyline, cum, fromM), distanceMeters = len, durationSeconds = s,
                    road = road, ref = ref, renames = m.renames.filter { it.atMeters > gone }.map { it.copy(atMeters = it.atMeters - gone) }.filter { it.atMeters < len },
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
