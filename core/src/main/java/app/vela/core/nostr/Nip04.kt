package app.vela.core.nostr

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * NIP-04 encryption: AES-256-CBC keyed by the unhashed ECDH x coordinate, written as
 * `<base64 text>?iv=<base64 iv>`. Deprecated by NIP-44, kept because Nostr Wallet Connect still
 * falls back to it for a wallet whose info event names no encryption.
 */
object Nip04 {
    private const val MAX_PAYLOAD_CHARS = 100_000

    /** [plaintext] encrypted from [secret] to [pub], or null for a bad key. */
    fun encrypt(plaintext: String, secret: ByteArray, pub: ByteArray, iv: ByteArray = random16()): String? {
        val key = Schnorr.sharedX(secret, pub) ?: return null
        if (iv.size != 16) return null
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val b64 = Base64.getEncoder()
        return b64.encodeToString(c.doFinal(plaintext.toByteArray(Charsets.UTF_8))) + "?iv=" + b64.encodeToString(iv)
    }

    /** The text of [payload] between [secret] and [pub], or null when it does not decrypt. */
    fun decrypt(payload: String, secret: ByteArray, pub: ByteArray): String? {
        if (payload.length > MAX_PAYLOAD_CHARS) return null
        val parts = payload.split("?iv=")
        if (parts.size != 2) return null
        val key = Schnorr.sharedX(secret, pub) ?: return null
        return runCatching {
            val b64 = Base64.getDecoder()
            val text = b64.decode(parts[0])
            val iv = b64.decode(parts[1])
            if (iv.size != 16 || text.isEmpty() || text.size % 16 != 0) return null
            val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            String(c.doFinal(text), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun random16(): ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }
}
