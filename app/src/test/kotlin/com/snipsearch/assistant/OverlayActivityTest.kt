package com.snipsearch.assistant

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.WindowInsetsController
import android.view.accessibility.AccessibilityManager
import android.view.WindowManager.LayoutParams
import android.webkit.WebView
import androidx.compose.ui.platform.ComposeView
import com.snipsearch.R
import com.snipsearch.extraction.ocr.OcrCoordinator
import com.snipsearch.extraction.ocr.SessionOcrRunner
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File

/**
 * The session keeps the capture; [OverlayActivity] only shows it. Whichever side ends first,
 * the screenshot is scrubbed and the other side ends too. Only attach the window for focus
 * tests, while we're still waiting for a capture so nothing composes.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class OverlayActivityTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val sessions = mutableListOf<SnipVoiceInteractionSession>()

    @After
    fun destroySessions() {
        sessions.forEach { it.onDestroy() }
        OverlayActivity.host = null
    }

    @Test
    fun showStartsTheActivityAndNeverTheSessionWindow() {
        val session = shownSession()
        val launch = shadowOf(session).lastAssistantActivityIntent!!
        assertEquals(OverlayActivity::class.java.name, launch.component?.className)
        assertTrue(launch.getIntExtra(OverlayActivity.EXTRA_LAUNCH, 0) > 0)
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_MULTIPLE_TASK != 0)
        // Without it the window slides up from the bottom before the overlay can fade in.
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_NO_ANIMATION != 0)
        // Without it the app underneath gets onUserLeaveHint and may stop playback.
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_NO_USER_ACTION != 0)
        assertFalse(shadowOf(session).isWindowShowing)

        val screenshot = capture().apply { eraseColor(Color.WHITE) }
        session.onHandleScreenshot(screenshot)
        val activity = started(launch).get()
        assertEquals(View.VISIBLE, activity.findViewById<ComposeView>(R.id.session_compose).visibility)
        assertFalse(shadowOf(session).isWindowShowing)
        // The live status bar's icons match a light capture.
        assertTrue(activity.lightStatusBar())
        // A repeated show reuses the attached activity. Its capture shows the overlay itself, so
        // the overlay keeps the first one.
        session.show(InvocationRouter.bundleFor(InvocationRouter.INVOCATION_TYPE_GESTURE), SnipVoiceInteractionService.CAPTURE_FLAGS)
        assertEquals(1, shadowOf(session).assistantActivityIntents.size)
        val overOverlay = capture()
        session.onHandleScreenshot(overOverlay)
        assertTrue(overOverlay.isRecycled)
        assertFalse(screenshot.isRecycled)
    }

    @Test
    fun viewingResultsLeavesTheOriginalKeyboardAloneUntilThePageTakesFocus() {
        val session = shownSession()
        val controller = started(shadowOf(session).lastAssistantActivityIntent!!).resume().visible()
        val activity = controller.get()
        val root = activity.findViewById<SessionRootLayout>(R.id.session_root)
        val header = View(activity).apply { isFocusableInTouchMode = true }
        val page = object : WebView(activity) {
            // The stub provider also returns null from findFocus() even when focused.
            override fun findFocus(): View? = if (isFocused) this else null
        }.apply { isFocusableInTouchMode = true }
        try {
            root.addView(header)
            root.addView(page)
            assertTrue(header.requestFocus())
            assertFalse(activity.acceptsIme())

            session.setSearchResultsVisible(true)
            assertFalse(activity.acceptsIme())
            assertTrue(page.takeFocus())
            assertTrue(activity.acceptsIme())

            // A sheet update or temporary focus change must not disconnect an active page.
            assertTrue(header.requestFocus())
            session.setSearchResultsVisible(true)
            assertTrue(activity.acceptsIme())
            session.setSearchResultsVisible(false)
            assertFalse(activity.acceptsIme())

            // A subsequent page can take focus before the sheet's LaunchedEffect runs.
            assertTrue(page.takeFocus())
            assertFalse(activity.acceptsIme())
            session.setSearchResultsVisible(true)
            assertTrue(activity.acceptsIme())
            session.hide()
            assertTrue(activity.isFinishing)
            assertFalse(activity.acceptsIme())
        } finally {
            root.removeView(page)
            page.destroy()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun staysOutOfRecentsAndOtherApps() {
        val manifest = File("src/main/AndroidManifest.xml").takeIf { it.exists() }
            ?: File("app/src/main/AndroidManifest.xml")
        val element = Regex("""<activity\s+android:name="\.assistant\.OverlayActivity"[^>]*>""")
            .find(manifest.readText())
            ?.value
            ?: error("OverlayActivity is not declared")
        assertTrue(element.contains("""android:exported="false""""))
        assertTrue(element.contains("""android:excludeFromRecents="true""""))
        // Each overlay is a new task; without this every closed one keeps a hidden recents entry.
        assertTrue(element.contains("""android:autoRemoveFromRecents="true""""))
        // Keep IME state unchanged when WebView clears FLAG_ALT_FOCUSABLE_IM so IMMS does not send HIDE_UNSPECIFIED_WINDOW.
        assertTrue(element.contains("""android:windowSoftInputMode="stateUnchanged|adjustResize""""))
    }

    @Test
    fun activityStoppingFirstScrubsAndHidesTheSession() {
        val session = shownSession()
        val screenshot = capture().apply { eraseColor(Color.BLACK) }
        session.onHandleScreenshot(screenshot)
        val controller = started(shadowOf(session).lastAssistantActivityIntent!!)
        assertFalse(controller.get().lightStatusBar())

        controller.stop()

        assertTrue(screenshot.isRecycled)
        assertFalse(shadowOf(session).isWindowVisible)
        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun anotherActivityTakingTheTopResumedSpotClosesTheOverlay() {
        val session = shownSession()
        val screenshot = capture()
        session.onHandleScreenshot(screenshot)
        val activity = started(shadowOf(session).lastAssistantActivityIntent!!).get()

        activity.onTopResumedActivityChanged(true)
        assertFalse(screenshot.isRecycled)
        activity.onTopResumedActivityChanged(false)

        assertTrue(screenshot.isRecycled)
        assertFalse(shadowOf(session).isWindowVisible)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun sessionHidingFirstScrubsAndFinishesTheActivity() {
        val session = shownSession()
        val screenshot = capture()
        session.onHandleScreenshot(screenshot)
        val controller = started(shadowOf(session).lastAssistantActivityIntent!!)

        session.hide()

        assertTrue(screenshot.isRecycled)
        assertTrue(controller.get().isFinishing)
        // The released activity going away leaves the next show alone.
        session.show(InvocationRouter.bundleFor(InvocationRouter.INVOCATION_TYPE_GESTURE), SnipVoiceInteractionService.CAPTURE_FLAGS)
        controller.stop().destroy()
        assertTrue(shadowOf(session).isWindowVisible)
    }

    @Test
    fun anOutdatedLaunchFinishesWithoutAttaching() {
        val session = shownSession()
        val outdated = shadowOf(session).lastAssistantActivityIntent!!
        session.hide()
        session.show(InvocationRouter.bundleFor(InvocationRouter.INVOCATION_TYPE_GESTURE), SnipVoiceInteractionService.CAPTURE_FLAGS)
        val current = shadowOf(session).lastAssistantActivityIntent!!
        assertNotEquals(
            outdated.getIntExtra(OverlayActivity.EXTRA_LAUNCH, 0),
            current.getIntExtra(OverlayActivity.EXTRA_LAUNCH, 0),
        )

        val stale = Robolectric.buildActivity(OverlayActivity::class.java, outdated).create()
        assertTrue(stale.get().isFinishing)
        val activity = started(current).get()
        assertFalse(activity.isFinishing)
        assertTrue(shadowOf(session).isWindowVisible)
    }

    @Test
    fun aRefusedActivityLaunchSaysSoAndLetsTheCaptureGo() {
        val session = createdSession()
        shadowOf(session).setStartAssistantActivityException(SecurityException())
        session.gesture()
        assertEquals(app.getString(R.string.session_open_failed), ShadowToast.getTextOfLatestToast())
        val late = capture()
        session.onHandleScreenshot(late)
        assertTrue(late.isRecycled)
    }

    @Test
    fun theProtectedNoticeFollowsTheAccessibilityTimeoutWithinBounds() {
        val timeouts = shadowOf(app.getSystemService(AccessibilityManager::class.java))
        val session = createdSession()
        for ((chosen, shownFor) in listOf(0 to 2_500L, 10_000 to 10_000L, 120_000 to 30_000L)) {
            timeouts.setNonInteractiveUiTimeout(chosen)
            assertEquals(shownFor, session.protectedNoticeMillis())
        }
    }

    private fun shownSession(): SnipVoiceInteractionSession = createdSession().apply { gesture() }

    private fun createdSession(): SnipVoiceInteractionSession {
        val session = SnipVoiceInteractionSession(
            app,
            PowerButtonPolicy(),
            SessionOcrRunner(OcrCoordinator(app, engineFactory = { error("no OCR in host tests") })),
        )
        sessions += session
        shadowOf(session).create()
        return session
    }

    private fun SnipVoiceInteractionSession.gesture() =
        show(InvocationRouter.bundleFor(InvocationRouter.INVOCATION_TYPE_GESTURE), SnipVoiceInteractionService.CAPTURE_FLAGS)

    private fun started(intent: Intent): ActivityController<OverlayActivity> =
        Robolectric.buildActivity(OverlayActivity::class.java, intent).create().start()

    private fun capture() = Bitmap.createBitmap(64, 128, Bitmap.Config.ARGB_8888)

    // Robolectric's WebView provider doesn't implement requestFocus. Let View handle it so
    // the real focus change travels through the attached window's ViewTreeObserver.
    private fun WebView.takeFocus(): Boolean = Shadow.directlyOn(
        this, View::class.java, "requestFocus",
        ClassParameter.from(Int::class.javaPrimitiveType, View.FOCUS_DOWN),
        ClassParameter.from(Rect::class.java, null),
    )

    private fun OverlayActivity.acceptsIme(): Boolean {
        // Back and hardware keys still belong to the overlay in either state.
        assertEquals(0, window.attributes.flags and LayoutParams.FLAG_NOT_FOCUSABLE)
        return LayoutParams.mayUseInputMethod(window.attributes.flags)
    }

    private fun OverlayActivity.lightStatusBar() =
        window.insetsController!!.systemBarsAppearance and WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS != 0
}
