package com.snipsearch.ui.overlay

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.view.RoundedCorner
import org.robolectric.RuntimeEnvironment
import android.view.RoundedCorner.POSITION_BOTTOM_LEFT
import android.view.RoundedCorner.POSITION_BOTTOM_RIGHT
import android.view.RoundedCorner.POSITION_TOP_LEFT
import android.view.RoundedCorner.POSITION_TOP_RIGHT
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.snipsearch.extraction.PixelRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OverlayFrameRenderTest {
    private val size = IntSize(240, 360)

    private fun render(draw: DrawScope.() -> Unit) = ImageBitmap(size.width, size.height).apply {
        CanvasDrawScope().draw(
            Density(1f), LayoutDirection.Ltr, Canvas(this), Size(width.toFloat(), height.toFloat()), draw,
        )
    }.toPixelMap()

    @Test
    fun cropHaloFadesIntoBlackAndNeverTintsSelectedPixels() {
        val pixels = render {
            drawRect(Color.Black)
            drawCropHalo(Rect(40f, 60f, 200f, 300f))
        }
        val near = pixels[36, 150]
        val far = pixels[33, 150]
        assertTrue(pixels[39, 150].blue in 0.15f..0.28f)
        assertTrue(near.blue > near.red && near.blue > far.blue && far.blue > 0f)
        assertEquals(Color.Black, pixels[27, 150])
        assertEquals(Color.Black, pixels[40, 60])
        assertEquals(Color.Black, pixels[199, 299])
    }

    @Test
    fun adjustableCropKeepsBackgroundDetailSharpRightUpToTheFrame() {
        val viewport = CropViewport(size, size)
        val image = ImageBitmap(size.width, size.height)
        val white = Paint().apply { color = Color.White }
        val canvas = Canvas(image)
        for (x in 0 until size.width step 2) {
            canvas.drawRect(x.toFloat(), 0f, x + 1f, size.height.toFloat(), white)
        }
        val pixels = render {
            drawViewportImage(image, viewport, viewport.imageBounds, uncoveredTop = 0)
            drawCropFrame(Rect(40f, 60f, 200f, 300f), Path())
        }
        for (x in listOf(34, 46, 194, 206)) {
            assertEquals(Color.White, pixels[x, 150])
            assertEquals(Color.Black, pixels[x + 1, 150])
        }
    }

    @Test
    fun lockedCropLeavesTheAppVisibleAndDimmedAtEveryEdge() {
        val viewport = CropViewport(IntSize(120, 180), size)
        val region = PixelRegion(20, 30, 85, 110)
        val crop = ImageBitmap(region.width, region.height)
        Canvas(crop).drawRect(0f, 0f, crop.width.toFloat(), crop.height.toFloat(), Paint().apply { color = Color.Red })
        val pixels = render { drawViewportImage(crop, viewport, region, uncoveredTop = 12) }
        assertEquals(0f, pixels[90, 11].alpha)
        assertEquals(Color.Red, pixels[40, 60])
        assertEquals(Color.Red, pixels[169, 219])
        for (outside in listOf(pixels[39, 60], pixels[170, 219], pixels[40, 59], pixels[169, 220])) {
            assertEquals(0.55f, outside.alpha, 0.01f)
        }
    }

    @Test
    fun fullCaptureKeepsOpaqueLetterboxingBelowLiveStatusBar() {
        val viewport = CropViewport(IntSize(240, 240), size)
        val pixels = render {
            drawViewportImage(ImageBitmap(240, 240), viewport, viewport.imageBounds, uncoveredTop = 12)
        }
        assertEquals(0f, pixels[100, 11].alpha)
        assertEquals(Color.Black, pixels[100, 12])
        assertEquals(Color.Black, pixels[100, 350])
    }

    @Test
    fun windowAndDisplayCornersResolveIndependentlyInCanvasCoordinates() {
        val radii = resolveCornerRadii(
            size, windowOrigin = IntOffset(0, 10), screenOrigin = IntOffset(0, 160),
            windowCorner = { position ->
                when (position) {
                    POSITION_TOP_LEFT -> RoundedCorner(position, 32, 32, 32)
                    POSITION_BOTTOM_RIGHT -> RoundedCorner(position, 40, 200, 330)
                    else -> null
                }
            },
            displayCorner = { position ->
                when (position) {
                    POSITION_TOP_RIGHT -> RoundedCorner(position, 50, 190, 50) // Above this window.
                    POSITION_BOTTOM_LEFT -> RoundedCorner(position, 60, 60, 460)
                    else -> error("A valid window corner must take precedence")
                }
            },
        )
        assertEquals(CornerRadii(22f, 0f, 40f, 60f), radii)
        assertEquals(CornerRadii.None, resolveCornerRadii(size, IntOffset.Zero, IntOffset.Zero, { null }, { null }))
    }

    @Test
    fun nonCircularBezelUsesTheReportedPathForBothTracesAndSteadyGlow() {
        // An asymmetric bevel that cannot be represented by circular corner radii.
        val shape = AndroidPath().apply {
            moveTo(60f, 10f)
            lineTo(260f, 10f)
            lineTo(260f, 370f)
            lineTo(20f, 370f)
            lineTo(20f, 30f)
            close()
        }
        val perimeter = requireNotNull(displayPerimeter(shape, IntOffset(20, 10), size))
        val original = RectF()
        shape.computeBounds(original)
        assertEquals(RectF(20f, 10f, 260f, 370f), original)
        val steady = render { drawPath(perimeter.closedPath(), Color.White, style = Stroke(3f)) }
        val crossing = render {
            val path = Path()
            perimeter.appendSegment(path, -40f, 35f)
            drawPath(path, Color.White, style = Stroke(3f))
        }
        for (pixels in listOf(steady, crossing)) {
            assertTrue(pixels[20, 10].alpha > .6f)
            assertTrue(pixels[58, 0].alpha > .6f)
            assertEquals(0f, pixels[4, 4].alpha)
        }
        assertEquals(0f, crossing[239, 180].alpha)
        assertTrue(steady[239, 180].alpha > .6f)
    }

    @Test
    fun placeholdersAndPartialOrDisconnectedOutlinesUseCornerFallback() {
        val shape = AndroidPath()
        assertNull(displayPerimeter(shape, IntOffset.Zero, size))
        shape.addRect(0f, 0f, 240f, 360f, AndroidPath.Direction.CW)
        assertNull(displayPerimeter(shape, IntOffset.Zero, size))
        shape.rewind()
        shape.addRoundRect(0f, 0f, 240f, 360f, 20f, 20f, AndroidPath.Direction.CCW)
        assertNull(displayPerimeter(shape, IntOffset(0, 20), size))
        assertNull(displayPerimeter(shape, IntOffset.Zero, IntSize(200, 300)))
        assertTrue(displayPerimeter(shape, IntOffset.Zero, size) != null)
        shape.addCircle(120f, 30f, 10f, AndroidPath.Direction.CW)
        assertNull(displayPerimeter(shape, IntOffset.Zero, size))
    }

    @Test
    fun bothGlowPathsHugEachDistinctDisplayArcEvenAcrossTheTraceSeam() {
        val outline = RoundedPerimeter(240f, 360f, 20f, 40f, 60f, 80f)
        val settled = render { drawPath(outline.closedPath(), Color.White, style = Stroke(3f)) }
        val moving = render {
            val path = Path()
            // Start inside the last arc and pass through the wrap point.
            outline.appendSegment(path, -8f, outline.length - 8f)
            drawPath(path, Color.White, style = Stroke(3f))
        }
        for (pixels in listOf(settled, moving)) {
            // A quarter circle crosses the corner diagonal at r * (1 - 1 / sqrt(2)).
            for ((x, y) in listOf(6 to 6, 228 to 11, 222 to 342, 23 to 336)) {
                assertTrue("missing arc at $x,$y", pixels[x, y].alpha > 0.6f)
            }
            assertEquals(0f, pixels[0, 0].alpha)
            assertEquals(0f, pixels[239, 359].alpha)
        }
    }

    @Test
    fun theFourGripsHugTheFrameWithDarkOutlinesAndAnOpenInterior() {
        val crop = Rect(30f, 30f, 210f, 330f)
        val pixels = render { drawCropFrame(crop, Path()) }
        for (x in listOf(30, 209)) for (y in listOf(30, 329)) {
            val dx = if (x == 30) 1 else -1
            val dy = if (y == 30) 1 else -1
            assertEquals(Color.White, pixels[x + 2 * dx, y + 2 * dy])
            assertEquals(Color.White, pixels[x + 18 * dx, y + 2 * dy])
            assertEquals(Color.White, pixels[x + 2 * dx, y + 18 * dy])
            val keyline = pixels[x + 18 * dx, y + 4 * dy]
            assertTrue(keyline.alpha > 0.4f && keyline.red < 0.1f)
            assertEquals(0f, pixels[x + 6 * dx, y + 6 * dy].alpha)
        }
        assertEquals(Color.White, pixels[120, 30])
        assertEquals(0f, pixels[120, 33].alpha)
        assertEquals(0f, pixels[120, 180].alpha)
    }

    @Test
    fun aMinimumCropAtTheDisplayEdgeStillHasSeparateGrips() {
        val pixels = render { drawCropFrame(Rect(0f, 0f, 24f, 24f), Path()) }
        assertTrue(pixels[5, 2].red > 0.85f)
        assertTrue(pixels[18, 2].red > 0.85f)
        assertTrue(pixels[12, 2].red < 0.2f)
        assertEquals(0f, pixels[12, 12].alpha)
    }

    @Test
    fun allEngineIconsRenderVisiblePixelsAtFanAndBadgeSizes() {
        val app = RuntimeEnvironment.getApplication()
        for (engine in SearchEngine.entries) {
            for (px in listOf(72, 36)) {
                val drawable = requireNotNull(app.getDrawable(engine.icon)) { "${engine.name} drawable" }
                val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                val canvas = AndroidCanvas(bmp)
                drawable.setBounds(0, 0, px, px)
                drawable.draw(canvas)
                var opaque = 0
                for (y in 0 until px) for (x in 0 until px) {
                    if (android.graphics.Color.alpha(bmp.getPixel(x, y)) > 128) opaque++
                }
                assertTrue("${engine.name} at ${px}px drew too few pixels ($opaque)", opaque >= px * px / 8)
                bmp.recycle()
            }
        }
    }
}
