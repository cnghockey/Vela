package app.vela.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateOf
import app.vela.core.data.NoGoogle
import app.vela.core.data.RoutingPrefs
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.net.GoogleViaTor
import app.vela.net.TorLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * "Tor: hide my IP from Google" (Settings > Privacy, pref `google_via_tor`, off by
 * default): every request to Google goes through Tor and nothing else does. Mirrored into the
 * `:core` rule [GoogleViaTor]; [TorLink] runs Tor. While Tor is not connected Google is not asked
 * and the open sources answer.
 */
object HideAddress {
    val on = mutableStateOf(false)

    /** Before anything can ask Google. */
    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
        if (on.value) TorLink.start(context)
        GoogleViaTor.on = on.value
    }

    fun set(context: Context, value: Boolean) {
        if (value == on.value) return
        on.value = value
        Onboarding.showHideAddress.value = false // answered in Settings before the question showed
        prefs(context).edit().putBoolean(KEY, value).apply()
        if (value) TorLink.start(context) // first, so that a request already waits for it
        GoogleViaTor.on = value
        if (!value) TorLink.stop()
        // The session Google knows from one address must not turn up at the other.
        app.vela.web.SessionRotation.startNewNow(context, "with the address setting")
        CoroutineScope(Dispatchers.Main).launch { app.vela.web.WebTor.prepare() }
    }

    /** Is the question [HideAddressPage] due? Once, and only where the answer matters: Google is
     *  used and Tor runs on this chip. A setting that was ever written, here or in Settings, is an
     *  answer. */
    fun unanswered(context: Context): Boolean = unanswered(prefs(context), GoogleFree.on.value, TorLink.supported(context))

    internal fun unanswered(p: SharedPreferences, googleFree: Boolean, supported: Boolean): Boolean = supported && !googleFree && !p.contains(KEY)

    /** The answer. A No is written too, though it changes nothing: that is what ends the question. */
    fun answer(context: Context, hide: Boolean) {
        if (hide == on.value) prefs(context).edit().putBoolean(KEY, hide).apply() else set(context, hide)
    }

    /** Did a drive's routes come back with no live traffic because Google could not be asked, or
     *  refused, through Tor? Without the setting a refusal is Google's; with it the user is told. */
    fun missedTraffic(mode: TravelMode, routes: List<Route>): Boolean =
        GoogleViaTor.on && !NoGoogle.enabled && RoutingPrefs.googleTraffic && mode == TravelMode.DRIVE &&
            routes.isNotEmpty() && routes.none { it.hasLiveTraffic || it.offline }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "google_via_tor"
}
