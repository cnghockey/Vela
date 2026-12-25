package app.vela.core.net

import app.vela.core.data.google.GoogleRefusal
import app.vela.core.data.google.GoogleRefusedException
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/** A Google request that was not sent, because Tor is not connected ([GoogleViaTor]). Callers take
 *  it as Google refusing: the open search and the open router answer. */
class TorNotConnectedException : GoogleRefusedException("Tor is not connected, nothing was sent")

/**
 * "Tor: hide my IP from Google" (Settings > Privacy). With [on], every request to a Google
 * host goes through Tor, so Google sees the address of a Tor exit that many people share, and
 * everything else goes out as before. Tor runs inside the app and offers an HTTP tunnel on
 * 127.0.0.1:[port] (`TorLink` in `:app`).
 *
 * The rule is that nothing goes to Google directly while the switch is on. It is held in three
 * places: [selector] sends Google hosts to the tunnel in every HTTP client of the process, the
 * map's own included, and to a dead port while Tor is not connected; [gate] throws
 * [TorNotConnectedException] before anything is sent; [guard] refuses a connection that was opened
 * directly before the switch was turned on. Cronet and the WebViews have their own stacks and are
 * pointed at the same tunnel in `:app`.
 */
object GoogleViaTor {
    /** The setting, pushed down from `:app`. */
    @Volatile var on: Boolean = false

    /** Tor's tunnel on this phone, 0 while Tor is not connected. */
    @Volatile var port: Int = 0
        private set

    /** Makes Tor use another way out for new connections (set by the app; any thread). */
    @Volatile var newPath: (() -> Unit)? = null

    /** Called when a Google request was not sent because Tor is not connected (set by the app; any thread). */
    @Volatile var onMissed: (() -> Unit)? = null

    /** Google answered through Tor (true), or neither a request nor any asked after it was answered
     *  (false): Tor says it is connected for as long as a fading network lasts (set by the app; any
     *  thread). */
    @Volatile var onAnswer: ((Boolean) -> Unit)? = null

    /** A request canceled sooner than this says nothing: the user typed on, or left the page. */
    internal var noAnswerMs = 10_000L

    /** How long after Tor began to connect a request still waits for it. A start with Tor's saved
     *  directory takes a few seconds; a first one takes longer, and the open sources answer. */
    const val START_WAIT_MS = 8_000L

    /** Tor takes a request for new paths at most every 10 s. */
    private const val NEW_PATH_MS = 15_000L

    private val lock = Object()
    private var connectingSince = 0L
    private var connectedAt = 0L
    private var answeredAt = 0L
    private var epoch = 0
    private var renewedAt: Long? = null

    internal fun now(): Long = System.nanoTime() / 1_000_000

    /** Tor began to connect: requests wait for it until [START_WAIT_MS] from now. */
    fun connecting() = synchronized(lock) { port = 0; connectingSince = now() }

    /** Tor is connected and its tunnel listens on [at]. */
    fun connected(at: Int) = synchronized(lock) { if (port != at) connectedAt = now(); port = at; lock.notifyAll() }

    /** Tor stopped, or lost its connection. */
    fun lost() = synchronized(lock) { port = 0; connectingSince = now() - START_WAIT_MS; lock.notifyAll() }

    /** The setting is on and Tor is not connected, so Google is not asked. */
    val waiting: Boolean get() = on && port == 0

    /** Is [host] one that must not see the user's address? Google's, and its link shorteners. */
    fun hides(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return GoogleUsage.isGoogle(h) || h == "goo.gl" || h.endsWith(".goo.gl") || h == "g.co" || h.endsWith(".g.co") || COUNTRY_SITE.containsMatchIn(h)
    }

    /** google.ca, www.google.co.uk, google.com.au. */
    private val COUNTRY_SITE = Regex("""(^|\.)google\.([a-z]{2}|co\.[a-z]{2}|com\.[a-z]{2})$""")

    fun carries(host: String): Boolean = on && hides(host)

    /** Whether Tor is connected, after waiting for a start that is under way. Blocks. */
    fun ready(): Boolean = synchronized(lock) {
        while (port == 0) {
            val left = connectingSince + START_WAIT_MS - now()
            if (connectingSince == 0L || left <= 0) return false
            lock.wait(left)
        }
        true
    }

    /** The tunnel, or a port nothing listens on while there is none: refused is right, direct is not. */
    private fun tunnel(): Proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port.takeIf { it > 0 } ?: DEAD_PORT))
    private const val DEAD_PORT = 9

    /** Google hosts through Tor, everything else as [others] says. */
    class Selector(private val others: ProxySelector?) : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> =
            if (uri?.host != null && carries(uri.host)) listOf(tunnel()) else others?.select(uri) ?: listOf(Proxy.NO_PROXY)

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
            if (uri?.host == null || !carries(uri.host)) others?.connectFailed(uri, sa, ioe)
        }
    }

    /** Makes [Selector] the process's own, before any HTTP client is built: a client keeps the one
     *  it finds then. */
    fun install() {
        val before = ProxySelector.getDefault()
        if (before !is Selector) ProxySelector.setDefault(Selector(before))
    }

    /** Throws before a Google request is sent while Tor is not connected. */
    fun check(host: String) {
        if (!carries(host)) return
        val there = try { ready() } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw TorNotConnectedException() }
        if (!there) { onMissed?.invoke(); throw TorNotConnectedException() }
    }

    /** [check] as an interceptor, for a client without [GoogleTransport.hook]. */
    val gate = Interceptor { chain -> check(chain.request().url.host); chain.proceed(chain.request()) }

    /** Network interceptor: a Google request leaves on a connection through the tunnel or not at
     *  all. A client's pool can still hold one from before the switch; it is closed here. */
    val guard = Interceptor { chain ->
        if (carries(chain.request().url.host)) {
            val c = chain.connection()
            if (c == null || c.route().proxy != tunnel()) {
                runCatching { c?.socket()?.close() }
                throw TorNotConnectedException()
            }
        }
        chain.proceed(chain.request())
    }

    internal fun answered() { synchronized(lock) { answeredAt = now() }; onAnswer?.invoke(true) }

    /** One asked at [askedAt] got no answer, or a refusal on two paths. It counts only when nothing
     *  was answered since, or it is about that request and not about Tor. */
    internal fun unanswered(askedAt: Long) {
        if (synchronized(lock) { port != 0 && askedAt >= maxOf(connectedAt, answeredAt) }) onAnswer?.invoke(false)
    }

    /** Google turns some exits away: a 403 or one of [GoogleRefusal]'s answers. */
    fun turnedAway(r: Response): Boolean = r.code == 403 || GoogleRefusal.refused(r.code, r.request.url)

    fun epoch(): Int = synchronized(lock) { epoch }

    /** A request sent on [sentOn] was turned away: true when it may be asked again, on another way
     *  out. Several turned away together change it once. */
    fun renewed(sentOn: Int): Boolean {
        synchronized(lock) {
            if (epoch != sentOn) return true
            if (renewedAt?.let { now() - it < NEW_PATH_MS } == true) return false
            epoch++
            renewedAt = now()
        }
        newPath?.invoke()
        return true
    }

    /** Tests: back to the start. */
    internal fun reset() = synchronized(lock) { on = false; port = 0; connectingSince = 0; epoch = 0; renewedAt = null; newPath = null; onMissed = null; onAnswer = null; connectedAt = 0; answeredAt = 0; noAnswerMs = 10_000 }
}
