package com.snipsearch.search

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.snipsearch.extraction.PixelRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class WebViewFormUploadBridgeTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val origin = "https://lens.google.com"
    private val endpoint = "https://lens.google.com/v3/upload"

    private fun immediateCookieManager(strict: () -> Boolean = { false }): CookieSessionManager {
        var lastUse = 1_000L
        return CookieSessionManager(
            backend = object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) = done()
                override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
                override fun clearStorage() {}
            },
            strict = strict,
            ttlMillis = { 30 * 60_000L },
            readLastUse = { lastUse },
            writeLastUse = { lastUse = it },
            now = { 1_500L },
        )
    }

    @Test
    fun warmHardensWebViewLoadsNothingAndBlocksRequestsUntilExplicitSubmit() {
        val bridge = WebViewFormUploadBridge(context, isNetworkAvailable = { true }, cookieSessionManager = { immediateCookieManager() })
        try {
            assertTrue(bridge.warm())
            assertEquals(UploadBridgeState.Idle, bridge.state)
            var captured: WebView? = null
            bridge.inspectWebView { captured = it }
            val web = requireNotNull(captured)
            assertNull(shadowOf(web).lastLoadedUrl)
            assertNull(shadowOf(web).lastLoadDataWithBaseURL)
            assertTrue(web.settings.blockNetworkLoads)
            assertFalse(web.settings.allowFileAccess)
            assertFalse(web.settings.allowContentAccess)
            assertFalse(web.settings.javaScriptCanOpenWindowsAutomatically)
            assertFalse(web.settings.supportMultipleWindows())
            assertTrue(web.settings.mediaPlaybackRequiresUserGesture)
            assertFalse(web.settings.domStorageEnabled)
            assertEquals(WebSettings.LOAD_NO_CACHE, web.settings.cacheMode)
            assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, web.settings.mixedContentMode)
            assertTrue(web.settings.javaScriptEnabled)

            val client = shadowOf(web).webViewClient
            assertEquals(403, client.shouldInterceptRequest(web, request(endpoint, method = "GET", mainFrame = true))?.statusCode)
            assertTrue(client.shouldOverrideUrlLoading(web, request(endpoint, method = "GET", mainFrame = true)))
        } finally {
            bridge.close()
        }
    }

    @Test
    fun submitDispatchesBootstrapAllowsSingleBlobAndExactPostThenEnforcesNavigationBoundary() {
        val externalLaunches = mutableListOf<Uri>()
        val states = mutableListOf<UploadBridgeState>()
        val bridge = WebViewFormUploadBridge(
            context = context,
            isNetworkAvailable = { true },
            onExternalNavigation = { uri -> externalLaunches += uri; true },
            onStateChanged = { states += it },
            cookieSessionManager = { immediateCookieManager() },
        )
        val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.GREEN)
        }
        val filesBefore = snapshotDir(context.filesDir)
        val cacheBefore = snapshotDir(context.cacheDir)

        try {
            val req = UploadFormRequest(
                originUrl = origin,
                uploadEndpointUrl = endpoint,
                fileFormFieldName = "encoded_image",
                extraFormFields = mapOf("hl" to "en"),
                multimodalQueryFieldName = "q",
                explicitMultimodalQuery = "red mug",
                allowedNavigationOrigins = setOf("https://www.google.com"),
            )
            val result = bridge.submit(req, bitmap, PixelRegion(2, 2, 14, 14))
            val dispatched = result as UploadSubmissionResult.Dispatched
            assertEquals(origin, dispatched.originUrl)
            assertEquals(endpoint, dispatched.endpointUrl)
            assertTrue(dispatched.encodedByteCount > 0)
            assertTrue(bridge.state is UploadBridgeState.BootstrapPending)
            assertTrue(bridge.hasActiveBlob())

            var capturedWeb: WebView? = null
            bridge.inspectWebView { capturedWeb = it }
            val web = requireNotNull(capturedWeb)
            assertFalse(web.settings.blockNetworkLoads)
            val loaded = requireNotNull(shadowOf(web).lastLoadDataWithBaseURL)
            assertEquals("https://lens.google.com/", loaded.baseUrl)
            assertEquals("text/html", loaded.mimeType)
            assertEquals("UTF-8", loaded.encoding)
            assertNull(loaded.historyUrl)

            val blobUrl = extractBlobUrl(loaded.data)
            val client = shadowOf(web).webViewClient

            // Chromium 145 asks the client about loadDataWithBaseURL's in-memory main document.
            // Allow exactly one top-level HTML data document; it does not authorize other data
            // loads or change the subsequent blob and endpoint checks.
            val bootstrapDocumentUrl = "data:text/html;charset=utf-8;base64,c3ludGhldGlj"
            assertEquals(
                403,
                client.shouldInterceptRequest(
                    web,
                    request(bootstrapDocumentUrl, method = "GET", mainFrame = false),
                )?.statusCode,
            )
            assertNull(
                client.shouldInterceptRequest(
                    web,
                    request(bootstrapDocumentUrl, method = "GET", mainFrame = true),
                ),
            )
            assertEquals(
                403,
                client.shouldInterceptRequest(
                    web,
                    request(bootstrapDocumentUrl, method = "GET", mainFrame = true),
                )?.statusCode,
            )
            assertEquals(
                403,
                client.shouldInterceptRequest(
                    web,
                    request("data:text/plain,not-html", method = "GET", mainFrame = true),
                )?.statusCode,
            )

            // During BootstrapPending, unrelated remote subresources/navigations are blocked.
            assertEquals(403, client.shouldInterceptRequest(web, request("https://evil.test/ping.png", method = "GET", mainFrame = false))?.statusCode)
            assertEquals(403, client.shouldInterceptRequest(web, request("https://lens.google.com/track.js", method = "GET", mainFrame = false))?.statusCode)
            assertTrue(client.shouldOverrideUrlLoading(web, request("https://evil.test/", method = "GET", mainFrame = true)))

            // Single-use RAM blob succeeds once, replay is blocked.
            val blobResp = client.shouldInterceptRequest(
                web,
                request(blobUrl, method = "GET", mainFrame = false, headers = mapOf("Origin" to origin)),
            )
            assertNotNull(blobResp)
            assertEquals(200, blobResp!!.statusCode)
            assertEquals(dispatched.encodedByteCount, blobResp.data.readBytes().size)
            assertEquals(403, client.shouldInterceptRequest(web, request(blobUrl, method = "GET", mainFrame = false))?.statusCode)

            // Exact endpoint main-frame POST transitions to Submitted.
            val postReq = request("https://lens.google.com:443/v3/upload", method = "POST", mainFrame = true)
            assertFalse(client.shouldOverrideUrlLoading(web, postReq))
            assertNull(client.shouldInterceptRequest(web, postReq))
            assertTrue(bridge.state is UploadBridgeState.Submitted)
            assertFalse(bridge.hasActiveBlob())

            // Allowed origins & HTTPS subresources work post-submission; disallowed & internal blob stay blocked.
            val resultsNav = request("https://www.google.com/search?tbs=sbi", method = "GET", mainFrame = true)
            assertFalse(client.shouldOverrideUrlLoading(web, resultsNav))
            assertNull(client.shouldInterceptRequest(web, resultsNav))

            val subresource = request("https://encrypted-tbn0.gstatic.com/thumb.jpg", method = "GET", mainFrame = false)
            assertNull(client.shouldInterceptRequest(web, subresource))
            assertEquals(403, client.shouldInterceptRequest(web, request("http://insecure.test/x.js", method = "GET", mainFrame = false))?.statusCode)
            assertEquals(403, client.shouldInterceptRequest(web, request("file:///data/local/tmp/a", method = "GET", mainFrame = false))?.statusCode)
            assertEquals(403, client.shouldInterceptRequest(web, request(blobUrl, method = "GET", mainFrame = false))?.statusCode)

            // User-tapped external link opens external launcher and does not load inside embedded WebView.
            val externalClick = request("https://example.org/item", method = "GET", mainFrame = true, gesture = true)
            assertTrue(client.shouldOverrideUrlLoading(web, externalClick))
            assertEquals(listOf(Uri.parse("https://example.org/item")), externalLaunches)

            assertFalse(bitmap.isRecycled)
            assertEquals(filesBefore, snapshotDir(context.filesDir))
            assertEquals(cacheBefore, snapshotDir(context.cacheDir))
            assertTrue(states.any { it is UploadBridgeState.BootstrapPending })
            assertTrue(states.any { it is UploadBridgeState.Submitted })
        } finally {
            bridge.close()
            bitmap.recycle()
        }
    }

    @Test
    fun midEncodeCancelAndCloseRacesImmediatelyZeroEncodedBytesAndPreventDispatch() {
        val bitmap = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        try {
            val backingCancel = byteArrayOf(1, 2, 3, 4, 5)
            lateinit var cancelBridge: WebViewFormUploadBridge
            cancelBridge = WebViewFormUploadBridge(
                context = context,
                isNetworkAvailable = { true },
                imageEncoder = UploadImageEncoder { _, _, format, _ ->
                    cancelBridge.cancelActiveSubmission()
                    UploadEncodedImage(backingCancel, format, 12, 12)
                },
            cookieSessionManager = { immediateCookieManager() },
        )
            val cancelResult = cancelBridge.submit(basicRequest(), bitmap)
            assertEquals(UploadSubmissionResult.Failed(UploadFailureReason.SUBMISSION_CANCELLED), cancelResult)
            assertTrue(backingCancel.all { it == 0.toByte() })
            assertFalse(cancelBridge.hasActiveBlob())
            assertEquals(UploadBridgeState.Idle, cancelBridge.state)
            cancelBridge.inspectWebView { assertNull(it) }
            cancelBridge.close()

            val backingClose = byteArrayOf(9, 8, 7, 6)
            lateinit var closeBridge: WebViewFormUploadBridge
            closeBridge = WebViewFormUploadBridge(
                context = context,
                isNetworkAvailable = { true },
                imageEncoder = UploadImageEncoder { _, _, format, _ ->
                    closeBridge.close()
                    UploadEncodedImage(backingClose, format, 12, 12)
                },
            cookieSessionManager = { immediateCookieManager() },
        )
            val closeResult = closeBridge.submit(basicRequest(), bitmap)
            assertEquals(UploadSubmissionResult.Failed(UploadFailureReason.CLOSED), closeResult)
            assertTrue(backingClose.all { it == 0.toByte() })
            assertEquals(UploadBridgeState.Closed, closeBridge.state)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun bootstrapStateCallbackCancellationAndClosePreventStaleDispatch() {
        val bitmap = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        try {
            lateinit var cancelBridge: WebViewFormUploadBridge
            cancelBridge = WebViewFormUploadBridge(
                context = context,
                isNetworkAvailable = { true },
                onStateChanged = { state ->
                    if (state is UploadBridgeState.BootstrapPending) {
                        cancelBridge.cancelActiveSubmission()
                    }
                },
            cookieSessionManager = { immediateCookieManager() },
        )

            assertEquals(
                UploadSubmissionResult.Failed(UploadFailureReason.SUBMISSION_CANCELLED),
                cancelBridge.submit(basicRequest(), bitmap),
            )
            cancelBridge.inspectWebView { web ->
                assertNotNull(web)
                assertTrue(requireNotNull(web).settings.blockNetworkLoads)
                assertNull(shadowOf(requireNotNull(web)).lastLoadDataWithBaseURL)
            }
            assertFalse(cancelBridge.hasActiveBlob())
            assertEquals(UploadBridgeState.Idle, cancelBridge.state)
            cancelBridge.close()

            lateinit var closeBridge: WebViewFormUploadBridge
            var closedWebView: WebView? = null
            closeBridge = WebViewFormUploadBridge(
                context = context,
                isNetworkAvailable = { true },
                createWebView = { WebView(context).also { closedWebView = it } },
                onStateChanged = { state ->
                    if (state is UploadBridgeState.BootstrapPending) closeBridge.close()
                },
            cookieSessionManager = { immediateCookieManager() },
        )

            assertEquals(
                UploadSubmissionResult.Failed(UploadFailureReason.CLOSED),
                closeBridge.submit(basicRequest(), bitmap),
            )
            assertEquals(UploadBridgeState.Closed, closeBridge.state)
            assertFalse(closeBridge.hasActiveBlob())
            val releasedWebView = requireNotNull(closedWebView)
            assertTrue(shadowOf(releasedWebView).wasDestroyCalled())
            assertTrue(releasedWebView.settings.blockNetworkLoads)
            assertNull(shadowOf(releasedWebView).lastLoadDataWithBaseURL)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun bootstrapStateCallbackReplacementPreservesNewSubmissionAndBlob() {
        val bitmap = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        var replaced = false
        var replacementResult: UploadSubmissionResult? = null
        lateinit var bridge: WebViewFormUploadBridge
        bridge = WebViewFormUploadBridge(
            context = context,
            isNetworkAvailable = { true },
            onStateChanged = { state ->
                if (!replaced && state is UploadBridgeState.BootstrapPending) {
                    replaced = true
                    replacementResult = bridge.submit(basicRequest(), bitmap)
                }
            },
            cookieSessionManager = { immediateCookieManager() },
        )
        try {
            assertEquals(
                UploadSubmissionResult.Failed(UploadFailureReason.SUBMISSION_CANCELLED),
                bridge.submit(basicRequest(), bitmap),
            )
            val replacement = replacementResult as UploadSubmissionResult.Dispatched
            assertEquals(UploadBridgeState.BootstrapPending(replacement.submissionId, origin, endpoint), bridge.state)
            assertTrue(bridge.hasActiveBlob())

            bridge.inspectWebView { web ->
                val activeWeb = requireNotNull(web)
                assertFalse(activeWeb.settings.blockNetworkLoads)
                val blobUrl = extractBlobUrl(requireNotNull(shadowOf(activeWeb).lastLoadDataWithBaseURL).data)
                assertEquals(
                    200,
                    shadowOf(activeWeb).webViewClient.shouldInterceptRequest(
                        activeWeb,
                        request(blobUrl, method = "GET", mainFrame = false, headers = mapOf("Origin" to origin)),
                    )?.statusCode,
                )
            }
        } finally {
            bridge.close()
            bitmap.recycle()
        }
    }

    @Test
    fun rapidResubmitCancelAndCloseLifecycleScrubsBlobsAndDestroysWebView() {
        val bridge = WebViewFormUploadBridge(context, isNetworkAvailable = { true }, cookieSessionManager = { immediateCookieManager() })
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            val first = bridge.submit(basicRequest(), bitmap) as UploadSubmissionResult.Dispatched
            var captured: WebView? = null
            bridge.inspectWebView { captured = it }
            val web = requireNotNull(captured)
            val firstUrl = extractBlobUrl(shadowOf(web).lastLoadDataWithBaseURL!!.data)

            val container = FrameLayout(context)
            assertTrue(bridge.attachTo(container))
            val oldClient = shadowOf(web).webViewClient
            val second = bridge.submit(basicRequest(), bitmap) as UploadSubmissionResult.Dispatched
            assertTrue(second.submissionId > first.submissionId)
            val client = oldClient
            // First token was invalidated and replaced.
            assertEquals(403, client.shouldInterceptRequest(web, request(firstUrl, method = "GET", mainFrame = false))?.statusCode)

            val replacement = container.getChildAt(0) as WebView
            assertTrue(replacement !== web)
            val post = request(endpoint, method = "POST", mainFrame = true)
            oldClient.onReceivedError(web, post, null)
            assertEquals(403, oldClient.shouldInterceptRequest(web, post)?.statusCode)
            assertTrue(oldClient.shouldOverrideUrlLoading(web, post))
            assertTrue(bridge.state is UploadBridgeState.BootstrapPending)
            assertTrue(bridge.hasActiveBlob())

            bridge.cancelActiveSubmission()
            assertEquals(UploadBridgeState.Idle, bridge.state)
            assertFalse(bridge.hasActiveBlob())
            assertTrue(web.settings.blockNetworkLoads)

            bridge.close()
            assertEquals(UploadBridgeState.Closed, bridge.state)
            assertTrue(shadowOf(web).wasDestroyCalled())
            assertTrue(shadowOf(web).wasClearHistoryCalled())
            assertTrue(shadowOf(web).wasClearCacheCalled())
            assertFalse(bridge.attachTo(container))
            assertFalse(bridge.warm())
            assertEquals(UploadSubmissionResult.Failed(UploadFailureReason.CLOSED), bridge.submit(basicRequest(), bitmap))
            bridge.close()
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun offlineUnavailableWebViewInvalidRequestAndMainFrameLoadErrorsDegradeGracefully() {
        var constructed = false
        val offlineBridge = WebViewFormUploadBridge(
            context = context,
            isNetworkAvailable = { false },
            createWebView = { constructed = true; WebView(context) },
            cookieSessionManager = { immediateCookieManager() },
        )
        val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        try {
            assertFalse(offlineBridge.warm())
            assertEquals(UploadSubmissionResult.Failed(UploadFailureReason.OFFLINE), offlineBridge.submit(basicRequest(), bitmap))
            assertFalse(constructed)
            assertEquals(UploadBridgeState.Failed(UploadFailureReason.OFFLINE), offlineBridge.state)
            offlineBridge.close()

            val brokenWebViewBridge = WebViewFormUploadBridge(
                context = context,
                isNetworkAvailable = { true },
                createWebView = { throw IllegalStateException("WebView missing") },
            cookieSessionManager = { immediateCookieManager() },
        )
            assertFalse(brokenWebViewBridge.warm())
            assertEquals(
                UploadSubmissionResult.Failed(UploadFailureReason.WEBVIEW_UNAVAILABLE),
                brokenWebViewBridge.submit(basicRequest(), bitmap),
            )
            assertEquals(UploadBridgeState.Failed(UploadFailureReason.WEBVIEW_UNAVAILABLE), brokenWebViewBridge.state)
            brokenWebViewBridge.close()

            val errorBridge = WebViewFormUploadBridge(context, isNetworkAvailable = { true }, cookieSessionManager = { immediateCookieManager() })
            assertTrue(errorBridge.submit(basicRequest(), bitmap) is UploadSubmissionResult.Dispatched)
            var web: WebView? = null
            errorBridge.inspectWebView { web = it }
            val w = requireNotNull(web)
            val blobUrl = extractBlobUrl(shadowOf(w).lastLoadDataWithBaseURL!!.data)
            errorBridge.handleReceivedError(request(endpoint, method = "POST", mainFrame = true), WebViewClient.ERROR_HOST_LOOKUP)
            assertEquals(UploadBridgeState.Failed(UploadFailureReason.OFFLINE), errorBridge.state)
            assertTrue(w.settings.blockNetworkLoads)
            assertFalse(errorBridge.hasActiveBlob())
            assertEquals(403, shadowOf(w).webViewClient.shouldInterceptRequest(w, request(blobUrl, method = "GET", mainFrame = false))?.statusCode)

            // Invalid requests fail cleanly before creating WebView.
            val invalidBridge = WebViewFormUploadBridge(context, isNetworkAvailable = { true }, cookieSessionManager = { immediateCookieManager() })
            assertEquals(
                UploadSubmissionResult.Failed(UploadFailureReason.INVALID_REQUEST),
                invalidBridge.submit(
                    UploadFormRequest(
                        originUrl = origin,
                        uploadEndpointUrl = "https://evil.test/upload",
                        fileFormFieldName = "file",
                    ),
                    bitmap,
                ),
            )
            assertEquals(
                UploadSubmissionResult.Failed(UploadFailureReason.INVALID_REQUEST),
                invalidBridge.submit(
                    UploadFormRequest(
                        originUrl = origin,
                        uploadEndpointUrl = endpoint,
                        fileFormFieldName = "file",
                        explicitMultimodalQuery = "search query",
                    ),
                    bitmap,
                ),
            )
            invalidBridge.close()
            errorBridge.close()
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun interceptionDeliversOnOwnerThreadAndDropsCancelledNotification() {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val owner = Thread.currentThread()
        var deliveries = 0
        lateinit var bridge: WebViewFormUploadBridge
        bridge = WebViewFormUploadBridge(context, isNetworkAvailable = { true }, onStateChanged = {
            if (it is UploadBridgeState.Submitted) {
                assertSame(owner, Thread.currentThread())
                deliveries++
                bridge.close()
            }
        })
        try {
            repeat(2) { attempt ->
                assertTrue(bridge.submit(basicRequest(), bitmap) is UploadSubmissionResult.Dispatched)
                val post = request(endpoint, method = "POST", mainFrame = true)
                val worker = Thread { bridge.handleInterceptRequest(post) }
                worker.start()
                worker.join()
                if (attempt == 0) bridge.cancelActiveSubmission()
                shadowOf(android.os.Looper.getMainLooper()).idle()
                assertEquals(attempt, deliveries)
            }
            assertEquals(UploadBridgeState.Closed, bridge.state)
        } finally {
            bridge.close()
            bitmap.recycle()
        }
    }

    @Test
    fun browserTransportHasNoNativeHttpClientsOrJsBridges() {
        val cwd = File("").absoluteFile
        val root = listOf(cwd, cwd.resolve("app"), cwd.parentFile)
            .first { it.resolve("src/main/AndroidManifest.xml").isFile }
        val searchDir = root.resolve("src/main/kotlin/com/snipsearch/search")
        val files = searchDir.listFiles().orEmpty().filter {
            it.extension == "kt" && (it.name.startsWith("Upload") || it.name == "WebViewFormUploadBridge.kt")
        }
        assertTrue(files.isNotEmpty())
        val forbidden = listOf(
            "HttpsURLConnection",
            "HttpURLConnection",
            "Socket(",
            "addJavascriptInterface",
            "JavascriptInterface",
        )
        val hits = files.flatMap { file ->
            val text = file.readText()
            forbidden.filter { token -> text.contains(token) }.map { token -> "${file.name}:$token" }
        }
        assertTrue(hits.joinToString("\n"), hits.isEmpty())
    }

    private fun basicRequest() = UploadFormRequest(
        originUrl = origin,
        uploadEndpointUrl = endpoint,
        fileFormFieldName = "encoded_image",
    )

    @Test fun refusedSeedScrubsPayloadAndCannotReplayOnStrictHide() {
        val callbacks = ArrayDeque<(Boolean) -> Unit>()
        var last = 1000L
        val manager = CookieSessionManager(object : CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) = done()
            override fun clearStorage() {}
            override fun seed(origin: String, done: (Boolean) -> Unit) { callbacks.add(done) }
        }, { true }, { 60000L }, { last }, { last = it }, { 1500L })
        val bytes = byteArrayOf(1, 2, 3)
        val bridge = WebViewFormUploadBridge(context, isNetworkAvailable = { true }, cookieSessionManager = { manager },
            imageEncoder = UploadImageEncoder { _, _, format, _ -> UploadEncodedImage(bytes, format, 8, 8) })
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        try {
            bridge.submit(UploadFormRequest(origin, endpoint, "encoded_image"), bitmap)
            callbacks.removeFirst()(false)
            assertEquals(UploadBridgeState.Failed(UploadFailureReason.LOAD_ERROR), bridge.state)
            assertFalse(bridge.hasActiveBlob())
            assertTrue(bytes.all { it == 0.toByte() })
            manager.onHide()
            assertTrue(callbacks.isEmpty())
        } finally { bridge.close(); bitmap.recycle() }
    }

    @Test fun strictPauseDuringBootstrapFailsAndScrubsWithoutRepeatingPost() {
        val manager = immediateCookieManager { true }
        val bridge = WebViewFormUploadBridge(context, isNetworkAvailable = { true }, cookieSessionManager = { manager })
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        try {
            bridge.submit(UploadFormRequest(origin, endpoint, "encoded_image"), bitmap)
            assertTrue(bridge.hasActiveBlob())
            manager.onHide()
            assertEquals(UploadBridgeState.Failed(UploadFailureReason.LOAD_ERROR), bridge.state)
            assertFalse(bridge.hasActiveBlob())
            assertEquals(403, bridge.handleInterceptRequest(request(endpoint, "POST", mainFrame = true))?.statusCode)
        } finally { bridge.close(); bitmap.recycle() }
    }

    @Test fun explicitClearDuringBootstrapReportsIdleWithoutTransientLoadError() {
        for (strict in listOf(false, true)) {
            val manager = immediateCookieManager { strict }
            val states = mutableListOf<UploadBridgeState>()
            val bridge = WebViewFormUploadBridge(context, isNetworkAvailable = { true },
                onStateChanged = { states += it }, cookieSessionManager = { manager })
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                bridge.submit(UploadFormRequest(origin, endpoint, "encoded_image"), bitmap)
                shadowOf(android.os.Looper.getMainLooper()).idle()
                assertTrue(bridge.hasActiveBlob())
                states.clear()
                manager.clearSession()
                shadowOf(android.os.Looper.getMainLooper()).idle()
                assertEquals(UploadBridgeState.Idle, bridge.state)
                assertEquals("strict=$strict", listOf<UploadBridgeState>(UploadBridgeState.Idle), states)
                assertFalse(bridge.hasActiveBlob())
                assertEquals(403, bridge.handleInterceptRequest(request(endpoint, "POST", mainFrame = true))?.statusCode)
            } finally { bridge.close(); bitmap.recycle() }
        }
    }

    @Test fun closeOrCancelFromACleanupInsideAuthorizationIsNotReportedPending() {
        for (cancelOnly in listOf(false, true)) {
            // A never-used or expired jar makes authorize wipe first, revoking other owners.
            val manager = CookieSessionManager(object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) = done()
                override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
                override fun clearStorage() {}
            }, { false }, { 30 * 60_000L }, { 0L }, {}, { 1_500L })
            lateinit var bridge: WebViewFormUploadBridge
            manager.register({}, {}, onRevoke = { if (cancelOnly) bridge.cancelActiveSubmission() else bridge.close() })
            bridge = WebViewFormUploadBridge(context, isNetworkAvailable = { true }, cookieSessionManager = { manager })
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                val result = bridge.submit(UploadFormRequest(origin, endpoint, "encoded_image"), bitmap)
                assertEquals("cancelOnly=$cancelOnly", UploadSubmissionResult.Failed(
                    if (cancelOnly) UploadFailureReason.SUBMISSION_CANCELLED else UploadFailureReason.CLOSED), result)
                assertFalse(bridge.hasActiveBlob())
                assertEquals(403, bridge.handleInterceptRequest(request(endpoint, "POST", mainFrame = true))?.statusCode)
            } finally { bridge.close(); bitmap.recycle() }
        }
    }

    private fun extractBlobUrl(html: String): String {
        val match = Regex("""fetch\("([^"]+)"""").find(html)
        assertNotNull("Expected fetch URL in bootstrap HTML", match)
        return match!!.groupValues[1].replace("\\/", "/")
    }

    private fun request(
        url: String,
        method: String,
        mainFrame: Boolean,
        gesture: Boolean = false,
        headers: Map<String, String> = emptyMap(),
        redirect: Boolean = false,
    ): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame(): Boolean = mainFrame
        override fun isRedirect(): Boolean = redirect
        override fun hasGesture(): Boolean = gesture
        override fun getMethod(): String = method
        override fun getRequestHeaders(): Map<String, String> = headers
    }

    @Test
    fun submitDefersDispatchAndBlocksInterceptUntilCookieAuthorizationCompletes() {
        val pendingRemove = ArrayDeque<() -> Unit>()
        val pendingSeed = ArrayDeque<(Boolean) -> Unit>()
        var lastUse = 1_000L
        val manager = CookieSessionManager(
            backend = object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) { pendingRemove.addLast(done) }
                override fun seed(origin: String, done: (Boolean) -> Unit) { pendingSeed.addLast(done) }
                override fun clearStorage() {}
            },
            strict = { false },
            ttlMillis = { 30 * 60_000L },
            readLastUse = { lastUse },
            writeLastUse = { lastUse = it },
            now = { 1_500L },
        )
        val bridge = WebViewFormUploadBridge(
            context,
            isNetworkAvailable = { true },
            cookieSessionManager = { manager },
        )
        try {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            val result = bridge.submit(UploadFormRequest(origin, endpoint, "encoded_image"), bitmap)
            assertTrue(result is UploadSubmissionResult.Pending)
            assertTrue(bridge.state is UploadBridgeState.BootstrapPending)
            var captured: WebView? = null
            bridge.inspectWebView { captured = it }
            val web = requireNotNull(captured)
            assertTrue(web.settings.blockNetworkLoads)
            assertNull(shadowOf(web).lastLoadDataWithBaseURL)
            assertEquals(403, bridge.handleInterceptRequest(request(endpoint, "POST", mainFrame = true))?.statusCode)
            assertTrue(bridge.handleOverrideUrlLoading(request(endpoint, "POST", mainFrame = true)))

            while (pendingRemove.isNotEmpty()) pendingRemove.removeFirst().invoke()
            assertEquals(1, pendingSeed.size)
            pendingSeed.removeFirst().invoke(true)

            assertFalse(web.settings.blockNetworkLoads)
            assertNotNull(shadowOf(web).lastLoadDataWithBaseURL)
        } finally {
            bridge.close()
        }
    }

    @Test
    fun twoViewStrictHidePausesVisualAndClearSessionRevokesAndScrubs() {
        val pendingRemove = ArrayDeque<() -> Unit>()
        val pendingSeed = ArrayDeque<(Boolean) -> Unit>()
        var lastUse = 1_000L
        val manager = CookieSessionManager(
            backend = object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) { pendingRemove.addLast(done) }
                override fun seed(origin: String, done: (Boolean) -> Unit) { pendingSeed.addLast(done) }
                override fun clearStorage() {}
            },
            strict = { true },
            ttlMillis = { 30 * 60_000L },
            readLastUse = { lastUse },
            writeLastUse = { lastUse = it },
            now = { 1_500L },
        )
        val textSession = manager.register(block = {}, clearCache = {}, unblock = {})
        val bridge = WebViewFormUploadBridge(
            context,
            isNetworkAvailable = { true },
            cookieSessionManager = { manager },
        )
        try {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            bridge.submit(UploadFormRequest(origin, endpoint, "encoded_image"), bitmap)
            while (pendingRemove.isNotEmpty()) pendingRemove.removeFirst().invoke()
            while (pendingSeed.isNotEmpty()) pendingSeed.removeFirst().invoke(true)

            var captured: WebView? = null
            bridge.inspectWebView { captured = it }
            val web = requireNotNull(captured)
            val initialLoad = shadowOf(web).lastLoadDataWithBaseURL
            assertNotNull(initialLoad)
            assertFalse(web.settings.blockNetworkLoads)
            // Completed form submission can resume its page without repeating the upload.
            bridge.handleInterceptRequest(request(extractBlobUrl(initialLoad!!.data), "GET", mainFrame = false))?.data?.close()
            assertNull(bridge.handleInterceptRequest(request(endpoint, "POST", mainFrame = true)))

            textSession.close()
            assertTrue(web.settings.blockNetworkLoads)
            assertEquals(403, bridge.handleInterceptRequest(request(endpoint, "POST", mainFrame = true))?.statusCode)

            while (pendingRemove.isNotEmpty()) pendingRemove.removeFirst().invoke()
            while (pendingSeed.isNotEmpty()) pendingSeed.removeFirst().invoke(true)
            assertFalse(web.settings.blockNetworkLoads)
            assertSame(initialLoad, shadowOf(web).lastLoadDataWithBaseURL)

            manager.clearSession()
            assertEquals(UploadBridgeState.Idle, bridge.state)
            assertFalse(bridge.hasActiveBlob())
            assertTrue(web.settings.blockNetworkLoads)
            assertEquals(403, bridge.handleInterceptRequest(request(endpoint, "POST", mainFrame = true))?.statusCode)
        } finally {
            bridge.close()
        }
    }

    @Test
    fun staleCookieCallbackAfterCancelCannotUpload() {
        val pendingSeed = ArrayDeque<(Boolean) -> Unit>()
        var lastUse = 1_000L
        val manager = CookieSessionManager(
            backend = object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) = done()
                override fun seed(origin: String, done: (Boolean) -> Unit) { pendingSeed.addLast(done) }
                override fun clearStorage() {}
            },
            strict = { false },
            ttlMillis = { 30 * 60_000L },
            readLastUse = { lastUse },
            writeLastUse = { lastUse = it },
            now = { 1_500L },
        )
        val bridge = WebViewFormUploadBridge(
            context,
            isNetworkAvailable = { true },
            cookieSessionManager = { manager },
        )
        try {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            bridge.submit(UploadFormRequest(origin, endpoint, "encoded_image"), bitmap)
            bridge.cancelActiveSubmission()
            assertEquals(1, pendingSeed.size)
            pendingSeed.removeFirst().invoke(true)

            var captured: WebView? = null
            bridge.inspectWebView { captured = it }
            val web = requireNotNull(captured)
            assertNull(shadowOf(web).lastLoadDataWithBaseURL)
            assertTrue(web.settings.blockNetworkLoads)
            assertEquals(UploadBridgeState.Idle, bridge.state)
        } finally {
            bridge.close()
        }
    }

    @Test
    fun offlineDuringDelayedSeedFailsAndScrubs() {
        val pendingSeed = ArrayDeque<(Boolean) -> Unit>()
        var online = true
        var lastUse = 1_000L
        val manager = CookieSessionManager(
            backend = object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) = done()
                override fun seed(origin: String, done: (Boolean) -> Unit) { pendingSeed.addLast(done) }
                override fun clearStorage() {}
            },
            strict = { false },
            ttlMillis = { 30 * 60_000L },
            readLastUse = { lastUse },
            writeLastUse = { lastUse = it },
            now = { 1_500L },
        )
        val bridge = WebViewFormUploadBridge(
            context,
            isNetworkAvailable = { online },
            cookieSessionManager = { manager },
        )
        try {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            bridge.submit(UploadFormRequest(origin, endpoint, "encoded_image"), bitmap)
            online = false
            pendingSeed.removeFirst().invoke(true)

            assertEquals(UploadBridgeState.Failed(UploadFailureReason.OFFLINE), bridge.state)
            assertFalse(bridge.hasActiveBlob())
            var captured: WebView? = null
            bridge.inspectWebView { captured = it }
            assertNull(shadowOf(requireNotNull(captured)).lastLoadDataWithBaseURL)
        } finally {
            bridge.close()
        }
    }

    @Test
    fun closeWithoutWarmCallsManagerOnHide() {
        var removeCalls = 0
        var lastUse = 1_000L
        val manager = CookieSessionManager(
            backend = object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) { removeCalls++; done() }
                override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
                override fun clearStorage() {}
            },
            strict = { true },
            ttlMillis = { 30 * 60_000L },
            readLastUse = { lastUse },
            writeLastUse = { lastUse = it },
            now = { 1_500L },
        )
        val bridge = WebViewFormUploadBridge(
            context,
            isNetworkAvailable = { true },
            cookieSessionManager = { manager },
        )
        bridge.close()
        assertEquals(1, removeCalls)
    }

    @Test
    fun freshManagerFirstSubmitDispatchesBootstrap() {
        val pendingRemove = ArrayDeque<() -> Unit>()
        val pendingSeed = ArrayDeque<(Boolean) -> Unit>()
        var lastUse = 0L
        val manager = CookieSessionManager(
            backend = object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) { pendingRemove.addLast(done) }
                override fun seed(origin: String, done: (Boolean) -> Unit) { pendingSeed.addLast(done) }
                override fun clearStorage() {}
            },
            strict = { false },
            ttlMillis = { 30 * 60_000L },
            readLastUse = { lastUse },
            writeLastUse = { lastUse = it },
            now = { 5_000L },
        )
        val bridge = WebViewFormUploadBridge(
            context,
            isNetworkAvailable = { true },
            cookieSessionManager = { manager },
        )
        try {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            val result = bridge.submit(UploadFormRequest(origin, endpoint, "encoded_image"), bitmap)
            assertTrue(result is UploadSubmissionResult.Pending)
            assertTrue(bridge.hasActiveBlob())

            assertEquals(1, pendingRemove.size)
            pendingRemove.removeFirst().invoke()
            assertEquals(1, pendingSeed.size)
            pendingSeed.removeFirst().invoke(true)

            var captured: WebView? = null
            bridge.inspectWebView { captured = it }
            val web = requireNotNull(captured)
            assertFalse(web.settings.blockNetworkLoads)
            assertNotNull(shadowOf(web).lastLoadDataWithBaseURL)
            assertTrue(bridge.hasActiveBlob())
        } finally {
            bridge.close()
        }
    }

    @Test
    fun expiredIdleSubmitDispatchesBootstrap() {
        val pendingRemove = ArrayDeque<() -> Unit>()
        val pendingSeed = ArrayDeque<(Boolean) -> Unit>()
        var lastUse = 1_000L
        var currentTime = 1_500L
        val manager = CookieSessionManager(
            backend = object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) { pendingRemove.addLast(done) }
                override fun seed(origin: String, done: (Boolean) -> Unit) { pendingSeed.addLast(done) }
                override fun clearStorage() {}
            },
            strict = { false },
            ttlMillis = { 30 * 60_000L },
            readLastUse = { lastUse },
            writeLastUse = { lastUse = it },
            now = { currentTime },
        )
        val bridge = WebViewFormUploadBridge(
            context,
            isNetworkAvailable = { true },
            cookieSessionManager = { manager },
        )
        try {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            bridge.submit(UploadFormRequest(origin, endpoint, "encoded_image"), bitmap)
            while (pendingRemove.isNotEmpty()) pendingRemove.removeFirst().invoke()
            while (pendingSeed.isNotEmpty()) pendingSeed.removeFirst().invoke(true)

            bridge.close()
            currentTime += 31 * 60_000L

            val secondBridge = WebViewFormUploadBridge(
                context,
                isNetworkAvailable = { true },
                cookieSessionManager = { manager },
            )
            try {
                val second = secondBridge.submit(UploadFormRequest(origin, endpoint, "encoded_image"), bitmap)
                assertTrue(second is UploadSubmissionResult.Pending)
                assertTrue(secondBridge.hasActiveBlob())

                assertEquals(1, pendingRemove.size)
                pendingRemove.removeFirst().invoke()
                assertEquals(1, pendingSeed.size)
                pendingSeed.removeFirst().invoke(true)

                var captured: WebView? = null
                secondBridge.inspectWebView { captured = it }
                val web = requireNotNull(captured)
                assertFalse(web.settings.blockNetworkLoads)
                assertNotNull(shadowOf(web).lastLoadDataWithBaseURL)
            } finally {
                secondBridge.close()
            }
        } finally {
            bridge.close()
        }
    }

    @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
    @Test fun workerCloseStillRunsStrictCleanupOnMainForWarmAndColdBridges() {
        for (warm in listOf(false, true)) {
            var removals = 0
            var storageClears = 0
            val manager = CookieSessionManager(object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) {
                    assertSame(android.os.Looper.getMainLooper(), android.os.Looper.myLooper())
                    removals++
                    done()
                }
                override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
                override fun clearStorage() { storageClears++ }
            }, { true }, { 60_000L }, { 1_000L }, {}, { 1_500L })
            val bridge = WebViewFormUploadBridge(context, isNetworkAvailable = { true }, cookieSessionManager = { manager })
            if (warm) assertTrue(bridge.warm())
            var web: WebView? = null
            bridge.inspectWebView { web = it }
            var failure: Throwable? = null
            Thread { try { bridge.close() } catch (t: Throwable) { failure = t } }.apply { start(); join() }
            assertNull(failure)
            assertFalse(bridge.hasActiveBlob())
            assertEquals(UploadBridgeState.Closed, bridge.state)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(1, removals)
            assertEquals(1, storageClears)
            web?.let { assertTrue(shadowOf(it).wasDestroyCalled()) }
        }
    }

    @Test fun uiOperationsRejectWorkerCallsBeforeCreatingAWebView() {
        var creations = 0
        val bridge = WebViewFormUploadBridge(context, createWebView = { creations++; WebView(context) })
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val failures = mutableListOf<Throwable>()
        Thread {
            for (operation in listOf<() -> Unit>({ bridge.warm() },
                { bridge.submit(UploadFormRequest(origin, endpoint, "encoded_image"), bitmap) },
                { bridge.cancelActiveSubmission() })) {
                try { operation() } catch (failure: Throwable) { failures += failure }
            }
        }.apply { start(); join() }
        assertEquals(3, failures.size)
        assertTrue(failures.all { it is IllegalStateException })
        assertEquals(0, creations)
        assertFalse(bridge.hasActiveBlob())
        bridge.close()
        bitmap.recycle()
    }

    @Test fun allowedNavigationHookRequiresAuthorizedSubmittedMainFrameUserGesture() {
        val calls = mutableListOf<Uri>()
        var consume = true
        val manager = immediateCookieManager()
        val bridge = WebViewFormUploadBridge(context, isNetworkAvailable = { true },
            cookieSessionManager = { manager }, onAllowedNavigation = { calls += it; consume })
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val target = "https://www.google.com/url?q=https://example.com"
        try {
            assertTrue(bridge.handleOverrideUrlLoading(request(target, "GET", true, gesture = true)))
            assertTrue(calls.isEmpty())
            bridge.submit(UploadFormRequest(origin, endpoint, "encoded_image",
                allowedNavigationOrigins = setOf("https://www.google.com")), bitmap)
            assertTrue(bridge.handleOverrideUrlLoading(request(target, "GET", true, gesture = true)))
            assertTrue(calls.isEmpty()) // Bootstrap may only navigate to the form endpoint.
            assertNull(bridge.handleInterceptRequest(request(endpoint, "POST", true)))
            assertFalse(bridge.handleOverrideUrlLoading(request(target, "GET", true)))
            assertFalse(bridge.handleOverrideUrlLoading(request(target, "GET", true, gesture = true, redirect = true)))
            assertFalse(bridge.handleOverrideUrlLoading(request(target, "GET", false, gesture = true)))
            assertTrue(bridge.handleOverrideUrlLoading(request("https://evil.test/", "GET", true, gesture = true)))
            assertTrue(calls.isEmpty())
            // A clicked form POST to a wrapper is not handed off as if it were a GET link.
            assertFalse(bridge.handleOverrideUrlLoading(request(target, "POST", true, gesture = true)))
            assertTrue(calls.isEmpty())
            assertTrue(bridge.handleOverrideUrlLoading(request(target, "GET", true, gesture = true)))
            assertEquals(listOf(Uri.parse(target)), calls)
            consume = false
            assertFalse(bridge.handleOverrideUrlLoading(request(target, "GET", true, gesture = true)))
            assertEquals(2, calls.size)
            bridge.cancelActiveSubmission()
            assertTrue(bridge.handleOverrideUrlLoading(request(target, "GET", true, gesture = true)))
            assertEquals(2, calls.size)
        } finally { bridge.close(); bitmap.recycle() }
    }

    private fun snapshotDir(dir: File): List<String> =
        dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).path }.sorted().toList()
}
