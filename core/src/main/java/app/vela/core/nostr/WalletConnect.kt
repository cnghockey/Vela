package app.vela.core.nostr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import java.net.URLDecoder

/**
 * Nostr Wallet Connect (NIP-47), only as far as a zap needs: read a connection string, read the
 * wallet's info event, ask it to pay one invoice and read its answer. NIP-44 when the wallet names
 * it, NIP-04 when its info event names no encryption, as the NIP says.
 */
object WalletConnect {
    const val KIND_INFO = 13194
    const val KIND_REQUEST = 23194
    const val KIND_RESPONSE = 23195

    /** How long a payment may take before the answer counts as missing. */
    const val ANSWER_TIMEOUT_MS = 45_000L

    private val json = Json { ignoreUnknownKeys = true }

    /** A wallet connection. The [secret] can spend from the wallet up to the budget the wallet
     *  gave it: [toString] leaves it out. */
    class Connection(val walletPubkey: String, val relays: List<String>, val secret: ByteArray) {
        val clientPubkey: String = Hex.encode(Schnorr.publicKey(secret)!!)
        override fun toString() = "WalletConnect(${relays.joinToString()})"
    }

    /** [uri] read as a `nostr+walletconnect://` string, or null when any part is missing or bad.
     *  Only `wss://` relays are kept. */
    fun parse(uri: String): Connection? {
        val s = uri.trim()
        val rest = listOf("nostr+walletconnect://", "nostrwalletconnect://", "nostr+walletconnect:")
            .firstOrNull { s.startsWith(it, ignoreCase = true) }?.let { s.substring(it.length) } ?: return null
        val pub = rest.substringBefore('?').trimEnd('/').lowercase()
        val pubBytes = Hex.decode(pub)?.takeIf { it.size == 32 } ?: return null
        val params = rest.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.mapNotNull { p ->
            runCatching { URLDecoder.decode(p.substringBefore('='), "UTF-8") to URLDecoder.decode(p.substringAfter('=', ""), "UTF-8") }.getOrNull()
        }
        val relays = params.filter { it.first == "relay" }.map { it.second.trim() }
            .filter { it.startsWith("wss://", ignoreCase = true) && it.length > 6 }.distinct()
        val secret = params.firstOrNull { it.first == "secret" }?.second?.trim()?.lowercase()?.let(Hex::decode) ?: return null
        if (relays.isEmpty() || !Schnorr.validSecret(secret)) return null
        // The wallet key must be a point on the curve, or nothing can be encrypted to it.
        if (Schnorr.sharedX(secret, pubBytes) == null) return null
        return Connection(pub, relays, secret)
    }

    enum class Encryption(val tag: String) { NIP44("nip44_v2"), NIP04("nip04") }

    /** What a wallet's info event offers. [encryption] is null when it names no scheme this
     *  code has. */
    class Info(val methods: Set<String>, val encryption: Encryption?) {
        val canPay get() = "pay_invoice" in methods && encryption != null
    }

    /** [e] read as the info event of [conn]'s wallet, or null when it is not one. */
    fun readInfo(conn: Connection, e: NostrEvent): Info? {
        if (e.kind != KIND_INFO || e.pubkey != conn.walletPubkey) return null
        val methods = e.content.split(' ', '\n', '\t', ',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val schemes = e.tag("encryption")?.split(' ')?.map { it.trim() }?.toSet()
        val enc = when {
            schemes == null -> Encryption.NIP04
            Encryption.NIP44.tag in schemes -> Encryption.NIP44
            Encryption.NIP04.tag in schemes -> Encryption.NIP04
            else -> null
        }
        return Info(methods, enc)
    }

    /** Blocking: the newest signed info event of [conn]'s wallet, read, or null when its relays
     *  have none. */
    fun info(http: OkHttpClient, conn: Connection): Info? =
        NostrRelays.fetch(http, conn.relays, listOf(NostrRelays.authorsFilter(KIND_INFO, listOf(conn.walletPubkey))))
            .filter { it.pubkey == conn.walletPubkey }
            .sortedByDescending { it.createdAt }
            .firstOrNull { NostrEvent.verify(it) }
            ?.let { readInfo(conn, it) }

    /** The signed request asking [conn]'s wallet to pay [invoice]. Its `expiration` tells the
     *  wallet to drop it after [expiration] (seconds), so a late wallet never pays. */
    fun payRequest(conn: Connection, enc: Encryption, invoice: String, createdAt: Long, expiration: Long): NostrEvent? {
        val body = buildJsonObject {
            put("method", "pay_invoice")
            putJsonObject("params") { put("invoice", invoice) }
        }.toString()
        val content = encrypt(conn, enc, body) ?: return null
        val tags = buildList {
            add(listOf("p", conn.walletPubkey))
            add(listOf("expiration", expiration.toString()))
            if (enc == Encryption.NIP44) add(listOf("encryption", Encryption.NIP44.tag))
        }
        return NostrEvent.signed(conn.secret, createdAt, KIND_REQUEST, tags, content)
    }

    /** A wallet's answer. [errorCode] set means it did not pay. */
    class Response(val resultType: String?, val errorCode: String?, val errorMessage: String?, val preimage: String?)

    /** [e] read as the wallet's signed answer to [requestId], or null when it is not one. */
    fun readResponse(conn: Connection, requestId: String, e: NostrEvent): Response? {
        if (e.kind != KIND_RESPONSE || e.pubkey != conn.walletPubkey) return null
        if (e.tags.none { it.size >= 2 && it[0] == "e" && it[1] == requestId }) return null
        if (!NostrEvent.verify(e)) return null
        val text = decrypt(conn, e.content) ?: return null
        val o = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val error = o["error"] as? JsonObject
        val result = o["result"] as? JsonObject
        return Response(o.str("result_type"), error?.let { it.str("code") ?: "OTHER" }, error?.str("message"), result?.str("preimage"))
    }

    sealed interface PayResult {
        /** The wallet says it paid; [preimage] is its proof, when it gave one. */
        data class Paid(val preimage: String?) : PayResult
        /** The wallet answered that it did not pay. */
        data class Failed(val code: String, val message: String?) : PayResult
        /** No relay took the request: the wallet never saw it, so nothing was paid. */
        data object NotSent : PayResult
        /** Sent, and no answer came in time: the payment may or may not have happened. */
        data object NoAnswer : PayResult
    }

    /** Blocking: ask [conn]'s wallet to pay [invoice] and wait for its answer. */
    fun payInvoice(http: OkHttpClient, conn: Connection, info: Info, invoice: String, timeoutMs: Long = ANSWER_TIMEOUT_MS): PayResult {
        val enc = info.encryption ?: return PayResult.NotSent
        val now = System.currentTimeMillis() / 1000
        val request = payRequest(conn, enc, invoice, now, now + timeoutMs / 1000 + 5) ?: return PayResult.NotSent
        val filter = NostrRelays.authorsFilter(KIND_RESPONSE, listOf(conn.walletPubkey), "e", listOf(request.id))
        val x = NostrRelays.exchange(http, conn.relays, filter, request, timeoutMs) { readResponse(conn, request.id, it) }
        return outcome(x.answer, x.sent, x.refused)
    }

    /** What an exchange means for the money: the wallet's [answer] when one came; with none,
     *  nothing was paid only when the request reached no relay, or every relay it reached said
     *  no. A relay that took it and then went quiet leaves the payment unknown. */
    internal fun outcome(answer: Response?, sent: Int, refused: Int): PayResult = when {
        answer != null && answer.errorCode != null -> PayResult.Failed(answer.errorCode, answer.errorMessage)
        answer != null -> PayResult.Paid(answer.preimage)
        sent == 0 || refused == sent -> PayResult.NotSent
        else -> PayResult.NoAnswer
    }

    internal fun encrypt(conn: Connection, enc: Encryption, text: String): String? {
        val walletKey = Hex.decode(conn.walletPubkey) ?: return null
        return when (enc) {
            Encryption.NIP44 -> Nip44.conversationKey(conn.secret, walletKey)?.let { Nip44.encrypt(text, it) }
            Encryption.NIP04 -> Nip04.encrypt(text, conn.secret, walletKey)
        }
    }

    /** A wallet answers in the scheme of the request; a NIP-04 payload is the one with `?iv=`. */
    internal fun decrypt(conn: Connection, content: String): String? {
        val walletKey = Hex.decode(conn.walletPubkey) ?: return null
        return if ("?iv=" in content) Nip04.decrypt(content, conn.secret, walletKey)
        else Nip44.conversationKey(conn.secret, walletKey)?.let { Nip44.decrypt(content, it) }
    }
}
