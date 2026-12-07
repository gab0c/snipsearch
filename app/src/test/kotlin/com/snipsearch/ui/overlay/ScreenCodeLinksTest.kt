package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenCodeLinksTest {
    @Test
    fun linkLabelsDropTheSchemeAndTrailOffAfterTheLimit() {
        assertEquals("mockofun.com", codeChipLabel("https://mockofun.com/", isUrl = true))
        assertEquals("qrto.org/rpcEum", codeChipLabel("HTTPS://qrto.org/rpcEum", isUrl = true))
        assertEquals("bit.ly/3MqL8sO?r=qr", codeChipLabel("http://bit.ly/3MqL8sO?r=qr", isUrl = true))
        val long = codeChipLabel("https://qrcodes.pro/scan/p/very-long-campaign-path?utm=1", isUrl = true)
        assertEquals("qrcodes.pro/scan/p/very…", long)
        assertEquals(CODE_LABEL_MAX_CHARS, long.codePointCount(0, long.length))
        assertEquals("https://x.example/", codeChipLabel("https://x.example/", isUrl = false))
        assertEquals("WIFI:S:home; T:WPA", codeChipLabel("WIFI:S:home;\n T:WPA", isUrl = false))
        assertEquals("😀😀😀…", codeChipLabel("😀".repeat(10), isUrl = false, maxChars = 4))
    }

    @Test
    fun chipsCenterOnTheirCodeAndStayOnScreen() {
        val placed = placeCodeChips(
            anchors = listOf(Offset(500f, 400f), Offset(5f, 5f), Offset(1075f, 2335f)),
            sizes = List(3) { IntSize(300, 100) },
            canvas = IntSize(1080, 2340),
            margin = 20,
            gap = 10,
        )
        assertEquals(IntOffset(350, 350), placed[0])
        assertEquals(IntOffset(20, 20), placed[1])
        assertEquals(IntOffset(760, 2220), placed[2])
    }

    @Test
    fun overlappingChipsMoveApartBelowOrAboveAtTheBottomEdge() {
        val sizes = List(3) { IntSize(300, 100) }
        val placed = placeCodeChips(
            listOf(Offset(500f, 400f), Offset(520f, 430f), Offset(480f, 420f)), sizes, IntSize(1080, 2340), 20, 10,
        )
        val rects = placed.mapIndexed { i, o -> Rect(o.x.toFloat(), o.y.toFloat(), o.x + 300f, o.y + 100f) }
        for (i in rects.indices) for (j in rects.indices) if (i < j) assertFalse("$i/$j", rects[i].overlaps(rects[j]))

        val bottom = placeCodeChips(
            listOf(Offset(500f, 2290f), Offset(500f, 2300f)), sizes.take(2), IntSize(1080, 2340), 20, 10,
        )
        assertTrue(bottom[1].y + 100 <= bottom[0].y)
    }
}
