package com.snipsearch.textsuite

import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.ui.overlay.resolveOverlayTextOptions
import org.junit.Assert.assertEquals
import org.junit.Test

class SharedSourceSetSmokeTest {
    @Test
    fun accessesProductionInternalAndSharedTypes() {
        val screen = PixelRegion(0, 0, 100, 100)
        val resolved = resolveOverlayTextOptions(
            listOf(OcrLine("Hello", listOf(OcrWord(0..4, PixelRegion(10, 10, 50, 30))))),
            emptyList(),
            screen,
            screen,
            screen,
        )
        assertEquals("Hello", resolved?.blocks?.single()?.text)
        assertEquals("1.0.0", TextSuiteVersions.SCHEMA_VERSION)
    }
}
