package app.vela.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.data.NoGoogle
import app.vela.core.data.RoutingPrefs
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.net.GoogleViaTor
import app.vela.net.TorLink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the chooser says a route has no live traffic because of Tor, and when the question
 *  "Turn on Tor for NavSTR?" is due. */
class HideAddressTest {
    private val traffic = RoutingPrefs.googleTraffic

    @After fun back() { GoogleViaTor.on = false; NoGoogle.enabled = false; RoutingPrefs.googleTraffic = traffic }

    private fun route(inTraffic: Double?, offline: Boolean = false) =
        Route(polyline = emptyList(), legs = emptyList(), distanceMeters = 1000.0, durationSeconds = 100.0, durationInTrafficSeconds = inTraffic, offline = offline)

    @Test fun saidOnlyWhenTheSettingIsWhyTheTrafficIsMissing() {
        val bare = listOf(route(null))
        RoutingPrefs.googleTraffic = true
        assertFalse("setting off", HideAddress.missedTraffic(TravelMode.DRIVE, bare))
        GoogleViaTor.on = true
        assertTrue(HideAddress.missedTraffic(TravelMode.DRIVE, bare))
        assertFalse("one has it", HideAddress.missedTraffic(TravelMode.DRIVE, bare + route(120.0)))
        assertFalse("no route", HideAddress.missedTraffic(TravelMode.DRIVE, emptyList()))
        assertFalse("on foot", HideAddress.missedTraffic(TravelMode.WALK, bare))
        assertFalse("planned on the phone", HideAddress.missedTraffic(TravelMode.DRIVE, listOf(route(null, offline = true))))
        RoutingPrefs.googleTraffic = false
        assertFalse("traffic only when asked for", HideAddress.missedTraffic(TravelMode.DRIVE, bare))
        RoutingPrefs.googleTraffic = true
        NoGoogle.enabled = true
        assertFalse("Google is off altogether", HideAddress.missedTraffic(TravelMode.DRIVE, bare))
    }

    @Test fun theCardAsksOnlyWhenGoogleWasNeededAndTorCouldBeThere() {
        fun asks(uses: Boolean = true, missed: Boolean = true, silent: Boolean = false, online: Boolean = true, state: TorLink.State = TorLink.State.UNREACHABLE) =
            HideAddress.asks(uses, missed, silent, online, state)
        assertTrue(asks())
        assertTrue("it stays while Tor tries", asks(state = TorLink.State.CONNECTING))
        assertFalse("the setting is off, or the user goes on without", asks(uses = false))
        assertFalse("Google was not needed", asks(missed = false))
        assertFalse("no network: Tor has nothing to do with it", asks(online = false))
        for (s in listOf(TorLink.State.CONNECTED, TorLink.State.OFF, TorLink.State.UNSUPPORTED)) assertFalse("$s", asks(state = s))
        assertTrue("Tor says it is connected and Google does not answer", asks(silent = true, state = TorLink.State.CONNECTED))
        assertFalse(asks(silent = true, online = false))
        assertFalse(asks(silent = true, uses = false))
    }

    /** What the phone keeps, as a map. */
    private fun prefs(kept: MutableMap<String, Any?>): SharedPreferences =
        java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java)) { p, m, a ->
            when (m.name) {
                "edit" -> p
                "putBoolean" -> { kept[a[0] as String] = a[1]; p }
                "contains" -> a[0] in kept
                "apply" -> null
                else -> error("not expected here: ${m.name}")
            }
        } as SharedPreferences

    @Test fun askedOnceAndOnlyWhereTheAnswerMatters() {
        val fresh = prefs(mutableMapOf())
        assertTrue(HideAddress.unanswered(fresh, googleFree = false, supported = true))
        assertFalse("Google is off", HideAddress.unanswered(fresh, googleFree = true, supported = true))
        assertFalse("no Tor for this chip", HideAddress.unanswered(fresh, googleFree = false, supported = false))
        for (was in listOf(true, false)) {
            assertFalse("set to $was before", HideAddress.unanswered(prefs(mutableMapOf("google_via_tor" to was)), googleFree = false, supported = true))
        }
    }

    @Test fun aNoIsKeptSoItIsNotAskedAgain() {
        val kept = mutableMapOf<String, Any?>()
        val p = prefs(kept)
        val phone: Context = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int) = p.also { assertEquals("vela_settings", name) }
        }
        HideAddress.answer(phone, false)
        assertEquals(mapOf<String, Any?>("google_via_tor" to false), kept)
        assertFalse(HideAddress.unanswered(p, googleFree = false, supported = true))
        assertFalse("and nothing was turned on", HideAddress.on.value || GoogleViaTor.on)
    }
}
