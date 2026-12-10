package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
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
    private val w = 400
    private val h = 800
    private val bands = ambientGlowBands(w.toFloat(), h.toFloat(), density = 1f)

    private fun render(drift: Float, shaders: AmbientGlowShaders = AmbientGlowShaders(), alphas: List<Float> = listOf(1f)): PixelMap {
        val image = ImageBitmap(w, h)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(w.toFloat(), h.toFloat())) {
            for (alpha in alphas) {
                drawRect(Color.Black)
                drawAmbientGlow(bands, alpha, drift, shaders)
            }
        }
        return image.toPixelMap()
    }

    @Test
    fun cornersMeetEveryBandWithoutASeamWhereverTheLightHasDrifted() {
        val lr = bands.leftRight.toInt()
        val tb = bands.topBottom.toInt()
        for (drift in listOf(0f, 1f)) {
            // Make sure the corners really blend between different brightnesses at this drift, so a
            // flat corner would show up as a seam: at drift 0 the top-left and bottom-right corners do,
            // at drift 1 the other two.
            val pools = ambientGlowPoolArcs(w.toFloat(), h.toFloat(), drift)
            fun mask(arc: Int) = ambientGlowMask(arc.toFloat(), pools, w.toFloat(), h.toFloat())
            val spread = if (drift == 0f) {
                listOf(mask(lr) - mask(2 * w + 2 * h - tb), mask(w + h + lr) - mask(w + h - tb))
            } else {
                listOf(mask(w - lr) - mask(w + tb), mask(2 * w + h - lr) - mask(2 * w + h + tb))
            }
            assertTrue("drift $drift spread $spread", spread.all { it > 0.25f })

            val pixels = render(drift)
            fun blue(x: Int, y: Int) = pixels[x, y].blue
            for (d in listOf(4, 16, 32)) {
                val m = "drift $drift depth $d"
                // Top and bottom bands meet the corners at x = lr and x = w - lr.
                assertEquals("$m top-left", blue(lr - 1, d), blue(lr, d), 0.03f)
                assertEquals("$m top-right", blue(w - lr, d), blue(w - lr - 1, d), 0.03f)
                assertEquals("$m bottom-right", blue(w - lr, h - 1 - d), blue(w - lr - 1, h - 1 - d), 0.03f)
                assertEquals("$m bottom-left", blue(lr - 1, h - 1 - d), blue(lr, h - 1 - d), 0.03f)
                // Side bands meet the corners at y = tb and y = h - tb.
                assertEquals("$m left-top", blue(d, tb - 1), blue(d, tb), 0.03f)
                assertEquals("$m right-top", blue(w - 1 - d, tb - 1), blue(w - 1 - d, tb), 0.03f)
                assertEquals("$m right-bottom", blue(w - 1 - d, h - tb), blue(w - 1 - d, h - tb - 1), 0.03f)
                assertEquals("$m left-bottom", blue(d, h - tb), blue(d, h - tb - 1), 0.03f)
            }
        }
    }

    @Test
    fun shortEdgesReachFurtherAndTheMiddleIsLeftAlone() {
        val pixels = render(drift = 0.5f)
        fun blue(x: Int, y: Int) = pixels[x, y].blue
        assertEquals(Color.Black, pixels[w / 2, h / 2])
        assertTrue(blue(w / 2, 30) > 4 * blue(30, h / 2))
        assertTrue(blue(w / 2, h - 31) > 4 * blue(w - 31, h / 2))
        assertTrue(blue(w / 2, 0) > 0.5f)
    }

    @Test
    fun anOpacityOnlyRedrawReusesTheBrushes() {
        val shaders = AmbientGlowShaders()
        render(drift = 0.3f, shaders, alphas = listOf(1f, 0.6f, 0.2f))
        assertEquals(1, shaders.builds)
        render(drift = 0.4f, shaders)
        assertEquals(2, shaders.builds)
    }
}
