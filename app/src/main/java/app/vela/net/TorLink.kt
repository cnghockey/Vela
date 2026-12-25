package app.vela.net

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import app.vela.core.net.GoogleViaTor
import app.vela.core.net.NetTimes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import net.freehaven.tor.control.RawEventListener
import org.torproject.jni.TorService
import java.io.IOException

/**
 * Tor inside the app, for "Tor: hide my IP from Google" ([app.vela.ui.HideAddress]). The
 * Guardian Project's library runs Tor in this process as a bound service; this starts it, tells
 * [GoogleViaTor] when its tunnel is ready and on which port, and stops it when the setting goes off.
 *
 * Tor is asked for its state when it says something changed ([RawEventListener]), every half second
 * while it connects and once a minute after that. A new network (home Wi-Fi to cell) closes its
 * connections and opens them again: left alone, Tor keeps waiting on the ones the old network took
 * with it, and measured on a laptop the restart costs 1 to 2 s. The tunnel's port is another one
 * after that. When it gets nowhere all the same, [TorPatience] says when to help it, up to a new
 * start of Tor, which is also what [retry] asks for.
 */
object TorLink {
    enum class State { OFF, CONNECTING, CONNECTED, UNREACHABLE, UNSUPPORTED }

    val state = mutableStateOf(State.OFF)

    /** How far Tor's start is, 0 to 100. */
    val percent = mutableStateOf(0)

    /** Whether the phone has had a network for [SETTLE_MS]. Tor connects to a new one within 2 s,
     *  and a card that comes and goes in that time cannot be read. */
    val online = mutableStateOf(true)

    /** Something was not asked of Google since Tor was last connected ([GoogleViaTor.onMissed]). */
    val missed = mutableStateOf(false)

    /** Tor is connected and Google does not answer through it, also after it was opened again. */
    val silent = mutableStateOf(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var service: TorService? = null
    private val patience = TorPatience()
    @Volatile private var again = false
    @Volatile private var doubt = false
    private var doubtFrom = 0L

    /** Is Tor's library in this APK? It has none for 32-bit x86. */
    fun supported(context: Context): Boolean =
        (context.classLoader as? dalvik.system.BaseDexClassLoader)?.findLibrary("tor") != null

    @Synchronized
    fun start(context: Context) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        if (!supported(app)) { state.value = State.UNSUPPORTED; return }
        GoogleViaTor.connecting()
        GoogleViaTor.onMissed = { missed.value = true }
        GoogleViaTor.onAnswer = ::heard
        state.value = State.CONNECTING
        percent.value = 0
        again = false
        doubt = false
        patience.begin(now())
        job = scope.launch {
            while (isActive) {
                try {
                    serve(app)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) { // a library that does not load is an Error
                    Log.w(TAG, "Tor stopped: ${e.message}")
                    NetTimes.request("tor stopped: ${NetTimes.why(e)}")
                }
                ensureActive()
                if (again) {
                    GoogleViaTor.connecting()
                    percent.value = 0
                    state.value = State.CONNECTING
                } else {
                    GoogleViaTor.lost()
                    state.value = State.UNREACHABLE
                    val until = now() + RESTART_MS
                    while (!again && now() < until) withTimeoutOrNull(until - now()) { wake.receive() }
                }
                again = false
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        GoogleViaTor.lost()
        state.value = State.OFF
        missed.value = false
        silent.value = false
    }

    /**
     * Google answered through Tor, or did not. While a network fades (a car that leaves home Wi-Fi)
     * Tor says it is connected for as long as that lasts, 40 s in a test, so a request without an
     * answer is what tells. Tor's connections are then opened again, once a minute at most: on a
     * network that works it is back within 2 s, on a dead one it now says so.
     */
    @Synchronized
    private fun heard(answer: Boolean) {
        if (answer) { silent.value = false; return }
        if (doubt || job?.isActive != true) return
        if (now() < doubtFrom) { silent.value = true; return }
        doubtFrom = now() + DOUBT_MS
        doubt = true
        GoogleViaTor.connecting()
        wake.trySend(Unit)
    }

    /** "Reconnect": starts Tor again from the beginning. */
    @Synchronized
    fun retry() {
        if (job?.isActive != true) return
        patience.begin(now())
        missed.value = true
        silent.value = false
        percent.value = 0
        state.value = State.CONNECTING
        again = true
        wake.trySend(Unit)
    }

    /** A new way out for new connections. The ones open now keep theirs, so they are dropped too. */
    fun newPath() {
        runCatching { service?.torControlConnection?.signal("NEWNYM") }
            .onFailure { Log.w(TAG, "no new path: ${it.message}") }
        CronetHolder.dropTor()
    }

    /** One run of the service, until it fails or the setting goes off. */
    private suspend fun serve(app: Context) {
        val me = currentCoroutineContext().job
        TorService.getTorrc(app).writeText(TORRC)
        val bound = CompletableDeferred<TorService>()
        val link = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                (binder as? TorService.LocalBinder)?.service?.let(bound::complete)
            }
            override fun onServiceDisconnected(name: ComponentName?) { wake.trySend(Unit) }
        }
        val networks = app.getSystemService(ConnectivityManager::class.java)
        val changes = NetworkChanges(online = networks?.activeNetwork != null)
        try {
            if (!app.bindService(Intent(app, TorService::class.java), link, Context.BIND_AUTO_CREATE)) throw IOException("the service did not start")
            val tor = withTimeoutOrNull(START_MS) { bound.await() } ?: throw IOException("the service did not answer")
            service = tor
            val control = withTimeoutOrNull(START_MS) {
                while (tor.torControlConnection == null) delay(100)
                tor.torControlConnection
            } ?: throw IOException("no control connection")
            // The service hands it out a moment before it has logged in and started its reader.
            delay(300)
            // Called on the thread that also reads Tor's answers, so it must not ask anything itself.
            control.addRawEventListener(RawEventListener { _, _ -> wake.trySend(Unit) })
            runCatching { networks?.registerDefaultNetworkCallback(changes) }
            fun reopen() {
                control.setConf("DisableNetwork", "1")
                if (changes.online) control.setConf("DisableNetwork", "0")
            }
            var since = now()
            var settled = since
            while (true) {
                if (again) throw IOException("asked to start again")
                if (changes.take()) {
                    doubt = false
                    if (changes.online) GoogleViaTor.connecting() else GoogleViaTor.lost()
                    NetTimes.request(if (changes.online) "tor: another network" else "tor: no network")
                    reopen()
                    since = now()
                    settled = since + SETTLE_MS
                    patience.begin(since)
                } else if (doubt) {
                    doubt = false
                    Log.i(TAG, "no answer from Google: opened again")
                    NetTimes.request("tor: no answer, opened again")
                    reopen()
                    missed.value = true
                    since = now()
                    settled = since + DOUBT_SETTLE_MS
                    patience.begin(since)
                }
                online.value = changes.online && now() >= settled
                val ready = control.getInfo("status/circuit-established") == "1"
                val port = if (ready) TorAnswers.port(control.getInfo("net/listeners/httptunnel")) else 0
                if (port > 0) {
                    // Under the lock of stop(): a run that was just ended must not say it is connected.
                    synchronized(this) {
                        if (!me.isActive) throw CancellationException()
                        if (GoogleViaTor.port != port) {
                            Log.i(TAG, "connected after ${now() - since} ms")
                            NetTimes.request("tor connected ${now() - since} ms")
                        }
                        GoogleViaTor.connected(port)
                        state.value = State.CONNECTED
                        missed.value = false
                        online.value = true
                    }
                    // Asked now and then all the same: a Tor that died says nothing.
                    withTimeoutOrNull(ALIVE_MS) { wake.receive() }
                    since = now()
                    patience.begin(since)
                    continue
                }
                if (state.value == State.CONNECTED) { if (changes.online) GoogleViaTor.connecting(); Log.i(TAG, "connection lost"); NetTimes.request("tor lost") }
                percent.value = TorAnswers.percent(control.getInfo("status/bootstrap-phase"))
                val late = now() - since > GIVE_UP_MS
                state.value = if (late || !changes.online) State.UNREACHABLE else State.CONNECTING
                if (!changes.online) { wake.receive(); continue } // nothing to try without a network
                when (patience.look(now(), percent.value)) {
                    TorPatience.Help.NONE -> withTimeoutOrNull(if (late) SLOW_LOOK_MS else LOOK_MS) { wake.receive() }
                    TorPatience.Help.REOPEN -> { Log.i(TAG, "no progress: opened again"); NetTimes.request("tor stuck at ${percent.value}: opened again"); reopen() }
                    TorPatience.Help.RESTART -> { again = true; throw IOException("no progress at ${percent.value}") }
                }
            }
        } finally {
            service = null
            runCatching { networks?.unregisterNetworkCallback(changes) }
            runCatching { app.unbindService(link) }
        }
    }

    /** The phone's own connection: none, or another one than before. */
    private class NetworkChanges(online: Boolean) : ConnectivityManager.NetworkCallback() {
        private var last: Network? = null
        private var changed = false
        @Volatile var online = online
            private set

        @Synchronized fun take(): Boolean = changed.also { changed = false }

        @Synchronized
        override fun onAvailable(network: Network) {
            // The first one is the network Tor started on.
            if (last != null && last != network || !online) { changed = true; wake.trySend(Unit) }
            last = network
            online = true
        }

        @Synchronized
        override fun onLost(network: Network) {
            if (last != null && last != network) return // the one before, and its successor is here
            online = false
            changed = true
            wake.trySend(Unit)
        }
    }

    private fun now() = android.os.SystemClock.elapsedRealtime()

    private const val TAG = "VelaTor"
    private const val START_MS = 15_000L
    private const val LOOK_MS = 500L
    private const val SLOW_LOOK_MS = 5_000L
    private const val ALIVE_MS = 60_000L
    private const val SETTLE_MS = GoogleViaTor.START_WAIT_MS
    private const val DOUBT_MS = 60_000L
    /** Shorter: the request before it already took 10 s. */
    private const val DOUBT_SETTLE_MS = 3_000L
    /** From here on the setting says Tor cannot be reached. It is still tried. */
    private const val GIVE_UP_MS = 45_000L
    private const val RESTART_MS = 10_000L

    /** No SOCKS port, a tunnel on a port that is free, never a relay for others, no addresses in
     *  its log, and little traffic of its own while nothing is asked. */
    private val TORRC = """
        SocksPort 0
        HTTPTunnelPort auto
        ClientOnly 1
        AvoidDiskWrites 1
        SafeLogging 1
        DormantCanceledByStartup 1
        ReducedConnectionPadding 1
    """.trimIndent() + "\n"
}

/**
 * When a Tor that gets nowhere is helped. It comes back from a dead network by itself within 2 s of
 * the network's return (measured on a laptop), so this is for what no test showed: first its
 * connections are opened again, after that it is started again, each time after a longer wait.
 * While it loads its directory the same percent can stand for long on a slow network, and starting
 * again would throw the load away.
 */
internal class TorPatience {
    enum class Help { NONE, REOPEN, RESTART }

    private var percent = -1
    private var since = 0L
    private var helped = 0

    /** Tor is connected, or begins on another network. */
    @Synchronized fun begin(now: Long) { percent = -1; since = now; helped = 0 }

    @Synchronized fun look(now: Long, percent: Int): Help {
        if (percent > this.percent) { this.percent = percent; since = now; return Help.NONE }
        val wait = (FIRST_MS shl helped.coerceAtMost(3)) * (if (percent in DIRECTORY) 4 else 1)
        if (now - since < wait) return Help.NONE
        this.percent = -1
        since = now
        return if (helped++ == 0) Help.REOPEN else Help.RESTART
    }

    private companion object {
        const val FIRST_MS = 12_000L
        val DIRECTORY = 20..74
    }
}

/** Tor's answers on its control connection. */
internal object TorAnswers {
    /** `"127.0.0.1:61867"`, several separated by spaces, or nothing. */
    fun port(listeners: String?): Int =
        listeners.orEmpty().trim().substringBefore(' ').trim('"').substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 } ?: 0

    /** `NOTICE BOOTSTRAP PROGRESS=75 TAG=enough_dirinfo SUMMARY="..."` */
    fun percent(phase: String?): Int =
        phase.orEmpty().substringAfter("PROGRESS=", "").takeWhile { it.isDigit() }.toIntOrNull()?.coerceIn(0, 100) ?: 0
}
