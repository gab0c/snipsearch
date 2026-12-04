package com.snipsearch.assistant

import com.snipsearch.assistant.TileCaptureGate.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TileCaptureGateTest {
    @Test
    fun resumeWaitsForFocusInsteadOfShowing() {
        val gate = TileCaptureGate()

        assertEquals(Step.AWAIT_FOCUS, gate.onResume())
    }

    @Test
    fun focusAfterTheShadeCollapsesSettlesThenShowsOnce() {
        val gate = TileCaptureGate()
        gate.onResume()

        assertEquals(Step.SETTLE, gate.onWindowFocusChanged(true))
        assertEquals(Step.NONE, gate.onWindowFocusChanged(true))
        assertEquals(Step.SHOW, gate.onDeadline())
        assertEquals(Step.NONE, gate.onDeadline())
        assertEquals(Step.NONE, gate.onPause())
    }

    @Test
    fun focusLossDoesNotStartTheSettleDelay() {
        val gate = TileCaptureGate()
        gate.onResume()

        assertEquals(Step.NONE, gate.onWindowFocusChanged(false))
    }

    @Test
    fun focusBeforeResumeIsIgnored() {
        val gate = TileCaptureGate()

        assertEquals(Step.NONE, gate.onWindowFocusChanged(true))
        assertEquals(Step.NONE, gate.onDeadline())
    }

    @Test
    fun timeoutShowsWhenFocusNeverArrives() {
        val gate = TileCaptureGate()
        gate.onResume()

        assertEquals(Step.SHOW, gate.onDeadline())
        assertEquals(Step.NONE, gate.onWindowFocusChanged(true))
    }

    @Test
    fun pauseBeforeShowingAbandonsTheRequest() {
        val gate = TileCaptureGate()
        gate.onResume()
        gate.onWindowFocusChanged(true)

        assertEquals(Step.ABANDON, gate.onPause())
        assertEquals(Step.NONE, gate.onDeadline())
        assertEquals(Step.ABANDON, gate.onResume())
    }

    @Test
    fun secondResumeAfterShowingFinishesWithoutShowingAgain() {
        val gate = TileCaptureGate()
        gate.onResume()
        gate.onDeadline()

        assertEquals(Step.ABANDON, gate.onResume())
    }

    @Test
    fun settleDelayIsShortAndBelowTheFocusTimeout() {
        assertTrue(TileCaptureGate.SETTLE_MS in 1..250)
        assertTrue(TileCaptureGate.FOCUS_TIMEOUT_MS > TileCaptureGate.SETTLE_MS)
    }
}
