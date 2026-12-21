package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.R
import app.vela.core.data.RoadReportType
import app.vela.core.nostr.Hex
import app.vela.core.nostr.Schnorr
import java.io.File
import java.security.SecureRandom

/**
 * Road reports from drivers, on Nostr in the format Roadstr and Roadbeacon share
 * ([app.vela.core.data.RoadReports]). [on] lets a drive read the reports along the route and
 * shows the Report button. [ask] is the "Still there?" card for a report the car just passed;
 * the drive sets [onVote] to what a tap on it does.
 */
object RoadReport {
    val on = mutableStateOf(true)

    /** The report the driver is asked about, until [untilMs]. */
    data class Ask(val reportId: String, val type: RoadReportType, val untilMs: Long)

    val ask = mutableStateOf<Ask?>(null)

    @Volatile var onVote: ((Boolean) -> Unit)? = null

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY_ON, true)
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY_ON, value).apply()
        if (!value) ask.value = null
    }

    /** The categories the Report button offers, in the order of its grid. */
    val PICKER = listOf(
        RoadReportType.POLICE, RoadReportType.ACCIDENT, RoadReportType.HAZARD,
        RoadReportType.TRAFFIC_JAM, RoadReportType.CONSTRUCTION, RoadReportType.ROAD_CLOSURE,
        RoadReportType.SPEED_CAMERA, RoadReportType.POTHOLE, RoadReportType.ICE,
        RoadReportType.FOG, RoadReportType.ANIMAL, RoadReportType.ROAD_CONDITION,
    )

    fun label(type: RoadReportType): Int = when (type) {
        RoadReportType.POLICE -> R.string.road_report_police
        RoadReportType.SPEED_CAMERA -> R.string.road_report_speed_camera
        RoadReportType.TRAFFIC_JAM -> R.string.road_report_traffic_jam
        RoadReportType.ACCIDENT -> R.string.road_report_accident
        RoadReportType.ROAD_CLOSURE -> R.string.road_report_road_closure
        RoadReportType.CONSTRUCTION -> R.string.road_report_construction
        RoadReportType.HAZARD -> R.string.road_report_hazard
        RoadReportType.ROAD_CONDITION -> R.string.road_report_road_condition
        RoadReportType.POTHOLE -> R.string.road_report_pothole
        RoadReportType.FOG -> R.string.road_report_fog
        RoadReportType.ICE -> R.string.road_report_ice
        RoadReportType.ANIMAL -> R.string.road_report_animal
        RoadReportType.POLICE_STATION -> R.string.road_report_police_station
        RoadReportType.SURVEILLANCE_CAMERA -> R.string.road_report_surveillance_camera
        RoadReportType.OTHER -> R.string.road_report_other
    }

    /** How long ago, in words a voice can read: minutes, then hours, then days. */
    fun age(context: Context, seconds: Long): String {
        val r = context.resources
        val min = (seconds / 60).coerceAtLeast(1)
        return when {
            min < 60 -> r.getQuantityString(R.plurals.road_report_minutes, min.toInt(), min.toInt())
            min < 48 * 60 -> (min / 60).toInt().let { r.getQuantityString(R.plurals.road_report_hours, it, it) }
            else -> (min / (24 * 60)).toInt().let { r.getQuantityString(R.plurals.road_report_days, it, it) }
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY_ON = "road_reports_on"
}

/**
 * The key the driver's road reports and votes are signed with. Made on the first report, kept in
 * the app's no-backup folder: it never goes into a device backup or a phone-to-phone transfer,
 * and it is used for nothing else. Blocking file and math work: call off the main thread.
 */
object RoadReportKey {
    private const val FILE = "road_report_key"

    private fun file(c: Context) = File(c.noBackupFilesDir, FILE)

    /** The secret key, made and saved on first use. */
    @Synchronized
    fun secret(context: Context): ByteArray {
        existing(context)?.let { return it }
        val rnd = SecureRandom()
        var key: ByteArray
        do { key = ByteArray(32).also { rnd.nextBytes(it) } } while (!Schnorr.validSecret(key))
        file(context).writeText(Hex.encode(key))
        return key
    }

    /** The public key of a key already made, or null before the first report. */
    fun existingPublic(context: Context): String? = existing(context)?.let { Schnorr.publicKey(it) }?.let(Hex::encode)

    private fun existing(context: Context): ByteArray? =
        runCatching { file(context).takeIf { it.exists() }?.readText()?.trim()?.let(Hex::decode) }.getOrNull()
            ?.takeIf { Schnorr.validSecret(it) }
}
