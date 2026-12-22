package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.nav.CameraAlerts
import app.vela.core.nav.RouteProjection
import app.vela.core.nostr.NostrEvent
import kotlin.math.abs
import kotlin.math.cos

/**
 * A category of road report, as the shared road-event format names it (NIP-F7,
 * `nips/road-events.md` in jooray/roadbeacon). [tag] is the `t` tag; [lifetimeS] is how long a
 * report shows with no votes.
 */
enum class RoadReportType(val tag: String, val lifetimeS: Long) {
    POLICE("police", 4 * 3600L),
    SPEED_CAMERA("speed_camera", 30 * 86_400L),
    TRAFFIC_JAM("traffic_jam", 3600L),
    ACCIDENT("accident", 4 * 3600L),
    ROAD_CLOSURE("road_closure", 24 * 3600L),
    CONSTRUCTION("construction", 15 * 86_400L),
    HAZARD("hazard", 4 * 3600L),
    ROAD_CONDITION("road_condition", 15 * 86_400L),
    POTHOLE("pothole", 7 * 86_400L),
    FOG("fog", 4 * 3600L),
    ICE("ice", 4 * 3600L),
    ANIMAL("animal", 3600L),
    POLICE_STATION("police_station", 30 * 86_400L),
    SURVEILLANCE_CAMERA("surveillance_camera", 30 * 86_400L),
    OTHER("other", 4 * 3600L),
    ;

    companion object {
        /** The category of a `t` value. A value outside the list reads as [OTHER], as the
         *  reference clients read it. */
        fun of(tag: String): RoadReportType = entries.firstOrNull { it.tag == tag } ?: OTHER
    }
}

/** A road report (kind 1315): what, where, by whom and when; [expiration] is when relays may
 *  drop it. */
data class RoadReport(
    val id: String,
    val pubkey: String,
    val type: RoadReportType,
    val at: LatLng,
    val createdAt: Long,
    val expiration: Long,
    val comment: String = "",
)

/** A vote on a report (kind 1316): [stillThere] true for "still there", false for "no longer
 *  there". */
data class RoadVote(
    val id: String,
    val pubkey: String,
    val reportId: String,
    val stillThere: Boolean,
    val createdAt: Long,
)

/**
 * Road reports drivers publish on Nostr, in the format Roadstr and Roadbeacon share: reading,
 * writing, and how votes decide how long a report shows. Pure, so the rules are unit-tested.
 */
object RoadReports {
    const val KIND_REPORT = 1315
    const val KIND_VOTE = 1316

    /** Relays keep a report at least this long (NIP-40), so a vote can still extend it. */
    const val RELAY_TTL_S = 1_209_600L

    /** How far back a fresh query asks: the longest lifetime, so a camera reported 20 days ago
     *  still shows. */
    const val LOOKBACK_S = 30L * 86_400

    /** A vote dated further than this in the future is ignored. */
    const val MAX_FUTURE_SKEW_S = 300L

    /** A report is hidden while the votes of this last window deny it more than they confirm it. */
    const val CONFLICT_WINDOW_S = 300L

    private const val BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz"
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    // --- reading -------------------------------------------------------------------------------

    /**
     * The report [e] carries, or null when it is not one in the shared layout. The deprecated
     * layout (an `alt` tag, or `t` before `lat`) is not shown, as the format asks. A missing
     * `expiration` falls back to the category's lifetime.
     */
    fun parseReport(e: NostrEvent): RoadReport? {
        if (e.kind != KIND_REPORT) return null
        if (e.tags.firstOrNull()?.firstOrNull() != "lat" || e.tags.any { it.firstOrNull() == "alt" }) return null
        val lat = e.tag("lat")?.toDoubleOrNull()?.takeIf { it.isFinite() && abs(it) <= 90.0 } ?: return null
        val lng = e.tag("lon")?.toDoubleOrNull()?.takeIf { it.isFinite() && abs(it) <= 180.0 } ?: return null
        val type = RoadReportType.of(e.tag("t") ?: return null)
        val expiration = e.tag("expiration")?.toLongOrNull() ?: (e.createdAt + type.lifetimeS)
        return RoadReport(e.id, e.pubkey, type, LatLng(lat, lng), e.createdAt, expiration, e.content)
    }

    /** The vote [e] carries, or null when it is not one. */
    fun parseVote(e: NostrEvent): RoadVote? {
        if (e.kind != KIND_VOTE) return null
        val report = e.tag("e")?.takeIf { HEX64.matches(it) } ?: return null
        val still = when (e.tag("status")) {
            "still_there" -> true
            "no_longer_there" -> false
            else -> return null
        }
        return RoadVote(e.id, e.pubkey, report, still, e.createdAt)
    }

    // --- writing -------------------------------------------------------------------------------

    /** [deg] as the format writes it: rounded to six decimals, a dot, no locale. */
    fun coordinate(deg: Double): String {
        val e6 = Math.round(deg * 1_000_000.0)
        val mag = abs(e6)
        return (if (e6 < 0) "-" else "") + (mag / 1_000_000) + "." + (mag % 1_000_000).toString().padStart(6, '0')
    }

    /** The geohash of a point, [precision] characters long. */
    fun geohash(lat: Double, lng: Double, precision: Int): String {
        var latLo = -90.0; var latHi = 90.0; var lngLo = -180.0; var lngHi = 180.0
        val sb = StringBuilder()
        var bit = 0; var ch = 0; var even = true
        while (sb.length < precision) {
            if (even) {
                val mid = (lngLo + lngHi) / 2
                if (lng >= mid) { ch = ch or (1 shl (4 - bit)); lngLo = mid } else lngHi = mid
            } else {
                val mid = (latLo + latHi) / 2
                if (lat >= mid) { ch = ch or (1 shl (4 - bit)); latLo = mid } else latHi = mid
            }
            even = !even
            if (++bit == 5) { sb.append(BASE32[ch]); bit = 0; ch = 0 }
        }
        return sb.toString()
    }

    /** The tags of a report of [type] at [at] made at [createdAt], in the order the format
     *  fixes. The geohashes come from the six-decimal values the tags name. */
    fun reportTags(type: RoadReportType, at: LatLng, createdAt: Long): List<List<String>> {
        val lat = coordinate(at.lat); val lng = coordinate(at.lng)
        val la = lat.toDouble(); val lo = lng.toDouble()
        return listOf(
            listOf("lat", lat),
            listOf("lon", lng),
            listOf("g", geohash(la, lo, 4)),
            listOf("g", geohash(la, lo, 5)),
            listOf("g", geohash(la, lo, 6)),
            listOf("t", type.tag),
            listOf("expiration", (createdAt + maxOf(RELAY_TTL_S, type.lifetimeS)).toString()),
        )
    }

    /** The tags of a vote on [reportId]: `e` and `status`, nothing else. */
    fun voteTags(reportId: String, stillThere: Boolean): List<List<String>> =
        listOf(listOf("e", reportId), listOf("status", if (stillThere) "still_there" else "no_longer_there"))

    // --- display lifetime ----------------------------------------------------------------------

    /** The votes that count on [report]: each key's latest, nothing older than the report or
     *  dated more than [MAX_FUTURE_SKEW_S] ahead. A key's own tie goes to "still there". */
    fun admissible(report: RoadReport, votes: List<RoadVote>, now: Long): List<RoadVote> {
        val latest = HashMap<String, RoadVote>()
        for (v in votes) {
            if (v.reportId != report.id) continue
            if (v.createdAt < report.createdAt || v.createdAt > now + MAX_FUTURE_SKEW_S) continue
            val known = latest[v.pubkey]
            if (known == null || v.createdAt > known.createdAt || (v.createdAt == known.createdAt && v.stillThere)) latest[v.pubkey] = v
        }
        return latest.values.toList()
    }

    /** When [report] stops showing: its lifetime, extended by each "still there", cut by each
     *  "no longer there" (a tie applies the denial first, so it keeps the report), and never past
     *  its `expiration`. */
    fun expiry(report: RoadReport, votes: List<RoadVote>, now: Long): Long {
        val life = report.type.lifetimeS
        var until = report.createdAt + life
        for (v in admissible(report, votes, now).sortedWith(compareBy<RoadVote> { it.createdAt }.thenBy { it.stillThere })) {
            until = if (v.stillThere) maxOf(until, v.createdAt + life) else minOf(until, v.createdAt)
        }
        return minOf(until, report.expiration)
    }

    /** True when [report] shows at [now]: before its [expiry], and not denied more than confirmed
     *  in the last [CONFLICT_WINDOW_S]. */
    fun visible(report: RoadReport, votes: List<RoadVote>, now: Long): Boolean {
        if (now >= expiry(report, votes, now)) return false
        val recent = admissible(report, votes, now).filter { now - it.createdAt < CONFLICT_WINDOW_S }
        return recent.count { !it.stillThere } <= recent.count { it.stillThere }
    }

    // --- asking along a route ------------------------------------------------------------------

    /** A route is sampled this often for its cells. */
    const val CELL_SAMPLE_M = 500.0

    /** Around each sample, points this far north, south, east and west are added, so a report
     *  near the route but across a cell's edge is still asked for. */
    const val CELL_REACH_M = 1_000.0

    /** At most this many cells per query, taken from the start of the route. */
    const val MAX_CELLS = 200

    /**
     * The 4-character geohash cells (about 20 by 40 km) that hold every point within
     * [CELL_REACH_M] minus half a sample of [route], in route order. Reports carry their 4, 5 and
     * 6-character cells, so asking relays for these finds every report near the route.
     */
    fun routeCells(route: List<LatLng>, maxCells: Int = MAX_CELLS): List<String> {
        val out = LinkedHashSet<String>()
        fun add(p: LatLng) {
            val dLat = CELL_REACH_M / 111_320.0
            val dLng = CELL_REACH_M / (111_320.0 * cos(Math.toRadians(p.lat)).coerceAtLeast(0.01))
            for (a in -1..1) for (b in -1..1) out += geohash(p.lat + a * dLat, p.lng + b * dLng, 4)
        }
        if (route.isEmpty()) return emptyList()
        add(route[0])
        for (i in 1 until route.size) {
            val a = route[i - 1]; val b = route[i]
            val len = a.distanceTo(b)
            var t = CELL_SAMPLE_M
            while (t < len) {
                val f = t / len
                add(LatLng(a.lat + (b.lat - a.lat) * f, a.lng + (b.lng - a.lng) * f))
                t += CELL_SAMPLE_M
            }
            add(b)
            if (out.size >= maxCells) break
        }
        return out.take(maxCells)
    }
}

/**
 * Which reports lie on the route, when to announce one, and when to ask the driver whether one
 * they just passed is still there. Pure, so the awkward cases are unit-tested.
 */
object RoadReportAlerts {
    /** A report on the route, [atM] meters along it. [zoneKm] over 0: only a stretch that long,
     *  which starts at [atM], may be announced ([app.vela.core.nav.RadarZones]). */
    data class OnRoute(val report: RoadReport, val atM: Double, val zoneKm: Int = 0)

    /** How far from the route's line a report may be and still count as on it. Tighter than a
     *  work zone's 40 m: a report on the other side of a divided road should not count. */
    const val MAX_OFF_M = 30.0

    /** A report is announced this many seconds ahead, between these distances. */
    const val LEAD_SECONDS = 30.0
    const val MIN_LEAD_M = 400.0
    const val MAX_LEAD_M = 1_500.0

    /** The driver is asked about a report once the car is this far past it, and not after this. */
    const val ASK_FROM_M = 30.0
    const val ASK_UNTIL_M = 600.0

    /** The reports of [reports] that lie on [route], in order along it. */
    fun onRoute(route: List<LatLng>, reports: List<RoadReport>): List<OnRoute> {
        if (route.size < 2 || reports.isEmpty()) return emptyList()
        val cum = RouteProjection.cumulative(route)
        val pad = 0.001
        val minLat = route.minOf { it.lat } - pad; val maxLat = route.maxOf { it.lat } + pad
        val minLng = route.minOf { it.lng } - pad; val maxLng = route.maxOf { it.lng } + pad
        return reports.mapNotNull { r ->
            if (r.at.lat !in minLat..maxLat || r.at.lng !in minLng..maxLng) return@mapNotNull null
            RouteProjection.alongMeters(route, cum, r.at, MAX_OFF_M)?.let { OnRoute(r, it) }
        }.sortedBy { it.atM }
    }

    /** How far ahead a report is announced for a car doing [speedMps]. */
    fun leadM(speedMps: Double): Double = (speedMps * LEAD_SECONDS).coerceIn(MIN_LEAD_M, MAX_LEAD_M)

    /** The index of the report to announce now, or null: the nearest one not yet announced that
     *  is inside the lead and still ahead. Nothing is announced while the car crawls or stands.
     *  [announced] holds report ids. */
    fun due(items: List<OnRoute>, traveledM: Double, speedMps: Double, announced: Set<String>): Int? {
        if (speedMps < CameraAlerts.MOVING_FLOOR_MPS) return null
        var best: Int? = null
        var bestAhead = Double.MAX_VALUE
        for ((i, o) in items.withIndex()) {
            if (o.report.id in announced) continue
            val ahead = o.atM - traveledM
            if (ahead <= 0.0 || ahead > (if (o.zoneKm > 0) CameraAlerts.leadDistanceM(speedMps) else leadM(speedMps))) continue
            if (ahead < bestAhead) { bestAhead = ahead; best = i }
        }
        return best
    }

    /** The index of the report to ask about now, or null: one the car passed between
     *  [ASK_FROM_M] and [ASK_UNTIL_M] ago, not asked yet, and not the driver's own ([own] is the
     *  driver's public key) or one announced as a zone, whose question would give its spot.
     *  [asked] holds report ids. */
    fun toAsk(items: List<OnRoute>, traveledM: Double, asked: Set<String>, own: String?): Int? {
        for ((i, o) in items.withIndex()) {
            if (o.report.id in asked || o.report.pubkey == own || o.zoneKm > 0) continue
            val past = traveledM - o.atM
            if (past in ASK_FROM_M..ASK_UNTIL_M) return i
        }
        return null
    }
}
