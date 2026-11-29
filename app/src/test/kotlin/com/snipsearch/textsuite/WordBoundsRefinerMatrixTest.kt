package com.snipsearch.textsuite

import com.snipsearch.extraction.PixelRegion
import com.snipsearch.extraction.ocr.DecodedWord
import com.snipsearch.extraction.ocr.WordBoundsRefiner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class WordBoundsRefinerMatrixTest {
    private val height = 48

    @Test
    fun refinerTightensOverlyWideCtcStepsAcrossBackgroundAndUnderlineVariants() {
        val scenarios = listOf(
            "dark_on_light",
            "light_on_dark",
            "gradient_bg",
            "underlined_text",
            "chat_bubble",
        )
        val width = 128
        val contentWidth = 120
        val steps = 16 // stepPx = 8.0
        val inkRect = PixelRegion(16, 12, 84, 34)
        // Oversized & shifted raw CTC steps: [4..14] -> x=[32..112)
        val word = DecodedWord("Sample", firstStep = 4, endStep = 14)

        for (scenario in scenarios) {
            val planar = FloatArray(3 * width * height)
            fillBackground(planar, width, contentWidth) { x, y ->
                when (scenario) {
                    "dark_on_light", "underlined_text" -> floatArrayOf(0.95f, 0.95f, 0.95f)
                    "light_on_dark" -> floatArrayOf(-0.85f, -0.85f, -0.85f)
                    "gradient_bg" -> {
                        val gx = 0.80f - 0.14f * (x.toFloat() / contentWidth)
                        val gy = -0.05f * (y.toFloat() / height)
                        val v = (gx + gy).coerceIn(-1f, 1f)
                        floatArrayOf(v, v, v)
                    }
                    "chat_bubble" -> floatArrayOf(-0.65f, 0.10f, 0.05f)
                    else -> floatArrayOf(0.9f, 0.9f, 0.9f)
                }
            }
            val fg = when (scenario) {
                "light_on_dark", "chat_bubble" -> floatArrayOf(0.95f, 0.95f, 0.95f)
                else -> floatArrayOf(-0.85f, -0.85f, -0.85f)
            }
            paintRect(planar, width, inkRect.left, inkRect.top, inkRect.right, inkRect.bottom, fg)
            if (scenario == "underlined_text") {
                paintRect(planar, width, inkRect.left, 37, inkRect.right, 39, fg)
            }

            val refined = WordBoundsRefiner.refine(
                planar = planar,
                width = width,
                contentWidth = contentWidth,
                height = height,
                steps = steps,
                words = listOf(word),
            ).single()

            val leftPx = (refined.hStart * contentWidth).toInt()
            val rightPx = (refined.hEnd * contentWidth).toInt()
            val topPx = (refined.vStart * height).toInt()
            val bottomPx = (refined.vEnd * height).toInt()
            val refinedBox = PixelRegion(leftPx, topPx, rightPx, bottomPx)

            // Raw unrefined projection: [32..112] x [0..48]
            val rawBox = PixelRegion(32, 0, 112, height)
            val refinedIoU = TextSuiteScorer.iou(refinedBox, inkRect)
            val rawIoU = TextSuiteScorer.iou(rawBox, inkRect)

            assertTrue("$scenario: refined leftPx=$leftPx out of range", abs(leftPx - inkRect.left) <= 4)
            assertTrue("$scenario: refined rightPx=$rightPx out of range", abs(rightPx - inkRect.right) <= 4)
            assertTrue("$scenario: refinedIoU=$refinedIoU <= rawIoU=$rawIoU", refinedIoU > rawIoU)
            assertTrue("$scenario: bounds normalized out of [0,1]", refined.hStart in 0.0..refined.hEnd && refined.hEnd <= 1.0)
        }
    }

    @Test
    fun refinerFallsBackGracefullyOnUniformOrZeroContrastInputs() {
        val width = 128
        val contentWidth = 120
        val steps = 16
        val words = listOf(DecodedWord("Alpha", 2, 6), DecodedWord("Beta", 8, 13))

        for (zeroContrast in listOf(false, true)) {
            val planar = FloatArray(3 * width * height)
            fillBackground(planar, width, contentWidth) { _, _ -> floatArrayOf(0.80f, 0.80f, 0.80f) }
            if (zeroContrast) {
                // Sub-threshold tint (0.03 < MIN_PEAK_SIGNAL=0.14)
                paintRect(planar, width, 16, 14, 52, 34, floatArrayOf(0.77f, 0.77f, 0.77f))
                paintRect(planar, width, 64, 14, 108, 34, floatArrayOf(0.77f, 0.77f, 0.77f))
            }
            val spans = WordBoundsRefiner.refine(planar, width, contentWidth, height, steps, words)
            assertEquals(2, spans.size)
            assertTrue(spans[0].hStart in 0.0..spans[0].hEnd)
            assertTrue(spans[0].hEnd <= spans[1].hStart + 1e-6)
            assertTrue(spans[1].hEnd <= 1.0)
            spans.forEach { sp ->
                assertTrue(sp.vStart in 0.0..sp.vEnd && sp.vEnd <= 1.0)
            }
        }
    }

    private fun fillBackground(
        planar: FloatArray,
        width: Int,
        contentWidth: Int,
        pixel: (x: Int, y: Int) -> FloatArray,
    ) {
        val plane = width * height
        val plane2 = plane * 2
        for (y in 0 until height) {
            for (x in 0 until width) {
                val bgr = pixel(x.coerceAtMost(contentWidth - 1), y)
                val off = y * width + x
                planar[off] = bgr[0]
                planar[plane + off] = bgr[1]
                planar[plane2 + off] = bgr[2]
            }
        }
    }

    private fun paintRect(
        planar: FloatArray,
        width: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        bgr: FloatArray,
    ) {
        val plane = width * height
        val plane2 = plane * 2
        for (y in top until bottom) {
            for (x in left until right) {
                val off = y * width + x
                planar[off] = bgr[0]
                planar[plane + off] = bgr[1]
                planar[plane2 + off] = bgr[2]
            }
        }
    }
}
