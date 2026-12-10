package com.snipsearch.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientGlowTest {
    private val density = 3.5f

    @Test
    fun shortEdgesGetTheDeeperBandInEitherOrientation() {
        val portrait = ambientGlowBands(1440f, 3120f, density)
        assertEquals(AMBIENT_GLOW_SHORT_EDGE_DP * density, portrait.topBottom, 1f)
        assertEquals(AMBIENT_GLOW_LONG_EDGE_DP * density, portrait.leftRight, 1f)

        val landscape = ambientGlowBands(3120f, 1440f, density)
        assertEquals(AMBIENT_GLOW_SHORT_EDGE_DP * density, landscape.leftRight, 1f)
        assertEquals(AMBIENT_GLOW_LONG_EDGE_DP * density, landscape.topBottom, 1f)
    }

    @Test
    fun bandsStayAWholeNumberOfPixelsAndWithinTheirShareOfTheScreen() {
        val small = ambientGlowBands(300f, 500f, density)
        assertEquals(500f * AMBIENT_GLOW_MAX_FRACTION, small.topBottom, 1f)
        assertEquals(small.topBottom, Math.round(small.topBottom).toFloat())

        val blooming = ambientGlowBands(1440f, 3120f, density, reach = 0.6f)
        assertEquals(AMBIENT_GLOW_SHORT_EDGE_DP * density * 0.6f, blooming.topBottom, 1f)
        assertEquals(0f, ambientGlowBands(1440f, 3120f, density, reach = 0f).leftRight)
    }

    @Test
    fun edgeUnitsRunClockwiseAndTurnWithTheScreen() {
        val w = 1000f
        val h = 2000f
        assertEquals(500f, perimeterArc(0.5f, w, h))
        assertEquals(w + 1000f, perimeterArc(1.5f, w, h))
        assertEquals(w + h + 500f, perimeterArc(2.5f, w, h))
        assertEquals(2 * w + h + 1000f, perimeterArc(3.5f, w, h))
        assertEquals(perimeterArc(3.5f, w, h), perimeterArc(-0.5f, w, h))
        // In landscape edge 0 is the right-hand side, a short edge.
        assertEquals(2000f + 500f, perimeterArc(0.5f, 2000f, 1000f))
    }

    @Test
    fun shortEdgesStayBrightestThroughoutTheDrift() {
        for ((w, h) in listOf(1080f to 2340f, 2340f to 1080f)) {
            for (drift in listOf(0f, 0.5f, 1f)) {
                val pools = ambientGlowPoolArcs(w, h, drift)
                // Brightest point in the middle half of the edge starting at arc [start].
                fun edgeMax(start: Float, length: Float) =
                    (0..40).maxOf { ambientGlowMask(start + length * (0.25f + 0.5f * it / 40), pools, w, h) }
                val top = edgeMax(0f, w)
                val right = edgeMax(w, h)
                val bottom = edgeMax(w + h, w)
                val left = edgeMax(2 * w + h, h)
                val (short, long) = if (h >= w) listOf(top, bottom) to listOf(left, right) else listOf(left, right) to listOf(top, bottom)
                assertTrue("${w}x$h drift $drift: short $short, long $long", short.min() > long.max())
                assertTrue(short.max() <= 1f && long.min() >= AMBIENT_GLOW_FLOOR)
            }
        }
    }

    @Test
    fun falloffIsFullAtTheEdgeAndGoneAtTheInnerEnd() {
        assertEquals(1f, ambientFalloff(0f), 0f)
        assertEquals(0f, ambientFalloff(1f), 0f)
        assertTrue(ambientFalloff(0.25f) > ambientFalloff(0.5f))
    }
}
