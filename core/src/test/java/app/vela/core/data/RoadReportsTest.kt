package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.nostr.NostrEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared road-event format (NIP-F7) as Vela reads and writes it. Layout cases come from the
 * conformance vectors in jooray/roadbeacon (public domain); the vote cases are the ones its
 * reference client is tested with, so the two count votes the same way.
 */
class RoadReportsTest {
    private val vectors: JsonObject = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/nostr/road-events-v1.json")!!.bufferedReader().readText(),
    ).jsonObject

    private fun event(group: String, name: String): NostrEvent = vectors[group]!!.jsonArray
        .map { it.jsonObject }.first { it["name"]!!.jsonPrimitive.content == name }
        .let { NostrEvent.fromJson(it["event"]!!.jsonObject)!! }

    // --- layout --------------------------------------------------------------------------------

    @Test
    fun aVectorReportReadsBack() {
        val r = RoadReports.parseReport(event("valid", "report_minimal"))!!
        assertEquals(RoadReportType.POLICE, r.type)
        assertEquals(48.148598, r.at.lat, 0.0)
        assertEquals(17.107748, r.at.lng, 0.0)
        assertEquals(1_762_761_600L, r.expiration)
    }

    @Test
    fun theTagsVelaWritesAreTheVectorsTagsByteForByte() {
        for (name in listOf("report_minimal", "report_negative_coordinates_other", "report_zero_latitude")) {
            val e = event("valid", name)
            val r = RoadReports.parseReport(e)!!
            assertEquals(name, e.tags, RoadReports.reportTags(r.type, r.at, e.createdAt))
        }
        for (name in listOf("vote_still_there", "vote_no_longer_there")) {
            val e = event("valid", name)
            val v = RoadReports.parseVote(e)!!
            assertEquals(name, e.tags, RoadReports.voteTags(v.reportId, v.stillThere))
        }
    }

    @Test
    fun theDeprecatedLayoutIsNotShown() {
        assertNull(RoadReports.parseReport(event("encode_invalid", "alt_tag")))
        assertNull(RoadReports.parseReport(event("encode_invalid", "old_tag_order")))
    }

    @Test
    fun aVoteNeedsAKnownStatusAndAReportId() {
        assertNotNull(RoadReports.parseVote(event("valid", "vote_still_there")))
        assertFalse(RoadReports.parseVote(event("valid", "vote_no_longer_there"))!!.stillThere)
        assertNull(RoadReports.parseVote(event("encode_invalid", "vote_bad_status")))
        assertNull(RoadReports.parseVote(event("valid", "report_minimal")))
    }

    @Test
    fun anUnknownCategoryReadsAsOther() {
        assertEquals(RoadReportType.OTHER, RoadReports.parseReport(event("encode_invalid", "unknown_type"))!!.type)
    }

    @Test
    fun coordinatesAreSixDecimalsWithADotAndNoNegativeZero() {
        assertEquals("17.107748", RoadReports.coordinate(17.107748))
        assertEquals("-33.500000", RoadReports.coordinate(-33.5))
        assertEquals("0.000000", RoadReports.coordinate(-0.0000001))
        assertEquals("-121.740500", RoadReports.coordinate(-121.7405))
    }

    // --- display lifetime ----------------------------------------------------------------------

    private val now = 2_000_000_000L
    private fun report(createdAt: Long = 1000L, type: RoadReportType = RoadReportType.POLICE) = RoadReport(
        "r", "author", type, LatLng(38.5449, -121.7405), createdAt, createdAt + maxOf(RoadReports.RELAY_TTL_S, type.lifetimeS),
    )
    private fun vote(id: String, still: Boolean, at: Long, key: String = "k$id") = RoadVote(id, key, "r", still, at)
    private val police = RoadReportType.POLICE.lifetimeS

    @Test
    fun withNoVotesAReportLastsItsLifetime() {
        assertEquals(1000L + police, RoadReports.expiry(report(), emptyList(), now))
    }

    @Test
    fun stillThereExtendsAndNoLongerThereCuts() {
        assertEquals(5000L + police, RoadReports.expiry(report(), listOf(vote("c", true, 5000L)), now))
        assertEquals(2000L, RoadReports.expiry(report(), listOf(vote("d", false, 2000L)), now))
        assertEquals(3000L + police, RoadReports.expiry(report(), listOf(vote("d", false, 2000L), vote("c", true, 3000L)), now))
    }

    @Test
    fun oneKeyHasOneVoiceItsLatestVote() {
        // Newest first: the latest vote must win by its time, not by where it sits in the list.
        val spam = (5 downTo 1).map { vote("d$it", false, 2000L + it, key = "troll") }
        val votes = RoadReports.admissible(report(), spam + vote("c1", true, 2001L, key = "a"), now = 2010L)
        assertEquals(2, votes.size)
        assertEquals(2005L, votes.first { it.pubkey == "troll" }.createdAt)
        // Five denials from one key against one later confirmation: one voice each, a tie, so the
        // report shows. Counted per vote, the five would hide it.
        assertTrue(RoadReports.visible(report(), spam + vote("c2", true, 2006L, key = "a"), now = 2010L))
    }

    @Test
    fun votesBeforeTheReportOrFarAheadDoNotCount() {
        val votes = RoadReports.admissible(report(), listOf(
            vote("old", false, 999L), vote("future", true, 5000L + 301), vote("ok", true, 5000L + 300),
        ), now = 5000L)
        assertEquals(listOf("ok"), votes.map { it.id })
    }

    @Test
    fun aSameSecondDenialAndConfirmationKeepTheReport() {
        val votes = listOf(vote("c", true, 3000L, key = "a"), vote("d", false, 3000L, key = "b"))
        assertEquals(3000L + police, RoadReports.expiry(report(), votes, now = 3000L))
    }

    @Test
    fun aReportNeverOutlivesItsExpirationTag() {
        val r = report(type = RoadReportType.SPEED_CAMERA).copy(expiration = 1000L + 3600L)
        assertEquals(1000L + 3600L, RoadReports.expiry(r, emptyList(), now))
    }

    @Test
    fun recentDenialsHideAReportOnlyWhenTheyOutnumberConfirmations() {
        val t = 10_000L
        val r = report(createdAt = t - 1000)
        assertFalse(RoadReports.visible(r, listOf(vote("a", false, t - 100), vote("b", false, t - 50), vote("c", true, t - 40)), t))
        assertTrue(RoadReports.visible(r, listOf(vote("a", true, t - 100), vote("b", false, t - 100)), t))
        // A denial outside the five minutes no longer weighs, but it did cut the lifetime.
        assertFalse(RoadReports.visible(r, listOf(vote("a", false, t - 600)), t))
        assertTrue(RoadReports.visible(r, listOf(vote("a", false, t - 600), vote("b", true, t - 100)), t))
    }

    @Test
    fun aVoteOnAnotherReportIsIgnored() {
        val other = RoadVote("x", "k", "elsewhere", false, 2000L)
        assertEquals(1000L + police, RoadReports.expiry(report(), listOf(other), now))
    }

    // --- along a route -------------------------------------------------------------------------

    // East along a street in Davis, California: about 3.5 km.
    private val route = listOf(LatLng(38.5449, -121.7405), LatLng(38.5449, -121.7000))

    private fun at(lat: Double, lng: Double, id: String, key: String = "someone") =
        RoadReport(id, key, RoadReportType.POLICE, LatLng(lat, lng), 0, 0)

    @Test
    fun onlyAReportNextToTheLineIsOnTheRoute() {
        val near = at(38.5449 + 0.0001, -121.7290, "near") // about 11 m off
        val far = at(38.5449 + 0.0006, -121.7290, "far") // about 67 m off
        val past = at(38.5449, -121.6900, "past") // beyond the end
        val on = RoadReportAlerts.onRoute(route, listOf(far, near, past))
        assertEquals(listOf("near"), on.map { it.report.id })
        assertEquals(1000.0, on[0].atM, 25.0)
    }

    @Test
    fun aReportAcrossACellEdgeFromTheRouteIsStillAskedFor() {
        // A 4-character cell edge runs along latitude 38.49609375. The route keeps 11 m north of
        // it; the report sits 11 m south, so its cell holds no point of the route.
        val edge = 38.49609375
        val road = listOf(LatLng(edge + 0.0001, -121.70), LatLng(edge + 0.0001, -121.66))
        val r = at(edge - 0.0001, -121.68, "south")
        val reportCell = RoadReports.geohash(r.at.lat, r.at.lng, 4)
        assertFalse(road.any { RoadReports.geohash(it.lat, it.lng, 4) == reportCell })
        assertTrue(reportCell in RoadReports.routeCells(road))
        assertEquals(1, RoadReportAlerts.onRoute(road, listOf(r)).size)
    }

    @Test
    fun theCellListStopsAtItsLimit() {
        val long = listOf(LatLng(38.5, -121.7), LatLng(38.5, -118.0))
        assertEquals(5, RoadReports.routeCells(long, maxCells = 5).size)
    }

    @Test
    fun aReportIsAnnouncedOnceInsideTheLeadAndNotAtACrawl() {
        val items = listOf(RoadReportAlerts.OnRoute(at(0.0, 0.0, "a"), 1000.0), RoadReportAlerts.OnRoute(at(0.0, 0.0, "b"), 2000.0))
        assertNull(RoadReportAlerts.due(items, 0.0, 25.0, emptySet())) // 1000 m ahead, lead 750 m
        assertEquals(0, RoadReportAlerts.due(items, 300.0, 25.0, emptySet()))
        assertNull(RoadReportAlerts.due(items, 300.0, 25.0, setOf("a")))
        assertNull(RoadReportAlerts.due(items, 300.0, 1.0, emptySet()))
        assertNull(RoadReportAlerts.due(items, 1001.0, 25.0, setOf("b")))
    }

    @Test
    fun theDriverIsAskedJustAfterPassingAndNeverAboutTheirOwnReport() {
        val items = listOf(RoadReportAlerts.OnRoute(at(0.0, 0.0, "a", key = "me"), 1000.0), RoadReportAlerts.OnRoute(at(0.0, 0.0, "b"), 1200.0))
        assertNull(RoadReportAlerts.toAsk(items, 1210.0, emptySet(), own = "me")) // b passed only 10 m ago
        assertEquals(1, RoadReportAlerts.toAsk(items, 1300.0, emptySet(), own = "me"))
        assertEquals(0, RoadReportAlerts.toAsk(items, 1300.0, emptySet(), own = "other"))
        assertNull(RoadReportAlerts.toAsk(items, 1300.0, setOf("b"), own = "me"))
        assertNull(RoadReportAlerts.toAsk(items, 1900.0, emptySet(), own = "me")) // 700 m past
    }

    @Test
    fun aReportAnnouncedAsAZoneGetsTheCameraLeadAndNoQuestion() {
        val r = RoadReport("z", "pk", RoadReportType.POLICE, LatLng(48.0, 2.0), 0L, 0L)
        val items = listOf(RoadReportAlerts.OnRoute(r, 1000.0, zoneKm = 2))
        assertNull(RoadReportAlerts.due(items, 500.0, 25.0, emptySet())) // 500 m ahead, lead 300 m
        assertEquals(0, RoadReportAlerts.due(items, 750.0, 25.0, emptySet()))
        assertNull(RoadReportAlerts.toAsk(items, 1100.0, emptySet(), null))
        assertEquals(0, RoadReportAlerts.toAsk(listOf(items[0].copy(zoneKm = 0)), 1100.0, emptySet(), null))
    }
}
