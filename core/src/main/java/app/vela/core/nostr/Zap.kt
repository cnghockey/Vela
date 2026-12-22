package app.vela.core.nostr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * A NIP-57 zap of one event, paid by the built-in zap wallet or through Nostr Wallet Connect. The steps: the author's profile
 * gives a Lightning address, its LNURL-pay endpoint gives a callback, the callback gives an
 * invoice for a signed zap request, and the wallet pays that invoice. The invoice is paid only
 * when it is a mainnet invoice for exactly the amount asked.
 *
 * Its description hash is NOT a condition. Measured on 2026-12-21 against 26 providers: Wallet
 * of Satoshi, Minibits, Zeus, npub.cash, npubx.cash and Yakihonne send no description hash, and
 * Primal sends one that is not the hash of the zap request. The hash protects no sats: the
 * recipient's own server makes the invoice either way. The amount is what protects the payer.
 */
object Zap {
    const val KIND_REQUEST = 9734
    private const val MAX_BODY = 64 * 1024L
    private val json = Json { ignoreUnknownKeys = true }
    private val ADDRESS = Regex("^[a-z0-9._+-]+@[a-z0-9-]+(\\.[a-z0-9-]+)+$")

    sealed interface Result {
        /** The wallet paid. [proven] when its preimage hashes to the invoice's payment hash. */
        data class Paid(val proven: Boolean) : Result
        /** The author has no Lightning address, or one that does not take this amount. */
        data object NoAddress : Result
        /** Nothing was paid. [why] is for the log. */
        data class Failed(val why: String) : Result
        /** The wallet got the request and did not answer in time: it may have paid. */
        data object NoAnswer : Result
    }

    /** The LNURL-pay URL of the Lightning address [address] (LUD-16), or null when it is not one. */
    fun payUrl(address: String): HttpUrl? {
        val a = address.trim().lowercase()
        if (!ADDRESS.matches(a)) return null
        return "https://${a.substringAfter('@')}/.well-known/lnurlp/${a.substringBefore('@')}".toHttpUrlOrNull()
    }

    /** The Lightning address in a kind 0 profile, or null. */
    fun address(profile: NostrEvent): String? {
        if (profile.kind != 0) return null
        val o = runCatching { json.parseToJsonElement(profile.content) as? JsonObject }.getOrNull() ?: return null
        return (o["lud16"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** The content of the kind 0 profile a road-report key publishes: its Lightning address
     *  [address] and nothing else, or an empty profile when [address] is null. */
    fun profileContent(address: String?): String =
        kotlinx.serialization.json.buildJsonObject { if (address != null) put("lud16", JsonPrimitive(address)) }.toString()

    enum class AddressCheck { ZAPS, PAYMENTS, NONE }

    /** Blocking: what the Lightning address [address] answers: zaps, plain payments, or nothing
     *  usable. Moves no money. */
    fun checkAddress(http: OkHttpClient, address: String): AddressCheck {
        val url = payUrl(address) ?: return AddressCheck.NONE
        val pay = getJson(web(http), url)?.let(::readPayInfo) ?: return AddressCheck.NONE
        return if (pay.zaps) AddressCheck.ZAPS else AddressCheck.PAYMENTS
    }

    /** What an LNURL-pay endpoint offers. [zaps] when it takes NIP-57 zap requests. */
    class PayInfo(val callback: HttpUrl, val minMsat: Long, val maxMsat: Long, val metadata: String, val zaps: Boolean)

    /** [o] read as an LNURL-pay answer (LUD-06), or null when it is not one or its callback is
     *  not https. */
    fun readPayInfo(o: JsonObject): PayInfo? {
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (str("tag") != "payRequest") return null
        val callback = str("callback")?.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return null
        val min = (o["minSendable"] as? JsonPrimitive)?.longOrNull ?: return null
        val max = (o["maxSendable"] as? JsonPrimitive)?.longOrNull ?: return null
        if (min <= 0 || max < min) return null
        val metadata = str("metadata") ?: return null
        val zaps = (o["allowsNostr"] as? JsonPrimitive)?.booleanOrNull == true &&
            str("nostrPubkey")?.let { Hex.decode(it)?.size == 32 } == true
        return PayInfo(callback, min, max, metadata, zaps)
    }

    /** The signed zap request for [amountMsat] to [recipient] for the event [eventId] of
     *  [eventKind]; the recipient's server publishes its receipt to [relays]. */
    fun request(secret: ByteArray, recipient: String, eventId: String, eventKind: Int, amountMsat: Long, relays: List<String>, createdAt: Long): NostrEvent? =
        NostrEvent.signed(
            secret, createdAt, KIND_REQUEST,
            listOf(
                listOf("relays") + relays,
                listOf("amount", amountMsat.toString()),
                listOf("p", recipient),
                listOf("e", eventId),
                listOf("k", eventKind.toString()),
            ),
            "",
        )

    /** The callback URL asking for an invoice of [amountMsat], with the zap request [zapRequest]
     *  when the endpoint takes zaps. */
    fun invoiceUrl(info: PayInfo, amountMsat: Long, zapRequest: String?): HttpUrl =
        info.callback.newBuilder()
            .addQueryParameter("amount", amountMsat.toString())
            .apply { if (zapRequest != null) addQueryParameter("nostr", zapRequest) }
            .build()

    /** [invoice] read, when it is safe to pay for [amountMsat]: a mainnet invoice for exactly
     *  that amount. Null otherwise. */
    fun checkInvoice(invoice: String, amountMsat: Long): Bolt11.Invoice? {
        val inv = Bolt11.parse(invoice) ?: return null
        if (inv.network != "bc" || inv.amountMsat != amountMsat) return null
        return inv
    }

    /** True when [preimage] (hex) hashes to [inv]'s payment hash. */
    fun proves(inv: Bolt11.Invoice, preimage: String?): Boolean {
        val p = preimage?.trim()?.lowercase()?.let(Hex::decode)?.takeIf { it.size == 32 } ?: return false
        return MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(p), inv.paymentHash)
    }

    /** A zap up to the point of paying: [Ready] holds a checked invoice, [Stopped] why there is
     *  none. Nothing has been paid in either case. */
    sealed interface Prepared {
        /** [info] is the connected wallet's, null when the built-in wallet pays. */
        class Ready(val invoice: String, val checked: Bolt11.Invoice, val info: WalletConnect.Info?) : Prepared
        class Stopped(val result: Result) : Prepared
    }

    /**
     * Blocking: everything before the payment of a zap of [eventId] (of [eventKind], by
     * [recipient]) for [amountMsat], signed by [secret], to be paid by [wallet], or by the
     * built-in wallet when it is null. [relays] are asked for the recipient's profile and named
     * for the receipt. Moves no money.
     */
    fun prepare(
        http: OkHttpClient, relays: List<String>, secret: ByteArray, recipient: String, eventId: String, eventKind: Int,
        amountMsat: Long, wallet: WalletConnect.Connection?,
    ): Prepared {
        fun stop(r: Result) = Prepared.Stopped(r)
        val info = wallet?.let { WalletConnect.info(http, it) ?: return stop(Result.Failed("no wallet info event")) }
        if (info?.canPay == false) return stop(Result.Failed("the wallet does not offer pay_invoice"))
        val profile = NostrRelays.fetch(http, relays, listOf(NostrRelays.authorsFilter(0, listOf(recipient))))
            .filter { it.pubkey == recipient && it.kind == 0 }
            .sortedByDescending { it.createdAt }
            .firstOrNull { NostrEvent.verify(it) } ?: return stop(Result.NoAddress)
        val url = address(profile)?.let(::payUrl) ?: return stop(Result.NoAddress)
        val web = web(http)
        val pay = getJson(web, url)?.let(::readPayInfo) ?: return stop(Result.NoAddress)
        if (amountMsat < pay.minMsat || amountMsat > pay.maxMsat) return stop(Result.NoAddress)
        val zapRequest = if (pay.zaps) {
            request(secret, recipient, eventId, eventKind, amountMsat, relays, System.currentTimeMillis() / 1000)?.toJson()?.toString()
                ?: return stop(Result.Failed("could not sign the zap request"))
        } else null
        val answer = getJson(web, invoiceUrl(pay, amountMsat, zapRequest)) ?: return stop(Result.Failed("no invoice"))
        val pr = (answer["pr"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return stop(Result.Failed("no invoice in the answer"))
        val inv = checkInvoice(pr, amountMsat) ?: return stop(Result.Failed("the invoice is not for the amount asked"))
        return Prepared.Ready(pr, inv, info)
    }

    /** Blocking: an invoice of [sats] from the Lightning address [address], checked to be for that
     *  amount, or null. No zap request goes with it: this is a plain payment. Moves no money. */
    fun plainInvoice(http: OkHttpClient, address: String, sats: Long): String? {
        val web = web(http)
        val pay = payUrl(address)?.let { getJson(web, it) }?.let(::readPayInfo) ?: return null
        val msat = sats * 1000
        if (msat < pay.minMsat || msat > pay.maxMsat) return null
        val pr = (getJson(web, invoiceUrl(pay, msat, null))?.get("pr") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        return pr.takeIf { checkInvoice(it, msat) != null }
    }

    /** Blocking: the connected [wallet] pays the invoice [ready] holds. */
    fun pay(http: OkHttpClient, wallet: WalletConnect.Connection, ready: Prepared.Ready): Result =
        when (val r = WalletConnect.payInvoice(http, wallet, ready.info ?: return Result.Failed("no wallet info"), ready.invoice)) {
            is WalletConnect.PayResult.Paid -> Result.Paid(proves(ready.checked, r.preimage))
            is WalletConnect.PayResult.Failed -> Result.Failed("wallet: ${r.code}")
            WalletConnect.PayResult.NotSent -> Result.Failed("no relay took the request")
            WalletConnect.PayResult.NoAnswer -> Result.NoAnswer
        }

    /** The client for LNURL calls: a 10 s limit per call, and no redirect from https to http. */
    private fun web(http: OkHttpClient): OkHttpClient =
        http.newBuilder().followSslRedirects(false).callTimeout(10, TimeUnit.SECONDS).build()

    private fun getJson(web: OkHttpClient, url: HttpUrl): JsonObject? = runCatching {
        web.newCall(Request.Builder().url(url).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build()).execute().use { r ->
            if (!r.isSuccessful) return null
            val src = r.body.source()
            if (src.request(MAX_BODY + 1)) return null
            json.parseToJsonElement(src.buffer.readUtf8()) as? JsonObject
        }
    }.getOrNull()
}
