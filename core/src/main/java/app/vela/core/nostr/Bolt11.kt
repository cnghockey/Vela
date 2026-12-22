package app.vela.core.nostr

import java.math.BigInteger

/**
 * The parts of a BOLT 11 Lightning invoice a zap must check before it pays: the network, the
 * amount, the payment hash and the description hash. The bech32 checksum is checked; the
 * signature is not, because the wallet that pays checks it.
 */
object Bolt11 {
    class Invoice(
        /** "bc" mainnet, "tb" testnet, "tbs" signet, "bcrt" regtest. */
        val network: String,
        /** Null for an invoice with no amount. */
        val amountMsat: Long?,
        val paymentHash: ByteArray,
        val descriptionHash: ByteArray?,
    )

    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private const val MAX_CHARS = 7_089
    private val MSAT_PER_BTC = BigInteger.valueOf(100_000_000_000L)

    /** [invoice] read, or null when it is not a well-formed BOLT 11 invoice. */
    fun parse(invoice: String): Invoice? {
        val s = invoice.trim().removePrefix("lightning:").removePrefix("LIGHTNING:")
        if (s.length > MAX_CHARS || (s != s.lowercase() && s != s.uppercase())) return null
        val lower = s.lowercase()
        val sep = lower.lastIndexOf('1')
        if (sep < 3 || lower.length - sep - 1 < 6 + 7 + 104) return null
        val hrp = lower.substring(0, sep)
        val words = IntArray(lower.length - sep - 1)
        for (i in words.indices) {
            words[i] = CHARSET.indexOf(lower[sep + 1 + i])
            if (words[i] < 0) return null
        }
        if (polymod(expand(hrp) + words) != 1) return null
        if (!hrp.startsWith("ln")) return null
        val network = hrp.drop(2).takeWhile { it.isLetter() }
        if (network !in setOf("bc", "tb", "tbs", "bcrt")) return null
        val amount = amountMsat(hrp.drop(2 + network.length)) ?: return null

        val data = words.copyOfRange(0, words.size - 6)
        var i = 7 // the timestamp
        val end = data.size - 104 // the signature
        var hash: ByteArray? = null
        var hashes = 0
        var descHash: ByteArray? = null
        var secrets = 0
        while (i < end) {
            if (i + 3 > end) return null
            val type = data[i]
            val len = data[i + 1] * 32 + data[i + 2]
            if (i + 3 + len > end) return null
            val field = data.copyOfRange(i + 3, i + 3 + len)
            when {
                type == 1 && len == 52 -> { hash = bytes(field); hashes++ }
                type == 23 && len == 52 -> descHash = bytes(field)
                type == 16 && len == 52 -> secrets++
            }
            i += 3 + len
        }
        if (hashes != 1 || secrets != 1) return null
        return Invoice(network, amount.takeIf { it >= 0 }, hash!!, descHash)
    }

    /** The amount part of the prefix in millisatoshis, -1 for none, or null when malformed. */
    private fun amountMsat(part: String): Long? {
        if (part.isEmpty()) return -1
        val unit = part.last()
        val digits = if (unit.isDigit()) part else part.dropLast(1)
        if (digits.isEmpty() || !digits.all { it.isDigit() } || digits.length > 18) return null
        val n = BigInteger(digits)
        val msat = when (unit) {
            'm' -> n.multiply(MSAT_PER_BTC).divide(BigInteger.valueOf(1_000))
            'u' -> n.multiply(MSAT_PER_BTC).divide(BigInteger.valueOf(1_000_000))
            'n' -> n.multiply(MSAT_PER_BTC).divide(BigInteger.valueOf(1_000_000_000))
            'p' -> if (n.mod(BigInteger.TEN).signum() != 0) return null else n.divide(BigInteger.TEN)
            else -> if (unit.isDigit()) n.multiply(MSAT_PER_BTC) else return null
        }
        return if (msat.signum() > 0 && msat.bitLength() < 63) msat.toLong() else null
    }

    /** 5-bit words to bytes, dropping the bits left over at the end. */
    private fun bytes(words: IntArray): ByteArray {
        val out = ByteArray(words.size * 5 / 8)
        var acc = 0
        var bits = 0
        var n = 0
        for (w in words) {
            acc = (acc shl 5) or w
            bits += 5
            if (bits >= 8 && n < out.size) {
                bits -= 8
                out[n++] = (acc ushr bits).toByte()
            }
        }
        return out
    }

    internal fun expand(hrp: String): IntArray =
        IntArray(hrp.length * 2 + 1).also { out ->
            hrp.forEachIndexed { i, c -> out[i] = c.code shr 5; out[hrp.length + 1 + i] = c.code and 31 }
        }

    internal fun polymod(values: IntArray): Int {
        val gen = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)
        var chk = 1
        for (v in values) {
            val top = chk ushr 25
            chk = ((chk and 0x1ffffff) shl 5) xor v
            for (j in 0 until 5) if ((top ushr j) and 1 == 1) chk = chk xor gen[j]
        }
        return chk
    }
}
