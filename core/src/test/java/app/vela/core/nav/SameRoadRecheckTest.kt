package app.vela.core.nav

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.data.MapDataSource
import app.vela.core.diag.DiagLog
import app.vela.core.feedback.Haptics
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.voice.VoiceGuide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * The open router's route with Google's line along it the whole way ([Route.followsGoogle]) is not
 * asked for again every 20 s to bring Google's line: there is nothing to bring. A real drive home
 * (2026-12-26) sent the same question six times in two minutes. One straight road in the Davis
 * fixture box, 6 km north.
 */
class SameRoadRecheckTest {
    private val lat = 38.56
    private val lng = -121.72
    private fun at(north: Double) = LatLng(lat + north / 111_320.0, lng)
    private val dest = at(6000.0)

    private fun open(fromY: Double, followsGoogle: Boolean): Route {
        val m = 6000.0 - fromY
        val line = (0..(m / 10).toInt()).map { at(fromY + it * 10.0) } + dest
        val steps = listOf(
            Maneuver(ManeuverType.DEPART, "Head north", line.first(), m, m / 13, road = "Pole Line Road"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", dest, 0.0, 0.0),
        )
        return Route(line, listOf(RouteLeg(m, m / 13, m / 13, steps)), m, m / 13, m / 13, source = RouteSource.OSRM, followsGoogle = followsGoogle)
    }

    private object NoPrefs : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()
        override fun getString(key: String?, defValue: String?) = defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String?, defValue: Int) = defValue
        override fun getLong(key: String?, defValue: Long) = defValue
        override fun getFloat(key: String?, defValue: Float) = defValue
        override fun getBoolean(key: String?, defValue: Boolean) = defValue
        override fun contains(key: String?) = false
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    /** Drives [current] with the last re-check [agoMs] back before each of [rounds] stretches of
     *  road, every answer being [answer]; returns how many re-checks went out. */
    private fun asks(current: Route, agoMs: Long, rounds: Int, answer: (Double) -> Route): Int {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val asked = AtomicInteger()
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, args ->
            if (m.name != "directions") throw AssertionError("unexpected fetch: ${m.name}")
            asked.incrementAndGet()
            listOf(answer(((args[0] as LatLng).lat - lat) * 111_320.0))
        } as MapDataSource
        val s = NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { replayMode = false }
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        s.onNote = { notes += it }
        s.start(current, dest, "Davis Depot")
        val last = NavSession::class.java.getDeclaredField("lastRecheckMs").apply { isAccessible = true }
        var y = 0.0
        repeat(rounds) {
            // The JVM's SystemClock reads 0.
            last.setLong(s, -agoMs)
            val before = asked.get()
            repeat(6) { y += 10.0; s.onLocation(at(y), speedMps = 10.0, accuracyM = 5.0, bearingDeg = 0.0); Thread.sleep(15) }
            // An answer is judged against where the car is: it holds still until that is done.
            val end = System.currentTimeMillis() + 4000
            while (asked.get() > before && notes.count { it.startsWith("recheck: kept current route (same road") } < asked.get() && System.currentTimeMillis() < end) Thread.sleep(10)
        }
        assertEquals("$notes", asked.get(), notes.count { it.startsWith("recheck: kept current route (same road") })
        s.stop()
        return asked.get()
    }

    @Test fun `a route that Google's line follows is not asked for again after 30 s`() {
        assertEquals(0, asks(open(0.0, followsGoogle = true), agoMs = 30_000L, rounds = 2) { open(it, followsGoogle = true) })
    }

    @Test fun `it is asked for again at the usual time, for its traffic`() {
        assertEquals(2, asks(open(0.0, followsGoogle = true), agoMs = 160_000L, rounds = 2) { open(it, followsGoogle = true) })
    }

    @Test fun `the open router's route in place of Google's is asked for again after 30 s`() {
        assertEquals(3, asks(open(0.0, followsGoogle = false), agoMs = 30_000L, rounds = 3) { open(it, followsGoogle = false) })
    }

    @Test fun `once an answer says that Google goes the same way, the quick asking stops`() {
        assertEquals(1, asks(open(0.0, followsGoogle = false), agoMs = 30_000L, rounds = 3) { open(it, followsGoogle = true) })
    }

    @Test fun `a route that is short of something is asked for again whether Google's line follows it or not`() {
        val bare = open(0.0, followsGoogle = true).copy(namesShort = true)
        assertTrue(asks(bare, agoMs = 30_000L, rounds = 1) { open(it, followsGoogle = true).copy(namesShort = true) } == 1)
    }
}
