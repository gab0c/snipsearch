package com.snipsearch.assistant

import com.snipsearch.assistant.ShadeWatchGate.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadeWatchTest {
    @Test fun aCancelledTouchFromTheStatusBarIsAShadePull() {
        val detector = ShadePullDetector()
        detector.onDown(40f, statusBarBottom = 145f)
        assertTrue("the overlay does not see it", detector.tracking)
        assertTrue(detector.onCancel())
        assertFalse(detector.tracking)
        assertFalse("reported once", detector.onCancel())
    }

    @Test fun otherCancelledOrFinishedTouchesAreNot() {
        val detector = ShadePullDetector()
        // A back swipe from the side edge is cancelled too, but starts below the status bar.
        detector.onDown(1500f, statusBarBottom = 145f)
        assertFalse(detector.tracking)
        assertFalse(detector.onCancel())
        // A tap on the status bar area that ends normally.
        detector.onDown(40f, statusBarBottom = 145f)
        detector.onUp()
        assertFalse(detector.onCancel())
    }

    private var now = 0L
    private fun gate() = ShadeWatchGate { now }.apply { onResume() }

    @Test fun theOverlayReturnsAtOnceWhenTheShadeGivesFocusBack() {
        val gate = gate()
        // The open shade held focus since the watcher started.
        now = 2_000L
        assertEquals(Step.CLOSED, gate.onWindowFocusChanged(true))
        assertEquals(Step.NONE, gate.onSettled())
        assertEquals(Step.NONE, gate.onWindowFocusChanged(false))
    }

    @Test fun focusBeforeTheShadeOpensWaitsForTheShadeToTakeIt() {
        val gate = gate()
        now = 40L
        assertEquals(Step.SETTLE, gate.onWindowFocusChanged(true))
        assertEquals(Step.NONE, gate.onWindowFocusChanged(true))
        // The shade opened during the settle delay and took focus.
        assertEquals(Step.NONE, gate.onWindowFocusChanged(false))
        assertEquals(Step.NONE, gate.onSettled())
        assertEquals(Step.CLOSED, gate.onWindowFocusChanged(true))
    }

    @Test fun aPullThatNeverOpenedTheShadeReturnsAfterTheSettleDelay() {
        val gate = gate()
        now = 40L
        assertEquals(Step.SETTLE, gate.onWindowFocusChanged(true))
        assertEquals(Step.CLOSED, gate.onSettled())
        assertEquals(Step.NONE, gate.onWindowFocusChanged(false))
    }

    @Test fun nothingClosesTheOverlayWhileTheShadeIsOpen() {
        val watch = VisibleActivityWatch<String>()
        watch.start()
        watch.onVisible("app")
        watch.onUserInteraction()
        watch.pause()
        assertFalse(watch.onVisible("watcher"))
        assertFalse(watch.onInvisible("watcher"))
        watch.resume()
        assertFalse("the watcher was never counted", watch.onInvisible("watcher"))
        assertTrue("still armed: an app arriving now closes the overlay", watch.onVisible("other"))
    }
}
