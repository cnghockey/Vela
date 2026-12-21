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

/**
 * Events from the road-event conformance vectors (`nips/vectors/road-events-v1.json` in
 * jooray/roadbeacon, public domain). They were made by an independent implementation with real
 * BIP-340 signatures, so an id that matches and a signature that verifies mean this code agrees
 * with Roadbeacon and Roadstr byte for byte.
 */
class NostrEventTest {
    private val vectors: JsonObject = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/nostr/road-events-v1.json")!!.bufferedReader().readText(),
    ).jsonObject

    private fun events(group: String): List<Pair<String, NostrEvent>> = vectors[group]!!.jsonArray.map {
        val o = it.jsonObject
        o["name"]!!.jsonPrimitive.content to NostrEvent.fromJson(o["event"]!!.jsonObject)!!
    }

    @Test
    fun everyValidEventHasItsIdAndSignature() {
        val valid = events("valid")
        assertEquals(8, valid.size)
        for ((name, e) in valid) {
            assertEquals(name, e.id, NostrEvent.computeId(e.pubkey, e.createdAt, e.kind, e.tags, e.content))
            assertTrue(name, NostrEvent.verify(e))
        }
    }

    @Test
    fun aBadLayoutStillCarriesAGoodSignatureButATamperedOneFails() {
        // Two vectors fail as Nostr events too: a changed signature, and a created_at past uint32
        // whose id the generator did not recompute (Node's own JSON and SHA-256 agree it does not
        // match). Every other one is well signed and wrong only in its road-event layout.
        val broken = setOf("tampered_signature", "created_at_over_uint32")
        for ((name, e) in events("encode_invalid")) {
            if (name in broken) assertFalse(name, NostrEvent.verify(e))
            else assertTrue(name, NostrEvent.verify(e))
        }
    }

    @Test
    fun anyChangedFieldBreaksTheEvent() {
        val e = events("valid").first().second
        assertFalse(NostrEvent.verify(e.copy(content = "x")))
        assertFalse(NostrEvent.verify(e.copy(createdAt = e.createdAt + 1)))
        assertFalse(NostrEvent.verify(e.copy(tags = e.tags.dropLast(1))))
        assertFalse(NostrEvent.verify(e.copy(id = e.id.uppercase())))
    }

    @Test
    fun aSignedEventVerifiesAndCarriesTheKeysPublicHalf() {
        val secret = ByteArray(32) { (it + 1).toByte() }
        val e = NostrEvent.signed(secret, 1_761_552_000, 1316, listOf(listOf("e", "ab".repeat(32)), listOf("status", "still_there")), "")
        assertNotNull(e)
        assertEquals(Hex.encode(Schnorr.publicKey(secret)!!), e!!.pubkey)
        assertTrue(NostrEvent.verify(e))
        assertNull(NostrEvent.signed(ByteArray(32), 0, 1, emptyList(), ""))
    }

    @Test
    fun serializationEscapesOnlyWhatNip01Names() {
        val s = NostrEvent.serialize("p", 1, 2, listOf(listOf("t", "a\"b")), "x\ny\\z\tq/é")
        assertEquals("[0,\"p\",1,2,[[\"t\",\"a\\\"b\"]],\"x\\ny\\\\z\\tq/é\"]", s)
    }

    @Test
    fun readingRefusesAFieldOfTheWrongType() {
        val o = vectors["valid"]!!.jsonArray.first().jsonObject["event"]!!.jsonObject
        val noKind = JsonObject(o.filterKeys { it != "kind" })
        assertNull(NostrEvent.fromJson(noKind))
        val numberContent = JsonObject(o + ("content" to kotlinx.serialization.json.JsonPrimitive(5)))
        assertNull(NostrEvent.fromJson(numberContent))
    }
}
