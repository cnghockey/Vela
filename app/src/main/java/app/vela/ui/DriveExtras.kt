package app.vela.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.vela.R
import app.vela.media.NowPlaying
import app.vela.wallet.ZapWallet

/**
 * The drive features still being tested, on one page: road reports, zaps and the media controls. It is
 * the last page of the first run, and shows once over the map after an update for a phone that
 * was set up before it existed ([Onboarding.showDriveExtras]). Nothing changes until Continue.
 *
 * The switches start on, except that one the user already turned off in Settings stays off. The
 * zap wallet is offered while there is none, and starts off: a mint holds its sats and its address
 * is public, so it is made only for a driver who asks for it. The
 * media controls also need Android's notification access, which only the user can give, so that
 * card carries a button to Android's page and reads the answer when the user comes back.
 */
@Composable
fun DriveExtrasPage(onDone: () -> Unit) {
    val context = LocalContext.current
    var reports by rememberSaveable { mutableStateOf(RoadReport.on.value) }
    var media by rememberSaveable { mutableStateOf(NowPlaying.on.value || !NowPlaying.chosen(context)) }
    val offerWallet = remember { ZapWallet.supported && !ZapWallet.on.value }
    var wallet by rememberSaveable { mutableStateOf(false) }
    var access by remember { mutableStateOf(NowPlaying.hasAccess(context)) }
    LifecycleResumeEffect(Unit) {
        access = NowPlaying.hasAccess(context)
        onPauseOrDispose { }
    }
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
                stringResource(R.string.drive_extras_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.drive_extras_experimental),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.tertiaryContainer)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.drive_extras_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            ExtraCard(stringResource(R.string.settings_road_reports), stringResource(R.string.drive_extras_reports_body)) {
                CameraSwitch(stringResource(R.string.drive_extras_reports_switch), reports) { reports = it }
                if (reports) Note(stringResource(R.string.drive_extras_reports_public))
            }
            if (reports && offerWallet) {
                Spacer(Modifier.height(12.dp))
                ExtraCard(stringResource(R.string.zap_wallet), stringResource(R.string.drive_extras_zap_body)) {
                    CameraSwitch(stringResource(R.string.drive_extras_zap_switch), wallet) { wallet = it }
                    if (wallet) Note(stringResource(R.string.drive_extras_zap_custody))
                    if (RoadZap.wallet.value != null) Note(stringResource(R.string.drive_extras_zap_own))
                }
            }
            Spacer(Modifier.height(12.dp))
            ExtraCard(stringResource(R.string.settings_media_controls), stringResource(R.string.drive_extras_media_body)) {
                CameraSwitch(stringResource(R.string.drive_extras_media_switch), media) { media = it }
                if (media && access) Note(stringResource(R.string.drive_extras_media_ready))
                if (media && !access) {
                    Note(stringResource(R.string.drive_extras_media_access))
                    FilledTonalButton(
                        modifier = Modifier.padding(bottom = 8.dp).dpadHighlight(ButtonDefaults.filledTonalShape),
                        onClick = { NowPlaying.openAccessSettings(context) },
                    ) { Text(stringResource(R.string.settings_media_controls_open_access)) }
                }
            }
            Spacer(Modifier.height(24.dp))
            WelcomeButton(stringResource(R.string.welcome_continue)) {
                RoadReport.set(context, reports)
                NowPlaying.set(context, media)
                if (reports && offerWallet && wallet) ZapWallet.start()
                onDone()
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ExtraCard(title: String, body: String, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 18.dp, end = 10.dp, top = 14.dp, bottom = 6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Note(body)
            content()
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(end = 8.dp, bottom = 8.dp),
    )
}
