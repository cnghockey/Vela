package app.vela.core.data

/**
 * The limits of the built-in zap wallet. Its sats are ecash (Cashu): the mint holds the bitcoin,
 * so the wallet is for pocket change, and every limit here keeps it that way.
 */
object ZapWalletRules {
    const val DEFAULT_MINT = "https://mint.minibits.cash/Bitcoin"

    /** Gives the wallet a Lightning address with no signup, and keeps payments while the phone is off. */
    const val ADDRESS_SERVICE = "https://npub.cash"

    /** The most the wallet lets a driver add up to. Zaps received can take it over: then the
     *  settings ask to take the rest out. */
    const val CAP_SATS = 5_000L

    /** What a mint holds back for the fee of a small payment (Minibits, measured 2026-12-21 on 10
     *  to 210 sats). It gives back what the payment did not use. */
    const val FEE_SATS = 2L

    /** A wallet with no more than this counts as empty: a mint gives back a little of the fee it
     *  held, and that rest is too small to send. */
    const val EMPTY_SATS = 10L

    /** Whether [balance] pays a zap of [sats] and its fee. */
    fun canZap(balance: Long, sats: Int): Boolean = sats > 0 && balance >= sats + FEE_SATS

    private val LOADS = listOf(500L, 1_000L, 2_000L, 5_000L)

    /** The amounts Add sats offers with [balance] in the wallet. */
    fun loads(balance: Long): List<Long> = LOADS.filter { it + balance <= CAP_SATS }

    /** The highest fee a payment of [sats] may cost: 5 sats, or 5% of a larger amount. */
    fun maxFee(sats: Long): Long = maxOf(5L, sats / 20)

    /** [url] as a mint address, or null: https only, no query, no trailing slash. */
    fun mintUrl(url: String): String? {
        val u = url.trim().trimEnd('/')
        val parsed = runCatching { java.net.URI(u) }.getOrNull() ?: return null
        if (!parsed.scheme.equals("https", ignoreCase = true) || parsed.host.isNullOrEmpty() || '.' !in parsed.host) return null
        if (parsed.rawQuery != null || parsed.rawFragment != null || parsed.rawUserInfo != null) return null
        return u
    }

    /** The words a person typed, one space apart in lower case, or null when they are not 12. */
    fun words(typed: String): String? =
        typed.trim().lowercase().split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
            .takeIf { w -> w.size == 12 && w.all { s -> s.all { it in 'a'..'z' } } }?.joinToString(" ")
}
