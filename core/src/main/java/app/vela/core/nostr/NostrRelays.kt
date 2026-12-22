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

    /** Where a driver's profile is published and looked up: [DEFAULT] and the one relay Roadstr
     *  reads profiles from that [DEFAULT] lacks, so a zap from either app finds the address.
     *  nostr.oxtr.dev answered "blocked" to a profile from a new key (2026-12-21); Roadstr asks
     *  its other three profile relays at the same time, and those keep it. */
    val PROFILE = DEFAULT + "wss://nostr.oxtr.dev"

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

    /** A filter for [kind] events by [authors], optionally with one [tag] whose value is one of
     *  [values]. */
    fun authorsFilter(kind: Int, authors: List<String>, tag: String? = null, values: List<String> = emptyList()): JsonObject =
        buildJsonObject {
            put("kinds", JsonArray(listOf(JsonPrimitive(kind))))
            put("authors", JsonArray(authors.map { JsonPrimitive(it) }))
            if (tag != null) put("#$tag", JsonArray(values.map { JsonPrimitive(it) }))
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
     * [answered] counts the relays that reached their EOSE.
     */
    fun fetch(http: OkHttpClient, relays: List<String>, filters: List<JsonObject>, timeoutMs: Long = TIMEOUT_MS, answered: AtomicInteger? = null): List<NostrEvent> {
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
                        is Message.EndOfStored -> if (m.subId == subId) { answered?.incrementAndGet(); finish(webSocket) }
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

    /** What the relays hold of one author, and how many of them answered in full. */
    class Held(val events: List<NostrEvent>, val answered: Int)

    /** Every [kind] event of [author] on any of [relays]. */
    fun fetchBy(http: OkHttpClient, relays: List<String>, kind: Int, author: String): Held {
        val answered = AtomicInteger(0)
        val events = fetch(http, relays, listOf(authorsFilter(kind, listOf(author))), answered = answered)
        return Held(events, answered.get())
    }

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

    /** What [exchange] saw: the first answer it took, how many relays it sent the event to, and
     *  how many of those said OK, or said no. */
    class Exchange<T>(val answer: T?, val sent: Int, val accepted: Int, val refused: Int)

    /**
     * Sends [event] and waits for the event that answers it, the way Nostr Wallet Connect works:
     * on each relay, subscribe with [filter] first, send [event] only once the relay has sent
     * its stored events (EOSE), so the answer cannot arrive before the subscription. A relay that
     * never sends EOSE is never sent the event. Ends at the first event [accept] takes, when every
     * relay has failed or said no, or at [timeoutMs].
     */
    fun <T : Any> exchange(
        http: OkHttpClient, relays: List<String>, filter: JsonObject, event: NostrEvent, timeoutMs: Long, accept: (NostrEvent) -> T?,
    ): Exchange<T> {
        if (relays.isEmpty()) return Exchange(null, 0, 0, 0)
        val answer = java.util.concurrent.atomic.AtomicReference<T?>(null)
        val sent = AtomicInteger(0)
        val accepted = AtomicInteger(0)
        val refused = AtomicInteger(0)
        val alive = AtomicInteger(relays.size)
        val done = CountDownLatch(1)
        val subId = "vela" + Integer.toHexString((System.nanoTime() and 0xffffff).toInt())
        val message = JsonArray(listOf(JsonPrimitive("EVENT"), event.toJson())).toString()
        val sockets = relays.map { url ->
            val sentHere = AtomicBoolean(false)
            val gone = AtomicBoolean(false)
            fun lost() { if (gone.compareAndSet(false, true) && alive.decrementAndGet() == 0) done.countDown() }
            open(http, url, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(req(subId, listOf(filter))) }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    when (val m = parse(text)) {
                        is Message.EndOfStored -> if (m.subId == subId && sentHere.compareAndSet(false, true)) {
                            if (webSocket.send(message)) sent.incrementAndGet()
                        }
                        is Message.Event -> if (m.subId == subId) {
                            val a = accept(m.event)
                            if (a != null && answer.compareAndSet(null, a)) done.countDown()
                        }
                        is Message.Ok -> if (m.eventId == event.id) {
                            if (m.accepted) accepted.incrementAndGet() else { refused.incrementAndGet(); lost() }
                        }
                        is Message.Closed -> if (m.subId == subId) lost()
                        null -> {}
                    }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { lost() }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { lost() }
            })
        }
        done.await(timeoutMs, TimeUnit.MILLISECONDS)
        sockets.forEach { it.cancel() }
        return Exchange(answer.get(), sent.get(), accepted.get(), refused.get())
    }

    private fun open(http: OkHttpClient, url: String, listener: WebSocketListener): WebSocket =
        client(http).newWebSocket(Request.Builder().url(url).header("User-Agent", app.vela.core.VelaConfig.VELA_UA).build(), listener)
}
