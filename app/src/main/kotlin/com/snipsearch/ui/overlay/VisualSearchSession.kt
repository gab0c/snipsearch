package com.snipsearch.ui.overlay

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.Toast
import com.snipsearch.R
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.snipsearch.search.CookieSessionManager
import com.snipsearch.search.BuiltInProviders
import com.snipsearch.search.DefaultUploadImageEncoder
import com.snipsearch.search.SearchProviderConfig
import com.snipsearch.search.UploadBridgeState
import com.snipsearch.search.UploadEncodedImage
import com.snipsearch.search.UploadFailureReason
import com.snipsearch.search.UploadFormRequest
import com.snipsearch.search.UploadImageFormat
import com.snipsearch.search.UploadProtocol
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.search.UploadImageEncoder
import com.snipsearch.search.UploadNetworkCheck
import com.snipsearch.search.UploadSubmissionResult
import com.snipsearch.search.WebViewFormUploadBridge
import com.snipsearch.search.bingImageEndpoint
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Borrows only the locked crop from OverlayScreen; never retains the uncropped screenshot or
 * extracted text. All state updates run on the main thread.
 *
 * Cookie policy integration note: stateless cookie pre-seeding (e.g. Google `SOCS`) and
 * strict/TTL/clear-session management belong to `CookieSessionManager` through the bridge;
 * this session does not write to `CookieManager` directly.
 */
internal class VisualSearchSession(
    private val context: Context,
    private val cookies: CookieSessionManager = CookieSessionManager.get(context),
    private val online: () -> Boolean = { UploadNetworkCheck.hasInternetCapability(context) },
    private val encodeExecutor: Executor = DEFAULT_ENCODE_EXECUTOR,
    private val backgroundEncoder: UploadImageEncoder = DefaultUploadImageEncoder(),
    private val onDismiss: () -> Unit = {},
    bridgeFactory: (((UploadBridgeState) -> Unit) -> WebViewFormUploadBridge)? = null,
) : AutoCloseable {
    enum class Phase { IDLE, PREPARING, RESULTS, OFFLINE, UNREACHABLE, TIMED_OUT, ERROR, CLEARED, CLOSED }

    var phase by mutableStateOf(Phase.IDLE); private set
    var isBridgeSubmitting by mutableStateOf(false); private set
    /** The engine this search uses, as the overlay names it. */
    val engineName: String get() = provider?.let { SearchEngine.of(it).label }.orEmpty()
    val isLens get() = provider == BuiltInProviders.GOOGLE_LENS
    /** Marks a committed result. A Lens URL is session-bound and must never be launched. */
    var resultsPage by mutableStateOf<Uri?>(null); private set
    /** Includes consent and CAPTCHA pages, even when they offer no browser button. */
    var pageCommitted by mutableStateOf(false); private set

    private var crop: Bitmap? = null
    private var provider: SearchProviderConfig.BrowserFormVisualProvider? = null
    private var generation = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stagedEncoder = StagedUploadImageEncoder()
    private var pendingEncoding: EncodingCrop? = null

    private val bridge = bridgeFactory?.invoke(::onBridgeState) ?: WebViewFormUploadBridge(
        context,
        isNetworkAvailable = online,
        imageEncoder = stagedEncoder,
        cookieSessionManager = { cookies },
        onExternalNavigation = { uri -> handleAllowedNavigation(uri) || scheduleBrowserHandoff(uri) },
        onAllowedNavigation = ::handleAllowedNavigation,
        onStateChanged = ::onBridgeState,
        onResultsPage = ::showResultsPage,
    )

    private val preparationSession = cookies.register({}, {}, onRevoke = ::handleGlobalClear, preparationOnly = true)
    val canClearSession: Boolean get() = isOpen && !cookies.busy
    val clearingSession: Boolean get() = cookies.busy
    val clearFailed: Boolean get() = cookies.clearFailed
    fun clearSession(onComplete: (Boolean) -> Unit = {}) { if (isOpen) cookies.clearSession(onComplete) }

    val isOpen get() = phase != Phase.IDLE && phase != Phase.CLOSED

    /** The sheet explains a problem instead of showing results; only a tap searches again. */
    val failed get() = when (phase) {
        Phase.OFFLINE, Phase.UNREACHABLE, Phase.TIMED_OUT, Phase.ERROR, Phase.CLEARED -> true
        else -> false
    }

    /**
     * Called only by the explicit crop Search action. Ownership remains with the overlay. [engine]
     * applies to this search and its retries; without one the engine chosen in Settings is used.
     */
    fun begin(lockedCrop: Bitmap, engine: SearchProviderConfig.BrowserFormVisualProvider? = null) {
        if (phase == Phase.CLOSED) return
        cancel()
        crop = lockedCrop
        provider = engine ?: chosenProvider()
        request()
    }

    private fun chosenProvider(): SearchProviderConfig.BrowserFormVisualProvider? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val id = try {
            prefs.getString(KEY_PROVIDER_ID, DEFAULT_PROVIDER_ID) ?: DEFAULT_PROVIDER_ID
        } catch (_: ClassCastException) {
            DEFAULT_PROVIDER_ID
        }
        return (BuiltInProviders.byId(id)?.config as? SearchProviderConfig.BrowserFormVisualProvider)
            ?: (BuiltInProviders.byId(DEFAULT_PROVIDER_ID)?.config as? SearchProviderConfig.BrowserFormVisualProvider)
    }

    fun retry() {
        if (!failed) return
        request()
    }

    private fun request() {
        generation++
        // A local replacement must not be mistaken for global revocation by the Idle callback.
        phase = Phase.IDLE
        pageCommitted = false
        bridge.cancelActiveSubmission()
        isBridgeSubmitting = false
        when {
            provider == null -> phase = Phase.ERROR
            !online() -> phase = Phase.OFFLINE
            else -> upload()
        }
    }

    private fun upload() {
        val selected = provider ?: return
        val origin = selected.originUrl ?: run { phase = Phase.ERROR; return }
        val image = crop ?: return
        val protocol = when (selected.id) {
            "bing-visual" -> UploadProtocol.BING_IMAGE_UPLOAD
            "yandex-images" -> UploadProtocol.YANDEX_IMAGE_DOWNLOAD
            else -> UploadProtocol.MULTIPART_FILE
        }
        val imageFormat = if (protocol == UploadProtocol.MULTIPART_FILE) DEFAULT_UPLOAD_FORMAT else UploadImageFormat.PNG
        if (image.isRecycled) {
            phase = Phase.ERROR
            return
        }
        if (!online()) {
            phase = Phase.OFFLINE
            return
        }
        phase = Phase.PREPARING
        val ticket = generation
        encodeCrop(image, imageFormat) { readyEncoded ->
            if (!online() || readyEncoded == null) {
                readyEncoded?.close()
                phase = if (!online()) Phase.OFFLINE else Phase.ERROR
                return@encodeCrop
            }
            stagedEncoder.stage(readyEncoded)
            val result = try {
                bridge.submit(UploadFormRequest(
                    originUrl = origin,
                    uploadEndpointUrl = if (protocol == UploadProtocol.BING_IMAGE_UPLOAD) {
                        bingImageEndpoint(selected.uploadEndpointUrl, readyEncoded)
                    } else selected.uploadEndpointUrl,
                    fileFormFieldName = selected.fileFormFieldName,
                    extraFormFields = selected.extraFormFields,
                    // Only the crop is uploaded; no text accompanies it.
                    imageFormat = imageFormat,
                    protocol = protocol,
                    imageQuality = DEFAULT_UPLOAD_QUALITY,
                    allowedNavigationOrigins = if (selected.id == "google-lens") GOOGLE_ORIGINS else emptySet(),
                ), image)
            } catch (_: RuntimeException) {
                if (generation == ticket) {
                    isBridgeSubmitting = false
                    phase = Phase.ERROR
                }
                bridge.cancelActiveSubmission()
                return@encodeCrop
            } finally { stagedEncoder.consumeUnstaged()?.close() }
            // Synchronous WebView failure/cancellation can change generation during submit.
            if (generation != ticket || phase != Phase.PREPARING) return@encodeCrop
            when (result) {
                is UploadSubmissionResult.Pending, is UploadSubmissionResult.Dispatched -> {
                    phase = Phase.RESULTS
                }
                is UploadSubmissionResult.Failed -> {
                    isBridgeSubmitting = false
                    phase = phaseOf(result.reason)
                }
            }
        }
    }

    /** Re-submit only the original locked crop, after the user taps Search again in browser. */
    fun openLensInBrowser(onOpened: () -> Unit) {
        val image = crop ?: return
        val page = resultsPage ?: return
        if (!isLens || phase != Phase.RESULTS || pendingEncoding != null || image.isRecycled) return
        if (!online()) {
            Toast.makeText(context, R.string.visual_offline, Toast.LENGTH_SHORT).show()
            return
        }
        encodeCrop(image, DEFAULT_UPLOAD_FORMAT) { encoded ->
            encoded.use {
                if (phase != Phase.RESULTS || resultsPage != page) return@encodeCrop
                if (!online()) {
                    Toast.makeText(context, R.string.visual_offline, Toast.LENGTH_SHORT).show()
                    return@encodeCrop
                }
                val bytes = encoded?.detachBytes()
                if (bytes != null && LensBrowserHandoff.launch(context, bytes)) onOpened()
                else Toast.makeText(context, R.string.overlay_no_action_app, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** A worker owns its private copy until it finishes, even if the session ends first. */
    private fun encodeCrop(image: Bitmap, imageFormat: UploadImageFormat, onEncoded: (UploadEncodedImage?) -> Unit) {
        val ownedCopy = try { image.copy(Bitmap.Config.ARGB_8888, true) }
        catch (_: RuntimeException) { null }
        catch (_: OutOfMemoryError) { null }
        if (ownedCopy == null) return onEncoded(null)
        val work = EncodingCrop(ownedCopy)
        pendingEncoding?.close()
        pendingEncoding = work
        val ticket = generation
        try {
            encodeExecutor.execute {
                val working = work.acquire()
                var encoded: UploadEncodedImage? = null
                try {
                    if (working != null) encoded = backgroundEncoder.encode(
                        working, null, imageFormat, DEFAULT_UPLOAD_QUALITY,
                    )
                } catch (_: RuntimeException) {
                    encoded?.close()
                    encoded = null
                } catch (_: OutOfMemoryError) {
                    encoded?.close()
                    encoded = null
                } finally {
                    working?.scrubVisualCopy()
                    work.finished()
                }
                val readyEncoded = encoded
                runOnMain {
                    if (pendingEncoding === work) pendingEncoding = null
                    if (generation != ticket || image.isRecycled) {
                        readyEncoded?.close()
                        return@runOnMain
                    }
                    onEncoded(readyEncoded)
                }
            }
        } catch (_: RuntimeException) {
            work.close()
            if (pendingEncoding === work) pendingEncoding = null
            if (generation == ticket) onEncoded(null)
        }
    }

    private fun onBridgeState(state: UploadBridgeState) {
        runOnMain {
            if (!isOpen || phase == Phase.CLEARED) return@runOnMain
            when (state) {
                is UploadBridgeState.BootstrapPending -> isBridgeSubmitting = true
                is UploadBridgeState.Submitted -> isBridgeSubmitting = false
                is UploadBridgeState.Failed -> {
                    isBridgeSubmitting = false
                    resultsPage = null
                    generation++
                    phase = phaseOf(state.reason)
                    pendingEncoding?.close()
                    pendingEncoding = null
                    bridge.cancelActiveSubmission()
                }
                is UploadBridgeState.Idle -> if (phase == Phase.RESULTS || phase == Phase.PREPARING) handleGlobalClear()
                else -> Unit
            }
        }
    }

    private fun phaseOf(reason: UploadFailureReason) = when (reason) {
        UploadFailureReason.OFFLINE -> Phase.OFFLINE
        UploadFailureReason.UNREACHABLE -> Phase.UNREACHABLE
        UploadFailureReason.TIMEOUT -> Phase.TIMED_OUT
        else -> Phase.ERROR
    }

    private fun handleGlobalClear() {
        runOnMain {
            if (!isOpen || phase == Phase.CLEARED) return@runOnMain
            generation++
            pendingEncoding?.close()
            pendingEncoding = null
            stagedEncoder.consumeUnstaged()?.close()
            isBridgeSubmitting = false
            resultsPage = null
            phase = Phase.CLEARED
            bridge.cancelActiveSubmission()
        }
    }

    internal fun handleAllowedNavigation(uri: Uri): Boolean {
        if (provider?.id != "google-lens") return false
        val wrapper = TextSearchPolicy.visualGoogleWrapper(uri) ?: return false
        wrapper.browserTarget?.let(::scheduleBrowserHandoff)
        return true
    }

    private fun scheduleBrowserHandoff(uri: Uri): Boolean {
        if (phase != Phase.RESULTS || !TextSearchPolicy.isSafeBrowserLink(uri)) return false
        val ticket = generation
        // SessionActivityContext can hide on startActivity itself. Defer the whole
        // handoff, not only onDismiss, until WebView's navigation callback returns.
        return mainHandler.post {
            if (generation != ticket || phase != Phase.RESULTS) return@post
            if (BrowserLinkLauncher.open(context, uri)) onDismiss()
        }
    }

    internal fun showResultsPage(page: Uri?) {
        if (phase != Phase.RESULTS) return
        pageCommitted = true
        // Consent, CAPTCHA and the upload endpoint are not result pages.
        resultsPage = page?.takeIf {
            !isLens || (it.scheme == "https" && it.encodedAuthority == "www.google.com" &&
                it.encodedPath == "/search" && !it.getQueryParameter("vsrid").isNullOrBlank())
        }
    }

    fun attachTo(parent: ViewGroup) {
        if (phase == Phase.RESULTS) bridge.attachTo(parent)
    }

    fun canGoBack(): Boolean = phase == Phase.RESULTS && bridge.canGoBack()
    fun goBack(): Boolean = phase == Phase.RESULTS && bridge.goBack()

    /** Whether the results page can scroll up, so a downward drag belongs to the page. */
    fun canScrollPageUp(): Boolean = phase == Phase.RESULTS && bridge.canScrollPageUp()

    fun cancel() {
        if (phase == Phase.CLOSED) return
        generation++
        pendingEncoding?.close()
        pendingEncoding = null
        // Leave queued completions in place so stale encoded buffers are closed by their owner.
        stagedEncoder.consumeUnstaged()?.close()
        phase = Phase.IDLE
        isBridgeSubmitting = false
        resultsPage = null
        crop = null
        provider = null
        bridge.cancelActiveSubmission()
    }

    override fun close() {
        if (phase == Phase.CLOSED) return
        cancel()
        phase = Phase.CLOSED
        try { bridge.close() } finally { preparationSession.close() }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private class EncodingCrop(private var bitmap: Bitmap?) : AutoCloseable {
        private var claimed = false
        private var closed = false
        @Synchronized fun acquire(): Bitmap? {
            if (closed || claimed) return null
            claimed = true
            return bitmap
        }
        @Synchronized fun finished() { closed = true; bitmap = null }
        override fun close() {
            val release = synchronized(this) {
                closed = true
                if (claimed) null else bitmap.also { bitmap = null }
            }
            release?.scrubVisualCopy()
        }
    }

    private class StagedUploadImageEncoder : UploadImageEncoder {
        private var staged: UploadEncodedImage? = null

        fun stage(encoded: UploadEncodedImage) {
            staged?.close()
            staged = encoded
        }

        fun consumeUnstaged(): UploadEncodedImage? {
            val current = staged
            staged = null
            return current
        }

        override fun encode(
            bitmap: Bitmap,
            cropRegion: PixelRegion?,
            format: UploadImageFormat,
            quality: Int,
        ): UploadEncodedImage? {
            return consumeUnstaged()
        }
    }

    companion object {
        private const val PREFS_NAME = "snipsearch_settings"
        private const val KEY_PROVIDER_ID = "default_visual_provider_id"
        private const val DEFAULT_PROVIDER_ID = "google-lens"
        private val DEFAULT_UPLOAD_FORMAT = UploadImageFormat.WEBP_LOSSY
        private const val DEFAULT_UPLOAD_QUALITY = 85

        private val DEFAULT_ENCODE_EXECUTOR: Executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "snipsearch-visual-encode").apply { isDaemon = true }
        }

        private val GOOGLE_ORIGINS = setOf(
            "https://lens.google.com",
            "https://www.google.com",
            "https://consent.google.com",
            "https://sorry.google.com",
        )
    }
}

private fun Bitmap.scrubVisualCopy() {
    if (!isRecycled) {
        if (isMutable) eraseColor(android.graphics.Color.TRANSPARENT)
        recycle()
    }
}
