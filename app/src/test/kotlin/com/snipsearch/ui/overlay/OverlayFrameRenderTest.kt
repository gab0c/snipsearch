package com.snipsearch.ui.overlay

import android.view.RoundedCorner
import android.view.RoundedCorner.POSITION_BOTTOM_LEFT
import android.view.RoundedCorner.POSITION_BOTTOM_RIGHT
import android.view.RoundedCorner.POSITION_TOP_LEFT
import android.view.RoundedCorner.POSITION_TOP_RIGHT
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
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
}
