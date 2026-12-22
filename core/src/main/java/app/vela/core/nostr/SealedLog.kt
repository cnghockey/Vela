package app.vela.core.nostr

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream

/**
 * A log on its way to the person who can read it: gzip, cut into parts, each encrypted (NIP-44) to
 * the reader's key and signed with a key made for this one send, as app data (kind 30078) that asks
 * the relays to drop it after [KEEP_DAYS] days. A relay sees that someone sent the reader some
 * kilobytes, and nothing about what is in them or which reports or zaps came from the same phone.
 */
object SealedLog {
    const val KIND = 30078
    const val KEEP_DAYS = 14L

    /** One part's text. 32,000 characters pad to 32,768 and make an event of about 44 KB, under
     *  the 64 KB most relays take. */
    const val PART_CHARS = 32_000

    /** The events that carry [text] to [reader] (32 bytes), or null for a bad key. Each part's
     *  first line is "id part parts". */
    fun events(text: String, reader: ByteArray, secret: ByteArray, id: String, nowS: Long): List<NostrEvent>? {
        val key = Nip44.conversationKey(secret, reader) ?: return null
        val packed = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(text.toByteArray(Charsets.UTF_8)) } }.toByteArray()
        val parts = Base64.getEncoder().encodeToString(packed).chunked(PART_CHARS)
        return parts.mapIndexed { i, part ->
            val tags = listOf(
                listOf("d", "vela-log-$id-$i"),
                listOf("p", Hex.encode(reader)),
                listOf("expiration", (nowS + KEEP_DAYS * 86_400).toString()),
            )
            val sealed = Nip44.encrypt("$id $i ${parts.size}\n$part", key) ?: return null
            NostrEvent.signed(secret, nowS, KIND, tags, sealed) ?: return null
        }
    }
}
