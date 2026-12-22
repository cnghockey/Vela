package app.vela.core.nav

/**
 * How a speed camera may be announced where the law limits it. In France a driving aid may not
 * point out a camera, and may say that a stretch of road is dangerous; Germany and Switzerland
 * forbid the warning itself. This turns the cameras on a route into the warnings allowed, so the
 * place a driver hears a zone, and its text, never give the camera's spot.
 */
object RadarZones {
    /** [EXACT]: the camera may be shown and announced. [ZONE]: only a stretch that holds one.
     *  [SILENT]: nothing. */
    enum class Rule { EXACT, ZONE, SILENT }

    /** A camera [atM] meters along the line; [spot] is where it is, and only spreads the zones. */
    data class Camera(val atM: Double, val rule: Rule, val motorway: Boolean, val spot: String)

    /** A warning whose stretch starts [atM] along the line. [zoneKm] is its length, 0 for a
     *  warning about the camera itself. */
    data class Warning(val atM: Double, val zoneKm: Int)

    const val MOTORWAY_KM = 4
    const val ROAD_KM = 2

    /** The camera is between these shares of the zone's length from its start. The rest leaves
     *  room for the seconds of lead the warning is given before the zone. */
    private const val FROM = 0.25
    private const val TO = 0.70

    /** A zone that would start before the line does is announced this far along it. */
    const val EARLIEST_M = 120.0

    fun zoneKm(motorway: Boolean): Int = if (motorway) MOTORWAY_KM else ROAD_KM

    /** How far before the camera its zone starts: always the same for one camera, so a second drive
     *  adds nothing, and different from one to the next. */
    fun shiftM(spot: String, zoneKm: Int): Double {
        val share = Math.floorMod(spot.hashCode() * -1640531527, 1000) / 1000.0
        return zoneKm * 1000.0 * (FROM + (TO - FROM) * share)
    }

    /** Where the zone around a camera or a police check [atM] along the line starts, or null when
     *  the line starts too close to it. */
    fun startM(atM: Double, spot: String, zoneKm: Int): Double? = maxOf(atM - shiftM(spot, zoneKm), EARLIEST_M).takeIf { it < atM }

    /** The warnings for [cameras], in order along the line. A camera inside a zone already
     *  announced adds nothing. */
    fun warnings(cameras: List<Camera>): List<Warning> {
        val exact = CameraAlerts.group(cameras.filter { it.rule == Rule.EXACT }.map { it.atM }.sorted()).map { Warning(it.atM, 0) }
        val zones = ArrayList<Warning>()
        for (c in cameras.filter { it.rule == Rule.ZONE }.sortedBy { it.atM }) {
            val last = zones.lastOrNull()
            if (last != null && c.atM <= last.atM + last.zoneKm * 1000.0) continue
            val km = zoneKm(c.motorway)
            startM(c.atM, c.spot, km)?.let { zones += Warning(it, km) }
        }
        return (exact + zones).sortedBy { it.atM }
    }
}
