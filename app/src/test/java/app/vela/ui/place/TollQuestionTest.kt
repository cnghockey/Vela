package app.vela.ui.place

import app.vela.core.data.TollCharge
import app.vela.ui.TollPass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the route chooser asks about a toll, and that it asks nothing it does not need. */
class TollQuestionTest {
    private val a25 = TollCharge("A-25", 420, 650, roadId = "a25")
    private val a30 = TollCharge("A-30", 440, 0, roadId = "a30")
    private val etr = TollCharge("407 ETR", 1820, 530, 2640, roadId = "407etr")
    private val thruway = TollCharge("New York State Thruway", 2237, 0, currency = "USD", roadId = "ny-thruway-24-25", byPass = true)

    private fun next(charges: List<TollCharge>, pass: String? = null, has: Map<String, Boolean> = emptyMap()) =
        TollQuestion.next(charges, pass) { has[it] }

    @Test
    fun aTollWithOnePriceAsksNothing() {
        assertNull(next(emptyList()))
        assertNull(next(listOf(a30)))
    }

    @Test
    fun newYorkAsksForTheEzPassOnce() {
        assertEquals(TollQuestion.EzPass, next(listOf(a30, thruway)))
        for (answer in TollPass.OPTIONS) assertNull(next(listOf(a30, thruway), pass = answer))
    }

    @Test
    fun eachRoadWithAFeeAsksForItsOwnTransponder() {
        val both = listOf(a25, etr)
        assertEquals(TollQuestion.Transponder("a25", "A-25"), next(both))
        assertEquals(TollQuestion.Transponder("407etr", "407 ETR"), next(both, has = mapOf("a25" to true)))
        assertEquals(TollQuestion.Transponder("407etr", "407 ETR"), next(both, has = mapOf("a25" to false)))
        assertNull(next(both, has = mapOf("a25" to false, "407etr" to true)))
        // An E-ZPass says nothing about a Canadian road.
        assertEquals(TollQuestion.Transponder("a25", "A-25"), next(both, pass = TollPass.NEW_YORK))
    }
}
