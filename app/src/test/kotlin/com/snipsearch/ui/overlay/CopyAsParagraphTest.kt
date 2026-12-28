package com.snipsearch.ui.overlay

import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.PixelRegion
import org.junit.Assert.assertEquals
import org.junit.Test

class CopyAsParagraphTest {
    /** One recognized row: 10 px per character, or 20 for scripts whose characters are square. */
    private class Row(val text: String, val left: Int, val top: Int, val height: Int = 20, val rtl: Boolean = false, val right: Int = 0)

    private fun copy(vararg rows: Row, lines: Boolean = false, selection: ((Int) -> IntRange)? = null): String {
        val blocks = mutableListOf<AssistTextBlock>()
        val words = mutableListOf<SelectableWord>()
        rows.forEachIndexed { index, row ->
            val advance = if (row.text.any { it in '\u2E80'..'\u9FFF' }) 20 else 10
            for (match in wordPattern.findAll(row.text)) {
                val from = match.range.first * advance
                val to = (match.range.last + 1) * advance
                val bounds = if (row.rtl) PixelRegion(row.right - to, row.top, row.right - from, row.top + row.height)
                else PixelRegion(row.left + from, row.top, row.left + to, row.top + row.height)
                words += SelectableWord(index, match.range, bounds, row.rtl)
            }
            blocks += AssistTextBlock(row.text, PixelRegion(row.left, row.top, row.left + row.text.length * advance, row.top + row.height))
        }
        val range = selection?.invoke(words.lastIndex) ?: words.indices
        return if (lines) copyWithLineBreaks(blocks, words, range) else copyAsParagraph(blocks, words, range)
    }

    @Test fun joinsWrappedRowsAndKeepsParagraphs() {
        val rows = arrayOf(
            Row("Alice was beginning to get very", 0, 0),
            Row("tired of sitting by her sister", 0, 30),
            Row("on the bank.", 0, 60),
            Row("So she was considering in her", 0, 105),
            Row("own mind.", 0, 135),
        )
        assertEquals(
            "Alice was beginning to get very tired of sitting by her sister on the bank.\n\nSo she was considering in her own mind.",
            copy(*rows),
        )
        assertEquals(rows.joinToString("\n") { it.text }, copy(*rows, lines = true))
        // A selection that starts and ends inside rows.
        assertEquals("very tired of sitting by her sister on", copy(*rows) { 5..12 })
        assertEquals("very\ntired of sitting by her sister\non", copy(*rows, lines = true) { 5..12 })
    }

    @Test fun aBlockOfSeveralRowsKeepsItsOwnParagraphs() {
        val text = "First row\nwraps here\n\nSecond part"
        val rows = listOf(0..4 to 0, 6..8 to 0, 10..14 to 30, 16..19 to 30, 22..27 to 80, 29..32 to 80)
        val blocks = listOf(AssistTextBlock(text.replaceFirst('\n', ' '), PixelRegion(0, 0, 400, 100)))
        val words = rows.map { (at, top) -> SelectableWord(0, at, PixelRegion(at.first % 22 * 10, top, at.first % 22 * 10 + 40, top + 20), false) }
        assertEquals("First row wraps here\n\nSecond part", copyAsParagraph(blocks, words, words.indices))
        assertEquals("First row\nwraps here\n\nSecond part", copyWithLineBreaks(blocks, words, words.indices))
    }

    @Test fun keepsListItemsIndentedParagraphsAndShortLines() {
        assertEquals(
            "• Bring a ticket for every seat\n• Bicycles go last",
            copy(Row("• Bring a ticket for every seat", 0, 0), Row("• Bicycles go last", 0, 30)),
        )
        assertEquals(
            "The first paragraph fills the row\nand ends here at the same margin\nA new one starts further in now",
            copy(
                Row("The first paragraph fills the row\n".trim(), 0, 0), Row("and ends here at the same margin", 0, 100 - 70),
                Row("A new one starts further in now", 40, 60),
            ).replace("row and", "row\nand"),
        )
        // The next word would have fitted, so the break was meant.
        assertEquals("12 High Street\nSpringfield is a long way from here", copy(Row("12 High Street", 0, 0), Row("Springfield is a long way from here", 0, 30)))
    }

    @Test fun columnsAndTitlesStayApart() {
        assertEquals(
            "Morning trains leave\nEvening trains leave",
            copy(Row("Morning trains leave", 0, 0), Row("Evening trains leave", 300, 0)),
        )
        assertEquals("Rabbit-Hole Tales\nAlice was beginning", copy(Row("Rabbit-Hole Tales", 0, 0, height = 40), Row("Alice was beginning", 0, 60)))
    }

    @Test fun unspacedScriptsJoinWithoutASpaceAndKoreanWithOne() {
        assertEquals("富士山是日本最高的山峰位于本州岛", copy(Row("富士山是日本最高", 0, 0), Row("的山峰位于本州岛", 0, 30)))
        assertEquals("浮世絵の技法を学ぶために", copy(Row("浮世絵の技法", 0, 0), Row("を学ぶために", 0, 30)))
        assertEquals("กรุงเทพมหานครเป็นเมืองหลวง", copy(Row("กรุงเทพมหานคร", 0, 0), Row("เป็นเมืองหลวง", 0, 30)))
        assertEquals("서울은 대한민국의 수도이다", copy(Row("서울은 대한민국의", 0, 0), Row("수도이다", 0, 30)))
    }

    @Test fun repairsOnlyHyphensThatSplitAWord() {
        fun two(first: String, second: String, vararg more: Row) = copy(Row(first, 0, 0), Row(second, 0, 30), *more) { all -> 0..all - more.sumOf { wordPattern.findAll(it.text).count() } }
        assertEquals("the translation of it all", two("the transla-", "tion of it all"))
        assertEquals("a soft hyphen", two("a soft hy\u00AD", "phen"))
        // Seen whole elsewhere on the screen.
        assertEquals("one rabbit ran", two("one rab-", "bit ran", Row("rabbit", 0, 300)))
        // No evidence, or evidence of a real compound: the hyphen stays.
        assertEquals("making a daisy-chain now", two("making a daisy-", "chain now"))
        assertEquals("a long-term plan", two("a long-", "term plan"))
        assertEquals("in Mid-March only", two("in Mid-", "March only"))
        assertEquals("Groß- und Klein", two("Groß-", "und Klein"))
    }

    @Test fun textHyphenatedAtItsMarginIsRepairedThroughout() {
        assertEquals(
            "having peeped into the garden",
            copy(Row("having pee-", 0, 0), Row("ped into the gar-", 0, 30), Row("den", 0, 60)).replace("  ", " "),
        )
    }

    @Test fun rightToLeftRowsWrapAtTheLeftMargin() {
        assertEquals(
            "כל בני האדם נולדו בני חורין",
            copy(Row("כל בני האדם", 0, 0, rtl = true, right = 400), Row("נולדו בני חורין", 0, 30, rtl = true, right = 400)).replace("\n", " "),
        )
    }
}
