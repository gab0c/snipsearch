package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldPlacementTest {
    private val spacing = HoldSpacing(gap = 12f, finger = 40f)
    private val portrait = Rect(8f, 40f, 403f, 850f)
    private val landscape = Rect(48f, 32f, 850f, 380f)

    private fun button(centre: Offset) = Rect(centre - Offset(24f, 24f), centre + Offset(24f, 24f))

    /** Button centres along every edge, in every corner and in the middle of [area]. */
    private fun centres(area: Rect) = listOf(area.left + 24f, area.center.x, area.right - 24f).flatMap { x ->
        listOf(area.top + 24f, area.top + 90f, area.center.y, area.bottom - 24f).map { y -> Offset(x, y) }
    }

    private fun check(rects: List<Rect>, sizes: List<IntSize>, button: Rect, area: Rect, label: String) {
        assertEquals(label, sizes.size, rects.size)
        rects.forEachIndexed { index, rect ->
            assertTrue("$label: $rect leaves $area", rect.left >= area.left && rect.top >= area.top && rect.right <= area.right + 0.01f && rect.bottom <= area.bottom + 0.01f)
            assertTrue("$label: $rect covers the button", !rect.overlaps(button))
            assertTrue("$label: too small", rect.width >= 48f && rect.height >= 48f)
            for (other in index + 1..rects.lastIndex) assertTrue("$label: overlap", !rect.overlaps(rects[other]))
        }
    }

    @Test fun wheelStaysOnScreenAndClearOfTheFingerEverywhere() {
        for (area in listOf(portrait, landscape)) for (count in 2..3) for (rtl in listOf(false, true)) {
            val sizes = List(count) { IntSize(108, 84) }
            for (centre in centres(area)) for (press in listOf(Offset.Zero, Offset(-18f, 14f), Offset(18f, -14f))) {
                val label = "$count at $centre+$press in $area rtl=$rtl"
                val finger = centre + press
                val rects = holdChoiceRects(HoldArrangement.WHEEL, sizes, finger, button(centre), area, spacing, rtl)
                check(rects, sizes, button(centre), area, label)
                assertTrue("$label: under the finger", rects.all { it.distanceTo(finger) >= spacing.finger - 0.01f })
                // Near an edge the wheel turns instead of reaching far away. Three wide tiles around a
                // button right in a corner need the most room.
                val limit = if (count == 2) 100f else 180f
                assertTrue("$label: too far ${rects.map { it.distanceTo(finger) }}", rects.all { it.distanceTo(finger) <= limit })
            }
        }
    }

    @Test fun wheelOpensUpwardAndReadsInOrder() {
        val centre = Offset(200f, 500f)
        val sizes = List(3) { IntSize(90, 80) }
        val rects = holdChoiceRects(HoldArrangement.WHEEL, sizes, centre, button(centre), portrait, spacing, rtl = false)
        assertTrue(rects.all { it.center.y < centre.y })
        assertEquals(rects.map { it.center.x }.sorted(), rects.map { it.center.x })
        val mirrored = holdChoiceRects(HoldArrangement.WHEEL, sizes, centre, button(centre), portrait, spacing, rtl = true)
        assertEquals(rects.map { it.center.x }.reversed(), mirrored.map { it.center.x })
    }

    @Test fun aWideButtonInACornerGetsARowUnderTheFinger() {
        val wide = Rect(260f, 52f, 395f, 100f)
        for (x in listOf(275f, 330f, 380f)) {
            val finger = Offset(x, 76f)
            val sizes = List(2) { IntSize(118, 76) }
            val rects = holdChoiceRects(HoldArrangement.WHEEL, sizes, finger, wide, portrait, spacing, false)
            check(rects, sizes, wide, portrait, "$x")
            assertTrue("$x: ${rects.map { it.distanceTo(finger) }}", rects.all { it.distanceTo(finger) <= 125f })
        }
    }

    @Test fun aWindowTooSmallForAWheelStillShowsEveryChoice() {
        val area = Rect(0f, 0f, 260f, 200f)
        val sizes = List(3) { IntSize(80, 70) }
        val rects = holdChoiceRects(HoldArrangement.WHEEL, sizes, Offset(130f, 170f), button(Offset(130f, 170f)), area, spacing, false)
        assertTrue(rects.all { it.left >= 0f && it.top >= 0f && it.right <= 260f && it.bottom <= 200f })
        assertEquals(3, rects.distinct().size)
    }

    @Test fun copyChoicesGoUpAndDownAndMoveAtTheEdges() {
        val sizes = listOf(IntSize(190, 52), IntSize(210, 52))
        for (area in listOf(portrait, landscape)) for (rtl in listOf(false, true)) for (centre in centres(area)) {
            val rects = holdChoiceRects(HoldArrangement.UP_DOWN, sizes, centre, button(centre), area, spacing, rtl)
            check(rects, sizes, button(centre), area, "$centre in $area rtl=$rtl")
            assertTrue("$centre in $area: paragraph stays above line breaks", rects[0].top < rects[1].top || centre.y > area.bottom - 90f)
        }
        val centre = Offset(120f, 400f)
        val (up, down) = holdChoiceRects(HoldArrangement.UP_DOWN, sizes, centre, button(centre), portrait, spacing, false)
        assertTrue(up.bottom < centre.y - 24f && up.center.x > centre.x)
        assertTrue(down.top > centre.y + 24f && down.center.x > centre.x)
        val (mirrored, _) = holdChoiceRects(HoldArrangement.UP_DOWN, sizes, Offset(300f, 400f), button(Offset(300f, 400f)), portrait, spacing, true)
        assertTrue(mirrored.center.x < 300f)
    }

    @Test fun aShortDragPicksTheNearestChoiceAndReleasingElsewhereCancels() {
        val centre = Offset(200f, 500f)
        val button = button(centre)
        val rects = holdChoiceRects(HoldArrangement.WHEEL, List(3) { IntSize(90, 80) }, centre, button, portrait, spacing, false)
        assertEquals("on the button", -1, heldChoiceAt(centre + Offset(10f, -10f), button, rects, 28f))
        assertEquals("just above it", 1, heldChoiceAt(centre - Offset(0f, 34f), button, rects, 28f))
        for (index in rects.indices) assertEquals(index, heldChoiceAt(rects[index].center, button, rects, 28f))
        assertEquals("below", -1, heldChoiceAt(centre + Offset(0f, 120f), button, rects, 28f))
        assertEquals("far above", -1, heldChoiceAt(Offset(200f, 250f), button, rects, 28f))
    }

    @Test fun arrowKeysMoveBetweenNeighbours() {
        val rects = listOf(Rect(0f, 40f, 80f, 100f), Rect(100f, 0f, 180f, 60f), Rect(200f, 40f, 280f, 100f))
        assertEquals(1, choiceTowards(rects, 0, 1, 0))
        assertEquals(2, choiceTowards(rects, 1, 1, 0))
        assertEquals(2, choiceTowards(rects, 2, 1, 0))
        assertEquals(1, choiceTowards(rects, 2, -1, 0))
    }
}
