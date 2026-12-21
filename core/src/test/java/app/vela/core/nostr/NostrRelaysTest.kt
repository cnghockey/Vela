package app.vela.core.nostr

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NostrRelaysTest {
    @Test
    fun aLongTagListIsSplitOverFilters() {
        val cells = (0 until 120).map { "c$it" }
        val f = NostrRelays.filters(1315, "g", cells + cells.take(3), since = 100L)
        assertEquals(3, f.size)
        assertEquals(listOf(50, 50, 20), f.map { it["#g"]!!.jsonArray.size })
        assertEquals("100", f[0]["since"]!!.jsonPrimitive.content)
        assertEquals("1315", f[2]["kinds"]!!.jsonArray[0].jsonPrimitive.content)
    }

    @Test
    fun theRequestCarriesEveryFilter() {
        val req = NostrRelays.req("s1", NostrRelays.filters(1316, "e", listOf("a", "b")))
        assertEquals("[\"REQ\",\"s1\",{\"kinds\":[1316],\"#e\":[\"a\",\"b\"]}]", req)
    }

    @Test
    fun relayMessagesAreRead() {
        val ev = NostrEvent.signed(ByteArray(32) { 7 }, 1, 1316, emptyList(), "")!!
        val m = NostrRelays.parse("[\"EVENT\",\"s1\",${ev.toJson()}]")
        assertEquals(NostrRelays.Message.Event("s1", ev), m)
        assertEquals(NostrRelays.Message.EndOfStored("s1"), NostrRelays.parse("[\"EOSE\",\"s1\"]"))
        assertEquals(NostrRelays.Message.Closed("s1"), NostrRelays.parse("[\"CLOSED\",\"s1\",\"error: too many\"]"))
        assertEquals(NostrRelays.Message.Ok("ab", false), NostrRelays.parse("[\"OK\",\"ab\",false,\"blocked\"]"))
        assertTrue(NostrRelays.parse("[\"OK\",\"ab\",true,\"\"]") is NostrRelays.Message.Ok)
        assertNull(NostrRelays.parse("[\"NOTICE\",\"slow down\"]"))
        assertNull(NostrRelays.parse("not json"))
        assertNull(NostrRelays.parse("[\"EVENT\",\"s1\",{\"id\":1}]"))
    }
}
