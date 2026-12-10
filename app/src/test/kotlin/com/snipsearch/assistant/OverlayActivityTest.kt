package com.snipsearch.assistant

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.view.WindowInsetsController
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
import java.io.File

/**
 * The session keeps the capture; [OverlayActivity] only shows it. Whichever side ends first,
 * the screenshot is scrubbed and the other side ends too. The activity is created and started
 * but never made visible, so nothing composes.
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

    private fun shownSession(): SnipVoiceInteractionSession {
        val session = SnipVoiceInteractionSession(
            app,
            PowerButtonPolicy(),
            SessionOcrRunner(OcrCoordinator(app, engineFactory = { error("no OCR in host tests") })),
        )
        sessions += session
        shadowOf(session).create()
        session.show(InvocationRouter.bundleFor(InvocationRouter.INVOCATION_TYPE_GESTURE), SnipVoiceInteractionService.CAPTURE_FLAGS)
        return session
    }

    private fun started(intent: Intent): ActivityController<OverlayActivity> =
        Robolectric.buildActivity(OverlayActivity::class.java, intent).create().start()

    private fun capture() = Bitmap.createBitmap(64, 128, Bitmap.Config.ARGB_8888)

    private fun OverlayActivity.lightStatusBar() =
        window.insetsController!!.systemBarsAppearance and WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS != 0
}
