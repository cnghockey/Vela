package app.vela.core.net

import app.vela.core.net.StallGuard.End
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
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class StallGuardTest {
    @Before @After fun reset() { GoogleTransport.interceptor = null; NetTimes.clear() }

    @Test fun `the rest after a stall grows, and an answer ends it`() {
        var now = 0L
        val g = StallGuard { now }
        assertTrue(g.open())
        g.stalled(); g.stalled() // two requests that stalled together
        assertFalse(g.open())
        now = 60_000; assertTrue(g.open())
        g.stalled()
        now += 299_999; assertFalse(g.open())
        now += 1; assertTrue(g.open())
        g.answered(); g.stalled()
        now += 60_000; assertTrue("back to a minute", g.open())
    }

    @Test fun `silence is a stall, progress is not`() {
        val g = StallGuard()
        val slow = g.Watch()
        val done = CountDownLatch(1)
        thread { repeat(6) { Thread.sleep(150); slow.moved() }; done.countDown() }
        assertEquals(End.DONE, slow.await(done, 400, 5_000) { false })
        assertTrue(g.open())
        val t = System.nanoTime()
        assertEquals(End.STALLED, g.Watch().await(CountDownLatch(1), 400, 5_000) { false })
        assertTrue((System.nanoTime() - t) / 1_000_000 < 1_000)
        assertFalse(g.open())
        assertEquals(End.CANCELED, g.Watch().await(CountDownLatch(1), 5_000, 9_000) { true })
        assertEquals(End.TIMEOUT, StallGuard().Watch().await(CountDownLatch(1), 5_000, 300) { false })
    }

    /** A transport that never answers, as Cronet was on a dead connection, and OkHttp behind it. */
    private fun client(stallMs: Long, callS: Long = 2): OkHttpClient {
        val guard = StallGuard()
        GoogleTransport.interceptor = okhttp3.Interceptor { chain ->
            if (!guard.open()) throw IOException("resting")
            val limit = chain.call().timeout().timeoutNanos() / 1_000_000
            throw IOException("stand-in " + guard.Watch().await(CountDownLatch(1), stallMs, limit) { chain.call().isCanceled() })
        }
        return OkHttpClient.Builder().callTimeout(callS, TimeUnit.SECONDS).addInterceptor(GoogleTransport.hook).addInterceptor { c ->
            if (c.call().isCanceled()) throw IOException("Canceled")
            Response.Builder().request(c.request()).protocol(Protocol.HTTP_2).code(200).message("").body("ok".toResponseBody()).build()
        }.build()
    }

    private val ask = Request.Builder().url("https://www.google.com/search?q=secret+words").build()

    @Test fun `a stalled transport leaves OkHttp the time to answer, and is not asked again at once`() {
        val http = client(stallMs = 500)
        val t = System.nanoTime()
        fun ms() = (System.nanoTime() - t) / 1_000_000
        assertEquals("ok", http.newCall(ask).execute().use { it.body!!.string() })
        assertTrue("${ms()} ms", ms() in 400..1_200)
        val first = ms()
        repeat(5) { http.newCall(ask).execute().close() }
        assertTrue("${ms() - first} ms for five more", ms() - first < 300)
        val lines = NetTimes.snapshot()
        assertEquals(6, lines.size)
        assertTrue(lines[0], lines[0].contains("search (stand-in STALLED at ") && lines[0].contains("okhttp h2 200"))
        assertFalse("no words in the log", lines.any { it.contains("secret") || it.contains("http:") || it.contains("https:") })
    }

    @Test fun `with no stall limit the same request fails`() { // the bug: the wait took the whole call
        assertTrue(runCatching { client(stallMs = 60_000, callS = 4).newCall(ask).execute().close() }.isFailure)
        assertTrue(NetTimes.snapshot().single(), NetTimes.snapshot().single().contains("failed: "))
    }

    @Test fun `the log keeps searches apart from requests, and an earlier run's lines`() {
        NetTimes.search("one")
        repeat(NetTimes.KEEP_REQUESTS + 50) { NetTimes.request("search r$it") }
        assertEquals(NetTimes.KEEP_REQUESTS + 1, NetTimes.snapshot().size)
        val saved = NetTimes.snapshot()
        NetTimes.clear()
        NetTimes.search("two")
        NetTimes.restore(saved)
        val got = NetTimes.snapshot()
        assertEquals(listOf("one", "two"), got.filter { " SEARCH " in it }.map { it.substringAfterLast(' ') })
        assertEquals(NetTimes.KEEP_REQUESTS, got.count { " SEARCH " !in it })
        assertEquals("IOException see (url)", NetTimes.why(IOException("see https://a.b/c?q=x")))
    }
}
