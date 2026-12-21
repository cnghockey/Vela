package app.vela.core.nostr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The example invoices of BOLT 11 itself (`bolt11-vectors.json`, copied from the spec by script).
 * Three of the spec's invalid examples fail only on their signature, which this reader leaves to
 * the paying wallet, so they are not listed here.
 */
class Bolt11Test {
    private val examples: List<Pair<String, String>> = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/nostr/bolt11-vectors.json")!!.bufferedReader(Charsets.UTF_8).readText(),
    ).jsonObject["examples"]!!.jsonArray.map {
        it.jsonObject["title"]!!.jsonPrimitive.content to it.jsonObject["invoice"]!!.jsonPrimitive.content
    }

    private fun invoice(titleStart: String): String = examples.single { it.first.startsWith(titleStart) }.second

    private val specHash = "0001020304050607080900010203040506070809000102030405060708090102"

    @Test
    fun everyValidExampleReads() {
        assertEquals(30, examples.size)
        for ((title, inv) in examples.take(16)) assertNotNull(title, Bolt11.parse(inv))
    }

    @Test
    fun amountsInEveryUnit() {
        assertEquals(250_000_000L, Bolt11.parse(invoice("Please send \$3 for a cup of coffee"))!!.amountMsat)
        assertEquals(2_000_000_000L, Bolt11.parse(invoice("Now send \$24"))!!.amountMsat)
        assertEquals(967_878_534L, Bolt11.parse(invoice("Please send 0.00967878534 BTC"))!!.amountMsat)
        assertEquals(2_500_000_000L, Bolt11.parse(invoice("Same, but all upper case"))!!.amountMsat)
        assertNull(Bolt11.parse(invoice("Please make a donation of any amount"))!!.amountMsat)
    }

    @Test
    fun theHashesAndTheNetwork() {
        val hashed = Bolt11.parse(invoice("Now send \$24"))!!
        assertEquals("bc", hashed.network)
        assertEquals(specHash, Hex.encode(hashed.paymentHash))
        assertEquals("3925b6f67e2c340036ed12093dd44e0368df1b6ea26c53dbe4811f58fd5db8c1", hashed.descriptionHash?.let(Hex::encode))
        assertNull(Bolt11.parse(invoice("Please send \$3 for a cup of coffee"))!!.descriptionHash)
        assertEquals("462264ede7e14047e9b249da94fefc47f41f7d02ee9b091815a5506bc8abf75f", Hex.encode(Bolt11.parse(invoice("Please send 0.00967878534 BTC"))!!.paymentHash))
        assertEquals("tb", Bolt11.parse(invoice("The same, on testnet"))!!.network)
        assertEquals(specHash, Hex.encode(Bolt11.parse("lightning:" + invoice("Now send \$24"))!!.paymentHash))
    }

    @Test
    fun malformedInvoicesAreRefused() {
        val bad = listOf(
            "Missing required `p` field", "Two distinct p fields", "The same p field twice", "Two distinct s fields",
            "Bech32 checksum is invalid", "Malformed bech32 string (no 1)", "Malformed bech32 string (mixed case)",
            "String is too short", "Invalid multiplier", "Invalid sub-millisatoshi precision", "Missing required `s` field",
        )
        for (t in bad) assertNull(t, Bolt11.parse(invoice(t)))
        // One changed character breaks the checksum.
        val good = invoice("Now send \$24")
        val i = good.length - 20
        assertNull(Bolt11.parse(good.substring(0, i) + (if (good[i] == 'q') 'p' else 'q') + good.substring(i + 1)))
        assertNull(Bolt11.parse(""))
    }
}
