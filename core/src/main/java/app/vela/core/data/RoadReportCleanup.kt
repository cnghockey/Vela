package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.nostr.Hex
import app.vela.core.nostr.NostrEvent
import app.vela.core.nostr.NostrRelays
import app.vela.core.nostr.Schnorr
import okhttp3.OkHttpClient

/**
 * What keeps a driver's own road reports from telling where they live. A report is public and
 * carries an exact position, so none is sent near Home or Work ([nearAny]), and the relays, which
 * keep a report for 14 days, are asked to delete it (NIP-09) once it no longer shows.
 */
object RoadReportCleanup {
    const val KIND_DELETE = 5

    /** No report is sent, and no driver is asked about one, this close to Home or Work. */
    const val PRIVATE_RADIUS_M = 1_000.0

    /** After a request every relay took, they are asked once more this much later. */
    const val RECHECK_S = 3_600L

    /** After a pass that missed a relay (a busy one refuses connections), the next try comes this
     *  much later. */
    const val RETRY_S = 60L

    /** [Pass.nextS] when the relays hold no report of the driver's. */
    const val NEVER = Long.MAX_VALUE

    /** True when [at] is within [PRIVATE_RADIUS_M] of one of [places]. */
    fun nearAny(at: LatLng, places: List<LatLng>): Boolean = places.any { it.distanceTo(at) <= PRIVATE_RADIUS_M }

    /** The ids to delete now, and when the next of the others stops showing ([NEVER]: none left). */
    data class Plan(val delete: List<String>, val nextS: Long)

    /** Which of [own] reports to delete at [now]: each one that no longer shows with its [votes],
     *  and each one made up to [before], whatever its lifetime. */
    fun plan(own: List<RoadReport>, votes: List<RoadVote>, now: Long, before: Long): Plan {
        val ends = own.associate { it.id to if (it.createdAt <= before) 0L else RoadReports.expiry(it, votes, now) }
        return Plan(ends.filterValues { it <= now }.keys.toList(), ends.values.filter { it > now }.minOrNull() ?: NEVER)
    }

    /** The tags of a request to delete the reports [ids]. */
    fun deleteTags(ids: List<String>): List<List<String>> =
        ids.map { listOf("e", it) } + listOf(listOf("k", RoadReports.KIND_REPORT.toString()))

    /** What a [pass] did: how many reports it asked to delete, when to pass again, and whether
     *  every relay answered and took the request. */
    data class Pass(val deleted: Int, val nextS: Long, val complete: Boolean)

    /**
     * Blocking: find the reports [secret] signed on [relays] and ask for the ones [plan] names to
     * be deleted. Null when no relay answered or none took the request, so the caller tries again
     * the next time the app opens. After a request the relays are asked again, [RECHECK_S] later
     * or [RETRY_S] when one was missed, and a report still there is asked for again; that ends
     * [RoadReports.LOOKBACK_S] after [last], the time of the newest report, when no relay should
     * hold one.
     */
    fun pass(http: OkHttpClient, relays: List<String>, secret: ByteArray, now: Long, before: Long, last: Long): Pass? {
        val me = Schnorr.publicKey(secret)?.let(Hex::encode) ?: return null
        val held = NostrRelays.fetchBy(http, relays, RoadReports.KIND_REPORT, me)
        if (held.answered == 0) return null
        val own = held.events.filter { it.pubkey == me && NostrEvent.verify(it) }.mapNotNull(RoadReports::parseReport)
        // Votes only matter for a report whose own lifetime is over.
        val over = own.filter { it.createdAt > before && it.createdAt + it.type.lifetimeS <= now }.map { it.id }
        val votes = if (over.isEmpty()) emptyList() else
            NostrRelays.fetchTagged(http, relays, RoadReports.KIND_VOTE, "e", over).filter(NostrEvent::verify).mapNotNull(RoadReports::parseVote)
        val plan = plan(own, votes, now, before)
        var took = relays.size
        if (plan.delete.isNotEmpty()) {
            val request = NostrEvent.signed(secret, now, KIND_DELETE, deleteTags(plan.delete), "") ?: return null
            took = NostrRelays.publish(http, relays, request)
            if (took == 0) return null
        }
        val complete = held.answered == relays.size && took == relays.size
        return Pass(plan.delete.size, next(plan, now, last, complete), complete)
    }

    /** When to pass again after a pass at [now] that made [plan]. */
    fun next(plan: Plan, now: Long, last: Long, complete: Boolean): Long = when {
        now >= last + RoadReports.LOOKBACK_S -> plan.nextS
        !complete -> minOf(plan.nextS, now + RETRY_S)
        plan.delete.isNotEmpty() -> minOf(plan.nextS, now + RECHECK_S)
        else -> plan.nextS
    }
}
