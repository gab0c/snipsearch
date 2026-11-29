package com.snipsearch.textsuite

import com.snipsearch.extraction.ocr.TextDetector
import com.snipsearch.extraction.ocr.TextDetectorScratch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.FloatBuffer

class TextDetectorCapTest {
    @Test
    fun textDetectorEnforces96RegionCapAcross95_96_97Blobs() {
        val width = 320
        val height = 480
        val cols = 8
        val blobW = 24
        val blobH = 4
        val pitchX = 36
        val pitchY = 20

        fun runWithBlobCount(count: Int): Int {
            val probs = FloatArray(width * height)
            for (idx in 0 until count) {
                val r = idx / cols
                val c = idx % cols
                val x0 = 10 + c * pitchX
                val y0 = 10 + r * pitchY
                for (y in y0 until (y0 + blobH)) {
                    for (x in x0 until (x0 + blobW)) {
                        probs[y * width + x] = 0.95f
                    }
                }
            }
            val regions = TextDetector.regions(FloatBuffer.wrap(probs), width, height, TextDetectorScratch())
            for (reg in regions) {
                val box = reg.bounds(0.0, 1.0, 1.0, 1.0, width, height)
                assertTrue("Expected positive region bounds: $box", box.width > 0 && box.height > 0)
            }
            for (i in 0 until regions.lastIndex) {
                val cyA = regions[i].y(0.5, 0.5)
                val cyB = regions[i + 1].y(0.5, 0.5)
                assertTrue(
                    "Expected sorted regions at index $i: cyA=$cyA cyB=$cyB",
                    cyA < cyB || (cyA == cyB && regions[i].x(0.5, 0.5) <= regions[i + 1].x(0.5, 0.5)),
                )
            }
            return regions.size
        }

        assertEquals(95, runWithBlobCount(95))
        assertEquals(96, runWithBlobCount(96))
        assertEquals(96, runWithBlobCount(97))
    }
}
