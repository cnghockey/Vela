package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.nav.RouteProjection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A toll a route pays on the road [roadId]: [cents] to [maxCents] of [currency] for a two-axle car,
 *  and [feeCents] more for a driver with no transponder. [byPass] when another E-ZPass has another
 *  price there. */
data class TollCharge(
    val name: String,
    val cents: Int,
    val feeCents: Int,
    val maxCents: Int = cents,
    val currency: String = "CAD",
    val roadId: String = "",
    val byPass: Boolean = false,
)

/** What a route's tolls come to: the [charges] the toll files price. Not [complete] when the route
 *  also drives a toll road they know and have no price for, so the total is a least one. */
class TollPrice(val charges: List<TollCharge>, val complete: Boolean)

/**
 * What a car pays on the toll roads in the toll file (`tolls.json`, SPEC 7, Toll prices), built by
 * `scripts/build-tolls.py` and downloaded without an app release.
 *
 * A road is priced by the kilometer. Its rate depends on the direction, the kind of day and the time
 * band, and is held as the cheapest and dearest zone's rate, so the price is a range: the kilometers
 * driven on the road at each, plus the trip toll of each trip, with the per-trip fee for a driver
 * without a transponder beside it. A crossing (`kind` `crossing`, a toll bridge) costs the same
 * however much of it the route drives: its bands hold cents per crossing, not per kilometer. A
 * `gates` road is priced where it charges: each gate is a short piece of road and the units a car
 * pays for driving it (a mile count, or 1), its bands hold cents per unit, and the sum is rounded
 * once. An `area` is a part of a city that charges for driving in: a drive that starts inside pays
 * nothing to leave. A period can hold other bands for a driver with a given pass (`pass_bands`). A trip
 * is priced at the time it reaches the road, from the rate period in force on that day. A road with
 * no period in force that day shows no price, never an old one. Saturday and Sunday are the weekend;
 * a weekday holiday is priced as a weekday.
 */
object Tolls {
    /** The loaded roads, by the file they came from. */
    @Volatile private var files: Map<String, List<Road>> = emptyMap()
    private val roads: List<Road> get() = files.values.flatten()

    /** The roads loaded, for the diagnostics. */
    val roadCount: Int get() = roads.size

    /** Replaces the roads loaded from [file] with those in [json]. False, keeping what is loaded,
     *  when the file cannot be read. A road of a kind or currency this build does not price is left
     *  out. */
    @Synchronized
    fun load(json: String, file: String = "tolls"): Boolean {
        val parsed = runCatching {
            Json.parseToJsonElement(json).jsonObject.getValue("roads").jsonArray.mapNotNull { Road.parse(it.jsonObject) }
        }.getOrNull() ?: return false
        files = files + (file to parsed)
        return true
    }

    /** The tolls a car pays on [route] leaving at [nowMs] on a drive of [durationS], for a driver
     *  with [pass] (a key of `pass_bands`), or with none of those passes. */
    fun charges(route: List<LatLng>, nowMs: Long, durationS: Double, pass: String? = null): List<TollCharge> =
        price(route, nowMs, durationS, pass).charges

    /** As [charges], with whether they are all the tolls the files know on [route]. */
    fun price(route: List<LatLng>, nowMs: Long, durationS: Double, pass: String? = null): TollPrice {
        val none = TollPrice(emptyList(), true)
        val held = roads
        if (route.size < 2 || held.isEmpty()) return none
        val near = held.filter { r -> route.any { r.inBox(it) } }
        if (near.isEmpty()) return none
        val cum = RouteProjection.cumulative(route)
        if (cum.last() <= 0.0) return none
        val driven = Driven(route, cum)
        var complete = true
        val charges = near.mapNotNull { road ->
            val passed = road.passed(driven)
            if (passed.isEmpty()) return@mapNotNull null
            val charge = road.charge(passed, cum.last(), nowMs, durationS, pass)
            if (charge == null) complete = false
            charge?.takeIf { it.maxCents > 0 || it.feeCents > 0 }
        }
        return TollPrice(charges, complete)
    }

    internal class Band(val fromMinute: Int, val minCentsPerKm: Double, val maxCentsPerKm: Double)

    internal class Period(
        val effective: LocalDate,
        val validUntil: LocalDate,
        val tripCents: Int,
        val feeCents: Int,
        /** Keyed by direction ("east", "west" or "any"), then "weekday" or "weekend". */
        val bands: Map<String, Map<String, List<Band>>>,
        /** The bands of a driver with a pass that changes the price, by pass. */
        val passBands: Map<String, Map<String, Map<String, List<Band>>>> = emptyMap(),
    ) {
        /** The cheapest and dearest rate, in cents per kilometer (per crossing on a crossing road,
         *  per unit on a gates road), for a car entering at [t] with [pass]. */
        fun rateRange(eastbound: Boolean, t: ZonedDateTime, pass: String? = null): Pair<Double, Double>? {
            val own = passBands[pass] ?: bands
            val byDay = own[if (eastbound) "east" else "west"] ?: own["any"] ?: return null
            val weekend = t.dayOfWeek == DayOfWeek.SATURDAY || t.dayOfWeek == DayOfWeek.SUNDAY
            val list = byDay[if (weekend) "weekend" else "weekday"]?.takeIf { it.isNotEmpty() } ?: return null
            val minute = t.hour * 60 + t.minute
            // Before the day's first band is the last one's overnight.
            val band = list.lastOrNull { it.fromMinute <= minute } ?: list.last()
            return band.minCentsPerKm to band.maxCentsPerKm
        }
    }

    /** A route's points every [STEP_M], worked out once for all the roads. */
    internal class Driven(private val route: List<LatLng>, private val cum: DoubleArray) {
        val points: List<LatLng> = List((cum.last() / STEP_M).toInt() + 1) { RouteProjection.pointAt(route, cum, it * STEP_M) }
        fun bearingAt(i: Int): Double = RouteProjection.bearingAt(route, cum, i * STEP_M)
    }

    /** A trip on a road: where it starts along the route, how long it is, and which way. */
    internal class Run(val startM: Double, val lengthM: Double, val eastbound: Boolean)

    /** A trip through one gate, and the units it pays. */
    internal class Passed(val run: Run, val units: Double)

    /** Where a road charges, inside [box]. A stretch on it counts from [minRunM]. */
    internal abstract class Place(private val box: DoubleArray, private val minRunM: Double) {
        fun inBox(p: LatLng): Boolean = p.lat in box[0]..box[2] && p.lng in box[1]..box[3]

        /** Whether a car at [p] going toward [heading] is on it. */
        protected abstract fun holds(p: LatLng, heading: Double): Boolean

        /** The stretches of [driven] on it, in order. */
        open fun runs(driven: Driven): List<Run> {
            val out = ArrayList<Run>()
            var start = -1
            var last = -1
            fun close() {
                val lengthM = (last - start + 1) * STEP_M
                if (start >= 0 && lengthM >= minRunM) {
                    out += Run(start * STEP_M, lengthM, driven.points[last].lng > driven.points[start].lng)
                }
                start = -1
            }
            driven.points.forEachIndexed { i, p ->
                if (inBox(p) && holds(p, driven.bearingAt(i))) {
                    if (start < 0) start = i else if ((i - last) * STEP_M > GAP_M) { close(); start = i }
                    last = i
                } else if (start >= 0 && (i - last) * STEP_M > GAP_M) close()
            }
            close()
            return out
        }
    }

    /** All the streets inside [edge], for a drive that enters it. */
    internal class Area(private val edge: List<LatLng>, box: DoubleArray) : Place(box, MIN_AREA_M) {
        override fun holds(p: LatLng, heading: Double): Boolean {
            var inside = false
            for (i in edge.indices) {
                val a = edge[i]; val b = edge[(i + 1) % edge.size]
                if ((a.lat > p.lat) != (b.lat > p.lat) && p.lng < (b.lng - a.lng) * (p.lat - a.lat) / (b.lat - a.lat) + a.lng) inside = !inside
            }
            return inside
        }

        override fun runs(driven: Driven): List<Run> = super.runs(driven).filter { it.startM > 0.0 }
    }

    /** Pieces of road in the direction of traffic. */
    internal class Track(box: DoubleArray, lines: List<List<LatLng>>, minRunM: Double) : Place(box, minRunM) {
        private class Seg(val a: LatLng, val b: LatLng, val heading: Double)

        /** The road's pieces, by the grid cell their box touches. */
        private val grid: Map<Long, List<Seg>> = HashMap<Long, MutableList<Seg>>().also { g ->
            for (w in lines) for (i in 0 until w.size - 1) {
                val s = Seg(w[i], w[i + 1], headingDeg(w[i], w[i + 1]))
                for (r in cell(minOf(s.a.lat, s.b.lat) - PAD)..cell(maxOf(s.a.lat, s.b.lat) + PAD))
                    for (c in cell(minOf(s.a.lng, s.b.lng) - PAD)..cell(maxOf(s.a.lng, s.b.lng) + PAD))
                        g.getOrPut(key(r, c)) { ArrayList() }.add(s)
            }
        }

        override fun holds(p: LatLng, heading: Double): Boolean =
            grid[key(cell(p.lat), cell(p.lng))]?.any { s ->
                angleBetween(heading, s.heading) <= HEADING_TOLERANCE_DEG && distanceToSegM(p, s.a, s.b) <= ON_M
            } == true
    }

    /** A stretch of [place] costs [units], or its length when null. */
    internal class Gate(val place: Place, val units: Double?)

    internal class Road(
        val id: String,
        val name: String,
        val zone: ZoneId,
        private val currency: String,
        private val box: DoubleArray,
        private val gates: List<Gate>,
        val periods: List<Period>,
    ) {
        fun inBox(p: LatLng): Boolean = p.lat in box[0]..box[2] && p.lng in box[1]..box[3]

        fun period(day: LocalDate): Period? = periods.lastOrNull { !day.isBefore(it.effective) && !day.isAfter(it.validUntil) }

        /** The stretches of [driven] this road charges for. */
        fun passed(driven: Driven): List<Passed> = gates.flatMap { g ->
            g.place.runs(driven).map { Passed(it, g.units ?: (it.lengthM / 1000.0)) }
        }

        /** The road's toll for [passed], or null when one of them has no price: it falls on a day
         *  no period covers. Never below zero: a gate of negative units takes back another's
         *  charge. */
        fun charge(passed: List<Passed>, totalM: Double, nowMs: Long, durationS: Double, pass: String?): TollCharge? {
            var low = 0.0
            var high = 0.0
            var fee = 0
            var byPass = false
            for (x in passed) {
                val entry = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs + (x.run.startM / totalM * durationS * 1000.0).toLong()), zone)
                val p = period(entry.toLocalDate()) ?: return null
                val (min, max) = p.rateRange(x.run.eastbound, entry, pass) ?: return null
                low += x.units * min + p.tripCents
                high += x.units * max + p.tripCents
                fee += p.feeCents
                byPass = byPass || p.passBands.isNotEmpty()
            }
            return TollCharge(name, low.roundToInt().coerceAtLeast(0), fee, high.roundToInt().coerceAtLeast(0), currency, id, byPass)
        }

        companion object {
            fun parse(o: JsonObject): Road? = runCatching {
                val kind = o.str("kind")
                val currency = o.str("currency")
                if (kind !in setOf("distance", "crossing", "gates", "area") || currency !in setOf("CAD", "USD")) return null
                val box = o.getValue("box").jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
                require(box.size == 4)
                val gates = when (kind) {
                    "gates" -> o.getValue("gates").jsonArray.map { it.jsonObject }.map { g ->
                        val lines = lines(g)
                        Gate(Track(boxOf(lines), lines, g.getValue("min_m").jsonPrimitive.double), g.getValue("units").jsonPrimitive.double)
                    }
                    "area" -> listOf(Gate(Area(points(o.str("area")), box), 1.0))
                    else -> listOf(Gate(Track(box, lines(o), MIN_RUN_M), if (kind == "crossing") 1.0 else null))
                }
                val periods = o.getValue("periods").jsonArray.map { pe ->
                    val p = pe.jsonObject
                    Period(
                        LocalDate.parse(p.str("effective")),
                        LocalDate.parse(p.str("valid_until")),
                        p.getValue("trip_cents").jsonPrimitive.int,
                        p.getValue("fee_cents").jsonPrimitive.int,
                        bands(p.getValue("bands").jsonObject),
                        p["pass_bands"]?.jsonObject?.mapValues { (_, b) -> bands(b.jsonObject) }.orEmpty(),
                    )
                }.sortedBy { it.effective }
                Road(o.str("id"), o.str("name"), ZoneId.of(o.str("zone")), currency, box, gates, periods)
            }.getOrNull()

            private fun bands(o: JsonObject): Map<String, Map<String, List<Band>>> = o.mapValues { (_, byDay) ->
                byDay.jsonObject.mapValues { (_, list) ->
                    list.jsonArray.map { b ->
                        val a = b as JsonArray
                        Band(a[0].jsonPrimitive.int, a[1].jsonPrimitive.double, a[2].jsonPrimitive.double)
                    }
                }
            }

            private fun lines(o: JsonObject): List<List<LatLng>> = o.getValue("lines").jsonArray.map { points(it.jsonPrimitive.content) }

            private fun points(s: String): List<LatLng> =
                s.split(' ').map { p -> p.split(',').let { LatLng(it[0].toDouble(), it[1].toDouble()) } }

            /** The box of [lines], with a margin past [ON_M]. */
            private fun boxOf(lines: List<List<LatLng>>): DoubleArray {
                val all = lines.flatten()
                return doubleArrayOf(all.minOf { it.lat } - PAD, all.minOf { it.lng } - PAD, all.maxOf { it.lat } + PAD, all.maxOf { it.lng } + PAD)
            }

            private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content
        }
    }

    /** The route is sampled this often, and a sample is on the road when a piece of it going the
     *  same way is within [ON_M]. */
    private const val STEP_M = 50.0
    private const val ON_M = 25.0
    private const val HEADING_TOLERANCE_DEG = 60.0

    /** A run holds across a gap this long: an interchange can drop a sample or two. */
    private const val GAP_M = 300.0

    /** A shorter stretch than this is a road passing over or under, not a trip on it. */
    private const val MIN_RUN_M = 1_000.0

    /** A shorter stretch than this in a charged area is the edge drawn a little off the road. */
    private const val MIN_AREA_M = 150.0

    /** The grid the pieces are filed in, in degrees, and the margin each piece's box gets (about
     *  35 m of latitude, more than [ON_M]). */
    private const val CELL_DEG = 0.01
    private const val PAD = 0.0004

    private fun cell(v: Double): Long = floor(v / CELL_DEG).toLong()
    private fun key(row: Long, col: Long): Long = (row shl 32) xor (col and 0xffffffffL)

    private fun headingDeg(a: LatLng, b: LatLng): Double {
        val dy = b.lat - a.lat
        val dx = (b.lng - a.lng) * cos(Math.toRadians((a.lat + b.lat) / 2))
        return (Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0
    }

    private fun angleBetween(a: Double, b: Double): Double {
        val d = abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }

    private fun distanceToSegM(p: LatLng, a: LatLng, b: LatLng): Double {
        val mLng = 111_320.0 * cos(Math.toRadians(p.lat))
        val bx = (b.lng - a.lng) * mLng; val by = (b.lat - a.lat) * 111_320.0
        val px = (p.lng - a.lng) * mLng; val py = (p.lat - a.lat) * 111_320.0
        val len2 = bx * bx + by * by
        val t = if (len2 == 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        return hypot(px - t * bx, py - t * by)
    }

    /** The loaded road [id], for tests. */
    internal fun road(id: String): Road? = roads.firstOrNull { it.id == id }
}
