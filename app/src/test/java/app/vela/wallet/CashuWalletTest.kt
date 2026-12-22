package app.vela.wallet

import app.vela.core.data.ZapWalletRules
import app.vela.core.nostr.Zap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * On demand: the real Cashu library with play sats at public test mints. No real sat moves.
 *
 *   ./gradlew :app:testDebugUnitTest --tests "app.vela.wallet.*" -DvelaCdkLib=/path/to/cdk_ffi.dll
 *
 * The library file is the desktop build of the version in app/build.gradle.kts (cdk-go carries one
 * for each system). Skipped without it, and it needs a network.
 */
class CashuWalletTest {
    @get:Rule val tmp = TemporaryFolder()
    private val mint = "https://testnut.cashu.space"
    // A test mint marks its own invoices as paid, and then no one can pay them: pay another mint's.
    private val otherMint = "https://testnut.cashudevkit.org"

    @Before
    fun library() {
        val lib = System.getProperty("velaCdkLib")
        assumeTrue("no -DvelaCdkLib", lib != null)
        System.setProperty("uniffi.component.cdk_ffi.libraryOverride", lib!!)
    }

    private fun wallet(name: String, at: String = mint) = CashuWallet(File(tmp.root, name), at, ZapWalletRules.ADDRESS_SERVICE)

    private suspend fun funded(name: String, sats: Long, at: String = mint): CashuWallet {
        val w = wallet(name, at).apply { create() }
        val load = w.load(sats)!!
        assertNotNull("the invoice is not readable", app.vela.core.nostr.Bolt11.parse(load.invoice))
        repeat(20) { if (w.loaded(load)) return w; delay(1500) }
        error("the test mint did not mark the invoice as paid")
    }

    private suspend fun invoice(sats: Long) = wallet("payee$sats${System.nanoTime()}", otherMint).apply { create() }.load(sats)!!.invoice

    @Test
    fun addPayRestore() = runBlocking {
        val w = funded("a", 200)
        assertEquals(200, w.balance())

        assertTrue("a fee over the limit", w.pay(invoice(21), 21, maxFee = 0) is CashuWallet.Pay.Refused)
        assertTrue("an invoice for another amount", w.pay(invoice(50), 21, maxFee = 5) is CashuWallet.Pay.Refused)
        assertTrue("more than it holds", w.cost(invoice(500))!!.missing in 300..350)
        assertTrue("more than it holds", w.pay(invoice(500), 500, maxFee = 50) is CashuWallet.Pay.Refused)
        assertEquals("a refused payment costs nothing and holds nothing", 200, w.balance())

        val limit = w.cost(invoice(21))!!.also { assertEquals(0, it.missing) }.fee
        assertEquals("asking for the fee holds nothing", 200, w.balance())
        val paid = w.pay(invoice(21), 21, maxFee = 5) as CashuWallet.Pay.Paid
        assertTrue("fee ${paid.feeSats} of at most $limit", paid.feeSats in 0..limit)
        val left = 200 - 21 - paid.feeSats
        assertEquals(left, w.balance())

        // A closed wallet opens again with the same sats and the same words.
        w.close()
        val again = wallet("a")
        assertEquals(left, again.balance())
        again.create()
        assertEquals("create never replaces the words", w.words(), again.words())
        assertEquals("asking the mint again counts no coin twice", left, again.restore())

        val restored = wallet("restored").apply { create(w.words()) }
        assertEquals("the words alone bring the sats back", left, restored.restore())
    }

    @Test
    fun aZapArrivesWhileTheWalletIsClosed() = runBlocking {
        val w = wallet("z").apply { create() }
        w.sync()
        val address = w.address
        assertNotNull("no address", address)
        w.close()

        // The other driver's side, with the code a zap uses.
        assertNotNull(Zap.plainInvoice(OkHttpClient(), address!!, 21))
        val opened = wallet("z")
        var got = 0L
        repeat(15) { if (got == 0L) { delay(2000); got = opened.sync().received } }
        assertEquals(21, got)
        assertEquals("the address stays the same", address, opened.address)
        assertEquals(21, opened.balance())
    }

    @Test
    fun aMintThatIsDownGivesNoAddress() = runBlocking {
        val w = wallet("down", "https://mint.play.example").apply { create() }
        assertFalse(w.usable())
        assertEquals(0, w.sync().balance)
        assertNull("the zaps would go to another mint", w.address)
    }

    @Test
    fun theDefaultMintIsUsable() = runBlocking {
        val w = wallet("real", ZapWalletRules.DEFAULT_MINT).apply { create() }
        assertTrue(w.usable())
        assertTrue(w.address!!.endsWith("@npub.cash"))
        assertEquals(0, w.balance())
    }

    /** The test mint behind a line that goes dead: what [cut] names gets no answer. With
     *  [reaches] the mint got the request and its answer was lost, without it the mint saw nothing. */
    private inner class Line {
        @Volatile var cut: String? = null
        @Volatile var reaches = false
        private val server = java.net.ServerSocket(0)
        private val http = OkHttpClient()
        val url = "http://127.0.0.1:${server.localPort}"
        init { kotlin.concurrent.thread(isDaemon = true) { while (true) server.accept().let { s -> kotlin.concurrent.thread(isDaemon = true) { runCatching { serve(s) } } } } }

        private fun serve(s: java.net.Socket) {
            val i = s.getInputStream()
            val head = StringBuilder().apply { while (!endsWith("\r\n\r\n")) append(i.read().toChar()) }.toString()
            val (method, path) = head.split(" ")
            val length = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
            val body = ByteArray(length).also { java.io.DataInputStream(i).readFully(it) }
            val dead = cut?.let { "$method $path".startsWith(it) } == true
            if (dead && !reaches) Thread.sleep(600_000)
            val r = okhttp3.Request.Builder().url(mint + path)
                .method(method, if (method == "GET") null else okhttp3.RequestBody.create(null, body)).header("Content-Type", "application/json").build()
            http.newCall(r).execute().use { a ->
                val out = a.body!!.bytes()
                if (dead) Thread.sleep(600_000)
                s.getOutputStream().run { write("HTTP/1.1 ${a.code} x\r\nContent-Type: application/json\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray() + out); flush() }
                s.close()
            }
        }
    }

    @Test
    fun aPaymentWhoseLineDiesLosesNothing() = runBlocking {
        for (reaches in listOf(false, true)) {
            val line = Line()
            val w = funded("line$reaches", 200, line.url)
            line.reaches = reaches
            line.cut = "POST /v1/melt/bolt11"
            val bill = invoice(21)
            val t = System.nanoTime()
            val r = w.pay(bill, 21, 5)
            val s = (System.nanoTime() - t) / 1_000_000_000
            println("line dead, request ${if (reaches) "arrived" else "lost"}: $r in $s s, balance ${w.balance()}")
            assertTrue("took $s s", s < 95)
            assertTrue("$r", if (reaches) r !is CashuWallet.Pay.Refused else r == CashuWallet.Pay.Unknown)
            line.cut = null
            delay(2000)
            w.sync()
            println("line back: balance ${w.balance()}")
            // The mint may take a sat for changing coins to the right sizes before the payment.
            assertTrue("balance ${w.balance()}", w.balance() in if (reaches) 173L..179L else 199L..200L)
        }
    }

    @Test
    fun addedSatsWhoseLineDiesArrive() = runBlocking {
        val line = Line().apply { reaches = true; cut = "POST /v1/mint/bolt11" }
        val w = wallet("add", line.url).apply { create() }
        val load = w.load(200)!!
        delay(4000)
        val t = System.nanoTime()
        assertFalse(w.loaded(load))
        println("add, line dead: ${(System.nanoTime() - t) / 1_000_000_000} s, balance ${w.balance()}")
        line.cut = null
        w.sync()
        println("add, line back: balance ${w.balance()}")
        assertEquals(200, w.balance())
    }

    @Test
    fun wordsAreChecked() {
        val real = wallet("w").apply { create() }.words()
        assertEquals(12, real.split(" ").size)
        assertTrue(CashuWallet.validWords(real))
        assertFalse(CashuWallet.validWords(List(12) { "abandon" }.joinToString(" ")))
        assertNotEquals(real, wallet("w2").apply { create() }.words())
    }

    @Test
    fun twoPaymentsAtOnceBothCount() = runBlocking {
        val w = funded("p", 200)
        val r = listOf(invoice(10), invoice(10)).map { async { w.pay(it, 10, 5) as CashuWallet.Pay.Paid } }.awaitAll()
        assertEquals(200 - 20 - r.sumOf { it.feeSats }, w.balance())
    }
}
