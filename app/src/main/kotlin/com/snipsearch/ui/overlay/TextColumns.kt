package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

/** Words grouped into rows as they look: text recognized as one line can still span two columns. */
private class TextRows(words: List<SelectableWord>, rects: List<Rect>) {
    val of = IntArray(rects.size)
    val bounds: List<Rect>

    init {
        val found = mutableListOf<Rect>()
        for (index in rects.indices) {
            val rect = rects[index]
            val row = found.lastOrNull()
            val gap = if (row == null) 0f else maxOf(rect.left - row.right, row.left - rect.right)
            if (row != null && words[index].block == words[index - 1].block && gap < 2 * rect.height &&
                rect.top < row.bottom && rect.bottom > row.top
            ) {
                found[found.lastIndex] = Rect(minOf(row.left, rect.left), minOf(row.top, rect.top), maxOf(row.right, rect.right), maxOf(row.bottom, rect.bottom))
            } else {
                found += rect
            }
            of[index] = found.lastIndex
        }
        bounds = found
    }
}

private fun sharesColumn(a: Rect, b: Rect) = minOf(a.right, b.right) > maxOf(a.left, b.left)

private fun isBeside(a: Rect, b: Rect) =
    minOf(a.bottom, b.bottom) - maxOf(a.top, b.top) >= minOf(a.height, b.height) / 2

/**
 * The words [selection] covers. Text is recognized from top to bottom across the whole screen, so a
 * range down one column also spans the rows of the column beside it. Those are left out when both
 * ends of the selection are in one column and the rows are in another. It takes two rows beside this
 * column, in the selection or just around it, to make another: a label next to a single time or
 * price stays, and so does a row with nothing beside it.
 */
internal fun selectedWords(words: List<SelectableWord>, selection: IntRange?): List<Int> {
    if (selection == null || selection.isEmpty() || selection.first !in words.indices || selection.last !in words.indices) return emptyList()
    val rows = TextRows(words, words.map { it.bounds.run { Rect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()) } })
    val from = rows.of[selection.first]
    val to = rows.of[selection.last]
    val ends = listOf(rows.bounds[from], rows.bounds[to])
    if (!sharesColumn(ends[0], ends[1])) return selection.toList()
    val near = rows.bounds.subList(rows.reach(from, -1), rows.reach(to, 1) + 1)
    val (inside, outside) = near.partition { row -> ends.any { sharesColumn(it, row) } }
    val beside = outside.filter { row -> inside.any { isBeside(it, row) } }
    return selection.filter { index ->
        val row = rows.bounds[rows.of[index]]
        ends.any { sharesColumn(it, row) } || beside.count { sharesColumn(it, row) } < 2
    }
}

/** The furthest row near [row], going up or down by [step], before a gap that separates sections. */
private fun TextRows.reach(row: Int, step: Int): Int {
    var at = row
    repeat(NEARBY_ROWS) {
        val next = bounds.getOrNull(at + step) ?: return at
        val gap = if (step < 0) bounds[at].top - next.bottom else next.top - bounds[at].bottom
        if (gap > maxOf(next.height, bounds[at].height) * 3 / 2) return at
        at += step
    }
    return at
}

/** How many rows around a selection show whether the rows beside it form a column. */
private const val NEARBY_ROWS = 4

/**
 * The text a dragged handle can reach. A handle that strays into the gap between columns, or past a
 * short row's end, must not take the closest word of the other column.
 */
internal class HandleReach(words: List<SelectableWord>, private val rects: List<Rect>) {
    private val rows = TextRows(words, rects)

    /**
     * The word for a handle at [point], whose other end is [fixed] and which is now at [current].
     * Words above and below either end are always in reach. Another column's word is only when the
     * finger is on it and at least [margin] past the edge of this column.
     */
    fun wordAt(point: Offset, fixed: Int, current: Int, margin: Float): Int {
        if (fixed !in rects.indices || current !in rects.indices) return nearestWord(rects, point)
        val ends = listOf(rows.bounds[rows.of[fixed]], rows.bounds[rows.of[current]])
        val touched = rects.indexOfFirst { it.contains(point) }
        if (touched >= 0 && ends.all { maxOf(it.left - point.x, point.x - it.right) > margin }) return touched
        // The row at the finger's height first, then the closest word on it: past a short row's end
        // that is its last word, not a longer row's word above or below.
        var best = current
        var bestDown = Float.POSITIVE_INFINITY
        var bestAcross = Float.POSITIVE_INFINITY
        for (index in rects.indices) {
            val row = rows.bounds[rows.of[index]]
            if (ends.none { sharesColumn(it, row) }) continue
            val down = maxOf(row.top - point.y, point.y - row.bottom, 0f)
            val across = maxOf(rects[index].left - point.x, point.x - rects[index].right, 0f)
            if (down < bestDown || down == bestDown && across < bestAcross) {
                best = index
                bestDown = down
                bestAcross = across
            }
        }
        return best
    }
}
