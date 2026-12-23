package app.vela.ui.place

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import app.vela.R
import app.vela.core.data.TollCharge
import app.vela.core.data.TollPrice
import app.vela.core.data.Tolls
import app.vela.core.model.Route
import app.vela.data.TollFile
import app.vela.ui.TollPass
import app.vela.ui.TollTransponder
import app.vela.ui.formatToll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Toll about $18.20 to $26.40" for a route on a road in a toll file ([Tolls]), or one price when
 * the range is a few cents; else null. It is the price for this driver: of the E-ZPass they have
 * ([TollPass]), and with the fee of a road they have no transponder for ([TollTransponder]). Until
 * they say, it is the price with no pass, and a fee stands apart: "+ $5.30 fee". Each road is in the
 * currency it bills, US dollars after Canadian ones. A route that also drives a toll road with no
 * price shows "Toll at least". Priced for leaving now, or at the time picked with "Depart at", or
 * the trip's time before the one picked with "Arrive by" ([DepartPick]). Worked out off the main
 * thread once per route, toll file, pass and picked time.
 */
@Composable
fun routeTollText(r: Route): String? = tollPriceText(rememberTollPrice(r))

/** What [r]'s tolls come to for this driver, null until it is worked out. */
@Composable
internal fun rememberTollPrice(r: Route): TollPrice? {
    val leaveMs = tollLeaveMs(r)
    val generation by TollFile.generation.collectAsState()
    val pass = TollPass.held.value
    val price by produceState<TollPrice?>(null, System.identityHashCode(r.polyline), generation, leaveMs, pass) {
        value = routeTollPrice(r, leaveMs, pass)
    }
    return price
}

/** [price] in words ([routeTollText]), null when it holds no charge. */
@Composable
internal fun tollPriceText(price: TollPrice?): String? {
    val (us, charges) = price?.charges.orEmpty().partition { it.currency == "USD" }
    val dollars = us.takeIf { it.isNotEmpty() }?.let { formatToll(it.sumOf { c -> c.maxCents }, "USD") }
    // A driver who said they have no transponder pays the fee, so it is in the price.
    val owed = charges.filter { TollTransponder.has(it.roadId) == false }.sumOf { it.feeCents }
    val fee = charges.filter { TollTransponder.has(it.roadId) == null }.sumOf { it.feeCents }
    val base = charges.sumOf { it.cents } + owed
    val top = charges.sumOf { it.maxCents } + owed
    fun cad(cents: Int) = formatToll(cents, "CAD")
    if (price?.complete == false && (dollars != null || charges.isNotEmpty())) {
        val known = listOfNotNull(cad(base + fee).takeIf { charges.isNotEmpty() }, dollars)
        return stringResource(R.string.route_toll_at_least, known.joinToString(" + "))
    }
    if (charges.isEmpty()) return dollars?.let { stringResource(R.string.route_toll_about, it) }
    // A range of a few cents, as at night, reads as one price.
    val range = top - base > maxOf(25, base / 20)
    val text = when {
        range && fee > 0 -> stringResource(R.string.route_toll_range_fee, cad(base), cad(top), cad(fee))
        range -> stringResource(R.string.route_toll_range, cad(base), cad(top))
        fee > 0 -> stringResource(R.string.route_toll_about_fee, cad(top), cad(fee))
        else -> stringResource(R.string.route_toll_about, cad(top))
    }
    return if (dollars == null) text else "$text + $dollars"
}

/** When the trip leaves, for pricing: the time picked with "Depart at", the trip's time before
 *  the one picked with "Arrive by", else null (now). */
private fun tollLeaveMs(r: Route): Long? {
    val durationS = r.durationInTrafficSeconds ?: r.durationSeconds
    return DepartPick.timed.value?.let { (mode, epochS) -> (if (mode == 2) epochS - durationS.toLong() else epochS) * 1000L }
}

private suspend fun routeTollPrice(r: Route, leaveMs: Long?, pass: String?): TollPrice {
    val durationS = r.durationInTrafficSeconds ?: r.durationSeconds
    return withContext(Dispatchers.Default) {
        Tolls.price(r.polyline, maxOf(leaveMs ?: 0L, System.currentTimeMillis()), durationS, pass)
    }
}

/** The tolls of [r] the toll files price, for a driver with no pass, worked out off the main thread.
 *  The leave time is read on the caller's (main) thread: [DepartPick] holds snapshot state, and
 *  a first touch on a worker would make it there (CLAUDE.md, Compose traps). */
suspend fun routeTollCharges(r: Route): List<TollCharge> = routeTollPrice(r, tollLeaveMs(r), null).charges

/** Whether the toll files price [r], as [routeTollText] would. */
suspend fun routeTollPriced(r: Route): Boolean = routeTollCharges(r).isNotEmpty()
