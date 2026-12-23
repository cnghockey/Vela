package app.vela.core.data

import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.core.model.TravelMode
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The open router starts a trip at the nearest road it can link to the end, however far. Montreal
 *  to Paris came back as a 1,500 km drive that began in Ireland. */
class RouteMovedEndTest {
    private val montreal = LatLng(45.5019, -73.5674)
    private val paris = LatLng(48.8566, 2.3522)
    private var asked = 0

    private fun net(movedM: Double) = OkHttpClient.Builder().addInterceptor { chain ->
        asked++
        val geometry = PolylineCodec.encode(listOf(LatLng(51.5, -9.5), paris), 6).replace("\\", "\\\\")
        fun step(type: String, at: LatLng, m: Double) =
            """{"maneuver":{"type":"$type","location":[${at.lng},${at.lat}]},"name":"N1","mode":"driving","distance":$m,"duration":${m / 17},"intersections":[{}]}"""
        val body = """{"code":"Ok","waypoints":[{"distance":$movedM,"location":[-9.5,51.5]},{"distance":4.2,"location":[2.3522,48.8566]}],
            "routes":[{"distance":1499000.0,"duration":88700.0,"geometry":"$geometry","legs":[{"steps":[${step("depart", LatLng(51.5, -9.5), 1_499_000.0)},${step("arrive", paris, 0.0)}]}]}]}"""
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    @Test fun `a route that begins across the ocean is no route`() {
        val why = mutableListOf<String>()
        assertTrue(RouteGeometry.route(net(4_691_000.0), montreal, paris, TravelMode.DRIVE, onFailure = { why += it }).isEmpty())
        assertEquals(listOf("the router moved an end 4691 km to a road"), why)
        assertEquals("the answer is final, so it is asked for once", 1, asked)
    }

    @Test fun `an end some kilometers from a road keeps its route`() =
        assertEquals(1, RouteGeometry.route(net(12_000.0), montreal, paris, TravelMode.DRIVE).size)
}
