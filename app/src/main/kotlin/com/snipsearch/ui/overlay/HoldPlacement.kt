package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** How a held button lays out its choices. */
internal enum class HoldArrangement {
    /** Equal tiles on an arc around the finger. */
    WHEEL,

    /** Two pills, the first diagonally above the button and the second diagonally below it. */
    UP_DOWN,
}

/** Distances for placing choices, in pixels. */
internal class HoldSpacing(
    /** Between two choices, and between a choice and the button. */
    val gap: Float,
    /** From the finger's centre to the nearest edge of a choice, so the fingertip covers none. */
    val finger: Float,
)

/** Where each choice goes, in the order given. Every rectangle stays inside [area] when it can fit there at all. */
internal fun holdChoiceRects(
    arrangement: HoldArrangement,
    sizes: List<IntSize>,
    finger: Offset,
    button: Rect,
    area: Rect,
    spacing: HoldSpacing,
    rtl: Boolean,
): List<Rect> = when {
    sizes.isEmpty() -> emptyList()
    arrangement == HoldArrangement.UP_DOWN && sizes.size == 2 -> upDownRects(sizes, button, area, spacing, rtl)
    else -> wheelRects(sizes, finger, button, area, spacing, rtl)
}

/**
 * The tightest arc that keeps every tile on screen, apart from the others and clear of the finger
 * and the button. It opens upward, away from the hand, unless an edge makes another way shorter.
 */
private fun wheelRects(
    sizes: List<IntSize>,
    finger: Offset,
    button: Rect,
    area: Rect,
    spacing: HoldSpacing,
    rtl: Boolean,
): List<Rect> {
    val cell = IntSize(sizes.maxOf { it.width }, sizes.maxOf { it.height })
    val step = (spacing.gap / 2).coerceAtLeast(1f)
    val furthest = 3 * hypot(cell.width.toFloat(), cell.height.toFloat()) + spacing.finger
    val covered = button.inflate(spacing.gap)
    // At a screen edge a tile slides along the edge instead of pushing the whole arc away.
    fun tile(angle: Float, radius: Float) = Rect(finger + Offset(cos(angle), sin(angle)) * radius, cell).movedInside(area)
    fun free(tile: Rect) = tile.inside(area) && !tile.overlaps(covered) && tile.distanceTo(finger) >= spacing.finger
    fun apart(a: Rect, b: Rect) = !a.inflate(spacing.gap / 2).overlaps(b.inflate(spacing.gap / 2))
    var best: List<Rect>? = null
    var bestCost = Float.POSITIVE_INFINITY
    for (turn in 0..180 step 15) for (side in if (turn == 0 || turn == 180) listOf(1) else listOf(-1, 1)) {
        for (spread in 40..100 step 10) {
            val angles = sizes.indices.map { (-90 + side * turn + (it - (sizes.size - 1) / 2f) * spread) * PI.toFloat() / 180f }
            var radius = spacing.finger
            var tiles: List<Rect>? = null
            while (radius <= furthest && tiles == null) {
                val ring = angles.map { tile(it, radius) }
                if (ring.all(::free) && ring.indices.none { a -> (a + 1..ring.lastIndex).any { b -> !apart(ring[a], ring[b]) } }) tiles = ring
                else radius += step
            }
            val arc = tiles?.toMutableList() ?: continue
            // Then each tile comes in as far as it can, the middle one first.
            for (index in arc.indices.sortedBy { abs(it - (sizes.size - 1) / 2f) }) {
                var near = radius - step
                while (near >= spacing.finger) {
                    val closer = tile(angles[index], near)
                    if (!free(closer) || arc.indices.any { it != index && !apart(closer, arc[it]) }) break
                    arc[index] = closer
                    near -= step
                }
            }
            // The reach matters most, but a turned wheel, or one wide enough to put tiles level with
            // the finger where the hand is, costs too.
            val wide = ((sizes.size - 1) / 2f * spread - 60f).coerceAtLeast(0f)
            val reach = arc.map { it.distanceTo(finger) }
            val cost = reach.average().toFloat() + reach.max() / 2 + (minOf(turn, 45) + wide) * spacing.gap / 12
            if (cost < bestCost) {
                best = arc
                bestCost = cost
            }
        }
    }
    // A wide button pushes an arc far away. A row along its edge is then the shorter reach.
    fun reach(tiles: List<Rect>) = tiles.maxOf { it.distanceTo(finger) }
    val row = listOf(true, false).map { rowRects(sizes.size, cell, finger, button, area, spacing, it) }
        .filter { tiles -> tiles.all { it.inside(area) && !it.overlaps(button) && it.distanceTo(finger) >= spacing.finger - 0.5f } }
        .minByOrNull(::reach)
    val arc = best
    val tiles = when {
        arc == null -> row ?: rowRects(sizes.size, cell, finger, button, area, spacing, above = button.top - area.top >= area.bottom - button.bottom)
        row != null && reach(row) + spacing.gap < reach(arc) -> row
        else -> arc
    }
    // Read in the usual order whichever way the wheel opens.
    val centres = tiles.map { it.center }
    val across = centres.maxOf { it.x } - centres.minOf { it.x } >= centres.maxOf { it.y } - centres.minOf { it.y }
    return tiles.sortedBy { if (!across) it.center.y else if (rtl) -it.center.x else it.center.x }
}

/** Rows along the button's top or bottom edge, as close to the finger as the area allows. */
private fun rowRects(count: Int, cell: IntSize, finger: Offset, button: Rect, area: Rect, spacing: HoldSpacing, above: Boolean): List<Rect> {
    val perRow = ((area.width + spacing.gap) / (cell.width + spacing.gap)).toInt().coerceIn(1, count)
    val rows = (count + perRow - 1) / perRow
    val height = rows * (cell.height + spacing.gap) - spacing.gap
    val width = perRow * (cell.width + spacing.gap) - spacing.gap
    val clear = if (above) {
        minOf(button.top - spacing.gap, finger.y - spacing.finger) - height
    } else {
        maxOf(button.bottom + spacing.gap, finger.y + spacing.finger)
    }
    val top = clear.within(area.top, area.bottom - height)
    val left = (finger.x - width / 2).within(area.left, area.right - width)
    return List(count) { index ->
        val x = left + index % perRow * (cell.width + spacing.gap)
        val y = top + index / perRow * (cell.height + spacing.gap)
        Rect(x, y, x + cell.width, y + cell.height)
    }
}

/**
 * Up and towards the reading direction, then down. A choice with no room above or below moves level
 * with the button instead, and beyond the other choice if there is no room beside it either.
 */
private fun upDownRects(sizes: List<IntSize>, button: Rect, area: Rect, spacing: HoldSpacing, rtl: Boolean): List<Rect> {
    val gap = spacing.gap
    fun at(size: IntSize, top: Float): Rect {
        val left = (if (rtl) button.center.x - size.width else button.center.x).within(area.left, area.right - size.width)
        return Rect(left, top, left + size.width, top + size.height)
    }
    fun beside(size: IntSize): Rect? {
        val top = (button.center.y - size.height / 2f).within(area.top, area.bottom - size.height)
        val right = Rect(button.right + gap, top, button.right + gap + size.width, top + size.height)
        val left = Rect(button.left - gap - size.width, top, button.left - gap, top + size.height)
        return (if (rtl) listOf(left, right) else listOf(right, left)).firstOrNull { it.inside(area) }
    }
    val (first, second) = sizes
    val above = at(first, button.top - gap - first.height).takeIf { it.inside(area) }
    val below = at(second, button.bottom + gap).takeIf { it.inside(area) }
    val up = above
        ?: beside(first)?.let { if (below != null) it.above(below, gap) else it }
        ?: at(first, button.bottom + gap)
    val down = when {
        below == null -> beside(second)?.below(up, gap) ?: at(second, up.top - gap - second.height)
        below.inflate(gap / 2).overlaps(up.inflate(gap / 2)) -> at(second, up.bottom + gap)
        else -> below
    }
    return listOf(up, down).map { it.movedInside(area) }
}

private fun Rect(centre: Offset, size: IntSize) = Rect(
    centre.x - size.width / 2f, centre.y - size.height / 2f, centre.x + size.width / 2f, centre.y + size.height / 2f,
)

private fun Float.within(low: Float, high: Float) = coerceIn(low, maxOf(low, high))

private fun Rect.inside(area: Rect) =
    left >= area.left && top >= area.top && right <= area.right && bottom <= area.bottom

private fun Rect.above(other: Rect, gap: Float) = translate(0f, minOf(0f, other.top - gap - bottom))
private fun Rect.below(other: Rect, gap: Float) = translate(0f, maxOf(0f, other.bottom + gap - top))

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
