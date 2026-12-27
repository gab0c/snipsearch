package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.hypot

/** Distances for placing held-button choices, in pixels. */
internal class HoldSpacing(
    /** Minimum space between adjacent choices. */
    val gap: Float,
    /** Between the button's edge and a choice level with it, keeping the choice clear of the fingertip. */
    val clearance: Float,
    /** How much closer to the button a side fan's slots sit once they are [gap] above or below it. */
    val bow: Float,
)

/**
 * Fixed slots for a held button's choices, measured strictly from [button] (never from the finger)
 * and always keeping input order. Layouts are tried in fixed order and the first that fits wins:
 * 1. Start-side fan (left in LTR, right in RTL): up-start, start, down-start on one arc.
 * 2. End-side fan: horizontal mirror of the start-side fan.
 * 3. Single row directly above [button].
 * 4. Single row directly below [button].
 *
 * With [column] a single column above or below [button] comes first, with the first choice nearest the button.
 */
internal fun holdChoiceRects(
    sizes: List<IntSize>,
    button: Rect,
    area: Rect,
    spacing: HoldSpacing,
    rtl: Boolean,
    column: Boolean = false,
): List<Rect> {
    if (sizes.isEmpty()) return emptyList()
    if (column) columnBeside(sizes, button, area, spacing)?.let { return it }
    val startSide = if (rtl) 1 else -1
    return sideFan(sizes, button, area, spacing, startSide)
        ?: sideFan(sizes, button, area, spacing, -startSide)
        ?: rowBeside(sizes, button, area, spacing, above = true, rtl = rtl)
        ?: rowBeside(sizes, button, area, spacing, above = false, rtl = rtl)
        ?: fallbackRows(sizes, button, area, spacing, above = button.top - area.top >= area.bottom - button.bottom, rtl = rtl)
}

/**
 * How wide a choice may be. When the roomier side of [button] offers at least [readable], that room is the
 * limit: a long name wraps, and the choices still open to the side. Otherwise any width works while a stack
 * of [count] choices up to [height] tall fits above or below [button]. In a shorter window they must fit
 * beside it or in one row, or one would end up under the finger.
 */
internal fun widestHoldChoice(
    count: Int, height: Float, button: Rect, area: Rect, spacing: HoldSpacing, readable: Float = Float.POSITIVE_INFINITY,
): Float {
    val stack = count * height + spacing.gap * (count - 1)
    val beside = maxOf(button.left - area.left, area.right - button.right) - spacing.clearance
    if (beside >= readable && stack <= area.height) return beside
    if (maxOf(button.top - area.top, area.bottom - button.bottom) >= stack + spacing.clearance) return maxOf(area.width, 0f)
    val row = (area.width - spacing.gap * (count - 1)) / count.coerceAtLeast(1)
    return maxOf(beside, row, 0f)
}

/**
 * Choices stacked top-to-bottom on [side] (-1 left, +1 right) of [button], bending in around it
 * above and below. Returns null if the fan cannot stay completely inside [area].
 */
private fun sideFan(
    sizes: List<IntSize>,
    button: Rect,
    area: Rect,
    spacing: HoldSpacing,
    side: Int,
): List<Rect>? {
    val gap = spacing.gap
    val totalHeight = sizes.sumOf { it.height } + gap * (sizes.size - 1)
    if (totalHeight > area.height + 0.01f) return null
    var y = (button.center.y - totalHeight / 2f).within(area.top, area.bottom - totalHeight)
    val rects = ArrayList<Rect>(sizes.size)
    for (size in sizes) {
        val top = y
        val bottom = top + size.height
        val dy = maxOf(button.top - bottom, top - button.bottom, 0f)
        val dx = spacing.clearance - spacing.bow * (dy / gap).coerceAtMost(1f)
        val left = if (side < 0) button.left - dx - size.width else button.right + dx
        val rect = Rect(left, top, left + size.width, bottom)
        if (!rect.inside(area)) return null
        rects += rect
        y = bottom + gap
    }
    return rects
}

/** One column on the side of [button] with more room, reading outwards from it. Null if it is too tall for that side. */
private fun columnBeside(sizes: List<IntSize>, button: Rect, area: Rect, spacing: HoldSpacing): List<Rect>? {
    val above = button.top - area.top >= area.bottom - button.bottom
    var edge = if (above) button.top - spacing.clearance else button.bottom + spacing.clearance
    return sizes.map { size ->
        val top = if (above) edge - size.height else edge
        val left = (button.center.x - size.width / 2f).within(area.left, area.right - size.width)
        edge = if (above) top - spacing.gap else top + size.height + spacing.gap
        Rect(left, top, left + size.width, top + size.height).also { if (!it.inside(area)) return null }
    }
}

/** Single row directly above or below [button], clamped horizontally inside [area] in reading order. */
private fun rowBeside(
    sizes: List<IntSize>,
    button: Rect,
    area: Rect,
    spacing: HoldSpacing,
    above: Boolean,
    rtl: Boolean,
): List<Rect>? {
    val gap = spacing.gap
    val clearance = spacing.clearance
    val totalWidth = sizes.sumOf { it.width } + gap * (sizes.size - 1)
    if (totalWidth > area.width + 0.01f) return null
    val rowHeight = sizes.maxOf { it.height }
    val rowTop = if (above) button.top - clearance - rowHeight else button.bottom + clearance
    if (rowTop < area.top - 0.01f || rowTop + rowHeight > area.bottom + 0.01f) return null
    val startX = (button.center.x - totalWidth / 2f).within(area.left, area.right - totalWidth)
    val rects = ArrayList<Rect>(sizes.size)
    var x = if (rtl) startX + totalWidth else startX
    for (size in sizes) {
        val left = if (rtl) x - size.width else x
        val top = if (above) button.top - clearance - size.height else button.bottom + clearance
        rects += Rect(left, top, left + size.width, top + size.height)
        x = if (rtl) left - gap else left + size.width + gap
    }
    return rects
}

/** Last-resort wrapped rows when a tiny window cannot fit a side fan or single row cleanly. */
private fun fallbackRows(
    sizes: List<IntSize>,
    button: Rect,
    area: Rect,
    spacing: HoldSpacing,
    above: Boolean,
    rtl: Boolean,
): List<Rect> {
    val gap = spacing.gap
    val rows = mutableListOf<MutableList<Pair<Int, IntSize>>>()
    var rowWidth = 0f
    for ((index, size) in sizes.withIndex()) {
        val nextWidth = if (rows.isEmpty()) size.width.toFloat() else rowWidth + gap + size.width
        if (rows.isEmpty() || nextWidth > area.width + 0.01f) {
            rows += mutableListOf(index to size)
            rowWidth = size.width.toFloat()
        } else {
            rows.last() += index to size
            rowWidth = nextWidth
        }
    }
    val rowHeights = rows.map { row -> row.maxOf { it.second.height } }
    val totalHeight = rowHeights.sum() + gap * (rows.size - 1)
    val desiredTop = if (above) button.top - spacing.clearance - totalHeight else button.bottom + spacing.clearance
    var y = desiredTop.within(area.top, area.bottom - totalHeight)
    val result = arrayOfNulls<Rect>(sizes.size)
    rows.forEachIndexed { rowIndex, row ->
        val width = row.sumOf { it.second.width } + gap * (row.size - 1)
        val startX = (button.center.x - width / 2f).within(area.left, area.right - width)
        var x = if (rtl) startX + width else startX
        for ((index, size) in row) {
            val left = if (rtl) x - size.width else x
            result[index] = Rect(left, y, left + size.width, y + size.height).movedInside(area)
            x = if (rtl) left - gap else left + size.width + gap
        }
        y += rowHeights[rowIndex] + gap
    }
    return result.map { requireNotNull(it) }
}

private fun Float.within(low: Float, high: Float) = coerceIn(low, maxOf(low, high))

private fun Rect.inside(area: Rect) =
    left >= area.left - 0.01f && top >= area.top - 0.01f && right <= area.right + 0.01f && bottom <= area.bottom + 0.01f

private fun Rect.movedInside(area: Rect) = translate(
    left.within(area.left, area.right - width) - left, top.within(area.top, area.bottom - height) - top,
)

/** The shortest distance from [point] to this rectangle; 0 inside it. */
internal fun Rect.distanceTo(point: Offset): Float = hypot(
    maxOf(left - point.x, point.x - right, 0f), maxOf(top - point.y, point.y - bottom, 0f),
)

/**
 * The choice a finger at [point] would pick, or -1. Nothing is picked on the button. Off it, the
 * nearest choice within [reach] is, so a short drag towards a choice is enough.
 */
internal fun heldChoiceAt(point: Offset, button: Rect, choices: List<Rect>, reach: Float): Int {
    if (button.contains(point)) return -1
    return choices.indices.minByOrNull { choices[it].distanceTo(point) }
        ?.takeIf { choices[it].distanceTo(point) <= reach } ?: -1
}

/** The choice an arrow key moves to from [from]: the nearest one that way, or [from] when there is none. */
internal fun choiceTowards(choices: List<Rect>, from: Int, dx: Int, dy: Int): Int {
    val start = choices.getOrNull(from)?.center ?: return from
    return choices.indices.filter { it != from }
        .filter { val delta = choices[it].center - start; delta.x * dx + delta.y * dy > 1f }
        .minByOrNull { val delta = choices[it].center - start; if (dx != 0) abs(delta.x) + abs(delta.y) / 4 else abs(delta.y) + abs(delta.x) / 4 }
        ?: from
}
