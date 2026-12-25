package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OverlayTextOptionsResolutionTest {
    private val imageBounds = PixelRegion(0, 0, 500, 1000)
    private val screen = PixelRegion(0, 0, 1000, 2000)
    private val fullRegion = PixelRegion(0, 0, 500, 1000)

    @Test
    fun pendingOcrReturnsNullRegardlessOfAssistAvailability() {
        val assist = listOf(AssistTextBlock("Settings", PixelRegion(40, 80, 240, 130), textSize = 28f))
        assertNull(resolveOverlayTextOptions(null, null, fullRegion, imageBounds, screen))
        assertNull(resolveOverlayTextOptions(null, assist, fullRegion, imageBounds, screen))
    }

    @Test
    fun emptyOcrReturnsNullWhileAssistIsNullAndFallsBackOnceAssistArrives() {
        assertNull(resolveOverlayTextOptions(emptyList(), null, fullRegion, imageBounds, screen))

        val assist = listOf(AssistTextBlock("Downloads", PixelRegion(40, 80, 280, 140), textSize = 28f))
        val fallback = resolveOverlayTextOptions(emptyList(), assist, fullRegion, imageBounds, screen)
        assertNotNull(fallback)
        assertEquals(assist, fallback!!.blocks)
        assertTrue(fallback.words.isNotEmpty())
        assertEquals("Downloads", selectedText(fallback.blocks, fallback.words, 0..0))
    }

    @Test
    fun nonEmptyOcrTranslatesCropScalesToScreenPreservesBoundsAndAppliesAssistHint() {
        val cropRegion = PixelRegion(50, 100, 250, 400)
        // Word is at (20, 30)..(120, 60) inside cropRegion -> (70, 130)..(170, 160) in imageBounds
        // -> scaled 2x to (140, 260)..(340, 320) in screen.
        val rawLine = OcrLine("Downioads", listOf(OcrWord(0..8, PixelRegion(20, 30, 120, 60))))
        // Displaced Assist hint near the mapped screen coordinates.
        val assistHint = listOf(AssistTextBlock("Downloads", PixelRegion(130, 252, 332, 314)))

        // Case 5: non-empty OCR + null assist (returns raw OCR without Assist correction)
        val withoutAssist = resolveOverlayTextOptions(listOf(rawLine), null, cropRegion, imageBounds, screen)!!
        assertEquals("Downioads", withoutAssist.blocks.single().text)
        assertEquals(PixelRegion(140, 260, 340, 320), withoutAssist.words.single().bounds)

        // Case 6: non-empty OCR + non-null assist (corrects text while keeping exact mapped OCR bounds)
        val withAssist = resolveOverlayTextOptions(listOf(rawLine), assistHint, cropRegion, imageBounds, screen)!!
        assertEquals("Downloads", withAssist.blocks.single().text)
        assertEquals(PixelRegion(140, 260, 340, 320), withAssist.words.single().bounds)
        assertFalse(withAssist.words.single().rtl)

        // Verify canvas projection via CropViewport
        val viewport = CropViewport(IntSize(cropRegion.width, cropRegion.height), IntSize(400, 600))
        // Note: viewport.imageBounds matches crop local size if crop was locked, or full screen if uncropped;
        // verify selectableWordCanvasRects maps screen coordinates faithfully.
        val fullViewport = CropViewport(IntSize(500, 1000), IntSize(1000, 2000))
        val canvasRects = selectableWordCanvasRects(withAssist.words, screen, fullViewport)
        // screen (140, 260, 340, 320) -> image (70, 130, 170, 160) -> canvas *2 -> (140, 260, 340, 320)
        assertEquals(Rect(140f, 260f, 340f, 320f), canvasRects.single())
    }

    @Test
    fun assistFallbackAndOcrBothPreserveRtlWordDirection() {
        val rtlAssist = listOf(AssistTextBlock("\u05E9\u05DC\u05D5\u05DD \u05E2\u05D5\u05DC\u05DD", PixelRegion(100, 100, 400, 160), textSize = 32f))
        val assistFallback = resolveOverlayTextOptions(emptyList(), rtlAssist, fullRegion, imageBounds, screen)!!
        assertTrue(assistFallback.words.isNotEmpty())
        assertTrue(assistFallback.words.all { it.rtl })

        val rtlOcr = listOf(
            OcrLine(
                "\u05E9\u05DC\u05D5\u05DD",
                listOf(OcrWord(0..3, PixelRegion(100, 100, 220, 140))),
            ),
        )
        val ocrResolved = resolveOverlayTextOptions(rtlOcr, emptyList(), fullRegion, imageBounds, screen)!!
        assertTrue(ocrResolved.words.single().rtl)
    }

    @Test
    fun aNumberInRightToLeftTextFollowsTheLineAndALatinNameKeepsItsOwnDirection() {
        val text = "سنة 969 Google"
        val line = OcrLine(
            text,
            listOf(
                OcrWord(0..2, PixelRegion(300, 0, 380, 40)),
                OcrWord(4..6, PixelRegion(200, 0, 280, 40)),
                OcrWord(8..13, PixelRegion(20, 0, 180, 40)),
            ),
        )
        val resolved = resolveOverlayTextOptions(listOf(line), emptyList(), fullRegion, imageBounds, screen)!!
        assertEquals(listOf(true, true, false), resolved.words.map { it.rtl })
    }
}
