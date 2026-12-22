package app.vela.core.data

import app.vela.core.model.Route
import java.text.Normalizer

/** Whether the road an event names is the road a route is on. */
object RoadNames {
    /** Words that say what a street is, not which one: "Rue Masson" is "Masson". */
    private val GENERIC = setOf(
        "rue", "avenue", "av", "ave", "boulevard", "boul", "blvd", "chemin", "ch", "route", "rte", "autoroute", "place", "cote", "montee",
        "rang", "pont", "street", "st", "road", "rd", "drive", "dr", "lane", "ln", "highway", "hwy", "parkway", "pkwy", "way", "crescent",
        "cres", "court", "ct", "saint", "sainte", "ste", "de", "du", "des", "la", "le", "les", "l", "d", "the", "of",
        "north", "south", "east", "west", "n", "s", "e", "w", "nb", "sb", "eb", "wb", "nord", "sud", "est", "ouest", "o",
    )

    /** "HWY 417" and "RTE-175" give a number and not whose road it is: they compare as words. */
    private val ANY_ROAD = setOf("HWY", "RTE", "RD", "ST", "CH", "AV")

    /** Networks two of which can have the same number at one place. Every other prefix is a state's
     *  or a province's own, which each source writes its own way: "WIS 57", "WI 57", "SR 57". */
    private val NETWORKS = setOf("I", "US", "A", "N", "D", "B", "M", "E", "L")
    private val NUMBER = Regex("\\b([A-Z]{1,3})[ -]{0,3}0*(\\d{1,4})\\b")

    /** The street beside a highway, or its old line, that has the highway's number in its name. */
    private val NOT_THE_HIGHWAY = Regex("\\b(DR|DRIVE|BL|BUS|BUSINESS|LOOP|SPUR|FRONTAGE|SERVICE|OLD|RAMP|RP|CST|CRD)\\b")

    /** The numbered roads in [s]: "N0024" and "N 24" are both "N24". */
    internal fun numbers(s: String?): Set<String> = NUMBER.findAll(s.orEmpty().uppercase()).filter { it.groupValues[1] !in ANY_ROAD }.map {
        val net = it.groupValues[1].let { p -> if (p == "IS") "I" else p }
        (if (net in NETWORKS) net else "#") + it.groupValues[2]
    }.toSet()

    private fun words(s: String): Set<String> =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            .split(Regex("[^\\p{L}\\d]+")).filter { it.isNotEmpty() && it !in GENERIC }
            // "005", and "94BE" for 94 both ways.
            .map { w -> w.trimStart('0').replace(Regex("^(\\d+)[nsewb]{1,2}$"), "$1") }.filter { it.isNotEmpty() }.toSet()

    /** True or false when [event], a road's name in an agency's file, can be compared with the road
     *  [name] / [ref] of the route, null when the route's road is not known. */
    fun same(event: String, name: String?, ref: String?): Boolean? {
        val wanted = numbers(event)
        if (wanted.isNotEmpty()) {
            if (NOT_THE_HIGHWAY.containsMatchIn(event.uppercase())) return false
            val here = numbers(ref) + numbers(name)
            return if (here.isEmpty()) null else wanted.any { it in here }
        }
        if (name.isNullOrBlank() && ref.isNullOrBlank()) return null
        val theirs = words(event)
        val called = words(name.orEmpty())
        // One may say more than the other: "William R Allen Rd" and "Allen Road".
        return theirs.isNotEmpty() && ((called + words(ref.orEmpty())).containsAll(theirs) || (called.isNotEmpty() && theirs.containsAll(called)))
    }

    /** The same for a road with several names: one that fits is enough. */
    fun same(events: List<String>, name: String?, ref: String?): Boolean? {
        val each = events.map { same(it, name, ref) }
        return if (true in each) true else if (null in each) null else false
    }

    /** The name and the number of the road [route] is on, by the meters along its line. */
    fun along(route: Route, lineMeters: Double): (Double) -> Pair<String?, String?> {
        val turns = route.legs.flatMap { it.maneuvers }
        val starts = turns.runningFold(0.0) { at, m -> at + m.distanceMeters }
        // The steps' own lengths and the line's differ a little; the error grows over a long route.
        val scale = if (lineMeters > 0 && starts.last() > 0) starts.last() / lineMeters else 1.0
        return { m ->
            val at = m * scale
            val i = turns.indices.lastOrNull { starts[it] <= at }
            if (i == null) null to null else turns[i].roadAt(at - starts[i])
        }
    }
}
