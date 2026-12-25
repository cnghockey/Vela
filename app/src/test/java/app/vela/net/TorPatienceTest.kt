package app.vela.net

import app.vela.net.TorPatience.Help
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a Tor that gets nowhere is opened or started again. */
class TorPatienceTest {
    private val p = TorPatience()

    /** Looks twice a second for [seconds] from [from], as TorLink does: what was done, and when. */
    private fun watch(from: Int, seconds: Int, percent: (Double) -> Int): List<Pair<Int, Help>> =
        (from * 2..(from + seconds) * 2).mapNotNull { i ->
            val s = i / 2.0
            p.look((s * 1000).toLong(), percent(s)).takeIf { it != Help.NONE }?.let { s.toInt() to it }
        }

    @Test fun aNormalStartIsLeftAlone() {
        p.begin(0)
        assertTrue(watch(0, 40) { (it * 2.5).toInt() }.isEmpty())
    }

    /** Stuck at its first relay: opened again, then started again, later each time. */
    @Test fun aStuckOneIsHelpedWithLongerWaits() {
        p.begin(0)
        val done = watch(0, 400) { 5 }
        assertEquals(Help.REOPEN, done.first().second)
        assertTrue(done.drop(1).all { it.second == Help.RESTART })
        assertEquals(12, done.first().first)
        val gaps = done.map { it.first }.zipWithNext { a, b -> b - a }
        assertTrue("$gaps", listOf(24, 48, 96).zip(gaps).all { (wait, gap) -> gap in wait..wait + 1 })
    }

    /** A slow load of the directory shows the same percent for long. */
    @Test fun aSlowLoadIsNotThrownAway() {
        p.begin(0)
        assertTrue(watch(0, 45) { 30 }.isEmpty())
    }

    @Test fun anotherNetworkStartsTheCountAgain() {
        p.begin(0)
        assertEquals(2, watch(0, 40) { 5 }.size)
        p.begin(41_000)
        assertEquals(listOf(53 to Help.REOPEN), watch(41, 20) { 5 })
    }
}
