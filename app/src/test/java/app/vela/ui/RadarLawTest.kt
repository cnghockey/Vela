package app.vela.ui

import app.vela.core.data.RoadReportType
import app.vela.core.model.LatLng
import app.vela.core.nav.RadarZones.Rule
import app.vela.offline.RegionPolys
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Reads the shipped boundaries, as RegionPolysTest does. */
class RadarLawTest {
    private val table = RegionPolys::class.java.getDeclaredField("table").apply { isAccessible = true }

    @Before fun boundaries() {
        val f = listOf("src/main/assets/region_polys.json", "app/src/main/assets/region_polys.json").map(::File).first { it.exists() }
        table.set(RegionPolys, RegionPolys.parse(f.readText()))
    }

    @After fun clear() = table.set(RegionPolys, null)

    private fun rule(lat: Double, lng: Double) = RadarLaw.at(LatLng(lat, lng))

    @Test fun `France is a zone, its islands too`() {
        assertEquals(Rule.ZONE, rule(48.85, 2.35)) // Paris
        assertEquals(Rule.ZONE, rule(45.76, 4.84)) // Lyon
        assertEquals(Rule.ZONE, rule(42.30, 9.15)) // Corsica
        assertEquals(Rule.ZONE, rule(-21.11, 55.53)) // Reunion
    }

    @Test fun `Germany, Switzerland and the others that forbid warnings are silent`() {
        assertEquals(Rule.SILENT, rule(52.52, 13.40)) // Berlin
        assertEquals(Rule.SILENT, rule(47.38, 8.54)) // Zurich
        assertEquals(Rule.SILENT, rule(47.14, 9.52)) // Vaduz
        assertEquals(Rule.SILENT, rule(35.17, 33.36)) // Nicosia
        assertEquals(Rule.SILENT, rule(42.00, 21.43)) // Skopje
        assertEquals(Rule.SILENT, rule(29.37, 47.98)) // Kuwait City
    }

    @Test fun `their neighbors are not touched`() {
        assertEquals(Rule.EXACT, rule(50.85, 4.35)) // Brussels
        assertEquals(Rule.EXACT, rule(52.37, 4.90)) // Amsterdam
        assertEquals(Rule.EXACT, rule(45.46, 9.19)) // Milan
        assertEquals(Rule.EXACT, rule(48.21, 16.37)) // Vienna
        assertEquals(Rule.EXACT, rule(41.39, 2.17)) // Barcelona
        assertEquals(Rule.EXACT, rule(46.81, -71.21)) // Quebec City
        assertEquals(Rule.EXACT, rule(40.71, -74.01)) // New York
    }

    @Test fun `at a border the strictest rule wins`() {
        assertEquals(Rule.SILENT, rule(48.58, 7.78)) // Strasbourg, by the Rhine
    }

    @Test fun `before the boundaries are read the boxes answer, on the quiet side`() {
        table.set(RegionPolys, null)
        assertEquals(Rule.ZONE, rule(48.85, 2.35))
        assertEquals(Rule.SILENT, rule(52.52, 13.40))
        assertEquals(Rule.EXACT, rule(40.71, -74.01))
    }

    @Test fun `motorways and the reports it is about`() {
        assertTrue(RadarLaw.motorway("Autoroute du Soleil" to "A 6"))
        assertTrue(RadarLaw.motorway("A7" to null))
        assertFalse(RadarLaw.motorway("Avenue A. Briand" to "D 920"))
        assertFalse(RadarLaw.motorway(null to null))
        assertEquals(setOf(RoadReportType.POLICE, RoadReportType.SPEED_CAMERA), RoadReportType.entries.filter { RadarLaw.covers(it) }.toSet())
    }
}
