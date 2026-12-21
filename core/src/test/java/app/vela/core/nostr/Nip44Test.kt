package app.vela.core.nostr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.security.MessageDigest

/**
 * The official NIP-44 v2 vectors (`nip44.vectors.json` from paulmillr/nip44, the file whose
 * SHA-256 the NIP publishes: 269ed0f6...25040). A payload that matches byte for byte means the
 * HKDF, the padding, ChaCha20 and the MAC all agree with the audited implementations.
 */
class Nip44Test {
    private val v2: JsonObject = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/nostr/nip44.vectors.json")!!.bufferedReader(Charsets.UTF_8).readText(),
    ).jsonObject["v2"]!!.jsonObject
    private val valid = v2["valid"]!!.jsonObject
    private val invalid = v2["invalid"]!!.jsonObject

    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.b(k: String) = Hex.decode(s(k))!!
    private fun sha(b: ByteArray) = Hex.encode(MessageDigest.getInstance("SHA-256").digest(b))

    @Test
    fun conversationKeys() {
        val cases = valid["get_conversation_key"]!!.jsonArray
        assertEquals(35, cases.size)
        for (c in cases.map { it.jsonObject }) {
            assertEquals(c.s("pub2"), c.s("conversation_key"), Nip44.conversationKey(c.b("sec1"), c.b("pub2"))?.let(Hex::encode))
        }
    }

    @Test
    fun badKeysGiveNoConversationKey() {
        val cases = invalid["get_conversation_key"]!!.jsonArray
        assertEquals(8, cases.size)
        for (c in cases.map { it.jsonObject }) {
            assertNull(c.s("note"), Nip44.conversationKey(Hex.decode(c.s("sec1")) ?: ByteArray(0), Hex.decode(c.s("pub2")) ?: ByteArray(0)))
        }
    }

    @Test
    fun messageKeys() {
        val group = valid["get_message_keys"]!!.jsonObject
        val ck = group.b("conversation_key")
        val keys = group["keys"]!!.jsonArray.map { it.jsonObject }
        assertEquals(true, keys.isNotEmpty())
        for (k in keys) {
            val (key, nonce, mac) = Nip44.messageKeys(ck, k.b("nonce"))!!
            assertEquals(k.s("chacha_key"), Hex.encode(key))
            assertEquals(k.s("chacha_nonce"), Hex.encode(nonce))
            assertEquals(k.s("hmac_key"), Hex.encode(mac))
        }
    }

    @Test
    fun paddedLengths() {
        val cases = valid["calc_padded_len"]!!.jsonArray
        assertEquals(24, cases.size)
        for (c in cases.map { it.jsonArray }) {
            assertEquals("len ${c[0]}", c[1].jsonPrimitive.content.toLong(), Nip44.paddedLength(c[0].jsonPrimitive.content.toLong()))
        }
    }

    @Test
    fun encryptAndDecryptBothWays() {
        val cases = valid["encrypt_decrypt"]!!.jsonArray
        assertEquals(10, cases.size)
        for (c in cases.map { it.jsonObject }) {
            val sec1 = c.b("sec1"); val sec2 = c.b("sec2")
            val pub1 = Schnorr.publicKey(sec1)!!; val pub2 = Schnorr.publicKey(sec2)!!
            val ck = Nip44.conversationKey(sec1, pub2)!!
            assertEquals(c.s("conversation_key"), Hex.encode(ck))
            assertArrayEquals("roles swapped", ck, Nip44.conversationKey(sec2, pub1))
            assertEquals(c.s("payload"), Nip44.encrypt(c.s("plaintext"), ck, c.b("nonce")))
            assertEquals(c.s("plaintext"), Nip44.decrypt(c.s("payload"), Nip44.conversationKey(sec2, pub1)!!))
        }
    }

    @Test
    fun longMessagesUpToTheLimit() {
        val cases = valid["encrypt_decrypt_long_msg"]!!.jsonArray.map { it.jsonObject }
        assertEquals(3, cases.size)
        for (c in cases) {
            val text = c.s("pattern").repeat(c["repeat"]!!.jsonPrimitive.int)
            assertEquals(c.s("plaintext_sha256"), sha(text.toByteArray(Charsets.UTF_8)))
            val payload = Nip44.encrypt(text, c.b("conversation_key"), c.b("nonce"))!!
            assertEquals(c.s("payload_sha256"), sha(payload.toByteArray(Charsets.UTF_8)))
            assertEquals(text, Nip44.decrypt(payload, c.b("conversation_key")))
        }
    }

    @Test
    fun badPayloadsAreRefused() {
        val cases = invalid["decrypt"]!!.jsonArray.map { it.jsonObject }
        assertEquals(12, cases.size)
        for (c in cases) assertNull(c.s("note"), Nip44.decrypt(c.s("payload"), c.b("conversation_key")))
    }

    @Test
    fun emptyAndOverlongMessagesAreRefused() {
        val ck = ByteArray(32) { 1 }
        val lengths = invalid["encrypt_msg_lengths"]!!.jsonArray.map { it.jsonPrimitive.int }
        assertEquals(listOf(0, 65536, 100000, 10000000), lengths)
        for (n in lengths) assertNull("len $n", Nip44.encrypt("a".repeat(n), ck))
        // A random nonce still round-trips.
        assertEquals("pay_invoice", Nip44.decrypt(Nip44.encrypt("pay_invoice", ck)!!, ck))
    }
}
