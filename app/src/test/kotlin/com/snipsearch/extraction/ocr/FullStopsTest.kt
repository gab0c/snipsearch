package com.snipsearch.extraction.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class FullStopsTest {
    private val width = 160
    private val height = 48

    /** A dark line on white with [boxes] of ink, each left, top, right, bottom. */
    private fun line(vararg boxes: IntArray): FloatArray {
        val planar = FloatArray(3 * width * height) { 0.96f }
        for ((left, top, right, bottom) in boxes) {
            for (plane in 0..2) for (y in top until bottom) for (x in left until right) planar[(plane * height + y) * width + x] = -0.9f
        }
        return planar
    }

    private fun find(vararg boxes: IntArray) = FullStops.find(line(*boxes), width, width, height)

    @Test
    fun findsAStopOnTheBaselineButNotAZeroALetterDotOrAColon() {
        val word = intArrayOf(80, 6, 150, 42)
        assertEquals(listOf(6.5), find(word, intArrayOf(49, 28, 55, 34)))
        assertEquals("a zero sits higher", emptyList<Double>(), find(word, intArrayOf(49, 18, 55, 24)))
        assertEquals("a letter's dot has the letter above it", emptyList<Double>(), find(word, intArrayOf(40, 10, 66, 24), intArrayOf(49, 36, 55, 42)))
        assertEquals("a colon is taller", emptyList<Double>(), find(word, intArrayOf(49, 14, 55, 20), intArrayOf(49, 28, 55, 34)))
        assertEquals(emptyList<Double>(), FullStops.find(FloatArray(3 * width * height), width, width, height))
    }

    @Test
    fun aStopEndsTheWordOnItsRightAndPartsItFromTheNextSentence() {
        // "است. این" read as one word, from left to right as it appears.
        val glyphs = "نیاتسا".mapIndexed { i, c -> LineGlyph(c.toString(), 2 * i, 2 * i + 1, 0.9f, spaced = false) }
        assertEquals(listOf("نیا", ".تسا"), FullStops.insert(glyphs, listOf(5.5)).toWords().map { it.text })
        // At the left end of the line it closes the last sentence.
        assertEquals(listOf(".نیاتسا"), FullStops.insert(glyphs, listOf(0.2)).toWords().map { it.text })
    }

    @Test
    fun aMarkThatWasReadIsNotDoubled() {
        val glyphs = listOf(LineGlyph("؟", 1, 2, 0.9f, spaced = false), LineGlyph("ب", 4, 5, 0.9f, spaced = false))
        assertEquals(listOf("؟ب"), FullStops.insert(glyphs, listOf(2.0)).toWords().map { it.text })
    }
}
