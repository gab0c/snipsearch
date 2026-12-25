package com.snipsearch.assistant

import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class TileCaptureActivityTest {
    private var shows = 0
    private val original = TileCaptureActivity.showOverlay

    @Before
    fun countShows() {
        TileCaptureActivity.showOverlay = {
            shows++
            true
        }
    }

    @After
    fun restore() {
        TileCaptureActivity.showOverlay = original
    }

    @Test
    fun runsInItsOwnTaskSoAnOpenSettingsScreenStaysBehind() {
        val manifest = File("src/main/AndroidManifest.xml").takeIf { it.exists() }
            ?: File("app/src/main/AndroidManifest.xml")
        val element = Regex("""<activity\s+android:name="\.assistant\.TileCaptureActivity"[^>]*>""")
            .find(manifest.readText())
            ?.value
            ?: error("TileCaptureActivity is not declared")

        assertTrue(element.contains("""android:taskAffinity="""""))
        assertTrue(element.contains("""android:excludeFromRecents="true""""))
        assertTrue(element.contains("""android:noHistory="true""""))
        assertTrue(element.contains("""android:exported="false""""))
    }

    @Test
    fun doesNotShowWhileTheShadeStillHasFocus() {
        val controller = resumed()

        idle(TileCaptureGate.FOCUS_TIMEOUT_MS - 1)

        assertEquals(0, shows)
        assertFalse(controller.get().isFinishing)
    }

    @Test
    fun showsOnceAfterFocusAndTheSettleDelay() {
        val controller = resumed()
        val window = controller.get().window
        assertEquals(1f, window.attributes.alpha, 0f)
        assertEquals(0, window.attributes.flags and FLAG_NOT_FOCUSABLE)
        idle(500)
        controller.focused()

        assertEquals(0f, window.attributes.alpha, 0f)
        assertEquals(FLAG_NOT_FOCUSABLE, window.attributes.flags and FLAG_NOT_FOCUSABLE)
        idle(TileCaptureGate.SETTLE_MS - 1)
        assertEquals(0, shows)

        idle(1)
        assertEquals(1, shows)
        assertTrue(controller.get().isFinishing)

        idle(TileCaptureGate.FOCUS_TIMEOUT_MS)
        assertEquals(1, shows)
    }

    @Test
    fun showsAfterTheTimeoutWhenFocusNeverArrives() {
        val controller = resumed()

        idle(TileCaptureGate.FOCUS_TIMEOUT_MS)

        assertEquals(1, shows)
        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun leavingBeforeTheShowFinishesWithoutShowing() {
        val controller = resumed()
        controller.focused()
        controller.pause()

        idle(TileCaptureGate.FOCUS_TIMEOUT_MS)

        assertEquals(0, shows)
        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun staysToOfferSetupWhenThereIsNoSessionToShow() {
        TileCaptureActivity.showOverlay = {
            shows++
            false
        }
        val controller = resumed()
        val activity = controller.get()
        // Focus without an attached window, so the Compose card is set but never drawn. Drawing it
        // here would leave Compose running in this process and stall the overlay's screen tests.
        activity.onWindowFocusChanged(true)
        idle(TileCaptureGate.SETTLE_MS)

        assertEquals(1, shows)
        assertFalse(activity.isFinishing)
        // The window hid itself for the capture; the message needs it back, with input.
        assertEquals(1f, activity.window.attributes.alpha, 0f)
        assertEquals(0, activity.window.attributes.flags and FLAG_NOT_FOCUSABLE)
        assertTrue(activity.findViewById<ViewGroup>(android.R.id.content).childCount > 0)
        idle(TileCaptureGate.FOCUS_TIMEOUT_MS)
        assertEquals(1, shows)
    }

    private fun resumed(): ActivityController<TileCaptureActivity> =
        Robolectric.buildActivity(TileCaptureActivity::class.java).create().start().resume()

    /** The shade released focus; the window is attached and focused. */
    private fun ActivityController<TileCaptureActivity>.focused() {
        visible()
        windowFocusChanged(true)
    }

    private fun idle(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }
}
