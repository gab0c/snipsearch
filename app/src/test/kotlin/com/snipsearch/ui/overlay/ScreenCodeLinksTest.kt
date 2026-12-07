package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            area = area,
            gap = 10,
        )
        assertEquals(IntOffset(350, 350), placed[0])
        assertEquals("kept below the status bar and Close control", IntOffset(20, 200), placed[1])
        assertEquals(IntOffset(760, 2220), placed[2])
    }

    @Test
    fun overlappingChipsMoveApartBelowOrAboveAtTheBottomEdge() {
        val sizes = List(3) { IntSize(300, 100) }
        assertNoOverlaps(placeCodeChips(
            listOf(Offset(500f, 400f), Offset(520f, 430f), Offset(480f, 420f)), sizes, area, 10,
        ))

        val bottom = placeCodeChips(
            listOf(Offset(500f, 2290f), Offset(500f, 2300f), Offset(500f, 2310f)), sizes, area, 10,
        )
        assertNoOverlaps(bottom)
        assertEquals(listOf(2220, 2110, 2000), bottom.map { it.y })
    }

    @Test
    fun aChipWithNoFreeRoomKeepsItsPositionInsteadOfLooping() {
        val tight = IntRect(0, 0, 300, 100)
        val placed = placeCodeChips(listOf(Offset(150f, 50f), Offset(150f, 50f)), List(2) { IntSize(300, 100) }, tight, 10)
        assertEquals(listOf(IntOffset(0, 0), IntOffset(0, 0)), placed)
    }

    private val area = IntRect(20, 200, 1060, 2320)

    private fun assertNoOverlaps(placed: List<IntOffset>) {
        val rects = placed.map { o -> Rect(o.x.toFloat(), o.y.toFloat(), o.x + 300f, o.y + 100f) }
        for (i in rects.indices) for (j in rects.indices) if (i < j) assertFalse("$i/$j", rects[i].overlaps(rects[j]))
    }
}
