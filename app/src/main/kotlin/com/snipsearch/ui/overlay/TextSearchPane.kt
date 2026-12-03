package com.snipsearch.ui.overlay

import com.snipsearch.search.CookieSessionManager
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.snipsearch.search.ProviderResult
import com.snipsearch.search.SearchQueryBuilder
import com.snipsearch.storage.ProviderSelectionStore

/** Owns the WebView, its security policy, and one explicit RAM-only query snapshot. */
internal class TextSearchSession(
    private val context: Context,
    private val online: () -> Boolean = { hasNetwork(context) },
    private val createWebView: () -> WebView = { WebView(context) },
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val cookies: CookieSessionManager = CookieSessionManager.get(context),
) {
    private val providers = ProviderSelectionStore(context)
    @Volatile private var webView: WebView? = null
    private var webPolicy: ProviderTextNavigation? = null
    private var disposed = false
    private var submission = 0L
    @Volatile private var cookieSession: CookieSessionManager.Session? = null
    val canClearSession: Boolean get() = isOpen && !cookies.busy
    // Clear always ends this search, even offline with no cookie grant to revoke, so no stale
    // query stays launchable. The global clear already wipes every jar: no strict hide follows.
    fun clearSession(onComplete: (Boolean) -> Unit = {}) { cookies.clearSession(onComplete); close(hideCookies = false) }
    var target by mutableStateOf<String?>(null); private set
    var isOpen by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set
    @Volatile private var authorized = false
    /** When the user last clicked an opaque Google result redirect; its resolved target may open once. */
    @Volatile private var redirectArmedAt: Long? = null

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
                // A session clear ends the click that armed an opaque redirect; require a fresh one.
                redirectArmedAt = null
                if (webView === web) {
                    web.settings.blockNetworkLoads = true
                    web.stopLoading()
                }
            }, clearCache = { if (webView === web) web.clearCache(true) }, unblock = {
                if (webView === web && isOpen && !failed) {
                    if (!online()) fail() else try {
                        authorized = true
                        web.settings.blockNetworkLoads = false
                    } catch (_: RuntimeException) { fail() }
                }
            }, onRevoke = { if (webView === web) close() })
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
                        redirectArmedAt = clock()
                        return false
                    }
                    if (policy.isEmbedded(request.url)) {
                        if (userClick) redirectArmedAt = null
                        return false
                    }
                    val external = policy.externalTarget(request.url) ?: return true
                    // Only the navigation a clicked opaque redirect resolves to may open without a gesture.
                    val resolvedRedirect = request.method == "GET" && consumeRedirectArm()
                    if (userClick || resolvedRedirect) {
                        BrowserLinkLauncher.open(context, external)
                        // A script redirect leaves the redirect page loaded; return to the results.
                        if (resolvedRedirect && view != null && view.canGoBack() &&
                            view.url?.let { policy.isOpaqueRedirect(Uri.parse(it)) } == true
                        ) view.goBack()
                    }
                    return true
                }
                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (view === web && webView === web && request?.isForMainFrame == true && authorized) fail()
                }
            }
        } catch (_: RuntimeException) {
            releaseWebView()
            failed = true
        }
    }

    fun submit(query: String) {
        val provider = providers.textProvider
        val url = (SearchQueryBuilder.textSearchUrl(provider, query) as? ProviderResult.Valid)?.value
        if (url == null) {
            close()
            Toast.makeText(context, R.string.settings_query_rejected, Toast.LENGTH_SHORT).show()
            return
        }
        val policy = requireNotNull(ProviderTextNavigation.forProvider(provider.id))
        val ticket = ++submission
        if (!online()) { handOffOffline(url); return }
        // Refresh before taking ownership: a changed policy revokes the old view.
        val policyReady = try { cookies.refreshPolicy(); true } catch (_: RuntimeException) { false }
        if (submission != ticket) return
        disposed = false
        target = url; isOpen = true; failed = false; redirectArmedAt = null
        if (!online()) { handOffOffline(url); return }
        if (!policyReady || !policy.isEmbedded(Uri.parse(url))) { fail(); return }
        warm(policy)
        val web = webView ?: run {
            if (!online()) handOffOffline(url) else fail()
            return
        }
        val grant = cookieSession ?: run { fail(); return }
        val origin = android.net.Uri.parse(url).run { "$scheme://$encodedAuthority" }
        try {
            grant.authorize(origin, onDenied = { if (webView === web) fail() }) {
                if (webView === web && isOpen && !failed) {
                    if (!online()) handOffOffline(url) else try {
                        authorized = true
                        web.settings.blockNetworkLoads = false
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

    private fun fail() {
        authorized = false
        redirectArmedAt = null
        failed = true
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
        authorized = false; redirectArmedAt = null; target = null; isOpen = false; failed = false
        try { if (hideCookies && cookieSession == null) cookies.onHide() }
        catch (_: RuntimeException) { }
        finally { releaseWebView() }
    }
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

@Composable internal fun rememberTextSearchSession(): TextSearchSession {
    val context = LocalContext.current
    val session = remember(context) { TextSearchSession(context) }
    DisposableEffect(session) { onDispose { session.close() } }
    return session
}

@Composable internal fun TextSearchPane(session: TextSearchSession, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val host = remember(session, context) { ResultsSheet(context, session, onDismiss) }
    val colors = MaterialTheme.colorScheme
    AndroidView(factory = { host }, modifier = modifier.fillMaxSize().safeDrawingPadding(),
        update = { it.updateContent(colors.surface.toArgb(), colors.onSurface.toArgb(), colors.primary.toArgb()) })
}
