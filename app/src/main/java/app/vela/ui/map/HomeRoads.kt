package app.vela.ui.map

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.model.ShortcutKind
import app.vela.offline.RoutingRegion
import app.vela.ui.settings.sections.fmtMb

/** The question whether to get the roads of [region], so that the last streets to [kind] are worked
 *  out on the phone ([app.vela.core.data.HomeTrips]) and no server is told the place. */
data class HomeRoads(val region: RoutingRegion, val kind: ShortcutKind)

@Composable
internal fun HomeRoadsDialog(ask: HomeRoads, onAnswer: (Boolean) -> Unit) {
    val place = stringResource(if (ask.kind == ShortcutKind.HOME) R.string.shortcut_home else R.string.shortcut_work)
    app.vela.ui.VelaDialog(
        onDismissRequest = { onAnswer(false) },
        title = stringResource(R.string.home_roads_title),
        confirmText = stringResource(R.string.home_roads_yes, fmtMb(ask.region.sizeMb)),
        onConfirm = { onAnswer(true) },
        dismissText = stringResource(R.string.root_not_now),
        onDismiss = { onAnswer(false) },
        dismissLowEmphasis = true,
        text = { Text(stringResource(R.string.home_roads_body, place, ask.region.name)) },
    )
}

/** Under the search page's "Set your Home" line: what becomes of an address typed here. */
@Composable
internal fun AssignNote() = Text(
    stringResource(R.string.assign_note),
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.fillMaxWidth().padding(start = 52.dp, end = 16.dp, bottom = 8.dp),
)
