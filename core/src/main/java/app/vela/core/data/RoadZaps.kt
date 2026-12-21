package app.vela.core.data

/**
 * The record that keeps road-report zaps from paying twice: at most one zap per report, and at
 * most [MAX_PER_DAY] a day. A zap is claimed here BEFORE the wallet is asked, so a crash or a
 * missing answer can never lead to a second payment for the same report.
 */
object RoadZaps {
    const val MAX_PER_DAY = 20
    const val KEEP_IDS = 500

    /** The amounts the settings offer, in sats. */
    val AMOUNTS = listOf(10, 21, 50, 100, 210)
    const val DEFAULT_SATS = 21

    data class Ledger(val day: Long, val count: Int, val ids: List<String>) {
        fun encode(): String = "$day;$count;" + ids.joinToString(",")

        companion object {
            val EMPTY = Ledger(0, 0, emptyList())

            fun decode(s: String?): Ledger {
                val p = s?.split(';') ?: return EMPTY
                if (p.size != 3) return EMPTY
                val ids = p[2].split(',').filter { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
                return Ledger(p[0].toLongOrNull() ?: 0, p[1].toIntOrNull()?.coerceAtLeast(0) ?: 0, ids)
            }
        }
    }

    enum class Claim { OK, ALREADY, LIMIT }

    /** Claim a zap of [reportId] on [day] (an epoch day). OK returns the ledger to save first. */
    fun claim(l: Ledger, reportId: String, day: Long): Pair<Claim, Ledger> {
        if (reportId in l.ids) return Claim.ALREADY to l
        val count = if (l.day == day) l.count else 0
        if (count >= MAX_PER_DAY) return Claim.LIMIT to l
        return Claim.OK to Ledger(day, count + 1, (l.ids + reportId).takeLast(KEEP_IDS))
    }
}
