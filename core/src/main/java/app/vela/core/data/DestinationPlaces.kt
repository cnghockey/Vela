package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo

/**
 * The Google place a route's destination or stop stands for, when it is one. Google's own page asks
 * for a place by its text and feature id, and the route then ends at the place's own entrance point.
 * Asked for the bare point, it ends on the road nearest the pin, which for a large store can be the
 * road behind the building. Kept by point, so a reroute or a recheck to the same point (NavSession
 * holds only the point) asks for the place too.
 */
object DestinationPlaces {
    data class Ref(val text: String, val featureId: String)

    /** A point within this of a remembered one is that place. */
    private const val SAME_POINT_M = 2.0
    /** A trip has ten stops at most, and each place looked at as a stop during a drive is one more. */
    private const val MAX_KEPT = 64

    private val refs = ArrayList<Pair<LatLng, Ref>>()

    @Synchronized fun remember(at: LatLng, text: String, featureId: String) {
        if (text.isBlank() || featureId.isBlank()) return
        refs.removeAll { it.first.distanceTo(at) <= SAME_POINT_M }
        refs += at to Ref(text, featureId)
        while (refs.size > MAX_KEPT) refs.removeAt(0)
    }

    @Synchronized fun at(p: LatLng): Ref? = refs.lastOrNull { it.first.distanceTo(p) <= SAME_POINT_M }?.second

    /** The place a route to [at] stands for, asked for by its [name] and [address] as Google's
     *  page asks, when it has a [featureId]. The phone's chooser and the car's route preview
     *  both remember it this way, so the two end a trip at the same entrance. */
    fun rememberPlace(at: LatLng, name: String?, address: String?, featureId: String?) {
        val fid = featureId?.takeIf { it.isNotBlank() } ?: return
        remember(at, listOfNotNull(name, address).filter { it.isNotBlank() }.joinToString(", "), fid)
    }

    /** [rememberPlace] for each of a trip's [stops], or a place about to become one. */
    fun rememberStops(stops: List<Place>) = stops.forEach { rememberPlace(it.location, it.name, it.address, it.featureId) }

    @Synchronized fun clear() = refs.clear()

    /** Google's end of a place route this far from the pin or less is the place's entrance. */
    const val END_MAX_M = 400.0

    /**
     * Where an open-router route that follows Google's [line] to [destination] must end: Google's
     * own last point when [destination] was asked for as a place, else [destination]. The snap
     * that names Google's course ran its last leg to the pin, so a route Google ended at the front
     * of a large store ended on the road behind it.
     */
    fun routeEnd(line: List<LatLng>?, destination: LatLng): LatLng {
        if (at(destination) == null) return destination
        val end = line?.lastOrNull() ?: return destination
        return if (end.distanceTo(destination) <= END_MAX_M) end else destination
    }

    /**
     * Where Google's route through [stops] calls at each of them: for a stop asked for as a place,
     * the end of its leg ([legEnds], `Route.googleLegEnds`), which is the place's entrance and can
     * be on another road than the pin; for a bare point, the point.
     */
    fun stopEnds(legEnds: List<LatLng?>, stops: List<LatLng>): List<LatLng> {
        if (legEnds.size != stops.size + 1) return stops
        return stops.mapIndexed { i, s -> legEnds[i]?.takeIf { at(s) != null && it.distanceTo(s) <= END_MAX_M } ?: s }
    }

    /** How far from [stop] a route that calls at it may end its leg: a place's entrance can be
     *  farther from its pin than a road is. */
    fun reachM(stop: LatLng): Double = if (at(stop) != null) END_MAX_M else RouteGeometry.STOP_ON_LINE_M
}
