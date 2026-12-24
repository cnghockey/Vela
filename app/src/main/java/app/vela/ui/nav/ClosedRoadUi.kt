package app.vela.ui.nav

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.SheetPalette
import app.vela.ui.TimedCloseButton
import app.vela.ui.TimedPromptButton
import app.vela.ui.VelaDialog
import app.vela.ui.map.ClosedRoad
import app.vela.ui.rememberPromptCountdown
import app.vela.ui.theme.isAppInDarkTheme

@Composable
private fun title(road: ClosedRoad) =
    road.road?.let { stringResource(R.string.closed_road_title, it) } ?: stringResource(R.string.closed_road_title_unnamed)

/** The end of the notice, with the hour when it is less than two days away. */
private fun notice(context: Context, untilMs: Long?): String {
    if (untilMs == null) return context.getString(R.string.closed_road_notice)
    val hour = if (untilMs - System.currentTimeMillis() < 2 * DateUtils.DAY_IN_MILLIS) DateUtils.FORMAT_SHOW_TIME else 0
    return context.getString(R.string.closed_road_notice_until, DateUtils.formatDateTime(context, untilMs, DateUtils.FORMAT_SHOW_DATE or hour))
}

/** The question on the route screen. Closing it is no answer (null) and keeps the route. */
@Composable
internal fun ClosedRoadDialog(road: ClosedRoad, onAnswer: (around: Boolean?) -> Unit) {
    val context = LocalContext.current
    VelaDialog(
        onDismissRequest = { onAnswer(null) },
        title = title(road),
        confirmText = stringResource(R.string.closed_road_around),
        onConfirm = { onAnswer(true) },
        dismissText = stringResource(R.string.closed_road_keep),
        onDismiss = { onAnswer(false) },
    ) { Text(notice(context, road.untilMs)) }
}

/** The same question during a drive. No answer keeps the route, and the X carries the clock. */
@Composable
internal fun ClosedRoadCard(road: ClosedRoad, modifier: Modifier = Modifier, onAnswer: (around: Boolean?) -> Unit) {
    val context = LocalContext.current
    val dark = isAppInDarkTheme()
    val ink = SheetPalette.ink(dark)
    val bg = SheetPalette.bg(dark)
    // Focus on the card stops the clock, as on the faster-route card.
    var held by remember(road) { mutableStateOf(false) }
    val clock = rememberPromptCountdown(ANSWER_MS, { onAnswer(null) }, restartKey = road, held = held)
    Card(
        modifier.fillMaxWidth().onFocusChanged { held = it.hasFocus },
        colors = CardDefaults.cardColors(containerColor = bg, contentColor = ink),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(title(road), fontWeight = FontWeight.SemiBold)
            Text(notice(context, road.untilMs), style = MaterialTheme.typography.bodySmall, color = SheetPalette.dim(dark))
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                TimedCloseButton(label = stringResource(R.string.closed_road_keep), onClick = { onAnswer(false) }, countdown = clock, ink = ink, card = bg)
                Spacer(Modifier.width(8.dp))
                TimedPromptButton(
                    label = stringResource(R.string.closed_road_around), onClick = { onAnswer(true) }, countdown = null,
                    modifier = Modifier.weight(1f), primary = true, ink = ink, card = bg,
                )
            }
        }
    }
}

private const val ANSWER_MS = 15_000L
