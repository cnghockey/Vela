package app.vela.core.nostr

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * A Nostr event (NIP-01): who wrote it ([pubkey]), when ([createdAt], Unix seconds), what kind it
 * is, its [tags] and [content], its [id] (the SHA-256 of the serialized fields) and [sig] (a
 * BIP-340 signature of the id). The three hex fields are lowercase.
 */
data class NostrEvent(
    val id: String,
    val pubkey: String,
    val createdAt: Long,
    val kind: Int,
    val tags: List<List<String>>,
    val content: String,
    val sig: String,
) {
    /** The value of the first tag named [name], or null. */
    fun tag(name: String): String? = tags.firstOrNull { it.size >= 2 && it[0] == name }?.get(1)

    /** The event as JSON, for an EVENT message. */
    fun toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("pubkey", pubkey)
        put("created_at", createdAt)
        put("kind", kind)
        put("tags", JsonArray(tags.map { t -> JsonArray(t.map { JsonPrimitive(it) }) }))
        put("content", content)
        put("sig", sig)
    }

    companion object {
        private val random = SecureRandom()

        /**
         * The text the id hashes: `[0,pubkey,created_at,kind,tags,content]`, no spaces, with the
         * seven escapes NIP-01 names and every other character as it is.
         */
        fun serialize(pubkey: String, createdAt: Long, kind: Int, tags: List<List<String>>, content: String): String {
            val sb = StringBuilder()
            sb.append("[0,"); quote(pubkey, sb); sb.append(',').append(createdAt).append(',').append(kind).append(",[")
            tags.forEachIndexed { i, t ->
                if (i > 0) sb.append(',')
                sb.append('[')
                t.forEachIndexed { j, v -> if (j > 0) sb.append(','); quote(v, sb) }
                sb.append(']')
            }
            sb.append("],"); quote(content, sb); sb.append(']')
            return sb.toString()
        }

        private fun quote(s: String, sb: StringBuilder) {
            sb.append('"')
            for (c in s) {
                when (c.code) {
                    0x0A -> sb.append("\\n")
                    0x22 -> sb.append("\\\"")
                    0x5C -> sb.append("\\\\")
                    0x0D -> sb.append("\\r")
                    0x09 -> sb.append("\\t")
                    0x08 -> sb.append("\\b")
                    0x0C -> sb.append("\\f")
                    else -> sb.append(c)
                }
            }
            sb.append('"')
        }

        /** The id of an event with these fields, lowercase hex. */
        fun computeId(pubkey: String, createdAt: Long, kind: Int, tags: List<List<String>>, content: String): String =
            Hex.encode(MessageDigest.getInstance("SHA-256").digest(serialize(pubkey, createdAt, kind, tags, content).toByteArray(Charsets.UTF_8)))

        /** An event signed with [secret], or null when [secret] is not a valid key. [aux] is
         *  fresh randomness unless a test fixes it. */
        fun signed(
            secret: ByteArray, createdAt: Long, kind: Int, tags: List<List<String>>, content: String,
            aux: ByteArray = ByteArray(32).also { random.nextBytes(it) },
        ): NostrEvent? {
            val pub = Schnorr.publicKey(secret) ?: return null
            val pubHex = Hex.encode(pub)
            val id = computeId(pubHex, createdAt, kind, tags, content)
            val sig = Schnorr.sign(Hex.decode(id)!!, secret, aux) ?: return null
            return NostrEvent(id, pubHex, createdAt, kind, tags, content, Hex.encode(sig))
        }

        /** True when [e]'s id is the hash of its fields and [sig] signs that id with [pubkey]. */
        fun verify(e: NostrEvent): Boolean {
            if (computeId(e.pubkey, e.createdAt, e.kind, e.tags, e.content) != e.id) return false
            val id = Hex.decode(e.id) ?: return false
            val pub = Hex.decode(e.pubkey) ?: return false
            val sig = Hex.decode(e.sig) ?: return false
            return Schnorr.verify(id, pub, sig)
        }

        /** An event read from relay JSON, or null when a field is missing or of the wrong type. */
        fun fromJson(o: JsonObject): NostrEvent? {
            fun str(k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val tags = (o["tags"] as? JsonArray)?.map { t ->
                (t as? JsonArray)?.map { v -> (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null } ?: return null
            } ?: return null
            return NostrEvent(
                id = str("id") ?: return null,
                pubkey = str("pubkey") ?: return null,
                createdAt = (o["created_at"] as? JsonPrimitive)?.longOrNull ?: return null,
                kind = (o["kind"] as? JsonPrimitive)?.intOrNull ?: return null,
                tags = tags,
                content = str("content") ?: return null,
                sig = str("sig") ?: return null,
            )
        }
    }
}

/** Lowercase hex, the spelling Nostr uses for ids, keys and signatures. */
object Hex {
    private const val DIGITS = "0123456789abcdef"

    fun encode(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) { sb.append(DIGITS[(x.toInt() shr 4) and 15]); sb.append(DIGITS[x.toInt() and 15]) }
        return sb.toString()
    }

    /** The bytes of [s], or null when it is not lowercase hex of even length. */
    fun decode(s: String): ByteArray? {
        if (s.length % 2 != 0) return null
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            val hi = DIGITS.indexOf(s[2 * i]); val lo = DIGITS.indexOf(s[2 * i + 1])
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
