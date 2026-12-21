package app.vela.core.nostr

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * NIP-44 version 2 encryption, the scheme Nostr Wallet Connect prefers: an HKDF conversation key
 * from the two keys, ChaCha20 for the text, HMAC-SHA256 over nonce and text. ChaCha20 is written
 * here because Android does not promise the raw cipher. Messages longer than 65,535 bytes (the
 * newer six-byte length prefix) are refused: a wallet request or answer is a few hundred bytes.
 */
object Nip44 {
    const val MAX_PLAINTEXT = 65_535
    private const val VERSION: Byte = 2
    // Base64 of the longest payload this accepts: 1 + 32 + (2 + 65,536) + 32 bytes.
    private const val MAX_PAYLOAD_CHARS = 87_472

    private val SALT = "nip44-v2".toByteArray(Charsets.UTF_8)

    /** The key two parties share: HKDF-extract of the ECDH x coordinate. Null for a bad key. */
    fun conversationKey(secret: ByteArray, pub: ByteArray): ByteArray? =
        Schnorr.sharedX(secret, pub)?.let { hmac(SALT, it) }

    /** ChaCha20 key (32 bytes), ChaCha20 nonce (12) and HMAC key (32) for one message. */
    fun messageKeys(conversationKey: ByteArray, nonce: ByteArray): Triple<ByteArray, ByteArray, ByteArray>? {
        if (conversationKey.size != 32 || nonce.size != 32) return null
        // HKDF-expand to 76 bytes: three HMAC blocks of 32.
        val out = ByteArray(96)
        var prev = ByteArray(0)
        for (i in 1..3) {
            prev = hmac(conversationKey, prev + nonce + byteArrayOf(i.toByte()))
            System.arraycopy(prev, 0, out, (i - 1) * 32, 32)
        }
        return Triple(out.copyOfRange(0, 32), out.copyOfRange(32, 44), out.copyOfRange(44, 76))
    }

    /** The padded size of a message of [len] bytes: 32, then steps of an eighth of the next
     *  power of two. */
    fun paddedLength(len: Long): Long {
        if (len <= 32) return 32
        val nextPower = 1L shl (64 - java.lang.Long.numberOfLeadingZeros(len - 1))
        val chunk = if (nextPower <= 256) 32 else nextPower / 8
        return chunk * ((len - 1) / chunk + 1)
    }

    /** [plaintext] encrypted for [conversationKey], or null when it is empty or too long. */
    fun encrypt(plaintext: String, conversationKey: ByteArray, nonce: ByteArray = random32()): String? {
        val text = plaintext.toByteArray(Charsets.UTF_8)
        if (text.isEmpty() || text.size > MAX_PLAINTEXT) return null
        val (key, chachaNonce, hmacKey) = messageKeys(conversationKey, nonce) ?: return null
        val padded = ByteArray(2 + paddedLength(text.size.toLong()).toInt())
        padded[0] = (text.size ushr 8).toByte()
        padded[1] = text.size.toByte()
        System.arraycopy(text, 0, padded, 2, text.size)
        val cipher = chacha20(key, chachaNonce, padded)
        val mac = hmac(hmacKey, nonce + cipher)
        return Base64.getEncoder().encodeToString(byteArrayOf(VERSION) + nonce + cipher + mac)
    }

    /** The text of [payload], or null when it is not a version 2 payload for [conversationKey]
     *  or fails any check: length, MAC, padding. */
    fun decrypt(payload: String, conversationKey: ByteArray): String? {
        if (payload.isEmpty() || payload[0] == '#') return null
        if (payload.length < 132 || payload.length > MAX_PAYLOAD_CHARS) return null
        val data = runCatching { Base64.getDecoder().decode(payload) }.getOrNull() ?: return null
        if (data.size < 99 || data[0] != VERSION) return null
        val nonce = data.copyOfRange(1, 33)
        val cipher = data.copyOfRange(33, data.size - 32)
        val mac = data.copyOfRange(data.size - 32, data.size)
        val (key, chachaNonce, hmacKey) = messageKeys(conversationKey, nonce) ?: return null
        if (!MessageDigest.isEqual(hmac(hmacKey, nonce + cipher), mac)) return null
        val padded = chacha20(key, chachaNonce, cipher)
        val len = ((padded[0].toInt() and 0xff) shl 8) or (padded[1].toInt() and 0xff)
        if (len == 0 || 2 + len > padded.size) return null
        if (padded.size.toLong() != 2 + paddedLength(len.toLong())) return null
        return String(padded, 2, len, Charsets.UTF_8)
    }

    private fun hmac(key: ByteArray, msg: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(msg) }

    private fun random32(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }

    /** RFC 8439 ChaCha20 with the block counter starting at 0, as NIP-44 uses it. */
    internal fun chacha20(key: ByteArray, nonce: ByteArray, input: ByteArray): ByteArray {
        require(key.size == 32 && nonce.size == 12)
        fun le(b: ByteArray, i: Int) =
            (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8) or
                ((b[i + 2].toInt() and 0xff) shl 16) or ((b[i + 3].toInt() and 0xff) shl 24)
        val state = IntArray(16)
        state[0] = 0x61707865; state[1] = 0x3320646e; state[2] = 0x79622d32; state[3] = 0x6b206574
        for (i in 0 until 8) state[4 + i] = le(key, i * 4)
        for (i in 0 until 3) state[13 + i] = le(nonce, i * 4)
        val out = ByteArray(input.size)
        val x = IntArray(16)
        var counter = 0
        var pos = 0
        while (pos < input.size) {
            state[12] = counter++
            state.copyInto(x)
            repeat(10) {
                quarter(x, 0, 4, 8, 12); quarter(x, 1, 5, 9, 13); quarter(x, 2, 6, 10, 14); quarter(x, 3, 7, 11, 15)
                quarter(x, 0, 5, 10, 15); quarter(x, 1, 6, 11, 12); quarter(x, 2, 7, 8, 13); quarter(x, 3, 4, 9, 14)
            }
            for (i in 0 until 16) {
                val w = x[i] + state[i]
                for (b in 0 until 4) {
                    val at = pos + i * 4 + b
                    if (at < input.size) out[at] = (input[at].toInt() xor (w ushr (8 * b))).toByte()
                }
            }
            pos += 64
        }
        return out
    }

    private fun quarter(x: IntArray, a: Int, b: Int, c: Int, d: Int) {
        x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] xor x[a], 16)
        x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] xor x[c], 12)
        x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] xor x[a], 8)
        x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] xor x[c], 7)
    }
}
