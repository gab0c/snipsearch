package com.snipsearch.search

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.snipsearch.extraction.PixelRegion
import java.security.SecureRandom

/**
 * Milestone 5 transport foundation for in-memory Chromium multipart `<form>` visual search uploads.
 *
 * Lifecycle and integration boundary:
 * - Standalone transport foundation: UI overlay, `SearchProviderConfig` presets, cookie settings UI
 *   presentation, and `VoiceInteractionSession` integration are intentionally deferred.
 * - No automatic image upload or extracted-text submission occurs: uploads begin only when the
 *   caller invokes [submit].
 * - [warm], [submit], and [cancelActiveSubmission] require the main thread; this is checked.
 *   [close] can be called from a worker and marshals UI teardown after immediate buffer revocation.
 * - Callers must invoke [cancelActiveSubmission] on intermediate cancellation/hide and [close]
 *   on teardown so all in-RAM encoded blobs, active streams, and owned `WebView` instances are
 *   scrubbed and released promptly.
 */
class WebViewFormUploadBridge(
    private val context: Context,
    private val isNetworkAvailable: () -> Boolean = { UploadNetworkCheck.hasInternetCapability(context) },
    private val createWebView: () -> WebView = { WebView(context) },
    private val imageEncoder: UploadImageEncoder = DefaultUploadImageEncoder(),
    private val onExternalNavigation: ((Uri) -> Boolean)? = null,
    private val onAllowedNavigation: ((Uri) -> Boolean)? = null,
    private val onStateChanged: ((UploadBridgeState) -> Unit)? = null,
    private val cookieSessionManager: () -> CookieSessionManager = { CookieSessionManager.get(context) },
    /** The submitted results page each time the main frame commits, or null when it is not one. Main thread. */
    private val onResultsPage: ((Uri?) -> Unit)? = null,
) : AutoCloseable {
    private enum class Phase {
        IDLE,
        BOOTSTRAP_PENDING,
        SUBMITTED,
        FAILED,
    }

    private val lock = Any()
    private val random = SecureRandom()
    private val blobStore = UploadBlobStore(random)

    private var ownedWebView: WebView? = null
    @Volatile
    private var cookieSession: CookieSessionManager.Session? = null
    @Volatile
    private var ownerHandler = Handler(Looper.myLooper() ?: Looper.getMainLooper())
    private var webAssigned = false
    private var generation = 0L
    private var closed = false
    private var phase = Phase.IDLE
    private var activeSubmissionId = 0L
    private var activeRequest: ValidatedUploadRequest? = null
    private var bootstrapDocumentRequestConsumed = false
    private var bootstrapDispatched = false

    @Volatile
    private var currentState: UploadBridgeState = UploadBridgeState.Idle

    val state: UploadBridgeState
        get() = currentState

    /**
     * Lazily initializes and hardens the owned [WebView] with network loads blocked.
     *
     * Returns `false` if the bridge is closed, offline (including GrapheneOS Network toggle OFF),
     * or WebView construction fails.
     */
    fun warm(): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper()) { "warm requires the main thread" }
        val stateUpdate: UploadBridgeState?
        val warmed: Boolean
        synchronized(lock) {
            if (closed || !isNetworkAvailable()) {
                return false
            }
            if (ownedWebView != null) {
                return true
            }
            val result = warmLocked()
            warmed = result.success
            stateUpdate = result.stateUpdate
        }
        stateUpdate?.let(::notifyState)
        return warmed
    }

    /**
     * Re-encodes [bitmap] (or [cropRegion]) in RAM without metadata, registers a single-use
     * exact-origin blob token, and queues the Chromium multipart bootstrap behind cookie authorization.
     * Pending means no bootstrap has loaded; Dispatched means loadDataWithBaseURL ran.
     * Observe state for later failure, cancellation, and actual endpoint POST interception.
     */
    fun submit(
        request: UploadFormRequest,
        bitmap: Bitmap,
        cropRegion: PixelRegion? = null,
    ): UploadSubmissionResult {
        check(Looper.myLooper() == Looper.getMainLooper()) { "submit requires the main thread" }
        val validated = request.validate() ?: run {
            return failInvalidRequest(UploadFailureReason.INVALID_REQUEST)
        }

        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return failInvalidRequest(UploadFailureReason.INVALID_IMAGE)
        }
        if (cropRegion != null && (
                cropRegion.width <= 0 ||
                    cropRegion.height <= 0 ||
                    cropRegion.left < 0 ||
                    cropRegion.top < 0 ||
                    cropRegion.right > bitmap.width ||
                    cropRegion.bottom > bitmap.height
                )
        ) {
            return failInvalidRequest(UploadFailureReason.INVALID_IMAGE)
        }

        if (synchronized(lock) { closed }) return UploadSubmissionResult.Failed(UploadFailureReason.CLOSED)
        try {
            cookieSessionManager().refreshPolicy()
        } catch (_: RuntimeException) {
            return failInvalidRequest(UploadFailureReason.WEBVIEW_UNAVAILABLE)
        }

        val submissionId: Long
        var retiredWeb: WebView? = null
        var retiredSession: CookieSessionManager.Session? = null
        var previousParent: ViewGroup? = null
        var pendingState: UploadBridgeState? = null
        synchronized(lock) {
            if (closed) {
                return UploadSubmissionResult.Failed(UploadFailureReason.CLOSED)
            }
            if (!isNetworkAvailable()) {
                generation++
                activeSubmissionId = 0L
                activeRequest = null
                phase = Phase.FAILED
                bootstrapDispatched = false
                ownedWebView?.let { web ->
                    web.settings.blockNetworkLoads = true
                    web.stopLoading()
                }
                blobStore.scrubAll()
                pendingState = UploadBridgeState.Failed(UploadFailureReason.OFFLINE)
                currentState = pendingState
                submissionId = -1L
            } else {
                generation++
                submissionId = generation
                activeSubmissionId = 0L
                activeRequest = null
                phase = Phase.IDLE
                bootstrapDocumentRequestConsumed = false
                bootstrapDispatched = false
                ownedWebView?.let { web ->
                    web.settings.blockNetworkLoads = true
                    web.stopLoading()
                }
                blobStore.scrubAll()
                if (webAssigned) {
                    retiredWeb = ownedWebView
                    retiredSession = cookieSession
                    previousParent = retiredWeb?.parent as? ViewGroup
                    ownedWebView = null
                    cookieSession = null
                    webAssigned = false
                }
            }
        }
        revokeCookieRequest()
        try { retiredSession?.close() }
        catch (_: RuntimeException) { return failAfterEncodeAttempt(submissionId, UploadFailureReason.WEBVIEW_UNAVAILABLE) }
        finally { retiredWeb?.let(UploadWebViewHardening::release) }
        if (submissionId < 0L) {
            pendingState?.let(::notifyState)
            return UploadSubmissionResult.Failed(UploadFailureReason.OFFLINE)
        }

        val encoded = imageEncoder.encode(
            bitmap = bitmap,
            cropRegion = cropRegion,
            format = validated.imageFormat,
            quality = validated.imageQuality,
        ) ?: return failAfterEncodeAttempt(submissionId, UploadFailureReason.IMAGE_ENCODE_FAILED)

        val prepared = encoded.use { ownedEncoded ->
            synchronized(lock) {
                when {
                    closed -> PrepareOutcome.Failed(UploadFailureReason.CLOSED, null)
                    generation != submissionId ->
                        PrepareOutcome.Failed(UploadFailureReason.SUBMISSION_CANCELLED, null)
                    !isNetworkAvailable() -> {
                        activeSubmissionId = 0L
                        activeRequest = null
                        phase = Phase.FAILED
                        ownedWebView?.let { web ->
                            web.settings.blockNetworkLoads = true
                            web.stopLoading()
                        }
                        val nextState = UploadBridgeState.Failed(UploadFailureReason.OFFLINE)
                        currentState = nextState
                        PrepareOutcome.Failed(UploadFailureReason.OFFLINE, nextState)
                    }
                    else -> {
                        val warmOutcome = warmLocked()
                        if (warmOutcome.success && previousParent != null) attachTo(previousParent)
                        val web = ownedWebView
                        val session = cookieSession
                        if (!warmOutcome.success || web == null || session == null) {
                            activeSubmissionId = 0L
                            activeRequest = null
                            phase = Phase.FAILED
                            val nextState = warmOutcome.stateUpdate
                                ?: UploadBridgeState.Failed(UploadFailureReason.WEBVIEW_UNAVAILABLE)
                            currentState = nextState
                            PrepareOutcome.Failed(UploadFailureReason.WEBVIEW_UNAVAILABLE, nextState)
                        } else {
                            val bytes = ownedEncoded.detachBytes()
                            if (bytes == null || bytes.isEmpty()) {
                                activeSubmissionId = 0L
                                activeRequest = null
                                phase = Phase.FAILED
                                val nextState =
                                    UploadBridgeState.Failed(UploadFailureReason.IMAGE_ENCODE_FAILED)
                                currentState = nextState
                                PrepareOutcome.Failed(
                                    UploadFailureReason.IMAGE_ENCODE_FAILED,
                                    nextState,
                                )
                            } else {
                                val registeredBlob = blobStore.register(
                                    submissionId = submissionId,
                                    expectedOrigin = validated.canonicalOrigin,
                                    format = validated.imageFormat,
                                    ownedBytes = bytes,
                                )
                                val bootstrapHtml =
                                    UploadBootstrapHtml.generate(validated, registeredBlob, random)
                                webAssigned = true
                                activeSubmissionId = submissionId
                                activeRequest = validated
                                phase = Phase.BOOTSTRAP_PENDING
                                val bootstrapState = UploadBridgeState.BootstrapPending(
                                    submissionId = submissionId,
                                    originUrl = validated.canonicalOrigin,
                                    endpointUrl = validated.canonicalEndpointUrl,
                                )
                                currentState = bootstrapState
                                PrepareOutcome.Ready(
                                    webView = web,
                                    session = session,
                                    bootstrapHtml = bootstrapHtml,
                                    registeredBlob = registeredBlob,
                                    bootstrapState = bootstrapState,
                                )
                            }
                        }
                    }
                }
            }
        }

        return when (prepared) {
            is PrepareOutcome.Failed -> {
                if (prepared.stateUpdate != null) revokeCookieRequest()
                prepared.stateUpdate?.let(::notifyState)
                UploadSubmissionResult.Failed(prepared.reason)
            }
            is PrepareOutcome.Ready -> {
                notifyState(prepared.bootstrapState)
                val preAuthFailure = synchronized(lock) {
                    when {
                        closed -> UploadFailureReason.CLOSED
                        generation != submissionId ||
                            activeSubmissionId != submissionId ||
                            phase != Phase.BOOTSTRAP_PENDING ||
                            ownedWebView !== prepared.webView -> UploadFailureReason.SUBMISSION_CANCELLED
                        else -> null
                    }
                }
                if (preAuthFailure != null) {
                    return UploadSubmissionResult.Failed(preAuthFailure)
                }
                var immediateFailure: UploadFailureReason? = null
                var dispatched = false
                try {
                    prepared.session.authorize(validated.canonicalOrigin, onDenied = {
                        immediateFailure = UploadFailureReason.LOAD_ERROR
                        failActiveSubmission(submissionId, UploadFailureReason.LOAD_ERROR)
                    }) {
                        val dispatchFailure = synchronized(lock) {
                            when {
                                closed -> return@authorize
                                generation != submissionId ||
                                    activeSubmissionId != submissionId ||
                                    phase != Phase.BOOTSTRAP_PENDING ||
                                    ownedWebView !== prepared.webView -> return@authorize
                                !isNetworkAvailable() -> UploadFailureReason.OFFLINE
                                else -> try {
                                    // Keep validation and WebView dispatch in one critical section so a
                                    // concurrent cancel or replacement cannot invalidate this submission
                                    // between the ownership check and re-enabling network loads.
                                    prepared.webView.stopLoading()
                                    prepared.webView.settings.blockNetworkLoads = false
                                    prepared.webView.onResume()
                                    bootstrapDispatched = true
                                    dispatched = true
                                    prepared.webView.loadDataWithBaseURL(
                                        UploadOriginPolicy.baseUrlForOrigin(validated.canonicalOrigin),
                                        prepared.bootstrapHtml,
                                        "text/html",
                                        "UTF-8",
                                        null,
                                    )
                                    null
                                } catch (_: SecurityException) {
                                    UploadFailureReason.LOAD_ERROR
                                } catch (_: RuntimeException) {
                                    UploadFailureReason.LOAD_ERROR
                                }
                            }
                        }
                        if (dispatchFailure != null) {
                            immediateFailure = dispatchFailure
                            failActiveSubmission(submissionId, dispatchFailure)
                        }
                    }
                } catch (_: RuntimeException) {
                    immediateFailure = UploadFailureReason.LOAD_ERROR
                    failActiveSubmission(submissionId, UploadFailureReason.LOAD_ERROR)
                }
                // authorize may run a cleanup whose owner callbacks close or cancel this bridge
                // without denying the grant; such a submission is gone, not pending.
                val failure = immediateFailure ?: if (dispatched) null else synchronized(lock) {
                    when {
                        closed -> UploadFailureReason.CLOSED
                        generation != submissionId || activeSubmissionId != submissionId -> UploadFailureReason.SUBMISSION_CANCELLED
                        else -> null
                    }
                }
                if (failure != null) {
                    UploadSubmissionResult.Failed(failure)
                } else {
                    if (!dispatched) UploadSubmissionResult.Pending(
                        submissionId, validated.canonicalOrigin, validated.canonicalEndpointUrl, prepared.registeredBlob.byteCount,
                    ) else UploadSubmissionResult.Dispatched(
                        submissionId = submissionId,
                        originUrl = validated.canonicalOrigin,
                        endpointUrl = validated.canonicalEndpointUrl,
                        encodedByteCount = prepared.registeredBlob.byteCount,
                    )
                }
            }
        }
    }

    /** Whether [goBack] has an earlier results page to show. Main thread only. */
    fun canGoBack(): Boolean = backTarget() != null

    /** The page and grant to go back with. Never the upload bootstrap or the multipart POST. */
    private fun backTarget(): Pair<WebView, CookieSessionManager.Session>? {
        val (web, request, session) = synchronized(lock) {
            if (closed || phase != Phase.SUBMITTED) return null
            Triple(ownedWebView ?: return null, activeRequest ?: return null, cookieSession ?: return null)
        }
        if (!session.allowed || !web.canGoBack()) return null
        val history = web.copyBackForwardList()
        val previous = history.getItemAtIndex(history.currentIndex - 1) ?: return null
        return if (resultsPage(previous.url, request) == null) null else web to session
    }

    /** Never navigate back into the upload bootstrap or the multipart POST. Main thread only. */
    fun goBack(): Boolean {
        val (web, session) = backTarget() ?: return false
        session.noteInteraction() // Expiry can revoke the submission.
        synchronized(lock) {
            if (closed || phase != Phase.SUBMITTED || ownedWebView !== web ||
                cookieSession !== session || !session.allowed) return false
        }
        web.goBack()
        return true
    }

    /** Whether the owned results page can scroll up. Main thread only. */
    fun canScrollPageUp(): Boolean {
        val web = synchronized(lock) { if (closed) null else ownedWebView } ?: return false
        return web.canScrollVertically(-1)
    }

    /** Attaches the hardened owned [WebView] to [parent] when available and active. */
    fun attachTo(parent: ViewGroup): Boolean {
        val web = synchronized(lock) {
            if (closed || phase == Phase.FAILED) null else ownedWebView
        } ?: return false
        if (web.parent !== parent) {
            (web.parent as? ViewGroup)?.removeView(web)
            parent.addView(
                web,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        return true
    }

    /**
     * Cancels any in-flight upload bootstrap or active navigation, zeroes all pending and
     * streaming image buffers in RAM, blocks network loads, and resets state to [UploadBridgeState.Idle].
     */
    fun cancelActiveSubmission() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "cancelActiveSubmission requires the main thread" }
        var nextState: UploadBridgeState? = null
        synchronized(lock) {
            if (closed) return
            generation++
            activeSubmissionId = 0L
            activeRequest = null
            phase = Phase.IDLE
            bootstrapDispatched = false
            ownedWebView?.let { web ->
                web.settings.blockNetworkLoads = true
                web.stopLoading()
            }
            blobStore.scrubAll()
            nextState = UploadBridgeState.Idle
            currentState = nextState
        }
        if (nextState != null) revokeCookieRequest()
        nextState?.let(::notifyState)
    }

    /**
     * Terminal teardown matching session hide/destroy: zeroes all RAM buffers, blocks network
     * loads, clears WebView history/cache/form data, and destroys the owned [WebView].
     */
    override fun close() {
        val webToRelease: WebView?
        val sessionToClose: CookieSessionManager.Session?
        synchronized(lock) {
            if (closed) return
            closed = true
            generation++
            activeSubmissionId = 0L
            activeRequest = null
            phase = Phase.FAILED
            bootstrapDispatched = false
            webToRelease = ownedWebView
            ownedWebView = null
            sessionToClose = cookieSession
            cookieSession = null
            currentState = UploadBridgeState.Closed
        }
        blobStore.scrubAll()
        // Revoke ownership and scrub bytes immediately, but CookieManager and WebView teardown
        // must run on the main thread even when a worker initiates close.
        val teardown = Runnable {
            try {
                if (sessionToClose != null) sessionToClose.close() else cookieSessionManager().onHide()
            } catch (_: RuntimeException) {
                // Buffers are already scrubbed; provider failure cannot prevent WebView teardown.
            } finally {
                try { webToRelease?.let(UploadWebViewHardening::release) }
                finally { notifyState(UploadBridgeState.Closed) }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) teardown.run()
        else Handler(Looper.getMainLooper()).post(teardown)
    }

    internal fun inspectWebView(inspect: (WebView?) -> Unit) {
        val web = synchronized(lock) { ownedWebView }
        inspect(web)
    }

    internal fun hasActiveBlob(): Boolean = blobStore.hasActiveBlob()

    internal fun activeStreamCount(): Int = blobStore.activeStreamCount()

    internal fun handleInterceptRequest(request: WebResourceRequest?): WebResourceResponse? {
        if (cookieSession?.allowed != true) {
            return blobStore.blockedBlobResponse()
        }
        when (val blobOutcome = blobStore.intercept(request)) {
            is BlobInterceptOutcome.Blocked -> return blobOutcome.response
            is BlobInterceptOutcome.Served -> {
                val allowed = synchronized(lock) {
                    !closed &&
                        phase == Phase.BOOTSTRAP_PENDING &&
                        activeSubmissionId == blobOutcome.submissionId
                }
                if (!allowed) {
                    blobOutcome.response.data?.close()
                    return blobStore.blockedBlobResponse()
                }
                return blobOutcome.response
            }
            BlobInterceptOutcome.NotBlobRequest -> Unit
        }

        if (request == null) return blobStore.blockedBlobResponse()
        if (handleBootstrapFailureSignal(request)) return blobStore.blockedBlobResponse()

        var submittedState: UploadBridgeState? = null
        val allowed = synchronized(lock) {
            val req = activeRequest
            if (closed || req == null) {
                false
            } else {
                when (phase) {
                    Phase.IDLE, Phase.FAILED -> false
                    Phase.BOOTSTRAP_PENDING -> {
                        if (isBootstrapDocumentRequest(request) && !bootstrapDocumentRequestConsumed) {
                            bootstrapDocumentRequestConsumed = true
                            true
                        } else if (UploadOriginPolicy.isExactEndpointPost(request, req)) {
                            phase = Phase.SUBMITTED
                            blobStore.scrubPendingOnly()
                            val next = UploadBridgeState.Submitted(
                                submissionId = activeSubmissionId,
                                originUrl = req.canonicalOrigin,
                                endpointUrl = req.canonicalEndpointUrl,
                            )
                            currentState = next
                            submittedState = next
                            true
                        } else {
                            false
                        }
                    }
                    Phase.SUBMITTED -> {
                        if (request.isForMainFrame) {
                            UploadOriginPolicy.isAllowedMainFrameNavigation(request.url, req.effectiveAllowedOrigins)
                        } else {
                            UploadOriginPolicy.isAllowedHttpsSubresource(request.url)
                        }
                    }
                }
            }
        }
        submittedState?.let(::notifyState)
        return if (allowed) null else blobStore.blockedBlobResponse()
    }

    internal fun handleOverrideUrlLoading(request: WebResourceRequest?): Boolean {
        if (cookieSession?.allowed != true) {
            return true
        }
        if (request == null || UploadOriginPolicy.isInternalBlobUrl(request.url)) {
            return true
        }

        if (handleBootstrapFailureSignal(request)) return true

        var externalUriToLaunch: Uri? = null
        var allowedUriToCheck: Uri? = null
        val shouldOverride = synchronized(lock) {
            val req = activeRequest
            if (closed || req == null) {
                true
            } else {
                when (phase) {
                    Phase.IDLE, Phase.FAILED -> true
                    Phase.BOOTSTRAP_PENDING -> {
                        !UploadOriginPolicy.isExactEndpointPost(request, req)
                    }
                    Phase.SUBMITTED -> {
                        if (request.isForMainFrame) {
                            val isAllowed = UploadOriginPolicy.isAllowedMainFrameNavigation(
                                request.url,
                                req.effectiveAllowedOrigins,
                            )
                            if (isAllowed) {
                                // Only a clicked GET link can be handed to the browser, which opens it as GET.
                                if (request.hasGesture() && !request.isRedirect && request.method == "GET") {
                                    allowedUriToCheck = request.url
                                }
                                false
                            } else {
                                val scheme = request.url.scheme
                                val isWebLink = scheme == "https" || scheme == "http"
                                if (request.hasGesture() &&
                                    !request.isRedirect &&
                                    request.method == "GET" &&
                                    isWebLink
                                ) {
                                    externalUriToLaunch = request.url
                                }
                                true
                            }
                        } else {
                            !UploadOriginPolicy.isAllowedHttpsSubresource(request.url)
                        }
                    }
                }
            }
        }

        if (allowedUriToCheck != null && onAllowedNavigation?.invoke(allowedUriToCheck) == true) {
            return true
        }
        externalUriToLaunch?.let { uri ->
            onExternalNavigation?.invoke(uri)
        }
        return shouldOverride
    }

    private fun handleBootstrapFailureSignal(request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame || request.method != "GET") return false
        val submissionId = synchronized(lock) {
            val req = activeRequest ?: return false
            if (request.url.toString() != req.canonicalOrigin + UploadBootstrapHtml.UPLOAD_FAILURE_PATH) return false
            activeSubmissionId
        }
        val fail = Runnable { failActiveSubmission(submissionId, UploadFailureReason.LOAD_ERROR) }
        if (Looper.myLooper() === ownerHandler.looper) fail.run() else ownerHandler.post(fail)
        return true
    }

    internal fun handleReceivedError(
        request: WebResourceRequest?,
        errorCode: Int = WebViewClient.ERROR_UNKNOWN,
    ) {
        if (request?.isForMainFrame != true) return
        val reason = UploadFailureReason.ofPageError(errorCode, isNetworkAvailable())

        var nextState: UploadBridgeState? = null
        synchronized(lock) {
            val req = activeRequest ?: return
            if (closed || (phase != Phase.BOOTSTRAP_PENDING && phase != Phase.SUBMITTED)) return
            val matchesSubmittedScope = UploadOriginPolicy.isAllowedMainFrameNavigation(
                request.url,
                req.effectiveAllowedOrigins,
            ) || UploadOriginPolicy.isInternalBlobUrl(request.url)
            if (!matchesSubmittedScope) return

            generation++
            activeSubmissionId = 0L
            activeRequest = null
            phase = Phase.FAILED
            bootstrapDispatched = false
            ownedWebView?.let { web ->
                web.settings.blockNetworkLoads = true
                web.stopLoading()
            }
            nextState = UploadBridgeState.Failed(reason)
            currentState = nextState
        }
        if (nextState != null) {
            revokeCookieRequest()
            blobStore.scrubAll()
            notifyState(nextState)
        }
    }

    private fun warmLocked(): WarmResult {
        if (ownedWebView != null && cookieSession != null) {
            return WarmResult(success = true, stateUpdate = null)
        }
        var createdWeb: WebView? = null
        return try {
            val web = createWebView()
            createdWeb = web
            ownerHandler = Handler(requireNotNull(Looper.myLooper()))
            UploadWebViewHardening.harden(web)
            web.webViewClient = BridgeWebViewClient()
            web.setOnTouchListener { _, event ->
                if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN && ownedWebView === web) {
                    val session = cookieSession
                    session?.noteInteraction()
                    session?.allowed != true // Consume the touch if expiry revoked/destroyed its page.
                } else false
            }
            ownedWebView = web
            cookieSession = cookieSessionManager().register(
                block = {
                    val interrupted = synchronized(lock) {
                        if (!closed && ownedWebView === web) {
                            web.settings.blockNetworkLoads = true
                            web.stopLoading()
                            if (phase == Phase.BOOTSTRAP_PENDING && bootstrapDispatched) activeSubmissionId else 0L
                        } else 0L
                    }
                    if (interrupted != 0L) failActiveSubmission(interrupted, UploadFailureReason.LOAD_ERROR)
                },
                clearCache = {
                    if (synchronized(lock) { !closed && ownedWebView === web }) web.clearCache(true)
                },
                unblock = {
                    val active = synchronized(lock) {
                        if (!closed && ownedWebView === web && phase == Phase.SUBMITTED) activeSubmissionId else 0L
                    }
                    if (active != 0L) {
                        if (!isNetworkAvailable()) failActiveSubmission(active, UploadFailureReason.OFFLINE)
                        else try { web.settings.blockNetworkLoads = false }
                        catch (_: RuntimeException) { failActiveSubmission(active, UploadFailureReason.LOAD_ERROR) }
                    }
                },
                onRevoke = {
                    var nextState: UploadBridgeState? = null
                    synchronized(lock) {
                        if (closed || ownedWebView !== web) return@register
                        generation++
                        activeSubmissionId = 0L
                        activeRequest = null
                        phase = Phase.IDLE
                        bootstrapDispatched = false
                        web.settings.blockNetworkLoads = true
                        web.stopLoading()
                        blobStore.scrubAll()
                        nextState = UploadBridgeState.Idle
                        currentState = nextState
                    }
                    if (nextState != null) revokeCookieRequest()
                    nextState?.let(::notifyState)
                },
            )
            WarmResult(success = true, stateUpdate = null)
        } catch (_: RuntimeException) {
            val failedSession = cookieSession
            cookieSession = null
            ownedWebView = null
            try { failedSession?.close() } catch (_: RuntimeException) { }
            finally { createdWeb?.let(UploadWebViewHardening::release) }
            phase = Phase.FAILED
            val failed = UploadBridgeState.Failed(UploadFailureReason.WEBVIEW_UNAVAILABLE)
            currentState = failed
            WarmResult(success = false, stateUpdate = failed)
        }
    }

    /**
     * Android 17 Chromium asks shouldInterceptRequest about the `data:` document produced by
     * loadDataWithBaseURL before it renders the app-authored bootstrap. Let that one top-level
     * HTML document through without decoding or inspecting its payload; all later data documents
     * and all subframe data loads remain blocked.
     */
    private fun isBootstrapDocumentRequest(request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame || request.isRedirect || request.method != "GET") return false
        val uri = request.url
        if (uri.scheme != "data") return false
        val metadata = uri.schemeSpecificPart.substringBefore(',', missingDelimiterValue = "")
        return metadata.substringBefore(';').equals("text/html", ignoreCase = true)
    }

    private fun failInvalidRequest(reason: UploadFailureReason): UploadSubmissionResult.Failed {
        var nextState: UploadBridgeState? = null
        synchronized(lock) {
            if (closed) return UploadSubmissionResult.Failed(UploadFailureReason.CLOSED)
            generation++
            activeSubmissionId = 0L
            activeRequest = null
            phase = Phase.FAILED
            bootstrapDispatched = false
            ownedWebView?.let { web ->
                web.settings.blockNetworkLoads = true
                web.stopLoading()
            }
            nextState = UploadBridgeState.Failed(reason)
            currentState = nextState
        }
        blobStore.scrubAll()
        if (nextState != null) revokeCookieRequest()
        nextState?.let(::notifyState)
        return UploadSubmissionResult.Failed(reason)
    }

    private fun failAfterEncodeAttempt(
        submissionId: Long,
        reason: UploadFailureReason,
    ): UploadSubmissionResult.Failed {
        var resultReason = reason
        var nextState: UploadBridgeState? = null
        synchronized(lock) {
            if (closed) {
                resultReason = UploadFailureReason.CLOSED
            } else if (generation != submissionId) {
                resultReason = UploadFailureReason.SUBMISSION_CANCELLED
            } else {
                activeSubmissionId = 0L
                activeRequest = null
                phase = Phase.FAILED
                bootstrapDispatched = false
                ownedWebView?.let { web ->
                    web.settings.blockNetworkLoads = true
                    web.stopLoading()
                }
                val failed = UploadBridgeState.Failed(reason)
                currentState = failed
                nextState = failed
            }
        }
        if (nextState != null) revokeCookieRequest()
        nextState?.let(::notifyState)
        return UploadSubmissionResult.Failed(resultReason)
    }

    private fun failActiveSubmission(submissionId: Long, reason: UploadFailureReason) {
        var nextState: UploadBridgeState? = null
        synchronized(lock) {
            if (closed || activeSubmissionId != submissionId) return
            generation++
            activeSubmissionId = 0L
            activeRequest = null
            phase = Phase.FAILED
            bootstrapDispatched = false
            ownedWebView?.let { web ->
                web.settings.blockNetworkLoads = true
                web.stopLoading()
            }
            nextState = UploadBridgeState.Failed(reason)
            currentState = nextState
        }
        blobStore.scrubAll()
        if (nextState != null) revokeCookieRequest()
        nextState?.let(::notifyState)
    }

    private fun revokeCookieRequest() {
        val session = synchronized(lock) { cookieSession }
        session?.revokeRequest()
    }

    private fun notifyState(state: UploadBridgeState) {
        val listener = onStateChanged ?: return
        val version = synchronized(lock) { generation }
        val deliver = Runnable {
            if (synchronized(lock) { currentState === state && generation == version }) listener(state)
        }
        val handler = ownerHandler
        if (Looper.myLooper() === handler.looper) deliver.run() else handler.post(deliver)
    }

    private inner class BridgeWebViewClient : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?,
        ): WebResourceResponse? = synchronized(lock) {
            if (view == null || view !== ownedWebView) blobStore.blockedBlobResponse()
            else handleInterceptRequest(request)
        }

        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?,
        ): Boolean = synchronized(lock) {
            view == null || view !== ownedWebView || handleOverrideUrlLoading(request)
        }

        override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
            val page = synchronized(lock) {
                val req = activeRequest
                if (view == null || view !== ownedWebView || closed || phase != Phase.SUBMITTED || req == null) return
                resultsPage(url, req)
            }
            onResultsPage?.invoke(page)
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?,
        ) {
            synchronized(lock) {
                if (view != null && view === ownedWebView) {
                    handleReceivedError(request, error?.errorCode ?: ERROR_UNKNOWN)
                }
            }
        }
    }

    /** A page the browser can reopen: an allowed origin, but not the bootstrap or the POST endpoint. */
    private fun resultsPage(url: String?, req: ValidatedUploadRequest): Uri? {
        val uri = Uri.parse(url ?: return null)
        if (!UploadOriginPolicy.isAllowedMainFrameNavigation(uri, req.effectiveAllowedOrigins)) return null
        val page = UploadOriginPolicy.canonicalizeEndpoint(url, UploadOriginPolicy.extractCanonicalOrigin(uri) ?: return null)
        return uri.takeUnless {
            page == req.canonicalEndpointUrl || page == UploadOriginPolicy.baseUrlForOrigin(req.canonicalOrigin)
        }
    }

    private data class WarmResult(
        val success: Boolean,
        val stateUpdate: UploadBridgeState?,
    )

    private sealed interface PrepareOutcome {
        data class Failed(
            val reason: UploadFailureReason,
            val stateUpdate: UploadBridgeState?,
        ) : PrepareOutcome

        data class Ready(
            val webView: WebView,
            val session: CookieSessionManager.Session,
            val bootstrapHtml: String,
            val registeredBlob: RegisteredUploadBlob,
            val bootstrapState: UploadBridgeState,
        ) : PrepareOutcome
    }
}
