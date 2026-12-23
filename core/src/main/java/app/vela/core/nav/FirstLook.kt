package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route

/**
 * From the first look to the full answer. The chooser shows Google's own routes the moment Google
 * answers (`MapDataSource.directions`, onFirst), while their turns are still being named. This is
 * the list that takes their place, and the row that is selected in it. Pure, so the cases are
 * unit-tested.
 */
object FirstLook {
    data class Settled(val routes: List<Route>, val selected: Int)

    /**
     * [full] is the answer, [avoiding] the route with tolls avoided when it is already known
     * ([TollCompare]) and [picked] the route the driver chose by hand from the first look. A pick
     * stays picked: it is found again by its line, keeps the turns it was given meanwhile, and
     * joins the list when the answer left it out. With no pick the answer's first route leads.
     */
    fun settle(full: List<Route>, avoiding: Route?, picked: Route?, sameWay: (List<LatLng>, List<LatLng>) -> Boolean): Settled {
        val plan = avoiding?.let { TollCompare.plan(full, it, sameWay) }
        val routes = if (plan == null) full else TollCompare.apply(full, plan, avoiding)
        if (picked == null || routes.isEmpty()) return Settled(routes, 0)
        val at = routes.indexOfFirst { it.polyline === picked.polyline }.takeIf { it >= 0 }
            ?: routes.indexOfFirst { sameWay(it.polyline, picked.polyline) && sameWay(picked.polyline, it.polyline) }
        if (at < 0) return Settled(routes + picked, routes.size)
        val row = routes[at]
        if (!row.provisional || picked.provisional) return Settled(routes, at)
        return Settled(routes.toMutableList().apply { this[at] = picked.copy(tolls = row.tolls, savedName = row.savedName) }, at)
    }
}
