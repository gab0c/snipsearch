package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion
import org.junit.Assert.assertEquals
import org.junit.Test

class TextSelectionTest {
    @Test
    fun blankStartAnchorsAtFirstWordCrossedInEitherDirection() {
        val words = listOf(Rect(10f, 10f, 20f, 20f), Rect(30f, 10f, 40f, 20f))
        assertEquals(0, firstCrossedWord(words, Offset(0f, 15f), Offset(50f, 15f)))
        assertEquals(1, firstCrossedWord(words, Offset(50f, 15f), Offset(0f, 15f)))
        assertEquals(1, firstCrossedWord(words, Offset(35f, 0f), Offset(35f, 30f)))
        assertEquals(-1, firstCrossedWord(words, Offset(0f, 9f), Offset(50f, 9f)))
    }

    @Test
    fun copiesOnlyTheSelectedRangeAndPreservesSpacingBetweenWords() {
        val bounds = PixelRegion(0, 0, 100, 20)
        val blocks = listOf(
            AssistTextBlock("My  folder", bounds),
            AssistTextBlock("November 19", bounds.translated(0, 22)),
        )
        val words = listOf(
            SelectableWord(0, 0..1, bounds, false),
            SelectableWord(0, 4..9, bounds, false),
            SelectableWord(1, 0..7, bounds, false),
            SelectableWord(1, 9..10, bounds, false),
        )
        assertEquals("My  folder", selectedText(blocks, words, 0..1))
        assertEquals("folder\nNovember", selectedText(blocks, words, 1..2))
        assertEquals("folder", selectedText(blocks, words, 1..1))
        assertEquals("", selectedText(blocks, words, null))
    }

    @Test
    fun tapPrefersTheLabelOnTheSameRowAndIgnoresEmptySpace() {
        val words = listOf(Rect(10f, 10f, 80f, 25f), Rect(10f, 28f, 50f, 42f))
        assertEquals(0, nearestWord(words, Offset(60f, 17f), 8f))
        assertEquals(1, nearestWord(words, Offset(35f, 32f), 8f))
        assertEquals(-1, nearestWord(words, Offset(100f, 16f), 8f))
    }

    @Test
    fun selectionHighlightRectsMergesContiguousSameLineWordsAndSeparatesOthers() {
        val bounds = PixelRegion(0, 0, 10, 10)
        val words = listOf(
            SelectableWord(0, 0..2, bounds, rtl = false),
            SelectableWord(0, 4..7, bounds, rtl = false),
            SelectableWord(0, 9..12, bounds, rtl = false), // distant column on same block
            SelectableWord(1, 0..3, bounds, rtl = true),   // RTL word 0 (right)
            SelectableWord(1, 5..8, bounds, rtl = true),   // RTL word 1 (left)
            SelectableWord(2, 0..3, bounds, rtl = false),  // angled word 0
            SelectableWord(2, 5..8, bounds, rtl = false),  // angled word 1 shifted vertically
        )
        val rects = listOf(
            Rect(10f, 20f, 50f, 40f),
            Rect(58f, 20f, 105f, 40f),
            Rect(220f, 20f, 270f, 40f),
            Rect(160f, 60f, 210f, 80f),
            Rect(95f, 60f, 152f, 80f),
            Rect(10f, 110f, 55f, 130f),
            Rect(62f, 96f, 110f, 116f),
        )

        val merged = selectionHighlightRects(words, rects, 0..6)
        assertEquals(
            listOf(
                Rect(10f, 20f, 105f, 40f),
                Rect(220f, 20f, 270f, 40f),
                Rect(95f, 60f, 210f, 80f),
                Rect(10f, 110f, 55f, 130f),
                Rect(62f, 96f, 110f, 116f),
            ),
            merged,
        )
    }

    @Test
    fun cropOcrLinesKeepsIntersectingWordsAndTranslatesClampedBounds() {
        val lines = listOf(
            OcrLine(
                "Hello world wide",
                listOf(
                    OcrWord(0..4, PixelRegion(10, 20, 60, 40)),
                    OcrWord(6..10, PixelRegion(70, 20, 120, 40)),
                    OcrWord(12..15, PixelRegion(130, 20, 180, 40)),
                ),
            ),
            OcrLine(
                "Outside line",
                listOf(OcrWord(0..6, PixelRegion(10, 100, 80, 120))),
            ),
        )
        val cropped = cropOcrLines(lines, PixelRegion(50, 15, 140, 60))
        assertEquals(1, cropped.size)
        assertEquals("world", cropped.single().text)
        assertEquals(0..4, cropped.single().words.single().characters)
        assertEquals(PixelRegion(20, 5, 70, 25), cropped.single().words.single().bounds)
    }

    /** Two columns of three rows, read column by column, 20 px rows with a 40 px gutter. */
    private val columnRects = listOf(0f, 240f).flatMap { left ->
        listOf(listOf(0f to 90f, 100f to 200f), listOf(0f to 80f), listOf(0f to 95f, 105f to 190f)).flatMapIndexed { row, words ->
            words.map { (from, to) -> Rect(left + from, row * 30f, left + to, row * 30f + 20f) }
        }
    }
    private val columnWords = listOf(0, 0, 1, 2, 2, 3, 3, 4, 5, 5).map { SelectableWord(it, 0..1, PixelRegion(0, 0, 1, 1), false) }

    @Test
    fun aHandlePastAShortRowStaysInItsColumn() {
        val reach = HandleReach(columnWords, columnRects)
        // Right of the short second row the other column's words are closer.
        assertEquals(7, nearestWord(columnRects, Offset(215f, 40f)))
        assertEquals(2, reach.wordAt(Offset(215f, 40f), fixed = 0, current = 1, margin = 20f))
        assertEquals(4, reach.wordAt(Offset(230f, 70f), fixed = 0, current = 2, margin = 20f))
        // Straying a little onto the next column is not a jump either.
        assertEquals(1, reach.wordAt(Offset(245f, 10f), fixed = 0, current = 1, margin = 50f))
        // A finger well inside the other column, on a word, means it.
        assertEquals(6, reach.wordAt(Offset(360f, 10f), fixed = 0, current = 1, margin = 20f))
        // Back in the gap, both ends' columns stay in reach.
        assertEquals(7, reach.wordAt(Offset(238f, 40f), fixed = 0, current = 6, margin = 20f))
    }

    @Test
    fun aSelectionDownOneColumnLeavesOutTheOther() {
        // Recognition order: "left 1", "right 1", "left 2", "right 2", a right row alone, "left 3".
        fun word(left: Int, row: Int) = SelectableWord(0, 0..3, PixelRegion(left, row * 30, left + 100, row * 30 + 20), false)
        val words = listOf(word(0, 0), word(240, 0), word(0, 1), word(240, 1), word(240, 2), word(0, 3)).mapIndexed { i, w -> w.copy(block = i) }
        assertEquals(listOf(0, 2, 5), selectedWords(words, 0..5))
        // The rows around a short selection show the column too.
        assertEquals(listOf(0, 2), selectedWords(words, 0..2))
        // Across three columns the middle one is part of it.
        val table = List(6) { word(it % 3 * 240, it / 3).copy(block = it) }
        assertEquals((0..5).toList(), selectedWords(table, 0..5))
        // From one column into the other, everything between is meant.
        assertEquals((0..3).toList(), selectedWords(words, 0..3))
        // One label beside a time is a row, not a column.
        assertEquals(listOf(0, 1, 2), selectedWords(words.take(3), 0..2))
        // A time or button on a row of its own is not a column.
        val message = listOf(word(0, 0), word(240, 1), word(0, 2)).mapIndexed { i, w -> w.copy(block = i) }
        assertEquals(listOf(0, 1, 2), selectedWords(message, 0..2))
    }
}
