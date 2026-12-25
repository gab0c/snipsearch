package com.snipsearch.extraction.ocr

import kotlin.math.abs

/**
 * The Arabic recognizer never reads a full stop. It takes one for a letter's dot, which also joins the last
 * word of a sentence to the first of the next. On the line it is plain to see: a small round blob on the
 * baseline with nothing above or below it. An Arabic or Persian zero looks alike but sits higher.
 */
internal object FullStops {
    private const val MAX_SIZE = 0.25
    private const val MIN_CENTER = 0.58

    /** The centers of the full stops in a rectified line, in steps. */
    fun find(planar: FloatArray, width: Int, contentWidth: Int, height: Int): List<Double> {
        val plane = width * height
        fun shade(x: Int, y: Int) = (y * width + x).let { planar[it] + planar[plane + it] + planar[2 * plane + it] } / 3
        // The background is the most common shade, and ink what differs from it by a good part of the strongest.
        val histogram = IntArray(LEVELS)
        fun level(shade: Float) = ((shade + 1) / 2 * (LEVELS - 1)).toInt().coerceIn(0, LEVELS - 1)
        for (y in 0 until height) for (x in 0 until contentWidth) histogram[level(shade(x, y))]++
        val background = histogram.indices.maxBy { histogram[it] }
        val strongest = histogram.indices.filter { histogram[it] > 0 }.maxOf { abs(it - background) }
        val threshold = maxOf(MIN_CONTRAST, strongest * 3 / 10)
        val tops = IntArray(contentWidth) { -1 }
        val bottoms = IntArray(contentWidth)
        for (x in 0 until contentWidth) for (y in 0 until height) {
            if (abs(level(shade(x, y)) - background) <= threshold) continue
            if (tops[x] < 0) tops[x] = y
            bottoms[x] = y + 1
        }
        histogram.fill(0)
        val inked = tops.indices.filter { tops[it] >= 0 }
        if (inked.isEmpty()) return emptyList()
        val top = inked.minOf { tops[it] }
        val size = inked.maxOf { bottoms[it] } - top
        val stops = ArrayList<Double>()
        var x = 0
        while (x < contentWidth) {
            if (tops[x] < 0) {
                x++
                continue
            }
            var end = x + 1
            while (end < contentWidth && tops[end] >= 0) end++
            val blobTop = (x until end).minOf { tops[it] }
            val blobBottom = (x until end).maxOf { bottoms[it] }
            val blobWidth = end - x
            val blobHeight = blobBottom - blobTop
            if (blobWidth in 2..(MAX_SIZE * size).toInt() && blobHeight in 2..(MAX_SIZE * size).toInt() &&
                blobWidth <= 2 * blobHeight && blobHeight <= 2 * blobWidth &&
                (blobTop + blobBottom) / 2.0 - top >= MIN_CENTER * size
            ) {
                stops += (x + end) / 2.0 / STEP_PIXELS
            }
            x = end
        }
        return stops
    }

    /**
     * [glyphs] of a right-to-left line, as they appear from left to right, with a full stop at each of [stops]:
     * attached to the character on its right, which ends the sentence, and apart from the next one on its left.
     */
    fun insert(glyphs: List<LineGlyph>, stops: List<Double>): List<LineGlyph> {
        val result = glyphs.toMutableList()
        for (stop in stops) {
            val at = result.indexOfFirst { it.center >= stop }.let { if (it < 0) result.size else it }
            if (listOfNotNull(result.getOrNull(at - 1), result.getOrNull(at)).any { it.text in MARKS && abs(it.center - stop) <= 1.6 }) continue
            if (at < result.size) result[at] = result[at].let { LineGlyph(it.text, it.firstStep, it.endStep, it.confidence, spaced = false) }
            result.add(at, LineGlyph(".", stop.toInt(), stop.toInt() + 1, 1f, spaced = at > 0))
        }
        return result
    }

    private const val LEVELS = 256
    private const val MIN_CONTRAST = 20
    private const val STEP_PIXELS = 8

    /** Marks with a dot of their own on the baseline. */
    private const val MARKS = ".:،؛؟!"
}

internal val LineGlyph.center: Double get() = (firstStep + endStep) / 2.0

/** Joins characters into words where a space came before one. */
internal fun List<LineGlyph>.toWords(): List<DecodedWord> {
    val words = ArrayList<DecodedWord>()
    var start = 0
    for (i in indices) {
        if (i + 1 < size && !this[i + 1].spaced) continue
        val word = subList(start, i + 1)
        val steps = word.sumOf { it.endStep - it.firstStep }
        val confidence = word.sumOf { it.confidence.toDouble() * (it.endStep - it.firstStep) } / steps
        words += DecodedWord(word.joinToString("") { it.text }, word.first().firstStep, word.last().endStep, confidence.toFloat())
        start = i + 1
    }
    return words
}
