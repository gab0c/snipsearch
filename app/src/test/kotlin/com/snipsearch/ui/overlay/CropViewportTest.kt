package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import com.snipsearch.extraction.PixelRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class CropViewportTest {
    @Test
    fun mapsLassoFromLetterboxedCanvasAndPadsTheBounds() {
        val viewport = CropViewport(IntSize(200, 100), IntSize(400, 400))
        assertEquals(
            PixelRegion(35, 15, 105, 45),
            viewport.selection(Rect(80f, 140f, 200f, 180f), padding = 10f, minimum = 30f),
        )
    }

    @Test
    fun tapAtAnEdgeKeepsMinimumCropInsideTheImage() {
        val viewport = CropViewport(IntSize(100, 100), IntSize(100, 100))
        assertEquals(
            PixelRegion(0, 70, 30, 100),
            viewport.selection(Rect(1f, 98f, 1f, 98f), padding = 10f, minimum = 30f),
        )
    }

    @Test
    fun cornersResizeWithoutFlippingOrExceedingImageBounds() {
        val region = PixelRegion(20, 25, 60, 65)
        val image = PixelRegion(0, 0, 100, 100)
        assertEquals(PixelRegion(50, 55, 60, 65), CropCorner.TOP_LEFT.resize(region, Offset(90f, 90f), image, 10))
        assertEquals(PixelRegion(20, 25, 100, 100), CropCorner.BOTTOM_RIGHT.resize(region, Offset(90f, 90f), image, 10))
        assertEquals(PixelRegion(20, 0, 30, 65), CropCorner.TOP_RIGHT.resize(region, Offset(-90f, -90f), image, 10))
        assertEquals(PixelRegion(0, 25, 60, 35), CropCorner.BOTTOM_LEFT.resize(region, Offset(-90f, -90f), image, 10))
    }

    @Test
    fun expandedCornerTargetsResolveOverlapsToTheClosestHandle() {
        val crop = Rect(20f, 20f, 50f, 50f)
        assertEquals(CropCorner.TOP_RIGHT, hitCropCorner(crop, Offset(39f, 28f), 32f))
        assertEquals(CropCorner.BOTTOM_LEFT, hitCropCorner(crop, Offset(26f, 41f), 32f))
        assertEquals(CropCorner.TOP_RIGHT, hitCropCorner(crop, Offset(80f, 21f), 32f))
        assertNull(hitCropCorner(crop, Offset(83f, 21f), 32f))
    }

    @Test
    fun cornerHandlesKeepPrecedenceOverMovingAndOutsideTouchesAreIgnored() {
        val box = Rect(100f, 100f, 300f, 260f)
        // Inside the box but within a handle's target: still a corner resize.
        assertEquals(CropDrag.Resize(CropCorner.TOP_LEFT), cropDragTarget(box, Offset(120f, 118f), 32f))
        assertEquals(CropDrag.Resize(CropCorner.BOTTOM_RIGHT), cropDragTarget(box, Offset(310f, 270f), 32f))
        // Anywhere else inside the box, including along an edge, moves it.
        assertSame(CropDrag.Move, cropDragTarget(box, Offset(200f, 180f), 32f))
        assertSame(CropDrag.Move, cropDragTarget(box, Offset(200f, 101f), 32f))
        assertSame(CropDrag.Move, cropDragTarget(box, Offset(101f, 180f), 32f))
        // Outside the box and its handles: not this gesture (selection stays as it was).
        assertNull(cropDragTarget(box, Offset(200f, 50f), 32f))
        assertNull(cropDragTarget(box, Offset(400f, 180f), 32f))
    }

    @Test
    fun smallBoxesKeepAMoveCoreInsideAndFullCornerTargetsOutside() {
        for (side in listOf(24f, 40f, 64f, 72f)) {
            val box = Rect(100f, 100f, 100f + side, 100f + side)
            // The centre third always moves, however small the box.
            assertSame("$side", CropDrag.Move, cropDragTarget(box, box.center, 32f))
            // Inside the box, the outer third at a corner still resizes.
            assertEquals("$side", CropDrag.Resize(CropCorner.TOP_LEFT), cropDragTarget(box, box.topLeft + Offset(side / 8, side / 8), 32f))
            // Outside the box, corner targets keep their full reach.
            assertEquals("$side", CropDrag.Resize(CropCorner.BOTTOM_RIGHT), cropDragTarget(box, box.bottomRight + Offset(30f, 30f), 32f))
            assertNull("$side", cropDragTarget(box, box.bottomRight + Offset(40f, 0f), 32f))
        }
    }

    @Test
    fun movingKeepsTheBoxSizeAndClampsEachEdgeToTheImage() {
        val region = PixelRegion(20, 30, 60, 50)
        val image = PixelRegion(0, 0, 100, 80)
        assertEquals(PixelRegion(35, 20, 75, 40), moveCrop(region, Offset(15.4f, -9.6f), image))
        assertEquals(PixelRegion(0, 30, 40, 50), moveCrop(region, Offset(-500f, 0f), image))
        assertEquals(PixelRegion(60, 30, 100, 50), moveCrop(region, Offset(500f, 0f), image))
        assertEquals(PixelRegion(20, 0, 60, 20), moveCrop(region, Offset(0f, -500f), image))
        assertEquals(PixelRegion(20, 60, 60, 80), moveCrop(region, Offset(0f, 500f), image))
        assertEquals(PixelRegion(60, 60, 100, 80), moveCrop(region, Offset(500f, 500f), image))
        val full = PixelRegion(0, 0, 100, 80)
        assertEquals(full, moveCrop(full, Offset(30f, -30f), image))
    }

    @Test
    fun moveFollowsThePointerFromTheOriginalBoxThroughTheViewportScale() {
        // A 200x100 capture letterboxed at 2x: canvas drags convert to image pixels.
        val viewport = CropViewport(IntSize(200, 100), IntSize(400, 400))
        val original = PixelRegion(40, 10, 100, 70)
        val box = viewport.toCanvas(original)
        val grab = Offset(box.left + 60f, box.top + 60f)
        val target = requireNotNull(cropDragTarget(box, grab, 32f))
        assertSame(CropDrag.Move, target)
        val moved = target.apply(original, Offset(60f, -20f) / viewport.scale, viewport.visible, 10)
        assertEquals(PixelRegion(70, 0, 130, 60), moved)
        // The grabbed point keeps its offset inside the moved box.
        assertEquals(grab + Offset(60f, -20f), viewport.toCanvas(moved).topLeft + (grab - box.topLeft))
        // Past an edge the box stops, then tracks again on the way back: no drift.
        assertEquals(PixelRegion(140, 0, 200, 60), target.apply(original, Offset(900f, -20f) / viewport.scale, viewport.visible, 10))
        assertEquals(moved, target.apply(original, Offset(60f, -20f) / viewport.scale, viewport.visible, 10))
        // Corner targets still resize from the same original box.
        val corner = requireNotNull(cropDragTarget(box, box.bottomRight, 32f))
        assertEquals(PixelRegion(40, 10, 130, 80), corner.apply(original, Offset(60f, 20f) / viewport.scale, viewport.visible, 10))
    }

    @Test
    fun mapsAnOffsetCaptureIntoScreenCoordinates() {
        assertEquals(
            PixelRegion(120, 250, 180, 300),
            PixelRegion(10, 25, 40, 50).mapBetween(PixelRegion(0, 0, 100, 100), PixelRegion(100, 200, 300, 400)),
        )
    }

    @Test fun cropsLeaveOutTheRowsUnderTheLiveStatusBar() {
        // A half-size capture: the status bar's 90 canvas pixels hide its first 45 rows.
        val viewport = CropViewport(IntSize(540, 1170), IntSize(1080, 2340), hiddenTop = 90)
        assertEquals(PixelRegion(0, 45, 540, 1170), viewport.visible)
        assertEquals(45, tapSquare(viewport, Offset(540f, 100f), 3f).top)
        assertEquals(45, viewport.selection(Rect(0f, 0f, 1080f, 600f), padding = 20f, minimum = 30f).top)
        assertEquals(PixelRegion(100, 45, 200, 145), moveCrop(PixelRegion(100, 300, 200, 400), Offset(0f, -900f), viewport.visible))
        assertEquals(45, CropCorner.TOP_LEFT.resize(PixelRegion(100, 300, 200, 400), Offset(0f, -900f), viewport.visible, 10).top)
        // Everything selected is everything visible.
        assertEquals(viewport.visible, viewport.selection(Rect(0f, 0f, 1080f, 2340f), padding = 20f, minimum = 30f))
    }

    @Test fun cropPlaceIsRelativeToTheVisibleScreen() {
        val screen = PixelRegion(0, 100, 1000, 2100)
        assertEquals(CropPlace(30, 25, 10, 50, false, false, false, false), cropPlace(PixelRegion(100, 1100, 400, 1600), screen))
        assertEquals(CropPlace(100, 5, 0, 0, true, true, true, false), cropPlace(PixelRegion(0, 100, 1000, 200), screen))
    }
}
