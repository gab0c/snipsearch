package com.snipsearch.ui.overlay

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.webkit.WebView
import android.widget.FrameLayout
import com.snipsearch.search.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class VisualSearchSessionTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val syncExecutor = Executor { it.run() }

    private fun prefs(id: String = "google-lens") {
        context.getSharedPreferences("snipsearch_settings", Context.MODE_PRIVATE).edit().clear()
            .putString("default_visual_provider_id", id).commit()
    }

    private val crop get() = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)

    private fun drainMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun explicitSearchQueuesExactlyOneUploadEvenWithLegacyConfirmationEnabled() {
        prefs()
        context.getSharedPreferences("snipsearch_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("confirm_before_upload", true).commit()
        val jobs = mutableListOf<Runnable>()
        val session = VisualSearchSession(context, online = { true }, encodeExecutor = Executor { jobs += it })
        val image = crop
        assertTrue(jobs.isEmpty())
        session.begin(image)
        assertEquals(VisualSearchSession.Phase.PREPARING, session.phase)
        assertEquals(1, jobs.size)
        jobs.removeAt(0).run()
        drainMainLooper()
        assertEquals(VisualSearchSession.Phase.RESULTS, session.phase)
        assertTrue(jobs.isEmpty())
        session.close()
        assertFalse(image.isRecycled)
        image.recycle()
    }

    @Test fun strictCloseWipesOnceWithOrWithoutAWebView() {
        for (sync in listOf(true, false)) for (hasView in listOf(true, false)) {
            prefs()
            val callbacks = ArrayDeque<() -> Unit>()
            var removals = 0
            var storageClears = 0
            var last = 1_000L
            val cookies = CookieSessionManager(object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) {
                    removals++
                    if (sync) done() else callbacks.addLast(done)
                }
                override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
                override fun clearStorage() { storageClears++ }
            }, { true }, { 60_000L }, { last }, { last = it }, { 1_500L })
            val executor = if (hasView) syncExecutor else Executor { /* Simulate queued encoding. */ }
            val session = VisualSearchSession(context, cookies = cookies, online = { true }, encodeExecutor = executor)
            val image = crop
            val parent = FrameLayout(context)
            session.begin(image)
            while (callbacks.isNotEmpty()) callbacks.removeFirst()()
            session.attachTo(parent)
            val web = parent.getChildAt(0) as? WebView
            assertEquals(hasView, web != null)
            val removalsBeforeClose = removals
            val clearsBeforeClose = storageClears

            session.close()
            while (callbacks.isNotEmpty()) callbacks.removeFirst()()
            val scenario = "sync=$sync hasView=$hasView"
            assertEquals(scenario, removalsBeforeClose + 1, removals)
            assertEquals(scenario, clearsBeforeClose + 1, storageClears)
            web?.let {
                assertTrue(it.settings.blockNetworkLoads)
                assertTrue(shadowOf(it).wasClearCacheCalled())
                assertTrue(shadowOf(it).wasDestroyCalled())
            }
            image.recycle()
        }
    }

    @Test fun offlineNeverPreparesAndUnsupportedProviderFallsBackToLens() {
        prefs()
        val jobs = mutableListOf<Runnable>()
        val session = VisualSearchSession(
            context,
            online = { false },
            encodeExecutor = Executor { jobs += it },
        )
        val image = crop
        session.begin(image)
        assertEquals(VisualSearchSession.Phase.OFFLINE, session.phase)
        assertTrue(jobs.isEmpty())
        session.close()

        prefs("openai-vision")
        val unsupported = VisualSearchSession(
            context,
            online = { true },
            encodeExecutor = Executor { jobs += it },
        )
        unsupported.begin(image)
        assertEquals(VisualSearchSession.Phase.PREPARING, unsupported.phase)
        assertEquals(1, jobs.size)
        unsupported.close()
        image.recycle()
    }

    @Test fun offlineAfterPreparationPreventsUpload() {
        prefs()
        var online = true
        val pendingJobs = mutableListOf<Runnable>()
        var webCreations = 0
        val session = VisualSearchSession(
            context,
            online = { online },

            encodeExecutor = Executor { pendingJobs.add(it) },
            bridgeFactory = { callback ->
                WebViewFormUploadBridge(
                    context,
                    isNetworkAvailable = { online },
                    createWebView = { webCreations++; WebView(context) },
                    onStateChanged = callback,
                )
            },
        )
        val image = crop
        session.begin(image)
        assertEquals(1, pendingJobs.size)
        online = false
        pendingJobs.removeAt(0).run()
        drainMainLooper()
        assertEquals(VisualSearchSession.Phase.OFFLINE, session.phase)
        assertEquals(0, webCreations)
        session.close()
        image.recycle()
    }

    @Test fun canceledBackgroundEncoderAfterCloseScrubsAndCreatesNoWebView() {
        prefs()
        val pendingJobs = mutableListOf<Runnable>()
        var webCreations = 0
        val session = VisualSearchSession(
            context,
            online = { true },

            encodeExecutor = Executor { pendingJobs.add(it) },
            bridgeFactory = { callback ->
                WebViewFormUploadBridge(
                    context,
                    isNetworkAvailable = { true },
                    createWebView = { webCreations++; WebView(context) },
                    onStateChanged = callback,
                )
            },
        )
        val image = crop
        session.begin(image)
        assertEquals(1, pendingJobs.size)
        session.close()
        pendingJobs.removeAt(0).run()
        drainMainLooper()
        assertEquals(VisualSearchSession.Phase.CLOSED, session.phase)
        assertEquals(0, webCreations)
        assertFalse(image.isRecycled)
        image.recycle()
    }

    @Test fun imageUploadCarriesOnlyTheCropAndNoText() {
        prefs()
        lateinit var web: WebView
        val session = VisualSearchSession(
            context,
            online = { true },

            encodeExecutor = syncExecutor,
            bridgeFactory = { callback ->
                WebViewFormUploadBridge(
                    context,
                    isNetworkAvailable = { true },
                    createWebView = { WebView(context).also { web = it } },
                    onStateChanged = callback,
                )
            },
        )
        val image = crop
        session.begin(image)
        drainMainLooper()
        assertEquals(VisualSearchSession.Phase.RESULTS, session.phase)
        val initial = requireNotNull(shadowOf(web).lastLoadDataWithBaseURL).data
        // Lens accepts a text field ("q"), but no text is ever sent with the crop.
        assertFalse(initial.contains("name=\"q\""))
        assertTrue(initial.contains("https://consent.google.com"))
        assertFalse(initial.contains("https://accounts.google.com"))
        assertFalse(initial.contains("*.google.com"))

        val container = FrameLayout(context)
        session.attachTo(container)
        assertEquals(1, container.childCount)
        assertEquals(VisualSearchSession.Phase.RESULTS, session.phase)

        session.close()
        assertTrue(shadowOf(web).wasDestroyCalled())
        assertTrue(web.settings.blockNetworkLoads)
        assertFalse(image.isRecycled)
        image.recycle()
    }

    @Test fun lateFailureRetryUploadsTheCropAgainAndClearAllowsRetry() {
        for (reason in listOf(UploadFailureReason.LOAD_ERROR, UploadFailureReason.OFFLINE)) {
            prefs()
            var last = 100_000L
            val cookies = CookieSessionManager(object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) = done()
                override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
                override fun clearStorage() {}
            }, { false }, { 60_000L }, { last }, { last = it }, { 100_000L })
            lateinit var deliver: (UploadBridgeState) -> Unit
            lateinit var web: WebView
            val session = VisualSearchSession(context, cookies = cookies, online = { true },
                encodeExecutor = syncExecutor, bridgeFactory = { callback ->
                    deliver = callback
                    WebViewFormUploadBridge(context, isNetworkAvailable = { true },
                        cookieSessionManager = { cookies }, createWebView = { WebView(context).also { web = it } },
                        onStateChanged = callback)
                })
            val image = crop
            session.begin(image)
            assertEquals(VisualSearchSession.Phase.RESULTS, session.phase)
            val firstLoad = shadowOf(web).lastLoadDataWithBaseURL
            deliver(UploadBridgeState.Failed(reason)) // Failure occurs after submit accepted the payload.
            session.retry()
            assertEquals(VisualSearchSession.Phase.RESULTS, session.phase)
            assertNotSame(firstLoad, shadowOf(web).lastLoadDataWithBaseURL)
            session.clearSession()
            deliver(UploadBridgeState.Failed(UploadFailureReason.LOAD_ERROR))
            assertEquals(VisualSearchSession.Phase.CLEARED, session.phase)
            assertFalse(session.isBridgeSubmitting)
            session.retry()
            assertEquals(VisualSearchSession.Phase.RESULTS, session.phase)
            session.close()
            image.recycle()
        }
    }

    @Test fun corruptPrefTypesFallBackSafely() {
        context.getSharedPreferences("snipsearch_settings", Context.MODE_PRIVATE).edit().clear()
            .putInt("default_visual_provider_id", 42)
            .commit()
        val session = VisualSearchSession(context, online = { true }, encodeExecutor = syncExecutor)
        val image = crop
        session.begin(image)
        assertEquals(VisualSearchSession.Phase.RESULTS, session.phase)
        session.close()
        image.recycle()
    }

    @Test fun yandexAndBingReachResults() {
        val image = crop
        for (id in listOf("yandex-images", "bing-visual")) {
            prefs(id = id)
            val session = VisualSearchSession(context, online = { true }, encodeExecutor = syncExecutor)
            session.begin(image)
            assertEquals(VisualSearchSession.Phase.RESULTS, session.phase)
            session.close()
        }
        image.recycle()
    }

    @Test fun googleRedirectWrapperDetection() {
        for (url in listOf(
            "https://www.google.com/url?q=https://example.com",
            "https://lens.google.com/aclk?sa=l",
            "https://www.google.com/amp/s/example.com",
            "https://www.google.com/maps/place/foo",
            "https://www.google.com/goto?url=CAESXwHEIkXXCi7iJwrFLgwg",
        )) assertNotNull(url, TextSearchPolicy.visualGoogleWrapper(Uri.parse(url)))
        for (url in listOf(
            "https://www.google.com/gotox?url=CAESXwHEIkXXCi7iJwrFLgwg",
            "https://lens.google.com/search?p=123",
            "https://user@www.google.com/url?q=https://example.com",
            "https://www.google.com:8443/url?q=https://example.com",
        )) assertNull(url, TextSearchPolicy.visualGoogleWrapper(Uri.parse(url)))
    }

    @Test fun queuedEncoderAfterCancelCreatesNoWebView() {
        prefs()
        val pendingJobs = mutableListOf<Runnable>()
        var webCreations = 0
        val session = VisualSearchSession(
            context,
            online = { true },

            encodeExecutor = Executor { pendingJobs.add(it) },
            bridgeFactory = { callback ->
                WebViewFormUploadBridge(
                    context,
                    isNetworkAvailable = { true },
                    createWebView = { webCreations++; WebView(context) },
                    onStateChanged = callback,
                )
            },
        )
        val image = crop
        session.begin(image)
        assertEquals(1, pendingJobs.size)
        session.cancel()
        pendingJobs.removeAt(0).run()
        drainMainLooper()
        assertEquals(VisualSearchSession.Phase.IDLE, session.phase)
        assertEquals(0, webCreations)
        assertFalse(image.isRecycled)
        session.close()
        image.recycle()
    }

    @Test fun syncBridgeFailedNotClobbered() {
        prefs()
        val session = VisualSearchSession(
            context,
            online = { true },

            encodeExecutor = syncExecutor,
            bridgeFactory = { callback ->
                WebViewFormUploadBridge(
                    context,
                    isNetworkAvailable = { true },
                    createWebView = {
                        object : WebView(context) {
                            override fun loadDataWithBaseURL(baseUrl: String?, data: String, mimeType: String?, encoding: String?, historyUrl: String?) {
                                super.loadDataWithBaseURL(baseUrl, data, mimeType, encoding, historyUrl)
                                callback(UploadBridgeState.Failed(UploadFailureReason.LOAD_ERROR))
                            }
                        }
                    },
                    onStateChanged = callback,
                )
            },
        )
        val image = crop
        session.begin(image)
        drainMainLooper()
        assertEquals(VisualSearchSession.Phase.ERROR, session.phase)
        session.close()
        image.recycle()
    }

    @Test fun encoderRejectCleansUpAndSetsError() {
        prefs()
        var capturedBitmap: Bitmap? = null
        val session = VisualSearchSession(
            context,
            online = { true },

            encodeExecutor = syncExecutor,
            backgroundEncoder = UploadImageEncoder { bitmap, _, _, _ ->
                capturedBitmap = bitmap
                throw IllegalStateException("encode failed")
            },
        )
        val image = crop
        session.begin(image)
        drainMainLooper()
        assertEquals(VisualSearchSession.Phase.ERROR, session.phase)
        assertTrue(requireNotNull(capturedBitmap).isRecycled)
        assertFalse(image.isRecycled)
        session.close()
        image.recycle()
    }
    @Test fun globalClearCancelsQueuedEncodingBeforeAnyWebViewExists() {
        prefs()
        val jobs = mutableListOf<Runnable>()
        var last = 1000L
        val cookies = com.snipsearch.search.CookieSessionManager(object : com.snipsearch.search.CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) = done()
            override fun clearStorage() {}
            override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
        }, { false }, { 60000L }, { last }, { last = it }, { 1500L })
        var webCreations = 0
        val session = VisualSearchSession(context, cookies = cookies, online = { true }, encodeExecutor = Executor { jobs += it },
            bridgeFactory = { callback -> WebViewFormUploadBridge(context, isNetworkAvailable = { true }, cookieSessionManager = { cookies },
                createWebView = { webCreations++; WebView(context) }, onStateChanged = callback) })
        val image = crop
        session.begin(image)
        assertEquals(1, jobs.size)
        cookies.clearSession()
        jobs.removeAt(0).run()
        drainMainLooper()
        assertEquals(VisualSearchSession.Phase.CLEARED, session.phase)
        assertEquals(0, webCreations)
        assertFalse(image.isRecycled)
        session.close()
        image.recycle()
    }

    private inner class PendingCookies {
        var strict = false
        var seedAccepted = true
        var last = 0L
        val removals = ArrayDeque<() -> Unit>()
        val manager = CookieSessionManager(object : CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) { removals.addLast(done) }
            override fun seed(origin: String, done: (Boolean) -> Unit) = done(seedAccepted)
            override fun clearStorage() {}
        }, { strict }, { 60_000L }, { last }, { last = it }, { 100_000L })
        val bytes = ByteArray(32) { 42 }
        val session = VisualSearchSession(context, cookies = manager, online = { true },
            encodeExecutor = syncExecutor, backgroundEncoder = UploadImageEncoder { _, _, _, _ ->
                UploadEncodedImage(bytes, UploadImageFormat.WEBP_LOSSY, 20, 20)
            })
        fun finish() { while (removals.isNotEmpty()) removals.removeFirst()() }
        fun web(): WebView {
            val host = FrameLayout(context)
            session.attachTo(host)
            return host.getChildAt(0) as WebView
        }
    }

    @Test fun realCookieBarrierKeepsResultsSubmittingUntilBootstrapLoads() {
        prefs()
        val h = PendingCookies()
        val image = crop
        h.session.begin(image)
        assertEquals(VisualSearchSession.Phase.RESULTS, h.session.phase)
        assertTrue(h.session.isBridgeSubmitting)
        val web = h.web()
        assertNull(shadowOf(web).lastLoadDataWithBaseURL)
        val callback = h.removals.removeFirst()
        callback()
        val loaded = requireNotNull(shadowOf(web).lastLoadDataWithBaseURL)
        callback() // Duplicate completion must not dispatch a second bootstrap.
        assertSame(loaded, shadowOf(web).lastLoadDataWithBaseURL)
        assertEquals(VisualSearchSession.Phase.RESULTS, h.session.phase)
        // Progress stays active until endpoint POST interception, not merely cookie completion.
        assertTrue(h.session.isBridgeSubmitting)
        h.session.close()
        assertTrue(h.bytes.all { it == 0.toByte() })
        image.recycle()
    }

    @Test fun globalClearDuringRealCookieBarrierScrubsAndNeverLoads() {
        prefs()
        val h = PendingCookies()
        val image = crop
        h.session.begin(image)
        val web = h.web()
        h.session.clearSession()
        assertEquals(VisualSearchSession.Phase.CLEARED, h.session.phase)
        assertTrue(h.bytes.all { it == 0.toByte() })
        h.finish()
        assertNull(shadowOf(web).lastLoadDataWithBaseURL)
        assertFalse(h.session.isBridgeSubmitting)
        h.session.close()
        image.recycle()
    }

    @Test fun cancelDuringRealCookieBarrierScrubsAndNeverLoads() {
        prefs()
        val h = PendingCookies()
        val image = crop
        h.session.begin(image)
        val web = h.web()
        h.session.cancel()
        assertEquals(VisualSearchSession.Phase.IDLE, h.session.phase)
        assertTrue(h.bytes.all { it == 0.toByte() })
        h.finish()
        assertNull(shadowOf(web).lastLoadDataWithBaseURL)
        h.session.close()
        image.recycle()
    }

    @Test fun deniedRealCookieSeedIsRecoverableError() {
        prefs()
        val h = PendingCookies().apply { seedAccepted = false }
        val image = crop
        h.session.begin(image)
        val web = h.web()
        h.finish()
        assertEquals(VisualSearchSession.Phase.ERROR, h.session.phase)
        assertFalse(h.session.isBridgeSubmitting)
        assertTrue(h.bytes.all { it == 0.toByte() })
        assertNull(shadowOf(web).lastLoadDataWithBaseURL)
        h.session.close()
        image.recycle()
    }

    @Test fun policyChangeDuringSubmitDoesNotCrashWhenRevocationConsumesStagedImage() {
        prefs()
        var strict = false
        var last = 100_000L
        val cookies = CookieSessionManager(object : CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) = done()
            override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
            override fun clearStorage() {}
        }, { strict }, { 60_000L }, { last }, { last = it }, { 100_000L })
        val bytes = ByteArray(32) { 42 }
        val jobs = mutableListOf<Runnable>()
        val session = VisualSearchSession(context, cookies = cookies, online = { true },
            encodeExecutor = Executor { jobs += it }, backgroundEncoder = UploadImageEncoder { _, _, _, _ ->
                strict = true // Refresh in submit now revokes preparation and consumes staged bytes inline.
                UploadEncodedImage(bytes, UploadImageFormat.WEBP_LOSSY, 20, 20)
            })
        val image = crop
        session.begin(image)
        jobs.single().run()
        drainMainLooper()
        // A stale encode failure cannot replace the policy-revocation state.
        assertEquals(VisualSearchSession.Phase.CLEARED, session.phase)
        assertTrue(bytes.all { it == 0.toByte() })
        assertFalse(session.isBridgeSubmitting)
        session.close()
        image.recycle()
    }

    @Test fun encodeOutOfMemoryEndsPreparationAndScrubsOwnedCopy() {
        prefs()
        var owned: Bitmap? = null
        val session = VisualSearchSession(context, online = { true }, encodeExecutor = syncExecutor,
            backgroundEncoder = UploadImageEncoder { bitmap, _, _, _ ->
                owned = bitmap
                throw OutOfMemoryError("synthetic encoder exhaustion")
            })
        val image = crop
        try {
            session.begin(image)
            drainMainLooper()
            assertEquals(VisualSearchSession.Phase.ERROR, session.phase)
            assertFalse(session.isBridgeSubmitting)
            assertTrue(requireNotNull(owned).isRecycled)
            assertFalse(image.isRecycled)
        } finally { session.close(); image.recycle() }
    }

    @Test fun explicitGoogleWrapperLaunchesDismissOnlyAfterSuccessfulBrowserHandoff() {
        val cases = listOf(
            "https://lens.google.com/url?q=https://example.com" to "https://example.com",
            "https://lens.google.com/search/../URL?q=https://example.com" to "https://example.com",
            "https://www.google.com/url?q=https://lens.google.com/search" to "https://lens.google.com/search",
            "https://google.com/url?q=https://example.com" to "https://example.com",
            "https://google.com/search?q=example" to "https://google.com/search?q=example",
            "https://www.google.com/aclk?adurl=https://example.net" to "https://example.net",
            "https://www.google.com/amp/s/example.com" to "https://www.google.com/amp/s/example.com",
            "https://www.google.com/maps/place/synthetic" to "https://www.google.com/maps/place/synthetic",
            "https://lens.google.com/amp/s/example.com" to "https://lens.google.com/amp/s/example.com",
            "https://lens.google.com/maps/place/synthetic" to "https://lens.google.com/maps/place/synthetic",
            // Opaque result tokens resolve only at Google, so the clicked wrapper goes to the browser.
            "https://www.google.com/goto?url=CAESXwHEIkXXCi7iJwrFLgwgU7J0GPZwoBOmDCvpTL221chovx6r" to
                "https://www.google.com/goto?url=CAESXwHEIkXXCi7iJwrFLgwgU7J0GPZwoBOmDCvpTL221chovx6r",
            "https://www.google.com/url?sa=t&url=CAESXwHEIkXXWYP_cD2wNPU364VwLW3nzv3g" to
                "https://www.google.com/url?sa=t&url=CAESXwHEIkXXWYP_cD2wNPU364VwLW3nzv3g",
        )
        for ((wrapper, destination) in cases) {
            prefs()
            var dismissals = 0
            val session = VisualSearchSession(context, online = { true }, encodeExecutor = syncExecutor,
                onDismiss = { dismissals++ })
            val image = crop
            try {
                session.begin(image)
                drainMainLooper()
                assertEquals(VisualSearchSession.Phase.RESULTS, session.phase)
                val host = FrameLayout(context)
                session.attachTo(host)
                val web = host.getChildAt(0) as WebView
                val client = shadowOf(web).webViewClient
                assertNull(client.shouldInterceptRequest(web, navigationRequest("https://lens.google.com/v3/upload", "POST")))
                assertTrue(client.shouldOverrideUrlLoading(web, navigationRequest(wrapper)))
                assertNull(shadowOf(context).nextStartedActivity)
                assertEquals(0, dismissals)
                drainMainLooper()
                val intent = shadowOf(context).nextStartedActivity
                assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
                assertEquals(destination, intent.dataString)
                assertEquals(1, dismissals)
                assertFalse(session.handleAllowedNavigation(Uri.parse("https://lens.google.com/search?q=local")))
                assertEquals(1, dismissals)
                assertNull(shadowOf(context).nextStartedActivity)
            } finally { session.close(); image.recycle() }
        }
    }

    @Test fun unsafeWrapperClicksAreConsumedWithoutLoadingInTheSheetOrLaunching() {
        prefs()
        var dismissals = 0
        val session = VisualSearchSession(context, online = { true }, encodeExecutor = syncExecutor,
            onDismiss = { dismissals++ })
        val image = crop
        try {
            session.begin(image)
            drainMainLooper()
            assertEquals(VisualSearchSession.Phase.RESULTS, session.phase)
            val host = FrameLayout(context)
            session.attachTo(host)
            val web = host.getChildAt(0) as WebView
            val client = shadowOf(web).webViewClient
            assertNull(client.shouldInterceptRequest(web, navigationRequest("https://lens.google.com/v3/upload", "POST")))
            for (wrapper in listOf(
                "https://www.google.com/url?q=javascript:alert(1)",
                "https://www.google.com/url",
                "https://lens.google.com/url?q=content://com.example/private",
                "https://www.google.com//URL?q=javascript:alert(1)",
                "https://lens.google.com/url?q=" + Uri.encode("https://lens.google.com/url?q=javascript:alert(1)"),
                "https://google.com/url?q=javascript:alert(1)",
                "https://lens.google.com/url?q=" + Uri.encode("https://reader@example.test/result"),
                "https://reader@lens.google.com/url?q=https://example.test/result",
                "http://reader@example.test/result",
                "https://reader@example.test/result",
            )) {
                // true = the navigation is overridden, so the wrapper never loads in the sheet.
                assertTrue(wrapper, client.shouldOverrideUrlLoading(web, navigationRequest(wrapper)))
                drainMainLooper()
                assertNull(wrapper, shadowOf(context).nextStartedActivity)
            }
            assertEquals(0, dismissals)
            assertEquals(VisualSearchSession.Phase.RESULTS, session.phase)
        } finally { session.close(); image.recycle() }
    }

    @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
    @Test fun browserLaunchAndSynchronousHostTeardownWaitForNavigationCallbackReturn() {
        for (target in listOf("https://lens.google.com/url?q=https://example.com", "https://example.net/synthetic")) {
            prefs()
            val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
            var insideCallback = false
            var launches = 0
            var dismissals = 0
            lateinit var session: VisualSearchSession
            val launchContext = com.snipsearch.assistant.SessionActivityContext(activity) {
                assertFalse("Browser launch must leave WebView callback first", insideCallback)
                launches++
                session.close() // A synchronous host may destroy the WebView immediately.
            }
            session = VisualSearchSession(launchContext, online = { true }, encodeExecutor = syncExecutor,
                onDismiss = {
                    assertFalse(insideCallback)
                    dismissals++
                })
            val image = crop
            try {
                session.begin(image)
                drainMainLooper()
                val parent = FrameLayout(activity)
                session.attachTo(parent)
                val web = parent.getChildAt(0) as WebView
                val client = shadowOf(web).webViewClient
                assertNull(client.shouldInterceptRequest(web, navigationRequest("https://lens.google.com/v3/upload", "POST")))
                insideCallback = true
                assertTrue(client.shouldOverrideUrlLoading(web, navigationRequest(target)))
                insideCallback = false
                assertEquals(0, launches)
                assertEquals(0, dismissals)
                assertFalse(shadowOf(web).wasDestroyCalled())
                drainMainLooper()
                assertEquals(1, launches)
                assertEquals(1, dismissals)
                assertTrue(shadowOf(web).wasDestroyCalled())
                assertEquals(VisualSearchSession.Phase.CLOSED, session.phase)
                assertNotNull(shadowOf(activity).nextStartedActivity)
            } finally { session.close(); image.recycle(); activity.finish() }
        }
    }

    @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
    @Test fun cancelClearAndCloseInvalidatePostedBrowserHandoffs() {
        val stops: List<(VisualSearchSession) -> Unit> = listOf({ it.cancel() }, { it.clearSession() }, { it.close() })
        for (stop in stops) {
            prefs()
            var dismissals = 0
            val session = VisualSearchSession(context, online = { true }, encodeExecutor = syncExecutor,
                onDismiss = { dismissals++ })
            val image = crop
            try {
                session.begin(image)
                drainMainLooper()
                assertTrue(session.handleAllowedNavigation(Uri.parse("https://lens.google.com/url?q=https://example.com")))
                stop(session)
                drainMainLooper()
                assertNull(shadowOf(context).nextStartedActivity)
                assertEquals(0, dismissals)
            } finally { session.close(); image.recycle() }
        }
    }

    private fun navigationRequest(url: String, method: String = "GET") = object : android.webkit.WebResourceRequest {
        override fun getUrl() = Uri.parse(url)
        override fun getMethod() = method
        override fun isForMainFrame() = true
        override fun isRedirect() = false
        override fun hasGesture() = true
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

}
