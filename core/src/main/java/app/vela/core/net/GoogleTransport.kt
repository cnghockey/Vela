package app.vela.core.net

import app.vela.core.data.google.GoogleRefusedException
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Where Google-host requests are sent from. `:core` builds the one shared OkHttpClient (CoreModule)
 * and cannot see Cronet, which lives in `:app`; the app installs [interceptor] at startup and this
 * hook hands it ONLY requests to google.com hosts. Everything else (OSRM, Nominatim, Photon,
 * Transitous, tiles, images) stays on OkHttp, where its honest Vela user agent belongs.
 *
 * Why: OkHttp's TLS handshake and HTTP/2 settings say "OkHttp" whatever the user agent claims
 * (SPEC 3.6, measured); Chrome's own network stack says Chrome. Null [interceptor], or a transport
 * that throws an IOException before answering, means plain OkHttp, so a Cronet failure degrades to
 * the old behavior instead of failing the request.
 */
/** Request tag (2026-09-23): send this Google request with the WebView's Google session, not the
 *  app's. The app's session is new every launch and Google gives new sessions a limited view (5
 *  reviews, and popular times missing on busy places like a big-box store); the WebView's has aged.
 *  The Cronet transport honors it; without Cronet the request keeps the app's session. */
object AgedSession

object GoogleTransport {
    @Volatile var interceptor: Interceptor? = null

    /** The hosts the transport carries. */
    fun carries(host: String): Boolean = GoogleUsage.isGoogle(host)

    /**
     * Chrome's image-load headers on a Google image host (photos on googleusercontent.com, ggpht.com,
     * gstatic.com), for the image loader's requests (2026-09-25). Coil used a default OkHttp client
     * of its own: every place photo went out as `okhttp/4.12.0` with no browser headers at all, the
     * most frequent Google request a place sheet makes. Installed ahead of [hook], so the request
     * carries the headers before the transport sends it.
     */
    val imageHeaders = Interceptor { chain ->
        val r = chain.request()
        val h = r.url.host.lowercase()
        val image = h.endsWith("googleusercontent.com") || h.endsWith("ggpht.com") || h.endsWith("gstatic.com") ||
            h == "streetviewpixels-pa.googleapis.com" // the Street View preview on the map
        if (!image || r.header("Sec-Fetch-Dest") != null) return@Interceptor chain.proceed(r)
        val cal = app.vela.core.config.CalibrationStore.latest
        chain.proceed(
            with(app.vela.core.data.google.BrowserHeaders) {
                r.newBuilder().browserHeaders(
                    ua = cal.userAgent,
                    secChUa = cal.secChUa,
                    referer = "https://www.google.com/",
                    accept = "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8",
                    fetchDest = "image",
                    fetchMode = "no-cors",
                    fetchSite = "cross-site",
                    networkHints = false,
                )
            }.tag(GoogleUsage.Kind::class.java, GoogleUsage.Kind("images")).build(),
        )
    }

    /** Images slower than this get a line in [NetTimes]; every other Google request always does. */
    private const val SLOW_IMAGE_MS = 3_000L

    val hook = Interceptor { chain ->
        val t = interceptor
        val request = chain.request()
        GoogleViaTor.check(request.url.host)
        if (!GoogleUsage.isGoogle(request.url.host)) return@Interceptor chain.proceed(request)
        val kind = request.tag(GoogleUsage.Kind::class.java)?.name
            ?: GoogleUsage.kindOf(request.url.host, request.url.encodedPath, request.url.encodedQuery)
        GoogleUsage.record(kind, url = if (GoogleUsage.trace != null) request.url.toString() else null)
        val from = System.nanoTime()
        val throughTor = kind != "images" && GoogleViaTor.carries(request.url.host)
        fun ms() = (System.nanoTime() - from) / 1_000_000
        var before = "" // what the installed transport did when it did not answer
        fun note(end: String) {
            if (kind != "images" || ms() >= SLOW_IMAGE_MS) NetTimes.request("$kind $before$end, ${ms()} ms")
        }
        try {
            fun send(): Response {
                before = if (GoogleViaTor.on) "tor " else ""
                val answer = if (t == null) null else try {
                    t.intercept(chain).also { note("cronet ${it.protocol} ${it.code}") }
                } catch (e: IOException) {
                    if (chain.call().isCanceled()) throw e
                    before += "(${e.message?.take(120)} at ${ms()} ms) "
                    null
                }
                // No transport, or it failed before answering: OkHttp carries this one.
                return answer ?: chain.proceed(request).also { note("okhttp ${it.protocol} ${it.code}") }
            }
            val sentOn = GoogleViaTor.epoch()
            val answer = send()
            // A photo's 403 is about the photo.
            if (!throughTor) return@Interceptor answer
            if (!GoogleViaTor.turnedAway(answer)) { GoogleViaTor.answered(); return@Interceptor answer }
            // Google turned this Tor exit away: once more by another one.
            val last = if (GoogleViaTor.renewed(sentOn)) { answer.close(); send() } else answer
            if (last.code != 403) {
                if (GoogleViaTor.turnedAway(last)) GoogleViaTor.unanswered(from / 1_000_000) else GoogleViaTor.answered()
                return@Interceptor last
            }
            last.close()
            throw GoogleRefusedException("HTTP 403 for this Tor exit")
        } catch (e: IOException) {
            // Canceled by the app is not a failure; a call past its own deadline reads as canceled too.
            if (!chain.call().isCanceled() || ms() >= SLOW_IMAGE_MS) note("failed: ${NetTimes.why(e)}")
            if (throughTor && e !is TorNotConnectedException && (!chain.call().isCanceled() || ms() >= GoogleViaTor.noAnswerMs)) GoogleViaTor.unanswered(from / 1_000_000)
            throw e
        }
    }
}
