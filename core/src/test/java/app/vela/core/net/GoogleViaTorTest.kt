package app.vela.core.net

import app.vela.core.data.google.GoogleRefusedException
import app.vela.core.di.CoreModule
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** "Tor: hide my IP from Google" (SPEC 3.6): the app's own HTTP client with a stand-in for
 *  Tor's tunnel on this machine. What must never happen is a Google host asked directly, which here
 *  means its name looked up or [site] reached. */
class GoogleViaTorTest {
    private var before: ProxySelector? = null
    private val site = Server { "200 direct" }
    private val tor = Server { "200 tor" }
    private val lookedUp = CopyOnWriteArrayList<String>()
    private lateinit var http: OkHttpClient

    /** Answers every request on a connection, and notes its first line. */
    private class Server(var answer: (Int) -> String) {
        val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = socket.localPort
        val asked = CopyOnWriteArrayList<String>()
        private val open = CopyOnWriteArrayList<Socket>()

        init {
            thread(isDaemon = true) {
                while (true) {
                    val s = try { socket.accept() } catch (e: IOException) { break }
                    open += s
                    thread(isDaemon = true) { runCatching { serve(s) } }
                }
            }
        }

        private fun serve(s: Socket) {
            val read = s.getInputStream().bufferedReader()
            while (true) {
                val first = read.readLine() ?: return
                while (!read.readLine().isNullOrEmpty()) Unit
                asked += first
                val said = answer(asked.size)
                val body = said.substringAfter(' ')
                s.getOutputStream().apply { write("HTTP/1.1 ${said.substringBefore(' ')} x\r\nContent-Length: ${body.length}\r\n\r\n$body".toByteArray()); flush() }
            }
        }

        fun close() { socket.close(); open.forEach { it.close() } }
    }

    @Before fun set() {
        GoogleViaTor.reset()
        before = ProxySelector.getDefault()
        GoogleViaTor.install()
        val dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> { lookedUp += hostname; return listOf(InetAddress.getByName("127.0.0.1")) }
        }
        http = CoreModule.okHttpClient().newBuilder().dns(dns).build()
    }

    @After fun back() {
        GoogleViaTor.reset()
        GoogleTransport.interceptor = null
        ProxySelector.setDefault(before)
        site.close()
        tor.close()
    }

    private fun on() { GoogleViaTor.on = true; GoogleViaTor.connected(tor.port) }

    private fun get(host: String, path: String = "/maps/preview/directions", client: OkHttpClient = http): String =
        client.newCall(Request.Builder().url("http://$host:${site.port}$path").build()).execute().use { "${it.code} ${it.body.string()}" }

    private inline fun <reified E : Throwable> throws(block: () -> Unit): E {
        try { block() } catch (e: Throwable) { if (e is E) return e else throw e }
        fail("expected ${E::class.simpleName}")
        error("")
    }

    @Test fun googlesHostsAndNoOthers() {
        for (h in listOf(
            "google.com", "www.google.com", "WWW.Google.com", "mt1.google.com", "play.google.com", "lh3.googleusercontent.com", "maps.gstatic.com",
            "streetviewpixels-pa.googleapis.com", "maps.app.goo.gl", "goo.gl", "g.co", "www.google.ca", "google.co.uk", "maps.google.com.au",
        )) assertTrue(h, GoogleViaTor.hides(h))
        for (h in listOf("tiles.openfreemap.org", "notgoogle.com", "mygoogle.ca", "google.example.org", "goo.gl.example.org", "google.com.example.org", "127.0.0.1"))
            assertFalse(h, GoogleViaTor.hides(h))
    }

    @Test fun offNothingChanges() {
        assertEquals("200 direct", get("www.google.com"))
        assertEquals("200 direct", get("router.example.org"))
        assertTrue(tor.asked.isEmpty())
    }

    @Test fun onGoogleGoesThroughTorAndNothingElseDoes() {
        on()
        assertEquals("200 tor", get("www.google.com"))
        assertEquals("200 tor", get("maps.app.goo.gl", "/abc"))
        assertEquals("200 direct", get("router.example.org"))
        assertEquals(2, tor.asked.size)
        assertEquals(1, site.asked.size)
        // Tor looks a name up at its far end; here only the other host's is.
        assertEquals(listOf("router.example.org"), lookedUp.toList())
    }

    @Test fun anEncryptedRequestAsksTheTunnelByName() {
        on()
        tor.answer = { "502 no" }
        throws<IOException> { http.newCall(Request.Builder().url("https://www.google.com/maps").build()).execute() }
        assertTrue(tor.asked.toString(), tor.asked.first().startsWith("CONNECT www.google.com:443 "))
        assertTrue(lookedUp.isEmpty())
    }

    @Test fun notConnectedGoogleIsNotAsked() {
        GoogleViaTor.on = true
        val t0 = System.nanoTime()
        throws<TorNotConnectedException> { get("www.google.com") }
        assertTrue("it did not wait", System.nanoTime() - t0 < 2_000_000_000)
        assertTrue(GoogleViaTor.waiting)
        assertEquals("200 direct", get("router.example.org"))
        assertEquals(listOf("router.example.org"), lookedUp.toList())
        assertEquals(1, site.asked.size)
    }

    /** What puts the card "Tor isn't connected" on the screen. */
    @Test fun aRequestNotSentIsReported() {
        var missed = 0
        GoogleViaTor.onMissed = { missed++ }
        GoogleViaTor.on = true
        throws<TorNotConnectedException> { get("www.google.com") }
        assertEquals(1, missed)
        get("router.example.org")
        GoogleViaTor.connected(tor.port)
        get("www.google.com")
        assertEquals(1, missed)
    }

    private fun heard() = CopyOnWriteArrayList<Boolean>().also { GoogleViaTor.onAnswer = it::add }

    /** Tor says it is connected while a network fades: the request without an answer is what tells. */
    @Test fun aRequestWithoutAnAnswerIsReported() {
        GoogleViaTor.noAnswerMs = 300
        val heard = heard()
        on()
        get("www.google.com")
        assertEquals(listOf(true), heard.toList())
        tor.answer = { Thread.sleep(3_000); "200 late" }
        throws<IOException> { get("www.google.com", client = http.newBuilder().callTimeout(500, TimeUnit.MILLISECONDS).build()) }
        assertEquals(listOf(true, false), heard.toList())
        throws<IOException> { get("www.google.com", client = http.newBuilder().callTimeout(100, TimeUnit.MILLISECONDS).build()) }
        assertEquals("canceled too soon to say anything", 2, heard.size)
    }

    @Test fun anotherOnesAnswerOrANewConnectionClearsTor() {
        val heard = heard()
        on()
        val asked = GoogleViaTor.now()
        Thread.sleep(5)
        get("www.google.com")
        GoogleViaTor.unanswered(asked)
        assertEquals("another one was answered since", listOf(true), heard.toList())
        val before = GoogleViaTor.now() + 1
        Thread.sleep(5)
        GoogleViaTor.connecting()
        GoogleViaTor.unanswered(before)
        GoogleViaTor.connected(tor.port)
        GoogleViaTor.unanswered(before)
        assertEquals("asked before Tor connected again", 1, heard.size)
        GoogleViaTor.unanswered(GoogleViaTor.now())
        assertEquals(listOf(true, false), heard.toList())
    }

    @Test fun aRefusalOnTwoPathsIsReportedAndAPhotoIsNot() {
        val heard = heard()
        on()
        tor.answer = { "403 no" }
        throws<GoogleRefusedException> { get("www.google.com") }
        assertEquals(listOf(false), heard.toList())
        get("lh3.googleusercontent.com", "/p/a")
        assertEquals(1, heard.size)
    }

    /** A client with none of the app's own rules: the process's proxy rule alone keeps it off. */
    @Test fun aClientWithoutTheRulesIsRefusedRatherThanSentDirectly() {
        GoogleViaTor.on = true
        val bare = OkHttpClient.Builder().dns(http.dns).build()
        throws<IOException> { get("www.google.com", client = bare) }
        assertTrue(lookedUp.isEmpty())
        assertTrue(site.asked.isEmpty())
        GoogleViaTor.connected(tor.port)
        assertEquals("200 tor", get("www.google.com", client = bare))
    }

    @Test fun aRequestWaitsForAStartThatIsUnderWay() {
        GoogleViaTor.connecting()
        GoogleViaTor.on = true
        thread { Thread.sleep(400); GoogleViaTor.connected(tor.port) }
        assertEquals("200 tor", get("www.google.com"))
        assertTrue(site.asked.isEmpty())
    }

    @Test fun losingTheConnectionEndsTheWait() {
        GoogleViaTor.connecting()
        GoogleViaTor.on = true
        thread { Thread.sleep(300); GoogleViaTor.lost() }
        val t0 = System.nanoTime()
        throws<TorNotConnectedException> { get("www.google.com") }
        assertTrue(System.nanoTime() - t0 < 4_000_000_000)
    }

    /** The pool holds a direct connection from before the setting: it carries nothing more. */
    @Test fun aConnectionFromBeforeIsNotUsed() {
        assertEquals("200 direct", get("www.google.com"))
        on()
        runCatching { get("www.google.com") }
        assertEquals("200 tor", get("www.google.com"))
        assertEquals(1, site.asked.size)
    }

    /** The map's client, which has the gate and the guard and not the hook. */
    @Test fun theMapsClientKeepsTheSameRule() {
        val map = OkHttpClient.Builder().dns(http.dns).addInterceptor(GoogleViaTor.gate).addNetworkInterceptor(GoogleViaTor.guard).build()
        assertEquals("200 direct", get("mt1.google.com", "/vt", map))
        GoogleViaTor.on = true
        throws<TorNotConnectedException> { get("mt1.google.com", "/vt", map) }
        throws<TorNotConnectedException> { get("mt0.google.com", "/vt", map) } // no pooled connection: the gate alone
        GoogleViaTor.connected(tor.port)
        runCatching { get("mt1.google.com", "/vt", map) }
        assertEquals("200 tor", get("mt1.google.com", "/vt", map))
        assertEquals(1, site.asked.size)
    }

    @Test fun anExitGoogleTurnsAwayIsReplacedOnce() {
        val paths = AtomicInteger()
        GoogleViaTor.newPath = { paths.incrementAndGet() }
        on()
        tor.answer = { n -> if (n == 1) "403 no" else "200 tor" }
        assertEquals("200 tor", get("www.google.com"))
        assertEquals(1, paths.get())
        assertEquals(2, tor.asked.size)
    }

    @Test fun turnedAwayTwiceIsARefusal() {
        val paths = AtomicInteger()
        GoogleViaTor.newPath = { paths.incrementAndGet() }
        on()
        tor.answer = { "403 no" }
        assertFalse(throws<GoogleRefusedException> { get("www.google.com") } is TorNotConnectedException)
        assertEquals(2, tor.asked.size)
        // Right after, the same way out is not changed again.
        throws<GoogleRefusedException> { get("www.google.com") }
        assertEquals(3, tor.asked.size)
        assertEquals(1, paths.get())
        assertFalse(GoogleViaTor.waiting)
    }

    @Test fun severalTurnedAwayTogetherChangeThePathOnce() {
        val paths = AtomicInteger()
        GoogleViaTor.newPath = { paths.incrementAndGet() }
        assertTrue(GoogleViaTor.renewed(0))
        assertTrue("sent on the old path: asked again on the new one", GoogleViaTor.renewed(0))
        assertFalse("sent on the new path", GoogleViaTor.renewed(1))
        assertEquals(1, paths.get())
    }

    @Test fun aRefusedPhotoIsJustThat() {
        on()
        tor.answer = { "403 no" }
        assertEquals("403 no", get("lh3.googleusercontent.com", "/p/x"))
        assertEquals(1, tor.asked.size)
    }

    @Test fun offA403IsHandedOnAsItWas() {
        site.answer = { "403 no" }
        assertEquals("403 no", get("www.google.com"))
        assertEquals(1, site.asked.size)
    }

    /** Cronet failing leaves the request to OkHttp, which goes through the tunnel too. */
    @Test fun aFailedTransportDoesNotOpenAWayAround() {
        on()
        GoogleTransport.interceptor = Interceptor { throw IOException("cronet off") }
        assertEquals("200 tor", get("www.google.com"))
        GoogleViaTor.lost()
        var transportAsked = false
        GoogleTransport.interceptor = Interceptor { transportAsked = true; throw IOException("cronet off") }
        throws<TorNotConnectedException> { get("www.google.com") }
        assertFalse(transportAsked)
        assertTrue(lookedUp.isEmpty() && site.asked.isEmpty())
    }

    /** Tor failing is not the phone's connection failing: that would put the app in its offline state. */
    @Test fun aDeadTunnelIsNotADeadNetwork() {
        NetHealth.networkChanged(0)
        NetHealth.record()
        Thread.sleep(5)
        on()
        tor.close()
        throws<IOException> { get("www.google.com") }
        assertFalse(NetHealth.linkDown())
        site.close()
        throws<IOException> { get("router.example.org") }
        assertTrue("another host's failure still counts", NetHealth.linkDown())
        NetHealth.record()
    }

    @Test fun theOtherProxyRuleIsKept() {
        val asked = ArrayList<String>()
        val failed = ArrayList<String>()
        val mine = object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> { asked += uri.host; return listOf(Proxy.NO_PROXY) }
            override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) { failed += uri.host }
        }
        val s = GoogleViaTor.Selector(mine)
        on()
        val at = java.net.InetSocketAddress("127.0.0.1", 1)
        for (h in listOf("www.google.com", "router.example.org")) { s.select(URI("https://$h/")); s.connectFailed(URI("https://$h/"), at, IOException()) }
        assertEquals(listOf("router.example.org"), asked)
        assertEquals(listOf("router.example.org"), failed)
    }
}
