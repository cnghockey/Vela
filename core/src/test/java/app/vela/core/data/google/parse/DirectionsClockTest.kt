package app.vela.core.data.google.parse

import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Google's running clock along a route (`route[3][0]`) and the points where its legs end
 * (`leg[4][2][1][0]`), in the shape drives through a stop had on 2026-12-23.
 */
class DirectionsClockTest {
    private val summary = "[null,\"via I-80 E\",[3000.0,\"1.9 mi\"],[300.0,\"5 min\"],null,null,null,[null,null,null,[null,null,38.55,-121.70]]]"

    private fun parse(clock: String, legs: String = "null") =
        DirectionsParser.parse(Json.parseToJsonElement("[[null,[[$summary,$legs,null,[$clock]]]]]")).single()

    @Test fun `the clock is read in meters and seconds`() {
        val r = parse("[[0,0,null,1,90],[1000,40,null,1,90],[2000,80,null,1,90],[3000,300,null,0,16]]")
        val c = r.clock!!
        assertEquals(3000.0, c.lengthM, 0.0)
        assertEquals(300.0, c.totalS, 0.0)
        assertEquals("the last kilometer is most of the trip", 220.0 / 300.0, r.timeShare(2000.0, 3000.0, 3000.0), 1e-9)
    }

    @Test fun `no clock, or one that goes back, is none`() {
        assertNull(parse("null").clock)
        assertNull(parse("[]").clock)
        assertNull(parse("[[0,0],[1000,40],[900,80]]").clock)
        assertNull(parse("[[0,0],[1000,40],[2000,30]]").clock)
        assertNull(parse("[[0,0],[1000,null],[2000,80]]").clock)
        assertNull(parse("[[0,0],[1000,0]]").clock)
        // The trip still parses, its time shared by length.
        assertEquals(1.0 / 3.0, parse("null").timeShare(2000.0, 3000.0, 3000.0), 1e-9)
    }

    @Test fun `each leg's end is the point of the route where it stops`() {
        fun leg(end: String) = "[null,null,null,null,$end]"
        val at = "[\"1 Covell Blvd\",null,[null,[[null,null,38.56,-121.74],[null,null,38.5601,-121.7401]]]]"
        val r = parse("null", "[${leg(at)},${leg("[\"5th St\"]")}]")
        assertNotNull(r)
        assertEquals(listOf(LatLng(38.56, -121.74), null), r.googleLegEnds)
    }
}
