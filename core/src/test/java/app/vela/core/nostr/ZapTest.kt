package app.vela.core.nostr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class ZapTest {
    private val secret = ByteArray(32) { 0x22 }
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test
    fun aLightningAddressGivesItsUrl() {
        assertEquals("https://example.com/.well-known/lnurlp/me.too", Zap.payUrl(" Me.Too@Example.com ").toString())
        for (bad in listOf("noat", "a@b", "@b.com", "a b@c.com", "a@b.com/evil", "a@b.com?x=1", "a@@b.com", "")) {
            assertNull(bad, Zap.payUrl(bad))
        }
    }

    @Test
    fun theProfileAReportKeyPublishes() {
        assertEquals("""{"lud16":"me@example.com"}""", Zap.profileContent("me@example.com"))
        assertEquals("{}", Zap.profileContent(null))
        // What Vela publishes is what Vela (and Roadstr, which reads the same lud16 field) reads.
        val published = NostrEvent.signed(secret, 1_700_000_000, 0, emptyList(), Zap.profileContent("me@example.com"))!!
        assertTrue(NostrEvent.verify(published))
        assertEquals("me@example.com", Zap.address(published))
        assertNull(Zap.address(NostrEvent.signed(secret, 1_700_000_001, 0, emptyList(), Zap.profileContent(null))!!))
    }

    @Test
    fun theAddressComesFromAProfile() {
        fun profile(kind: Int, content: String) = NostrEvent.signed(secret, 1, kind, emptyList(), content)!!
        assertEquals("me@example.com", Zap.address(profile(0, """{"name":"x","lud16":"me@example.com"}""")))
        assertNull(Zap.address(profile(0, """{"name":"x"}""")))
        assertNull(Zap.address(profile(0, """{"lud16":""}""")))
        assertNull(Zap.address(profile(0, "not json")))
        assertNull(Zap.address(profile(1, """{"lud16":"me@example.com"}""")))
    }

    private val payJson = """{"tag":"payRequest","callback":"https://example.com/cb?user=me","minSendable":1000,"maxSendable":100000000,
        "metadata":"[[\"text/plain\",\"hi\"]]","allowsNostr":true,"nostrPubkey":"${"ab".repeat(32)}"}"""

    @Test
    fun anLnurlPayAnswer() {
        val p = Zap.readPayInfo(obj(payJson))!!
        assertEquals(1000, p.minMsat)
        assertEquals(100_000_000, p.maxMsat)
        assertEquals("""[["text/plain","hi"]]""", p.metadata)
        assertTrue(p.zaps)
        assertFalse("zaps need the server's key", Zap.readPayInfo(obj(payJson.replace("\"nostrPubkey\":\"${"ab".repeat(32)}\"", "\"nostrPubkey\":\"\"")))!!.zaps)
        assertFalse(Zap.readPayInfo(obj(payJson.replace("\"allowsNostr\":true", "\"allowsNostr\":false")))!!.zaps)
        assertNull("http callback", Zap.readPayInfo(obj(payJson.replace("https://example.com/cb", "http://example.com/cb"))))
        assertNull("not a pay request", Zap.readPayInfo(obj(payJson.replace("payRequest", "withdrawRequest"))))
        assertNull("min above max", Zap.readPayInfo(obj(payJson.replace("\"minSendable\":1000", "\"minSendable\":200000000"))))
    }

    @Test
    fun theZapRequestAndTheUrlThatCarriesIt() {
        val recipient = "cd".repeat(32)
        val report = "ef".repeat(32)
        val zr = Zap.request(secret, recipient, report, 1315, 21_000, listOf("wss://nos.lol", "wss://relay.damus.io"), 1_700_000_000)!!
        assertTrue(NostrEvent.verify(zr))
        assertEquals(9734, zr.kind)
        assertEquals("", zr.content)
        assertEquals(
            listOf(listOf("relays", "wss://nos.lol", "wss://relay.damus.io"), listOf("amount", "21000"), listOf("p", recipient), listOf("e", report), listOf("k", "1315")),
            zr.tags,
        )
        val text = zr.toJson().toString()
        val url = Zap.invoiceUrl(Zap.readPayInfo(obj(payJson))!!, 21_000, text)
        assertEquals("me", url.queryParameter("user"))
        assertEquals("21000", url.queryParameter("amount"))
        assertEquals("the server gets the exact text whose hash it signs", text, url.queryParameter("nostr"))
        assertNull(Zap.invoiceUrl(Zap.readPayInfo(obj(payJson))!!, 21_000, null).queryParameter("nostr"))
    }

    private val bolt11: Map<String, String> = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/nostr/bolt11-vectors.json")!!.bufferedReader(Charsets.UTF_8).readText(),
    ).jsonObject["examples"]!!.jsonArray.associate { it.jsonObject["title"]!!.jsonPrimitive.content.take(20) to it.jsonObject["invoice"]!!.jsonPrimitive.content }

    @Test
    fun onlyTheAmountAskedForIsPaid() {
        val hashed = bolt11.getValue("Now send \$24 for an ")
        assertNotNull(Zap.checkInvoice(hashed, 2_000_000_000))
        assertNull("another amount", Zap.checkInvoice(hashed, 2_000_000_001))
        assertNull("another amount", Zap.checkInvoice(hashed, 21_000))
        assertNull("testnet", Zap.checkInvoice(bolt11.getValue("The same, on testnet"), 2_000_000_000))
        assertNull("no amount", Zap.checkInvoice(bolt11.getValue("Please make a donati"), 2_000_000_000))
        assertNull("not an invoice", Zap.checkInvoice("lnbc1junk", 2_000_000_000))
        // No description hash, as Wallet of Satoshi sends: the amount still decides.
        assertNotNull(Zap.checkInvoice(bolt11.getValue("Please send \$3 for a"), 250_000_000))
    }

    @Test
    fun aPreimageProvesThePayment() {
        val pre = ByteArray(32) { 7 }
        val inv = Bolt11.Invoice("bc", 21_000, MessageDigest.getInstance("SHA-256").digest(pre), null)
        assertTrue(Zap.proves(inv, Hex.encode(pre)))
        assertTrue(Zap.proves(inv, Hex.encode(pre).uppercase()))
        assertFalse(Zap.proves(inv, Hex.encode(ByteArray(32) { 8 })))
        assertFalse(Zap.proves(inv, null))
        assertFalse(Zap.proves(inv, "zz"))
    }
}
