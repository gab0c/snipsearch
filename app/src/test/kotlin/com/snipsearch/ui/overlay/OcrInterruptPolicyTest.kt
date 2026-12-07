package com.snipsearch.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrInterruptPolicyTest {
    /**
     * Mirrors the overlay: the effect runs whenever [OcrInterruptState] changes and applies its
     * action, which changes the state again, until nothing is left to do.
     */
    private class Overlay {
        var imageMode = false
        var hasSelection = false
        var ocrRunning = true
        var ocrDone = false
        var interrupted = false
        var fullCodeScanIdle = true
        var screenshotUsable = true
        val actions = mutableListOf<OcrInterruptAction>()

        val state
            get() = OcrInterruptState(
                imageMode = imageMode,
                hasSelection = hasSelection,
                fullOcrDone = ocrDone && !interrupted,
                fullCodeScanIdle = fullCodeScanIdle,
                screenshotUsable = screenshotUsable,
                interrupted = interrupted,
            )

        fun settle(): Overlay {
            var previous: OcrInterruptState? = null
            while (state != previous) {
                previous = state
                when (val action = ocrInterruptAction(state)) {
                    OcrInterruptAction.INTERRUPT -> {
                        ocrRunning = false
                        interrupted = true
                        actions += action
                    }
                    OcrInterruptAction.RESUME -> {
                        ocrRunning = true
                        ocrDone = false
                        interrupted = false
                        actions += action
                    }
                    OcrInterruptAction.NONE -> Unit
                }
            }
            return this
        }

        fun select() = apply { imageMode = true; hasSelection = true }.settle()
        fun startOver() = apply { hasSelection = false }.settle()
        fun textMode() = apply { imageMode = false; hasSelection = false }.settle()
        fun ocrFinishes() = apply {
            if (ocrRunning) {
                ocrRunning = false
                ocrDone = true
                // The overlay starts the full code scan as soon as OCR is done.
                fullCodeScanIdle = false
            }
        }.settle()
    }

    @Test
    fun aSelectionWhileOcrRunsInterruptsItOnce() {
        val overlay = Overlay().settle().select()
        assertEquals(listOf(OcrInterruptAction.INTERRUPT), overlay.actions)
        assertFalse(overlay.ocrRunning)
        // Moving the crop box keeps the same decision; OCR is not cancelled twice.
        overlay.select()
        assertEquals(listOf(OcrInterruptAction.INTERRUPT), overlay.actions)
    }

    @Test
    fun startOverThenTextResumesOcr() {
        val overlay = Overlay().settle().select().startOver()
        assertEquals("Start over alone stays in image mode", listOf(OcrInterruptAction.INTERRUPT), overlay.actions)
        assertTrue(overlay.interrupted)

        overlay.textMode()
        assertEquals(listOf(OcrInterruptAction.INTERRUPT, OcrInterruptAction.RESUME), overlay.actions)
        assertTrue(overlay.ocrRunning)
        assertFalse(overlay.interrupted)

        // The resumed OCR finishing starts the full-screen code scan as usual.
        overlay.ocrFinishes()
        assertTrue(overlay.state.fullOcrDone)
        assertFalse(overlay.fullCodeScanIdle)
    }

    @Test
    fun textModeStraightFromTheSelectionResumesOcr() {
        val overlay = Overlay().settle().select().textMode()
        assertEquals(listOf(OcrInterruptAction.INTERRUPT, OcrInterruptAction.RESUME), overlay.actions)
        assertTrue(overlay.ocrRunning)
    }

    @Test
    fun aSecondSelectionAfterResumingInterruptsAgain() {
        val overlay = Overlay().settle().select().textMode().select()
        assertEquals(
            listOf(OcrInterruptAction.INTERRUPT, OcrInterruptAction.RESUME, OcrInterruptAction.INTERRUPT),
            overlay.actions,
        )
    }

    @Test
    fun theLassoAloneDoesNotInterrupt() {
        val overlay = Overlay().settle().apply { imageMode = true }.settle()
        assertEquals(emptyList<OcrInterruptAction>(), overlay.actions)
        assertTrue(overlay.ocrRunning)
    }

    @Test
    fun aSelectionAfterOcrOrDuringTheFullCodeScanLeavesEverythingRunning() {
        val afterOcr = Overlay().settle().ocrFinishes().select()
        assertEquals(emptyList<OcrInterruptAction>(), afterOcr.actions)

        // OCR may fail and still start the code scan; a selection then waits for that scan.
        val duringScan = Overlay().settle().apply { fullCodeScanIdle = false }.select()
        assertEquals(emptyList<OcrInterruptAction>(), duringScan.actions)
        assertTrue(duringScan.ocrRunning)
    }

    @Test
    fun ocrIsNotResumedOnceTheScreenshotIsGone() {
        val overlay = Overlay().settle().select().apply { screenshotUsable = false }.textMode()
        assertEquals(listOf(OcrInterruptAction.INTERRUPT), overlay.actions)
        assertFalse(overlay.ocrRunning)
    }

    @Test
    fun everyInterruptedTextModeStateWithAScreenshotResumes() {
        for (hasSelection in listOf(false, true)) for (fullCodeScanIdle in listOf(false, true)) {
            val state = OcrInterruptState(
                imageMode = false,
                hasSelection = hasSelection,
                fullOcrDone = false,
                fullCodeScanIdle = fullCodeScanIdle,
                screenshotUsable = true,
                interrupted = true,
            )
            assertEquals(state.toString(), OcrInterruptAction.RESUME, ocrInterruptAction(state))
        }
    }

    @Test
    fun aSelectionIsScannedOnlyWhenItsCodesAreUnknownAndOcrIsOutOfTheWay() {
        assertTrue(selectionNeedsCodeScan(codesKnown = false, fullCodeScanIdle = true, ocrInterrupted = true, fullOcrDone = false))
        assertTrue(selectionNeedsCodeScan(codesKnown = false, fullCodeScanIdle = true, ocrInterrupted = false, fullOcrDone = true))
        assertFalse("waits for OCR to be interrupted", selectionNeedsCodeScan(false, true, false, false))
        assertFalse("the full scan answers it", selectionNeedsCodeScan(false, false, true, false))
        assertFalse("already known from the cache", selectionNeedsCodeScan(true, true, true, false))
    }
}
