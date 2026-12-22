package app.vela.core.nav

import app.vela.core.nav.RadarZones.Camera
import app.vela.core.nav.RadarZones.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadarZonesTest {
    private fun cam(m: Double, rule: Rule, motorway: Boolean = false, spot: String = "s$m") = Camera(m, rule, motorway, spot)

    @Test fun `where the spot may be given the warning is at the camera`() {
        assertEquals(
            listOf(RadarZones.Warning(1000.0, 0), RadarZones.Warning(5000.0, 0)),
            RadarZones.warnings(listOf(cam(5000.0, Rule.EXACT), cam(1000.0, Rule.EXACT), cam(1030.0, Rule.EXACT))),
        )
    }

    @Test fun `a silent camera makes no warning`() {
        assertTrue(RadarZones.warnings(listOf(cam(5000.0, Rule.SILENT))).isEmpty())
    }

    @Test fun `a zone holds its camera even with the longest lead, and never starts the same distance before it`() {
        val gaps = (1..200).map { i ->
            val motorway = i % 2 == 0
            val w = RadarZones.warnings(listOf(cam(50_000.0, Rule.ZONE, motorway, "48.$i,2.$i"))).single()
            assertEquals(if (motorway) 4 else 2, w.zoneKm)
            val gap = 50_000.0 - w.atM
            assertTrue("$gap", gap >= 500.0 && gap + CameraAlerts.MAX_LEAD_M <= w.zoneKm * 1000.0)
            gap / w.zoneKm
        }
        assertTrue("spread ${gaps.min()} to ${gaps.max()}", gaps.max() - gaps.min() > 350.0)
        assertTrue(gaps.map { it.toInt() }.distinct().size > 100)
    }

    @Test fun `the same camera always gives the same zone`() {
        assertEquals(RadarZones.warnings(listOf(cam(9000.0, Rule.ZONE, spot = "a"))), RadarZones.warnings(listOf(cam(9000.0, Rule.ZONE, spot = "a"))))
    }

    @Test fun `a second camera inside the zone adds nothing`() {
        val w = RadarZones.warnings(listOf(cam(9000.0, Rule.ZONE), cam(9100.0, Rule.ZONE), cam(20_000.0, Rule.ZONE)))
        assertEquals(2, w.size)
    }

    @Test fun `a camera near the start of the line is announced soon after it`() {
        assertEquals(RadarZones.EARLIEST_M, RadarZones.startM(400.0, "x", 2)!!, 0.0)
        assertNull(RadarZones.startM(100.0, "x", 2))
    }
}
