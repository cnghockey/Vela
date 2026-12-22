package app.vela.core.nostr

/** The npub form of a public key (NIP-19, bech32). */
object Npub {
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"

    /** The npub of the hex public key [pubkey], or null when it is not 32 bytes of hex. */
    fun encode(pubkey: String): String? {
        val key = Hex.decode(pubkey)?.takeIf { it.size == 32 } ?: return null
        val words = ArrayList<Int>()
        var acc = 0
        var bits = 0
        for (b in key) {
            acc = (acc shl 8) or (b.toInt() and 0xff)
            bits += 8
            while (bits >= 5) { bits -= 5; words += (acc shr bits) and 31 }
            acc = acc and ((1 shl bits) - 1)
        }
        if (bits > 0) words += (acc shl (5 - bits)) and 31
        val check = Bolt11.polymod(Bolt11.expand("npub") + words.toIntArray() + IntArray(6)) xor 1
        for (i in 0 until 6) words += (check shr (5 * (5 - i))) and 31
        return "npub1" + words.joinToString("") { CHARSET[it].toString() }
    }
}
