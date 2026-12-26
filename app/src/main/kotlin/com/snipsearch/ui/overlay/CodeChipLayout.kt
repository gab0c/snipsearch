package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.snipsearch.extraction.ScreenCode
import kotlin.math.abs
import kotlin.math.roundToInt

private data class CodeGroup(val indices: List<Int>, val bounds: IntRect)

internal sealed interface PlacedCodeItem {
    val bounds: IntRect
    data class Single(val index: Int, override val bounds: IntRect, val compact: Boolean) : PlacedCodeItem
    data class Group(val indices: List<Int>, override val bounds: IntRect) : PlacedCodeItem
}

/** Whether two hit boxes clear each other by at least [clearance] pixels on at least one axis. */
internal fun hitBoxesClear(a: IntRect, b: IntRect, clearance: Int): Boolean =
    a.right + clearance <= b.left || b.right + clearance <= a.left ||
        a.bottom + clearance <= b.top || b.bottom + clearance <= a.top

internal fun placeCentered(anchor: Offset, size: IntSize, area: IntRect): IntRect {
    val w = size.width.coerceAtMost(area.width)
    val h = size.height.coerceAtMost(area.height)
    val x = (anchor.x - w / 2f).roundToInt().coerceIn(area.left, area.right - w)
    val y = (anchor.y - h / 2f).roundToInt().coerceIn(area.top, area.bottom - h)
    return IntRect(x, y, x + w, y + h)
}

/** Coalesce touching clusters until their bounding rectangles are disjoint, even at screen edges. */
private fun groupBoxes(boxes: List<IntRect>, clearance: Int): List<CodeGroup> {
    val groups = mutableListOf<CodeGroup>()
    boxes.forEachIndexed { i, initialBox ->
        var box = initialBox
        val members = mutableListOf(i)
        while (true) {
            val hit = groups.firstOrNull { !hitBoxesClear(it.bounds, box, clearance) } ?: break
            groups.remove(hit)
            members += hit.indices
            val other = hit.bounds
            box = IntRect(
                minOf(box.left, other.left),
                minOf(box.top, other.top),
                maxOf(box.right, other.right),
                maxOf(box.bottom, other.bottom),
            )
        }
        groups += CodeGroup(members.sorted(), box)
    }
    return groups
}

/**
 * Places each chip on its own symbol:
 * 1. Center full chips on each symbol inside [area].
 * 2. Drop paths on colliding chips first.
 * 3. For any remaining colliding pair, stagger one up and one down by half a measured row + [staggerGap]
 *    while keeping each chip's center inside its own symbol and clearing all other hit boxes and [avoid].
 * 4. Coalesce anything still crowded into count chips.
 */
internal fun layoutCodeChips(
    symbols: List<Rect>,
    fullSizes: List<IntSize>,
    compactSize: (Int) -> IntSize,
    area: IntRect,
    clearance: Int,
    staggerGap: Int,
    avoid: List<IntRect> = emptyList(),
): List<PlacedCodeItem> {
    val n = symbols.size
    if (n == 0) return emptyList()
    val compact = BooleanArray(n)
    val boxes = MutableList(n) { i -> placeCentered(symbols[i].center, fullSizes[i], area) }

    // Shrinking a centered box cannot create a new collision.
    for (group in groupBoxes(boxes, clearance)) {
        if (group.indices.size < 2) continue
        for (i in group.indices) {
            val size = compactSize(i)
            if (size != fullSizes[i]) {
                compact[i] = true
                boxes[i] = placeCentered(symbols[i].center, size, area)
            }
        }
    }

    // Step 3: stagger colliding pairs while keeping each chip's center inside its own symbol.
    for ((component) in groupBoxes(boxes, clearance)) {
        if (component.size != 2) continue
        val ordered = component.sortedWith(compareBy<Int> { symbols[it].center.y }.thenBy { symbols[it].center.x })
        val first = ordered[0]
        val second = ordered[1]
        val firstSize = boxes[first].size
        val secondSize = boxes[second].size
        val firstShift = firstSize.height / 2f + staggerGap
        val secondShift = secondSize.height / 2f + staggerGap
        val attempts = listOf(-firstShift to secondShift, firstShift to -secondShift)
        for ((dyFirst, dySecond) in attempts) {
            val candFirst = placeCentered(Offset(symbols[first].center.x, symbols[first].center.y + dyFirst), firstSize, area)
            val candSecond = placeCentered(Offset(symbols[second].center.x, symbols[second].center.y + dySecond), secondSize, area)
            val firstCenter = Offset((candFirst.left + candFirst.right) / 2f, (candFirst.top + candFirst.bottom) / 2f)
            val secondCenter = Offset((candSecond.left + candSecond.right) / 2f, (candSecond.top + candSecond.bottom) / 2f)
            val centersInside = symbols[first].contains(firstCenter) && symbols[second].contains(secondCenter)
            if (!centersInside) continue
            if (!hitBoxesClear(candFirst, candSecond, clearance)) continue
            val clearsOthers = (0 until n).all { other ->
                other == first || other == second ||
                    (hitBoxesClear(candFirst, boxes[other], clearance) && hitBoxesClear(candSecond, boxes[other], clearance))
            }
            if (!clearsOthers) continue
            val clearsControls = avoid.none { !hitBoxesClear(candFirst, it, 0) || !hitBoxesClear(candSecond, it, 0) }
            if (!clearsControls) continue
            boxes[first] = candFirst
            boxes[second] = candSecond
            break
        }
    }

    // Step 4: coalesce any remaining collisions into group chips.
    return groupBoxes(boxes, clearance).map { group ->
        if (group.indices.size == 1) {
            val index = group.indices.first()
            PlacedCodeItem.Single(index, boxes[index], compact[index])
        } else {
            PlacedCodeItem.Group(group.indices, group.bounds)
        }
    }
}

/**
 * Orders codes by visual row (top to bottom) and then reading direction within each row.
 * Keeps repeated payloads distinct by their screen bounds.
 */
internal fun orderCodesForList(codes: List<ScreenCode>, rtl: Boolean): List<ScreenCode> {
    if (codes.size <= 1) return codes
    val byTop = codes.sortedWith(
        compareBy<ScreenCode> { (it.bounds.top + it.bounds.bottom) / 2f }
            .thenBy { it.bounds.top }
            .thenBy { it.bounds.left },
    )
    val rows = mutableListOf<MutableList<ScreenCode>>()
    for (code in byTop) {
        val centerY = (code.bounds.top + code.bounds.bottom) / 2f
        val matchingRow = rows.firstOrNull { row ->
            val ref = row.first()
            val refCenterY = (ref.bounds.top + ref.bounds.bottom) / 2f
            val rowBand = minOf(ref.bounds.height, code.bounds.height).coerceAtLeast(1) * 0.6f
            abs(centerY - refCenterY) <= rowBand
        }
        if (matchingRow != null) matchingRow += code else rows += mutableListOf(code)
    }
    val xOrder = if (rtl) {
        compareByDescending<ScreenCode> { (it.bounds.left + it.bounds.right) / 2f }
            .thenBy { it.bounds.top }
            .thenByDescending { it.bounds.left }
    } else {
        compareBy<ScreenCode> { (it.bounds.left + it.bounds.right) / 2f }
            .thenBy { it.bounds.top }
            .thenBy { it.bounds.left }
    }
    return rows.flatMap { it.sortedWith(xOrder) }
}
