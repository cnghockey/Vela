package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.vector.ImageVector
import app.vela.R
import app.vela.core.data.RoadReportType
import app.vela.core.nostr.Hex
import app.vela.core.nostr.Schnorr
import app.vela.ui.icons.Pothole
import app.vela.ui.icons.Sym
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

    /** The picture beside [label], so a category is found at a glance: on the Report button's grid,
     *  on the card for a report ahead and on "Still there?". */
    fun icon(type: RoadReportType): ImageVector = when (type) {
        RoadReportType.POLICE, RoadReportType.POLICE_STATION -> Sym.LocalPolice
        RoadReportType.SPEED_CAMERA -> Sym.SpeedCamera
        RoadReportType.TRAFFIC_JAM -> Sym.TrafficJam
        RoadReportType.ACCIDENT -> Sym.CarCrash
        RoadReportType.ROAD_CLOSURE -> Sym.DoNotDisturbOn
        RoadReportType.CONSTRUCTION -> Sym.Construction
        RoadReportType.HAZARD, RoadReportType.OTHER -> Sym.Warning
        RoadReportType.ROAD_CONDITION -> Sym.UnpavedRoad
        RoadReportType.POTHOLE -> Pothole
        RoadReportType.FOG -> Sym.Foggy
        RoadReportType.ICE -> Sym.AcUnit
        RoadReportType.ANIMAL -> Sym.Pets
        RoadReportType.SURVEILLANCE_CAMERA -> Sym.Videocam
    }

    /** The picture on the card for a report ahead. Where the law leaves only a danger zone to
     *  announce ([RadarLaw]), the picture says no more than the words do. */
    fun alertIcon(type: RoadReportType, zoneKm: Int): ImageVector = if (zoneKm > 0) Sym.Warning else icon(type)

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

    /** The secret key when one was made already, or null. */
    fun existingSecret(context: Context): ByteArray? = existing(context)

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

/**
 * When to ask the relays to delete this phone's own road reports
 * ([app.vela.core.data.RoadReportCleanup]). The relays are only asked while a report may be due,
 * so a phone that never reported, or whose reports are gone, connects to none for it.
 */
object RoadReportClean {
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    /** A report of [type] made at [createdAt] is about to be sent: it is due once it stops showing. */
    fun sent(context: Context, type: RoadReportType, createdAt: Long) {
        val p = prefs(context)
        val due = createdAt + type.lifetimeS
        p.edit().putLong(KEY_LAST, createdAt).putLong(KEY_NEXT, minOf(p.getLong(KEY_NEXT, due), due)).commit()
    }

    /**
     * Blocking: ask for the reports that are due to be deleted, when any may be. Null when
     * nothing was due or no relay answered. The first call on a phone that has reported before
     * also takes every report made until then: those were sent with no guard around Home and Work.
     */
    fun run(context: Context, http: okhttp3.OkHttpClient): app.vela.core.data.RoadReportCleanup.Pass? {
        val p = prefs(context)
        val now = System.currentTimeMillis() / 1000
        if (now < p.getLong(KEY_NEXT, 0)) return null
        val secret = RoadReportKey.existingSecret(context) ?: return null
        if (!running.compareAndSet(false, true)) return null
        try {
            if (!p.contains(KEY_BEFORE)) {
                // With a first report from this version there is a key, and nothing older to take.
                val before = if (p.contains(KEY_LAST)) 0L else now
                p.edit().putLong(KEY_BEFORE, before).putLong(KEY_LAST, p.getLong(KEY_LAST, now)).commit()
            }
            val last = p.getLong(KEY_LAST, now)
            val pass = app.vela.core.data.RoadReportCleanup.pass(
                http, app.vela.core.nostr.NostrRelays.DEFAULT, secret, now, p.getLong(KEY_BEFORE, 0), last,
            ) ?: return null
            // A report sent meanwhile is not in this pass: the time it is due stands.
            if (p.getLong(KEY_LAST, now) == last) p.edit().putLong(KEY_NEXT, pass.nextS).commit()
            return pass
        } finally {
            running.set(false)
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    // The word "at" keeps these times out of the settings line of a log.
    private const val KEY_NEXT = "road_reports_clean_at"
    private const val KEY_BEFORE = "road_reports_clean_before_at"
    private const val KEY_LAST = "road_reports_last_at"
}

/**
 * Zaps for road reports: a tap on Still there sends [sats] to the driver who made the report,
 * paid by the zap wallet in the app ([app.vela.wallet.ZapWallet]), or by the driver's own wallet
 * through the connection pasted in the settings (Nostr Wallet Connect) when [ownWallet]. Nothing
 * is sent while that wallet is missing or [sats] is 0. The connection string can spend from the
 * wallet up to the budget the wallet gave it: it is kept in the app's no-backup folder and never
 * logged.
 */
object RoadZap {
    val sats = mutableStateOf(app.vela.core.data.RoadZaps.DEFAULT_SATS)

    /** The connected wallet's first relay, shown in the settings; null when none is connected. */
    val wallet = mutableStateOf<String?>(null)

    /** True when the driver's own connected wallet pays, false when the zap wallet does. */
    val ownWallet = mutableStateOf(false)

    val ready: Boolean get() = when {
        ownWallet.value -> sats.value > 0 && wallet.value != null
        else -> app.vela.wallet.ZapWallet.on.value && app.vela.core.data.ZapWalletRules.canZap(app.vela.wallet.ZapWallet.balance.value, sats.value)
    }

    /** True when the zap wallet has sats, but too few for a zap. */
    val low: Boolean get() = !ready && !ownWallet.value && sats.value > 0 && app.vela.wallet.ZapWallet.balance.value > 0

    /** The Lightning address published on the report key's profile, so other drivers can zap
     *  this driver's reports; null when none is published. */
    val receive = mutableStateOf<String?>(null)

    fun init(context: Context) {
        val p = prefs(context)
        sats.value = p.getInt(KEY_SATS, app.vela.core.data.RoadZaps.DEFAULT_SATS)
        wallet.value = p.getString(KEY_WALLET_LABEL, null)
        receive.value = p.getString(KEY_RECEIVE, null)
        ownWallet.value = !app.vela.wallet.ZapWallet.supported || p.getBoolean(KEY_PAYER, wallet.value != null)
    }

    fun setOwnWallet(context: Context, value: Boolean) {
        ownWallet.value = value
        prefs(context).edit().putBoolean(KEY_PAYER, value).apply()
    }

    /** Blocking: publish [address] (null clears it) on the profile of the report key, so other
     *  drivers can zap this driver's reports. False when no relay took it. */
    fun publish(context: Context, http: okhttp3.OkHttpClient, address: String?): Boolean {
        val profile = app.vela.core.nostr.NostrEvent.signed(
            RoadReportKey.secret(context), System.currentTimeMillis() / 1000, 0, emptyList(), app.vela.core.nostr.Zap.profileContent(address),
        ) ?: return false
        val accepted = app.vela.core.nostr.NostrRelays.publish(http, app.vela.core.nostr.NostrRelays.PROFILE, profile)
        android.util.Log.i("VelaRoadReports", "profile ${if (address == null) "cleared" else "published"}, accepted by $accepted relay(s)")
        if (accepted == 0) return false
        receive.value = address
        prefs(context).edit().putString(KEY_RECEIVE, address).putBoolean(KEY_DECLINED, address == null).apply()
        return true
    }

    /** True once the driver took the address off: the zap wallet then publishes none by itself. */
    fun receiveDeclined(context: Context): Boolean = prefs(context).getBoolean(KEY_DECLINED, false)

    fun setSats(context: Context, value: Int) {
        sats.value = value
        prefs(context).edit().putInt(KEY_SATS, value).apply()
    }

    /** Blocking: keep [uri] as the wallet connection. False when it is not a valid one. */
    fun connect(context: Context, uri: String): Boolean {
        val conn = app.vela.core.nostr.WalletConnect.parse(uri) ?: return false
        file(context).writeText(uri.trim())
        val label = conn.relays.first().removePrefix("wss://").removePrefix("WSS://").substringBefore('/')
        prefs(context).edit().putString(KEY_WALLET_LABEL, label).apply()
        wallet.value = label
        return true
    }

    fun disconnect(context: Context) {
        file(context).delete()
        prefs(context).edit().remove(KEY_WALLET_LABEL).apply()
        wallet.value = null
    }

    /** Blocking: the kept wallet connection, or null. */
    fun connection(context: Context): app.vela.core.nostr.WalletConnect.Connection? =
        runCatching { file(context).takeIf { it.exists() }?.readText() }.getOrNull()?.let(app.vela.core.nostr.WalletConnect::parse)

    /** True when [reportId] was zapped already: the ledger, read only. */
    fun zapped(context: Context, reportId: String): Boolean =
        reportId in app.vela.core.data.RoadZaps.Ledger.decode(prefs(context).getString(KEY_LEDGER, null)).ids

    /** Claim a zap of [reportId] for today. OK is saved before it returns, so the payment that
     *  follows can never be made twice. */
    @Synchronized
    fun claim(context: Context, reportId: String): app.vela.core.data.RoadZaps.Claim {
        val p = prefs(context)
        val today = java.time.LocalDate.now().toEpochDay()
        val (claim, ledger) = app.vela.core.data.RoadZaps.claim(
            app.vela.core.data.RoadZaps.Ledger.decode(p.getString(KEY_LEDGER, null)), reportId, today,
        )
        if (claim == app.vela.core.data.RoadZaps.Claim.OK) p.edit().putString(KEY_LEDGER, ledger.encode()).commit()
        return claim
    }

    private fun file(c: Context) = File(c.noBackupFilesDir, "road_zap_wallet")
    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY_SATS = "road_zap_sats"
    private const val KEY_WALLET_LABEL = "road_zap_wallet_label"
    private const val KEY_LEDGER = "road_zap_ledger"
    private const val KEY_RECEIVE = "road_zap_receive_address"
    private const val KEY_DECLINED = "road_zap_receive_declined"
    private const val KEY_PAYER = "road_zap_payer"
}
