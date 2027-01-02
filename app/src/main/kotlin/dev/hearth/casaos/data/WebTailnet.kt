package dev.hearth.casaos.data

import android.net.Uri
import android.webkit.HttpAuthHandler
import android.webkit.WebResourceResponse
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Has the in-app browser load pages on the tailnet through Hearth's own Tailscale. WebView makes its own
 * connections, so it's told to use the device's proxy for them. That counts for every page open in Hearth.
 *
 * WebView only works on the main thread, so call this there.
 */
class WebTailnet(
    private val tailnet: Tailnet,
    private val phone: PhoneTailscaleReader,
    /** Saves a file from a page, for when the phone's browser can't. */
    val download: (WebDownload) -> Unit,
) {
    private val settingUp = Mutex()

    /** The proxy the browser uses now, and for which addresses. */
    private var using: Pair<TailnetProxy, Set<String>>? = null

    /**
     * Gets the browser ready to load the page at [url], and waits until the device is connected if that page is on
     * the tailnet. Throws [TailnetException] if it can't connect. Returns right away when Hearth has nothing to do
     * with Tailscale.
     */
    suspend fun prepare(url: String) {
        val page = url.toHttpUrlOrNull()
        val host = page?.host.orEmpty()
        if (page != null && tailnet.isLeftBehind(page)) withContext(Dispatchers.IO) { tailnet.checkLeftBehind(page) }
        if (!tailnet.signedIn.value && using == null) return
        settingUp.withLock {
            val proxy = withContext(Dispatchers.IO) {
                if (!tailnet.reaches(host)) return@withContext null
                tailnet.proxy().also { tailnet.awaitReady() }
            }
            if (proxy == null) {
                // Other pages don't need the proxy, and can only leave it be where the browser knows which do.
                if (using != null && (!tailnet.signedIn.value || !picksAddresses)) stop()
                return
            }
            val rules = tailnet.webRules().toSet()
            if (using != proxy to rules) use(proxy, rules)
        }
    }

    /** Whether the browser can use the proxy for some addresses only. Otherwise the proxy passes the rest on. */
    private val picksAddresses by lazy { WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS) }

    private suspend fun use(proxy: TailnetProxy, rules: Set<String>) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) throw TailnetException(TailnetProblem.Browser)
        val config = ProxyConfig.Builder().addProxyRule("$LOOPBACK:${proxy.port}")
        if (picksAddresses) {
            rules.forEach(config::addBypassRule)
            config.setReverseBypassEnabled(true)
        }
        suspendCancellableCoroutine { done ->
            ProxyController.getInstance().setProxyOverride(config.build(), Runnable::run) { if (done.isActive) done.resume(Unit) }
        }
        using = proxy to rules
    }

    /** Whether [url] opens in Hearth but not in the phone's browser, which isn't on the tailnet without the Tailscale app. */
    fun onlyHere(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host ?: return false
        return tailnet.reachedBefore(host) && !phone.read().on
    }

    /** Whether the page at [url] needs [prepare] first: it's on the tailnet, and the browser hasn't been told how to get there. */
    fun needsPreparing(url: String): Boolean {
        val page = url.toHttpUrlOrNull() ?: return false
        return using == null && tailnet.reachedBefore(page.host) || tailnet.isLeftBehind(page)
    }

    /** False once Hearth has signed out of Tailscale. */
    val signedIn: StateFlow<Boolean> get() = tailnet.signedIn

    /** Whether the page at [url] was on a tailnet that Hearth has left. */
    fun isLeftBehind(url: String): Boolean = url.toHttpUrlOrNull()?.let(tailnet::isLeftBehind) == true

    private suspend fun stop() {
        suspendCancellableCoroutine { done ->
            ProxyController.getInstance().clearProxyOverride(Runnable::run) { if (done.isActive) done.resume(Unit) }
        }
        using = null
    }

    /**
     * An empty answer for a page that asks for something it shouldn't get, at [url], and null for anything else:
     * - From the phone itself. No page needs that, and another app on the phone could pose as the proxy there to be
     *   handed its login.
     * - From a tailnet that Hearth has left, in a picture, a frame or a form. Blocking, so not for the main thread.
     */
    fun refuse(url: Uri): WebResourceResponse? {
        val why = if (url.host == LOOPBACK) emptyMap() else try {
            url.toString().toHttpUrlOrNull()?.let(tailnet::checkLeftBehind)
            return null
        } catch (e: TailnetException) {
            mapOf("Hearth-Error" to "off")
        }
        return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", why, ByteArrayInputStream(ByteArray(0)))
    }

    /**
     * Answers a login the browser is asked for, if it's the proxy that asks. True if it was. A page can't pass for
     * the proxy: it isn't on the phone (see [refuse]) and doesn't know the realm, which is made up when the device turns on.
     */
    fun answer(handler: HttpAuthHandler, host: String?, realm: String?): Boolean {
        val proxy = using?.first ?: return false
        if (host?.substringBefore(':') != LOOPBACK || realm != proxy.realm) return false
        // False once the browser has tried this login and been turned down, which only happens if the device
        // was turned off and on since. Reloading the page sets it up again.
        if (handler.useHttpAuthUsernamePassword()) handler.proceed(proxy.user, proxy.token) else handler.cancel()
        return true
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
    }
}
