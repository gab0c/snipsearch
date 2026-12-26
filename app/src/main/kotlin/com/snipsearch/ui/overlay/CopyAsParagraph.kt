package com.snipsearch.ui.overlay

import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.PixelRegion
import kotlin.math.abs

/** One row of the selection as it appears on screen. [bounds] and the word sizes describe the whole row. */
private class CopyRow(
    val text: String,
    val block: Int,
    /** Where [text] starts and ends in the block. */
    val start: Int,
    val end: Int,
    val bounds: PixelRegion,
    val firstWord: Int,
    val rtl: Boolean,
)

/** The selection with a line break wherever the screen has one. */
internal fun copyWithLineBreaks(blocks: List<AssistTextBlock>, words: List<SelectableWord>, selection: IntRange?): String =
    buildString {
        var last: CopyRow? = null
        for (row in copyRows(blocks, words, selection)) {
            last?.let { append(if (sourceBreaks(blocks, it, row) > 1) "\n\n" else "\n") }
            append(row.text)
            last = row
        }
    }

/** Line breaks in the text itself between two rows of one block; 0 where it only wrapped, or between blocks. */
private fun sourceBreaks(blocks: List<AssistTextBlock>, last: CopyRow, row: CopyRow): Int =
    if (last.block != row.block) 0 else blocks[row.block].text.substring(last.end, maxOf(last.end, row.start)).count { it == '\n' }

/**
 * The selection as running text. Rows that only wrapped at the margin are joined, a hyphen that
 * split a word is dropped, and Chinese, Japanese and Thai rows are joined without a space. Real
 * breaks stay: a new line where a paragraph, list item or column starts, and an empty line where
 * the screen leaves a gap.
 */
internal fun copyAsParagraph(blocks: List<AssistTextBlock>, words: List<SelectableWord>, selection: IntRange?): String {
    val rows = copyRows(blocks, words, selection)
    val hyphenation = Hyphenation(blocks)
    val paragraph = mutableListOf<CopyRow>()
    return buildString {
        for (row in rows) {
            val last = paragraph.lastOrNull()
            when {
                last == null -> append(row.text)
                // A block of several rows, such as a translated paragraph, knows its own breaks.
                last.block == row.block -> {
                    val breaks = sourceBreaks(blocks, last, row)
                    if (breaks == 0) joinRow(row.text, hyphenation) else append(if (breaks > 1) "\n\n" else "\n").append(row.text)
                }
                wraps(paragraph, row) -> joinRow(row.text, hyphenation)
                else -> {
                    val height = maxOf(last.bounds.height, row.bounds.height)
                    val gap = row.bounds.top - last.bounds.bottom
                    append(if (gap > height * PARAGRAPH_GAP) "\n\n" else "\n")
                    append(row.text)
                    paragraph.clear()
                }
            }
            paragraph += row
        }
    }
}

private fun copyRows(blocks: List<AssistTextBlock>, words: List<SelectableWord>, selection: IntRange?): List<CopyRow> {
    val rows = mutableListOf<CopyRow>()
    val chosen = selectedWords(words, selection)
    var next = 0
    while (next < chosen.size) {
        val first = chosen[next]
        val end = rowEnd(words, first)
        // A word left out of the selection ends the row's text there.
        var last = first
        while (++next < chosen.size && chosen[next] == last + 1 && last < end) last++
        val whole = words.subList(rowStart(words, first), end + 1)
        val from = words[first].characters.first
        val to = words[last].characters.last + 1
        rows += CopyRow(
            blocks[words[first].block].text.substring(from, to),
            words[first].block,
            from,
            to,
            PixelRegion(whole.minOf { it.bounds.left }, whole.minOf { it.bounds.top }, whole.maxOf { it.bounds.right }, whole.maxOf { it.bounds.bottom }),
            whole.first().bounds.width,
            whole.first().rtl,
        )
    }
    return rows
}

private fun rowEnd(words: List<SelectableWord>, index: Int): Int {
    var end = index
    while (end < words.lastIndex && sameRow(words[end], words[end + 1])) end++
    return end
}

private fun rowStart(words: List<SelectableWord>, index: Int): Int {
    var start = index
    while (start > 0 && sameRow(words[start - 1], words[start])) start--
    return start
}

/** Words of a block that overlap vertically share a row. */
private fun sameRow(a: SelectableWord, b: SelectableWord): Boolean = a.block == b.block &&
    minOf(a.bounds.bottom, b.bounds.bottom) - maxOf(a.bounds.top, b.bounds.top) >= minOf(a.bounds.height, b.bounds.height) / 2

/** Whether [next] carries on [paragraph] because its first word didn't fit on the row above. */
private fun wraps(paragraph: List<CopyRow>, next: CopyRow): Boolean {
    val last = paragraph.last()
    val height = maxOf(last.bounds.height, next.bounds.height)
    val gap = next.bounds.top - last.bounds.bottom
    if (abs(last.bounds.height - next.bounds.height) > height * 2 / 5) return false
    if (gap < -height / 3 || gap > height * PARAGRAPH_GAP) return false
    if (LIST_ITEM.containsMatchIn(next.text)) return false
    val bounds = paragraph.map { it.bounds } + next.bounds
    // A script without spaces breaks between any two characters, which are about as wide as they are tall.
    val needed = if (next.text.first().isUnspaced()) height else next.firstWord
    val slack = height / 2
    val fits = if (next.rtl) {
        last.bounds.left - needed - slack > bounds.minOf { it.left }
    } else {
        last.bounds.right + needed + slack < bounds.maxOf { it.right }
    }
    if (fits && !SPLIT_WORD.containsMatchIn(last.text)) return false
    // A row that starts further in than the one above opens an indented paragraph, unless the
    // text is centered or hangs under a list item.
    val indent = if (next.rtl) last.bounds.right - next.bounds.right else next.bounds.left - last.bounds.left
    val centred = abs((last.bounds.left + last.bounds.right) - (next.bounds.left + next.bounds.right)) <= height
    val hanging = paragraph.size == 1 && LIST_ITEM.containsMatchIn(last.text)
    if (indent > height * 3 / 4 && !centred && !hanging) return false
    val overlap = minOf(last.bounds.right, next.bounds.right) - maxOf(last.bounds.left, next.bounds.left)
    return overlap * 2 >= minOf(last.bounds.width, next.bounds.width)
}

/** Appends a wrapped row to the text so far. */
private fun StringBuilder.joinRow(row: String, hyphenation: Hyphenation) {
    val before = lastOrNull() ?: return append(row).let {}
    val after = row.first()
    when {
        before == SOFT_HYPHEN -> setLength(length - 1)
        before in HYPHENS && length > 1 && this[length - 2].isLetter() -> when {
            // "Groß- und Kleinschreibung", "pre- and post-war": the hyphen stands for a shared part.
            row.takeWhile { it.isLetter() }.lowercase() in CONJUNCTIONS -> append(' ')
            hyphenation.splits(this, row) -> setLength(length - 1)
        }
        before.isUnspaced() && !before.isThai() || after.isUnspaced() && !after.isThai() -> Unit
        before.isThai() && after.isThai() -> Unit
        else -> append(' ')
    }
    append(row)
}

/**
 * Decides whether a hyphen at the end of a row only split a word. "daisy-chain" looks the same when
 * it wraps at its own hyphen, so a hyphen goes only with evidence: the whole word appears elsewhere
 * on the screen, the second half is no word but a word ending, or other rows end in hyphens too,
 * which means the text is hyphenated at its margin. A hyphen that stays is easier to fix than one lost.
 */
private class Hyphenation(blocks: List<AssistTextBlock>) {
    private val seen = blocks.flatMapTo(HashSet()) { block -> WORD.findAll(block.text).map { it.value.lowercase() } }
    private val hyphenatedRows = blocks.sumOf { block -> block.text.lines().count { ROW_HYPHEN.containsMatchIn(it) } }

    fun splits(before: CharSequence, after: String): Boolean {
        val head = before.dropLast(1).takeLastWhile { it.isLetter() || it in HYPHENS }.toString()
        val tail = after.takeWhile { it.isLetter() || it in HYPHENS }
        if ((head + tail).any { it in HYPHENS } || head.length < 2 || tail.length < 2) return false
        if (!tail.all { it.isLowerCase() } || !head.drop(1).all { it.isLowerCase() }) return false
        if ("$head-$tail".lowercase() in seen) return false
        if ((head + tail).lowercase() in seen) return true
        if (head.lowercase() in COMPOUND_HEADS || tail in COMPOUND_TAILS) return false
        return tail in WORD_ENDINGS || hyphenatedRows > 1
    }
}

private fun Char.isThai() = this in '\u0E00'..'\u0EFF' || this in '\u1000'..'\u109F' || this in '\u1780'..'\u17FF'

/** Scripts and full-width punctuation written without spaces between words. Korean uses spaces. */
private fun Char.isUnspaced() = isThai() || this in '\u2E80'..'\u30FF' || this in '\u31F0'..'\u31FF' ||
    this in '\u3400'..'\u9FFF' || this in '\uF900'..'\uFAFF' || this in '\uFF00'..'\uFF9F' || isSurrogate()

private const val PARAGRAPH_GAP = 0.95f
private const val SOFT_HYPHEN = '\u00AD'
private const val HYPHENS = "-\u2010"
private val LIST_ITEM = Regex("^(?:[•‣◦▪●○–—*·-]\\s|\\(?\\d{1,3}[.)]\\s|\\(?[A-Za-z][.)]\\s)")
private val CONJUNCTIONS = setOf("and", "or", "to", "und", "oder", "bis", "en", "of", "og", "och", "eller")

private val SPLIT_WORD = Regex("\\p{L}[-\u2010\u00AD]$")
private val WORD = Regex("\\p{L}+(?:[-\u2010]\\p{L}+)*")
private val ROW_HYPHEN = Regex("\\p{Ll}[-\u2010]$")

/** Second halves that are endings, not words. */
private val WORD_ENDINGS = setOf(
    "tion", "tions", "sion", "sions", "ation", "ations", "ment", "ments", "ness", "ing", "ings", "ting", "ning", "ding", "ling",
    "ed", "ted", "er", "ers", "ter", "ters", "ly", "ally", "ity", "ties", "able", "ible", "ous", "ious", "ive", "tive", "ance",
    "ence", "ture", "tures", "tial", "cial", "ical", "ful", "less", "ism", "ist", "ized", "izing",
)

/** Common first halves of words that are written with a hyphen anyway. */
private val COMPOUND_HEADS = setOf(
    "self", "non", "well", "ill", "co", "ex", "anti", "semi", "multi", "pre", "post", "pro", "re", "all", "cross", "half",
    "high", "low", "long", "short", "real", "full", "part", "open", "closed", "one", "two", "three", "four", "five", "six",
    "seven", "eight", "nine", "ten", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety", "first",
    "second", "third", "last", "user", "time", "end", "on", "off", "in", "out", "up", "down", "over", "state", "built", "old",
    "new", "mid", "late", "early", "hard", "soft", "much", "so", "right", "left", "top", "bottom", "single", "double", "great",
    "mother", "father", "brother", "sister", "world", "year", "day", "month", "week", "man", "hand", "above", "still",
)

/** Common second halves of words that are written with a hyphen anyway. */
private val COMPOUND_TAILS = setOf(
    "based", "like", "free", "in", "up", "out", "off", "on", "by", "down", "time", "term", "end", "level", "quality", "known",
    "only", "class", "old", "friendly", "specific", "related", "wide", "made", "side", "year", "day", "hour", "minute", "first",
    "to", "the", "of", "law", "looking", "called", "sized", "style", "type", "driven", "source", "ready", "aware",
)
