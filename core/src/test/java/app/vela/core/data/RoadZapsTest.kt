package app.vela.core.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RoadZapsTest {
    private fun id(n: Int) = n.toString(16).padStart(64, '0')

    @Test
    fun oneZapPerReport() {
        val (first, l1) = RoadZaps.claim(RoadZaps.Ledger.EMPTY, id(1), 100)
        assertEquals(RoadZaps.Claim.OK, first)
        assertEquals(RoadZaps.Claim.ALREADY, RoadZaps.claim(l1, id(1), 100).first)
        assertEquals("not even on another day", RoadZaps.Claim.ALREADY, RoadZaps.claim(l1, id(1), 101).first)
    }

    @Test
    fun aDailyLimitThatResetsTheNextDay() {
        var l = RoadZaps.Ledger.EMPTY
        repeat(RoadZaps.MAX_PER_DAY) { i ->
            val (c, next) = RoadZaps.claim(l, id(i), 100)
            assertEquals(RoadZaps.Claim.OK, c)
            l = next
        }
        val (limit, same) = RoadZaps.claim(l, id(99), 100)
        assertEquals(RoadZaps.Claim.LIMIT, limit)
        assertEquals("a refused claim changes nothing", l, same)
        val (nextDay, l2) = RoadZaps.claim(l, id(99), 101)
        assertEquals(RoadZaps.Claim.OK, nextDay)
        assertEquals(1, l2.count)
    }

    @Test
    fun theLedgerSurvivesBeingSaved() {
        var l = RoadZaps.Ledger.EMPTY
        for (i in 1..3) l = RoadZaps.claim(l, id(i), 7).second
        assertEquals(l, RoadZaps.Ledger.decode(l.encode()))
        assertEquals(RoadZaps.Ledger.EMPTY, RoadZaps.Ledger.decode(null))
        assertEquals(RoadZaps.Ledger.EMPTY, RoadZaps.Ledger.decode("garbage"))
        assertEquals(listOf(id(0xab)), RoadZaps.Ledger.decode("7;1;${id(0xab)},NOTANID,${id(0xcd).uppercase()}").ids)
    }

    @Test
    fun onlyTheNewestIdsAreKept() {
        var l = RoadZaps.Ledger.EMPTY
        for (i in 0 until RoadZaps.KEEP_IDS + 10) l = RoadZaps.claim(l.copy(count = 0), id(i), 1).second
        assertEquals(RoadZaps.KEEP_IDS, l.ids.size)
        assertEquals(id(10), l.ids.first())
    }
}
