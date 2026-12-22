package app.vela.core.data

import app.vela.core.nostr.Npub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZapWalletRulesTest {
    @Test
    fun addingSatsStopsAtTheCap() {
        assertEquals(listOf(500L, 1_000L, 2_000L, 5_000L), ZapWalletRules.loads(0))
        assertEquals(listOf(500L, 1_000L, 2_000L), ZapWalletRules.loads(1))
        assertEquals(listOf(500L), ZapWalletRules.loads(4_500))
        assertTrue(ZapWalletRules.loads(4_501).isEmpty())
        assertTrue(ZapWalletRules.loads(9_000).isEmpty())
    }

    @Test
    fun theFeeLimit() {
        assertEquals(5, ZapWalletRules.maxFee(10))
        assertEquals(5, ZapWalletRules.maxFee(100))
        assertEquals(250, ZapWalletRules.maxFee(5_000))
    }

    @Test
    fun onlyAnHttpsAddressIsAMint() {
        assertEquals("https://mint.example.com/Bitcoin", ZapWalletRules.mintUrl(" https://mint.example.com/Bitcoin/ "))
        for (bad in listOf("", "mint.example.com", "http://mint.example.com", "https://", "https://mint", "https://a:b@mint.example.com", "https://mint.example.com?x=1", "not a url")) {
            assertNull(bad, ZapWalletRules.mintUrl(bad))
        }
    }

    @Test
    fun twelveWordsHoweverTheyAreTyped() {
        val twelve = List(12) { "abandon" }
        assertEquals(twelve.joinToString(" "), ZapWalletRules.words("  " + twelve.joinToString(" \n") { it.uppercase() } + " "))
        assertNull(ZapWalletRules.words(twelve.drop(1).joinToString(" ")))
        assertNull(ZapWalletRules.words((twelve.drop(1) + "w0rd").joinToString(" ")))
        assertNull(ZapWalletRules.words(""))
    }

    /** The NIP-19 test vector. */
    @Test
    fun npub() {
        assertEquals(
            "npub10elfcs4fr0l0r8af98jlmgdh9c8tcxjvz9qkw038js35mp4dma8qzvjptg",
            Npub.encode("7e7e9c42a91bfef19fa929e5fda1b72e0ebc1a4c1141673e2794234d86addf4e"),
        )
        assertNull(Npub.encode("7e7e"))
        assertNull(Npub.encode("zz".repeat(32)))
    }
}
