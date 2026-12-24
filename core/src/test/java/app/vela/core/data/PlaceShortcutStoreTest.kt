package app.vela.core.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.model.LatLng
import app.vela.core.model.SavedPlace
import app.vela.core.model.ShortcutKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class PlaceShortcutStoreTest {
    private val kept = HashMap<String, String>()
    private val prefs: SharedPreferences = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java),
    ) { proxy, m, args ->
        when (m.name) {
            "getString" -> kept[args[0] as String] ?: args[1]
            "putString" -> { kept[args[0] as String] = args[1] as String; proxy }
            "remove" -> { kept.remove(args[0] as String); proxy }
            "edit" -> proxy
            else -> null
        }
    } as SharedPreferences
    private fun store() = PlaceShortcutStore(object : ContextWrapper(null) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs.also { assertEquals("vela_shortcuts", name) }
        override fun getApplicationContext(): Context = this
    })

    @Test fun `a stand-in outlives the app, the place and a second one`() {
        val home = LatLng(38.55, -121.70); val work = LatLng(38.54, -121.74)
        val a = HomeShield.StandIn(home, LatLng(38.5527123, -121.6954321)); val b = HomeShield.StandIn(work, LatLng(38.5371, -121.7433))
        store().set(ShortcutKind.HOME, SavedPlace("1", "Home", home.lat, home.lng))
        assertEquals(listOf(home), store().places())
        assertTrue(store().standIns().isEmpty())
        store().keep(listOf(a))
        store().keep(store().standIns() + b)
        assertEquals(listOf(a, b), store().standIns())
        store().set(ShortcutKind.HOME, null)
        assertNull(store().get(ShortcutKind.HOME))
        assertEquals(listOf(a, b), store().standIns())
        // Home and Work in a settings file go with their stand-ins, or a new phone would draw new ones.
        assertTrue(kept.keys.all { SettingsBackup.keep("vela_shortcuts", it, places = true) && !SettingsBackup.keep("vela_shortcuts", it, places = false) })
    }

    @Test fun `an entry that cannot be read is no stand-in`() {
        kept["stand_ins"] = "[[1.0,2.0]]"
        assertTrue(store().standIns().isEmpty())
    }
}
