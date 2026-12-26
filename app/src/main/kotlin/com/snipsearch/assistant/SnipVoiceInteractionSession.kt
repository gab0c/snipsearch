package com.snipsearch.assistant

import android.app.assist.AssistStructure
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.voice.VoiceInteractionSession
import android.util.Log
import android.view.Display
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
import android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
import android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
import android.view.accessibility.AccessibilityManager
import android.webkit.WebView
import android.widget.TextView
import android.widget.Toast
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.doOnPreDraw
import com.snipsearch.R
import com.snipsearch.extraction.OcrTiming
import com.snipsearch.extraction.ocr.OcrCoordinator
import com.snipsearch.extraction.ocr.SessionOcrRunner
import com.snipsearch.security.MemoryScrubber
import com.snipsearch.security.SessionMemory
import com.snipsearch.ui.overlay.OverlayBackGesture
import com.snipsearch.ui.overlay.OverlayMotion
import com.snipsearch.ui.overlay.OverlayMotionHost
import com.snipsearch.ui.overlay.OverlayScreen
import com.snipsearch.ui.settings.CaptureTimeoutHelp
import com.snipsearch.ui.settings.ScreenAccessHelp
import com.snipsearch.ui.settings.launchSettings
import com.snipsearch.ui.theme.SnipTheme
import kotlin.math.roundToInt

/**
 * Assistant session: capture, routing, and the state of the screens the user sees.
 *
 * The session never shows its own window, which Android stacks above the notification
 * shade. [OverlayActivity] shows its screens instead. The session starts the activity
 * as soon as a show needs a screen, while the capture is still arriving, and draws into
 * it once it is attached.
 *
 * A show that already asked for a screenshot displays it. A show that arrived
 * without [SHOW_WITH_SCREENSHOT] requests the capture afterwards.
 * Android 17 still strips that follow-up request unless the app is the foreground
 * UID, which is why the tile goes through [TileCaptureActivity]. A refused
 * screenshot that arrived first is remembered by [SessionController] and is not
 * waited on.
 */
class SnipVoiceInteractionSession @VisibleForTesting internal constructor(
    context: Context,
    private val policy: PowerButtonPolicy,
    private val ocrRunner: SessionOcrRunner,
) : VoiceInteractionSession(context), OverlayActivity.Host {
    constructor(context: Context, policy: PowerButtonPolicy = PowerButtonPolicy()) :
        this(context, policy, SessionOcrRunner(OcrCoordinator(context.applicationContext ?: context)))

    private val mainHandler = Handler(Looper.getMainLooper())
    private val memory = SessionMemory()
    private val controller = SessionController(
        memory = memory,
        beforeScrub = ::clearOverlay,
        policy = policy,
        noticeVisibleMs = ::protectedNoticeMillis,
    )
    private val timeoutRunnable = Runnable { apply(controller.onCaptureTimeout(), showGeneration) }
    private val hideRunnable = Runnable { hide() }
    // Hides a closing overlay whose fade never finishes; cleared with the overlay.
    private val exitFallback = Runnable { hide() }

    // The activity that shows this session's screens, the launch it is waiting for (0 for
    // none), and the screen it should show.
    private var activity: OverlayActivity? = null
    private var pendingLaunch = 0
    private var screen = SessionController.Ui.HIDDEN
    // The current show came while the overlay was up; see onShow.
    private var keepOverlay = false
    // Whether the latest capture's status bar is light; null until one is measured.
    private var lightStatusBar: Boolean? = null

    private var rootLayout: SessionRootLayout? = null
    private var composeView: ComposeView? = null
    private var searchResultsVisible = false
    private val pageFocus = ViewTreeObserver.OnGlobalFocusChangeListener { _, focused ->
        if (searchResultsVisible && focused is WebView) setPageInputEnabled(true)
    }
    private val overlayScreenshot = mutableStateOf<Bitmap?>(null)
    private val assistByIndex = sortedMapOf<Int, AssistStructure>()
    private val overlayAssist = mutableStateOf<List<AssistStructure>>(emptyList())
    private val fullScreenScanId = mutableLongStateOf(0L)
    private var titleView: TextView? = null
    private var noticeView: TextView? = null
    private var showGeneration = 0
    private var overlayApproved = false
    private var currentTiming: OcrTiming? = null
    // One per overlay composition; replaced when the overlay is cleared.
    private var motion = OverlayMotion()
    private var backDispatcher: OnBackInvokedDispatcher? = null
    private val backGesture = OverlayBackGesture({ motion }, ::closeOverlay)
    private val backCallback = object : OnBackAnimationCallback {
        override fun onBackStarted(backEvent: BackEvent) = backGesture.onStarted()
        override fun onBackProgressed(backEvent: BackEvent) = backGesture.onProgressed(backEvent.progress)
        override fun onBackCancelled() = backGesture.onCancelled()
        override fun onBackInvoked() = backGesture.onInvoked()
    }

    override fun onCreate() {
        super.onCreate()
        // The session window would sit above the notification shade; the activity shows instead.
        setUiEnabled(false)
    }

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        val invocationType = InvocationRouter.invocationTypeOf(args)
        val open = InvocationRouter.opensOverlay(
            invocationType,
            policy.action(),
            policy.delegatedPackage(),
        )
        overlayApproved = open
        if (open) {
            val timing = currentTiming ?: OcrTiming.start(invocationType).also { currentTiming = it }
            ocrRunner.warmUp(timing)
        } else {
            ocrRunner.cancelActiveScan()
            fullScreenScanId.longValue = 0L
            currentTiming = null
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val generation = ++showGeneration
        val invocationType = InvocationRouter.invocationTypeOf(args)
        val open = InvocationRouter.opensOverlay(
            invocationType,
            policy.action(),
            policy.delegatedPackage(),
        )
        overlayApproved = open
        // A show while the overlay is up would capture the overlay itself. The overlay stays as
        // it is, with any crop and results, and this show's capture and assist data are dropped.
        // One that is fading out stays open.
        keepOverlay = open && activity != null && screen == SessionController.Ui.OVERLAY
        if (keepOverlay) {
            if (motion.exiting) stayOpen()
            return
        }
        if (open && currentTiming == null) {
            val timing = OcrTiming.start(invocationType)
            currentTiming = timing
            ocrRunner.warmUp(timing)
        }
        val screenshotRequested = (showFlags and SHOW_WITH_SCREENSHOT) != 0
        Log.i(TAG, "onShow type=$invocationType screenshotRequested=$screenshotRequested")
        val effect = controller.onShow(invocationType, screenshotRequested)
        if (effect.hideImmediately || effect.delegation != null) {
            overlayApproved = false
            ocrRunner.cancelActiveScan()
            fullScreenScanId.longValue = 0L
        }
        apply(effect, generation)
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        Log.i(TAG, "onHandleScreenshot present=${screenshot != null}")
        if (motion.exiting || keepOverlay) {
            // A capture for a show the user already closed must not bring the overlay back, and
            // one taken over the overlay shows the overlay.
            MemoryScrubber.recycle(screenshot)
            return
        }
        if (screenshot == null) {
            ocrRunner.cancelActiveScan()
            fullScreenScanId.longValue = 0L
            clearAssist()
        }
        val effect = controller.onScreenshot(screenshot)
        if (screenshot != null && memory.screenshot === screenshot && !screenshot.isRecycled) {
            currentTiming?.logCaptureArrived(screenshot.width, screenshot.height)
            if (overlayApproved) {
                val scanId = ocrRunner.nextScanId()
                fullScreenScanId.longValue = scanId
                ocrRunner.startScan(scanId, screenshot, currentTiming, ::measureStatusBar)
            }
        }
        apply(effect, showGeneration)
    }

    override fun onHandleAssist(state: AssistState) {
        if (keepOverlay) return
        val structure = state.assistStructure
        val blocked = AssistStructures.isBlocked(structure)
        if (blocked) {
            Log.i(TAG, "assist structure root is blocked")
            ocrRunner.cancelActiveScan()
            fullScreenScanId.longValue = 0L
            clearAssist()
        }
        apply(controller.onAssistBlocked(blocked), showGeneration)
        if (structure != null && controller.acceptsAssist) {
            assistByIndex[state.index] = structure
            val structures = assistByIndex.values.toList()
            overlayAssist.value = structures
            currentTiming?.logAssistArrived(structures.size)
        }
    }

    override fun onHide() {
        endShow(destroy = false)
        super.onHide()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        endShow(destroy = true)
        if (OverlayActivity.host === this) OverlayActivity.host = null
        super.onDestroy()
    }

    override fun onActivityCreated(activity: OverlayActivity, launch: Int): Boolean {
        if (launch == 0 || launch != pendingLaunch || this.activity != null) return false
        pendingLaunch = 0
        this.activity = activity
        rootLayout = activity.findViewById(R.id.session_root)
        composeView = activity.findViewById(R.id.session_compose)
        titleView = activity.findViewById(R.id.session_title)
        noticeView = activity.findViewById(R.id.session_notice)
        currentTiming?.logOverlayAttached()
        activity.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener(pageFocus)
        setSearchResultsVisible(searchResultsVisible)
        registerBack()
        render()
        return true
    }

    override fun onActivityLeft(activity: OverlayActivity) {
        if (activity !== this.activity) return
        // Scrub now: the hide this asks for arrives later.
        endShow(destroy = false)
        hide()
    }

    /** Ends the current show: drops its timers, buffers, views and activity. Safe to repeat. */
    private fun endShow(destroy: Boolean) {
        showGeneration += 1
        mainHandler.removeCallbacks(timeoutRunnable)
        mainHandler.removeCallbacks(hideRunnable)
        if (destroy) controller.onDestroy() else controller.onHide()
        if (destroy) ocrRunner.onSessionDestroy() else ocrRunner.onSessionHide()
        overlayApproved = false
        currentTiming = null
        fullScreenScanId.longValue = 0L
        lightStatusBar = null
        keepOverlay = false
        clearViews()
        releaseActivity()
    }

    private fun apply(effect: SessionController.Effect, generation: Int) {
        if (effect.cancelCaptureTimeout) {
            mainHandler.removeCallbacks(timeoutRunnable)
        }
        if (effect.armCaptureTimeout) {
            mainHandler.removeCallbacks(timeoutRunnable)
            mainHandler.postDelayed(timeoutRunnable, controller.captureWaitMs)
        }
        when (effect.ui) {
            SessionController.Ui.WAITING -> {
                clearOverlay()
                display(SessionController.Ui.WAITING)
            }
            SessionController.Ui.OVERLAY -> showOverlay()
            SessionController.Ui.NOTICE_SCREEN_ACCESS_OFF,
            SessionController.Ui.NOTICE_CAPTURE_TIMEOUT,
            SessionController.Ui.NOTICE_SECURE_WINDOW,
            -> {
                clearAssist()
                display(effect.ui)
            }
            SessionController.Ui.HIDDEN,
            SessionController.Ui.UNCHANGED,
            -> Unit
        }
        if (effect.requestCapture) {
            val invocationType = effect.captureInvocationType
            mainHandler.post {
                if (generation != showGeneration) {
                    return@post
                }
                show(InvocationRouter.bundleFor(invocationType), CAPTURE_FLAGS)
            }
        }
        effect.delegation?.let(::launchDelegation)
        if (effect.hideAfterMs != null) {
            mainHandler.removeCallbacks(hideRunnable)
            mainHandler.postDelayed(hideRunnable, effect.hideAfterMs)
        }
        if (effect.hideImmediately) {
            clearAssist()
            mainHandler.removeCallbacks(hideRunnable)
            hide()
        }
    }

    private fun showOverlay() {
        val screenshot = memory.screenshot
        if (screenshot == null || screenshot.isRecycled) return
        if (fullScreenScanId.longValue == 0L && overlayApproved) {
            val scanId = ocrRunner.nextScanId()
            fullScreenScanId.longValue = scanId
            ocrRunner.startScan(scanId, screenshot, currentTiming, ::measureStatusBar)
        }
        overlayScreenshot.value = screenshot
        display(SessionController.Ui.OVERLAY)
    }

    /** Shows [ui] in the activity, starting the activity first if there is none. */
    private fun display(ui: SessionController.Ui) {
        screen = ui
        if (activity != null) render() else launchActivity()
    }

    private fun launchActivity() {
        if (pendingLaunch != 0) return
        val launch = ++launches
        pendingLaunch = launch
        OverlayActivity.host = this
        try {
            // A new task each time, so an outdated launch's task is never brought back instead.
            // Without NO_ANIMATION the new task slides up from the bottom, which neither the window
            // animation style nor overrideActivityTransition() changes; the overlay fades in itself.
            // NO_USER_ACTION keeps the app underneath from treating the overlay as the user leaving
            // it (onUserLeaveHint), which apps use to stop playback or enter picture-in-picture.
            startAssistantActivity(
                Intent(context, OverlayActivity::class.java)
                    .putExtra(OverlayActivity.EXTRA_LAUNCH, launch)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or
                            Intent.FLAG_ACTIVITY_NO_USER_ACTION,
                    ),
            )
        } catch (e: RuntimeException) {
            // Nothing could show the capture, so let it go, and say so without any screen content.
            Log.i(TAG, "Overlay activity did not start: ${e.javaClass.simpleName}")
            pendingLaunch = 0
            Toast.makeText(context, R.string.session_open_failed, Toast.LENGTH_LONG).show()
            hide()
        }
    }

    private fun render() {
        applyStatusBarTone()
        when (screen) {
            SessionController.Ui.WAITING -> showWaiting()
            SessionController.Ui.OVERLAY -> renderOverlay()
            SessionController.Ui.NOTICE_SCREEN_ACCESS_OFF -> showScreenAccessHelp()
            SessionController.Ui.NOTICE_CAPTURE_TIMEOUT -> showCaptureTimeout()
            SessionController.Ui.NOTICE_SECURE_WINDOW -> showNotice(R.string.notice_secure_window)
            SessionController.Ui.HIDDEN,
            SessionController.Ui.UNCHANGED,
            -> Unit
        }
    }

    private fun measureStatusBar(pixels: OcrCoordinator.CropPixels) {
        val rows = (STATUS_BAR_SAMPLE_DP * context.resources.displayMetrics.density).roundToInt()
        lightStatusBar = capturedStatusBarIsLight(pixels, rows)
        applyStatusBarTone()
    }

    /**
     * The live status bar draws over this session's screens. Over a capture, its icons match the
     * captured app's; over the dark backdrop of a help card they are light. Before a capture is
     * measured, they follow the system theme, as most apps do.
     */
    private fun applyStatusBarTone() {
        val insets = activity?.window?.insetsController ?: return
        val light = when (screen) {
            SessionController.Ui.NOTICE_SCREEN_ACCESS_OFF,
            SessionController.Ui.NOTICE_CAPTURE_TIMEOUT,
            -> false
            else -> lightStatusBar ?: !context.resources.configuration.isNightModeActive
        }
        insets.setSystemBarsAppearance(if (light) APPEARANCE_LIGHT_STATUS_BARS else 0, APPEARANCE_LIGHT_STATUS_BARS)
    }

    private fun showWaiting() {
        noticeView?.text = ""
        noticeView?.visibility = View.GONE
        titleView?.visibility = View.GONE
    }

    private fun renderOverlay() {
        noticeView?.text = ""
        noticeView?.visibility = View.GONE
        titleView?.visibility = View.GONE
        val view = composeView ?: return
        if (overlayScreenshot.value == null) return
        view.visibility = View.VISIBLE
        val overlayMotion = motion
        val timing = currentTiming
        view.setContent {
            val launchContext = remember(view.context) { SessionActivityContext(view.context, ::hide) }
            CompositionLocalProvider(LocalContext provides launchContext) {
                SnipTheme {
                    // A fade that a later show replaced or cancelled must not hide that show.
                    OverlayMotionHost(overlayMotion, onExited = { if (motion === overlayMotion && overlayMotion.exiting) hide() }) { fade, emphasis ->
                        OverlayScreen(
                            screenshot = overlayScreenshot.value,
                            assistStructures = overlayAssist.value,
                            onDismiss = ::hide,
                            modifier = fade,
                            displayId = view.display?.displayId ?: Display.DEFAULT_DISPLAY,
                            ocrRunner = ocrRunner,
                            fullScreenScanId = fullScreenScanId.longValue,
                            timing = currentTiming,
                            onSearchResultsVisibilityChanged = ::setSearchResultsVisible,
                            onClose = ::closeOverlay,
                            emphasis = emphasis,
                        )
                    }
                }
            }
        }
        if (timing != null) view.doOnPreDraw { timing.logOverlayPreDraw() }
    }

    /** Pictures the way to "Use screen and app data" until the user closes it or opens settings. */
    private fun showScreenAccessHelp() = showHelpCard { onOpenAssistantSettings ->
        ScreenAccessHelp(onOpenAssistantSettings, onClose = ::hide)
    }

    /** Says that no capture came in time and offers another attempt. */
    private fun showCaptureTimeout() = showHelpCard { onOpenAssistantSettings ->
        CaptureTimeoutHelp(onRetry = ::retryCapture, onOpenAssistantSettings, onClose = ::hide)
    }

    /**
     * Opens SnipSearch again the way the tile does: a session may only ask for a screenshot while
     * the app is in the foreground. The card goes first, so it is not in the new capture.
     */
    private fun retryCapture() {
        composeView?.visibility = View.GONE
        val retry = Intent(context, TileCaptureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        try {
            startAssistantActivity(retry)
        } catch (e: RuntimeException) {
            Log.i(TAG, "Capture retry did not start: ${e.javaClass.simpleName}")
            Toast.makeText(context, R.string.session_open_failed, Toast.LENGTH_LONG).show()
            hide()
        }
    }

    /** Shows a help card; its settings button hides the session once the page opens. */
    private fun showHelpCard(card: @Composable (onOpenAssistantSettings: () -> Unit) -> Unit) {
        titleView?.visibility = View.GONE
        noticeView?.text = ""
        noticeView?.visibility = View.GONE
        val view = composeView ?: return
        view.visibility = View.VISIBLE
        view.setContent {
            val launchContext = remember(view.context) { SessionActivityContext(view.context, ::hide) }
            SnipTheme {
                card {
                    // A refused launch keeps the card up and says where to go.
                    if (!launchSettings { launchContext.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                        Toast.makeText(context, R.string.settings_assistant_unavailable, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    /**
     * Close and Back fade the overlay out before hiding. Launching another app still hides at
     * once, so the overlay never sits over it. The fallback hides even if no frame runs.
     * Notices close at once.
     */
    private fun closeOverlay() {
        if (motion.exiting) return
        if (screen != SessionController.Ui.OVERLAY || composeView?.visibility != View.VISIBLE) {
            hide()
            return
        }
        motion.exit()
        rootLayout?.acceptsInput = false
        val animatorScale = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        mainHandler.postDelayed(exitFallback, OverlayMotion.exitFallbackMillis(animatorScale))
    }

    private fun stayOpen() {
        mainHandler.removeCallbacks(exitFallback)
        rootLayout?.acceptsInput = true
        motion.stayOpen()
    }

    /** Back fades the overlay; a back swipe ducks its dim and border while it is in progress. */
    private fun registerBack() {
        val dispatcher = activity?.onBackInvokedDispatcher ?: return
        if (backDispatcher === dispatcher) return
        unregisterBack()
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
        backDispatcher = dispatcher
    }

    private fun unregisterBack() {
        backDispatcher?.unregisterOnBackInvokedCallback(backCallback)
        backDispatcher = null
    }

    /** How long this user needs to read the protected-screen notice. The capture is already gone. */
    @VisibleForTesting
    internal fun protectedNoticeMillis(): Long {
        val base = SessionController.NOTICE_VISIBLE_MS
        val recommended = context.getSystemService(AccessibilityManager::class.java)
            ?.getRecommendedTimeoutMillis(base.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT)?.toLong() ?: base
        return recommended.coerceIn(base, SessionController.NOTICE_VISIBLE_MAX_MS)
    }

    private fun showNotice(message: Int) {
        titleView?.visibility = View.GONE
        noticeView?.setText(message)
        noticeView?.visibility = View.VISIBLE
    }

    private fun launchDelegation(voiceCommand: Intent) {
        val explicit = DelegationTargets.explicit(context.packageManager, voiceCommand)
        if (explicit == null) {
            Log.i(TAG, "No activity resolved for power-button delegation")
            return
        }
        try {
            startAssistantActivity(explicit)
        } catch (_: ActivityNotFoundException) {
            Log.i(TAG, "Delegation activity was not found")
        } catch (_: SecurityException) {
            Log.i(TAG, "Delegation activity refused the launch")
        }
    }

    private fun clearViews() {
        clearAssist()
        noticeView?.text = ""
        noticeView?.visibility = View.GONE
        titleView?.visibility = View.GONE
    }

    /** Lets the activity go; it finishes without calling back. */
    private fun releaseActivity() {
        pendingLaunch = 0
        screen = SessionController.Ui.HIDDEN
        unregisterBack()
        val released = activity ?: return
        released.window.decorView.viewTreeObserver.removeOnGlobalFocusChangeListener(pageFocus)
        activity = null
        rootLayout = null
        composeView = null
        titleView = null
        noticeView = null
        released.release()
    }

    private fun clearOverlay() {
        ocrRunner.cancelActiveScan()
        fullScreenScanId.longValue = 0L
        mainHandler.removeCallbacks(exitFallback)
        rootLayout?.acceptsInput = true
        composeView?.let {
            it.visibility = View.GONE
            it.disposeComposition()
        }
        motion = OverlayMotion()
        overlayScreenshot.value = null
        setSearchResultsVisible(false)
    }

    // Taking IME focus just to show results hides the original app's keyboard. Its image
    // stays in the capture until we fade out, leaving a gap before Android restores it.
    // Stay above the IME until a WebView takes focus, then allow input until the sheet closes.
    private fun setPageInputEnabled(enabled: Boolean) {
        val activeWindow = activity?.window ?: return
        val flags = if (enabled) 0 else FLAG_ALT_FOCUSABLE_IM
        if (activeWindow.attributes.flags and FLAG_ALT_FOCUSABLE_IM != flags) {
            activeWindow.setFlags(flags, FLAG_ALT_FOCUSABLE_IM)
        }
    }

    @VisibleForTesting
    internal fun setSearchResultsVisible(visible: Boolean) {
        searchResultsVisible = visible
        val activeWindow = activity?.window ?: return
        // Focus can arrive before Compose reports the sheet.
        if (!visible || activeWindow.currentFocus is WebView) setPageInputEnabled(visible)
        // The results sheet runs under the navigation bar, so its buttons follow the sheet's theme.
        val lightSheet = visible && !context.resources.configuration.isNightModeActive
        activeWindow.insetsController?.setSystemBarsAppearance(
            if (lightSheet) APPEARANCE_LIGHT_NAVIGATION_BARS else 0,
            APPEARANCE_LIGHT_NAVIGATION_BARS,
        )
    }

    private fun clearAssist() {
        assistByIndex.clear()
        overlayAssist.value = emptyList()
    }

    companion object {
        private const val TAG = "SnipSession"

        private const val CAPTURE_FLAGS = SnipVoiceInteractionService.CAPTURE_FLAGS

        // Process-wide, so an activity started by an earlier session never matches a later one.
        private var launches = 0

        // Every status bar is at least this tall.
        private const val STATUS_BAR_SAMPLE_DP = 24
    }
}
