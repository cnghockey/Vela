package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class RoadEventSourcesTest {
    private fun ids(vararg p: LatLng, roadAt: (Double) -> Pair<String?, String?> = { null to null }) =
        RoadEventSources.forRoute(p.toList(), roadAt).map { it.id }.toSet()

    @Test fun `a drive asks for every area on the way, from its start to its end`() {
        // Ottawa to New York: Vermont's box is not entered.
        val out = ids(LatLng(45.42, -75.69), LatLng(44.7, -75.5), LatLng(43.05, -76.15), LatLng(42.65, -73.75), LatLng(40.85, -73.9))
        assertEquals(setOf("ottawa", "ny-thruway"), out)
    }

    @Test fun `a place no source covers asks nobody`() {
        assertTrue(ids(LatLng(38.54, -121.74), LatLng(38.58, -121.49)).isEmpty())
    }

    @Test fun `Germany is asked about the motorways on the route, once each`() {
        val route = (0..100).map { LatLng(48.2 + it * 0.02, 11.5) }
        val out = ids(*route.toTypedArray()) { m -> if (m < 100_000) null to "A 9; E 45" else if (m < 150_000) "A 73" to null else "Hauptstraße" to "B 2" }
        assertEquals(setOf("germany-A9", "germany-A73"), out)
    }

    @Test fun `the road along a route follows the turns and their name changes`() {
        fun turn(road: String?, ref: String?, m: Double) = Maneuver(ManeuverType.CONTINUE, "", LatLng(0.0, 0.0), m, 0.0, road = road, ref = ref)
        val route = Route(
            listOf(LatLng(0.0, 0.0), LatLng(0.0, 0.1)),
            listOf(RouteLeg(3000.0, 0.0, null, listOf(turn("Bank Street", null, 1000.0), turn(null, "I 87", 2000.0)))), 3000.0, 0.0, null,
        )
        val at = RoadNames.along(route, 3000.0)
        assertEquals("Bank Street" to null, at(500.0))
        assertEquals(null to "I 87", at(1500.0))
        assertEquals(null to "I 87", at(2990.0))
    }

    @Test fun `street names compare without their type, accents or side`() {
        assertEquals(true, RoadNames.same("Bank", "Bank Street", null))
        assertEquals(true, RoadNames.same("ST-LAURENT, BOUL", "Boulevard Saint-Laurent", null))
        assertEquals(true, RoadNames.same("Longpré", "Rue Longpre", null))
        assertEquals(false, RoadNames.same("Bank", "Bronson Avenue", null))
        assertEquals(true, RoadNames.same("HWY 417", "Trans-Canada Highway", "ON 417"))
        assertEquals(true, RoadNames.same("William R Allen Rd N", "Allen Road", null))
        assertEquals(false, RoadNames.same("BENTON BLVD", "George Brett Super Highway", "I 70; US 40"))
        assertNull(RoadNames.same("Bank", null, null))
    }

    @Test fun `numbered roads compare by number`() {
        assertEquals(true, RoadNames.same("N0024", null, "N 24"))
        assertEquals(true, RoadNames.same("I-87", "New York State Thruway", "I 87"))
        assertEquals(false, RoadNames.same("N0024", null, "N 124"))
        assertEquals(false, RoadNames.same("I-87", null, "I 90"))
        assertNull(RoadNames.same("I-87", "Main Street", null))
        assertEquals(true, RoadNames.same("IS 70", null, "I 70"))
        assertEquals(true, RoadNames.same("005", null, "I 5"))
        assertEquals(true, RoadNames.same("94BE", null, "I 94"))
        assertEquals(true, RoadNames.same("WIS 57 SB", null, "WI 57"))
        assertEquals(false, RoadNames.same("US 57", null, "WI 57"))
    }

    @Test fun `the street beside a highway is not the highway`() {
        for (s in listOf("I - 70 DRIVE", "I-70 DR SE", "OLD US 40", "CRD OLD US 40", "OR 70", "RTF TO IS70E", "I-15-BL"))
            assertEquals(s, false, RoadNames.same(s, "Eisenhower Highway", "I 70; US 40; I 15"))
        assertEquals(true, RoadNames.same(listOf("US 40", "IS 70"), null, "I 70"))
        assertEquals(false, RoadNames.same(listOf("I-70 DR SE", "OR 70"), null, "I 70"))
        assertNull(RoadNames.same(listOf("I-70 DR SE", "IS 70"), null, null))
    }

    @Test fun `a source that fails keeps the file held and is named as missed`() = runBlocking {
        val calls = AtomicInteger(); var ok = true
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (ok) 200 else 503).message("")
                .body((if (ok) "file" else "down").toResponseBody("text/plain".toMediaType())).build()
        }).build()
        val e = RoadEvent(RoadEventKind.WORK, listOf(LatLng(1.0, 1.0)))
        val s = RoadEventSources.Source("test-held", emptyList(), 1000L, listOf("https://a.invalid/1", "https://a.invalid/2")) {
            assertEquals(listOf("file", "file"), it); listOf(e)
        }
        val first = RoadEventSources.load(http, listOf(s), nowMs = 0)
        assertEquals(listOf(e) to emptyList<String>(), first.events to first.missed)
        RoadEventSources.load(http, listOf(s), nowMs = 999)
        assertEquals("inside its TTL the file is not asked for again", 2, calls.get())
        ok = false
        val later = RoadEventSources.load(http, listOf(s), nowMs = 1000)
        assertEquals(listOf(e) to listOf("test-held"), later.events to later.missed)
        assertFalse(RoadEventSources.ALL.groupBy { it.id }.any { it.value.size > 1 })
    }

    @Test fun `Ontario and New York State are asked only with the driver's key`() {
        val kingston = listOf(LatLng(44.26, -76.55), LatLng(44.28, -76.45))
        val plattsburgh = listOf(LatLng(44.70, -73.52), LatLng(44.60, -73.50))
        fun ids(r: List<LatLng>, k: RoadEventSources.Keys) = RoadEventSources.forRoute(r, { null to null }, k).map { it.id }
        assertTrue(ids(kingston, RoadEventSources.Keys()).isEmpty())
        assertTrue(ids(plattsburgh, RoadEventSources.Keys()).isEmpty())
        val both = RoadEventSources.Keys("0123456789abcdef", "driver", "pass")
        assertTrue("ontario" in ids(kingston, both))
        assertEquals(listOf("new-york"), ids(plattsburgh, both))
        assertTrue(ids(listOf(LatLng(45.51, -73.55), LatLng(46.81, -71.21)), both).none { it == "ontario" || it == "new-york" })
    }

    @Test fun `each key goes to its own agency, in the form it asks for`() {
        val on = RoadEventSources.ontario("ab cd&x")
        assertEquals("https://511on.ca/api/v2/get/event?format=json&key=ab%20cd%26x", on.urls.single())
        assertNull(on.login)
        val ny = RoadEventSources.newYork("driver", "pass")
        assertEquals("Basic ZHJpdmVyOnBhc3M=", ny.login)
        assertFalse("pass" in ny.urls.single())
        assertTrue("no other agency gets a login", RoadEventSources.ALL.all { it.login == null })
    }
}
