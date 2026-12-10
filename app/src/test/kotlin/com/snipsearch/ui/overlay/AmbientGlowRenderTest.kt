package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/** Draws the glow with real Skia and checks the joins, the edge emphasis and the untouched middle. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AmbientGlowRenderTest {
    @Test
    fun drawsAnEvenBandWithoutSeamsAndLeavesTheMiddleAlone() {
        val w = 400
        val h = 800
        val bands = ambientGlowBands(w.toFloat(), h.toFloat(), density = 1f)
        val image = ImageBitmap(w, h)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(w.toFloat(), h.toFloat())) {
            drawRect(Color.Black)
            drawAmbientGlow(bands, alpha = 1f, drift = 0.5f, shaders = AmbientGlowShaders())
        }
        val pixels = image.toPixelMap()
        fun blue(x: Int, y: Int) = pixels[x, y].blue

        // Nothing is drawn over, or cut out of, the middle of the screen.
        assertEquals(Color.Black, pixels[w / 2, h / 2])

        // Corner pieces meet the edge bands without a seam, on all four corners.
        val lr = bands.leftRight.toInt()
        val tb = bands.topBottom.toInt()
        for (depth in listOf(4, 16, 32)) {
            assertEquals("top-left, top join", blue(lr - 1, depth), blue(lr, depth), 0.03f)
            assertEquals("top-right, top join", blue(w - lr, depth), blue(w - lr - 1, depth), 0.03f)
            assertEquals("bottom-right, bottom join", blue(w - lr, h - 1 - depth), blue(w - lr - 1, h - 1 - depth), 0.03f)
            assertEquals("bottom-left, bottom join", blue(lr - 1, h - 1 - depth), blue(lr, h - 1 - depth), 0.03f)
            assertEquals("top-left, side join", blue(depth, tb - 1), blue(depth, tb), 0.03f)
            assertEquals("bottom-right, side join", blue(w - 1 - depth, h - tb), blue(w - 1 - depth, h - tb - 1), 0.03f)
        }

        // The short edges' band reaches further in than the long edges'.
        assertTrue(blue(w / 2, 30) > 4 * blue(30, h / 2))
        assertTrue(blue(w / 2, h - 31) > 4 * blue(w - 31, h / 2))
        // And the glow is there at the edge itself.
        assertTrue(blue(w / 2, 0) > 0.5f)
    }
}
