package app.vela.core.data

import app.vela.core.VelaConfig
import app.vela.core.model.LatLng
import app.vela.core.model.destinationPoint
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Keeps the saved Home and Work from Google. In their place Google gets a stand-in: a point on a
 * street some hundreds of meters away, drawn at random once and then kept, so that a hundred trips
 * say no more than one. The open router gives the roads between the real place and Google's route
 * ([app.vela.core.data.naming.RealEnds]).
 *
 * The zone where the phone's own position is held back is centered on the stand-in too. One centered
 * on the home would have the home in its middle, and the places where trips come out of it would
 * draw it on a map.
 */
object HomeShield {
    /** What the phone keeps: Home and Work as saved, and the stand-in of each place there ever was. */
    interface Store {
        fun places(): List<LatLng>
        fun standIns(): List<StandIn>
        fun keep(all: List<StandIn>)
    }

    data class StandIn(val place: LatLng, val at: LatLng)

    /** Set by the app at startup. Null hides nothing. */
    @Volatile var store: Store? = null

    /** A point this near Home or Work is that place: a pin on the building, the car in the street. */
    const val SAME_PLACE_M = 150.0
    /** Within this of a stand-in, Google gets the stand-in in place of the phone's position. */
    const val ZONE_M = 1_000.0
    /** A search over the zone asks for a window this tall at least, so it still holds the view. */
    const val SEARCH_SPAN_M = 3_000.0

    private const val RING_MIN_M = 300.0
    private const val RING_MAX_M = 600.0
    /** Where a drawn point may end up once it is moved to a street. The far end keeps the place
     *  well inside [ZONE_M]. */
    private const val SNAPPED_MIN_M = 250.0
    private const val SNAPPED_MAX_M = 750.0
    private const val DRAWN = 8
    private const val ROUND_TRIP_TIMEOUT_MS = 2_500L
    /** No new point is drawn after this long: a trip waits for the stand-in. */
    private const val MAKE_MS = 5_000L
    private const val RETRY_MS = 60_000L

    /** Home or Work, and its stand-in once there is one. */
    private class Spot(val place: LatLng, val at: LatLng?) {
        val center get() = at ?: place
    }

    /** One end of a trip that Google does not get: the stand-in it got, and the real points there
     *  in trip order (the start and the stops near it, or the last stops and the destination). */
    class End(val standIn: LatLng, val real: List<LatLng>)

    /** A trip as Google may see it. */
    class Trip(val from: LatLng, val to: LatLng, val stops: List<LatLng>, val start: End?, val end: End?)

    private val random = SecureRandom()
    @Volatile private var retryAtMs = 0L

    private fun spots(): List<Spot> {
        val s = store ?: return emptyList()
        val places = s.places()
        if (places.isEmpty()) return emptyList()
        val kept = s.standIns()
        return places.map { p -> Spot(p, kept.filter { it.place.distanceTo(p) <= SAME_PLACE_M }.minByOrNull { it.place.distanceTo(p) }?.at) }
    }

    private fun List<Spot>.around(p: LatLng): Spot? =
        filter { p.distanceTo(it.center) <= ZONE_M || p.distanceTo(it.place) <= SAME_PLACE_M }.minByOrNull { p.distanceTo(it.center) }

    private fun List<Spot>.at(p: LatLng): Spot? = filter { p.distanceTo(it.place) <= SAME_PLACE_M }.minByOrNull { p.distanceTo(it.place) }

    /** Whether [p] is Home or Work. */
    fun isPlace(p: LatLng): Boolean = spots().at(p) != null

    /** Whether a trip from [origin] to [destination] would show Google Home or Work. */
    fun hides(origin: LatLng, destination: LatLng): Boolean = spots().let { it.around(origin) != null || it.at(destination) != null }

    /** The last check before a directions request leaves: true when a point in it is not to go out. */
    fun leaks(origin: LatLng, stops: List<LatLng>, destination: LatLng): Boolean {
        val s = spots()
        return s.around(origin)?.let { it.at != origin } == true || (stops + destination).any { s.at(it) != null }
    }

    /**
     * The trip as Google may see it, or null when Google is not to be asked: the whole trip is near
     * Home or Work, one of them is a stop on the way, or there is no stand-in yet and none could be
     * made. The stops near a hidden end are left out with it. Blocking the first time.
     */
    fun trip(http: OkHttpClient, origin: LatLng, stops: List<LatLng>, destination: LatLng): Trip? {
        var s = spots()
        if (s.around(origin) == null && s.at(destination) == null && stops.none { s.at(it) != null }) {
            return Trip(origin, destination, stops, null, null)
        }
        if (stops.any { s.at(it) != null }) return null
        for (spot in listOfNotNull(s.around(origin), s.at(destination))) if (spot.at == null) make(http, spot.place) ?: return null
        s = spots()
        val a = s.around(origin)?.let { it.at ?: return null }
        val b = s.at(destination)?.let { it.at ?: return null }
        val first = if (a == null) emptyList() else stops.takeWhile { it.distanceTo(a) <= ZONE_M }
        if (a != null && first.size == stops.size && destination.distanceTo(a) <= ZONE_M) return null
        val rest = stops.drop(first.size)
        val last = if (b == null) emptyList() else rest.takeLastWhile { it.distanceTo(b) <= ZONE_M }
        if (b != null && last.size == stops.size && origin.distanceTo(b) <= ZONE_M) return null
        return Trip(
            a ?: origin, b ?: destination, rest.dropLast(last.size),
            a?.let { End(it, listOf(origin) + first) }, b?.let { End(it, last + destination) },
        )
    }

    /** The center and height of a search window as Google may see them. A window near Home or Work
     *  is centered on the stand-in, and [SEARCH_SPAN_M] tall at least. With no stand-in to be had,
     *  its center is a corner of a fixed 2 km grid, the one nearest the place wherever the window
     *  is. Blocking the first time. */
    fun window(http: OkHttpClient, center: LatLng, spanM: Double?): Pair<LatLng, Double?> {
        val spot = spots().around(center) ?: return center to spanM
        val at = spot.at ?: make(http, spot.place) ?: LatLng((spot.place.lat * 50).roundToLong() / 50.0, (spot.place.lng * 50).roundToLong() / 50.0)
        return at to spanM?.coerceAtLeast(SEARCH_SPAN_M)
    }

    /** Draws points round [place] until one will do, and keeps it. Null when the open router does not
     *  answer or none of them will; tried again a minute later at the earliest. */
    @Synchronized private fun make(http: OkHttpClient, place: LatLng): LatLng? {
        spots().firstOrNull { it.place == place }?.at?.let { return it }
        val now = System.currentTimeMillis()
        if (now < retryAtMs) return null
        var failed = 0
        var at: LatLng? = null
        repeat(DRAWN) {
            if (at == null && failed < 2 && System.currentTimeMillis() - now < MAKE_MS) {
                at = runCatching { pick(roundTrip(http, place, draw(place)), place) }.getOrElse { failed++; null }
            }
        }
        val made = at
        if (made == null) { retryAtMs = System.currentTimeMillis() + RETRY_MS; return null }
        store?.let { it.keep(it.standIns() + StandIn(place, made)) }
        return made
    }

    /** A point of the ring round [place], any one as likely as another. */
    private fun draw(place: LatLng): LatLng {
        val r2 = RING_MIN_M * RING_MIN_M + random.nextDouble() * (RING_MAX_M * RING_MAX_M - RING_MIN_M * RING_MIN_M)
        return place.destinationPoint(sqrt(r2), random.nextDouble() * 360.0)
    }

    /** The open router's drive from [place] to [drawn] and back. Its table service would answer for
     *  all the points at once, but takes 5 to 7 s from the second request on (measured 2026-12-24);
     *  a route takes 0.4 s. */
    private fun roundTrip(http: OkHttpClient, place: LatLng, drawn: LatLng): String {
        val coords = listOf(place, drawn, place).joinToString(";") { "${it.lng},${it.lat}" }
        val url = "${OpenServiceDials.osrmBase()}/routed-car/route/v1/driving/$coords?overview=false&continue_straight=false"
        val client = http.newBuilder().callTimeout(ROUND_TRIP_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
        return client.newCall(Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { r ->
            // 400 is an answer: no road there, or no way.
            if (!r.isSuccessful && r.code != 400) throw java.io.IOException("HTTP ${r.code}")
            r.body?.string().orEmpty()
        }
    }

    /** The drawn point of the open router's round trip [body], on its street, when it is a short
     *  drive from [place] both ways. One across a river, a railway or on a highway is not, and
     *  Google's way to it would come in from the wrong side. */
    internal fun pick(body: String, place: LatLng): LatLng? {
        val root = Json.parseToJsonElement(body).jsonObject
        val legs = root["routes"]?.jsonArray?.firstOrNull()?.jsonObject?.get("legs")?.jsonArray?.mapNotNull { it.jsonObject["distance"]?.jsonPrimitive?.doubleOrNull } ?: return null
        val on = root["waypoints"]?.jsonArray?.getOrNull(1)?.jsonObject?.get("location")?.jsonArray?.mapNotNull { it.jsonPrimitive.doubleOrNull } ?: return null
        if (legs.size != 2 || on.size != 2) return null
        val at = LatLng(on[1], on[0])
        val straight = at.distanceTo(place)
        return at.takeIf { straight in SNAPPED_MIN_M..SNAPPED_MAX_M && legs.max() <= straight * 2.5 + 500.0 }
    }

    internal fun reset() { store = null; retryAtMs = 0L }
}
