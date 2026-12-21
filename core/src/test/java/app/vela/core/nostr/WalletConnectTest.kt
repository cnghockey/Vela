package app.vela.core.nostr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wallet side here is played by the test with its own key, so each request is read the way
 * a wallet reads it, and each answer is made the way a wallet makes it.
 */
class WalletConnectTest {
    private val walletSecret = ByteArray(32) { 0x11 }
    private val walletPub = Hex.encode(Schnorr.publicKey(walletSecret)!!)
    private val clientSecret = ByteArray(32) { 0x22 }
    private val clientPub = Schnorr.publicKey(clientSecret)!!
    private val uri = "nostr+walletconnect://$walletPub?relay=wss%3A%2F%2Frelay.example.com%2Fv1&secret=${Hex.encode(clientSecret)}&lud16=me%40example.com"
    private val conn = WalletConnect.parse(uri)!!

    @Test
    fun aConnectionString() {
        assertEquals(walletPub, conn.walletPubkey)
        assertEquals(listOf("wss://relay.example.com/v1"), conn.relays)
        assertEquals(Hex.encode(clientSecret), Hex.encode(conn.secret))
        assertEquals(Hex.encode(clientPub), conn.clientPubkey)
        assertFalse("the secret never prints", Hex.encode(clientSecret) in conn.toString())
        val two = WalletConnect.parse("nostrwalletconnect://$walletPub?relay=wss://a.example&relay=ws://b.example&relay=wss://a.example&secret=${Hex.encode(clientSecret)}")!!
        assertEquals("plain ws is dropped, a repeat too", listOf("wss://a.example"), two.relays)
    }

    @Test
    fun badConnectionStrings() {
        val s = Hex.encode(clientSecret)
        val bad = listOf(
            "https://$walletPub?relay=wss://a.example&secret=$s",
            "nostr+walletconnect://$walletPub?secret=$s",
            "nostr+walletconnect://$walletPub?relay=ws://a.example&secret=$s",
            "nostr+walletconnect://$walletPub?relay=wss://a.example",
            "nostr+walletconnect://$walletPub?relay=wss://a.example&secret=${"00".repeat(32)}",
            "nostr+walletconnect://$walletPub?relay=wss://a.example&secret=${s.drop(2)}",
            "nostr+walletconnect://${"f".repeat(64)}?relay=wss://a.example&secret=$s",
            "nostr+walletconnect://${walletPub.drop(2)}?relay=wss://a.example&secret=$s",
            "",
        )
        for (u in bad) assertNull(u, WalletConnect.parse(u))
    }

    private fun walletEvent(kind: Int, tags: List<List<String>>, content: String, secret: ByteArray = walletSecret) =
        NostrEvent.signed(secret, 1_700_000_000, kind, tags, content)!!

    @Test
    fun theInfoEventChoosesTheEncryption() {
        val both = WalletConnect.readInfo(conn, walletEvent(13194, listOf(listOf("encryption", "nip44_v2 nip04")), "pay_invoice get_balance"))!!
        assertEquals(WalletConnect.Encryption.NIP44, both.encryption)
        assertTrue(both.canPay)
        assertEquals(WalletConnect.Encryption.NIP04, WalletConnect.readInfo(conn, walletEvent(13194, emptyList(), "pay_invoice"))!!.encryption)
        assertEquals(WalletConnect.Encryption.NIP04, WalletConnect.readInfo(conn, walletEvent(13194, listOf(listOf("encryption", "nip04")), "pay_invoice"))!!.encryption)
        val unknown = WalletConnect.readInfo(conn, walletEvent(13194, listOf(listOf("encryption", "nip44_v3")), "pay_invoice"))!!
        assertNull(unknown.encryption)
        assertFalse(unknown.canPay)
        assertFalse(WalletConnect.readInfo(conn, walletEvent(13194, emptyList(), "get_balance make_invoice"))!!.canPay)
        assertNull("another key's info", WalletConnect.readInfo(conn, walletEvent(13194, emptyList(), "pay_invoice", ByteArray(32) { 0x33 })))
    }

    @Test
    fun theWalletReadsTheRequestInBothSchemes() {
        for (enc in WalletConnect.Encryption.values()) {
            val req = WalletConnect.payRequest(conn, enc, "lnbc210n1example", 1_700_000_000, 1_700_000_050)!!
            assertTrue(NostrEvent.verify(req))
            assertEquals(23194, req.kind)
            assertEquals(conn.clientPubkey, req.pubkey)
            assertEquals(walletPub, req.tag("p"))
            assertEquals("1700000050", req.tag("expiration"))
            assertEquals(if (enc == WalletConnect.Encryption.NIP44) "nip44_v2" else null, req.tag("encryption"))
            val text = when (enc) {
                WalletConnect.Encryption.NIP44 -> Nip44.decrypt(req.content, Nip44.conversationKey(walletSecret, clientPub)!!)
                WalletConnect.Encryption.NIP04 -> Nip04.decrypt(req.content, walletSecret, clientPub)
            }!!
            val o = Json.parseToJsonElement(text).jsonObject
            assertEquals("pay_invoice", o["method"]!!.jsonPrimitive.content)
            assertEquals("lnbc210n1example", o["params"]!!.jsonObject["invoice"]!!.jsonPrimitive.content)
        }
    }

    private fun answer(enc: WalletConnect.Encryption, requestId: String, body: String, secret: ByteArray = walletSecret, e: String = requestId): NostrEvent {
        val content = when (enc) {
            WalletConnect.Encryption.NIP44 -> Nip44.encrypt(body, Nip44.conversationKey(secret, clientPub)!!)!!
            WalletConnect.Encryption.NIP04 -> Nip04.encrypt(body, secret, clientPub)!!
        }
        return walletEvent(23195, listOf(listOf("p", conn.clientPubkey), listOf("e", e)), content, secret)
    }

    @Test
    fun theWalletsAnswerIsRead() {
        val req = "ab".repeat(32)
        val paid = """{"result_type":"pay_invoice","result":{"preimage":"${"cd".repeat(32)}"}}"""
        val failed = """{"result_type":"pay_invoice","error":{"code":"PAYMENT_FAILED","message":"no route"}}"""
        for (enc in WalletConnect.Encryption.values()) {
            val ok = WalletConnect.readResponse(conn, req, answer(enc, req, paid))!!
            assertNull(ok.errorCode)
            assertEquals("cd".repeat(32), ok.preimage)
            val no = WalletConnect.readResponse(conn, req, answer(enc, req, failed))!!
            assertEquals("PAYMENT_FAILED", no.errorCode)
            assertEquals("no route", no.errorMessage)
            assertNull("an answer to another request", WalletConnect.readResponse(conn, req, answer(enc, req, paid, e = "ef".repeat(32))))
            assertNull("an answer from another key", WalletConnect.readResponse(conn, req, answer(enc, req, paid, secret = ByteArray(32) { 0x44 })))
            val forged = answer(enc, req, paid).let { it.copy(sig = it.sig.replaceRange(0, 2, if (it.sig.startsWith("00")) "11" else "00")) }
            assertNull("a broken signature", WalletConnect.readResponse(conn, req, forged))
        }
        val bare = WalletConnect.readResponse(conn, req, answer(WalletConnect.Encryption.NIP44, req, """{"result_type":"pay_invoice","error":{}}"""))
        assertNotNull(bare)
        assertEquals("an error with no code still counts as an error", "OTHER", bare!!.errorCode)
    }

    @Test
    fun whatTheExchangeMeansForTheMoney() {
        val paid = WalletConnect.Response("pay_invoice", null, null, "cd".repeat(32))
        val failed = WalletConnect.Response("pay_invoice", "PAYMENT_FAILED", "no route", null)
        assertEquals(WalletConnect.PayResult.Paid("cd".repeat(32)), WalletConnect.outcome(paid, 1, 0))
        assertEquals(WalletConnect.PayResult.Failed("PAYMENT_FAILED", "no route"), WalletConnect.outcome(failed, 1, 0))
        assertEquals("never sent", WalletConnect.PayResult.NotSent, WalletConnect.outcome(null, 0, 0))
        assertEquals("every relay said no", WalletConnect.PayResult.NotSent, WalletConnect.outcome(null, 2, 2))
        assertEquals("taken, then silence", WalletConnect.PayResult.NoAnswer, WalletConnect.outcome(null, 1, 0))
        assertEquals("one relay said no, one went quiet", WalletConnect.PayResult.NoAnswer, WalletConnect.outcome(null, 2, 1))
    }
}
