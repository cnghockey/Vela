package app.vela.core.data

import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Readers for the road works and closures that road agencies and cities outside the Quebec ministry
 * publish with no key. One function per format, each from a whole file to [RoadEvent]s; a record
 * that does not say where it is, or that says every lane is open, is left out. [RoadEventSources]
 * holds the addresses.
 */
object RoadEventFeeds {
    private val json = Json { ignoreUnknownKeys = true }

    // --- small helpers -------------------------------------------------------------------------

    /** The file as an object. New Jersey's work zone file is JSON inside a JSON string; so may others be. */
    private fun root(body: String): JsonObject? {
        val e = runCatching { json.parseToJsonElement(body.removePrefix("\uFEFF")) }.getOrNull()
        if (e is JsonPrimitive && e.isString) return runCatching { json.parseToJsonElement(e.content) as? JsonObject }.getOrNull()
        return e as? JsonObject
    }

    private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
    private fun JsonObject.list(k: String): List<JsonElement> = (this[k] as? JsonArray).orEmpty()
    private fun JsonObject.str(k: String): String = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()

    private fun point(lat: Double?, lng: Double?): LatLng? =
        if (lat == null || lng == null || (lat == 0.0 && lng == 0.0) || lat !in -90.0..90.0 || lng !in -180.0..180.0) null else LatLng(lat, lng)

    private fun pair(e: JsonElement?): LatLng? {
        val a = e as? JsonArray ?: return null
        return point((a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull, (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull)
    }

    /** A GeoJSON geometry's points in order, and whether they are only the ends of the road between. */
    private fun geometry(g: JsonObject?): Pair<List<LatLng>, Boolean> {
        val c = g?.get("coordinates") as? JsonArray ?: return emptyList<LatLng>() to false
        return when (g.str("type")) {
            "Point" -> listOfNotNull(pair(c)) to false
            "MultiPoint" -> c.mapNotNull(::pair) to true
            "LineString" -> c.mapNotNull(::pair) to false
            "MultiLineString" -> c.flatMap { part -> (part as? JsonArray).orEmpty().mapNotNull(::pair) } to false
            else -> emptyList<LatLng>() to false
        }
    }

    /** An ISO date with an offset, in ms, or null. */
    private fun iso(s: String): Long? = runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()

    private fun local(s: String, zone: ZoneId, fmt: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME): Long? =
        runCatching { LocalDateTime.parse(s, fmt).atZone(zone).toInstant().toEpochMilli() }.getOrNull()

    /** "northbound", "North", "N", "BOTH": the compass point named, or none. */
    internal fun direction(s: String): Set<Compass> = when (s.trim().lowercase()) {
        "northbound", "north", "n" -> setOf(Compass.NORTH)
        "southbound", "south", "s" -> setOf(Compass.SOUTH)
        "eastbound", "east", "e" -> setOf(Compass.EAST)
        "westbound", "west", "w" -> setOf(Compass.WEST)
        else -> emptySet()
    }

    /** "09:00-16:00, 18:00-20:00" as minutes of the day. "23:00-05:00" ends the next day, past
     *  minute 1440. */
    internal fun hours(s: String): List<IntRange> = Regex("(\\d{1,2}):(\\d{2})\\s*-\\s*(\\d{1,2}):(\\d{2})").findAll(s).map { m ->
        val (h1, m1, h2, m2) = m.destructured
        val from = h1.toInt() * 60 + m1.toInt(); val to = h2.toInt() * 60 + m2.toInt()
        from..(if (to > from) to else to + 24 * 60)
    }.toList()

    private val RAMP = Regex("\\bramps?\\b", RegexOption.IGNORE_CASE)
    private val INTERSTATE = Regex("^IS?[ -]?\\d")
    private val RAMP_LANES = setOf("entrance-ramp", "exit-ramp", "entrance-lane", "exit-lane")
    private val BESIDE_THE_ROAD = setOf("shoulder", "sidewalk", "median", "bike-lane", "parking")

    // --- WZDx (United States, Quebec City) -------------------------------------------------------

    /**
     * The Work Zone Data Exchange, the format US road agencies share, versions 3.1 to 4.2. A zone
     * with every lane open is left out: nothing on the road changes for the driver. So is a detour,
     * whose line is the way round and not the work, and what is only on a ramp. "Every lane closed"
     * is used for ramps, for bridges over the road and for the street beside it, so a closure needs
     * a road name, and one on an Interstate is told as road work: routes avoid one that is shut.
     */
    fun parseWzdx(body: String): List<RoadEvent> = root(body)?.list("features").orEmpty().mapNotNull { el ->
        val f = el as? JsonObject ?: return@mapNotNull null
        val p = f.obj("properties") ?: return@mapNotNull null
        val core = p.obj("core_details") ?: p // version 3 has these fields on the record itself
        if (core.str("event_type") != "work-zone") return@mapNotNull null
        if (p.str("event_status") in setOf("completed", "cancelled")) return@mapNotNull null
        val lanes = p.list("lanes").mapNotNull { it as? JsonObject }.filter { it.str("type") !in BESIDE_THE_ROAD }
        if (lanes.isNotEmpty() && lanes.all { it.str("type") in RAMP_LANES }) return@mapNotNull null
        val names = core.list("road_names").mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null } }
        if (names.isNotEmpty() && names.all { RAMP.containsMatchIn(it) }) return@mapNotNull null
        // Missouri adds the bare number to a highway's names and to those of the street beside it.
        val roads = names.filter { n -> n.any { it.isLetter() } }.ifEmpty { names }
        val about = core.str("description")
        val kind = when (p.str("vehicle_impact")) {
            "all-lanes-open" -> return@mapNotNull null
            "all-lanes-closed" -> when {
                roads.isEmpty() || RAMP.containsMatchIn(about) -> return@mapNotNull null
                roads.any { INTERSTATE.containsMatchIn(it) } -> RoadEventKind.WORK
                else -> RoadEventKind.CLOSURE
            }
            else -> if (about.startsWith("ramp", ignoreCase = true)) return@mapNotNull null else RoadEventKind.WORK
        }
        val (line, ends) = geometry(f.obj("geometry"))
        if (line.isEmpty()) return@mapNotNull null
        RoadEvent(kind, line, direction(core.str("direction")), iso(p.str("start_date")), iso(p.str("end_date")), endsOnly = ends, roads = roads)
    }

    // --- Open511 (British Columbia) ------------------------------------------------------------

    /** DriveBC's events: works and incidents, and any other record that closes the road. Its road
     *  condition reports (compact snow, fog patches) are left out. */
    fun parseOpen511(body: String): List<RoadEvent> = root(body)?.list("events").orEmpty().mapNotNull { el ->
        val e = el as? JsonObject ?: return@mapNotNull null
        if (e.str("status") != "ACTIVE") return@mapNotNull null
        val roads = e.list("roads").mapNotNull { it as? JsonObject }
        val kind = when {
            roads.any { it.str("state") == "CLOSED" } -> RoadEventKind.CLOSURE
            e.str("event_type") == "CONSTRUCTION" -> RoadEventKind.WORK
            e.str("event_type") == "INCIDENT" -> RoadEventKind.INCIDENT
            else -> return@mapNotNull null
        }
        val (line, _) = geometry(e.obj("geography"))
        if (line.isEmpty()) return@mapNotNull null
        // "2026-06-25T00:46/": UTC with no letter, open when nothing follows the slash.
        val spans = e.obj("schedule")?.list("intervals").orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val utc = ZoneId.of("UTC")
        RoadEvent(
            kind, line, roads.firstOrNull()?.let { direction(it.str("direction")) }.orEmpty(),
            fromMs = spans.firstOrNull()?.substringBefore('/')?.let { local(it, utc) },
            untilMs = spans.lastOrNull()?.substringAfter('/', "")?.let { local(it, utc) },
            // "Other Roads" files a side road, whose own name is where the event starts.
            roads = roads.take(1).map { r -> r.str("name").takeIf { it != "Other Roads" } ?: r.str("from") }.filter { it.isNotEmpty() },
        )
    }

    // --- New York State Thruway ----------------------------------------------------------------

    private val EASTERN = ZoneId.of("America/New_York")
    private val THRUWAY_TIME = DateTimeFormatter.ofPattern("M/d/yyyy h:mm a", Locale.US)

    /** The Thruway Authority's event file: one point per event, with its route and direction. What
     *  is only on a ramp is left out. */
    fun parseThruway(body: String): List<RoadEvent> = Regex("<event\\b([^>]*)>").findAll(body).mapNotNull { m ->
        val a = Regex("(\\w+)=\"([^\"]*)\"").findAll(m.groupValues[1]).associate { it.groupValues[1] to it.groupValues[2] }
        if (RAMP.containsMatchIn(a["eventdesc"].orEmpty())) return@mapNotNull null
        val at = point(a["latitude"]?.toDoubleOrNull(), a["longitude"]?.toDoubleOrNull()) ?: return@mapNotNull null
        RoadEvent(
            if (a["category"] == "roadwork") RoadEventKind.WORK else RoadEventKind.INCIDENT, listOf(at), direction(a["direction"].orEmpty()),
            untilMs = local(a["expirationdatetime"].orEmpty(), EASTERN, THRUWAY_TIME), roads = listOfNotNull(a["route"]?.substringBefore(" - ")),
        )
    }.toList()

    // --- Toronto -------------------------------------------------------------------------------

    private val TORONTO = ZoneId.of("America/Toronto")

    /** The city's road restrictions. Works of low impact (a crew beside the road) and what is on a
     *  ramp are left out. A record names the hours it holds on each day. */
    fun parseToronto(body: String): List<RoadEvent> = root(body)?.list("Closure").orEmpty().mapNotNull { el ->
        val e = el as? JsonObject ?: return@mapNotNull null
        if (e.str("expired") == "1" || RAMP.containsMatchIn(e.str("roadClass"))) return@mapNotNull null
        val kind = when (e.str("type")) {
            "ROAD_CLOSED" -> RoadEventKind.CLOSURE
            "HAZARD" -> RoadEventKind.INCIDENT
            "CONSTRUCTION" -> if (e.str("maxImpact") == "Low") return@mapNotNull null else RoadEventKind.WORK
            else -> return@mapNotNull null
        }
        val line = Regex("\\[(-?[\\d.]+),(-?[\\d.]+)\\]").findAll(e.str("geoPolyline"))
            .mapNotNull { point(it.groupValues[2].toDoubleOrNull(), it.groupValues[1].toDoubleOrNull()) }.toList()
        if (line.isEmpty()) return@mapNotNull null
        val everyDay = hours(e.str("scheduleEveryday"))
        val week = DayOfWeek.entries.associateWith { d ->
            everyDay + hours(e.str("schedule" + d.name.lowercase().replaceFirstChar { it.uppercase() }))
        }.filterValues { it.isNotEmpty() }
        RoadEvent(
            kind, line, fromMs = e.str("startTime").toLongOrNull(), untilMs = e.str("endTime").toLongOrNull(),
            hours = week.ifEmpty { null }, zone = TORONTO, roads = listOf(e.str("road")).filter { it.isNotEmpty() },
        )
    }

    // --- Ontario -------------------------------------------------------------------------------

    private val ONTARIO_HOURS = Regex("(all days|every ?day|[a-z]{3,9}(?:\\s*[-,&]\\s*[a-z]{3,9})*)\\s*:\\s*(\\d{1,2}:\\d{2}\\s*-\\s*\\d{1,2}:\\d{2})", RegexOption.IGNORE_CASE)

    private fun day(s: String): DayOfWeek? = s.trim().lowercase().takeIf { it.length >= 3 }?.let { d ->
        DayOfWeek.entries.firstOrNull { it.name.lowercase().startsWith(d) || (d == "thurs" && it == DayOfWeek.THURSDAY) || (d == "tues" && it == DayOfWeek.TUESDAY) }
    }

    /** "Sun-Thurs: 21:00-06:00, Some lanes may be open. Fri: 21:00-08:00" by weekday, null when the
     *  text gives no hours. */
    internal fun weekHours(text: String): Map<DayOfWeek, List<IntRange>>? {
        val out = HashMap<DayOfWeek, List<IntRange>>()
        for (m in ONTARIO_HOURS.findAll(text)) {
            val (days, at) = m.destructured
            val named = if (days.startsWith("all", true) || days.startsWith("every", true)) DayOfWeek.entries else days.split(',', '&').flatMap { part ->
                val ends = part.split('-').mapNotNull(::day)
                if (ends.size < 2) ends else generateSequence(ends[0]) { d -> d.plus(1).takeIf { d != ends[1] } }.toList()
            }
            for (d in named) out[d] = out[d].orEmpty() + hours(at)
        }
        return out.ifEmpty { null }
    }

    /** The hours of a work whose text starts with "Nightly" or "Daily": from the hour its first
     *  shift starts to the hour its last one ends, on every day between. Null for any other. */
    internal fun shiftHours(text: String, fromMs: Long?, untilMs: Long?): Map<DayOfWeek, List<IntRange>>? {
        if (fromMs == null || untilMs == null) return null
        fun minute(ms: Long) = Instant.ofEpochMilli(ms).atZone(TORONTO).let { it.hour * 60 + it.minute }
        val from = minute(fromMs); val until = minute(untilMs)
        val shift = when {
            // Some are entered with a morning start. Night work it still is: 19:00 is the earliest seen.
            text.startsWith("Nightly", true) -> (if (from in 6 * 60 until 19 * 60) 19 * 60 else from).let { it..(if (until > it) until else until + 24 * 60) }
            // "Daily" from 23:00 to 23:59 is not a day's shift: such a one counts at any hour.
            text.startsWith("Daily", true) && until - from >= 2 * 60 -> from..until
            else -> return null
        }
        return DayOfWeek.entries.associateWith { listOf(shift) }
    }

    /** The QEW's signs name a city and not a compass point, and it bends round Lake Ontario: toward
     *  Toronto it runs north from Fort Erie, west from St. Catharines, and north again from Hamilton. */
    private fun ontarioDirection(s: String, at: LatLng): Set<Compass> {
        val north = at.lat > 43.26 || at.lng > -79.16
        return when (s.lowercase()) {
            "toronto bound" -> setOf(if (north) Compass.NORTH else Compass.WEST)
            "fort erie bound" -> setOf(if (north) Compass.SOUTH else Compass.EAST)
            else -> direction(s)
        }
    }

    private val PART_OF_THE_ROAD = Regex("\\b(express|collectors?)\\b", RegexOption.IGNORE_CASE)
    private val UPKEEP = Regex("\\b(maintenance|construction)\\b", RegexOption.IGNORE_CASE)
    private val HIGHWAY = Regex("^HWY \\d+[A-Z]?\\b")

    /**
     * 511 Ontario's events: the province's highways, with their works, closures and incidents. A
     * place is a line, two ends or one point. What is on a ramp, a shoulder or the transfer between
     * the express and the collector lanes is left out, and a closure of only one of those two is
     * told as road work: the other is open. The body is the shared copy, which says when it was read:
     * an incident with no end counts for an hour after that, so an old copy tells of none.
     */
    fun parseOntario(body: String): List<RoadEvent> {
        val copy = root(body) ?: return emptyList()
        val readMs = (copy["fetched"] as? JsonPrimitive)?.doubleOrNull?.let { (it * 1000).toLong() }
        return copy.list("events").mapNotNull { el ->
            val e = el as? JsonObject ?: return@mapNotNull null
            fun num(k: String) = (e[k] as? JsonPrimitive)?.doubleOrNull
            val lanes = e.str("LanesAffected").lowercase()
            val text = e.str("Description")
            if (RAMP.containsMatchIn(text) || " transfer at " in text.lowercase() || ("shoulder" in lanes && "lane" !in lanes)) return@mapNotNull null
            val full = (e["IsFullClosure"] as? JsonPrimitive)?.booleanOrNull == true || "all lanes closed" in text.lowercase()
            val kind = when (e.str("EventType")) {
                "roadwork" -> RoadEventKind.WORK
                "closures" -> RoadEventKind.RESTRICTION
                "accidentsAndIncidents" -> if (UPKEEP.containsMatchIn(text)) RoadEventKind.WORK else RoadEventKind.INCIDENT
                else -> return@mapNotNull null
            }.let { if (full && !PART_OF_THE_ROAD.containsMatchIn(text)) RoadEventKind.CLOSURE else it }
            val drawn = e.str("EncodedPolyline").takeIf { it.isNotEmpty() }
                ?.let { runCatching { app.vela.core.data.google.PolylineCodec.decode(it) }.getOrNull() }.orEmpty()
            val ends = listOfNotNull(point(num("Latitude"), num("Longitude")), point(num("LatitudeSecondary"), num("LongitudeSecondary")))
            val line = if (drawn.size > 1) drawn else ends
            if (line.isEmpty()) return@mapNotNull null
            val from = num("StartDate")?.let { (it * 1000).toLong() }
            val until = num("PlannedEndDate")?.let { (it * 1000).toLong() }
                ?: readMs?.plus(60 * 60_000L)?.takeIf { e.str("EventType") == "accidentsAndIncidents" }
            // "HWY 403 HAMILTON" is the 403: the city tells it from another stretch of it.
            val road = e.str("RoadwayName").let { HIGHWAY.find(it)?.value ?: it }
            RoadEvent(
                kind, line, ontarioDirection(e.str("DirectionOfTravel"), line[0]), from, until,
                hours = weekHours(e.str("Comment")) ?: shiftHours(text, from, until), zone = TORONTO,
                endsOnly = drawn.size < 2 && line.size > 1, roads = listOf(road).filter { it.isNotEmpty() },
            )
        }
    }

    // --- Ottawa --------------------------------------------------------------------------------

    /** The city's traffic events: a point and the name of the street, so an event counts only on a
     *  route that drives that street. */
    fun parseOttawa(body: String): List<RoadEvent> = root(body)?.list("events").orEmpty().mapNotNull { el ->
        val e = el as? JsonObject ?: return@mapNotNull null
        val lanes = e.str("lanes").lowercase()
        if (e.str("status") != "ACTIVE" || e.str("mainStreet").isEmpty() || lanes.isEmpty() || lanes.startsWith("bus lane")) return@mapNotNull null
        if (RAMP.containsMatchIn(e.str("mainStreet"))) return@mapNotNull null
        val at = pair(runCatching { json.parseToJsonElement(e.obj("geodata")?.str("coordinates").orEmpty()) }.getOrNull()) ?: return@mapNotNull null
        val spans = e.list("schedule").mapNotNull { it as? JsonObject }
        RoadEvent(
            if (lanes == "closed") RoadEventKind.CLOSURE else RoadEventKind.WORK, listOf(at),
            fromMs = spans.mapNotNull { local(it.str("startDateTime"), TORONTO) }.minOrNull(),
            untilMs = spans.mapNotNull { local(it.str("endDateTime"), TORONTO) }.maxOrNull(),
            roads = listOf(e.str("mainStreet")),
        )
    }

    // --- Montreal ------------------------------------------------------------------------------

    /**
     * The city's street work permits ([works], with the place, the dates and the hours) joined with
     * what each does to a street ([impacts]). Only a closed street and a taken traffic lane are kept,
     * not a sidewalk or a parking lane. The place is one point per permit, so an event counts only
     * on a route that drives the street the impact names.
     */
    fun parseMontreal(works: String, impacts: String, zones: String = ""): List<RoadEvent> {
        val permits = csv(works).associateBy { it["id"].orEmpty() }
        val outlines = outlines(zones)
        return csv(impacts).mapNotNull { r ->
            val what = r["streetimpacttype"].orEmpty().lowercase()
            val kind = when {
                what.startsWith("rue barr") -> RoadEventKind.CLOSURE
                "voie de circulation" in what -> RoadEventKind.WORK
                else -> return@mapNotNull null
            }
            val p = permits[r["id_request"]] ?: return@mapNotNull null
            val at = point(p["latitude"]?.toDoubleOrNull(), p["longitude"]?.toDoubleOrNull()) ?: return@mapNotNull null
            val street = r["shortname"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val week = DayOfWeek.entries.mapNotNull { d ->
                val k = "duration_days_" + d.name.lowercase().take(3)
                when {
                    p["${k}_active"] != "t" -> null
                    p["${k}_all_day_round"] == "t" -> d to listOf(0..24 * 60)
                    else -> d to hours("${p["${k}_start_time"]}-${p["${k}_end_time"]}").ifEmpty { listOf(0..24 * 60) }
                }
            }.toMap()
            RoadEvent(
                kind, listOf(at), fromMs = iso(p["duration_start_date"].orEmpty()), untilMs = iso(p["duration_end_date"].orEmpty()),
                roads = listOf(street), hours = week.ifEmpty { null }, zone = TORONTO,
                // Lane works stay a point: only a closure is worth a way around.
                area = if (kind == RoadEventKind.CLOSURE) outlines[r["id_request"]].orEmpty() else emptyList(),
            )
        }
    }

    /** The outer line of each permit's zone, by the permit's id. */
    private fun outlines(zones: String): Map<String, List<LatLng>> = root(zones)?.list("features").orEmpty().mapNotNull { el ->
        val f = el as? JsonObject ?: return@mapNotNull null
        val g = f.obj("geometry")?.takeIf { it.str("type") == "Polygon" } ?: return@mapNotNull null
        val ring = (g.list("coordinates").firstOrNull() as? JsonArray).orEmpty().mapNotNull(::pair)
        val id = f.obj("properties")?.str("id").orEmpty()
        if (id.isEmpty() || ring.size < 4) null else id to ring
    }.toMap()

    /** A CSV file with a header line, quoted fields and doubled quotes, as one map per row. */
    internal fun csv(body: String): List<Map<String, String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>(); val cell = StringBuilder(); var quoted = false
        val s = body.removePrefix("\uFEFF")
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                quoted && c == '"' && s.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
                c == '"' -> quoted = !quoted
                !quoted && c == ',' -> { row.add(cell.toString()); cell.clear() }
                !quoted && c == '\n' -> { row.add(cell.toString()); cell.clear(); rows.add(row); row = ArrayList() }
                !quoted && c == '\r' -> {}
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString()); rows.add(row) }
        val head = rows.firstOrNull() ?: return emptyList()
        return rows.drop(1).filter { it.size == head.size }.map { r -> head.indices.associate { head[it] to r[it] } }
    }

    // --- Germany -------------------------------------------------------------------------------

    private val BERLIN = ZoneId.of("Europe/Berlin")
    private val GERMAN_END = Regex("Ende: (\\d{2})\\.(\\d{2})\\.(\\d{2}) um (\\d{2}):(\\d{2}) Uhr")

    /**
     * The works or closures of one Autobahn. Each line runs the way the traffic it is for does
     * (checked on the A1 and the A9 against the "Berlin -> Nürnberg" of each record), so the other
     * carriageway's works are told apart by it. A closed entry or exit is left out.
     */
    fun parseAutobahn(body: String): List<RoadEvent> {
        val o = root(body) ?: return emptyList()
        return (o.list("roadworks") + o.list("closure")).mapNotNull { el ->
            val e = el as? JsonObject ?: return@mapNotNull null
            if ((e["future"] as? JsonPrimitive)?.booleanOrNull == true || "ENTRY_EXIT" in e.str("display_type")) return@mapNotNull null
            // A LineString that some records carry as text, with single quotes.
            val g = e["geometry"]
            val geo = g as? JsonObject ?: runCatching {
                json.parseToJsonElement((g as JsonPrimitive).content.replace('\'', '"')) as? JsonObject
            }.getOrNull()
            val line = geometry(geo).first.ifEmpty {
                listOfNotNull(e.obj("coordinate")?.let { point(it.str("lat").toDoubleOrNull(), it.str("long").toDoubleOrNull()) })
            }
            if (line.isEmpty()) return@mapNotNull null
            val until = e.list("description").firstNotNullOfOrNull { d ->
                GERMAN_END.find((d as? JsonPrimitive)?.contentOrNull.orEmpty())?.destructured?.let { (day, mo, y, h, mi) ->
                    runCatching {
                        LocalDate.of(2000 + y.toInt(), mo.toInt(), day.toInt()).atTime(h.toInt() % 24, mi.toInt()).atZone(BERLIN).toInstant().toEpochMilli()
                    }.getOrNull()
                }
            }
            val closed = e.str("isBlocked") == "true" || e.str("display_type").startsWith("CLOSURE")
            RoadEvent(
                if (closed) RoadEventKind.CLOSURE else RoadEventKind.WORK, line,
                fromMs = iso(e.str("startTimestamp")), untilMs = until, oneWay = line.size > 1,
            )
        }
    }

    // --- France --------------------------------------------------------------------------------

    private val FR_RECORD = Regex("<(?:\\w+:)?situationRecord [^>]*xsi:type=\"(?:\\w+:)?(\\w+)\".*?</(?:\\w+:)?situationRecord>", RegexOption.DOT_MATCHES_ALL)
    private val FR_LANES = setOf("laneClosures", "singleAlternateLineTraffic", "narrowLanes", "contraflow", "carriagewayClosures")
    private val FR_INCIDENTS = setOf("Accident", "VehicleObstruction", "GeneralObstruction", "EnvironmentalObstruction", "InfrastructureDamageObstruction")

    /** The events the French state's road offices publish (DATEX II) for the national roads they
     *  run. A record gives a point or the two ends of a stretch, and the road's number. */
    fun parseDatexFrance(body: String): List<RoadEvent> = FR_RECORD.findAll(body).mapNotNull { m ->
        val x = m.value
        fun tag(name: String, from: String = x): String? = Regex("<(?:\\w+:)?$name(?: [^>]*)?>([^<]*)<").find(from)?.groupValues?.get(1)?.trim()
        if (tag("validityStatus") == "suspended") return@mapNotNull null
        val lanes = tag("roadOrCarriagewayOrLaneManagementType")
        val kind = when (m.groupValues[1]) {
            "MaintenanceWorks", "ConstructionWorks" -> RoadEventKind.WORK
            "RoadOrCarriagewayOrLaneManagement" -> when (lanes) {
                "roadClosed", "closedPermanentlyForTheWinter" -> RoadEventKind.CLOSURE
                in FR_LANES -> RoadEventKind.WORK
                else -> return@mapNotNull null
            }
            in FR_INCIDENTS -> RoadEventKind.INCIDENT
            else -> return@mapNotNull null
        }
        fun at(s: String?): LatLng? = s?.let { point(tag("latitude", it)?.toDoubleOrNull(), tag("longitude", it)?.toDoubleOrNull()) }
        fun part(name: String): String? = Regex("<(?:\\w+:)?$name [^>]*xsi:type=\"(?:\\w+:)?Tpeg.*?</(?:\\w+:)?$name>", RegexOption.DOT_MATCHES_ALL).find(x)?.value
        val line = listOfNotNull(at(part("from")), at(part("to"))).ifEmpty { listOfNotNull(at(x)) }
        if (line.isEmpty()) return@mapNotNull null
        RoadEvent(
            kind, line, direction(tag("tpegDirection").orEmpty()),
            fromMs = iso(tag("overallStartTime").orEmpty()), untilMs = iso(tag("overallEndTime").orEmpty()),
            endsOnly = line.size > 1, roads = listOfNotNull(tag("roadNumber")),
        )
    }.toList()
}
