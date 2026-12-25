package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenCodeLinksTest {
    @Test
    fun linkLabelsShowTheDestinationAndMarkHttpWithoutExposingPathsOrTokens() {
        assertEquals("example.org", linkHost("HTTPS://example.org/token?secret=123"))
        assertEquals("example.org · HTTP", linkHost("HTTP://example.org/a"))
        assertEquals("www.example.org", linkHost("www.example.org"))
    }

    @Test
    fun wifiShowsOnlyTheNetworkEvenWhenThePasswordContainsEscapedFieldSeparators() {
        assertEquals("Cafe; East", wifiName("""WIFI:T:WPA;P:pass\;S:secret;S:Cafe\; East;;"""))
        assertNull(wifiName("WIFI:T:WPA;P:secret;;"))
        assertNull(wifiName("otpauth://totp/Name?secret=abc"))
    }

    @Test
    fun chipsCenterOnTheirCodeAndStayOnScreen() {
        val placed = groupCodeChips(
            anchors = listOf(Offset(500f, 400f), Offset(5f, 5f), Offset(1075f, 2335f)),
            sizes = List(3) { IntSize(300, 100) },
            area = IntRect(20, 200, 1060, 2320),
        )
        assertEquals(IntRect(350, 350, 650, 450), placed[0].bounds)
        assertEquals(IntRect(20, 200, 320, 300), placed[1].bounds)
        assertEquals(IntRect(760, 2220, 1060, 2320), placed[2].bounds)
    }

    @Test
    fun aThirdChipBridgingTwoGroupsCombinesThemWithoutLosingOtherCodes() {
        val groups = groupCodeChips(
            listOf(Offset(50f, 50f), Offset(210f, 50f), Offset(130f, 50f), Offset(600f, 50f)),
            List(4) { IntSize(100, 100) }, IntRect(0, 0, 600, 100),
        )
        assertEquals(listOf(listOf(0, 1, 2), listOf(3)), groups.map { it.indices })
        assertEquals(IntRect(0, 0, 260, 100), groups.first().bounds)
    }
}
