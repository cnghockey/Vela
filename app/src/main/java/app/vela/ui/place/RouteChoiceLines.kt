package app.vela.ui.place

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.TollPrice
import app.vela.core.model.Route
import app.vela.core.model.TollNote
import app.vela.core.model.TravelMode
import app.vela.core.nav.TollCompare
import app.vela.ui.dpadHighlight
import app.vela.ui.formatDuration
import kotlin.math.roundToInt

/** Old figures stand at this strength while new routes are on their way. */
internal const val OLD_FIGURES_ALPHA = 0.4f

/** In place of the routes while there are none: the search, or that it ended with nothing. */
@Composable
internal fun NoRouteYet(notFound: Boolean, ink: Color, dim: Color) {
    if (!notFound) return SearchingLine(stringResource(R.string.place_finding_route), dim)
    Column {
        Text(stringResource(R.string.route_none_found), style = MaterialTheme.typography.titleMedium, color = ink)
        Text(stringResource(R.string.route_none_found_why), style = MaterialTheme.typography.bodyMedium, color = dim)
    }
}

/** Over routes that are being replaced, from the tap on a chip until the new ones are in. */
@Composable
internal fun RoutesUpdatingLine(avoidTolls: Boolean, ink: Color) =
    SearchingLine(stringResource(if (avoidTolls) R.string.route_updating_no_tolls else R.string.route_updating), ink)

@Composable
private fun SearchingLine(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

/** What a route's line says about tolls: the price, that it may have some, or that it has none.
 *  With "Avoid tolls" on, a route that kept to it says "No tolls" too. Only a car pays them. */
@Composable
internal fun routeTollWords(r: Route, mode: TravelMode, avoidTolls: Boolean): String? {
    if (mode != TravelMode.DRIVE) return null
    val price = rememberTollPrice(r)
    return tollPriceText(price) ?: when (tollNote(r, price, avoidTolls)) {
        TollNote.MAY_HAVE_TOLLS -> stringResource(R.string.route_may_have_tolls)
        TollNote.NO_TOLLS -> stringResource(R.string.route_no_tolls)
        null -> null
    }
}

/** The note for a drive whose [price] holds no charge. The toll files know places Google does not
 *  count as a toll, such as Manhattan's congestion charge, so a [price] that is not complete comes
 *  before Google's "No tolls". */
internal fun tollNote(r: Route, price: TollPrice?, avoidTolls: Boolean): TollNote? = when {
    price?.complete == false || r.tolls == TollNote.MAY_HAVE_TOLLS -> TollNote.MAY_HAVE_TOLLS
    r.tolls == TollNote.NO_TOLLS || (avoidTolls && !r.avoidNotHonored) -> TollNote.NO_TOLLS
    else -> null
}

/** The minutes the [other] route takes over [chosen], as the two times on screen differ. */
internal fun minutesLonger(chosen: Route, other: Route): Int {
    fun min(r: Route) = ((r.durationInTrafficSeconds ?: r.durationSeconds) / 60.0).roundToInt()
    return min(other) - min(chosen)
}

/**
 * The toll choice beside the chosen route's time: "No tolls: 6 h 48 min (16 min longer)" while it
 * has tolls, "With tolls: 6 h 32 min · Toll about US$32.94" while it has none. A route that avoids
 * the toll roads and still pays something is "Fewer tolls". A tap takes the other one. Nothing when
 * the trip has no such choice ([TollCompare.other]).
 */
@Composable
internal fun TollSwitchLine(routes: List<Route>, active: Route, onSelectRoute: (Int) -> Unit) {
    val at = TollCompare.other(routes, active) ?: return
    val other = routes[at]
    val time = formatDuration(other.durationInTrafficSeconds ?: other.durationSeconds)
    val price = rememberTollPrice(other)
    val text = if (other.tolls == TollNote.NO_TOLLS) {
        val free = price == null || (price.complete && price.charges.isEmpty())
        val longer = minutesLonger(active, other)
        if (longer > 0) stringResource(if (free) R.string.route_switch_no_tolls_longer else R.string.route_switch_fewer_tolls_longer, time, formatDuration(longer * 60.0))
        else stringResource(if (free) R.string.route_switch_no_tolls else R.string.route_switch_fewer_tolls, time)
    } else listOfNotNull(stringResource(R.string.route_switch_tolls, time), tollPriceText(price)).joinToString(" · ")
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .clip(CircleShape)
            .dpadHighlight(CircleShape)
            .clickable { onSelectRoute(at) }
            .padding(vertical = 6.dp, horizontal = 8.dp),
    )
}
