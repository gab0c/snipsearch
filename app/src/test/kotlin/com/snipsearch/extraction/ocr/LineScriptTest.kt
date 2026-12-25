package com.snipsearch.extraction.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineScriptTest {
    private companion object {
        const val COMMON = 0
        const val LATIN = 1
        const val HAN = 4
        const val KANA = 5
        const val ARABIC = 7
        const val THAI = 10
    }

    private fun line(vararg steps: Int, glyphs: List<LineGlyph> = emptyList()): LineScript {
        val probabilities = FloatArray(steps.size * LineScript.SCRIPTS)
        steps.forEachIndexed { step, script ->
            for (other in 0 until LineScript.SCRIPTS) probabilities[step * LineScript.SCRIPTS + other] = 0.01f
            probabilities[step * LineScript.SCRIPTS + script] = 0.89f
        }
        return LineScript.of(probabilities, steps.size) { glyphs }
    }

    private fun repeated(script: Int, count: Int) = IntArray(count) { script }

    @Test
    fun findsTheScriptOfALineAndLeavesLatinAlone() {
        assertEquals(ScriptReader.THAI, line(*repeated(THAI, 12)).reader)
        assertNull(line(*repeated(LATIN, 40)).reader)
        val chinese = line(*repeated(HAN, 20))
        assertNull(chinese.reader)
        assertTrue(chinese.han)
        // One doubtful step in an English line is noise.
        assertNull(line(*repeated(LATIN, 40), THAI).reader)
    }

    @Test
    fun aRecognizerOpensOnlyForALineWithClearSigns() {
        val latin = line(*repeated(LATIN, 30))
        val weak = line(*repeated(LATIN, 14), *repeated(THAI, 3))
        val clear = line(*repeated(THAI, 16))
        assertEquals(listOf(0, 0, 2), listOf(latin, weak, clear).map { it.evidence })
        assertEquals(2, line(*repeated(LATIN, 40), *repeated(THAI, 12)).evidence)
        assertEquals(emptyMap<ScriptReader, List<Int>>(), LineScript.plan(listOf(latin, weak, null)))
        assertEquals(mapOf(ScriptReader.THAI to listOf(1, 2)), LineScript.plan(listOf(latin, weak, clear)))
    }

    @Test
    fun oneShortLabelCouldBeAnIconSoItTakesTwo() {
        val label = line(*repeated(ARABIC, 8))
        assertEquals(emptyMap<ScriptReader, List<Int>>(), LineScript.plan(listOf(label)))
        assertEquals(mapOf(ScriptReader.ARABIC to listOf(0, 1)), LineScript.plan(listOf(label, label)))
    }

    @Test
    fun kanjiLinesFollowTheKanaOfAJapaneseScreenButNotOneJapaneseComment() {
        val kana = line(*repeated(KANA, 10), *repeated(HAN, 6))
        val han = line(*repeated(HAN, 12))
        assertEquals(mapOf(ScriptReader.JAPANESE to listOf(0, 1, 2)), LineScript.plan(listOf(kana, han, kana)))
        assertEquals(mapOf(ScriptReader.JAPANESE to listOf(1)), LineScript.plan(listOf(han, kana, han, han)))
    }

    @Test
    fun aReadingCountsOnlyWithLettersOfItsScript() {
        assertTrue(LineScript.accept(ScriptReader.JAPANESE, "ひらがなと漢字"))
        assertTrue(LineScript.accept(ScriptReader.JAPANESE, "友達を追加"))
        assertTrue(LineScript.accept(ScriptReader.THAI, "Bangkok (กรุงเทพฯ) is the capital"))
        assertTrue(LineScript.accept(ScriptReader.DEVANAGARI, "है"))
        assertFalse(LineScript.accept(ScriptReader.THAI, "dat ten la"))
        assertFalse(LineScript.accept(ScriptReader.JAPANESE, "第十六名"))
        assertTrue(LineScript.accept(ScriptReader.JAPANESE, "駅前広場", hanLine = true))
        assertFalse(LineScript.accept(ScriptReader.ARABIC, "2024"))
    }

    @Test
    fun rightToLeftLinesKeepTinysNumbersAndSendTheRestToTheirRecognizer() {
        // "ARABIC 969 ARABIC", with Tiny's garbage for the Arabic parts.
        val steps = repeated(ARABIC, 10) + repeated(COMMON, 8) + repeated(ARABIC, 10)
        val glyphs = listOf(
            LineGlyph("j", 2, 3, 0.5f, false), LineGlyph("l", 7, 8, 0.9f, false),
            LineGlyph("9", 11, 12, 0.99f, true), LineGlyph("6", 13, 14, 0.99f, false), LineGlyph("9", 15, 16, 0.99f, false),
            LineGlyph("人", 22, 23, 0.6f, true),
        )
        val segments = line(*steps, glyphs = glyphs).segments
        assertEquals(listOf(true, false, true), segments.map { it.foreign })
        assertTrue(segments[1].start in 8.0..11.0 && segments[1].end in 16.0..20.0)
        assertEquals(0.0, segments.first().start, 0.0)
        assertEquals(28.0, segments.last().end, 0.0)
        assertTrue(segments.zipWithNext().all { (a, b) -> a.end <= b.start })
    }

    @Test
    fun aStrayDigitLookAlikeInsideArabicIsNotKept() {
        val glyphs = listOf(LineGlyph("1", 4, 5, 0.95f, false))
        assertEquals(listOf(true), line(*repeated(ARABIC, 10), glyphs = glyphs).segments.map { it.foreign })
    }
}
