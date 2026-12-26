package app.vela.ui.nav

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.vela.R
import app.vela.core.data.RoadReportType
import app.vela.ui.RoadReport
import app.vela.ui.SheetPalette
import app.vela.ui.dpadHighlight
import app.vela.ui.icons.Sym
import app.vela.ui.map.coversMap
import app.vela.ui.theme.isAppInAmoled
import kotlinx.coroutines.delay

/**
 * The drive's Report button: a tap opens a grid of large category buttons, each with a picture
 * over its name, and a second tap on one sends the report at the car's position. Shows while Settings > Navigation > "Road reports
 * from drivers" is on.
 */
@Composable
internal fun RoadReportButton(onPick: (RoadReportType) -> Unit) {
    var open by remember { mutableStateOf(false) }
    NavFab(onClick = { open = true }, modifier = Modifier.dpadHighlight(CircleShape)) {
        Icon(Sym.Warning, contentDescription = stringResource(R.string.road_report_button))
    }
    if (open) RoadReportPicker(onPick = { open = false; onPick(it) }, onDismiss = { open = false })
}

@Composable
private fun RoadReportPicker(onPick: (RoadReportType) -> Unit, onDismiss: () -> Unit) {
    val look = navBarLook()
    val cfg = LocalConfiguration.current
    // On its side the phone has room for two rows of six, not for four of three.
    val landscape = cfg.screenWidthDp > cfg.screenHeightDp
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = !landscape)) {
        Card(
            modifier = if (landscape) Modifier.fillMaxWidth(0.92f) else Modifier,
            shape = RoundedCornerShape(24.dp),
            border = if (isAppInAmoled()) BorderStroke(1.dp, SheetPalette.BorderAmoled) else null,
            colors = CardDefaults.cardColors(containerColor = look.bg, contentColor = look.ink),
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.road_report_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                for (row in RoadReport.PICKER.chunked(if (landscape) 6 else 3)) {
                    // One height for the row: the tallest name's.
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (t in row) {
                            Button(
                                onClick = { onPick(t) },
                                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 84.dp).dpadHighlight(RoundedCornerShape(16.dp)),
                                shape = RoundedCornerShape(16.dp),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(RoadReport.icon(t), contentDescription = null, modifier = Modifier.size(32.dp))
                                    Spacer(Modifier.height(4.dp))
                                    Text(stringResource(RoadReport.label(t)), textAlign = TextAlign.Center, maxLines = 2, style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).dpadHighlight(RoundedCornerShape(16.dp))) {
                    Text(stringResource(R.string.mapscreen_cancel), color = look.ink)
                }
            }
        }
    }
}

/**
 * "Still there?" for a report the car just passed, above the drive's bar: Still there sends a
 * confirmation, Gone a denial. It leaves by itself after a few seconds; no answer sends nothing.
 */
@Composable
internal fun RoadReportAskCard() {
    val ask = RoadReport.ask.value ?: return
    LaunchedEffect(ask) {
        val wait = ask.untilMs - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        if (RoadReport.ask.value == ask) RoadReport.ask.value = null
    }
    val look = navBarLook()
    Card(
        Modifier.padding(horizontal = 8.dp).coversMap().fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        border = if (isAppInAmoled()) BorderStroke(1.dp, SheetPalette.BorderAmoled) else null,
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        colors = CardDefaults.cardColors(containerColor = look.bg, contentColor = look.ink),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(RoadReport.icon(ask.type), contentDescription = null, modifier = Modifier.size(32.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.road_report_still_there_q, stringResource(RoadReport.label(ask.type))),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { RoadReport.onVote?.invoke(true) },
                    modifier = Modifier.weight(1f).height(56.dp).dpadHighlight(RoundedCornerShape(16.dp)),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Icon(Sym.Check, contentDescription = null, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    // With zaps set up, the button says what the tap sends.
                    if (app.vela.ui.RoadZap.ready) Text(stringResource(R.string.road_report_still_there_zap, app.vela.ui.RoadZap.sats.value), maxLines = 2)
                    else Text(stringResource(R.string.road_report_still_there))
                }
                OutlinedButton(
                    onClick = { RoadReport.onVote?.invoke(false) },
                    modifier = Modifier.weight(1f).height(56.dp).dpadHighlight(RoundedCornerShape(16.dp)),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Icon(Sym.Close, contentDescription = null, modifier = Modifier.size(22.dp), tint = look.ink)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.road_report_gone), color = look.ink)
                }
            }
        }
    }
}
