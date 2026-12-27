package com.snipsearch.ui.overlay

import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class TextSearchSessionTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun warmHasNoNavigationAndLocksDownWebView() {
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true })
        session.warm()
        val web = requireNotNull(session.webView)
        assertNull(shadowOf(web).lastLoadedUrl)
        assertTrue(web.settings.blockNetworkLoads)
        assertFalse(web.settings.allowFileAccess)
        assertFalse(web.settings.allowContentAccess)
        assertFalse(web.settings.javaScriptCanOpenWindowsAutomatically)
        assertTrue(web.settings.mediaPlaybackRequiresUserGesture)
        assertFalse(web.settings.domStorageEnabled)
        assertTrue(web.settings.javaScriptEnabled)
        assertEquals(android.webkit.WebSettings.LOAD_NO_CACHE, web.settings.cacheMode)
        assertFalse(session.isOpen)
        assertNull(session.target)
        session.close()
        assertNull(session.webView)
    }

    @Test fun googleUsesTheSharedQueryBoundWithoutSilentTruncation() {
        val store = com.snipsearch.storage.ProviderSelectionStore(context)
        store.textProvider = com.snipsearch.search.BuiltInProviders.GOOGLE
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true })
        try {
            val accepted = "a".repeat(2048)
            session.submit(accepted)
            assertTrue(session.isOpen)
            assertEquals(accepted, android.net.Uri.parse(session.target).getQueryParameter("q"))
            assertEquals(session.target, shadowOf(requireNotNull(session.webView)).lastLoadedUrl)
            session.submit(accepted + "b")
            assertFalse(session.isOpen)
            assertNull(session.target)
            assertNull(session.webView)
            assertEquals(context.getString(com.snipsearch.R.string.settings_query_rejected), org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        } finally { session.close() }
    }

    @Test fun changedPolicyRefreshesBeforeNewSearchOwnership() {
        var strict = false
        val cookies = com.snipsearch.search.CookieSessionManager(object : com.snipsearch.search.CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) = done()
            override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
            override fun clearStorage() = Unit
        }, { strict }, { 60_000L }, { 1_000L }, {}, { 1_500L })
        val session = TextSearchSession(context, online = { true }, cookies = cookies)
        session.submit("first synthetic")
        val old = requireNotNull(session.webView)
        strict = true // Simulates a writer that has not already called refreshPolicy.
        session.submit("second synthetic")
        assertTrue(shadowOf(old).wasDestroyCalled())
        assertTrue(session.isOpen)
        assertFalse(session.failed)
        assertEquals(TextSearchPolicy.googleUrl("second synthetic"), session.target)
        assertEquals(session.target, shadowOf(requireNotNull(session.webView)).lastLoadedUrl)
        session.close()
    }

    @Test fun failedAuthorizationKeepsTheExplicitBrowserTargetAndAllowsRetry() {
        var policyReads = 0
        var failOnRead: Int? = null
        val session = TextSearchSession(context, online = { true }, cookies = immediateCookies {
            check(++policyReads != failOnRead) { "Policy unavailable during authorize" }
            false
        })
        session.submit("first synthetic")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        assertFalse(web.settings.blockNetworkLoads)

        failOnRead = policyReads + 2 // The submit refresh succeeds; the authorize refresh throws.
        session.submit("second synthetic")
        assertTrue(session.isOpen)
        assertTrue(session.failed)
        assertEquals(TextSearchPolicy.googleUrl("second synthetic"), session.target)
        assertEquals(TextSearchPolicy.googleUrl("first synthetic"), shadowOf(web).lastLoadedUrl)
        assertTrue(web.settings.blockNetworkLoads)
        assertNotNull(client.shouldInterceptRequest(web, request("https://www.google.com/search?q=synthetic")))

        session.submit("second synthetic")
        assertFalse(session.failed)
        assertEquals(session.target, shadowOf(web).lastLoadedUrl)
        assertFalse(web.settings.blockNetworkLoads)
        session.close()
    }

    @Test fun policyFailureDoesNotPutAReplacementSearchOnBrowserFallback() {
        var policyReads = 0
        var replaceOnRead: Int? = null
        lateinit var session: TextSearchSession
        session = TextSearchSession(context, online = { true }, cookies = immediateCookies {
            if (++policyReads == replaceOnRead) {
                session.submit("same query")
                error("Superseded authorization failed")
            }
            false
        })
        session.submit("first synthetic")
        val web = requireNotNull(session.webView)
        replaceOnRead = policyReads + 2
        session.submit("same query")
        assertSame(web, session.webView)
        assertFalse(session.failed)
        assertFalse(web.settings.blockNetworkLoads)
        assertEquals(TextSearchPolicy.googleUrl("same query"), shadowOf(web).lastLoadedUrl)
        session.close()
    }

    @Test fun singleSubmitLoadsSnapshotAndCloseReleasesIt() {
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true })
        session.warm()
        session.submit("hello & goodbye")
        val target = TextSearchPolicy.googleUrl("hello & goodbye")
        assertEquals(target, shadowOf(requireNotNull(session.webView)).lastLoadedUrl)
        assertEquals(target, session.target)
        assertTrue(session.isOpen)
        assertFalse(session.failed)
        val oldWeb = requireNotNull(session.webView)
        session.close()
        assertTrue(shadowOf(oldWeb).wasDestroyCalled())
        assertTrue(shadowOf(oldWeb).wasClearHistoryCalled())
        assertTrue(shadowOf(oldWeb).wasClearCacheCalled())
        assertTrue(oldWeb.settings.blockNetworkLoads)
        assertNull(session.target)
        assertNull(session.webView)
        assertFalse(session.isOpen)
        session.close()
    }

    @Test fun offlineSearchImmediatelyOpensTheBrowserWithoutAWebViewOrPane() {
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { false },
            createWebView = { error("Offline search must not construct a WebView") })
        session.warm()
        assertNull(shadowOf(context).nextStartedActivity)
        session.submit("offline text")
        val intent = shadowOf(context).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
        assertEquals(TextSearchPolicy.googleUrl("offline text"), intent.dataString)
        assertFalse(session.isOpen)
        assertNull(session.target)
        assertNull(session.webView)
        assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test fun offlineBrowserRefusalShowsFeedbackAndLeavesNoPendingSearch() {
        for (failure in listOf(android.content.ActivityNotFoundException(), SecurityException())) {
            val refused = object : android.content.ContextWrapper(context) {
                override fun startActivity(intent: android.content.Intent) { throw failure }
            }
            val session = TextSearchSession(refused, online = { false }, cookies = immediateCookies())
            session.submit("offline query")
            assertEquals(context.getString(com.snipsearch.R.string.overlay_no_action_app),
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
            assertFalse(session.isOpen)
            assertNull(session.target)
        }
    }

    @Test fun clearWithoutAWebViewWipesOnceAndOrdinaryHideStillWipes() {
        for (sync in listOf(true, false)) {
            val callbacks = ArrayDeque<() -> Unit>()
            var removes = 0
            val cookies = com.snipsearch.search.CookieSessionManager(object : com.snipsearch.search.CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) { removes++; if (sync) done() else callbacks.addLast(done) }
                override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
                override fun clearStorage() = Unit
            }, { true }, { 60_000L }, { 1_000L }, {}, { 1_500L })
            fun drain() { while (callbacks.isNotEmpty()) callbacks.removeFirst()() }
            // A failed WebView creation leaves the fallback without a registered grant.
            val cleared = TextSearchSession(context, online = { true }, cookies = cookies, createWebView = { error("Unavailable") })
            cleared.submit("offline text")
            assertTrue(cleared.failed)
            assertNotNull(cleared.target)
            cleared.clearSession()
            drain()
            // The query is scrubbed, so the browser fallback cannot launch it after Clear.
            assertFalse(cleared.isOpen)
            assertNull(cleared.target)
            assertEquals("sync=$sync clear", 1, removes)
            // An ordinary strict hide of such a session still wipes on its own.
            val hidden = TextSearchSession(context, online = { true }, cookies = cookies, createWebView = { error("Unavailable") })
            hidden.submit("offline text")
            hidden.close()
            drain()
            assertEquals("sync=$sync hide", 2, removes)
        }
    }

    @Test fun pendingCookieBarrierBlocksNetworkAndCloseCancelsLoad() {
        val callbacks = ArrayDeque<() -> Unit>()
        val cookies = com.snipsearch.search.CookieSessionManager(object : com.snipsearch.search.CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) { callbacks.addLast(done) }
            override fun seed(origin: String, done: (Boolean) -> Unit) { callbacks.addLast { done(true) } }
            override fun clearStorage() = Unit
        }, { false }, { 60_000L }, { 1_000L }, {}, { 1_500L })
        val session = TextSearchSession(context, online = { true }, cookies = cookies)
        session.warm()
        val web = requireNotNull(session.webView)
        session.submit("synthetic")
        assertTrue(web.settings.blockNetworkLoads)
        assertNull(shadowOf(web).lastLoadedUrl)
        assertFalse(session.canClearSession)
        callbacks.removeFirst()()
        assertFalse(web.settings.blockNetworkLoads)
        assertTrue(session.canClearSession)
        session.clearSession()
        assertTrue(web.settings.blockNetworkLoads)
        session.submit("second synthetic")
        session.close()
        while (callbacks.isNotEmpty()) callbacks.removeFirst()()
        assertEquals(TextSearchPolicy.googleUrl("synthetic"), shadowOf(web).lastLoadedUrl)
        assertTrue(shadowOf(web).wasDestroyCalled())
    }

    @Test fun networkRevokedWhileCookieSeedPendingFallsBackWithoutLoading() {
        var online = true
        val callbacks = ArrayDeque<() -> Unit>()
        val cookies = com.snipsearch.search.CookieSessionManager(object : com.snipsearch.search.CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) { callbacks.addLast(done) }
            override fun seed(origin: String, done: (Boolean) -> Unit) { callbacks.addLast { done(true) } }
            override fun clearStorage() = Unit
        }, { false }, { 60_000L }, { 1_000L }, {}, { 1_500L })
        val session = TextSearchSession(context, online = { online }, cookies = cookies)
        session.submit("synthetic offline")
        val web = requireNotNull(session.webView)
        online = false
        while (callbacks.isNotEmpty()) callbacks.removeFirst()()
        assertTrue(web.settings.blockNetworkLoads)
        assertNull(shadowOf(web).lastLoadedUrl)
        assertEquals(TextSearchPolicy.googleUrl("synthetic offline"), shadowOf(context).nextStartedActivity.dataString)
        assertFalse(session.isOpen)
        assertNull(session.target)
        assertNull(shadowOf(context).nextStartedActivity)
        session.close()
    }

    @Test fun deniedSeedShowsFallbackAndCannotReopenOnOtherStrictHide() {
        var completion: ((Boolean) -> Unit)? = null
        var strict = false
        var seeds = 0
        var last = 1000L
        val cookies = com.snipsearch.search.CookieSessionManager(object : com.snipsearch.search.CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) = done()
            override fun clearStorage() {}
            override fun seed(origin: String, done: (Boolean) -> Unit) { seeds++; completion = done }
        }, { strict }, { 60000L }, { last }, { last = it }, { 1500L })
        val session = TextSearchSession(context, cookies = cookies, online = { true })
        session.submit("synthetic query")
        val web = requireNotNull(session.webView)
        requireNotNull(completion)(false)
        assertTrue(session.failed)
        assertTrue(web.settings.blockNetworkLoads)
        strict = true
        cookies.onHide()
        assertEquals(1, seeds)
        assertTrue(session.failed)
        assertTrue(web.settings.blockNetworkLoads)
        session.close()
        assertTrue(shadowOf(web).wasDestroyCalled())
    }

    @Test fun selectedProvidersEmbedOnlyTheirOwnResultsAndDoNotLoadUntilSearch() {
        val store = com.snipsearch.storage.ProviderSelectionStore(context)
        val presets = com.snipsearch.search.BuiltInProviders
        try {
            for (preset in presets.textPresets.filter { it.config.id != "google" }) {
                store.textProvider = preset.config
                val session = TextSearchSession(context, online = { true }, cookies = immediateCookies())
                session.warm()
                val page = requireNotNull(session.webView)
                val client = shadowOf(page).webViewClient
                assertNull(shadowOf(page).lastLoadedUrl)
                assertTrue(page.settings.blockNetworkLoads)
                assertNull(session.target)
                session.submit("selected & text")
                val expected = when (preset.config.id) {
                    "duckduckgo" -> "https://duckduckgo.com/?q=selected%20%26%20text"
                    "brave" -> "https://search.brave.com/search?q=selected%20%26%20text"
                    else -> "https://www.startpage.com/sp/search?query=selected%20%26%20text"
                }
                assertEquals(expected, session.target)
                assertEquals(expected, shadowOf(page).lastLoadedUrl)
                assertFalse(session.failed)
                assertNull(client.shouldInterceptRequest(page, request(expected)))
                assertTrue(client.shouldOverrideUrlLoading(page, request("https://www.google.com/search?q=other", click = false)))
                assertNotNull(client.shouldInterceptRequest(page, request("https://www.google.com/search?q=other")))
                assertTrue(client.shouldOverrideUrlLoading(page, request("https://name@example.invalid/")))
                assertNull(shadowOf(context).nextStartedActivity)
                store.textProvider = presets.GOOGLE
                assertNull(client.shouldInterceptRequest(page, request(expected)))
                assertEquals(expected, session.target)
                session.close()
                assertNull(session.target)
            }
        } finally { store.textProvider = presets.GOOGLE }
    }

    @Test fun offlineSearchOpensSelectedProvidersUrlAndRejectedQueryDoesNotLaunch() {
        val store = com.snipsearch.storage.ProviderSelectionStore(context)
        store.textProvider = com.snipsearch.search.BuiltInProviders.DUCKDUCKGO
        try {
            val session = TextSearchSession(context, online = { false }, cookies = immediateCookies(),
                createWebView = { error("Offline search needs no WebView") })
            session.warm()
            assertNull(shadowOf(context).nextStartedActivity)
            session.submit("offline query")
            assertFalse(session.isOpen)
            assertNull(session.target)
            assertEquals("https://duckduckgo.com/?q=offline%20query", shadowOf(context).nextStartedActivity.dataString)
            session.submit("x".repeat(2049))
            assertEquals(context.getString(com.snipsearch.R.string.settings_query_rejected), org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
            assertNull(shadowOf(context).nextStartedActivity)
        } finally { store.textProvider = com.snipsearch.search.BuiltInProviders.GOOGLE }
    }

    @Test fun changingEmbeddedProviderDestroysThePreviouslyWarmedPage() {
        val store = com.snipsearch.storage.ProviderSelectionStore(context)
        store.textProvider = com.snipsearch.search.BuiltInProviders.GOOGLE
        val session = TextSearchSession(context, online = { true }, cookies = immediateCookies())
        session.warm()
        val page = requireNotNull(session.webView)
        try {
            store.textProvider = com.snipsearch.search.BuiltInProviders.DUCKDUCKGO
            session.submit("synthetic query")
            val replacement = requireNotNull(session.webView)
            assertNotSame(page, replacement)
            assertTrue(shadowOf(page).wasDestroyCalled())
            assertEquals("https://duckduckgo.com/?q=synthetic%20query", shadowOf(replacement).lastLoadedUrl)
        } finally {
            session.close()
            store.textProvider = com.snipsearch.search.BuiltInProviders.GOOGLE
        }
    }

    @Test fun clickedDuckDuckGoResultUnwrapsAndOpensOutsideThePane() {
        val store = com.snipsearch.storage.ProviderSelectionStore(context)
        store.textProvider = com.snipsearch.search.BuiltInProviders.DUCKDUCKGO
        val session = TextSearchSession(context, online = { true }, cookies = immediateCookies())
        try {
            session.submit("synthetic")
            val page = requireNotNull(session.webView)
            val client = shadowOf(page).webViewClient
            val wrapper = "https://duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.invalid%2F"
            assertTrue(client.shouldOverrideUrlLoading(page, request(wrapper, click = false)))
            assertNotNull(client.shouldInterceptRequest(page, request(wrapper)))
            assertNull(shadowOf(context).nextStartedActivity)
            assertTrue(client.shouldOverrideUrlLoading(page, request(wrapper)))
            assertEquals("https://example.invalid/", shadowOf(context).nextStartedActivity.dataString)
        } finally {
            session.close()
            store.textProvider = com.snipsearch.search.BuiltInProviders.GOOGLE
        }
    }

    private fun request(url: String, click: Boolean = true) = object : WebResourceRequest {
        override fun getUrl() = android.net.Uri.parse(url)
        override fun isForMainFrame() = true
        override fun isRedirect() = false
        override fun hasGesture() = click
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    @Test fun requestGateBlocksWarmTrafficAndFileAccessAndRevokesOnLoadError() {
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true })
        session.warm()
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        val remote = request("https://www.google.com/search?q=hello")
        assertNotNull(client.shouldInterceptRequest(web, remote))
        session.submit("hello")
        assertNull(client.shouldInterceptRequest(web, remote))
        assertNotNull(client.shouldInterceptRequest(web, request("file:///screen.png")))
        assertTrue(client.shouldOverrideUrlLoading(web, request("intent://example")))
        client.onReceivedError(web, remote, null)
        assertTrue(session.failed)
        assertTrue(web.settings.blockNetworkLoads)
        assertNotNull(client.shouldInterceptRequest(web, remote))
        session.close()
    }

    @Test fun unavailableWebViewProviderDegradesWithoutCrash() {
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, createWebView = { throw IllegalStateException("unavailable") })
        session.warm()
        session.submit("hello")
        assertTrue(session.failed)
        assertNull(session.webView)
        session.close()
    }

    @Test fun selectionToolbarTracksHighlightAndClampsAtScreenEdges() {
        val size = IntSize(400, 800)
        val toolbar = IntSize(100, 48)
        val middle = selectionToolbarPosition(androidx.compose.ui.geometry.Offset(220f, 330f), size, toolbar, 8f, 12f, 24f, 24f)
        assertEquals(228, middle.x)
        assertEquals(338, middle.y)
        val bottom = selectionToolbarPosition(androidx.compose.ui.geometry.Offset(220f, 755f), size, toolbar, 8f, 12f, 24f, 24f)
        assertEquals(699, bottom.y)
        // Adding actions changes the bubble's overall width, not its primary anchor width.
        val extraRow = selectionToolbarPosition(androidx.compose.ui.geometry.Offset(220f, 330f), size, IntSize(100, 96), 8f, 12f, 24f, 24f)
        assertEquals(middle.x, extraRow.x)
        assertEquals(middle.y, extraRow.y)
        val edge = selectionToolbarPosition(androidx.compose.ui.geometry.Offset(390f, 40f), size, toolbar, 8f, 12f, 24f, 24f)
        assertEquals(282, edge.x)
        assertEquals(48, edge.y)
        // A cutout on the right in landscape: the bubble stays out of it, on either side of the anchor.
        fun cutout(x: Float) = selectionToolbarPosition(androidx.compose.ui.geometry.Offset(x, 330f), size, toolbar, 8f, 12f, 24f, 24f, 30f, 50f).x
        assertEquals(228, cutout(220f))
        assertEquals(142, cutout(250f))
        assertEquals(42, cutout(-90f))
    }

    @Test fun toolbarLeavesTheClipboardPreviewsCornerAfterACopyUntilTheSelectionChanges() {
        val canvas = IntSize(400, 800)
        val toolbar = IntSize(100, 48)
        val corner = IntSize(280, 150)
        val space = ClipboardPreviewSpace()
        val low = androidx.compose.ui.geometry.Offset(60f, 700f)
        fun at(selection: Any?, anchor: androidx.compose.ui.geometry.Offset = low) = space.place(selection, toolbar, canvas, corner, 24f) {
            selectionToolbarPosition(anchor, canvas, toolbar, 8f, 12f, 24f, it)
        }
        val usual = at("a")
        assertEquals(708, usual.y)
        space.copied("a")
        assertTrue(at("a").y + toolbar.height <= canvas.height - corner.height)
        // Another selection while the preview is still up avoids it too, and a toolbar elsewhere stays put.
        assertTrue(at("b").y + toolbar.height <= canvas.height - corner.height)
        assertEquals(308, at("a", androidx.compose.ui.geometry.Offset(60f, 300f)).y)
        space.showing = false
        assertTrue("no second jump", at("a").y < usual.y)
        assertEquals(usual, at("b"))
    }

    @Test fun imageToolbarSitsUnderTheBoxThenAboveItThenOverIt() {
        val size = IntSize(400, 800)
        val toolbar = IntSize(100, 48)
        fun at(box: Rect) = imageToolbarPosition(box, size, toolbar, 20f, 12f, 60f, 24f)
        // Centred under the box.
        assertEquals(androidx.compose.ui.unit.IntOffset(150, 320), at(Rect(100f, 200f, 300f, 300f)))
        // No room below: above the box.
        assertEquals(androidx.compose.ui.unit.IntOffset(150, 552), at(Rect(100f, 620f, 300f, 760f)))
        // No room above or below: beside a narrow box, level with its middle.
        assertEquals(androidx.compose.ui.unit.IntOffset(170, 411), at(Rect(100f, 80f, 150f, 790f)))
        assertEquals(androidx.compose.ui.unit.IntOffset(130, 411), at(Rect(250f, 80f, 300f, 790f)))
        // ...or over the middle of a box that fills the screen, away from its corners.
        assertEquals(androidx.compose.ui.unit.IntOffset(150, 411), at(Rect(0f, 80f, 400f, 790f)))
        // A navigation bar on the right leaves no room on that side, so the bubble goes left.
        assertEquals(androidx.compose.ui.unit.IntOffset(220, 411), at(Rect(150f, 80f, 200f, 790f)))
        assertEquals(androidx.compose.ui.unit.IntOffset(30, 411),
            imageToolbarPosition(Rect(150f, 80f, 200f, 790f), size, toolbar, 20f, 12f, 60f, 24f, rightInset = 80f))
        // Near a side edge: kept inside the inset.
        assertEquals(12, at(Rect(0f, 200f, 60f, 300f)).x)
        assertEquals(288, at(Rect(340f, 200f, 400f, 300f)).x)
    }

    @Test fun toolbarFollowsLastActiveHandleWithRtlAndMultilineBounds() {
        val words = listOf(
            SelectableWord(0, 0..2, com.snipsearch.extraction.PixelRegion(0, 0, 10, 10), false),
            SelectableWord(0, 3..5, com.snipsearch.extraction.PixelRegion(10, 0, 20, 10), true),
        )
        val rects = listOf(Rect(1f, 2f, 11f, 12f), Rect(21f, 2f, 31f, 12f))
        assertEquals(androidx.compose.ui.geometry.Offset(11f, 12f), selectionHandleAnchor(words, rects, 0, false))
        assertEquals(androidx.compose.ui.geometry.Offset(21f, 12f), selectionHandleAnchor(words, rects, 1, false))
        assertEquals(selectionHandleAnchor(words, rects, 0, true), activeSelectionHandle(words, rects, 0..1, SelectionHandle.START))
        assertEquals(selectionHandleAnchor(words, rects, 1, false), activeSelectionHandle(words, rects, 0..1, SelectionHandle.END))
        assertNull(activeSelectionHandle(words, rects, null, SelectionHandle.START))
        val rtl = words.map { it.copy(rtl = true) }
        assertEquals(androidx.compose.ui.geometry.Offset(11f, 12f), activeSelectionHandle(rtl, rects, 0..1, SelectionHandle.START))
        assertEquals(androidx.compose.ui.geometry.Offset(21f, 12f), activeSelectionHandle(rtl, rects, 0..1, SelectionHandle.END))
        val multiline = listOf(Rect(20f, 10f, 100f, 30f), Rect(5f, 70f, 50f, 90f))
        assertEquals(androidx.compose.ui.geometry.Offset(20f, 30f), activeSelectionHandle(words, multiline, 0..1, SelectionHandle.START))
        assertEquals(androidx.compose.ui.geometry.Offset(5f, 90f), activeSelectionHandle(words, multiline, 0..1, SelectionHandle.END))

    }

    @Test fun heightChangesRetainAuthorizedQueryAndNewSearchIsExplicit() {
        var loadCount = 0
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, createWebView = {
            object : WebView(context) {
                override fun loadUrl(url: String) { loadCount++; super.loadUrl(url) }
            }
        })
        session.submit("first query")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        val remote = request("https://www.google.com/search?q=first")
        val target = session.target
        assertTrue(session.isOpen)
        assertFalse(web.settings.blockNetworkLoads)
        assertNull(client.shouldInterceptRequest(web, remote))
        assertTrue(session.isOpen)
        assertSame(web, session.webView)
        assertEquals(target, session.target)
        assertEquals(1, loadCount)
        assertFalse(web.settings.blockNetworkLoads)
        assertNull(client.shouldInterceptRequest(web, remote))
        session.submit("second query")
        assertEquals(2, loadCount)
        assertTrue(shadowOf(web).wasOnResumeCalled())
        assertFalse(web.settings.blockNetworkLoads)
        assertEquals(TextSearchPolicy.googleUrl("second query"), session.target)
        assertEquals(TextSearchPolicy.googleUrl("second query"), shadowOf(web).lastLoadedUrl)
        session.close()
        assertTrue(shadowOf(web).wasDestroyCalled())
        assertNull(session.target)
    }

    @Test fun browserTargetFollowsCurrentSafePageAndFallsBackToOriginalSearch() {
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true })
        session.submit("guide", com.snipsearch.search.BuiltInProviders.BRAVE)
        val original = session.target
        assertEquals(original, session.browserTarget)
        val web = requireNotNull(session.webView)
        web.alpha = 1f
        val news = "https://search.brave.com/news?q=guide"
        web.loadUrl(news)
        assertEquals(news, session.browserTarget)
        for (url in listOf("https://search.brave.com/go/v1/opaqueToken", "https://user:pass@example.org/", "about:blank")) {
            web.loadUrl(url)
            assertEquals(original, session.browserTarget)
        }
        session.close()
        assertNull(session.browserTarget)
    }
}
