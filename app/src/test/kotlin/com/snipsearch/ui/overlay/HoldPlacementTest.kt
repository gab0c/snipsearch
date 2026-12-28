package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldPlacementTest {
    private val spacing = HoldSpacing(gap = 12f, clearance = 20f, bow = 16f)
    private val portrait = Rect(8f, 40f, 403f, 850f)
    private val narrowPortrait = Rect(8f, 40f, 352f, 760f)
    private val landscape = Rect(48f, 32f, 850f, 360f)

    private fun button(centre: Offset) = Rect(centre - Offset(24f, 24f), centre + Offset(24f, 24f))

    /** Button centres along every edge, in every corner and in the middle of [area]. */
    private fun centres(area: Rect) = listOf(area.left + 24f, area.center.x, area.right - 24f).flatMap { x ->
        listOf(area.top + 24f, area.top + 90f, area.center.y, area.bottom - 24f).map { y -> Offset(x, y) }
    }

    private fun check(rects: List<Rect>, sizes: List<IntSize>, button: Rect, area: Rect, label: String) {
        assertEquals(label, sizes.size, rects.size)
        rects.forEachIndexed { index, rect ->
            assertTrue(
                "$label: $rect leaves $area",
                rect.left >= area.left - 0.01f && rect.top >= area.top - 0.01f &&
                    rect.right <= area.right + 0.01f && rect.bottom <= area.bottom + 0.01f,
            )
            assertTrue("$label: $rect covers the button", !rect.overlaps(button))
            // Nothing under a fingertip resting on the button centre or interior.
            assertTrue(
                "$label: under the finger (${rect.distanceTo(button.center)})",
                rect.distanceTo(button.center) >= spacing.clearance + minOf(button.width, button.height) / 2f - 0.02f,
            )
            for (other in index + 1..rects.lastIndex) assertTrue("$label: overlap", !rect.overlaps(rects[other]))
        }
    }

    @Test fun defaultFanOpensOnStartSideInFixedTopToBottomArc() {
        val sizes = List(3) { IntSize(140, 48) }
        val b = button(Offset(260f, 420f))
        val rects = holdChoiceRects(sizes, b, portrait, spacing, rtl = false)
        check(rects, sizes, b, portrait, "middle LTR fan")
        // All three sit to the left of the button: up-left, left, down-left.
        assertTrue(rects.all { it.right <= b.left })
        assertTrue(rects[0].center.y < b.top)
        assertEquals(b.center.y, rects[1].center.y, 0.5f)
        assertTrue(rects[2].center.y > b.bottom)
        // The middle slot bows farther out than the top and bottom slots on one arc.
        assertTrue(rects[1].center.x < rects[0].center.x)
        assertEquals(rects[0].center.x, rects[2].center.x, 0.5f)
    }

    @Test fun fanMirrorsToOtherSideAtEdgeAndInRtl() {
        val sizes = List(3) { IntSize(140, 48) }
        // Near the left edge in LTR -> mirrors to the right side in the same top-to-bottom order.
        val leftButton = button(Offset(portrait.left + 24f, 420f))
        val mirrored = holdChoiceRects(sizes, leftButton, portrait, spacing, rtl = false)
        check(mirrored, sizes, leftButton, portrait, "left edge mirrored")
        assertTrue(mirrored.all { it.left >= leftButton.right })
        assertTrue(mirrored[0].center.y < mirrored[1].center.y && mirrored[1].center.y < mirrored[2].center.y)
        assertTrue(mirrored[1].center.x > mirrored[0].center.x)
        assertEquals(mirrored[0].center.x, mirrored[2].center.x, 0.5f)

        // In RTL the start side is right, and near the right edge it mirrors to left.
        val midButton = button(Offset(200f, 420f))
        val rtlStart = holdChoiceRects(sizes, midButton, portrait, spacing, rtl = true)
        check(rtlStart, sizes, midButton, portrait, "RTL start side")
        assertTrue(rtlStart.all { it.left >= midButton.right })
        val rightButton = button(Offset(portrait.right - 24f, 420f))
        val rtlMirrored = holdChoiceRects(sizes, rightButton, portrait, spacing, rtl = true)
        check(rtlMirrored, sizes, rightButton, portrait, "RTL right edge mirrored")
        assertTrue(rtlMirrored.all { it.right <= rightButton.left })
    }

    @Test fun everySlotStaysOnScreenAndClearAtEdgesCornersLandscapeAndLargeFont() {
        val configs = listOf(
            "portrait normal" to (portrait to IntSize(140, 48)),
            "narrow portrait large display" to (narrowPortrait to IntSize(168, 52)),
            "portrait large font" to (portrait to IntSize(230, 68)),
            "landscape normal" to (landscape to IntSize(140, 48)),
            "landscape large font" to (landscape to IntSize(200, 72)),
        )
        for ((name, pair) in configs) {
            val (area, tile) = pair
            for (count in 1..3) for (rtl in listOf(false, true)) {
                val sizes = List(count) { tile }
                for (centre in centres(area)) {
                    val b = button(centre)
                    val rects = holdChoiceRects(sizes, b, area, spacing, rtl)
                    check(rects, sizes, b, area, "$name count=$count at $centre rtl=$rtl")
                }
            }
        }
    }

    @Test fun fallsBackToRowAboveThenRowBelowWhenNeitherSideFanFits() {
        // Short landscape window with tall large-font tiles: 3 * 108 + 24 = 348 > 328 height, so side fans can't fit.
        val sizes = List(3) { IntSize(104, 108) }
        val bottomButton = button(Offset(420f, landscape.bottom - 24f))
        val above = holdChoiceRects(sizes, bottomButton, landscape, spacing, rtl = false)
        check(above, sizes, bottomButton, landscape, "row above")
        assertTrue(above.all { it.bottom <= bottomButton.top - spacing.clearance + 0.01f })
        assertEquals(above.map { it.center.x }.sorted(), above.map { it.center.x })

        val topButton = button(Offset(420f, landscape.top + 24f))
        val below = holdChoiceRects(sizes, topButton, landscape, spacing, rtl = false)
        check(below, sizes, topButton, landscape, "row below")
        assertTrue(below.all { it.top >= topButton.bottom + spacing.clearance - 0.01f })
        assertEquals(below.map { it.center.x }.sorted(), below.map { it.center.x })

        // RTL row reads right to left.
        val rtlAbove = holdChoiceRects(sizes, bottomButton, landscape, spacing, rtl = true)
        assertEquals(above.map { it.center.x }.reversed(), rtlAbove.map { it.center.x })
    }

    @Test fun wideChoicesNarrowInAShortWindowInsteadOfCoveringTheFinger() {
        val short = Rect(0f, 0f, 344f, 320f)
        for (centre in listOf(short.center, Offset(172f, 110f), Offset(172f, 210f))) for (count in 1..3) {
            val b = button(centre)
            val width = widestHoldChoice(count, 72f, b, short, spacing).coerceAtMost(200f).toInt()
            val sizes = List(count) { IntSize(width, 72) }
            check(holdChoiceRects(sizes, b, short, spacing, rtl = false), sizes, b, short, "short window count=$count at $centre")
        }
        // A tall window keeps full names and stacks them away from the finger.
        assertEquals(portrait.width, widestHoldChoice(3, 72f, button(portrait.center), portrait, spacing), 0.01f)
    }

    @Test fun longNamesWrapToStayBesideTheButtonWhereverItIs() {
        for (x in portrait.left.toInt() + 24..portrait.right.toInt() - 24 step 5) {
            val b = button(Offset(x.toFloat(), 420f))
            // "Copy with line breaks" is about 213 dp on one line.
            val width = minOf(213f, widestHoldChoice(2, 72f, b, portrait, spacing, readable = 140f))
            assertTrue("$width at $x", width >= 140f)
            val sizes = List(2) { IntSize(width.toInt(), 60) }
            val rects = holdChoiceRects(sizes, b, portrait, spacing, rtl = false)
            check(rects, sizes, b, portrait, "copy at $x")
            assertTrue("copy at $x: $rects", rects.all { it.right <= b.left } || rects.all { it.left >= b.right })
        }
        // Too little room beside the button for two lines: full names stack above or below as before.
        assertEquals(narrowPortrait.width, widestHoldChoice(2, 72f, button(narrowPortrait.center), narrowPortrait, spacing, readable = 140f), 0.01f)
    }

    @Test fun largeTextInShortWindowsStaysClearOfTheFinger() {
        for (scale in listOf(1f, 1.3f, 1.6f, 2f)) {
            val tall = maxOf(48f, 40f * scale + 12f)
            val readable = minOf(260f, 66f + 74f * scale)
            for (height in 200..360 step 10) for (rtl in listOf(false, true)) for (x in 24..496 step 20) {
                val area = Rect(0f, 0f, 520f, height.toFloat())
                val b = button(Offset(x.toFloat(), height * 0.4f))
                val name = 66f + 147f * scale
                val width = minOf(260f, name, widestHoldChoice(2, tall, b, area, spacing, readable)).toInt()
                val sizes = List(2) { IntSize(width, if (width < name.toInt()) tall.toInt() else 48) }
                check(holdChoiceRects(sizes, b, area, spacing, rtl), sizes, b, area, "font $scale, $height tall, button at $x, rtl=$rtl")
            }
        }
    }

    @Test fun translateButtonInTopRightCornerFansToStartSide() {
        val translate = Rect(portrait.right - 132f, portrait.top + 4f, portrait.right - 8f, portrait.top + 52f)
        for (count in 1..2) {
            val sizes = List(count) { IntSize(170, 48) }
            val rects = holdChoiceRects(sizes, translate, portrait, spacing, rtl = false)
            check(rects, sizes, translate, portrait, "translate count=$count")
            assertTrue(rects.all { it.right <= translate.left + 0.01f })
        }
    }

    @Test fun aBarsChoicesStackOnTheRoomierSideWithTheFirstNearestTheButton() {
        val sizes = listOf(IntSize(90, 48), IntSize(150, 48), IntSize(230, 70))
        // A language button at either end of the bar, with the bar at the bottom and at the top.
        for (x in listOf(portrait.left + 70f, portrait.right - 120f)) for (atBottom in listOf(true, false)) {
            val y = if (atBottom) portrait.bottom - 40f else portrait.top + 120f
            val b = Rect(x - 60f, y - 24f, x + 60f, y + 24f)
            val rects = holdChoiceRects(sizes, b, portrait, spacing, rtl = false, column = true)
            check(rects, sizes, b, portrait, "column at $x bottom=$atBottom")
            val away = rects.map { if (atBottom) b.top - it.bottom else it.top - b.bottom }
            assertEquals(spacing.clearance, away.first(), 0.01f)
            assertEquals(away.sorted(), away)
            assertEquals("up and down move along it", 1, choiceTowards(rects, 0, 0, if (atBottom) -1 else 1))
        }
        // Too little height for a column: the usual layouts take over.
        val low = Rect(0f, 0f, 700f, 200f)
        val b = button(Offset(350f, 170f))
        check(holdChoiceRects(sizes, b, low, spacing, rtl = false, column = true), sizes, b, low, "low window")
    }

    @Test fun aWindowTooSmallStillShowsEveryChoiceDistinctlyOnScreen() {
        val area = Rect(0f, 0f, 220f, 180f)
        val sizes = List(3) { IntSize(90, 70) }
        val rects = holdChoiceRects(sizes, button(Offset(110f, 150f)), area, spacing, rtl = false)
        assertTrue(rects.all { it.left >= 0f && it.top >= 0f && it.right <= 220f && it.bottom <= 180f })
        assertEquals(3, rects.distinct().size)
    }

    @Test fun aShortDragPicksTheNearestChoiceAndReleasingElsewhereCancels() {
        val centre = Offset(260f, 420f)
        val b = button(centre)
        val rects = holdChoiceRects(List(3) { IntSize(140, 48) }, b, portrait, spacing, rtl = false)
        assertEquals("on the button", -1, heldChoiceAt(centre + Offset(10f, -10f), b, rects, 24f))
        assertEquals("just left of button", 1, heldChoiceAt(Offset(b.left - 12f, b.center.y), b, rects, 24f))
        for (index in rects.indices) assertEquals(index, heldChoiceAt(rects[index].center, b, rects, 24f))
        assertEquals("far right", -1, heldChoiceAt(centre + Offset(140f, 0f), b, rects, 24f))
        assertEquals("far above", -1, heldChoiceAt(Offset(260f, 120f), b, rects, 24f))
    }

    @Test fun arrowKeysMoveThroughVerticalFanAndHorizontalRow() {
        val fan = holdChoiceRects(List(3) { IntSize(140, 48) }, button(Offset(260f, 420f)), portrait, spacing, rtl = false)
        assertEquals(1, choiceTowards(fan, 0, 0, 1))
        assertEquals(2, choiceTowards(fan, 1, 0, 1))
        assertEquals(2, choiceTowards(fan, 2, 0, 1))
        assertEquals(1, choiceTowards(fan, 2, 0, -1))
        assertEquals(0, choiceTowards(fan, 1, 0, -1))

        val row = listOf(Rect(0f, 0f, 80f, 60f), Rect(90f, 0f, 170f, 60f), Rect(180f, 0f, 260f, 60f))
        assertEquals(1, choiceTowards(row, 0, 1, 0))
        assertEquals(2, choiceTowards(row, 1, 1, 0))
        assertEquals(1, choiceTowards(row, 2, -1, 0))
    }
}
