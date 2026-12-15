package com.snipsearch.ui.overlay

import android.graphics.Bitmap
import android.graphics.Color
import android.text.Layout
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TranslatedTextLayerTest {
    @Test
    fun joinsWrappedSentencesWithoutMixingColumnsOrSeparateControls() {
        val first = PixelRegion(10, 20, 190, 40)
        val second = PixelRegion(12, 50, 110, 70)
        val right = PixelRegion(260, 20, 450, 40)
        val lower = PixelRegion(10, 120, 190, 140)
        val blocks = translationBlocks(
            listOf(
                OcrLine("A journey West", listOf(OcrWord(0..8, first), OcrWord(10..13, right))),
                OcrLine("begins", listOf(OcrWord(0..5, second))),
                OcrLine("Read more", listOf(OcrWord(0..8, lower))),
                OcrLine("10:45", listOf(OcrWord(0..4, PixelRegion(10, 0, 60, 12)))),
            ),
        )
        assertEquals(listOf("A journey begins", "West", "Read more"), blocks.map { it.text })
        assertEquals(PixelRegion(10, 20, 190, 70), blocks.first().bounds)
        assertEquals(listOf(first, second), blocks.first().lines)
    }

    @Test
    fun samplesInkAndBackdropFromLightAndDarkCapturesAtTheScreenEdge() {
        val bitmap = Bitmap.createBitmap(120, 40, Bitmap.Config.ARGB_8888)
        for ((paper, ink) in listOf(Color.WHITE to Color.BLUE, Color.BLACK to Color.LTGRAY)) {
            bitmap.eraseColor(paper)
            for (x in 0 until bitmap.width step 3) bitmap.setPixel(x, 20, ink)
            assertEquals(paper to ink, sampleColors(bitmap, PixelRegion(0, 0, 120, 40)))
        }
    }

    @Test
    fun reflowsLongerTranslationInPlaceAndUsesTargetDirection() {
        val block = TranslationBlock("Hello", PixelRegion(30, 90, 200, 140))
        val text = "مرحبا بكم في هذا المكان الجميل"
        val layout = fitTranslation(block, text, Color.BLACK)
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, layout.getParagraphDirection(0))
        assertTrue(layout.lineCount > 1)
        assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1))
        assertTrue(layout.height <= block.bounds.height)
        for (i in 0 until layout.lineCount) assertTrue(layout.getLineMax(i) <= block.bounds.width)
    }
}
