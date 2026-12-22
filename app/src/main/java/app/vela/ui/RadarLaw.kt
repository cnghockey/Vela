package app.vela.ui

import android.content.Context
import app.vela.R
import app.vela.core.data.RoadEventSources.Area
import app.vela.core.data.RoadReportType
import app.vela.core.model.LatLng
import app.vela.core.nav.RadarZones
import app.vela.core.nav.RadarZones.Rule
import app.vela.offline.RegionPolys
import kotlin.math.cos

/**
 * What the law allows a driving aid to say about a speed camera or a police check at a place: the
 * exact spot in most countries, a danger zone and no spot in France, nothing where a warning is
 * forbidden (Germany's StVO 23 (1c) bans any function that shows speed checks while driving, and
 * Switzerland bans carrying one). [RadarZones] makes the warnings; this knows the countries.
 */
object RadarLaw {
    private class Country(val id: String?, val box: Area) {
        /** Until the boundaries are read the box answers, which errs on the quiet side. */
        fun holds(p: LatLng) = p in box && (id == null || RegionPolys.covers(id, p.lat, p.lng) ?: true)
    }

    private val SILENT = listOf(
        Country("germany", Area(47.2, 5.8, 55.1, 15.1)),
        Country("switzerland", Area(45.8, 5.9, 47.9, 10.6)),
        Country("liechtenstein", Area(47.0, 9.4, 47.3, 9.7)),
        Country("macedonia", Area(40.8, 20.4, 42.4, 23.1)),
        Country("cyprus", Area(34.5, 32.2, 35.8, 34.7)),
        Country(null, Area(28.5, 46.5, 30.1, 48.5)), // Kuwait
    )
    private val ZONED = listOf(
        Country("france", Area(41.2, -5.4, 51.2, 9.7)),
        Country(null, Area(43.71, 7.40, 43.76, 7.45)), // Monaco
        Country(null, Area(15.8, -61.9, 16.6, -61.0)), // Guadeloupe
        Country(null, Area(14.3, -61.3, 14.9, -60.7)), // Martinique
        Country(null, Area(2.1, -54.6, 5.8, -51.6)), // Guiana
        Country(null, Area(-21.5, 55.1, -20.8, 55.9)), // Reunion
        Country(null, Area(-13.1, 44.9, -12.6, 45.4)), // Mayotte
    )

    /** The boundaries are simplified to a few kilometers, so this far around a place counts too,
     *  and the strictest rule found wins. */
    private const val NEAR_DEG = 0.045

    fun at(p: LatLng): Rule {
        val dLng = NEAR_DEG / cos(Math.toRadians(p.lat)).coerceAtLeast(0.1)
        val around = ArrayList<LatLng>(9)
        for (y in -1..1) for (x in -1..1) around += LatLng(p.lat + y * NEAR_DEG, p.lng + x * dLng)
        return when {
            around.any { q -> SILENT.any { it.holds(q) } } -> Rule.SILENT
            around.any { q -> ZONED.any { it.holds(q) } } -> Rule.ZONE
            else -> Rule.EXACT
        }
    }

    /** Whether a camera or a police report may be shown on a map at its spot. */
    fun showsSpot(p: LatLng): Boolean = at(p) == Rule.EXACT

    /** The reports the rule is about. */
    fun covers(type: RoadReportType): Boolean = type == RoadReportType.POLICE || type == RoadReportType.SPEED_CAMERA

    private val MOTORWAY = Regex("\\bA ?\\d{1,4}\\b")

    /** A French motorway, by the (name, number) of the road. */
    fun motorway(road: Pair<String?, String?>): Boolean = MOTORWAY.containsMatchIn(road.second.orEmpty()) || MOTORWAY.containsMatchIn(road.first.orEmpty())

    /** What to say for a camera warning: the camera, or the length of the zone it is in. */
    fun message(context: Context, zoneKm: Int): String =
        if (zoneKm > 0) context.getString(R.string.nav_danger_zone_ahead, zoneKm) else context.getString(R.string.nav_speed_camera_ahead)
}
