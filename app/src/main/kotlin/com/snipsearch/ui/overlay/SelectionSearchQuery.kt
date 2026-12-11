package com.snipsearch.ui.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/**
 * Turns a text selection into a search query. Words are whitespace-delimited, so a selection
 * keeps the punctuation attached to its first and last words ("Fuji.", "Hokusai),"). Search
 * drops what only belongs to the surrounding sentence; Copy keeps the exact selection.
 */
internal object SelectionSearchQuery {
    /** Sentence and clause punctuation dropped from the end of a query (Latin, CJK, Arabic, Indic, Ethiopic). */
    private const val TRAILING = ".,;:…‥。｡．，、；：،؛۔।॥።፣፤—–―"

    /** Clause punctuation dropped from the start. `.` is kept there (".NET"), except as an ellipsis. */
    private const val LEADING = ",;:…‥，、；：،؛—–―"

    /** Bracket and quote pairs. `„` closes with `“` or `”`, so `“` is both an opener and a closer. */
    private val PAIRS = listOf(
        '(' to ')', '[' to ']', '{' to '}', '“' to '”', '„' to '“', '„' to '”', '‘' to '’',
        '«' to '»', '‹' to '›', '「' to '」', '『' to '』', '（' to '）', '［' to '］', '｛' to '｝',
        '【' to '】', '《' to '》', '〈' to '〉', '〔' to '〕', '"' to '"', '＂' to '＂',
    )
    private val openers = PAIRS.mapTo(HashSet()) { it.first }
    private val closers = PAIRS.mapTo(HashSet()) { it.second }

    /** "U.S.", "e.g.", "Ph.D.": a final dot that belongs to the abbreviation. */
    private val ABBREVIATION = Regex("(?:^|\\s)(?:\\p{L}{1,2}\\.){2,}$")

    /**
     * The query to search for [selected]: trimmed, without trailing sentence punctuation or
     * unmatched edge brackets and quotes. A selection that is nothing but punctuation is searched
     * as selected rather than emptied; null only when it is blank.
     */
    fun normalize(selected: String): String? {
        val trimmed = trimEdges(selected)
        if (trimmed.isEmpty()) return null
        var text = trimmed
        while (true) {
            val next = trimEdges(stripOnce(text))
            if (next == text) break
            text = next
        }
        return text.ifEmpty { trimmed }
    }

    private fun stripOnce(text: String): String {
        if (text.isEmpty()) return text
        val first = text.first()
        if (first == '.' && text.getOrNull(1) == '.') return text.dropWhile { it == '.' }
        if (first in LEADING || isUnmatchedLeading(text)) return text.drop(1)
        val last = text.last()
        if (last in TRAILING && !(last == '.' && ABBREVIATION.containsMatchIn(text))) return text.dropLast(1)
        if (isUnmatchedTrailing(text)) return text.dropLast(1)
        return text
    }

    private fun isUnmatchedTrailing(text: String): Boolean {
        val c = text.last()
        if (c !in openers && c !in closers) return false
        // `’` also writes apostrophes ("students’"); treat it as a quote only after punctuation.
        if (c == '’' && text.length > 1 && text[text.length - 2].isLetterOrDigit()) return false
        val prefix = text.dropLast(1)
        return PAIRS.none { (open, close) ->
            close == c && if (open == close) prefix.count { it == c } % 2 == 1
            else openDepth(prefix.asIterable(), open, close) > 0
        }
    }

    private fun isUnmatchedLeading(text: String): Boolean {
        val c = text.first()
        if (c !in openers && c !in closers) return false
        val suffix = text.drop(1)
        return PAIRS.none { (open, close) ->
            open == c && if (open == close) suffix.count { it == c } % 2 == 1
            else openDepth(suffix.reversed().asIterable(), close, open) > 0
        }
    }

    /** Unclosed [open]s left after [chars]; a stray [close] with nothing open is ignored, as in "1) … (Japan)". */
    private fun openDepth(chars: Iterable<Char>, open: Char, close: Char): Int = chars.fold(0) { depth, ch ->
        when (ch) {
            open -> depth + 1
            close -> (depth - 1).coerceAtLeast(0)
            else -> depth
        }
    }

    /** Whitespace and invisible bidi or format marks (LRM, RLM, ALM, isolates, BOM). */
    private fun trimEdges(text: String): String = text.trim { it.isWhitespace() || Character.isSpaceChar(it) || Character.getType(it) == Character.FORMAT.toInt() }
}

/** Searches the normalized form of [selected]; a blank selection submits nothing. */
internal fun searchSelection(selected: String, submit: (String) -> Unit) {
    SelectionSearchQuery.normalize(selected)?.let(submit)
}

/** Copies [selected] exactly as it was selected. */
internal fun copySelection(context: Context, label: CharSequence, selected: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, selected))
}
