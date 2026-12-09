package com.snipsearch.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

/** Compose snapshot state needs Android's main thread, so this runs under Robolectric. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class OverlayMotionTest {
    @Test fun aBackSwipeDucksTheDimAndBorderAndAbandoningItRestoresThem() {
        val motion = OverlayMotion()
        assertEquals(1f, motion.emphasisTarget)
        motion.onBackProgressed(0.5f)
        assertEquals("progress before the swipe starts is ignored", 1f, motion.emphasisTarget)

        motion.onBackStarted()
        assertEquals(1f, motion.emphasisTarget)
        motion.onBackProgressed(0.5f)
        assertEquals(0.65f, motion.emphasisTarget, 1e-6f)
        motion.onBackProgressed(2f)
        assertEquals(OverlayMotion.MIN_EMPHASIS, motion.emphasisTarget, 1e-6f)

        motion.onBackCancelled()
        assertFalse(motion.backActive)
        assertEquals(1f, motion.emphasisTarget)
        assertFalse(motion.exiting)
    }

    @Test fun goingBackKeepsTheDuckWhileTheOverlayFadesOut() {
        val motion = OverlayMotion()
        motion.onBackStarted()
        motion.onBackProgressed(0.8f)
        val ducked = motion.emphasisTarget
        motion.exit()
        assertTrue(motion.exiting)
        assertEquals(ducked, motion.emphasisTarget)
        // A second swipe during the fade changes nothing.
        motion.onBackCancelled()
        motion.onBackStarted()
        motion.onBackProgressed(0.1f)
        assertEquals(ducked, motion.emphasisTarget)
    }

    @Test fun theBorderGlowThinsWithTheBackSwipe() {
        assertEquals(1f, OverlayMotion.borderWidth(1f), 1e-6f)
        assertEquals(OverlayMotion.MIN_BORDER_WIDTH, OverlayMotion.borderWidth(OverlayMotion.MIN_EMPHASIS), 1e-6f)
        val motion = OverlayMotion()
        motion.onBackStarted()
        var previous = 1f
        for (step in 1..10) {
            motion.onBackProgressed(step / 10f)
            val width = OverlayMotion.borderWidth(motion.emphasisTarget)
            assertTrue("width grows back at step $step", width < previous)
            previous = width
        }
    }

    @Test fun theExitFallbackOutlastsTheFadeAtTheSystemAnimationSpeed() {
        val fade = OverlayMotion.FADE_OUT_MILLIS.toLong()
        assertTrue(OverlayMotion.exitFallbackMillis(1f) > fade)
        assertTrue("slowed animations stretch the fade", OverlayMotion.exitFallbackMillis(5f) > 5 * fade)
        assertTrue("animations off still waits a moment", OverlayMotion.exitFallbackMillis(0f) > 0)
    }

    @Test fun aBackGestureClosesTheOverlayItStartedOn() {
        val motion = OverlayMotion()
        var closes = 0
        val gesture = OverlayBackGesture({ motion }, { closes++ })
        gesture.onStarted()
        gesture.onProgressed(0.5f)
        assertEquals(0.65f, motion.emphasisTarget, 1e-6f)
        gesture.onInvoked()
        assertEquals(1, closes)
    }

    @Test fun aBackGestureFromAReplacedOverlayLeavesTheNewOneAlone() {
        var current = OverlayMotion()
        var closes = 0
        val gesture = OverlayBackGesture({ current }, { closes++ })
        gesture.onStarted()
        current = OverlayMotion()
        gesture.onProgressed(0.9f)
        assertEquals("the new overlay does not duck", 1f, current.emphasisTarget)
        gesture.onInvoked()
        assertEquals("the new overlay stays open", 0, closes)

        gesture.onInvoked()
        assertEquals("a Back without a gesture, such as three-button Back, closes it", 1, closes)
    }
}
