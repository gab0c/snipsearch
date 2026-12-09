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
import android.service.voice.VisibleActivityInfo
import android.service.voice.VoiceInteractionSession
import android.util.Log
import android.view.Display
import android.view.View
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
import android.widget.TextView
import android.widget.Toast
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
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
import com.snipsearch.ui.settings.ScreenAccessHelp
import com.snipsearch.ui.settings.launchSettings
import com.snipsearch.ui.theme.SnipTheme

/**
 * Assistant session window.
 *
 * A show that already asked for a screenshot displays it. A show that arrived
 * without [SHOW_WITH_SCREENSHOT] requests the capture after the window is up.
 * Android 17 still strips that follow-up request unless the app is the foreground
 * UID, which is why the tile goes through [TileCaptureActivity]. A refused
 * screenshot that arrived first is remembered by [SessionController] and is not
 * waited on.
 */
class SnipVoiceInteractionSession(
    context: Context,
    private val policy: PowerButtonPolicy = PowerButtonPolicy(),
) : VoiceInteractionSession(context), SavedStateRegistryOwner {
    override val lifecycle = LifecycleRegistry(this)
    private val stateRegistry = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = stateRegistry.savedStateRegistry
    private val mainHandler = Handler(Looper.getMainLooper())
    private val memory = SessionMemory()
    private val ocrCoordinator = OcrCoordinator(context.applicationContext ?: context)
    private val ocrRunner = SessionOcrRunner(ocrCoordinator)
    private val controller = SessionController(
        memory = memory,
        beforeScrub = ::clearOverlay,
        policy = policy,
    )
    private val timeoutRunnable = Runnable { apply(controller.onCaptureTimeout(), showGeneration) }
    private val hideRunnable = Runnable { hide() }
    // Hides a closing overlay whose fade never finishes; cleared with the overlay.
    private val exitFallback = Runnable { hide() }

    private val activityWatch = VisibleActivityWatch<ActivityId>()
    private val orientationLock = SessionOrientationLock()
    private var visibleActivityCallback: VisibleActivityCallback? = null

    private var rootLayout: SessionRootLayout? = null
    private var composeView: ComposeView? = null
    private var sessionWindow: Window? = null
    private var searchResultsVisible = false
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
    // True while the overlay window is hidden so the notification shade can show above it.
    private var hiddenForShade = false
    private val shadeListener = object : ShadeWatch.Listener {
        override fun onShadeClosed() = showAfterShade()
        override fun onShadeLeft() = hide()
        override fun onWatchEnded() {
            if (ShadeWatch.listener === this) ShadeWatch.listener = null
            // Watch again as the watcher leaves, with the activities and armed state from before
            // the pull; the watcher's own arrival was seen while paused and is not counted.
            if (!hiddenForShade) activityWatch.resume()
        }
    }

    init {
        stateRegistry.performAttach()
        stateRegistry.performRestore(null)
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        setTheme(R.style.Theme_SnipSearch_Session)
    }

    override fun onCreateContentView(): View {
        val root = layoutInflater.inflate(R.layout.session_overlay, null)
        (root as SessionRootLayout).onUserInteraction = activityWatch::onUserInteraction
        root.onShadePull = ::hideForShade
        rootLayout = root
        root.setViewTreeLifecycleOwner(this)
        root.setViewTreeSavedStateRegistryOwner(this)
        composeView = root.findViewById(R.id.session_compose)
        titleView = root.findViewById(R.id.session_title)
        noticeView = root.findViewById(R.id.session_notice)
        return root
    }

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        val invocationType = InvocationRouter.invocationTypeOf(args)
        val open = InvocationRouter.opensOverlay(
            invocationType,
            policy.action(),
            policy.delegatedPackage(),
        )
        setUiEnabled(open)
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
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
        val generation = ++showGeneration
        val invocationType = InvocationRouter.invocationTypeOf(args)
        val open = InvocationRouter.opensOverlay(
            invocationType,
            policy.action(),
            policy.delegatedPackage(),
        )
        overlayApproved = open
        // onPrepareShow enabled the UI for an overlay, so the window exists. getWindow()
        // throws while the UI is disabled.
        if (open) window.window?.let {
            sessionWindow = it
            orientationLock.lock(it)
            // Keep the previous app's dismissing keyboard behind the frozen selection screen.
            // A repeated show can retain an open results page and its keyboard access.
            setSearchResultsVisible(searchResultsVisible)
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
        if (open && !effect.hideImmediately) startActivityWatch(generation)
        apply(effect, generation)
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        Log.i(TAG, "onHandleScreenshot present=${screenshot != null}")
        if (motion.exiting) {
            // A capture for a show the user already closed must not bring the overlay back.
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
                ocrRunner.startScan(scanId, screenshot, currentTiming)
            }
        }
        apply(effect, showGeneration)
    }

    override fun onHandleAssist(state: AssistState) {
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
        // The framework has already hidden the window; making it visible again would leave an
        // empty window over the screen.
        endShadeWatch(restoreWindow = false)
        sessionWindow = null
        orientationLock.release()
        stopActivityWatch()
        showGeneration += 1
        mainHandler.removeCallbacks(timeoutRunnable)
        mainHandler.removeCallbacks(hideRunnable)
        controller.onHide()
        ocrRunner.onSessionHide()
        overlayApproved = false
        currentTiming = null
        fullScreenScanId.longValue = 0L
        clearViews()
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onHide()
    }

    override fun onDestroy() {
        endShadeWatch(restoreWindow = false)
        sessionWindow = null
        orientationLock.release()
        stopActivityWatch()
        showGeneration += 1
        mainHandler.removeCallbacksAndMessages(null)
        controller.onDestroy()
        ocrRunner.onSessionDestroy()
        overlayApproved = false
        currentTiming = null
        fullScreenScanId.longValue = 0L
        clearViews()
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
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
            SessionController.Ui.WAITING -> showWaiting()
            SessionController.Ui.OVERLAY -> showOverlay()
            SessionController.Ui.NOTICE_SCREEN_ACCESS_OFF -> showScreenAccessHelp()
            SessionController.Ui.NOTICE_SECURE_WINDOW -> showNotice(R.string.notice_secure_window)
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

    private fun showWaiting() {
        clearOverlay()
        noticeView?.text = ""
        noticeView?.visibility = View.GONE
        titleView?.visibility = View.GONE
    }

    private fun showOverlay() {
        noticeView?.text = ""
        noticeView?.visibility = View.GONE
        titleView?.visibility = View.GONE
        val screenshot = memory.screenshot
        if (screenshot != null && !screenshot.isRecycled) {
            val view = composeView ?: return
            if (fullScreenScanId.longValue == 0L && overlayApproved) {
                val scanId = ocrRunner.nextScanId()
                fullScreenScanId.longValue = scanId
                ocrRunner.startScan(scanId, screenshot, currentTiming)
            }
            overlayScreenshot.value = screenshot
            view.visibility = View.VISIBLE
            // Showing again while the overlay fades out keeps it, as any repeated show does.
            if (motion.exiting) cancelExit()
            registerBack()
            val overlayMotion = motion
            view.setContent {
                val launchContext = remember(view.context) { SessionActivityContext(view.context, ::hide) }
                CompositionLocalProvider(LocalContext provides launchContext) {
                    SnipTheme {
                        // A fade that a later show replaced must not hide that show.
                        OverlayMotionHost(overlayMotion, onExited = { if (motion === overlayMotion) hide() }) { fade, emphasis ->
                            OverlayScreen(
                                screenshot = overlayScreenshot.value,
                                assistStructures = overlayAssist.value,
                                onScreenshotConsumed = {
                                    ocrRunner.cancelActiveScan()
                                    fullScreenScanId.longValue = 0L
                                    overlayScreenshot.value = null
                                    memory.scrub()
                                },
                                onDismiss = ::hide,
                                modifier = fade,
                                displayId = view.display?.displayId ?: Display.DEFAULT_DISPLAY,
                                ocrRunner = ocrRunner,
                                fullScreenScanId = fullScreenScanId.longValue,
                                timing = currentTiming,
                                onUserInteraction = activityWatch::onUserInteraction,
                                onSearchResultsVisibilityChanged = ::setSearchResultsVisible,
                                onClose = ::closeOverlay,
                                emphasis = emphasis,
                            )
                        }
                    }
                }
            }
        }
    }

    /** Pictures the way to "Use screen and app data" until the user closes it or opens settings. */
    private fun showScreenAccessHelp() {
        clearAssist()
        titleView?.visibility = View.GONE
        noticeView?.text = ""
        noticeView?.visibility = View.GONE
        val view = composeView ?: return
        view.visibility = View.VISIBLE
        view.setContent {
            val launchContext = remember(view.context) { SessionActivityContext(view.context, ::hide) }
            SnipTheme {
                ScreenAccessHelp(
                    // A launch hides the session; a refused one keeps the steps up and says where to go.
                    onOpenAssistantSettings = {
                        if (!launchSettings { launchContext.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                            Toast.makeText(context, R.string.settings_assistant_unavailable, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onClose = ::hide,
                )
            }
        }
    }

    /**
     * Close and Back fade the overlay out before hiding. Launching another app still hides at
     * once, so the overlay never sits over it. The fallback hides even if no frame runs.
     */
    private fun closeOverlay() {
        if (motion.exiting) return
        if (composeView?.visibility != View.VISIBLE) {
            hide()
            return
        }
        motion.exit()
        rootLayout?.acceptsInput = false
        val animatorScale = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        mainHandler.postDelayed(exitFallback, OverlayMotion.exitFallbackMillis(animatorScale))
    }

    private fun cancelExit() {
        mainHandler.removeCallbacks(exitFallback)
        rootLayout?.acceptsInput = true
        motion = OverlayMotion()
    }

    /** Back fades the overlay; a back swipe ducks its dim and border while it is in progress. */
    private fun registerBack() {
        val dispatcher = window?.onBackInvokedDispatcher ?: return
        if (backDispatcher === dispatcher) return
        unregisterBack()
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
        backDispatcher = dispatcher
    }

    private fun unregisterBack() {
        backDispatcher?.unregisterOnBackInvokedCallback(backCallback)
        backDispatcher = null
    }

    /**
     * The user is pulling the notification shade down over the overlay. Android stacks the
     * assistant window above the shade, so the overlay window hides, keeping its state, until
     * [ShadeWatchActivity] reports that the shade closed. If the watcher cannot start, nothing
     * would bring the overlay back, so it closes instead.
     */
    private fun hideForShade() {
        val decor = sessionWindow?.decorView ?: return
        if (hiddenForShade || motion.exiting || composeView?.visibility != View.VISIBLE) return
        hiddenForShade = true
        activityWatch.pause()
        ShadeWatch.watch++
        ShadeWatch.listener = shadeListener
        decor.visibility = View.INVISIBLE
        try {
            startAssistantActivity(
                Intent(context, ShadeWatchActivity::class.java).putExtra(ShadeWatchActivity.EXTRA_WATCH, ShadeWatch.watch),
            )
        } catch (e: RuntimeException) {
            Log.i(TAG, "Shade watcher did not start: ${e.javaClass.simpleName}")
            hide()
        }
    }

    /** Shows the overlay again; the watcher stays a moment, then reports [ShadeWatch.Listener.onWatchEnded]. */
    private fun showAfterShade() {
        if (!hiddenForShade) return
        hiddenForShade = false
        sessionWindow?.decorView?.visibility = View.VISIBLE
    }

    /** Stops a shade watch. [restoreWindow] shows the window again for a session that stays up. */
    private fun endShadeWatch(restoreWindow: Boolean) {
        if (ShadeWatch.listener === shadeListener) ShadeWatch.listener = null
        ShadeWatch.stop()
        if (!hiddenForShade) return
        hiddenForShade = false
        if (!restoreWindow) return
        sessionWindow?.decorView?.visibility = View.VISIBLE
        activityWatch.resume()
    }

    private fun showNotice(message: Int) {
        clearAssist()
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

    private fun startActivityWatch(generation: Int) {
        stopActivityWatch()
        activityWatch.start()
        val callback = object : VisibleActivityCallback {
            // Callbacks already queued for a replaced registration are ignored.
            private fun current() = overlayApproved && generation == showGeneration && visibleActivityCallback === this

            override fun onVisible(activityInfo: VisibleActivityInfo) {
                if (current() && activityWatch.onVisible(activityInfo.activityId)) hide()
            }
            override fun onInvisible(activityId: ActivityId) {
                if (current() && activityWatch.onInvisible(activityId)) hide()
            }
        }
        visibleActivityCallback = callback
        registerVisibleActivityCallback(context.mainExecutor, callback)
    }

    private fun stopActivityWatch() {
        activityWatch.stop()
        visibleActivityCallback?.let { unregisterVisibleActivityCallback(it) }
        visibleActivityCallback = null
    }

    private fun clearViews() {
        clearAssist()
        noticeView?.text = ""
        noticeView?.visibility = View.GONE
        titleView?.visibility = View.GONE
    }

    private fun clearOverlay() {
        endShadeWatch(restoreWindow = true)
        ocrRunner.cancelActiveScan()
        fullScreenScanId.longValue = 0L
        unregisterBack()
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

    private fun setSearchResultsVisible(visible: Boolean) {
        searchResultsVisible = visible
        val activeWindow = sessionWindow ?: return
        // Result pages need keyboard input; selection and notices stay above the IME.
        val flags = if (visible) 0 else FLAG_ALT_FOCUSABLE_IM
        if (activeWindow.attributes.flags and FLAG_ALT_FOCUSABLE_IM != flags) {
            activeWindow.setFlags(flags, FLAG_ALT_FOCUSABLE_IM)
        }
    }

    private fun clearAssist() {
        assistByIndex.clear()
        overlayAssist.value = emptyList()
    }

    companion object {
        private const val TAG = "SnipSession"

        private const val CAPTURE_FLAGS = SnipVoiceInteractionService.CAPTURE_FLAGS
    }
}
