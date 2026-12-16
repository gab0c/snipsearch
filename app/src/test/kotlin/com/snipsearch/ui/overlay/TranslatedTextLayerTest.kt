package com.snipsearch.ui.overlay

import android.graphics.Bitmap
import android.graphics.Color
import android.text.Layout
import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun translatedWordsReplaceTheCoveredOriginalsInReadingOrder() {
        val bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val greeting = PixelRegion(20, 20, 220, 50)
        val price = PixelRegion(20, 80, 120, 110)
        val name = PixelRegion(20, 140, 220, 170)
        val blocks = listOf(TranslationBlock("Good morning", greeting), TranslationBlock("Lisbon", name))
        val labels = translatedLabels(bitmap, blocks, listOf("Buenos días", "Lisbon"))
        // An unchanged reply draws nothing, so its original words stay selectable where they are.
        assertEquals(listOf("Buenos días"), labels.map { it.text })
        val drawn = labels.single().words()
        assertEquals(listOf(0..5, 7..10), drawn.map { it.first })
        for ((_, bounds, rtl) in drawn) {
            assertTrue(bounds.left >= greeting.left && bounds.right <= greeting.right)
            assertTrue(bounds.top >= greeting.top && bounds.bottom <= greeting.bottom)
            assertFalse(rtl)
        }
        assertTrue(drawn[0].second.right <= drawn[1].second.left)

        val lines = listOf("Good morning" to greeting, "12.50" to price, "Lisbon" to name)
        val base = ResolvedTextOptions(
            lines.map { (text, bounds) -> AssistTextBlock(text, bounds) },
            listOf(
                SelectableWord(0, 0..3, PixelRegion(20, 22, 100, 48), false),
                SelectableWord(0, 5..11, PixelRegion(110, 22, 220, 48), false),
                SelectableWord(1, 0..4, PixelRegion(20, 82, 120, 108), false),
                SelectableWord(2, 0..5, PixelRegion(20, 142, 140, 168), false),
            ),
        )
        // Screen coordinates are twice the image pixels here.
        fun scale(r: PixelRegion) = PixelRegion(r.left * 2, r.top * 2, r.right * 2, r.bottom * 2)
        val merged = withTranslatedText(base.copy(words = base.words.map { it.copy(bounds = scale(it.bounds)) }), labels, ::scale)
        assertEquals(listOf("Buenos", "días", "12.50", "Lisbon"), merged.words.map { merged.blocks[it.block].text.substring(it.characters) })
        assertEquals(scale(drawn[1].second), merged.words[1].bounds)
        assertEquals("Buenos días\n12.50", selectedText(merged.blocks, merged.words, 0..2))
    }
}
