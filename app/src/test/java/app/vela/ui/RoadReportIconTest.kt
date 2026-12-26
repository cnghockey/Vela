package app.vela.ui

import app.vela.core.data.RoadEventKind
import app.vela.core.data.RoadReportType
import app.vela.ui.icons.Sym
import app.vela.ui.map.MapUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class RoadReportIconTest {
    @Test fun `every category on the grid has its own picture`() {
        val byIcon = RoadReport.PICKER.groupBy { RoadReport.icon(it).name }
        assertEquals("shared by ${byIcon.values.filter { it.size > 1 }}", RoadReport.PICKER.size, byIcon.size)
    }

    @Test fun `every category has a picture that draws`() {
        for (t in RoadReportType.entries) assertNotNull(RoadReport.icon(t).root.iterator().next())
    }

    @Test fun `a danger zone does not show what is in it`() {
        for (t in listOf(RoadReportType.POLICE, RoadReportType.SPEED_CAMERA)) {
            assertSame(Sym.Warning, RoadReport.alertIcon(t, zoneKm = 4))
            assertSame(RoadReport.icon(t), RoadReport.alertIcon(t, zoneKm = 0))
        }
    }

    @Test fun `an agency's notice has the picture of a driver's report of the same thing`() {
        assertSame(RoadReport.icon(RoadReportType.CONSTRUCTION), RoadEventAlert.icon(RoadEventKind.WORK))
        assertSame(RoadReport.icon(RoadReportType.ROAD_CLOSURE), RoadEventAlert.icon(RoadEventKind.CLOSURE))
        assertSame(RoadReport.icon(RoadReportType.SPEED_CAMERA), RoadEventAlert.icon(RoadEventKind.PHOTO_RADAR))
    }

    @Test fun `the picture leaves with its message`() {
        val s = MapUiState(status = "Police reported ahead", statusIcon = "Police reported ahead" to Sym.LocalPolice)
        assertSame(Sym.LocalPolice, s.iconForStatus)
        assertNull(s.copy(status = "Directions failed").iconForStatus)
        assertNull(s.copy(status = null).iconForStatus)
    }
}
