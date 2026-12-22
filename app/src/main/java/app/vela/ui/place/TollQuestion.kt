package app.vela.ui.place

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.vela.R
import app.vela.core.data.TollCharge
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.data.TollFile
import app.vela.ui.TollPass
import app.vela.ui.TollTransponder
import app.vela.ui.dpadHighlight
import app.vela.ui.rememberDpadAutoFocus

/** What a toll on a route depends on that only the driver knows. */
internal sealed interface TollQuestion {
    /** Which E-ZPass, for the roads that price a car by it. */
    data object EzPass : TollQuestion

    /** Whether the driver has a transponder for the road [id], called [name]. */
    data class Transponder(val id: String, val name: String) : TollQuestion

    companion object {
        /** The first question that would change the price of [charges], or null when the driver has
         *  answered them all. */
        fun next(charges: List<TollCharge>, pass: String?, transponder: (String) -> Boolean?): TollQuestion? =
            charges.firstNotNullOfOrNull { c ->
                when {
                    c.byPass && pass == null -> EzPass
                    c.feeCents > 0 && transponder(c.roadId) == null -> Transponder(c.roadId, c.name)
                    else -> null
                }
            }
    }
}

/** The questions closed with "Not now", until Vela is opened again. */
private val notNow = mutableStateOf<Set<TollQuestion>>(emptySet())

/**
 * Asks what a toll depends on, over the route chooser, the first time one of [routes] needs the
 * answer: "Do you have an E-ZPass?" around New York, or a transponder for a road that bills a fee
 * without one. The answer is kept (Settings > Navigation changes it) and the prices follow it at
 * once. "Not now" leaves the price of a car with none, and asks again another day. A one-tap Start
 * ([starting]) is on its way to the drive and is not held up.
 */
@Composable
fun TollQuestionGate(routes: List<Route>, mode: TravelMode, avoidTolls: Boolean, starting: () -> Boolean) {
    if (mode != TravelMode.DRIVE || avoidTolls || routes.isEmpty()) return
    val generation by TollFile.generation.collectAsState()
    val charges by produceState<List<TollCharge>>(emptyList(), routes.map { System.identityHashCode(it.polyline) }, generation) {
        value = if (starting()) emptyList() else routes.flatMap { routeTollCharges(it) }
    }
    val question = TollQuestion.next(charges, TollPass.held.value, TollTransponder::has)?.takeIf { it !in notNow.value } ?: return
    val context = LocalContext.current
    val later = { notNow.value = notNow.value + question }
    when (question) {
        TollQuestion.EzPass -> ChoiceDialog(
            title = stringResource(R.string.toll_ask_ezpass),
            choices = listOf(
                stringResource(R.string.toll_ask_no) to { TollPass.set(context, TollPass.NONE) },
                stringResource(R.string.toll_ask_ezpass_new_york) to { TollPass.set(context, TollPass.NEW_YORK) },
                stringResource(R.string.toll_ask_ezpass_new_jersey) to { TollPass.set(context, TollPass.NEW_JERSEY) },
                stringResource(R.string.toll_ask_ezpass_other) to { TollPass.set(context, TollPass.OTHER) },
            ),
            onLater = later,
        )
        is TollQuestion.Transponder -> ChoiceDialog(
            title = stringResource(R.string.toll_ask_transponder, question.name),
            choices = listOf(
                stringResource(R.string.toll_ask_no) to { TollTransponder.set(context, question.id, false) },
                stringResource(R.string.toll_ask_yes) to { TollTransponder.set(context, question.id, true) },
            ),
            onLater = later,
        )
    }
}

@Composable
private fun ChoiceDialog(title: String, choices: List<Pair<String, () -> Unit>>, onLater: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val first = rememberDpadAutoFocus(title)
    Dialog(onDismissRequest = onLater) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 6.dp) {
            Column(
                Modifier
                    .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.9f).dp)
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(R.string.toll_ask_why), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                choices.forEachIndexed { i, (label, onPick) ->
                    FilledTonalButton(
                        onClick = onPick,
                        shape = shape,
                        modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier)
                            .fillMaxWidth().heightIn(min = 52.dp).dpadHighlight(shape),
                    ) { Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium) }
                }
                TextButton(onClick = onLater, modifier = Modifier.align(Alignment.End).dpadHighlight(shape)) {
                    Text(stringResource(R.string.toll_ask_later))
                }
            }
        }
    }
}
