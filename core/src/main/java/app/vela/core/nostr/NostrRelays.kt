package app.vela.core.nostr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Asking Nostr relays for events and sending them one, over short-lived web sockets: open, ask,
 * close. Nothing stays connected between calls. Each call blocks until every relay has answered
 * or [TIMEOUT_MS] has passed, whichever comes first, so call it off the main thread; the wait is
 * a latch with a timeout, which bounds it even where a coroutine timeout cannot.
 */
object NostrRelays {
    /** The relays Roadbeacon asks by default, so reports from either app meet here. */
    val DEFAULT = listOf("wss://relay.damus.io", "wss://nos.lol", "wss://relay.primal.net", "wss://offchain.pub")

    const val TIMEOUT_MS = 8_000L

    /** A filter carries at most this many tag values; longer lists are split over filters. */
    const val MAX_VALUES = 50

    private val json = Json { ignoreUnknownKeys = true }

    @Volatile private var client: OkHttpClient? = null
    private fun client(base: OkHttpClient): OkHttpClient =
        client ?: base.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_MS + 2_000, TimeUnit.MILLISECONDS)
            .build()
            .also { client = it }

    /** Filters for [kind] events whose [tag] is one of [values], split into groups of
     *  [MAX_VALUES], with an optional [since]. */
    fun filters(kind: Int, tag: String, values: List<String>, since: Long? = null): List<JsonObject> =
        values.distinct().chunked(MAX_VALUES).map { chunk ->
            buildJsonObject {
                put("kinds", JsonArray(listOf(JsonPrimitive(kind))))
                put("#$tag", JsonArray(chunk.map { JsonPrimitive(it) }))
                if (since != null) put("since", since)
            }
        }

    /** The REQ message for [filters] under [subId]. */
    fun req(subId: String, filters: List<JsonObject>): String =
        JsonArray(listOf(JsonPrimitive("REQ"), JsonPrimitive(subId)) + filters).toString()

    /** What a relay message says, for the two calls below. */
    sealed interface Message {
        data class Event(val subId: String, val event: NostrEvent) : Message
        data class EndOfStored(val subId: String) : Message
        data class Closed(val subId: String) : Message
        data class Ok(val eventId: String, val accepted: Boolean) : Message
    }

    /** [text] read as a relay message, or null for a message these calls do not use. */
    fun parse(text: String): Message? {
        val arr = runCatching { json.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return null
        fun s(i: Int): String? = (arr.getOrNull(i) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        return when (s(0)) {
            "EVENT" -> {
                val sub = s(1) ?: return null
                val o = arr.getOrNull(2) as? JsonObject ?: return null
                NostrEvent.fromJson(o)?.let { Message.Event(sub, it) }
            }
            "EOSE" -> s(1)?.let { Message.EndOfStored(it) }
            "CLOSED" -> s(1)?.let { Message.Closed(it) }
            "OK" -> {
                val id = s(1) ?: return null
                val ok = (arr.getOrNull(2) as? JsonPrimitive)?.booleanOrNull ?: return null
                Message.Ok(id, ok)
            }
            else -> null
        }
    }

    /**
     * Every event [filters] match on any of [relays], each once. A relay is done at its EOSE, its
     * CLOSED, a failure, or the timeout. Unsigned or badly signed events are NOT dropped here:
     * the caller checks the ones it uses ([NostrEvent.verify]), which costs less than checking all.
     */
    fun fetch(http: OkHttpClient, relays: List<String>, filters: List<JsonObject>, timeoutMs: Long = TIMEOUT_MS): List<NostrEvent> {
        if (relays.isEmpty() || filters.isEmpty()) return emptyList()
        val found = ConcurrentHashMap<String, NostrEvent>()
        val done = CountDownLatch(relays.size)
        val subId = "vela" + Integer.toHexString((System.nanoTime() and 0xffffff).toInt())
        val sockets = relays.map { url ->
            val finished = AtomicBoolean(false)
            fun finish(ws: WebSocket) {
                if (finished.compareAndSet(false, true)) { done.countDown(); ws.close(1000, null) }
            }
            open(http, url, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(req(subId, filters)) }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    when (val m = parse(text)) {
                        is Message.Event -> if (m.subId == subId) found.putIfAbsent(m.event.id, m.event)
                        is Message.EndOfStored -> if (m.subId == subId) finish(webSocket)
                        is Message.Closed -> if (m.subId == subId) finish(webSocket)
                        else -> {}
                    }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { finish(webSocket) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { finish(webSocket) }
            })
        }
        done.await(timeoutMs, TimeUnit.MILLISECONDS)
        sockets.forEach { it.cancel() }
        return found.values.toList()
    }

    /** Every [kind] event whose [tag] is one of [values] (and newer than [since]), from any of
     *  [relays]: [fetch] with [filters], for callers outside this module. */
    fun fetchTagged(http: OkHttpClient, relays: List<String>, kind: Int, tag: String, values: List<String>, since: Long? = null): List<NostrEvent> =
        fetch(http, relays, filters(kind, tag, values, since))

    /** Sends [event] to every relay and returns how many said OK to it within the timeout. */
    fun publish(http: OkHttpClient, relays: List<String>, event: NostrEvent, timeoutMs: Long = TIMEOUT_MS): Int {
        if (relays.isEmpty()) return 0
        val accepted = AtomicInteger(0)
        val done = CountDownLatch(relays.size)
        val message = JsonArray(listOf(JsonPrimitive("EVENT"), event.toJson())).toString()
        val sockets = relays.map { url ->
            val finished = AtomicBoolean(false)
            fun finish(ws: WebSocket) {
                if (finished.compareAndSet(false, true)) { done.countDown(); ws.close(1000, null) }
            }
            open(http, url, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(message) }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val m = parse(text) as? Message.Ok ?: return
                    if (m.eventId != event.id) return
                    if (m.accepted) accepted.incrementAndGet()
                    finish(webSocket)
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { finish(webSocket) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { finish(webSocket) }
            })
        }
        done.await(timeoutMs, TimeUnit.MILLISECONDS)
        sockets.forEach { it.cancel() }
        return accepted.get()
    }

    private fun open(http: OkHttpClient, url: String, listener: WebSocketListener): WebSocket =
        client(http).newWebSocket(Request.Builder().url(url).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build(), listener)
}
