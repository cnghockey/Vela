package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.nav.CameraAlerts
import app.vela.core.nav.RouteOverlap
import app.vela.core.nav.RouteProjection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToLong

/** What a road event is, for the words of the alert. */
enum class RoadEventKind { PHOTO_RADAR, WORK, CLOSURE, RESTRICTION, INCIDENT }

/** A direction of travel, as a compass point. */
enum class Compass(val deg: Double) { NORTH(0.0), EAST(90.0), SOUTH(180.0), WEST(270.0) }

/** When in the week a work zone is in force. */
enum class Schedule { ALWAYS, WEEKDAYS, WEEKEND }

/**
 * One thing on a road from an agency's open data: a photo radar site, a work zone, a closure, an
 * incident or another restriction. [line] is the road it sits on (one point for a radar).
 * [directions] are the directions of travel it applies to; empty means every direction or none
 * stated. [fromMs] and [untilMs] bound when it is in force, null when the data gives no date;
 * [hours] are the minutes of each weekday it holds, null for the whole week, on [zone]'s clock; a
 * range past 1440 runs into the next day.
 * [endsOnly]: [line] is the two ends of the stretch and not the road between them. [oneWay]: the
 * line runs the way its traffic does. [roads] are the names or numbers the data gives the road, to
 * tell it from one that crosses it or runs beside it. [area] is the outline of the closed part, for
 * a city that draws it: the road named in [roads] is closed inside it.
 */
data class RoadEvent(
    val kind: RoadEventKind,
    val line: List<LatLng>,
    val directions: Set<Compass> = emptySet(),
    val fromMs: Long? = null,
    val untilMs: Long? = null,
    val schedule: Schedule = Schedule.ALWAYS,
    val hours: Map<DayOfWeek, List<IntRange>>? = null,
    val zone: ZoneId = QuebecRoadEvents.ZONE,
    val endsOnly: Boolean = false,
    val oneWay: Boolean = false,
    val roads: List<String> = emptyList(),
    val area: List<LatLng> = emptyList(),
)

/**
 * Road works, closures and photo radar sites in Quebec from the Ministère des Transports et de la
 * Mobilité durable (MTMD), published as open data under CC-BY 4.0 on Données Québec. Keyless, no
 * account. Three layers of the ministry's WFS, each a whole-province GeoJSON file: the photo radar
 * sites (160 points, about 100 KB), the work zones on the ministry's roads (about 390 lines, 900 KB)
 * and the road and bridge closures and incidents (about 20 lines, 15 KB). Whole files, not a box
 * around the route, so the ministry's server never learns where the car is.
 *
 * The data covers the ministry's own roads, which are the autoroutes and the numbered routes. A
 * city street is not in it.
 */
object QuebecRoadEvents {
    private const val WFS = "https://ws.mapserver.transports.gouv.qc.ca/swtq?service=wfs&version=2.0.0" +
        "&request=getfeature&srsname=EPSG:4326&outputformat=geojson&typename="
    const val RADARS_URL = WFS + "ms:radars_photos"
    const val WORKS_URL = WFS + "ms:chantiers_mtmdet"
    const val EVENTS_URL = WFS + "ms:evenements"

    /** Quebec's box. A route that does not enter it never asks the ministry. */
    fun inQuebec(p: LatLng): Boolean = p.lat in 44.9..62.7 && p.lng in -79.9..-57.0

    /** How long a file is reused before it is fetched again. The sites hardly ever change. */
    const val RADARS_TTL_MS = 24L * 60 * 60 * 1000
    const val WORKS_TTL_MS = 60L * 60 * 1000
    const val EVENTS_TTL_MS = 10L * 60 * 1000

    /** The ministry's clock: the dates in its files carry no zone. */
    val ZONE: ZoneId = ZoneId.of("America/Toronto")

    private val json = Json { ignoreUnknownKeys = true }
    private val WORKS_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss")

    // --- parsing -------------------------------------------------------------------------------

    /** The photo radar sites that watch speed: fixed and mobile. A pure red-light camera is left
     *  out. */
    fun parseRadars(body: String): List<RoadEvent> = features(body).mapNotNull { f ->
        val p = f.props
        val type = p.str("typeAppareil").lowercase()
        if (!type.contains("radar photo")) return@mapNotNull null
        val line = f.line.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        RoadEvent(RoadEventKind.PHOTO_RADAR, line, radarDirections(p.str("description")))
    }

    /** The work zones. A zone's `entraveType` says whether it holds on weekdays, weekends or both. */
    fun parseWorks(body: String): List<RoadEvent> = features(body).mapNotNull { f ->
        val p = f.props
        val line = f.line.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val type = p.str("entraveType").lowercase()
        val schedule = when {
            type.contains("(semaine et fin de semaine)") -> Schedule.ALWAYS
            type.contains("(fin de semaine)") -> Schedule.WEEKEND
            type.contains("(semaine)") -> Schedule.WEEKDAYS
            else -> Schedule.ALWAYS
        }
        RoadEvent(
            RoadEventKind.WORK, line, directions(p.str("direction")),
            fromMs = localMs(p.str("debut"), WORKS_TIME), untilMs = localMs(p.str("fin"), WORKS_TIME), schedule = schedule,
        )
    }

    /** The closures and incidents: a full closure is a [RoadEventKind.CLOSURE], a lane or an
     *  alternating-traffic restriction a [RoadEventKind.RESTRICTION]. Notices that are not about
     *  driving (a heavy-vehicle parking area, a ferry's service) are left out. */
    fun parseEvents(body: String): List<RoadEvent> = features(body).mapNotNull { f ->
        val p = f.props
        val line = f.line.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val what = p.str("entrave").lowercase()
        if (what.isBlank() || what.contains("stationnement") || what.startsWith("pour les mises")) return@mapNotNull null
        val kind = if (what.startsWith("fermeture") && !what.contains("voie")) RoadEventKind.CLOSURE else RoadEventKind.RESTRICTION
        RoadEvent(kind, line, directions(p.str("direction")), fromMs = localMs(p.str("enVigueurDepuis"), null))
    }

    private class Feature(val props: JsonObject, val line: List<LatLng>)

    private fun features(body: String): List<Feature> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        return root["features"]?.jsonArray.orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val geo = o["geometry"] as? JsonObject ?: return@mapNotNull null
            Feature(o["properties"] as? JsonObject ?: JsonObject(emptyMap()), coordinates(geo))
        }
    }

    /** A point, a line, or a multi-line's parts joined in order; each pair is longitude, latitude. */
    private fun coordinates(geo: JsonObject): List<LatLng> {
        fun pair(a: JsonArray): LatLng? {
            val lng = a.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return null
            val lat = a.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return null
            return LatLng(lat, lng)
        }
        val c = geo["coordinates"] as? JsonArray ?: return emptyList()
        return when (geo["type"]?.jsonPrimitive?.contentOrNull) {
            "Point" -> listOfNotNull(pair(c))
            "LineString" -> c.mapNotNull { (it as? JsonArray)?.let(::pair) }
            "MultiLineString" -> c.flatMap { part -> (part as? JsonArray).orEmpty().mapNotNull { (it as? JsonArray)?.let(::pair) } }
            else -> emptyList()
        }
    }

    private fun JsonObject.str(key: String): String = this[key]?.jsonPrimitive?.contentOrNull.orEmpty().trim()

    private fun localMs(s: String, fmt: DateTimeFormatter?): Long? = runCatching {
        val t = if (fmt != null) LocalDateTime.parse(s, fmt) else LocalDateTime.parse(s)
        t.atZone(ZONE).toInstant().toEpochMilli()
    }.getOrNull()

    private val COMPASS_WORDS = mapOf("nord" to Compass.NORTH, "sud" to Compass.SOUTH, "est" to Compass.EAST, "ouest" to Compass.WEST)

    /** The compass points in a direction field such as "Sud et nord", "OUEST" or "Ouest et est".
     *  Words that are not a compass point ("Dans une direction à la fois") add nothing. */
    internal fun directions(text: String): Set<Compass> =
        text.lowercase().split(Regex("[^\\p{L}]+")).mapNotNull { COMPASS_WORDS[it] }.toSet()

    /** The direction of a radar site, from its description: "en direction sud-est" or a bracket
     *  such as "(Est et Ouest)". A street named for a compass point ("rue Nord") is not read. */
    internal fun radarDirections(description: String): Set<Compass> {
        Regex("en direction (?:des? |du )?([\\p{L}\\-]+(?: et [\\p{L}\\-]+)?)", RegexOption.IGNORE_CASE)
            .find(description)?.let { m -> directions(m.groupValues[1]).takeIf { it.isNotEmpty() }?.let { return it } }
        for (m in Regex("\\(([^)]*)\\)").findAll(description)) {
            val words = m.groupValues[1].lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
            if (words.isNotEmpty() && words.all { it == "et" || it in COMPASS_WORDS }) return directions(m.groupValues[1])
        }
        return emptySet()
    }

    // --- in force ------------------------------------------------------------------------------

    /**
     * True when [e] is in force at [nowMs]. A date outside its range, or a weekday-only zone on a
     * weekend, says no. The weekend rule runs from Friday 17:00 to Monday 06:00, wider than a
     * weekend on purpose: a warning that comes a little early beats a closure that is missed.
     */
    fun inForce(e: RoadEvent, nowMs: Long, zone: ZoneId = e.zone): Boolean {
        if (e.fromMs != null && nowMs < e.fromMs) return false
        if (e.untilMs != null && nowMs > e.untilMs) return false
        val t = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMs), zone)
        if (e.hours != null) {
            val min = t.hour * 60 + t.minute
            // A night shift belongs to the day it starts on, and ends past minute 1440.
            val on = e.hours[t.dayOfWeek].orEmpty().any { min in it } || e.hours[t.dayOfWeek.minus(1)].orEmpty().any { min + 24 * 60 in it }
            if (!on) return false
        }
        return when (e.schedule) {
            Schedule.ALWAYS -> true
            Schedule.WEEKDAYS -> t.dayOfWeek in DayOfWeek.MONDAY..DayOfWeek.FRIDAY
            Schedule.WEEKEND -> when (t.dayOfWeek) {
                DayOfWeek.SATURDAY, DayOfWeek.SUNDAY -> true
                DayOfWeek.FRIDAY -> t.hour >= 17
                DayOfWeek.MONDAY -> t.hour < 6
                else -> false
            }
        }
    }

    // --- fetching ------------------------------------------------------------------------------

    private class Cached(val atMs: Long, val events: List<RoadEvent>)

    @Volatile private var radarsCache: Cached? = null
    @Volatile private var worksCache: Cached? = null
    @Volatile private var eventsCache: Cached? = null

    @Volatile private var client: OkHttpClient? = null
    private fun client(base: OkHttpClient): OkHttpClient =
        client ?: base.newBuilder()
            .callTimeout(30, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .build()
            .also { client = it }

    private fun download(http: OkHttpClient, url: String): String? = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build()
        client(http).newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body.string() else null }
    }.getOrNull()

    private fun refreshed(
        old: Cached?, ttlMs: Long, nowMs: Long, http: OkHttpClient, url: String, parse: (String) -> List<RoadEvent>,
    ): Cached? {
        if (old != null && nowMs - old.atMs in 0 until ttlMs) return old
        // A failed fetch keeps the file already held, however old: an old closure list beats none.
        val body = download(http, url) ?: return old
        val events = parse(body)
        return if (events.isEmpty() && old != null) old else Cached(nowMs, events)
    }

    /**
     * The events the caller wants, from files fetched at most as often as their TTLs, or null when
     * none could be had. [radars] asks for the photo radar sites; [works] for the work zones and
     * the closures. Blocking: call off the main thread.
     */
    @Synchronized
    fun load(http: OkHttpClient, radars: Boolean, works: Boolean, nowMs: Long = System.currentTimeMillis()): List<RoadEvent>? {
        val out = ArrayList<RoadEvent>()
        var any = false
        if (radars) {
            radarsCache = refreshed(radarsCache, RADARS_TTL_MS, nowMs, http, RADARS_URL) { parseRadars(it) }
            radarsCache?.let { out += it.events; any = true }
        }
        if (works) {
            worksCache = refreshed(worksCache, WORKS_TTL_MS, nowMs, http, WORKS_URL) { parseWorks(it) }
            eventsCache = refreshed(eventsCache, EVENTS_TTL_MS, nowMs, http, EVENTS_URL) { parseEvents(it) }
            worksCache?.let { out += it.events; any = true }
            eventsCache?.let { out += it.events; any = true }
        }
        return if (any) out else null
    }
}

/**
 * Which event on the route to announce, and when. Pure, so the awkward cases are unit-tested.
 *
 * [onRoute] finds the events that sit on a route ([RouteOverlap.runsAlong]) and run the driver's way.
 * [due] picks the one to
 * announce now. A photo radar site is announced with the speed camera warning's lead (about 12
 * seconds). A work zone or a closure is announced earlier, about 45 seconds, because at motorway
 * speed a lane change needs more room than a camera does. Each is announced once per route.
 */
object RoadEventAlerts {
    /** An event on the route: [atM] meters along it where it starts, [lengthM] long. [road] is the
     *  route's own name for the road there, and [event] what the agency says. */
    data class OnRoute(val kind: RoadEventKind, val atM: Double, val lengthM: Double, val road: String? = null, val event: RoadEvent? = null)

    /** Events of one kind closer than this along the route are one announcement: the ministry cuts
     *  a long work zone into several lines. */
    const val MERGE_M = 300.0

    /** How far off the driver's heading an event's direction may be and still apply. */
    const val DIRECTION_TOLERANCE_DEG = 100.0

    /** The same for an event that is only a point or two ends, which no line keeps apart from a
     *  road that crosses there: under a right angle. */
    const val POINT_TOLERANCE_DEG = 75.0

    /** How far outside a closed area's outline the route's line may run and still be on that road:
     *  the outlines are as narrow as the street, and two maps draw it some meters apart. */
    const val AREA_PAD_M = 12.0

    /** A route is in a closed area when it runs along the closed road for this long. */
    const val AREA_MIN_M = 25.0
    private const val AREA_STEP_M = 5.0

    /** A work zone or a closure is announced this many seconds ahead, between these distances. */
    const val ROAD_LEAD_SECONDS = 45.0
    const val ROAD_MIN_LEAD_M = 500.0
    const val ROAD_MAX_LEAD_M = 2_500.0

    /** The in-force events of [events] that lie on [route] and apply to the way the route runs, in
     *  order along it. [roadAt] tells the name and the number of the road the route is on at a
     *  distance along it, for the events that name theirs. */
    fun onRoute(route: List<LatLng>, events: List<RoadEvent>, nowMs: Long, roadAt: (Double) -> Pair<String?, String?> = { null to null }): List<OnRoute> =
        merge(find(route, events, nowMs, roadAt).sortedBy { it.atM })

    /** The closures of [onRoute], each one alone: two closed streets 200 m apart are two, with an
     *  open road between them. */
    fun closures(route: List<LatLng>, events: List<RoadEvent>, nowMs: Long, roadAt: (Double) -> Pair<String?, String?>): List<OnRoute> =
        find(route, events.filter { it.kind == RoadEventKind.CLOSURE }, nowMs, roadAt).sortedBy { it.atM }

    private fun find(route: List<LatLng>, events: List<RoadEvent>, nowMs: Long, roadAt: (Double) -> Pair<String?, String?>): List<OnRoute> {
        if (route.size < 2) return emptyList()
        val routeCum = RouteProjection.cumulative(route)
        val pad = 0.001
        val minLat = route.minOf { it.lat } - pad; val maxLat = route.maxOf { it.lat } + pad
        val minLng = route.minOf { it.lng } - pad; val maxLng = route.maxOf { it.lng } + pad
        val found = ArrayList<OnRoute>()
        for (e in events) {
            if (e.line.isEmpty() || !QuebecRoadEvents.inForce(e, nowMs)) continue
            val place = e.area.ifEmpty { e.line }
            if (place.none { it.lat in minLat..maxLat && it.lng in minLng..maxLng } && !crossesBox(place, minLat, maxLat, minLng, maxLng)) continue
            val (part, cum) = stretch(route, routeCum, place) ?: continue
            if (e.area.isNotEmpty()) { found += inArea(part, cum, e, roadAt); continue }
            val (at, end) = (if (e.endsOnly) bothEnds(part, cum, e.line) else RouteOverlap.runsAlong(part, cum, e.line)) ?: continue
            val travel = RouteProjection.bearingAt(part, cum, at)
            val point = e.kind != RoadEventKind.PHOTO_RADAR && (e.endsOnly || e.line.size == 1)
            val tolerance = if (point) POINT_TOLERANCE_DEG else DIRECTION_TOLERANCE_DEG
            if (e.directions.isNotEmpty() && e.directions.none { angleBetween(travel, it.deg) <= tolerance }) continue
            if (e.oneWay && lineRunsBack(part, cum, e.line)) continue
            if (e.roads.isNotEmpty()) {
                // The road at its middle: at its start the route may only be turning onto it.
                val (name, ref) = roadAt((at + end) / 2)
                // When the route's road has no name, a line or a direction is enough to go by, but
                // not for a closure: a wrong one is worse than none.
                val unknown = e.kind != RoadEventKind.CLOSURE && (e.directions.isNotEmpty() || e.line.size > 1)
                if (!(RoadNames.same(e.roads, name, ref) ?: unknown)) continue
            }
            found += OnRoute(e.kind, at, end - at, roadAt((at + end) / 2).let { (name, ref) -> name ?: ref }, e)
        }
        return found
    }

    /** Where [part] of a route runs along the road [e] names, inside its area. A street that crosses
     *  the area has another name, and a road whose name is not known does not count. */
    private fun inArea(part: List<LatLng>, cum: DoubleArray, e: RoadEvent, roadAt: (Double) -> Pair<String?, String?>): List<OnRoute> {
        val out = ArrayList<OnRoute>()
        var from = -1.0; var to = -1.0
        fun close() {
            if (from >= 0.0 && to - from >= AREA_MIN_M) out += OnRoute(e.kind, from, to - from, roadAt((from + to) / 2).let { (name, ref) -> name ?: ref }, e)
            from = -1.0
        }
        var m = cum.first()
        while (m <= cum.last()) {
            val on = near(e.area, RouteProjection.pointAt(part, cum, m)) && roadAt(m).let { (name, ref) -> RoadNames.same(e.roads, name, ref) == true }
            if (on) { if (from < 0.0) from = m; to = m } else close()
            m += AREA_STEP_M
        }
        close()
        return out
    }

    /** True when [p] is inside the outline [ring], or within [AREA_PAD_M] of it. */
    internal fun near(ring: List<LatLng>, p: LatLng): Boolean {
        val kx = 111_320.0 * kotlin.math.cos(Math.toRadians(p.lat)); val ky = 110_540.0
        var inside = false
        for (i in ring.indices) {
            val a = ring[i]; val b = ring[(i + 1) % ring.size]
            val ax = (a.lng - p.lng) * kx; val ay = (a.lat - p.lat) * ky
            val bx = (b.lng - p.lng) * kx; val by = (b.lat - p.lat) * ky
            if ((ay > 0) != (by > 0) && ax + (bx - ax) * (-ay) / (by - ay) > 0) inside = !inside
            val len2 = (bx - ax) * (bx - ax) + (by - ay) * (by - ay)
            val t = if (len2 == 0.0) 0.0 else (-(ax * (bx - ax) + ay * (by - ay)) / len2).coerceIn(0.0, 1.0)
            if (kotlin.math.hypot(ax + (bx - ax) * t, ay + (by - ay) * t) <= AREA_PAD_M) return true
        }
        return inside
    }

    /** The part of [route] around [line], with its meters, or null when the route does not come
     *  near it. A long route has thousands of points and a file thousands of events. */
    private fun stretch(route: List<LatLng>, cum: DoubleArray, line: List<LatLng>): Pair<List<LatLng>, DoubleArray>? {
        val pad = 0.001
        val minLat = line.minOf { it.lat } - pad; val maxLat = line.maxOf { it.lat } + pad
        val minLng = line.minOf { it.lng } - pad; val maxLng = line.maxOf { it.lng } + pad
        var first = -1; var last = -1
        for (i in 0 until route.size - 1) {
            val a = route[i]; val b = route[i + 1]
            if (maxOf(a.lat, b.lat) < minLat || minOf(a.lat, b.lat) > maxLat || maxOf(a.lng, b.lng) < minLng || minOf(a.lng, b.lng) > maxLng) continue
            if (first < 0) first = i
            last = i
        }
        return if (first < 0) null else route.subList(first, last + 2) to cum.copyOfRange(first, last + 2)
    }

    /** The stretch between the ends in [line], when every one of them is on [route]. */
    private fun bothEnds(route: List<LatLng>, cum: DoubleArray, line: List<LatLng>): Pair<Double, Double>? {
        val at = line.map { RouteProjection.alongMeters(route, cum, it, RouteOverlap.MAX_OFF_M) ?: return null }
        return at.min() to at.max()
    }

    /** True when [line] runs against the way [route] goes: its first point comes later along it. */
    private fun lineRunsBack(route: List<LatLng>, cum: DoubleArray, line: List<LatLng>): Boolean {
        val on = RouteOverlap.densify(line).mapNotNull { RouteProjection.alongMeters(route, cum, it, RouteOverlap.MAX_OFF_M) }
        return on.size > 1 && on.last() < on.first()
    }

    private fun merge(sorted: List<OnRoute>): List<OnRoute> {
        val out = ArrayList<OnRoute>()
        for (o in sorted) {
            val prev = out.lastOrNull { it.kind == o.kind }
            if (prev != null && o.atM <= prev.atM + prev.lengthM + MERGE_M) {
                out[out.lastIndexOf(prev)] = prev.copy(lengthM = maxOf(prev.lengthM, o.atM + o.lengthM - prev.atM))
            } else out += o
        }
        return out
    }

    private fun crossesBox(line: List<LatLng>, minLat: Double, maxLat: Double, minLng: Double, maxLng: Double): Boolean {
        if (line.size < 2) return false
        return line.minOf { it.lat } <= maxLat && line.maxOf { it.lat } >= minLat &&
            line.minOf { it.lng } <= maxLng && line.maxOf { it.lng } >= minLng
    }

    private fun angleBetween(a: Double, b: Double): Double {
        val d = abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }

    /** How far ahead an event of [kind] is announced for a car doing [speedMps]. */
    fun leadM(kind: RoadEventKind, speedMps: Double): Double =
        if (kind == RoadEventKind.PHOTO_RADAR) CameraAlerts.leadDistanceM(speedMps)
        else (speedMps * ROAD_LEAD_SECONDS).coerceIn(ROAD_MIN_LEAD_M, ROAD_MAX_LEAD_M)

    /**
     * The index of the event to announce now, or null: the nearest one not yet announced that is
     * inside its lead and still ahead. Nothing is announced while the car is crawling or stopped.
     * [announced] holds keys from [key].
     */
    fun due(items: List<OnRoute>, traveledM: Double, speedMps: Double, announced: Set<String>): Int? {
        if (speedMps < CameraAlerts.MOVING_FLOOR_MPS) return null
        var best: Int? = null
        var bestAhead = Double.MAX_VALUE
        for ((i, o) in items.withIndex()) {
            if (key(o) in announced) continue
            val ahead = o.atM - traveledM
            if (ahead <= 0.0 || ahead > leadM(o.kind, speedMps)) continue
            if (ahead < bestAhead) { bestAhead = ahead; best = i }
        }
        return best
    }

    /** An event's place on the line names it: the list is rebuilt at every refresh. */
    fun key(o: OnRoute): String = "${o.kind.name}:${(o.atM / 10.0).roundToLong() * 10}"
}
