package app.vela.core.data

import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** The toll roads around New York, from a copy of their file (`tolls-new-york-2027.json`) with the
 *  2026 and 2027 rates. The totals are the ones the operators publish: the Thruway's per-exit
 *  charts and its toll calculator, the Port Authority's and the MTA's tables. */
class TollGatesTest {
    private val fixture: String = javaClass.getResource("/tolls-new-york-2027.json")!!.readText()

    /** Each road's gates, each with a line for each side that pays. */
    private val lines: Map<String, List<List<List<LatLng>>>> =
        Json.parseToJsonElement(fixture).jsonObject.getValue("roads").jsonArray.map { it.jsonObject }.filter { "gates" in it }.associate { r ->
            r.getValue("id").jsonPrimitive.content to r.getValue("gates").jsonArray.map { g ->
                g.jsonObject.getValue("lines").jsonArray.map { l ->
                    l.jsonPrimitive.content.split(' ').map { p -> p.split(',').let { LatLng(it[0].toDouble(), it[1].toDouble()) } }
                }
            }
        }

    // 2026-12-15 and 2027-01-12 are Tuesdays, 2026-12-19 is a Saturday.
    private fun at(y: Int, m: Int, d: Int, h: Int): Long =
        ZonedDateTime.of(y, m, d, h, 0, 0, 0, ZoneId.of("America/New_York")).toInstant().toEpochMilli()
    private val in2026 = at(2026, 12, 15, 12)
    private val in2027 = at(2027, 1, 12, 12)

    @Before fun load() { assertTrue(Tolls.load(fixture)) }

    private fun gate(road: String, i: Int = 0, side: Int = 0) = lines.getValue(road)[i][side]
    private fun all(road: String, side: Int = 0, from: Int = 0) = lines.getValue(road).drop(from).map { it[side] }

    /** The tunnels into the part of Manhattan that has its own charge, which is not in the file. */
    private val intoTheCharge = setOf("pa-lincoln", "pa-holland", "mta-queens-midtown")

    /** The total in US cents of a drive through [gates] in that order. */
    private fun total(gates: List<List<LatLng>>, ms: Long, pass: String? = null, complete: Boolean = true): Int =
        Tolls.price(gates.flatten(), ms, 60.0, pass).also { assertEquals(complete, it.complete) }.charges
            .onEach { assertEquals("USD", it.currency) }.sumOf { it.cents }

    private val albanyToBuffalo = listOf("ny-thruway-24-25" to 1, "ny-thruway-25a-34a" to 99, "ny-thruway-34a-35" to 1, "ny-thruway-35-36" to 1, "ny-thruway-36-39" to 99,
        "ny-thruway-39-44" to 99, "ny-thruway-44-45" to 1, "ny-thruway-45-46" to 1, "ny-thruway-46-47" to 1, "ny-thruway-47-50" to 99)
    private fun mainline(side: Int) = albanyToBuffalo.flatMap { (id, n) -> all(id, side).take(n) }

    @Test
    fun albanyToBuffaloCostsTheThruwaysOwnTotalBothWays() {
        for (drive in listOf(mainline(0), mainline(1).reversed())) {
            assertEquals(2237, total(drive, in2026))
            assertEquals(1278, total(drive, in2026, "ny"))
            // 2027, from the charts: 0.51 + 0.43 + 10.14 + 0.20 + 0.34 + 0.57 + 4.96 + 0.33 + 0.99 + 1.39 + 3.60.
            assertEquals(2346, total(drive, in2027))
            assertEquals(1340, total(drive, in2027, "ny"))
        }
    }

    @Test
    fun theMilesOfOneDriveAreRoundedOnceNotAtEachExit() {
        val south = all("ny-thruway-woodbury-23").take(10)
        assertEquals(960, total(south, in2027))
        assertEquals(548, total(south, in2027, "ny"))
        assertEquals(833, total(south.drop(1), in2027))
        assertEquals(476, total(south.drop(1), in2027, "ny"))
    }

    @Test
    fun theBridgeOnTheWayToMassachusettsIsChargedOnTopOfTheMiles() {
        val gates = all("ny-thruway-woodbury-23")
        val east = listOf(gate("ny-thruway-woodbury-23", 9, 1), gate("ny-thruway-woodbury-23", 8, 1)) + gates.drop(10)
        assertEquals(382, total(east, in2026))
        assertEquals(218, total(east, in2026, "ny"))
    }

    @Test
    fun leavingAtHarrimanPaysTheRampAndNotTheMilesPastIt() {
        for (ramp in 0..1) {
            assertEquals(219, total(listOf(gate("ny-thruway-harriman", 0, ramp)), in2026))
            assertEquals(131, total(listOf(gate("ny-thruway-harriman", 0, ramp)), in2027, "ny"))
        }
        assertEquals(121, total(listOf(gate("ny-thruway-woodbury-23", 0, 0)), in2026))
    }

    @Test
    fun aTripToInterstate88PaysNothingFromAlbany() {
        val toI88 = Tolls.price(gate("ny-thruway-24-25") + gate("ny-thruway-24-25", 1, 0), in2026, 60.0)
        val fromI88 = Tolls.price(gate("ny-thruway-24-25", 1, 1) + gate("ny-thruway-24-25", 0, 1), in2026, 60.0)
        for (p in listOf(toI88, fromI88)) {
            assertTrue(p.charges.isEmpty())
            assertTrue(p.complete)
        }
        // The ramp alone takes nothing off another toll.
        assertEquals(2330, total(listOf(gate("ny-thruway-24-25", 1, 0), gate("pa-george-washington")), in2026))
    }

    @Test
    fun aBridgeTolledOneWayIsFreeTheOtherWay() {
        assertEquals(1269, total(listOf(gate("ny-mario-cuomo-bridge")), in2026))
        assertEquals(1356, total(listOf(gate("ny-mario-cuomo-bridge")), in2027))
        for (id in listOf("ny-mario-cuomo-bridge", "ny-thruway-new-rochelle", "ny-grand-island-south", "ny-grand-island-north",
            "pa-george-washington", "pa-lincoln", "pa-holland", "pa-goethals", "pa-bayonne", "pa-outerbridge")) {
            assertTrue(id, total(listOf(gate(id)), in2026, complete = id !in intoTheCharge) > 0)
            assertEquals(id, 0, total(listOf(gate(id).reversed()), in2026))
        }
    }

    @Test
    fun theMtaCrossingsChargeBothWays() {
        for (id in lines.keys.filter { it.startsWith("mta-") && it != "mta-rfk" }) {
            val sides = (0..1).map { Tolls.price(gate(id, 0, it), in2026, 60.0) }
            assertTrue(id, sides.all { it.charges.size == 1 })
            // Only the side toward Manhattan also meets its charge.
            assertEquals(id, if (id in intoTheCharge) 1 else 0, sides.count { !it.complete })
        }
        // The Kennedy Bridge has three arms, each charged on the way in.
        for (arm in 0..2) assertEquals(1203, total(listOf(gate("mta-rfk", 0, arm)), in2026))
    }

    @Test
    fun aPassLowersOnlyTheTollsOfItsOwnState() {
        val thruway = listOf(gate("ny-thruway-yonkers"))
        val mta = listOf(gate("mta-verrazzano"))
        val portAuthority = listOf(gate("pa-goethals"))
        assertEquals(listOf(219, 125, 219), listOf("", "ny", "nj").map { total(thruway, in2026, it) })
        assertEquals(listOf(1203, 746, 1203), listOf("", "ny", "nj").map { total(mta, in2026, it) })
        assertEquals(listOf(2330, 1479, 1479), listOf("", "ny", "nj").map { total(portAuthority, in2026, it) })
        assertEquals(219, total(thruway, in2026, null))
    }

    @Test
    fun aTollSaysWhenAPassWouldChangeItAndOnWhichRoad() {
        for (id in lines.keys - "unpriced") {
            val i = lines.getValue(id).indexOfFirst { g -> Tolls.charges(g[0], in2026, 60.0).any { it.roadId == id } }
            assertTrue(id, Tolls.charges(gate(id, i), in2026, 60.0).single { it.roadId == id }.byPass)
        }
        assertTrue(Tolls.load(javaClass.getResource("/tolls-quebec-2026.json")!!.readText()))
        val a30 = listOf(LatLng(45.27, -73.9874), LatLng(45.29970, -74.00941), LatLng(45.31453, -74.02041), LatLng(45.33, -74.0319))
        assertEquals(listOf("a30" to false), Tolls.charges(a30, in2026, 60.0).map { it.roadId to it.byPass })
    }

    @Test
    fun thePortAuthorityChargesAPassMoreAtThePeaks() {
        val bridge = listOf(gate("pa-george-washington"))
        fun ny(ms: Long) = total(bridge, ms, "ny")
        assertEquals(listOf(1479, 1679, 1679, 1479, 1679, 1479), listOf(5, 6, 9, 10, 16, 20).map { ny(at(2026, 12, 15, it)) })
        assertEquals(listOf(1479, 1679, 1679, 1479), listOf(10, 11, 20, 21).map { ny(at(2026, 12, 19, it)) })
        assertEquals(2330, total(bridge, at(2026, 12, 15, 7)))
        assertEquals(1767, ny(at(2027, 1, 12, 7)))
        assertEquals(1617, ny(at(2027, 1, 12, 12)))
    }

    @Test
    fun theNewRatesStartOnTheirOwnDay() {
        assertEquals(2330, total(listOf(gate("pa-goethals")), at(2027, 1, 2, 23)))
        assertEquals(2442, total(listOf(gate("pa-goethals")), at(2027, 1, 3, 1)))
        assertEquals(219, total(listOf(gate("ny-thruway-yonkers")), at(2026, 12, 31, 23)))
        assertEquals(229, total(listOf(gate("ny-thruway-yonkers")), at(2027, 1, 1, 1)))
    }

    @Test
    fun aCrossingWhosePriceRanOutMakesTheTotalALeastOne() {
        val march = at(2027, 3, 2, 12)
        val alone = Tolls.price(gate("mta-verrazzano"), march, 60.0)
        assertTrue(alone.charges.isEmpty())
        assertFalse(alone.complete)
        val both = Tolls.price(gate("pa-goethals") + gate("mta-verrazzano"), march, 60.0)
        assertEquals(listOf(2442), both.charges.map { it.cents })
        assertFalse(both.complete)
    }

    @Test
    fun aTollRoadWithNoPriceMakesTheTotalALeastOne() {
        val other = Tolls.price(gate("unpriced") + gate("pa-goethals"), in2026, 60.0)
        assertEquals(listOf(2330), other.charges.map { it.cents })
        assertFalse(other.complete)
    }

    /** The MTA charges for the streets of Manhattan south of 60th Street, and not for the FDR Drive,
     *  the West Side Highway or the way from the FDR to the Brooklyn Bridge. */
    @Test
    fun theRoadsRoundManhattanHaveNoCharge() {
        val fdr = listOf(LatLng(40.75934, -73.95820), LatLng(40.75881, -73.95860))
        val fdrDowntown = listOf(LatLng(40.73741, -73.97451), LatLng(40.73695, -73.97480))
        val westSide = listOf(LatLng(40.77200, -73.99418), LatLng(40.77161, -73.99443))
        val toTheBridge = listOf(LatLng(40.71192, -74.00605), LatLng(40.71205, -74.00563), LatLng(40.71208, -74.00539))
        for (way in listOf(fdr, fdrDowntown, westSide, toTheBridge)) {
            val p = Tolls.price(way, in2026, 60.0)
            assertTrue(p.charges.isEmpty())
            assertTrue(p.complete)
        }
        // By the Triborough Bridge and the FDR, the price is the bridge's, and all of it.
        assertEquals(total(listOf(gate("mta-rfk")), in2026), total(listOf(gate("mta-rfk"), fdr), in2026))
    }

    /** That charge is not priced here, so a drive that enters its streets shows a least price. */
    @Test
    fun aDriveIntoTheStreetsOfManhattanMakesTheTotalALeastOne() {
        val westSide = LatLng(40.77200, -73.99418)
        val timesSquare = LatLng(40.7580, -73.9855)
        val offTheHighway = listOf(westSide, LatLng(40.7645, -73.9965), LatLng(40.7605, -73.9870), timesSquare)
        val fromBrooklyn = listOf(LatLng(40.7010, -73.9890), LatLng(40.7160, -73.9970), LatLng(40.7233, -74.0030))
        for (way in listOf(offTheHighway, fromBrooklyn)) {
            val p = Tolls.price(way, in2026, 60.0)
            assertTrue(p.charges.isEmpty())
            assertFalse(p.complete)
        }
        val withBridge = Tolls.price(gate("mta-rfk") + offTheHighway, in2026, 60.0)
        assertEquals(listOf(1203), withBridge.charges.map { it.cents })
        assertFalse(withBridge.complete)
        // A drive that starts there pays nothing to leave, and a short cut over the edge is not a drive in.
        assertTrue(Tolls.price(offTheHighway.reversed(), in2026, 60.0).complete)
        assertTrue(Tolls.price(listOf(LatLng(40.7680, -73.9950), LatLng(40.7680, -73.9930)), in2026, 60.0).complete)
    }

    @Test
    fun theTwoFilesAreLoadedAndReplacedApart() {
        val quebec = javaClass.getResource("/tolls-quebec-2026.json")!!.readText()
        assertTrue(Tolls.load("{\"roads\":[]}"))
        assertTrue(Tolls.load(fixture, "us"))
        val us = Tolls.roadCount
        assertTrue(Tolls.load(quebec))
        assertEquals(us + 2, Tolls.roadCount)
        assertFalse(Tolls.load("{\"roads\": 5", "us"))
        assertEquals(us + 2, Tolls.roadCount)
        // Montreal to New York by the A-30: each in its own currency.
        val a30 = listOf(LatLng(45.27, -73.9874), LatLng(45.29970, -74.00941), LatLng(45.31453, -74.02041), LatLng(45.33, -74.0319))
        val out = Tolls.charges(a30 + gate("pa-george-washington"), in2026, 60.0)
        assertEquals(mapOf("CAD" to 440, "USD" to 2330), out.associate { it.currency to it.cents })
        assertTrue(Tolls.load("{\"roads\":[]}", "us"))
    }

    @Test
    fun theBundledFilePricesEveryRoadOnTheDayItWasMade() {
        val bundled = listOf(File("../app/src/main/assets/tolls_us.json"), File("app/src/main/assets/tolls_us.json")).first { it.exists() }.readText()
        assertTrue(Tolls.load(bundled))
        val file = Json.parseToJsonElement(bundled).jsonObject
        val ids = file.getValue("roads").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertEquals(ids.size, Tolls.roadCount)
        val made = file.getValue("version").jsonPrimitive.content.let { LocalDate.of(it.take(4).toInt(), it.substring(4, 6).toInt(), it.drop(6).toInt()) }
        for (id in ids - setOf("unpriced", "manhattan-congestion-zone")) assertTrue(id, Tolls.road(id)!!.period(made) != null)
    }
}
