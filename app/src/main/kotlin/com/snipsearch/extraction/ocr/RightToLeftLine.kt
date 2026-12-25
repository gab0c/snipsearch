package com.snipsearch.extraction.ocr

import android.icu.text.Bidi
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion

/** Puts a line read from left to right, as its characters appear on the screen, into reading order. */
internal object RightToLeftLine {
    /** A word as it appears: its characters from left to right, and its box. */
    class VisualWord(val text: String, val bounds: PixelRegion)

    /** [words] from left to right. Their boxes keep their places; the text and the word order become logical. */
    fun assemble(words: List<VisualWord>): OcrLine? {
        if (words.isEmpty()) return null
        val visual = words.joinToString(" ") { it.text }
        val rightToLeft = visual.count(::isRightToLeft)
        val leftToRight = visual.count(Char::isLetter) - visual.count { it.isLetter() && isRightToLeft(it) }
        val bidi = Bidi()
        bidi.reorderingMode = Bidi.REORDER_INVERSE_LIKE_DIRECT.toInt()
        bidi.setPara(visual, if (rightToLeft >= leftToRight) Bidi.RTL else Bidi.LTR, null)
        val logical = bidi.writeReordered(Bidi.DO_MIRRORING.toInt())
        // The input index of each output character. Mirroring swaps brackets in place, so lengths match.
        val source = bidi.visualMap
        if (logical.length != visual.length || source.size != visual.length) return null
        val owner = IntArray(visual.length) { -1 }
        var at = 0
        words.forEachIndexed { index, word ->
            owner.fill(index, at, at + word.text.length)
            at += word.text.length + 1
        }
        val ordered = ArrayList<OcrWord>(words.size)
        var start = 0
        while (start < logical.length) {
            if (logical[start] == ' ') {
                start++
                continue
            }
            var end = start
            while (end < logical.length && logical[end] != ' ') end++
            // Reordering moves whole words, except a bracket or full stop that swaps sides within its own word.
            ordered += OcrWord(start until end, words[owner[source[start]]].bounds)
            start = end
        }
        return assembleOcrLine(logical, ordered)
    }

    fun isRightToLeft(char: Char): Boolean = when (Character.getDirectionality(char)) {
        Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> true
        else -> false
    }

    /** The bracket or quote that looks like [char] in text of the other direction. */
    fun mirror(char: Char): Char = MIRRORED.indexOf(char).let { if (it < 0) char else MIRRORED[it xor 1] }

    private const val MIRRORED = "()[]{}<>«»‹›"

    /**
     * Persian and Urdu write yeh, kaf and digits with their own characters, which look like the Arabic ones in
     * most positions, so the Arabic recognizer mixes the two. A screen whose text has more letters Arabic lacks
     * than signs of Arabic gets the Persian characters, so its text can be searched and translated.
     */
    fun normalizePersian(lines: List<OcrLine>): List<OcrLine> {
        if (!isPersian(lines.joinToString("\n") { it.text })) return lines
        return lines.map { line -> line.copy(text = line.text.map(::persianForm).joinToString("")) }
    }

    fun isPersian(text: String): Boolean {
        val persian = text.count { it in "پچژگٹڈڑےں" }
        val arabic = text.count { it in "ةأإؤ" } + text.split(' ', '\n').count { it.length > 3 && it.startsWith("ال") }
        return persian > arabic
    }

    private fun persianForm(char: Char) = when (char) {
        'ي', 'ى' -> 'ی'
        'ك' -> 'ک'
        in '٠'..'٩' -> '۰' + (char - '٠')
        else -> char
    }
}
