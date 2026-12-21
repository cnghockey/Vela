package app.vela.core.nostr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * NIP-04 against `nip04-vectors.json`, made with nostr-tools 2.26.1 and Node's own AES: each
 * fixed-IV payload was read back by nostr-tools before it was saved, and each case also carries
 * a payload nostr-tools made itself with a random IV.
 */
class Nip04Test {
    private val cases: List<JsonObject> = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/nostr/nip04-vectors.json")!!.bufferedReader(Charsets.UTF_8).readText(),
    ).jsonObject["nip04"]!!.jsonArray.map { it.jsonObject }

    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.b(k: String) = Hex.decode(s(k))!!

    @Test
    fun theSharedSecretIsTheUnhashedX() {
        assertEquals(3, cases.size)
        for (c in cases) {
            assertEquals(c.s("shared_x"), Schnorr.sharedX(c.b("sec1"), c.b("pub2"))?.let(Hex::encode))
            assertEquals(c.s("shared_x"), Schnorr.sharedX(c.b("sec2"), c.b("pub1"))?.let(Hex::encode))
        }
    }

    @Test
    fun aFixedIvGivesThePayloadNostrToolsReads() {
        for (c in cases) assertEquals(c.s("plaintext"), c.s("payload"), Nip04.encrypt(c.s("plaintext"), c.b("sec1"), c.b("pub2"), c.b("iv")))
    }

    @Test
    fun payloadsFromNostrToolsDecrypt() {
        for (c in cases) {
            assertEquals(c.s("plaintext"), Nip04.decrypt(c.s("payload_by_nostr_tools"), c.b("sec2"), c.b("pub1")))
            assertEquals(c.s("plaintext"), Nip04.decrypt(c.s("payload"), c.b("sec2"), c.b("pub1")))
        }
    }

    @Test
    fun aWrongKeyOrABrokenPayloadGivesNoText() {
        val c = cases[1]
        val other = Schnorr.publicKey(ByteArray(32).also { it[31] = 7 })!!
        assertNotEquals(c.s("plaintext"), Nip04.decrypt(c.s("payload"), c.b("sec2"), other))
        assertNull(Nip04.decrypt(c.s("payload").replace("?iv=", "&iv="), c.b("sec2"), c.b("pub1")))
        assertNull(Nip04.decrypt(c.s("payload").substringBefore("?iv=") + "?iv=AAAA", c.b("sec2"), c.b("pub1")))
        assertNull(Nip04.decrypt("not base64!?iv=AAECAwQFBgcICQoLDA0ODw==", c.b("sec2"), c.b("pub1")))
    }
}
