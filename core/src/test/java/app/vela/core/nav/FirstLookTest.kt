package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TollNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

class FirstLookTest {
    private fun line(lng: Double) = listOf(LatLng(38.0, lng), LatLng(38.1, lng))
    private fun route(lng: Double, seconds: Double, provisional: Boolean = true, polyline: List<LatLng> = line(lng)) =
        Route(polyline = polyline, legs = emptyList(), distanceMeters = 10_000.0, durationSeconds = seconds, durationInTrafficSeconds = null, provisional = provisional)

    // Two lines are the same way when they sit on the same meridian.
    private val sameWay: (List<LatLng>, List<LatLng>) -> Boolean = { a, b -> a.first().lng == b.first().lng }

    private val full = listOf(route(-121.0, 600.0, provisional = false), route(-121.1, 700.0))
    private val noTolls = route(-121.5, 800.0)

    @Test fun `with no pick the answer's first route leads`() {
        val s = FirstLook.settle(full, null, null, sameWay)
        assertSame(full, s.routes)
        assertEquals(0, s.selected)
    }

    @Test fun `the no-toll route already known comes in with the answer`() {
        val s = FirstLook.settle(full, noTolls, null, sameWay)
        assertEquals(listOf(TollNote.MAY_HAVE_TOLLS, null, TollNote.NO_TOLLS), s.routes.map { it.tolls })
        assertEquals(0, s.selected)
    }

    @Test fun `a pick is found again by its road and keeps the turns it was given`() {
        val named = route(-121.1, 700.0, provisional = false)
        val s = FirstLook.settle(full, null, named, sameWay)
        assertEquals(1, s.selected)
        assertEquals(2, s.routes.size)
        assertFalse(s.routes[1].provisional)
        assertSame(named.polyline, s.routes[1].polyline)
        // Not named yet: the answer's own row stands.
        assertSame(full[1], FirstLook.settle(full, null, route(-121.1, 700.0), sameWay).routes[1])
    }

    @Test fun `the no-toll route picked early stays picked and stays marked`() {
        val named = noTolls.copy(provisional = false, tolls = TollNote.NO_TOLLS)
        val s = FirstLook.settle(full, noTolls, named, sameWay)
        assertEquals(3, s.routes.size)
        assertEquals(2, s.selected)
        assertEquals(TollNote.NO_TOLLS, s.routes[2].tolls)
        assertFalse(s.routes[2].provisional)
    }

    @Test fun `a pick the answer left out joins the list`() {
        val picked = route(-121.3, 650.0)
        val s = FirstLook.settle(full, null, picked, sameWay)
        assertEquals(3, s.routes.size)
        assertSame(picked, s.routes[s.selected])
    }

    @Test fun `an empty answer stays empty`() =
        assertEquals(FirstLook.Settled(emptyList(), 0), FirstLook.settle(emptyList(), noTolls, null, sameWay))
}
