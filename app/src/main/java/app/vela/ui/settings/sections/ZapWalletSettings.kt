package app.vela.ui.settings.sections

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.core.data.ZapWalletRules
import app.vela.ui.RoadZap
import app.vela.ui.VelaDialog
import app.vela.ui.dpadFieldEscape
import app.vela.ui.dpadHighlight
import app.vela.ui.settings.SelectableRow
import app.vela.wallet.CashuWallet
import app.vela.wallet.ZapWallet
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class ZapWalletDialog { ADD, OUT, WORDS, RESTORE, MINT }

/** The zap wallet: what it is, its balance, and what can be done with it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ZapWalletRows() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<ZapWalletDialog?>(null) }
    val on = ZapWallet.on.value
    val balance = ZapWallet.balance.value
    val mint = ZapWallet.mint.value.removePrefix("https://")

    LaunchedEffect(on) {
        val got = if (on) ZapWallet.sync() else 0
        if (got > 0) status = context.getString(R.string.zap_wallet_received, got)
    }
    /** Run [action] with [wait] on the screen until its own line is there. */
    fun run(wait: Int, action: suspend () -> ZapWallet.Line?) {
        dialog = null
        status = context.getString(wait)
        scope.launch { status = action()?.read(context) }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(
            if (on) stringResource(R.string.zap_wallet_balance, balance) else stringResource(R.string.zap_wallet),
            style = MaterialTheme.typography.bodyLarge,
        )
        Body(stringResource(R.string.zap_wallet_about))
        if (on) {
            Body(stringResource(R.string.zap_wallet_held, mint))
            if (balance > ZapWalletRules.CAP_SATS) Body(stringResource(R.string.zap_wallet_over, ZapWalletRules.CAP_SATS), MaterialTheme.colorScheme.error)
            if (balance > 0 && !ZapWallet.backedUp.value) Body(stringResource(R.string.zap_wallet_backup_due), MaterialTheme.colorScheme.error)
        } else if (RoadZap.receive.value == null) Body(stringResource(R.string.zap_wallet_public))
        status?.let { Body(it, MaterialTheme.colorScheme.primary) }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (on) {
                Tonal(R.string.zap_wallet_add) {
                    if (ZapWalletRules.loads(balance).isEmpty()) status = context.getString(R.string.zap_wallet_add_full, ZapWalletRules.CAP_SATS)
                    else dialog = ZapWalletDialog.ADD
                }
                Tonal(R.string.zap_wallet_out) { dialog = ZapWalletDialog.OUT }
                Tonal(R.string.zap_wallet_words) { dialog = ZapWalletDialog.WORDS }
            } else {
                Tonal(R.string.zap_wallet_create) {
                    run(R.string.zap_wallet_creating) { if (ZapWallet.create()) null else ZapWallet.Line(R.string.zap_wallet_failed) }
                }
            }
            Tonal(R.string.zap_wallet_restore) { dialog = ZapWalletDialog.RESTORE }
            if (on) Tonal(R.string.zap_wallet_mint) { dialog = ZapWalletDialog.MINT }
        }
    }

    val close = { dialog = null }
    when (dialog) {
        ZapWalletDialog.ADD -> AddDialog(onAdded = { sats -> dialog = null; status = context.getString(R.string.zap_wallet_add_done, sats) }, onClose = close)
        ZapWalletDialog.OUT -> OutDialog(onClose = close) { to, sats -> run(R.string.zap_wallet_out_sending) { ZapWallet.takeOut(to, sats) } }
        ZapWalletDialog.WORDS -> WordsDialog(close)
        ZapWalletDialog.RESTORE -> FieldDialog(
            title = R.string.zap_wallet_restore, body = stringResource(R.string.zap_wallet_restore_body, mint), label = R.string.zap_wallet_restore_field,
            confirm = R.string.zap_wallet_restore, start = "", secret = true, onClose = close,
        ) { typed -> run(R.string.zap_wallet_restoring) { ZapWallet.restore(typed) } }
        ZapWalletDialog.MINT -> FieldDialog(
            title = R.string.zap_wallet_mint, body = stringResource(R.string.zap_wallet_mint_body), label = null,
            confirm = R.string.zap_wallet_mint_use, start = ZapWallet.mint.value, secret = false, onClose = close,
        ) { typed -> run(R.string.zap_wallet_mint_checking) { ZapWallet.changeMint(typed) } }
        null -> {}
    }
}

/** Pick an amount, then pay its invoice from another wallet. The dialog closes when the sats are in. */
@Composable
private fun AddDialog(onAdded: (Long) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val offers = remember { ZapWalletRules.loads(ZapWallet.balance.value) }
    var sats by remember { mutableStateOf(offers.first()) }
    var asked by remember { mutableStateOf(false) }
    var load by remember { mutableStateOf<CashuWallet.Load?>(null) }
    var problem by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(asked) {
        if (!asked) return@LaunchedEffect
        val l = ZapWallet.load(sats)
        load = l
        if (l == null) { problem = R.string.zap_wallet_add_failed; asked = false; return@LaunchedEffect }
        while (!ZapWallet.loaded(l)) delay(3_000)
        onAdded(sats)
    }
    fun open(invoice: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("lightning:$invoice")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { problem = R.string.zap_wallet_add_no_app }
    }
    val l = load
    VelaDialog(
        onDismissRequest = onClose,
        title = stringResource(R.string.zap_wallet_add),
        confirmText = stringResource(if (l == null) R.string.zap_wallet_add_next else R.string.zap_wallet_add_open),
        onConfirm = { problem = null; if (l == null) asked = true else open(l.invoice) },
        dismissText = stringResource(R.string.zap_wallet_close),
        onDismiss = onClose,
    ) {
        when {
            l != null -> {
                Text(stringResource(R.string.zap_wallet_add_pay, l.sats))
                Spacer(Modifier.height(12.dp))
                Qr(l.invoice)
                Spacer(Modifier.height(12.dp))
                Tonal(R.string.zap_wallet_add_copy) { clipboard.setText(AnnotatedString(l.invoice)) }
            }
            asked -> Text(stringResource(R.string.zap_wallet_add_wait))
            else -> {
                Text(stringResource(R.string.zap_wallet_add_pick, ZapWalletRules.CAP_SATS))
                Spacer(Modifier.height(8.dp))
                offers.forEach { n -> SelectableRow(stringResource(R.string.settings_road_zap_sats, n), sats == n, { sats = n }) }
            }
        }
        problem?.let { Body(stringResource(it), MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun OutDialog(onClose: () -> Unit, onSend: (String, Long?) -> Unit) {
    var to by remember { mutableStateOf("") }
    var sats by remember { mutableStateOf("") }
    VelaDialog(
        onDismissRequest = onClose,
        title = stringResource(R.string.zap_wallet_out),
        confirmText = stringResource(R.string.zap_wallet_out_send),
        onConfirm = { onSend(to, sats.toLongOrNull()) },
        dismissText = stringResource(R.string.list_cancel),
        onDismiss = onClose,
    ) {
        Text(stringResource(R.string.zap_wallet_out_body))
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = to, onValueChange = { to = it.trim().take(120) }, singleLine = true,
            label = { Text(stringResource(R.string.settings_road_receive_field)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth().dpadHighlight().dpadFieldEscape(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = sats, onValueChange = { t -> sats = t.filter { it in '0'..'9' }.take(7) }, singleLine = true,
            label = { Text(stringResource(R.string.zap_wallet_out_amount)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth().dpadHighlight().dpadFieldEscape(),
        )
    }
}

/** The 12 words. The dialog stays out of screenshots and the recent apps picture. */
@Composable
private fun WordsDialog(onClose: () -> Unit) {
    var words by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) { words = ZapWallet.words()?.split(" ").orEmpty() }
    VelaDialog(
        onDismissRequest = onClose,
        title = stringResource(R.string.zap_wallet_words),
        confirmText = stringResource(R.string.zap_wallet_words_done),
        onConfirm = { if (words.isNotEmpty()) ZapWallet.setBackedUp(); onClose() },
        dismissText = stringResource(R.string.zap_wallet_close),
        onDismiss = onClose,
        secure = true,
    ) {
        Text(stringResource(R.string.zap_wallet_words_body))
        Spacer(Modifier.height(12.dp))
        words.forEachIndexed { i, w -> Text("${i + 1}. $w", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface) }
    }
}

/** One text field and a button. [secret] keeps what is typed out of screenshots and of what the
 *  keyboard learns. */
@Composable
private fun FieldDialog(title: Int, body: String, label: Int?, confirm: Int, start: String, secret: Boolean, onClose: () -> Unit, onDone: (String) -> Unit) {
    var draft by remember { mutableStateOf(start) }
    VelaDialog(
        onDismissRequest = onClose,
        title = stringResource(title),
        confirmText = stringResource(confirm),
        onConfirm = { onDone(draft) },
        dismissText = stringResource(R.string.list_cancel),
        onDismiss = onClose,
        secure = secret,
    ) {
        Text(body)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = draft, onValueChange = { draft = it.take(300) }, singleLine = !secret,
            label = label?.let { { Text(stringResource(it)) } },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (secret) KeyboardType.Password else KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth().dpadHighlight().dpadFieldEscape(),
        )
    }
}

/** [text] as a QR code: always dark on white, or many scanners do not read it. */
@Composable
private fun Qr(text: String) {
    val image = remember(text) {
        // Capitals make a smaller code, and an invoice reads the same in them.
        val m = QRCodeWriter().encode(text.uppercase(), BarcodeFormat.QR_CODE, 0, 0)
        val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(
        image, stringResource(R.string.zap_wallet_qr), filterQuality = FilterQuality.None,
        modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(1f).background(Color.White),
    )
}

@Composable
private fun Body(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun Tonal(text: Int, onClick: () -> Unit) {
    FilledTonalButton(modifier = Modifier.dpadHighlight(CircleShape), onClick = onClick) { Text(stringResource(text)) }
}
