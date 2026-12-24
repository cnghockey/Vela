package app.vela.web

import android.content.Context
import android.util.Log
import android.webkit.WebView
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import app.vela.core.net.GoogleViaTor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The WebViews' part of "Hide my internet address from Google" ([GoogleViaTor]). They have their
 * own network stack, which takes one proxy for the whole app: Tor's tunnel, with no way around it.
 * Every WebView in the app holds Google pages, so nothing else is slowed down.
 *
 * [blocked] is the rule while it is not in place: a page is not opened ([GooglePageView]) and one
 * that is open gets empty answers.
 */
object WebTor {
    private val lock = Mutex()

    /** The port the WebViews were pointed at, 0 for none. */
    @Volatile private var applied = 0

    val blocked: Boolean get() = GoogleViaTor.on && (applied == 0 || applied != GoogleViaTor.port)

    /** Points the WebViews at Tor, or back when the setting went off. Waits for a start that is
     *  under way. Costs nothing when they already are where they belong. */
    suspend fun prepare() {
        if (!GoogleViaTor.on && applied == 0) return
        lock.withLock {
            if (GoogleViaTor.on) {
                if (!runInterruptible(Dispatchers.IO) { GoogleViaTor.ready() }) return
            }
            val want = if (GoogleViaTor.on) GoogleViaTor.port else 0
            if (want == applied) return
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                Log.w("VelaTor", "this WebView takes no proxy: no Google pages")
                return
            }
            withContext(Dispatchers.Main) {
                val done = CompletableDeferred<Unit>()
                val direct = Runnable::run
                val controller = ProxyController.getInstance()
                if (want == 0) controller.clearProxyOverride(direct) { done.complete(Unit) }
                else controller.setProxyOverride(ProxyConfig.Builder().addProxyRule("http://127.0.0.1:$want").build(), direct) { done.complete(Unit) }
                done.await()
            }
            applied = want
        }
    }
}

/** A WebView for a Google page: with "Hide my internet address from Google" on it opens nothing
 *  until its requests go through Tor. */
class GooglePageView(context: Context) : WebView(context) {
    override fun loadUrl(url: String) {
        if (WebTor.blocked && url != "about:blank") Log.i("VelaTor", "page not opened: Tor is not connected") else super.loadUrl(url)
    }
}
