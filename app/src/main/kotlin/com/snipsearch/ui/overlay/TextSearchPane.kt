package com.snipsearch.ui.overlay

import com.snipsearch.search.CookieSessionManager
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import com.snipsearch.R
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.snipsearch.search.ProviderResult
import com.snipsearch.search.SearchProviderConfig
import com.snipsearch.search.SearchQueryBuilder
import com.snipsearch.search.UploadFailureReason
import com.snipsearch.storage.ProviderSelectionStore

/** Owns the WebView, its security policy, and one explicit RAM-only query snapshot. */
internal class TextSearchSession(
    private val context: Context,
    private val online: () -> Boolean = { hasNetwork(context) },
    private val createWebView: () -> WebView = { WebView(context) },
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val cookies: CookieSessionManager = CookieSessionManager.get(context),
    /** Ends the overlay after a searched !bang hands its destination to the browser. */
    private val onHandoff: () -> Unit = {},
) {
    private val providers = ProviderSelectionStore(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var webView: WebView? = null
    private var webPolicy: ProviderTextNavigation? = null
    private var disposed = false
    private var submission = 0L
    @Volatile private var cookieSession: CookieSessionManager.Session? = null
    val waitingForPage: Boolean get() = !failed && webView?.alpha == 0f
    val canClearSession: Boolean get() = isOpen && !cookies.busy
    // Clear always ends this search, even offline with no cookie grant to revoke, so no stale
    // query stays launchable. The global clear already wipes every jar: no strict hide follows.
    fun clearSession(onComplete: (Boolean) -> Unit = {}) { cookies.clearSession(onComplete); close(hideCookies = false) }
    var target by mutableStateOf<String?>(null); private set
    // Read at handoff so same-document history changes count and stale page callbacks cannot win.
    val browserTarget: String? get() {
        val original = target ?: return null
        if (!authorized || failed || waitingForPage) return original
        return safeBrowserPage(webView?.url, webPolicy) ?: original
    }
    var isOpen by mutableStateOf(false); private set
    /** Why the results could not load, or null while they load or show. */
    var failure by mutableStateOf<UploadFailureReason?>(null); private set
    val failed: Boolean get() = failure != null
    /** The engine this search uses, which [retry] keeps. */
    private var engine: SearchProviderConfig? = null
    val engineName: String get() = engine?.let { SearchEngine.of(it).label }.orEmpty()
    var loading by mutableStateOf(false); private set
    @Volatile private var authorized = false
    /** When the user last clicked an opaque result redirect; its resolved target may open once. */
    @Volatile private var redirectArmedAt: Long? = null
    /** When the user explicitly submitted a bang query; its first off-origin redirect may open once. */
    @Volatile private var bangRedirectArmedAt: Long? = null
    /** True when the armed bang came from [submit] (no prior results page to keep open in the sheet). */
    @Volatile private var bangFromSubmit = false

    fun warm() { ProviderTextNavigation.forProvider(providers.textProvider.id)?.let(::warm) }

    @SuppressLint("SetJavaScriptEnabled")
    private fun warm(policy: ProviderTextNavigation) {
        if (!online() || (webView != null && webPolicy == policy)) return
        releaseWebView()
        try {
            disposed = false
            val web = createWebView()
            webView = web
            webPolicy = policy
            // Lock the view down before the cookie manager can reach it through its callbacks.
            val settings = web.settings
            settings.allowContentAccess = false
            settings.allowFileAccess = false
            settings.blockNetworkLoads = true
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.mediaPlaybackRequiresUserGesture = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.domStorageEnabled = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.setGeolocationEnabled(false)
            settings.saveFormData = false
            // Required for provider results and CAPTCHA. Main-frame navigation is restricted to
            // that search provider’s HTTPS origins; clicked non-search-engine and outbound links open in the browser.
            // No native JS bridge, content/file access, mixed content, or cert bypass is exposed.
            settings.javaScriptEnabled = true
            cookieSession = cookies.register(block = {
                authorized = false
                // A session clear ends the click or bang submit that armed a redirect; require a fresh one.
                redirectArmedAt = null
                clearBangRedirectArm()
                if (webView === web) {
                    web.settings.blockNetworkLoads = true
                    web.stopLoading()
                }
            }, clearCache = { if (webView === web) web.clearCache(true) }, unblock = {
                if (webView === web && isOpen && !failed) {
                    if (!online()) fail(UploadFailureReason.OFFLINE) else try {
                        authorized = true
                        web.settings.blockNetworkLoads = false
                    } catch (_: RuntimeException) { fail() }
                }
            }, onRevoke = { if (webView === web) close() })
            // The provider has no pixels yet. Let the sheet surface show through until
            // Chromium can draw the first committed page, including a consent or CAPTCHA page.
            web.alpha = 0f
            web.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    // The grant's volatile flag closes the gate the moment the manager suspends or revokes it.
                    if (view !== web || webView !== web || !authorized || !granted() || request == null || request.url.scheme != "https") return blockedResponse()
                    if (request.isForMainFrame && !policy.isEmbedded(request.url) &&
                        !(policy.isOpaqueRedirect(request.url) && redirectArmed())
                    ) return blockedResponse()
                    return null
                }
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    if (view !== web || webView !== web || !authorized || !granted() || request == null) return true
                    if (!request.isForMainFrame) return request.url.scheme != "https"
                    val userClick = request.hasGesture() && !request.isRedirect && request.method == "GET"
                    if (policy.isOpaqueRedirect(request.url)) {
                        // Let the provider resolve a clicked result whose destination is hidden in a token.
                        if (!userClick) return true
                        clearBangRedirectArm()
                        redirectArmedAt = clock()
                        return false
                    }
                    if (policy.isEmbedded(request.url)) {
                        if (userClick) {
                            redirectArmedAt = null
                            if (policy.isBangSearchUrl(request.url)) {
                                bangRedirectArmedAt = clock()
                                bangFromSubmit = false
                            } else {
                                clearBangRedirectArm()
                            }
                        }
                        return false
                    }
                    // An unsafe first hop also ends a bang arm, so no later navigation can use it.
                    val external = policy.externalTarget(request.url) ?: run { clearBangRedirectArm(); return true }
                    // Only the navigation a clicked opaque redirect resolves to may open without a gesture.
                    val resolvedRedirect = request.method == "GET" && consumeRedirectArm()
                    // Or the first off-origin navigation after an explicitly searched !bang, once.
                    val fromSubmit = bangFromSubmit
                    val resolvedBang = !userClick && !resolvedRedirect && request.method == "GET" && consumeBangRedirectArm()
                    // Any other off-origin navigation means the bang did not redirect; never honor it later.
                    clearBangRedirectArm()
                    if (!userClick && !resolvedRedirect && !resolvedBang) return true
                    val opened = BrowserLinkLauncher.open(context, external)
                    // A script redirect leaves the redirect page loaded; return to the results.
                    if (resolvedRedirect && view.canGoBack() &&
                        view.url?.let { policy.isOpaqueRedirect(Uri.parse(it)) } == true
                    ) view.goBack()
                    if (resolvedBang && opened) {
                        // A searched bang has no results to keep: the handoff ends the overlay.
                        if (fromSubmit) closeAfterBangHandoff(web)
                        else if (view.url?.let { policy.isBangSearchUrl(Uri.parse(it)) } == true) {
                            if (view.canGoBack()) view.goBack() else closeAfterBangHandoff(web)
                        }
                    }
                    return true
                }
                override fun onPageCommitVisible(view: WebView?, url: String?) {
                    if (view === web && webView === web && authorized) {
                        web.fadeIn(from = minOf(web.alpha, PAGE_START_ALPHA))
                    }
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (view === web && webView === web && authorized) {
                        if (web.alpha == 0f) web.fadeIn()
                        loading = false
                    }
                }
                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (view === web && webView === web && request?.isForMainFrame == true && authorized) {
                        fail(UploadFailureReason.ofPageError(error?.errorCode ?: ERROR_UNKNOWN, online()))
                    }
                }
            }
        } catch (_: RuntimeException) {
            releaseWebView()
            failure = UploadFailureReason.WEBVIEW_UNAVAILABLE
            loading = false
        }
    }

    private fun searchUrl(query: String, provider: SearchProviderConfig = providers.textProvider) =
        (SearchQueryBuilder.textSearchUrl(provider, query) as? ProviderResult.Valid)?.value

    /** Searches with [provider], by default the one chosen in Settings. Another one applies to this search only. */
    fun submit(query: String, provider: SearchProviderConfig = providers.textProvider) {
        val url = searchUrl(query, provider)
        if (url == null) {
            close()
            Toast.makeText(context, R.string.settings_query_rejected, Toast.LENGTH_SHORT).show()
            return
        }
        start(url, provider, offline = { handOffOffline(url) })
    }

    /**
     * Loads the same search again after a failure, only on a tap. A new WebView leaves the failed
     * page out of the history. Offline, the sheet says so: only a browser button opens the browser.
     */
    fun retry() {
        val url = target ?: return
        val provider = engine ?: return
        if (!failed) return
        if (online()) releaseWebView()
        start(url, provider, offline = { fail(UploadFailureReason.OFFLINE) })
    }

    private fun start(url: String, provider: SearchProviderConfig, offline: () -> Unit) {
        val policy = requireNotNull(ProviderTextNavigation.forProvider(provider.id))
        val ticket = ++submission
        if (!online()) { offline(); return }
        // Refresh before taking ownership: a changed policy revokes the old view.
        val policyReady = try { cookies.refreshPolicy(); true } catch (_: RuntimeException) { false }
        if (submission != ticket) return
        disposed = false
        target = url; engine = provider; isOpen = true; failure = null; loading = true; redirectArmedAt = null; clearBangRedirectArm()
        if (!online()) { offline(); return }
        if (!policyReady || !policy.isEmbedded(Uri.parse(url))) { fail(); return }
        warm(policy)
        val web = webView ?: run {
            if (!online()) offline() else fail()
            return
        }
        val grant = cookieSession ?: run { fail(); return }
        val parsedUrl = Uri.parse(url)
        val origin = parsedUrl.run { "$scheme://$encodedAuthority" }
        val isBang = policy.isBangSearchUrl(parsedUrl)
        try {
            grant.authorize(origin, onDenied = { if (webView === web) fail() }) {
                if (webView === web && isOpen && !failed) {
                    if (!online()) offline() else try {
                        authorized = true
                        web.settings.blockNetworkLoads = false
                        if (isBang) {
                            bangRedirectArmedAt = clock()
                            bangFromSubmit = true
                        } else {
                            clearBangRedirectArm()
                        }
                        web.onResume()
                        web.loadUrl(url)
                    } catch (_: RuntimeException) { fail() }
                }
            }
        } catch (_: RuntimeException) {
            if (submission == ticket && cookieSession === grant) fail()
        }
    }

    private fun handOffOffline(url: String) {
        // Only a successful launch dismisses the selection, which remains usable on refusal.
        close()
        BrowserLinkLauncher.openSearch(context, Uri.parse(url))
    }

    fun noteInteraction() { cookieSession?.noteInteraction() }
    fun canScrollPageUp(): Boolean = webView?.canScrollVertically(-1) == true

    fun canGoBack(): Boolean = authorized && granted() && webView?.canGoBack() == true

    fun goBack(): Boolean {
        val web = webView ?: return false
        if (!authorized || !granted() || !web.canGoBack()) return false
        noteInteraction() // Expiry can synchronously close the session.
        if (webView !== web || !authorized || !granted()) return false
        redirectArmedAt = null
        clearBangRedirectArm()
        web.goBack()
        return true
    }

    fun renderInto(parent: ViewGroup, fallback: View) {
        val web = webView
        val content: View = if (failed || web == null) fallback else web
        if (content.parent !== parent) {
            parent.removeAllViews()
            (content.parent as? ViewGroup)?.removeView(content)
            parent.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    /** Allows test inspection without exposing raw WebView getters throughout the UI. */
    internal fun inspectWebView(inspect: (WebView?) -> Unit) { inspect(webView) }

    private fun granted(): Boolean = cookieSession?.allowed == true

    private fun redirectArmed(): Boolean = redirectArmedAt?.let { clock() - it in 0..REDIRECT_WINDOW_MS } == true

    private fun consumeRedirectArm(): Boolean = redirectArmed().also { redirectArmedAt = null }

    private fun bangRedirectArmed(): Boolean = bangRedirectArmedAt?.let { clock() - it in 0..REDIRECT_WINDOW_MS } == true

    private fun consumeBangRedirectArm(): Boolean = bangRedirectArmed().also { clearBangRedirectArm() }

    private fun clearBangRedirectArm() {
        bangRedirectArmedAt = null
        bangFromSubmit = false
    }

    private fun closeAfterBangHandoff(web: WebView) {
        if (webView !== web) return
        authorized = false
        redirectArmedAt = null
        clearBangRedirectArm()
        target = null
        isOpen = false
        failure = null
        loading = false
        cookieSession?.revokeRequest()
        runCatching {
            web.settings.blockNetworkLoads = true
            web.stopLoading()
        }
        // Defer WebView.destroy() off the WebViewClient.shouldOverrideUrlLoading stack frame.
        val expectedSubmission = submission
        val posted = runCatching {
            mainHandler.post {
                if (webView === web && submission == expectedSubmission && !isOpen) {
                    close()
                    onHandoff()
                }
            }
        }.getOrDefault(false)
        if (!posted) { close(); onHandoff() }
    }

    private fun fail(reason: UploadFailureReason = UploadFailureReason.LOAD_ERROR) {
        authorized = false
        redirectArmedAt = null
        clearBangRedirectArm()
        failure = reason
        loading = false
        cookieSession?.revokeRequest()
        val web = webView ?: return
        runCatching { web.settings.blockNetworkLoads = true; web.stopLoading() }
    }

    private fun releaseWebView() {
        val web = webView ?: return
        val session = cookieSession
        cookieSession = null
        webView = null
        webPolicy = null
        try { session?.close() }
        catch (_: RuntimeException) { }
        finally {
            runCatching { web.settings.blockNetworkLoads = true; web.stopLoading() }
            web.animate().cancel()
            (web.parent as? ViewGroup)?.removeView(web)
            runCatching { web.clearHistory() }
            runCatching { web.clearCache(true) }
            runCatching { web.clearFormData() }
            runCatching { web.removeAllViews() }
            runCatching { web.destroy() }
        }
    }

    fun close() = close(hideCookies = true)

    private fun close(hideCookies: Boolean) {
        if (disposed) return
        disposed = true
        authorized = false; redirectArmedAt = null; clearBangRedirectArm(); target = null; isOpen = false; failure = null; loading = false
        try { if (hideCookies && cookieSession == null) cookies.onHide() }
        catch (_: RuntimeException) { }
        finally { releaseWebView() }
    }
}

/** Accepts an embedded text-results URL for browser handoff only when it is safe and not an opaque redirector. */
internal fun safeBrowserPage(raw: String?, policy: ProviderTextNavigation?): String? {
    if (raw.isNullOrBlank()) return null
    val uri = Uri.parse(raw)
    if (!TextSearchPolicy.isSafeBrowserLink(uri)) return null
    if (policy != null && policy.isOpaqueRedirect(uri)) return null
    return raw
}

private const val REDIRECT_WINDOW_MS = 10_000L

private fun blockedResponse() = WebResourceResponse("text/plain", "UTF-8", byteArrayOf().inputStream())
private fun hasNetwork(context: Context): Boolean {
    if (context.checkSelfPermission(Manifest.permission.INTERNET) != PackageManager.PERMISSION_GRANTED) return false
    return try {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager?.activeNetwork
        network != null && manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (_: RuntimeException) { false }
}

@Composable internal fun rememberTextSearchSession(onHandoff: () -> Unit = {}): TextSearchSession {
    val context = LocalContext.current
    val handoff by rememberUpdatedState(onHandoff)
    val session = remember(context) { TextSearchSession(context, onHandoff = { handoff() }) }
    DisposableEffect(session) { onDispose { session.close() } }
    return session
}

/** Text results in the shared sheet. [onHandoff] ends the overlay once the search moves to the browser. */
@Composable internal fun TextSearchPane(session: TextSearchSession, onHandoff: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val host = remember(session, context) { ResultsSheet(context, session, onHandoff) }
    val colors = MaterialTheme.colorScheme
    val sheetColors = colors.sheetColors()
    ResultsSheetPane(host, colors.surface, modifier) {
        it.updateContent(sheetColors)
    }
}
