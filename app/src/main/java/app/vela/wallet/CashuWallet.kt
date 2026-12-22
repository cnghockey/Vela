package app.vela.wallet

import app.vela.core.nostr.Npub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.cashudevkit.Amount
import org.cashudevkit.CurrencyUnit
import org.cashudevkit.FfiException
import org.cashudevkit.FinalizedMelt
import org.cashudevkit.MeltConfirmOutcome
import org.cashudevkit.PaymentMethod
import org.cashudevkit.PreparedMelt
import org.cashudevkit.QuoteState
import org.cashudevkit.SplitTarget
import org.cashudevkit.Wallet
import org.cashudevkit.WalletConfig
import org.cashudevkit.WalletStore
import org.cashudevkit.generateMnemonic
import org.cashudevkit.mnemonicToEntropy
import java.io.File
import java.io.FileOutputStream

/**
 * An ecash (Cashu) wallet at one [mint], with its 12 words and its coins in [dir]. Both ARE the
 * money: neither is ever logged, and nothing here deletes them.
 *
 * One call runs at a time, in a scope of its own: leaving a screen never cuts a payment. A payment
 * the system did cut is finished, or its sats given back, the next time the wallet opens.
 *
 * The library sets no time limit on the network: a mint that stopped answering held a call for eight
 * minutes in a test. So every step here has one. A cut step also leaves the library waiting: every
 * later call of the same wallet object hangs behind it, and 200 added sats stayed out of reach in a
 * test until the wallet was opened again ([live]). Opening finishes the cut step.
 *
 * [service] gives the wallet a Lightning address (npub.cash) and keeps payments to it until the
 * wallet collects them, so a zap arrives while the phone is off.
 */
class CashuWallet(private val dir: File, val mint: String, private val service: String) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var wallet: Wallet? = null
    /** A call got no answer in time, so this wallet object answers no other. */
    private var stuck = false

    /** The wallet's Lightning address, once the service confirmed that it pays into [mint]. */
    @Volatile var address: String? = null
        private set

    val exists: Boolean get() = File(dir, WORDS).isFile

    /** Blocking: the 12 words that bring the sats back at this mint. */
    fun words(): String = File(dir, WORDS).readText().trim()

    /** Blocking: keep [words], or 12 new ones, for a wallet that has none yet. */
    @Synchronized
    fun create(words: String? = null) {
        if (exists) return
        val keep = words ?: generateMnemonic()
        dir.mkdirs()
        val part = File(dir, "$WORDS.part")
        FileOutputStream(part).use { it.write(keep.toByteArray()); it.fd.sync() }
        check(part.renameTo(File(dir, WORDS))) { "the words were not saved" }
    }

    suspend fun balance(): Long = run { it.sats() }

    /** What [sync] found: [received] sats came in, [balance] is in the wallet now. */
    class Synced(val received: Long, val balance: Long)

    /** Finish what was cut, set the address up, and collect what was paid in: sats the driver
     *  added and zaps from other drivers. A part that gets no answer waits for the next call. */
    suspend fun sync(): Synced = run { w ->
        settle(w)
        val before = w.sats()
        quiet(SLOW_MS) { w.mintUnissuedQuotes() }
        if (address == null) address = quiet { register(w) }
        if (address != null) quiet(SLOW_MS) { w.claimNpubcashQuotes() }
        val now = w.sats()
        Synced(maxOf(0, now - before), now)
    }

    /** An invoice the driver pays from another wallet to add [sats]. */
    class Load(val id: String, val invoice: String, val sats: Long)

    /** Null when the mint gives no invoice. */
    suspend fun load(sats: Long): Load? = run { w ->
        quiet { w.mintQuote(PaymentMethod.Bolt11, sats.amount(), null, null) }?.let { Load(it.id, it.request, sats) }
    }

    /** True once the sats of [load] are in the wallet. */
    suspend fun loaded(load: Load): Boolean = run { w ->
        when (quiet { w.checkMintQuote(load.id).state }) {
            QuoteState.PAID -> quiet(SLOW_MS) { w.mint(load.id, SplitTarget.None, null) } != null
            QuoteState.ISSUED -> true
            else -> false
        }
    }

    /** What a payment would take: at most [fee] on top of the amount, and [missing] more sats than
     *  the wallet holds (0 when it holds enough). */
    data class Cost(val fee: Long, val missing: Long)

    /** The cost of paying [invoice], or null when the mint gives no quote. Moves no money. */
    suspend fun cost(invoice: String): Cost? = run { w ->
        val q = quiet { w.meltQuote(PaymentMethod.Bolt11, invoice, null, null) } ?: return@run null
        val fee = q.feeReserve.value.toLong()
        val missing = q.amount.value.toLong() + fee - w.sats()
        if (missing > 0) return@run Cost(fee, missing)
        // A mint can also charge for each coin: known only once the coins are picked.
        val p = quiet { w.prepareMelt(q.id) } ?: return@run Cost(fee, 1)
        p.use { val worst = it.worstFee(); it.cancel(); Cost(worst, 0) }
    }

    sealed interface Pay {
        /** Paid. [feeSats] is what left the balance on top of the amount. */
        data class Paid(val feeSats: Long, val preimage: String?) : Pay
        /** Nothing was paid. [why] is for the log. */
        data class Refused(val why: String) : Pay
        /** No answer in time: it may have been paid. The wallet finds out at the next [sync]. */
        data object Unknown : Pay
    }

    /** Pay [invoice], which must be for exactly [sats], when it can cost no more than [maxFee]. */
    suspend fun pay(invoice: String, sats: Long, maxFee: Long): Pay = run { w ->
        val before = w.sats()
        val quote = quiet { w.meltQuote(PaymentMethod.Bolt11, invoice, null, null) } ?: return@run Pay.Refused("no quote")
        if (quote.amount.value.toLong() != sats) return@run Pay.Refused("the quote is for another amount")
        val prepared = quiet { w.prepareMelt(quote.id) } ?: return@run Pay.Refused("not enough sats")
        prepared.use { p ->
            if (p.worstFee() > maxFee) {
                quiet { p.cancel() }
                return@run Pay.Refused("the fee is over the limit")
            }
            var refused = false
            val done = limited(SLOW_MS) { try { confirm(p) } catch (e: FfiException) { refused = true; null } }
            val now = live()
            val state = done?.state ?: quiet { now.checkMeltQuoteStatus(quote.id).state }
            settle(now)
            when {
                state == QuoteState.PAID -> Pay.Paid(before - now.sats() - sats, done?.preimage)
                // Without an answer to the payment itself, "unpaid" can still turn into "paid".
                state == QuoteState.UNPAID && refused -> Pay.Refused("the payment failed")
                else -> Pay.Unknown
            }
        }
    }

    /** Ask the mint for every coin the words made there: a new phone, or a restored wallet. The
     *  balance after it, or null when the mint did not answer. */
    suspend fun restore(): Long? = run { w -> quiet(SLOW_MS) { w.restore(); w.sats() } }

    /** True when the wallet's [mint] can do what a zap wallet needs, and the address service pays
     *  into it. Points the service at this mint. */
    suspend fun usable(): Boolean = run { w ->
        quiet {
            val n = w.fetchMintInfo()?.nuts ?: return@quiet false
            fun sat(units: List<CurrencyUnit>) = CurrencyUnit.Sat in units
            if (n.nut04.disabled || n.nut05.disabled || !n.nut20Supported || !sat(n.mintUnits) || !sat(n.meltUnits)) return@quiet false
            address = register(w)
            address != null
        } ?: false
    }

    /** Point the address service at this wallet's mint again. */
    suspend fun register(): Boolean = run { w -> address = quiet { register(w) }; address != null }

    /** Let go of the coin store. The wallet opens again at the next call. */
    suspend fun close() = lock.withLock {
        wallet?.let { if (!stuck) it.flushRateLimits(); it.close() }
        wallet = null
    }

    private suspend fun <T> run(block: suspend (Wallet) -> T): T =
        scope.async { lock.withLock { block(live()) } }.await()

    /** The open wallet: a new one at first, and after a call that got no answer. */
    private suspend fun live(): Wallet {
        wallet?.let { if (!stuck) return it; it.close() }
        stuck = false
        val w = Wallet(mint, CurrencyUnit.Sat, words(), WalletStore.Sqlite(File(dir, "wallet.db").path), WalletConfig(targetProofCount = null))
        wallet = w
        settle(w)
        return w
    }

    /** Finish a payment or a receipt that was cut in the middle. */
    private suspend fun settle(w: Wallet) {
        quiet { w.recoverIncompleteSagas() }
        quiet { w.finalizePendingMelts() }
    }

    /** The service keeps its OWN default mint when ours is down or refused, and the library says
     *  nothing: the zaps would go to another mint. So the answer is read back, and must match. */
    private suspend fun register(w: Wallet): String? {
        w.enableNpubcash(service)
        val who = w.getNpubcashUserInfo()
        if (who.mintUrl?.trimEnd('/') != mint.trimEnd('/') || !who.lockQuote) return null
        return Npub.encode(who.pubkey.takeLast(64))?.let { "$it@${service.removePrefix("https://")}" }
    }

    private suspend fun confirm(p: PreparedMelt): FinalizedMelt = when (val o = p.confirmPreferAsync()) {
        is MeltConfirmOutcome.Paid -> o.finalized
        is MeltConfirmOutcome.Pending -> o.pending.wait()
    }

    private fun PreparedMelt.worstFee(): Long = feeReserve().value.toLong() + totalFee().value.toLong()
    private suspend fun Wallet.sats(): Long = totalBalance().value.toLong()
    private fun Long.amount() = Amount(toULong())

    /** [block], or null when the mint, the service or the network fails or takes over [ms]. */
    private suspend fun <T> quiet(ms: Long = CALL_MS, block: suspend () -> T): T? =
        limited(ms) { try { block() } catch (e: FfiException) { null } }

    /** [block], or null after [ms], and at once when an earlier call is still without its answer. */
    private suspend fun <T> limited(ms: Long, block: suspend () -> T?): T? {
        if (stuck) return null
        var ended = false
        return withTimeoutOrNull(ms) { block().also { ended = true } }.also { if (!ended) stuck = true }
    }

    companion object {
        private const val WORDS = "words"
        private const val CALL_MS = 20_000L
        private const val SLOW_MS = 60_000L

        /** True when [words] are 12 real words with a right checksum. */
        fun validWords(words: String): Boolean = try { mnemonicToEntropy(words); true } catch (e: FfiException) { false }
    }
}
