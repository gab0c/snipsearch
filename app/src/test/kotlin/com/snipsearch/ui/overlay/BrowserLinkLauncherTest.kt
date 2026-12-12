package com.snipsearch.ui.overlay

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Looper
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

    private fun resolveBrowser(packageId: String, isExported: Boolean = true) {
        val probe = Intent(Intent.ACTION_VIEW, BrowserLinkLauncher.browserProbe).addCategory(Intent.CATEGORY_BROWSABLE)
        val resolved = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = packageId; name = "$packageId.Main"; exported = isExported
                applicationInfo = ApplicationInfo().apply { packageName = packageId }
            }
        }
        shadowOf(app.packageManager).setResolveInfosForIntent(probe, listOf(resolved))
    }

    @Test fun browserArtworkUsesOnlyTheResolvedExternalBrowserAndNeverLaunchesIt() {
        assertNull(BrowserLinkLauncher.defaultBrowserIcon(app))
        val icon = ColorDrawable(0xff553399.toInt())
        val manager = shadowOf(app.packageManager)
        for (name in listOf("android", app.packageName, "example.browser")) {
            manager.setApplicationIcon(name, icon)
            resolveBrowser(name, isExported = name != "example.browser")
            assertNull(BrowserLinkLauncher.defaultBrowserIcon(app))
        }
        resolveBrowser("example.browser")
        assertSame(icon, BrowserLinkLauncher.defaultBrowserIcon(app))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun customTabTargetsDefaultBrowserWithNullSessionAndNoReferrerOrHeaders() {
        resolveBrowser("example.browser")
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

    @Test fun duckDuckGoBangRedirectOpensExternallyOnceAndClosesBlankSheet() = withTextProvider(com.snipsearch.search.BuiltInProviders.DUCKDUCKGO) {
        val google = Uri.parse("https://www.google.com/search?q=cats")
        val cases = listOf(
            Triple("cats !g", false, google),
            Triple("cats !g", true, google),
            Triple("cats !g", false, Uri.parse("https://duckduckgo.com/l/?uddg=${Uri.encode(google.toString())}")),
            Triple("\\cats", false, Uri.parse("https://en.wikipedia.org/wiki/Cat")),
            Triple("\\\\cats", false, Uri.parse("https://en.wikipedia.org/wiki/Cat")),
        )
        for ((query, serverRedirect, redirectUri) in cases) {
            val launches = mutableListOf<Intent>()
            val context = object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) { launches += intent }
            }
            var handoffs = 0
            val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { 1_000L }, onHandoff = { handoffs++ })
            session.submit(query)
            val web = requireNotNull(session.webView)
            val client = shadowOf(web).webViewClient
            // Intermediate same-origin hop before the bang resolves stays embedded without disarming.
            assertFalse(query, client.shouldOverrideUrlLoading(web, request(gesture = false, redirect = false, uri = Uri.parse("https://duckduckgo.com/?q=cats+%21g&t=h_"))))
            assertTrue(launches.isEmpty())
            assertTrue(query, client.shouldOverrideUrlLoading(web, request(gesture = false, redirect = serverRedirect, uri = redirectUri)))
            val expected = if (redirectUri.host == "duckduckgo.com") google else redirectUri
            assertEquals(query, 1, launches.size)
            assertEquals(query, expected, launches.single().data)
            assertTrue(query, launches.single().hasExtra(BrowserLinkLauncher.SESSION))
            // Sheet closes immediately so the user never sees DDG's blank redirect stub.
            assertFalse(query, session.isOpen)
            assertNull(query, session.target)
            assertTrue(query, web.settings.blockNetworkLoads)
            // One-shot: a second unsolicited redirect immediately after must not open anything.
            assertTrue(query, client.shouldOverrideUrlLoading(web, request(gesture = false, redirect = serverRedirect, uri = clicked)))
            assertEquals(query, 1, launches.size)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(query, shadowOf(web).wasDestroyCalled())
            assertNull(query, session.webView)
            // The handoff ends the overlay, as the sheet's own open-in-browser action does.
            assertEquals(query, 1, handoffs)
            session.close()
        }
    }

    @Test fun bangHandoffThatNoBrowserAcceptsKeepsTheSheetOpen() = withTextProvider(com.snipsearch.search.BuiltInProviders.DUCKDUCKGO) {
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { throw ActivityNotFoundException() }
        }
        var handoffs = 0
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { 1_000L }, onHandoff = { handoffs++ })
        session.submit("cats !g")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = Uri.parse("https://www.google.com/search?q=cats"))))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(session.isOpen)
        assertSame(web, session.webView)
        assertFalse(shadowOf(web).wasDestroyCalled())
        assertEquals(0, handoffs)
        session.close()
    }

    @Test fun clickedOpaqueRedirectSurvivesAHopThatCannotOpen() = withTextProvider(com.snipsearch.search.BuiltInProviders.BRAVE) {
        val launches = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { 1_000L })
        session.submit("SnipSearch")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        val go = Uri.parse("https://search.brave.com/go/v1/AfTsUFG1nU0taxCklAFWgPZwqDvPROnFROF9YeJwAGJ2Jm4dsDD1Du")
        assertFalse(client.shouldOverrideUrlLoading(web, request(gesture = true, uri = go)))
        assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = Uri.parse("intent://app#Intent;end"))))
        assertTrue(launches.isEmpty())
        assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = clicked)))
        assertEquals(clicked, launches.single().data)
        session.close()
    }

    @Test fun refusedOpaqueRedirectLaunchStillReturnsToResults() = withTextProvider(com.snipsearch.search.BuiltInProviders.BRAVE) {
        val go = Uri.parse("https://search.brave.com/go/v1/AfTsUFG1nU0taxCklAFWgPZwqDvPROnFROF9YeJwAGJ2Jm4dsDD1Du")
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { throw ActivityNotFoundException() }
        }
        var wentBack = false
        val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { 1_000L }, createWebView = {
            object : android.webkit.WebView(context) {
                override fun getUrl(): String = go.toString()
                override fun canGoBack(): Boolean = true
                override fun goBack() { wentBack = true }
            }
        })
        session.submit("SnipSearch")
        val web = requireNotNull(session.webView)
        val client = shadowOf(web).webViewClient
        assertFalse(client.shouldOverrideUrlLoading(web, request(gesture = true, uri = go)))
        assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = clicked)))
        assertTrue(wentBack)
        session.close()
    }

    @Test fun braveBangRedirectOpensExternallyOnceAndPreservesGoProtection() = withTextProvider(com.snipsearch.search.BuiltInProviders.BRAVE) {
        val google = Uri.parse("https://www.google.com/search?q=cats")
        val go = Uri.parse("https://search.brave.com/go/v1/AfTsUFG1nU0taxCklAFWgPZwqDvPROnFROF9YeJwAGJ2Jm4dsDD1Du")
        for (serverRedirect in listOf(true, false)) {
            val launches = mutableListOf<Intent>()
            val context = object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) { launches += intent }
            }
            val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { 1_000L })
            session.submit("cats !g")
            val web = requireNotNull(session.webView)
            val client = shadowOf(web).webViewClient
            // Arming a bang must never weaken Brave's /go/ opaque-redirect click gate.
            assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = go)))
            assertNotNull(client.shouldInterceptRequest(web, request(gesture = false, uri = go)))
            assertTrue(launches.isEmpty())
            assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, redirect = serverRedirect, uri = google)))
            assertEquals(1, launches.size)
            assertEquals(google, launches.single().data)
            assertFalse(session.isOpen)
            assertNull(session.target)
            // One-shot: a second unsolicited redirect is blocked.
            assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, redirect = true, uri = clicked)))
            assertEquals(1, launches.size)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(shadowOf(web).wasDestroyCalled())
            session.close()
        }
    }

    @Test fun nonBangQueriesAndUnsupportedProvidersStillBlockUnsolicitedForeignRedirects() {
        val foreign = Uri.parse("https://en.wikipedia.org/wiki/Cat")
        val cases = listOf(
            com.snipsearch.search.BuiltInProviders.DUCKDUCKGO to "cats",
            com.snipsearch.search.BuiltInProviders.BRAVE to "cats",
            com.snipsearch.search.BuiltInProviders.GOOGLE to "cats !g",
            com.snipsearch.search.BuiltInProviders.STARTPAGE to "cats !g",
        )
        for ((provider, query) in cases) withTextProvider(provider) {
            val launches = mutableListOf<Intent>()
            val context = object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) { launches += intent }
            }
            val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { 1_000L })
            session.submit(query)
            val web = requireNotNull(session.webView)
            val client = shadowOf(web).webViewClient
            assertTrue(provider.id, client.shouldOverrideUrlLoading(web, request(gesture = false, redirect = false, uri = foreign)))
            assertTrue(provider.id, client.shouldOverrideUrlLoading(web, request(gesture = false, redirect = true, uri = clicked)))
            assertTrue(provider.id, launches.isEmpty())
            assertTrue(provider.id, session.isOpen)
            session.close()
        }
    }

    @Test fun bangRedirectRejectsUnsafeTargetsNonGetAndExpiredOrSupersededArms() {
        val unsafeTargets = listOf(
            "javascript:alert(1)",
            "https://user@evil.example/",
            "https://user:pw@evil.example/",
            "intent://evil#Intent;end",
            "file:///sdcard/secret.png",
            "https://evil.example\\@google.com/",
        )
        val google = Uri.parse("https://www.google.com/search?q=cats")
        for (provider in listOf(com.snipsearch.search.BuiltInProviders.DUCKDUCKGO, com.snipsearch.search.BuiltInProviders.BRAVE)) {
            withTextProvider(provider) {
                for (unsafe in unsafeTargets) {
                    val launches = mutableListOf<Intent>()
                    val context = object : ContextWrapper(app) {
                        override fun startActivity(intent: Intent) { launches += intent }
                    }
                    val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { 1_000L })
                    session.submit("cats !g")
                    val web = requireNotNull(session.webView)
                    val client = shadowOf(web).webViewClient
                    assertTrue(unsafe, client.shouldOverrideUrlLoading(web, request(gesture = false, uri = Uri.parse(unsafe))))
                    assertTrue(unsafe, launches.isEmpty())
                    // An unsafe first hop ends the arm, so a later navigation cannot use it.
                    assertTrue(unsafe, client.shouldOverrideUrlLoading(web, request(gesture = false, uri = google)))
                    assertTrue(unsafe, launches.isEmpty())
                    session.close()
                }
                // Non-GET, expired, superseded, clicked-away, and strict-cookie-cleared arms never open externally.
                val launches = mutableListOf<Intent>()
                val context = object : ContextWrapper(app) {
                    override fun startActivity(intent: Intent) { launches += intent }
                }
                var now = 1_000L
                val cookies = com.snipsearch.search.CookieSessionManager(object : com.snipsearch.search.CookieSessionManager.Backend {
                    override fun remove(done: () -> Unit) = done()
                    override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
                    override fun clearStorage() = Unit
                }, { true }, { 60_000L }, { 1_000L }, {}, { 1_500L })
                val session = TextSearchSession(context, cookies = cookies, online = { true }, clock = { now })
                session.submit("cats !g")
                val web = requireNotNull(session.webView)
                val client = shadowOf(web).webViewClient
                assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, method = "POST", uri = google)))
                assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = google)))
                assertTrue(launches.isEmpty())

                session.submit("cats !g")
                now += 10_001L
                assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = google)))
                assertTrue(launches.isEmpty())

                session.submit("cats !g")
                session.submit("cats")
                assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = google)))
                assertTrue(launches.isEmpty())

                // If an unrecognized bang renders results and the user clicks a normal result, the sheet stays open and disarms.
                session.submit("cats !notabang")
                assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = true, uri = clicked)))
                assertEquals(1, launches.size)
                assertTrue(session.isOpen)
                assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = google)))
                assertEquals(1, launches.size)

                // A strict cookie barrier from another surface drops a pending bang arm.
                session.submit("cats !g")
                cookies.onHide()
                assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = google)))
                assertEquals(1, launches.size)
                session.close()
            }
        }
    }

    @Test fun inPageBangSubmissionOpensExternallyOnceAndKeepsResultsSheetOpen() {
        val google = Uri.parse("https://www.google.com/search?q=cats")
        val cases = listOf(
            com.snipsearch.search.BuiltInProviders.DUCKDUCKGO to "https://duckduckgo.com/?q=cats+!g",
            com.snipsearch.search.BuiltInProviders.BRAVE to "https://search.brave.com/search?q=cats+%21g",
        )
        for ((provider, bangUrl) in cases) withTextProvider(provider) {
            val launches = mutableListOf<Intent>()
            val context = object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) { launches += intent }
            }
            val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { 1_000L })
            session.submit("cats")
            val web = requireNotNull(session.webView)
            val client = shadowOf(web).webViewClient
            // User submits a bang query inside the provider's search box.
            assertFalse(provider.id, client.shouldOverrideUrlLoading(web, request(gesture = true, uri = Uri.parse(bangUrl))))
            assertTrue(provider.id, client.shouldOverrideUrlLoading(web, request(gesture = false, redirect = provider.id == "brave", uri = google)))
            assertEquals(provider.id, 1, launches.size)
            assertEquals(provider.id, google, launches.single().data)
            // Prior results page remains open (no blank sheet), and a second unsolicited redirect is blocked.
            assertTrue(provider.id, session.isOpen)
            assertTrue(provider.id, client.shouldOverrideUrlLoading(web, request(gesture = false, uri = clicked)))
            assertEquals(provider.id, 1, launches.size)
            session.close()
        }
        // When an in-page DDG bang commits a blank redirect stub on top of prior results, goBack() restores them.
        withTextProvider(com.snipsearch.search.BuiltInProviders.DUCKDUCKGO) {
            val launches = mutableListOf<Intent>()
            val context = object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) { launches += intent }
            }
            var wentBack = false
            val session = TextSearchSession(context, cookies = immediateCookies(), online = { true }, clock = { 1_000L }, createWebView = {
                object : android.webkit.WebView(context) {
                    override fun getUrl(): String = "https://duckduckgo.com/?q=cats+!g"
                    override fun canGoBack(): Boolean = true
                    override fun goBack() { wentBack = true }
                }
            })
            session.submit("cats")
            val web = requireNotNull(session.webView)
            val client = shadowOf(web).webViewClient
            assertFalse(client.shouldOverrideUrlLoading(web, request(gesture = true, uri = Uri.parse("https://duckduckgo.com/?q=cats+!g"))))
            assertTrue(client.shouldOverrideUrlLoading(web, request(gesture = false, uri = google)))
            assertEquals(google, launches.single().data)
            assertTrue(wentBack)
            assertTrue(session.isOpen)
            session.close()
        }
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
