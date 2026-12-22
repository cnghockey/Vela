package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.RouteEngine
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.SearchResult
import app.vela.core.model.TravelMode
import app.vela.core.net.NetTimes
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.SocketTimeoutException

/** One search is up to five requests. The ones beside page one may hang without holding the list
 *  back (user 2026-12-21: "it spins and spins for over 20 sec to 30 sec"). */
class SearchStallTest {
    private val at = LatLng(38.5449, -121.7405) // Davis
    private val hangMs = 12_000L // the shared client's call deadline

    @Before @After fun reset() { SessionHeal.clear(); SearchRefusal.clear(); NetTimes.clear() }

    private fun context(): Context {
        val dir = kotlin.io.path.createTempDirectory("vela-stall").toFile().apply { deleteOnExit() }
        @Suppress("UNCHECKED_CAST")
        val prefs = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java)) { proxy, m, args ->
            when (m.name) {
                "edit", "putBoolean", "putString", "putInt", "putLong", "putFloat", "putStringSet", "remove", "clear" -> proxy
                "commit", "equals", "contains" -> false
                "getBoolean", "getString", "getInt", "getLong", "getFloat", "getStringSet" -> args?.getOrNull(1)
                "getAll" -> emptyMap<String, Any>()
                "hashCode" -> 0
                else -> null
            }
        } as SharedPreferences
        return object : ContextWrapper(null) {
            override fun getFilesDir() = dir
            override fun getCacheDir() = dir
            override fun getSharedPreferences(name: String?, mode: Int) = prefs
        }
    }

    private val noEngine = object : RouteEngine {
        override fun isReady(mode: TravelMode) = false
        override fun route(origin: LatLng, destination: LatLng, mode: TravelMode, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, departBearingDeg: Double?, maxMs: Long?) = emptyList<Route>()
    }

    private fun page(tag: String): String {
        val rows = (0 until 20).joinToString(",") { i ->
            val c = MutableList(20) { "null" }
            c[9] = "[null,null,${38.5449 + i * 0.001},-121.7405]"; c[10] = "\"0x$tag$i:0x$i\""; c[11] = "\"Pizza $tag $i\""; c[13] = "[\"Pizza restaurant\"]"
            "[null,[${c.joinToString(",")}]]"
        }
        return ")]}'\n[" + List(64) { "null" }.joinToString(",") + ",[$rows]]"
    }

    private fun which(r: Request): String {
        val pb = r.url.queryParameter("pb").orEmpty()
        return when {
            r.url.encodedPath != "/search" -> "start page"
            "!8i20" in pb -> "page 2"
            "!8i40" in pb -> "page 3"
            (Regex("!1d([0-9.]+)").find(pb)!!.groupValues[1].toDouble()) < 5_000 -> "nearby"
            else -> "page 1"
        }
    }

    /** A search for pizza with every request in [hang] answering nothing for [hangMs]. */
    private fun search(vararg hang: String): Pair<SearchResult, Long> {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val w = which(r)
            if (w in hang) { Thread.sleep(hangMs); throw SocketTimeoutException("no answer") }
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("").body((if (w == "start page") "" else page(w.takeLast(1))).toResponseBody()).build()
        }.build()
        val ctx = context()
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        SessionHeal.began() // the start page is opened again
        val t = System.nanoTime()
        val r = runBlocking { source.search("pizza", at, 12_000.0, rankFrom = at) }
        return r to (System.nanoTime() - t) / 1_000_000
    }

    @Test fun `nothing hangs, every page is in the list`() {
        val (r, ms) = search()
        assertEquals(80, r.places.size)
        assertEquals(3, r.nextPage)
        assertTrue("$ms ms", ms < 2_400)
        assertTrue(NetTimes.snapshot().toString(), NetTimes.snapshot().last().contains("80 places"))
        assertFalse(NetTimes.snapshot().any { "pizza" in it.lowercase() })
    }

    @Test fun `everything beside page one hangs, page one still shows`() {
        val (r, ms) = search("start page", "nearby", "page 2", "page 3")
        assertEquals(20, r.places.size)
        assertEquals("More results asks for the rest", 1, r.nextPage)
        assertTrue("$ms ms", ms in 5_000..6_500)
    }

    @Test fun `one late page keeps the other`() {
        val (r, ms) = search("page 2")
        assertEquals(60, r.places.size)
        assertEquals(1, r.nextPage)
        assertTrue("$ms ms", ms < 4_000)
    }

    @Test fun `page one hangs, the places near the user show`() {
        val (r, ms) = search("page 1")
        assertEquals(20, r.places.size)
        assertEquals(0, r.nextPage)
        assertTrue("$ms ms", ms < 6_000)
    }

    @Test fun `every search request hangs, the failure is told apart from an empty answer`() {
        val t = System.nanoTime()
        assertTrue(runCatching { search("page 1", "nearby") }.exceptionOrNull() is SocketTimeoutException)
        assertTrue((System.nanoTime() - t) / 1_000_000 < hangMs + 1_000)
        assertTrue(NetTimes.snapshot().toString(), NetTimes.snapshot().any { "page one failed" in it })
    }
}
