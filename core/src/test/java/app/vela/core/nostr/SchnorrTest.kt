package app.vela.core.nostr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The official BIP-340 test vectors (`bip-0340/test-vectors.csv` in bitcoin/bips): every vector
 * with a secret key must give its exact public key and signature, and every vector must verify
 * or fail as the file says.
 */
class SchnorrTest {
    private class Vector(
        val index: String, val secret: String, val pub: String, val aux: String,
        val msg: String, val sig: String, val ok: Boolean,
    )

    private val vectors: List<Vector> = javaClass.getResourceAsStream("/nostr/bip340-vectors.csv")!!
        .bufferedReader().readLines().drop(1).filter { it.isNotBlank() }.map { line ->
            val c = line.split(',')
            Vector(c[0], c[1], c[2], c[3], c[4], c[5], c[6] == "TRUE")
        }

    @Test
    fun theFileHoldsEveryVector() {
        assertEquals(19, vectors.size)
    }

    @Test
    fun signingGivesTheExactKeyAndSignature() {
        var signed = 0
        for (v in vectors.filter { it.secret.isNotEmpty() }) {
            val secret = hex(v.secret)
            assertArrayEquals("vector ${v.index} public key", hex(v.pub), Schnorr.publicKey(secret))
            assertArrayEquals("vector ${v.index} signature", hex(v.sig), Schnorr.sign(hex(v.msg), secret, hex(v.aux)))
            signed++
        }
        assertEquals(8, signed)
    }

    @Test
    fun verificationAgreesWithEveryVector() {
        for (v in vectors) {
            assertEquals("vector ${v.index}", v.ok, Schnorr.verify(hex(v.msg), hex(v.pub), hex(v.sig)))
        }
    }

    @Test
    fun aKeyOutsideTheGroupIsRefused() {
        assertNull(Schnorr.publicKey(ByteArray(32)))
        assertNull(Schnorr.publicKey(hex("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141")))
        assertFalse(Schnorr.validSecret(ByteArray(31) { 1 }))
        assertNotNull(Schnorr.publicKey(ByteArray(32) { if (it == 31) 1 else 0 }))
    }

    @Test
    fun aChangedMessageFailsTheSignature() {
        val v = vectors.first { it.secret.isNotEmpty() && it.msg.isNotEmpty() }
        val msg = hex(v.msg)
        msg[0] = (msg[0].toInt() xor 1).toByte()
        assertFalse(Schnorr.verify(msg, hex(v.pub), hex(v.sig)))
    }

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
