package app.vela.core.nostr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.zip.GZIPInputStream

class SealedLogTest {
    private val reader = ByteArray(32) { 7 }
    private val sender = ByteArray(32) { 9 }

    /** What the reader's script does: pick the parts, decrypt, join, unzip. */
    private fun open(events: List<NostrEvent>, secret: ByteArray): String? {
        val parts = events.map { e ->
            val text = Nip44.decrypt(e.content, Nip44.conversationKey(secret, Hex.decode(e.pubkey)!!)!!) ?: return null
            val (id, i, n) = text.substringBefore('\n').split(' ')
            assertEquals("ab12cd", id); assertEquals(events.size, n.toInt())
            i.toInt() to text.substringAfter('\n')
        }
        val packed = Base64.getDecoder().decode(parts.sortedBy { it.first }.joinToString("") { it.second })
        return GZIPInputStream(packed.inputStream()).readBytes().toString(Charsets.UTF_8)
    }

    @Test fun `a long log goes in parts that only the reader can open`() {
        val rnd = java.util.Random(1)
        val log = "é\"\n" + String(CharArray(90_000) { ('a' + rnd.nextInt(26)) })
        val now = 1_800_000_000L
        val events = SealedLog.events(log, Schnorr.publicKey(reader)!!, sender, "ab12cd", now)!!
        assertTrue(events.size >= 3)
        for (e in events) {
            assertTrue(NostrEvent.verify(e))
            assertTrue("fits a relay's 64 KB", e.toJson().toString().length < 60_000)
            assertEquals((now + 14 * 86_400).toString(), e.tag("expiration"))
            assertEquals(Hex.encode(Schnorr.publicKey(reader)!!), e.tag("p"))
        }
        assertEquals("no part replaces another", events.size, events.map { it.tag("d") }.toSet().size)
        assertEquals(log, open(events.shuffled(rnd), reader))
        assertNull(open(events, ByteArray(32) { 8 }))
        assertFalse(events[0].content.contains("ab12cd"))
    }

    @Test fun `a bad reader key sends nothing`() {
        assertNull(SealedLog.events("x", ByteArray(32) { -1 }, sender, "a", 0))
        assertNotNull(SealedLog.events("x", Schnorr.publicKey(reader)!!, sender, "a", 0))
    }
}
