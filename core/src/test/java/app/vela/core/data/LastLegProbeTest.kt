package app.vela.core.data

import app.vela.core.data.naming.RealEnds
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.model.destinationPoint
import app.vela.core.model.distanceTo
import app.vela.core.nav.RouteProjection
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Random

/**
 * A desk tool, not a gate: how far a trip home between stand-ins ([HomeTrips]) is from the direct
 * one, at random points of a city. The region's own router plays Google. Run with
 * `-DvelaObf=<dir with a region's .obf and index.json>`. Nothing is asked of a server.
 */
class LastLegProbeTest {
    private val dir: File? = System.getProperty("velaObf")?.let { File(it) }?.takeIf { File(it, "index.json").exists() }

    @Test
    fun trips() {
        assumeTrue(dir != null)
        val phone = ObfRouteEngine(dir!!)
        val r = Random(7L)
        val http = OkHttpClient.Builder().addInterceptor { error("a request") }.build()
        val notes = ArrayList<String>()
        fun car(a: LatLng, b: LatLng, h: Double? = null, ms: Long? = 6_000L) = phone.route(a, b, TravelMode.DRIVE, departBearingDeg = h, maxMs = ms).firstOrNull()
        val rows = ArrayList<DoubleArray>()
        val until = System.currentTimeMillis() + 70_000L
        while (System.currentTimeMillis() < until) {
            val home = LatLng(45.45 + r.nextDouble() * 0.17, -73.75 + r.nextDouble() * 0.23)
            val far = home.destinationPoint(5_000.0 + r.nextDouble() * 20_000, r.nextDouble() * 360)
            if ((car(home, far)?.polyline?.first()?.distanceTo(home) ?: 999.0) > 60.0) continue // in the river
            HomeShield.reset()
            var kept = emptyList<HomeShield.StandIn>()
            HomeShield.store = object : HomeShield.Store {
                override fun places() = listOf(home)
                override fun standIns() = kept
                override fun keep(all: List<HomeShield.StandIn>) { kept = all }
            }
            val trips = HomeTrips(http, phone, chain = { p, _, h, ms -> if (p.size == 2) car(p[0], p[1], h, ms) else null }, say = { notes += it })
            for ((a, b) in listOf(far to home, home to far)) {
                val direct = car(a, b) ?: continue
                var google: Route? = null
                var t0 = 0L
                val made = runBlocking { trips.routes(a, emptyList(), b, TravelMode.DRIVE, null) { t -> listOfNotNull(car(t.from, t.to).also { google = it; t0 = System.nanoTime() }) } }.firstOrNull() ?: continue
                val ms = (System.nanoTime() - t0) / 1e6
                if (google == null) continue
                // The joined line's own time on the router's clock: through points along it.
                val cum = RouteProjection.cumulative(made.polyline)
                val n = 6
                val pts = (0..n).map { RouteProjection.pointAt(made.polyline, cum, cum.last() * it / n) }
                val driven = pts.zipWithNext().mapIndexed { i, (p, q) -> car(p, q, RouteProjection.bearingAt(made.polyline, cum, cum.last() * i / n))?.durationSeconds ?: Double.NaN }.sum()
                rows += doubleArrayOf(driven - direct.durationSeconds, made.distanceMeters - direct.distanceMeters, ms, direct.distanceMeters)
            }
        }
        phone.shutdown()
        for ((name, k) in listOf("seconds over the direct way" to 0, "meters over it" to 1, "ms for the ends" to 2, "meters of the direct way" to 3)) {
            val v = rows.map { it[k] }.filter { !it.isNaN() }.sorted()
            println("LL $name (${v.size}): 25%% %.0f, median %.0f, 75%% %.0f, 90%% %.0f, max %.0f".format(v[v.size / 4], v[v.size / 2], v[v.size * 3 / 4], v[v.size * 9 / 10], v.last()))
        }
        println("LL ${notes.size} answers, ${notes.count { "further out" in it }} joined further out, ${notes.count { "straight" in it }} with a straight end, ${notes.count { "alone" in it }} by the phone alone, ${notes.count { "0 of" in it }} with none")
    }
}
