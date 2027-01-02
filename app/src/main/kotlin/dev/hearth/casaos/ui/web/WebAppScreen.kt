package dev.hearth.casaos.ui.web

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.hearth.casaos.data.TailnetException
import dev.hearth.casaos.data.TailnetProblem
import dev.hearth.casaos.data.WebDownload
import dev.hearth.casaos.data.WebLogins
import dev.hearth.casaos.data.WebTailnet
import dev.hearth.casaos.ui.components.EmptyState
import dev.hearth.casaos.ui.components.openInBrowser
import dev.hearth.casaos.ui.components.tryLaunch
import dev.hearth.casaos.ui.components.tryStartActivity
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Shows an app's web UI inside Hearth. Back steps through the page history, then closes.
 *
 * Inside Hearth, the top bar has reload, open-in-browser and "Create app", which puts the app on the home
 * screen with [iconUrl] as its icon. A [standalone] app (opened from that icon) is just the page, like a
 * native app; the top bar is there when the app is opened through Hearth.
 *
 * Each app keeps its own logins, through [logins]. [strict] is the "Strict browsing" setting: no cookies for
 * other sites an app embeds, and no plain-HTTP parts on an HTTPS page. Apps on the tailnet load through [tailnet].
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebAppScreen(
    appName: String,
    url: String,
    logins: WebLogins,
    tailnet: WebTailnet,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    iconUrl: String? = null,
    standalone: Boolean = false,
    strict: Boolean = false,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val createApp = rememberCreateApp()
    // Survives rotation, which recreates the WebView, so the user stays on the page they were on.
    var currentUrl by rememberSaveable(url) { mutableStateOf(url) }
    var pageTitle by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    // Set when the page's own process ended, from a crash or because Android needed the memory, and when Hearth signed
    // out of the tailnet it's on. That WebView isn't used again, so it's taken off screen, and Reload makes a new one.
    var stopped by remember { mutableStateOf<String?>(null) }

    // Connecting to the tailnet, which the page waits for, and whether the page got as far as being asked for.
    var connecting by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    /** Loads the page in [view], or loads it again, once its address can be reached. */
    fun load(view: WebView) {
        scope.launch {
            connecting = true
            try {
                tailnet.prepare(currentUrl)
            } catch (e: TailnetException) {
                error = e.message
                return@launch
            } finally {
                connecting = false
            }
            if (webView !== view) return@launch // closed in the meantime
            if (asked) view.reload() else view.loadUrl(currentUrl)
            asked = true
        }
    }

    // A page that's open while Hearth signs out of Tailscale would go on asking for things, login and all, of whatever
    // is at its address now. So it ends, also when it's out of sight, where nothing gets redrawn.
    LaunchedEffect(tailnet) {
        tailnet.signedIn.drop(1).collect { signedIn ->
            val view = webView
            if (signedIn || view == null || stopped != null || !tailnet.isLeftBehind(currentUrl)) return@collect
            stopped = "Hearth signed out of Tailscale."
            view.loadUrl("about:blank")
        }
    }

    // Lets web apps (photo uploads etc.) use the system file picker.
    var pendingFiles by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        pendingFiles?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data))
        pendingFiles = null
    }
    val launchPicker by rememberUpdatedState { intent: Intent -> filePicker.tryLaunch(intent) }

    // Saves the login when the page leaves the screen, in case Android ends Hearth while it's away.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, url) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) logins.flush(url)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // Closing the app normally reaches the logins when its view is released. After its page stopped there's no
    // view left to release, so it's done here, or the app would stay signed in with logins not remembered.
    DisposableEffect(url) {
        onDispose {
            if (stopped != null && activity?.isChangingConfigurations != true) logins.closed(url)
        }
    }

    BackHandler {
        val view = webView
        if (view != null && view.canGoBack()) view.goBack() else onClose()
    }

    fun reload() {
        error = null
        // Showing the page again makes a new WebView, which opens the page that was showing.
        if (stopped != null) stopped = null else webView?.let(::load)
    }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            // Without a top bar the content padding still keeps the page clear of the status bar.
            if (!standalone) Box {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Close") } },
                    title = {
                        Column {
                            Text(appName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                pageTitle?.takeIf { it.isNotBlank() && it != appName } ?: currentUrl.toUri().host.orEmpty(),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = { reload() }) { Icon(Icons.Rounded.Refresh, "Reload") }
                        // The app's address, not the current page, so it matches an app created from the Apps list.
                        IconButton(onClick = { createApp(appName, url, iconUrl) }) {
                            Icon(Icons.Rounded.InstallMobile, "Create app")
                        }
                        IconButton(onClick = {
                            if (tailnet.onlyHere(currentUrl)) Toast.makeText(context, NOT_IN_BROWSER, Toast.LENGTH_LONG).show()
                            else openExternally(context, currentUrl)
                        }) { Icon(Icons.Rounded.OpenInBrowser, "Open in browser") }
                    },
                    // Tinted, unlike other pages: the web app's own page starts right under it.
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                )
                // Drawn over the bar's bottom edge rather than below it, so showing it doesn't resize the page.
                if (connecting) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.BottomCenter))
                } else if (progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter),
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
            if (stopped == null) AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        // First, since the profile (whose cookies the app gets) can't change once the view is in use.
                        logins.attach(this, appName, url, iconUrl)
                        // Without this the view defaults to wrap-content height, which WebView treats as a
                        // zero-height viewport: pages sized with height: 100% or vh collapse or lay out wrong.
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        // A page has no business reading the phone's files or other apps' content. Picking a
                        // file to upload doesn't go through either.
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        applyStrict(this, strict)
                        webViewClient = object : WebViewClient() {
                            // The page Hearth's Tailscale last answered for in the server's place. WebView tells of the
                            // answer before it says that the page has started, which mustn't clear the error again.
                            private var refused: String? = null

                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val scheme = request.url.scheme?.lowercase()
                                if (scheme == "http" || scheme == "https") {
                                    // A link from a page on the home network to one on the tailnet.
                                    if (!request.isForMainFrame || !tailnet.needsPreparing(request.url.toString())) return false
                                    currentUrl = request.url.toString()
                                    asked = false
                                    load(view)
                                    return true
                                }
                                // mailto:, intent:, app links and the like belong to other apps.
                                openExternally(ctx, request.url.toString())
                                return true
                            }

                            // Called for every part of a page, off the main thread.
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                                tailnet.refuse(request.url)

                            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                if (url.substringBefore('#') != refused) error = null
                                refused = null
                            }

                            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                                if (stopped == null) currentUrl = url
                                canGoBack = view.canGoBack()
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, err: WebResourceError) {
                                if (!request.isForMainFrame) return
                                val reason = err.description?.toString().orEmpty()
                                error = when {
                                    // Hearth's Tailscale couldn't open the connection. Over https there's no way to hear why.
                                    "ERR_TUNNEL_CONNECTION_FAILED" in reason -> "Hearth couldn't reach it over Tailscale. Is the server on, and the app running?"
                                    else -> reason.ifBlank { "The page didn't load." }
                                }
                            }

                            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                                if (!request.isForMainFrame) return
                                // Hearth's Tailscale answers in the server's place when it can't reach it, and says why here.
                                val code = response.responseHeaders?.entries?.firstOrNull { it.key.equals("Hearth-Error", ignoreCase = true) }?.value
                                if (code != null) {
                                    val problem = TailnetProblem.of(code)
                                    // The server itself did answer, or this would be another problem.
                                    error = if (problem == TailnetProblem.Refused) "Nothing answers there. Is the app running?" else problem.message
                                    refused = request.url.toString().substringBefore('#')
                                }
                            }

                            override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String?, realm: String?) {
                                if (!tailnet.answer(handler, host, realm)) super.onReceivedHttpAuthRequest(view, handler, host, realm)
                            }

                            @SuppressLint("WebViewClientOnReceivedSslError")
                            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, err: SslError) {
                                handler.cancel()
                                error = "The app's HTTPS certificate isn't trusted by this phone."
                            }

                            // Without this, Android ends all of Hearth along with the page.
                            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                if (webView === view) webView = null
                                progress = 0
                                canGoBack = false
                                stopped = if (detail.didCrash()) "The page crashed." else "Android closed the page to free up memory."
                                return true
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) {
                                progress = newProgress
                            }

                            override fun onReceivedTitle(view: WebView, title: String?) {
                                pageTitle = title
                            }

                            override fun onShowFileChooser(
                                view: WebView,
                                callback: ValueCallback<Array<Uri>>,
                                params: FileChooserParams,
                            ): Boolean {
                                pendingFiles?.onReceiveValue(null)
                                pendingFiles = callback
                                if (!launchPicker(params.createIntent())) {
                                    callback.onReceiveValue(null)
                                    pendingFiles = null
                                    Toast.makeText(ctx, "No app on this phone can choose files", Toast.LENGTH_LONG).show()
                                }
                                return true
                            }
                        }
                        // The browser has its own cookies, so this may ask the user to sign in to the app again.
                        setDownloadListener { downloadUrl, userAgent, disposition, mimeType, _ ->
                            if (tailnet.onlyHere(downloadUrl)) {
                                tailnet.download(WebDownload(downloadUrl, userAgent, disposition, mimeType, logins.cookies(url, downloadUrl)))
                            } else {
                                openExternally(ctx, downloadUrl)
                            }
                        }
                        webView = this
                        asked = false
                        load(this)
                    }
                },
                // The setting can change while a home screen app is open in its own window.
                update = { view ->
                    if (view.tag != strict) applyStrict(view, strict)
                },
                onRelease = { view ->
                    if (webView === view) webView = null
                    // A view whose page has stopped has nothing left to stop, and is only destroyed.
                    if (stopped == null) view.stopLoading()
                    view.destroy()
                    // Rotating recreates the view, and a page that stopped is reloaded: either way the app is still open.
                    if (activity?.isChangingConfigurations == true || stopped != null) logins.flush(url) else logins.closed(url)
                },
            )

            stopped?.let { message ->
                EmptyState("$appName stopped", message) {
                    Button(onClick = { reload() }) { Text("Reload") }
                }
            }

            error?.takeIf { stopped == null }?.let { message ->
                EmptyState(
                    "Couldn't open $appName",
                    message,
                    // Opaque so the half-loaded page underneath doesn't show through.
                    Modifier.background(MaterialTheme.colorScheme.background),
                ) {
                    Button(onClick = { reload() }) { Text("Try again") }
                }
            }
        }
    }
}

// Short, since Android cuts a toast off after two lines.
private const val NOT_IN_BROWSER = "Only Hearth is on your tailnet. The browser needs the Tailscale app."

/**
 * Not strict matches what the in-app browser always did: http images and media on https pages where WebView
 * judges it safe, and cookies for sites embedded in frames. Strict allows neither.
 */
private fun applyStrict(view: WebView, strict: Boolean) {
    view.settings.mixedContentMode =
        if (strict) WebSettings.MIXED_CONTENT_NEVER_ALLOW else WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
    CookieManager.getInstance().setAcceptThirdPartyCookies(view, !strict)
    view.tag = strict
}

private fun openExternally(context: Context, url: String) {
    // "Open in browser" or a download, which would otherwise seem to do nothing without a browser.
    if (URLUtil.isNetworkUrl(url)) {
        context.openInBrowser(url)
        return
    }
    val intent = if (url.startsWith("intent:")) {
        // Links come from web content, so only let them reach apps that accept links from a browser.
        val parsed = runCatching { Intent.parseUri(url, Intent.URI_INTENT_SCHEME) }.getOrNull() ?: return
        parsed.apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            component = null
            selector = null
        }
    } else {
        Intent(Intent.ACTION_VIEW, url.toUri())
    }
    // If nothing on the phone can handle it, the user stays where they are.
    context.tryStartActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
