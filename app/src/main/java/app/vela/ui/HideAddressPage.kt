package app.vela.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.vela.R

/**
 * "Turn on Tor for NavSTR?", the question behind [HideAddress], asked once: in the
 * first run after "Use Google", and over the map after an update for a phone set up before it
 * existed ([Onboarding.showHideAddress]). Yes is preselected and named as recommended. It is a
 * question and not a default, because some networks block Tor, and because the internet provider
 * can see that Tor is used. Nothing changes until Continue.
 */
@Composable
fun HideAddressPage(hide: Boolean, onHide: (Boolean) -> Unit, onContinue: () -> Unit) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier
                .fillMaxSize()
                .dpadSwallowHorizontal()
                .dpadContainVertical()
                .windowInsetsPadding(WindowInsets.systemBars)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(24.dp))
            Text(
                stringResource(R.string.hide_address_ask),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.hide_address_ask_intro), style = MaterialTheme.typography.bodyMedium, color = dim, textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            ChoiceCard(
                selected = hide,
                title = stringResource(R.string.hide_address_ask_yes),
                gives = stringResource(R.string.hide_address_ask_yes_gives),
                sends = stringResource(R.string.hide_address_ask_yes_costs),
                onClick = { onHide(true) },
            )
            Spacer(Modifier.height(12.dp))
            ChoiceCard(
                selected = !hide,
                title = stringResource(R.string.hide_address_ask_no),
                gives = stringResource(R.string.hide_address_ask_no_gives),
                sends = stringResource(R.string.hide_address_ask_no_costs),
                onClick = { onHide(false) },
            )
            Spacer(Modifier.height(20.dp))
            Text(stringResource(R.string.hide_address_ask_both), style = MaterialTheme.typography.bodyMedium, color = dim, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.hide_address_ask_provider), style = MaterialTheme.typography.bodyMedium, color = dim, textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            WelcomeButton(stringResource(R.string.welcome_continue), onGetStarted = onContinue)
            Spacer(Modifier.height(8.dp))
        }
    }
}
