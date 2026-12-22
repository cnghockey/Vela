package app.vela.core.net

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Gives up on a transport that has stopped moving while there is still time to ask another way.
 *
 * Cronet waited out the call's whole deadline when a connection went silent, so the OkHttp request
 * that [GoogleTransport.hook] falls back to had no time left and the request failed. One search is
 * several requests in a row, and each paid the full wait: 20 to 30 seconds of spinner, sometimes
 * with an answer at the end and sometimes with none (user 2026-12-21).
 *
 * A request with no progress for the caller's limit is a stall. After one the transport is left
 * alone ([open]) for a minute, then 5, then 30 while it keeps stalling, so the requests that follow
 * do not pay for it again; an answer ends that.
 */
class StallGuard(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    enum class End { DONE, STALLED, TIMEOUT, CANCELED }

    private var closedUntil: Long? = null
    private var stalls = 0

    /** Whether the transport may carry a request now. */
    @Synchronized fun open(): Boolean = closedUntil?.let { clock() >= it } ?: true

    /** A request stalled. Several that stall together count once. */
    @Synchronized fun stalled() {
        if (!open()) return
        closedUntil = clock() + REST_MS[stalls.coerceAtMost(REST_MS.lastIndex)]
        stalls++
    }

    @Synchronized fun answered() {
        if (open()) { closedUntil = null; stalls = 0 }
    }

    /** One request's progress. */
    inner class Watch {
        @Volatile private var movedAt = clock()

        fun moved() { movedAt = clock() }

        /**
         * Waits for [done]. [End.STALLED] once nothing has moved for [stallMs], or for [JOIN_MS]
         * when another request has just shown the transport is stuck.
         */
        fun await(done: CountDownLatch, stallMs: Long, limitMs: Long, canceled: () -> Boolean): End {
            val start = clock()
            while (!done.await(POLL_MS, TimeUnit.MILLISECONDS)) {
                val now = clock()
                if (canceled()) return End.CANCELED
                if (now - start >= limitMs) return End.TIMEOUT
                val still = now - movedAt
                if (still >= stallMs || (still >= JOIN_MS && !open())) { stalled(); return End.STALLED }
            }
            return End.DONE
        }
    }

    companion object {
        const val STALL_MS = 4_000L
        const val JOIN_MS = 1_000L
        private const val POLL_MS = 100L
        private val REST_MS = longArrayOf(60_000L, 300_000L, 1_800_000L)
    }
}
