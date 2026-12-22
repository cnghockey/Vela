package app.vela.diag

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.vela.core.net.NetTimes
import app.vela.core.util.AtomicFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Keeps [NetTimes] across restarts (`net_times.txt`, at most 600 short lines) and tells it which
 *  connection is in use. A slow search is often followed by the app being closed, so the lines are
 *  saved 3 seconds after the last save at the latest. */
object NetTimesStore {
    private val scope = CoroutineScope(Dispatchers.IO)
    private val pending = AtomicBoolean()

    fun init(context: Context) {
        val file = File(context.filesDir, "net_times.txt")
        val cm = context.getSystemService(ConnectivityManager::class.java)
        NetTimes.network = { label(cm) }
        scope.launch { runCatching { if (file.exists()) NetTimes.restore(file.readLines()) } }
        NetTimes.onChange = {
            if (pending.compareAndSet(false, true)) scope.launch {
                delay(3_000)
                pending.set(false)
                runCatching { AtomicFiles.writeText(file, NetTimes.snapshot().joinToString("\n")) }
            }
        }
    }

    /** "wifi vpn", "cell unproven": the kind of connection, never its name. */
    private fun label(cm: ConnectivityManager?): String {
        val c = cm?.getNetworkCapabilities(cm.activeNetwork) ?: return "no network"
        return listOfNotNull(
            "wifi".takeIf { c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) },
            "cell".takeIf { c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) },
            "vpn".takeIf { c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) },
            "unproven".takeIf { !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) },
        ).joinToString(" ").ifEmpty { "other" }
    }
}
