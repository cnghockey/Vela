package app.vela.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import app.vela.core.location.BeaconTally
import app.vela.core.location.TunnelBeacons
import app.vela.diag.TripNote
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

/**
 * Settings > Navigation > "Listen for tunnel beacons", off by default: a test that finds out whether
 * the tunnels a driver uses have beacons ([TunnelBeacons]). It listens during a drive and keeps counts.
 * Guidance does not use them. ⛔ Never store a beacon's number: it stands for a place.
 */
object TunnelBeaconScan {
    val on = mutableStateOf(false)

    /** What the last drive heard, for the line under the switch. */
    val last = mutableStateOf<BeaconTally.Result?>(null)

    private const val KEY = "tunnel_beacons"

    /** One line per drive, the newest last. A settings backup leaves it out. */
    private const val KEY_LOG = "tunnel_beacons_log"
    private const val KEEP = 10

    /** How long the start of a drive counts every Bluetooth device, to know that the scan works. */
    private const val CHECK_MS = 10_000L
    private const val BLUETOOTH_OFF = -1
    private const val NOT_ALLOWED = -2

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
        last.value = lines(context).lastOrNull()?.let(BeaconTally::parse)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    fun lines(context: Context): List<String> = prefs(context).getString(KEY_LOG, null).orEmpty().lines().filter { it.isNotBlank() }

    /** Android 12 asks for "Nearby devices"; before it, the location permission is enough. */
    fun allowed(context: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    /** Listens until it is cancelled, at the end of the drive, then keeps the counts. */
    @SuppressLint("MissingPermission") // [allowed] is asked first, and a refusal is a SecurityException, caught
    suspend fun drive(context: Context) {
        val tally = BeaconTally()
        val devices = HashSet<String>()
        var others: Int? = null
        var error = 0
        val beacons = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) {
                val id = TunnelBeacons.instance(result.scanRecord?.getServiceData(SERVICE)) ?: return
                if (tally.add(id, result.rssi, SystemClock.elapsedRealtime())) TripNote.add("beacons: a tunnel with beacons begins")
            }
            override fun onScanFailed(code: Int) { error = code }
        }
        val everything = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) { devices += result.device.address }
        }
        var scanner: BluetoothLeScanner? = null
        try {
            // Null while Bluetooth is off.
            scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
            when {
                !allowed(context) -> error = NOT_ALLOWED
                scanner == null -> error = BLUETOOTH_OFF
                else -> {
                    // Balanced, not fast: the car's music may play over the same Bluetooth chip.
                    val how = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build()
                    val which = ScanFilter.Builder().setServiceData(SERVICE, TunnelBeacons.FILTER, TunnelBeacons.MASK).build()
                    scanner.startScan(listOf(which), how, beacons)
                    scanner.startScan(null, how, everything)
                    delay(CHECK_MS)
                    scanner.stopScan(everything)
                    others = devices.size
                    TripNote.add("beacons: listening, $others other devices heard")
                }
            }
            awaitCancellation()
        } catch (e: SecurityException) {
            error = NOT_ALLOWED
        } finally {
            runCatching { scanner?.stopScan(everything) }
            runCatching { scanner?.stopScan(beacons) }
            keep(context, tally.result(others, error))
        }
    }

    private fun keep(context: Context, r: BeaconTally.Result) {
        last.value = r
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        prefs(context).edit().putString(KEY_LOG, (lines(context) + "$day ${r.line()}").takeLast(KEEP).joinToString("\n")).apply()
    }

    private val SERVICE = ParcelUuid.fromString(TunnelBeacons.SERVICE)
    private fun prefs(context: Context) = context.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
}
