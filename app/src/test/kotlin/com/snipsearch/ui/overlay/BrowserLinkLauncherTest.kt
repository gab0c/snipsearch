package com.snipsearch.ui.overlay

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.webkit.WebResourceRequest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BrowserLinkLauncherTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val clicked = Uri.parse("https://example.org/article")

    @Test fun customTabTargetsDefaultBrowserWithNullSessionAndNoReferrerOrHeaders() {
        val probe = Intent(Intent.ACTION_VIEW, BrowserLinkLauncher.browserProbe).addCategory(Intent.CATEGORY_BROWSABLE)
        val resolved = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "example.browser"; name = "example.browser.Main"; exported = true
                applicationInfo = ApplicationInfo().apply { packageName = "example.browser" }
            }
        }
        shadowOf(app.packageManager).addResolveInfoForIntent(probe, listOf(resolved))
        val intent = requireNotNull(BrowserLinkLauncher.intent(app, clicked))
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(clicked, intent.data)
        assertEquals("example.browser", intent.`package`)
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(intent.hasExtra(BrowserLinkLauncher.SESSION))
        assertNull(intent.extras?.getBinder(BrowserLinkLauncher.SESSION))
        assertEquals(setOf(BrowserLinkLauncher.SESSION), intent.extras?.keySet())
        assertNull(BrowserLinkLauncher.intent(app, Uri.parse("intent://bad")))
    }

    @Test fun unavailableCustomTabFallsBackToRegularBrowserIntent() {
        val launches = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                launches += Intent(intent)
                if (launches.size == 1) throw ActivityNotFoundException()
            }
        }
        assertTrue(BrowserLinkLauncher.open(context, clicked))
        assertEquals(2, launches.size)
        assertTrue(launches[0].hasExtra(BrowserLinkLauncher.SESSION))
        assertFalse(launches[1].hasExtra(BrowserLinkLauncher.SESSION))
        assertEquals(clicked, launches[1].data)
        assertEquals(launches[0].`package`, launches[1].`package`)
    }

    @Test fun onlyExplicitMainFrameLinkTapsLeaveEmbeddedPane() {
        val launches = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true })
        session.warm()
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        assertTrue(client.shouldOverrideUrlLoading(web, request()))
        assertTrue(launches.isEmpty())
        session.submit("selected text")
        assertFalse(client.shouldOverrideUrlLoading(web, request(gesture = false)))
        assertFalse(client.shouldOverrideUrlLoading(web, request(redirect = true)))
        assertFalse(client.shouldOverrideUrlLoading(web, request(mainFrame = false)))
        assertFalse(client.shouldOverrideUrlLoading(web, request(method = "POST")))
        assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = clicked)))
        assertNotNull(client.shouldInterceptRequest(web, request(gesture = false, uri = clicked)))
        assertTrue(launches.isEmpty())
        assertTrue(client.shouldOverrideUrlLoading(web, request()))
        assertEquals(1, launches.size)
        assertEquals(clicked, launches.single().data)
        assertTrue(launches.single().hasExtra(BrowserLinkLauncher.SESSION))
        assertEquals(TextSearchPolicy.googleUrl("selected text"), session.target)
        session.close()
    }

    @Test fun searchEngineNavigationsStayInEmbeddedWebViewWithoutLaunchingCustomTab() {
        val launches = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true })
        session.submit("initial query")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        val embeddedRequests = listOf(
            "https://www.google.com/search?q=modified+query",
            "https://www.google.com/search?q=modified&udm=2",
            "https://consent.google.com/m",
            "https://sorry.google.com/sorry/index",
        )
        for (url in embeddedRequests) {
            val req = request(gesture = true, redirect = false, mainFrame = true, method = "GET", uri = Uri.parse(url))
            assertFalse(url, client.shouldOverrideUrlLoading(web, req))
            assertNull(url, client.shouldInterceptRequest(web, req))
        }
        assertTrue(launches.isEmpty())
        assertEquals(TextSearchPolicy.googleUrl("initial query"), session.target)
        session.close()
    }

    @Test fun userClickedNonSearchAndGoogleOutboundLinksOpenCustomTabWithResolvedTarget() {
        val cases = listOf(
            "https://example.org/article" to "https://example.org/article",
            "https://maps.google.com/maps?q=cafe" to "https://maps.google.com/maps?q=cafe",
            "https://www.google.com/url?q=https%3A%2F%2Fexample.org%2Farticle&sa=U" to "https://example.org/article",
            "https://www.google.com/url?q=&url=https%3A%2F%2Fexample.org%2Fsearch%3Fq%3Da%2Bb" to "https://example.org/search?q=a+b",
            "https://www.google.com/aclk?sa=L&adurl=https%3A%2F%2Fshop.example.org%2Fitem" to "https://shop.example.org/item",
            "https://www.google.com/amp/s/example.org/article" to "https://www.google.com/amp/s/example.org/article",
            "https://www.google.com/maps/place/Cafe" to "https://www.google.com/maps/place/Cafe",
        )
        for ((clickedUrl, expectedTarget) in cases) {
            val launches = mutableListOf<Intent>()
            val context = object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) { launches += intent }
            }
            val session = TextSearchSession(context, cookies = immediateCookies(), online = { true })
            session.submit("initial query")
            val web = requireNotNull(session.webView)
            val client = shadowOf(web).webViewClient
            val req = request(gesture = true, redirect = false, mainFrame = true, method = "GET", uri = Uri.parse(clickedUrl))
            assertTrue(clickedUrl, client.shouldOverrideUrlLoading(web, req))
            assertEquals(clickedUrl, 1, launches.size)
            assertEquals(clickedUrl, Uri.parse(expectedTarget), launches.single().data)
            assertTrue(clickedUrl, launches.single().hasExtra(BrowserLinkLauncher.SESSION))
            session.close()
        }
    }

    @Test fun nonGestureRedirectPostAndUnsafeOutboundLinksAreBlockedWithoutLaunching() {
        val launches = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true })
        session.submit("initial query")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        val outboundWrapper = Uri.parse("https://www.google.com/url?q=https%3A%2F%2Fexample.org%2Farticle")
        val blockedRequests = listOf(
            request(gesture = false, uri = clicked),
            request(redirect = true, uri = clicked),
            request(method = "POST", uri = clicked),
            request(gesture = false, uri = outboundWrapper),
            request(redirect = true, uri = outboundWrapper),
            request(method = "POST", uri = outboundWrapper),
        )
        for (req in blockedRequests) {
            assertTrue(client.shouldOverrideUrlLoading(web, req))
            assertNotNull(client.shouldInterceptRequest(web, req))
        }
        for (badUrl in listOf("https://www.google.com/url?q=javascript:alert(1)", "intent://bad")) {
            val badReq = request(gesture = true, redirect = false, mainFrame = true, method = "GET", uri = Uri.parse(badUrl))
            assertTrue(badUrl, client.shouldOverrideUrlLoading(web, badReq))
            assertNotNull(badUrl, client.shouldInterceptRequest(web, badReq))
        }
        assertTrue(launches.isEmpty())
        session.close()
    }

    @Test fun clickedOpaqueGoogleRedirectOpensOnlyItsResolvedDestinationOnce() {
        val destination = Uri.parse("https://pypi.org/project/snipsearch/")
        val redirectors = listOf(
            "https://www.google.com/goto?url=CAESXwHEIkXXCi7iJwrFLgwgU7J0GPZwoBOmDCvpTL221chovx6r",
            "https://www.google.com/url?sa=t&source=web&rct=j&url=CAESXwHEIkXXWYP_cD2wNPU364VwLW3nzv3g",
        )
        for (url in redirectors) for (serverRedirect in listOf(true, false)) {
            val launches = mutableListOf<Intent>()
            val context = object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) { launches += intent }
            }
            val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { 1_000L })
            session.submit("SnipSearch")
            val web = requireNotNull(session.webView)
            val client = shadowOf(web).webViewClient
            val click = request(uri = Uri.parse(url))
            assertFalse(url, client.shouldOverrideUrlLoading(web, click))
            assertNull(url, client.shouldInterceptRequest(web, click))
            assertTrue(launches.isEmpty())
            // Google resolves the token with a server redirect or a script navigation, neither with a gesture.
            val resolved = request(gesture = false, redirect = serverRedirect, uri = destination)
            assertTrue(url, client.shouldOverrideUrlLoading(web, resolved))
            assertEquals(url, destination, launches.single().data)
            assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, redirect = true, uri = clicked)))
            assertEquals(url, 1, launches.size)
            session.close()
        }
    }

    @Test fun opaqueGoogleRedirectNeedsAFreshUserClick() {
        val launches = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        var now = 1_000L
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { now })
        session.submit("SnipSearch")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        val goto = Uri.parse("https://www.google.com/goto?url=CAESXwHEIkXXCi7iJwrFLgwgU7J0GPZwoBOmDCvpTL221chovx6r")
        val resolved = request(gesture = false, redirect = true, uri = clicked)
        for (unclicked in listOf(request(gesture = false, uri = goto), request(redirect = true, uri = goto), request(method = "POST", uri = goto))) {
            assertTrue(client.shouldOverrideUrlLoading(web, unclicked))
            assertNotNull(client.shouldInterceptRequest(web, unclicked))
        }
        assertTrue(client.shouldOverrideUrlLoading(web, resolved))
        assertFalse(client.shouldOverrideUrlLoading(web, request(uri = goto)))
        now += 10_001L
        assertTrue(client.shouldOverrideUrlLoading(web, resolved))
        assertFalse(client.shouldOverrideUrlLoading(web, request(uri = goto)))
        assertFalse(client.shouldOverrideUrlLoading(web, request(uri = Uri.parse("https://www.google.com/search?q=next"))))
        assertTrue(client.shouldOverrideUrlLoading(web, resolved))
        assertTrue(launches.isEmpty())
        session.close()
    }

    @Test fun strictCookieBarrierFromAnotherSurfaceDropsAPendingOpaqueRedirectArm() {
        val launches = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        val cookies = com.snipsearch.search.CookieSessionManager(object : com.snipsearch.search.CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) = done()
            override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
            override fun clearStorage() = Unit
        }, { true }, { 60_000L }, { 1_000L }, {}, { 1_500L })
        val session = TextSearchSession(context, cookies = cookies, online = { true }, clock = { 1_000L })
        session.submit("SnipSearch")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        val goto = Uri.parse("https://www.google.com/goto?url=CAESXwHEIkXXCi7iJwrFLgwgU7J0GPZwoBOmDCvpTL221chovx6r")
        assertFalse(client.shouldOverrideUrlLoading(web, request(uri = goto)))
        // Another surface hiding in strict mode wipes cookies and then resumes this live view.
        cookies.onHide()
        assertFalse(web.settings.blockNetworkLoads)
        assertFalse(shadowOf(web).wasDestroyCalled())
        assertNotNull(client.shouldInterceptRequest(web, request(gesture = false, uri = goto)))
        assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, redirect = true, uri = clicked)))
        assertTrue(launches.isEmpty())
        session.close()
    }

    @Test fun managerRevocationClosesTextGatesBeforeTheOwnerCallbackRuns() {
        val cookies = immediateCookies()
        var intercepted: android.webkit.WebResourceResponse? = null
        var overridden: Boolean? = null
        lateinit var observe: () -> Unit
        // Registered first, so its revocation callback runs while the text view is only suspended.
        cookies.register({}, {}, onRevoke = { observe() })
        val session = TextSearchSession(app, cookies = cookies, online = { true })
        session.submit("SnipSearch")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        val next = Uri.parse("https://www.google.com/search?q=next")
        assertNull(client.shouldInterceptRequest(web, request(uri = next)))
        observe = {
            intercepted = client.shouldInterceptRequest(web, request(uri = next))
            overridden = client.shouldOverrideUrlLoading(web, request(uri = next))
        }
        cookies.clearSession()
        assertNotNull(intercepted)
        assertEquals(true, overridden)
        session.close()
    }

    @Test fun aNewSearchOrCloseDropsAPendingOpaqueRedirectArm() {
        val launches = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        val goto = Uri.parse("https://www.google.com/goto?url=CAESXwHEIkXXCi7iJwrFLgwgU7J0GPZwoBOmDCvpTL221chovx6r")
        val resolved = request(gesture = false, redirect = true, uri = clicked)
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { 1_000L })
        session.submit("SnipSearch")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        assertFalse(client.shouldOverrideUrlLoading(web, request(uri = goto)))
        session.submit("another explicit search") // Same view, new query: the click no longer applies.
        assertTrue(client.shouldOverrideUrlLoading(web, resolved))
        assertNotNull(client.shouldInterceptRequest(web, request(gesture = false, uri = goto)))
        assertFalse(client.shouldOverrideUrlLoading(web, request(uri = goto)))
        session.close()
        session.submit("after close")
        val next = requireNotNull(session.webView)
        val nextClient = shadowOf(next).webViewClient
        assertTrue(nextClient.shouldOverrideUrlLoading(next, resolved))
        assertTrue(launches.isEmpty())
        session.close()
    }

    private fun <T> withTextProvider(provider: com.snipsearch.search.SearchProviderConfig.TextOnlyProvider, block: () -> T): T {
        val store = com.snipsearch.storage.ProviderSelectionStore(app)
        store.textProvider = provider
        return try { block() } finally { store.textProvider = com.snipsearch.search.BuiltInProviders.GOOGLE }
    }

    @Test fun clickedBraveGoLinkOpensOnlyTheDestinationItsScriptResolvesOnce() = withTextProvider(com.snipsearch.search.BuiltInProviders.BRAVE) {
        // Observed on device: a tapped Brave result becomes /go/v1/<token>; that page navigates by script.
        val launches = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { 1_000L })
        session.submit("SnipSearch")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        val go = Uri.parse("https://search.brave.com/go/v1/AfTsUFG1nU0taxCklAFWgPZwqDvPROnFROF9YeJwAGJ2Jm4dsDD1Du")
        assertFalse(client.shouldOverrideUrlLoading(web, request(uri = go)))
        assertNull(client.shouldInterceptRequest(web, request(uri = go)))
        assertTrue(launches.isEmpty())
        val destination = Uri.parse("https://en.wikipedia.org/wiki/Example.com")
        assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = destination)))
        assertEquals(destination, launches.single().data)
        // One-shot: a second script navigation does not open anything.
        assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = Uri.parse("https://example.com/other"))))
        assertEquals(1, launches.size)
        // Brave's own result pages stay embedded; a direct clicked result still opens as before.
        assertFalse(client.shouldOverrideUrlLoading(web, request(uri = Uri.parse("https://search.brave.com/search?q=next"))))
        assertTrue(client.shouldOverrideUrlLoading(web, request(uri = Uri.parse("https://example.com/direct"))))
        assertEquals("https://example.com/direct", launches.last().dataString)
        session.close()
    }

    @Test fun braveGoLinksNeedAFreshUserClickAndAreScopedToBrave() = withTextProvider(com.snipsearch.search.BuiltInProviders.BRAVE) {
        val launches = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        var now = 1_000L
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { now })
        session.submit("SnipSearch")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        val go = Uri.parse("https://search.brave.com/go/v1/AfTsUFG1nU0taxCklAFWgPZwqDvPROnFROF9YeJwAGJ2Jm4dsDD1Du")
        val resolved = request(gesture = false, uri = clicked)
        // Without a click, the hop never loads and nothing opens.
        for (unclicked in listOf(request(gesture = false, uri = go), request(redirect = true, uri = go), request(method = "POST", uri = go))) {
            assertTrue(client.shouldOverrideUrlLoading(web, unclicked))
            assertNotNull(client.shouldInterceptRequest(web, unclicked))
        }
        assertTrue(client.shouldOverrideUrlLoading(web, resolved))
        // The allowance expires after ten seconds.
        assertFalse(client.shouldOverrideUrlLoading(web, request(uri = go)))
        now += 10_001L
        assertNotNull(client.shouldInterceptRequest(web, request(gesture = false, uri = go)))
        assertTrue(client.shouldOverrideUrlLoading(web, resolved))
        // A /go/ path elsewhere is an ordinary link, not a Brave hop.
        assertTrue(client.shouldOverrideUrlLoading(web, request(uri = Uri.parse("https://evil.example/go/v1/x"))))
        assertEquals("https://evil.example/go/v1/x", launches.single().dataString)
        session.close()
    }

    private fun request(gesture: Boolean = true, redirect: Boolean = false, mainFrame: Boolean = true, method: String = "GET", uri: Uri? = null) = object : WebResourceRequest {
        override fun getUrl() = uri ?: if (!gesture || redirect || method == "POST") android.net.Uri.parse("https://www.google.com/search?q=next") else clicked
        override fun isForMainFrame() = mainFrame
        override fun isRedirect() = redirect
        override fun hasGesture() = gesture
        override fun getMethod() = method
        override fun getRequestHeaders() = emptyMap<String, String>()
    }
}
