package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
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
    fun poolsTravelClockwiseAroundTheEdgesWithoutJumping() {
        val w = 1000f
        val h = 2000f
        assertEquals(Offset(0f, 0f), perimeterPoint(0f, w, h))
        assertEquals(Offset(500f, 0f), perimeterPoint(0.5f, w, h))
        assertEquals(Offset(w, 1000f), perimeterPoint(1.5f, w, h))
        assertEquals(Offset(500f, h), perimeterPoint(2.5f, w, h))
        assertEquals(Offset(0f, 1000f), perimeterPoint(3.5f, w, h))
        // Wraps both ways.
        assertEquals(perimeterPoint(3.5f, w, h), perimeterPoint(-0.5f, w, h))
        assertEquals(perimeterPoint(0.25f, w, h), perimeterPoint(4.25f, w, h))
        // Continuous across every corner.
        for (corner in 1..4) {
            val before = perimeterPoint(corner - 0.0001f, w, h)
            val after = perimeterPoint(corner + 0.0001f, w, h)
            assertTrue("corner $corner", (before - after).getDistance() < 1f)
        }
    }

    @Test
    fun twoPoolsStartOnTheShortEdges() {
        val edges = ambientGlowPools.map { it.start.toInt() }
        assertTrue(edges.count { it == 0 || it == 2 } >= 2)
    }

    @Test
    fun falloffIsFullAtTheEdgeAndGoneAtTheInnerEnd() {
        assertEquals(1f, ambientFalloff(0f), 0f)
        assertEquals(0f, ambientFalloff(1f), 0f)
        assertTrue(ambientFalloff(0.25f) > ambientFalloff(0.5f))
    }
}
