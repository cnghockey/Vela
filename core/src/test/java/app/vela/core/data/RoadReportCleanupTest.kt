package app.vela.core.data

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadReportCleanupTest {
    private val hour = 3600L
    private val now = 1_800_000_000L
    private fun report(id: String, ageS: Long, type: RoadReportType = RoadReportType.ANIMAL) = RoadReport(
        id, "me", type, LatLng(38.5449, -121.7405), now - ageS, now - ageS + maxOf(RoadReports.RELAY_TTL_S, type.lifetimeS),
    )
    private fun plan(own: List<RoadReport>, votes: List<RoadVote> = emptyList(), before: Long = 0) =
        RoadReportCleanup.plan(own, votes, now, before)

    @Test
    fun aReportIsDeletedOnceItStopsShowingAndTheOthersWait() {
        val p = plan(listOf(report("old", hour), report("new", hour - 60), report("hole", hour, RoadReportType.POTHOLE)))
        assertEquals(listOf("old"), p.delete)
        assertEquals(now + 60, p.nextS)
    }

    @Test
    fun aReportOtherDriversKeepConfirmingIsKept() {
        val confirmed = RoadVote("v", "driver", "old", true, now - 600)
        assertEquals(RoadReportCleanup.Plan(emptyList(), now - 600 + hour), plan(listOf(report("old", 2 * hour)), listOf(confirmed)))
        val gone = RoadVote("w", "driver", "hole", false, now - 600)
        assertEquals(listOf("hole"), plan(listOf(report("hole", hour, RoadReportType.POTHOLE)), listOf(gone)).delete)
    }

    @Test
    fun everyReportFromBeforeTheGuardIsDeletedAtOnce() {
        val hole = report("hole", hour, RoadReportType.POTHOLE)
        assertEquals(RoadReportCleanup.Plan(listOf("hole"), RoadReportCleanup.NEVER), plan(listOf(hole), before = hole.createdAt))
        assertEquals(emptyList<String>(), plan(listOf(hole), before = hole.createdAt - 1).delete)
    }

    @Test
    fun withNoReportThereIsNothingToWaitFor() {
        assertEquals(RoadReportCleanup.Plan(emptyList(), RoadReportCleanup.NEVER), plan(emptyList()))
    }

    @Test
    fun aMissedRelayIsTriedSoonAndARequestIsCheckedLater() {
        val done = RoadReportCleanup.Plan(listOf("a"), RoadReportCleanup.NEVER)
        val none = RoadReportCleanup.Plan(emptyList(), RoadReportCleanup.NEVER)
        assertEquals(now + 60, RoadReportCleanup.next(done, now, last = now, complete = false))
        assertEquals(now + 60, RoadReportCleanup.next(none, now, last = now, complete = false))
        assertEquals(now + hour, RoadReportCleanup.next(done, now, last = now, complete = true))
        assertEquals(RoadReportCleanup.NEVER, RoadReportCleanup.next(none, now, last = now, complete = true))
        // A relay that is gone for good is not asked forever.
        assertEquals(RoadReportCleanup.NEVER, RoadReportCleanup.next(none, now, last = now - 30 * 86_400L, complete = false))
        assertEquals(now + 5, RoadReportCleanup.next(RoadReportCleanup.Plan(listOf("a"), now + 5), now, last = now, complete = true))
    }

    @Test
    fun theRequestNamesEachReportAndTheirKind() {
        assertEquals(listOf(listOf("e", "a"), listOf("e", "b"), listOf("k", "1315")), RoadReportCleanup.deleteTags(listOf("a", "b")))
    }

    @Test
    fun nothingIsSentWithinAKilometerOfHomeOrWork() {
        val home = LatLng(38.5449, -121.7405)
        val work = LatLng(38.6000, -121.5000)
        fun north(of: LatLng, m: Double) = LatLng(of.lat + m / 111_320.0, of.lng)
        assertTrue(RoadReportCleanup.nearAny(home, listOf(home, work)))
        assertTrue(RoadReportCleanup.nearAny(north(home, 980.0), listOf(home, work)))
        assertTrue(RoadReportCleanup.nearAny(north(work, 980.0), listOf(home, work)))
        assertFalse(RoadReportCleanup.nearAny(north(home, 1_020.0), listOf(home, work)))
        assertFalse(RoadReportCleanup.nearAny(home, emptyList()))
    }
}
