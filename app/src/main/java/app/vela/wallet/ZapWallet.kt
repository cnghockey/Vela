package app.vela.wallet

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.mutableStateOf
import app.vela.R
import app.vela.core.data.ZapWalletRules
import app.vela.core.nostr.Zap
import app.vela.ui.RoadReport
import app.vela.ui.RoadZap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.io.File

/**
 * This phone's zap wallet: the [CashuWallet] in use, what the screens show of it, and what the
 * settings can do with it. Its files are in the app's no-backup folder, so a device transfer does
 * not carry the sats: the 12 words do.
 *
 * Each action runs to its end when the screen that asked goes away, and none of them throws: on a
 * phone where the wallet's native library does not load, an action fails and the app goes on.
 */
object ZapWallet {
    /** True when this phone has a zap wallet. */
    val on = mutableStateOf(false)

    /** The balance the wallet last had, kept so a drive knows it before the wallet opens. */
    val balance = mutableStateOf(0L)

    val mint = mutableStateOf(ZapWalletRules.DEFAULT_MINT)

    /** The wallet's own Lightning address, null until the address service gave it. */
    val address = mutableStateOf<String?>(null)

    /** True once the driver said the 12 words are written down. */
    val backedUp = mutableStateOf(false)

    /** The wallet's library is in the app for arm64 phones only (app/build.gradle.kts). */
    val supported: Boolean get() = Build.SUPPORTED_ABIS?.firstOrNull() == "arm64-v8a"

    private lateinit var app: Context
    private lateinit var http: OkHttpClient
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var wallet: CashuWallet? = null

    fun init(context: Context, client: OkHttpClient) {
        app = context.applicationContext
        http = client
        val p = prefs()
        mint.value = p.getString(KEY_MINT, null) ?: ZapWalletRules.DEFAULT_MINT
        // The files decide: settings without them must not show a wallet that is not there.
        wallet = p.getString(KEY_DIR, null)?.takeIf { supported }?.let { at(it, mint.value) }?.takeIf { it.exists }
        on.value = wallet != null
        balance.value = if (on.value) p.getLong(KEY_BALANCE, 0) else 0
        address.value = p.getString(KEY_ADDRESS, null)?.takeIf { on.value }
        backedUp.value = on.value && p.getBoolean(KEY_BACKED_UP, false)
    }

    /** A line for the screen: what an action did. */
    class Line(@StringRes val text: Int, vararg val args: Any) {
        fun read(context: Context): String = context.getString(text, *args)
    }

    /** Make the wallet when there is none. False when that failed. */
    suspend fun create(): Boolean = locked(false) {
        if (wallet == null) newDir().let { dir -> use(dir, at(dir, mint.value).apply { create() }) }
        true
    }

    /** [create] and the first [sync], for a page that does not wait. */
    fun start() { scope.launch { if (create()) sync() } }

    /** Collect the sats that were paid in, and publish the wallet's address for zaps when the
     *  driver never chose one. The sats that came in. */
    suspend fun sync(): Long = act(0L) { w ->
        val s = w.sync()
        show(w)
        val now = RoadZap.receive.value
        // The published address of an earlier wallet of this phone moves with it.
        val mine = if (now == null) !RoadZap.receiveDeclined(app) else now == prefs().getString(KEY_PUBLISHED, null)
        if (mine && RoadReport.on.value && now != w.address) publish(w)
        s.received
    }

    /** Make the wallet's address the one other drivers zap. False when no relay took it. */
    suspend fun publishAddress(): Boolean = act(false) { publish(it) }

    private fun publish(w: CashuWallet): Boolean {
        val a = w.address ?: return false
        if (!RoadZap.publish(app, http, a)) return false
        prefs().edit().putString(KEY_PUBLISHED, a).apply()
        return true
    }

    /** An invoice that adds [sats], or null when the mint gives none for exactly that amount. */
    suspend fun load(sats: Long): CashuWallet.Load? = act(null) { w ->
        w.load(sats)?.takeIf { Zap.checkInvoice(it.invoice, sats * 1000) != null }
    }

    /** True once the sats of [load] are in the wallet. */
    suspend fun loaded(load: CashuWallet.Load): Boolean = act(false) { w -> w.loaded(load).also { if (it) show(w) } }

    /** Pay the zap [ready] holds, for [sats]. */
    suspend fun payZap(ready: Zap.Prepared.Ready, sats: Long): Zap.Result = act<Zap.Result>(Zap.Result.NoAnswer) { w ->
        val r = w.pay(ready.invoice, sats, ZapWalletRules.maxFee(sats))
        show(w)
        when (r) {
            is CashuWallet.Pay.Paid -> Zap.Result.Paid(Zap.proves(ready.checked, r.preimage))
            is CashuWallet.Pay.Refused -> Zap.Result.Failed(r.why)
            CashuWallet.Pay.Unknown -> Zap.Result.NoAnswer
        }
    }

    /** Send [sats] to the Lightning address [to], or everything the fee allows when it is null. */
    suspend fun takeOut(to: String, sats: Long?): Line = act(Line(R.string.zap_wallet_failed)) { w ->
        if (Zap.payUrl(to) == null) return@act Line(R.string.zap_wallet_out_bad)
        var n = sats ?: (w.balance() - ZapWalletRules.FEE_SATS)
        // "Everything" needs the fee the mint holds back, which it only tells for an invoice: the
        // next try leaves out what was missing.
        for (i in 1..5) {
            if (n <= 0) return@act Line(R.string.zap_wallet_out_empty)
            val invoice = Zap.plainInvoice(http, to, n) ?: return@act Line(R.string.zap_wallet_out_no_invoice)
            val cost = w.cost(invoice) ?: return@act Line(R.string.zap_wallet_out_no_invoice)
            if (cost.missing > 0) {
                if (sats != null) return@act Line(R.string.zap_wallet_out_short, w.balance(), n, cost.fee)
                n -= cost.missing
                continue
            }
            if (cost.fee > ZapWalletRules.maxFee(n)) return@act Line(R.string.zap_wallet_out_fee, cost.fee)
            val r = w.pay(invoice, n, ZapWalletRules.maxFee(n))
            show(w)
            return@act when (r) {
                is CashuWallet.Pay.Paid -> Line(R.string.zap_wallet_out_sent, n, r.feeSats)
                is CashuWallet.Pay.Refused -> Line(R.string.zap_wallet_out_refused)
                CashuWallet.Pay.Unknown -> Line(R.string.zap_wallet_out_unknown)
            }
        }
        Line(R.string.zap_wallet_failed)
    }

    /** Use the mint at [typed], when the wallet is empty and that mint and the address service can
     *  do what zaps need. Sats left at the old mint come back with it. */
    suspend fun changeMint(typed: String): Line = act(Line(R.string.zap_wallet_failed)) { w ->
        val url = ZapWalletRules.mintUrl(typed) ?: return@act Line(R.string.zap_wallet_mint_bad)
        if (url == mint.value) return@act Line(R.string.zap_wallet_mint_same)
        if (!empty(w)) return@act Line(R.string.zap_wallet_not_empty)
        w.close()
        val next = at(prefs().getString(KEY_DIR, null)!!, url)
        if (!runCatching { next.usable() }.getOrDefault(false)) {
            next.close()
            w.register()
            return@act Line(R.string.zap_wallet_mint_refused)
        }
        next.restore()
        prefs().edit().putString(KEY_MINT, url).commit()
        wallet = next
        mint.value = url
        show(next)
        Line(R.string.zap_wallet_mint_changed)
    }

    /** Replace an empty wallet, or none, by the one the 12 words in [typed] open at this mint. The
     *  old one's files stay on the phone. */
    suspend fun restore(typed: String): Line = locked(Line(R.string.zap_wallet_failed)) {
        val words = ZapWalletRules.words(typed)?.takeIf(CashuWallet::validWords) ?: return@locked Line(R.string.zap_wallet_restore_bad)
        val old = wallet
        if (old != null && !empty(old)) return@locked Line(R.string.zap_wallet_not_empty)
        val dir = newDir()
        val next = at(dir, mint.value).apply { create(words) }
        val sats = next.restore()
        if (sats == null) {
            next.close()
            return@locked Line(R.string.zap_wallet_restore_silent)
        }
        old?.close()
        use(dir, next)
        setBackedUp()
        show(next)
        Line(R.string.zap_wallet_restored, sats)
    }

    /** The 12 words, for the backup page. */
    suspend fun words(): String? = act(null) { it.words() }

    fun setBackedUp() {
        backedUp.value = true
        prefs().edit().putBoolean(KEY_BACKED_UP, true).apply()
    }

    /** Collects first, so that a zap on its way is counted. */
    private suspend fun empty(w: CashuWallet): Boolean {
        val sats = w.sync().balance
        show(w)
        return sats <= ZapWalletRules.EMPTY_SATS
    }

    private fun newDir() = System.currentTimeMillis().toString()
    private fun at(dir: String, mint: String) = CashuWallet(File(app.noBackupFilesDir, "zap_wallets/$dir"), mint, ZapWalletRules.ADDRESS_SERVICE)

    /** [w], whose files are in [dir], is the wallet from now on. */
    private fun use(dir: String, w: CashuWallet) {
        prefs().edit().putString(KEY_DIR, dir).remove(KEY_BALANCE).remove(KEY_ADDRESS).remove(KEY_BACKED_UP).commit()
        wallet = w
        balance.value = 0
        address.value = null
        backedUp.value = false
        on.value = true
    }

    private suspend fun show(w: CashuWallet) {
        balance.value = w.balance()
        w.address?.let { address.value = it }
        prefs().edit().putLong(KEY_BALANCE, balance.value).putString(KEY_ADDRESS, address.value).apply()
    }

    private suspend fun <T> act(failed: T, block: suspend (CashuWallet) -> T): T = locked(failed) { wallet?.let { block(it) } ?: failed }

    private suspend fun <T> locked(failed: T, block: suspend () -> T): T = scope.async {
        lock.withLock {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // The name only: a message can carry an invoice or an address.
                Log.w("VelaZapWallet", "failed: ${e.javaClass.name}")
                failed
            }
        }
    }.await()

    private fun prefs() = app.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY_DIR = "zap_wallet_dir"
    private const val KEY_MINT = "zap_wallet_mint"
    private const val KEY_BALANCE = "zap_wallet_balance"
    private const val KEY_ADDRESS = "zap_wallet_address"
    private const val KEY_BACKED_UP = "zap_wallet_backed_up"
    private const val KEY_PUBLISHED = "zap_wallet_published"
}
