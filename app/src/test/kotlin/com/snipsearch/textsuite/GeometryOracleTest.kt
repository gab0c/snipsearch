package com.snipsearch.textsuite

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GeometryOracleTest {
    @Test
    fun perWordInkBoundsMatchIndependentForegroundColorSpanOracleAcrossAllSevenEdgeCases() {
        val result = GeometryOracleVerifier.runSelfCheck()
        assertTrue(
            "Geometry oracle failed: ${result.failureReason} (words=${result.checkedWords}, " +
                "minCov=${result.minCoverage}, maxSlack=${result.maxBorderSlackPx}, " +
                "occludedExcluded=${result.occludedExcluded}, swapCaught=${result.swapNegativeCaught})",
            result.passed,
        )
        assertTrue(result.checkedWords >= 11)
        assertTrue(result.minCoverage >= 0.98)
        assertTrue(result.maxBorderSlackPx <= 1)
        assertTrue(result.occludedExcluded)
        assertTrue(result.swapNegativeCaught)
    }
}
