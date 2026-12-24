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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import net.freehaven.tor.control.RawEventListener
import org.torproject.jni.TorService
import java.io.IOException

/**
 * Tor inside the app, for "Hide my internet address from Google" ([app.vela.ui.HideAddress]). The
 * Guardian Project's library runs Tor in this process as a bound service; this starts it, tells
 * [GoogleViaTor] when its tunnel is ready and on which port, and stops it when the setting goes off.
 *
 * Tor is asked for its state when it says something changed ([RawEventListener]), every half second
 * while it connects and once a minute after that. A new network (home Wi-Fi to cell) closes its
 * connections and opens them again: left alone, Tor keeps waiting on the ones the old network took
 * with it, and measured on a laptop the restart costs 1 to 2 s. The tunnel's port is another one
 * after that.
 */
object TorLink {
    enum class State { OFF, CONNECTING, CONNECTED, UNREACHABLE, UNSUPPORTED }

    val state = mutableStateOf(State.OFF)

    /** How far Tor's start is, 0 to 100. */
    val percent = mutableStateOf(0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var service: TorService? = null

    /** Is Tor's library in this APK? It has none for 32-bit x86. */
    fun supported(context: Context): Boolean =
        (context.classLoader as? dalvik.system.BaseDexClassLoader)?.findLibrary("tor") != null

    @Synchronized
    fun start(context: Context) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        if (!supported(app)) { state.value = State.UNSUPPORTED; return }
        GoogleViaTor.connecting()
        state.value = State.CONNECTING
        percent.value = 0
        job = scope.launch {
            while (isActive) {
                try {
                    serve(app)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) { // a library that does not load is an Error
                    Log.w(TAG, "Tor stopped: ${e.message}")
                }
                GoogleViaTor.lost()
                state.value = State.UNREACHABLE
                delay(RESTART_MS)
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        GoogleViaTor.lost()
        state.value = State.OFF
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
            var since = now()
            while (true) {
                if (changes.take()) {
                    if (changes.online) GoogleViaTor.connecting() else GoogleViaTor.lost()
                    control.setConf("DisableNetwork", "1")
                    if (changes.online) control.setConf("DisableNetwork", "0")
                    since = now()
                }
                val ready = control.getInfo("status/circuit-established") == "1"
                val port = if (ready) TorAnswers.port(control.getInfo("net/listeners/httptunnel")) else 0
                if (port > 0) {
                    // Under the lock of stop(): a run that was just ended must not say it is connected.
                    synchronized(this) {
                        if (!me.isActive) throw CancellationException()
                        if (GoogleViaTor.port != port) Log.i(TAG, "connected after ${now() - since} ms")
                        GoogleViaTor.connected(port)
                        state.value = State.CONNECTED
                    }
                    // Asked now and then all the same: a Tor that died says nothing.
                    withTimeoutOrNull(ALIVE_MS) { wake.receive() }
                    since = now()
                    continue
                }
                if (state.value == State.CONNECTED) { if (changes.online) GoogleViaTor.connecting(); Log.i(TAG, "connection lost") }
                percent.value = TorAnswers.percent(control.getInfo("status/bootstrap-phase"))
                val late = now() - since > GIVE_UP_MS
                state.value = if (late || !changes.online) State.UNREACHABLE else State.CONNECTING
                when {
                    !changes.online -> wake.receive() // nothing to try without a network
                    else -> withTimeoutOrNull(if (late) SLOW_LOOK_MS else LOOK_MS) { wake.receive() }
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

/** Tor's answers on its control connection. */
internal object TorAnswers {
    /** `"127.0.0.1:61867"`, several separated by spaces, or nothing. */
    fun port(listeners: String?): Int =
        listeners.orEmpty().trim().substringBefore(' ').trim('"').substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 } ?: 0

    /** `NOTICE BOOTSTRAP PROGRESS=75 TAG=enough_dirinfo SUMMARY="..."` */
    fun percent(phase: String?): Int =
        phase.orEmpty().substringAfter("PROGRESS=", "").takeWhile { it.isDigit() }.toIntOrNull()?.coerceIn(0, 100) ?: 0
}
