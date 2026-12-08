package com.snipsearch.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
    }
}
