package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityKind
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.extraction.ScreenCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenCodeLinksTest {
    @Test
    fun linkDisplayShowsHostNonDefaultPortAndPathWithoutHttpQueryOrFragment() {
        assertEquals(LinkDisplay("example.org", "/tickets/row-4"), linkDisplay("HTTPS://example.org/tickets/row-4?ref=promo#seats"))
        assertEquals(LinkDisplay("example.org", "/a"), linkDisplay("HTTP://example.org/a"))
        assertEquals(LinkDisplay("example.org:8080", "/login"), linkDisplay("http://example.org:8080/login?x=1"))
        assertEquals(LinkDisplay("example.org", "/ok"), linkDisplay("http://example.org:80/ok"))
        assertEquals(LinkDisplay("example.org", "/ok"), linkDisplay("https://example.org:443/ok"))
        assertEquals(LinkDisplay("example.org", null), linkDisplay("https://example.org/"))
        assertEquals(LinkDisplay("example.org", "/spring-concert-tickets-2026"), linkDisplay("https://example.org/spring-concert-tickets-2026"))
        assertEquals(LinkDisplay("example.org", null), linkDisplay("https://example.org/reset/9fK2mPqR7xL4nV8wB3cZ6tY1"))
        assertEquals(LinkDisplay("www.example.org", null), linkDisplay("www.example.org"))
    }

    @Test
    fun wifiShowsOnlyTheNetworkEvenWhenThePasswordContainsEscapedFieldSeparators() {
        assertEquals("Cafe; East", wifiName("""WIFI:T:WPA;P:pass\;S:secret;S:Cafe\; East;;"""))
        assertNull(wifiName("WIFI:T:WPA;P:secret;;"))
        assertNull(wifiName("otpauth://totp/Name?secret=abc"))
    }

    @Test
    fun payloadClassifierShowsOrdinaryTextAndMasksOnlySecretsAndOpaqueTokens() {
        val text = classifyCodePayload(DetectedEntity(EntityKind.QR_CODE, "Meeting Room B\n2:30 PM"))
        assertEquals(CodePayloadKind.TEXT, text.kind)
        assertEquals("Meeting Room B 2:30 PM", text.detail)
        assertFalse(text.sensitive)

        for (slug in listOf("Meeting-Room-Conference-Schedule", "Event-Badge-Number-402-Hall-B")) {
            val info = classifyCodePayload(DetectedEntity(EntityKind.QR_CODE, slug))
            assertEquals(slug, CodePayloadKind.TEXT, info.kind)
            assertFalse(slug, info.sensitive)
        }

        val digits = classifyCodePayload(DetectedEntity(EntityKind.BARCODE, "0123456789012"))
        assertEquals(CodePayloadKind.BARCODE_DIGITS, digits.kind)
        assertEquals("0123456789012", digits.detail)
        assertFalse(digits.sensitive)

        val wifi = classifyCodePayload(DetectedEntity(EntityKind.QR_CODE, "WIFI:T:WPA;S:Cafe Guest;P:espresso;;"))
        assertEquals(CodePayloadKind.WIFI, wifi.kind)
        assertEquals("Cafe Guest", wifi.detail)
        assertTrue(wifi.sensitive)

        val wifiNoSsid = classifyCodePayload(DetectedEntity(EntityKind.QR_CODE, "WIFI:T:WPA;P:espresso;;"))
        assertEquals(CodePayloadKind.WIFI, wifiNoSsid.kind)
        assertNull(wifiNoSsid.detail)
        assertTrue(wifiNoSsid.sensitive)

        for (login in listOf(
            "otpauth://totp/Example:demo?secret=ABC",
            "FIDO:/1234567890123456",
            "user=demo&password=secretvalue",
            """{"user":"demo","password":"123"}""",
            "https://user:pass@example.org/private",
        )) {
            val info = classifyCodePayload(DetectedEntity(EntityKind.QR_CODE, login))
            assertEquals(login, CodePayloadKind.LOGIN, info.kind)
            assertTrue(login, info.sensitive)
        }

        for (payment in listOf(
            "upi://pay?pa=shop@bank&pn=Shop",
            "bitcoin:bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh",
            "00020101021226370014BR.GOV.BCB.PIX0115shop@example6304ABCD",
            "BCD\n002\n1\nSCT\nBIC\nName",
        )) {
            val info = classifyCodePayload(DetectedEntity(EntityKind.QR_CODE, payment))
            assertEquals(payment, CodePayloadKind.PAYMENT, info.kind)
            assertTrue(payment, info.sensitive)
        }

        for (key in listOf(
            "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----",
            "AGE-SECRET-KEY-1QQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQQ",
            "[Interface]\nPrivateKey = abc123def456",
        )) {
            val info = classifyCodePayload(DetectedEntity(EntityKind.QR_CODE, key))
            assertEquals(key, CodePayloadKind.PRIVATE_KEY, info.kind)
            assertTrue(key, info.sensitive)
        }

        for (token in listOf(
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U",
            "Bearer abcdef1234567890",
            "ghp_1234567890abcdef1234567890abcdef",
            "550e8400-e29b-41d4-a716-446655440000",
            "a8f9c2e4b107d3f6a9e2c5b8d104f7a3",
            "9fK2mPqR7xL4nV8wB3cZ6tY1",
            "AB3D9-K7QM2-X4TP8-W6NR5-Z1HV0",
        )) {
            val info = classifyCodePayload(DetectedEntity(EntityKind.QR_CODE, token))
            assertEquals(token, CodePayloadKind.TOKEN, info.kind)
            assertTrue(token, info.sensitive)
        }

        assertFalse(isSensitiveCodePayload(DetectedEntity(EntityKind.QR_CODE, "https://example.org/a")))
        assertTrue(isSensitiveCodePayload(DetectedEntity(EntityKind.QR_CODE, "WIFI:S:Cafe;P:secret;;")))
    }

    @Test
    fun chipsCenterOnTheirCodeAndStayOnScreen() {
        val area = IntRect(20, 200, 1060, 2320)
        val size = IntSize(300, 100)
        assertEquals(IntRect(350, 350, 650, 450), placeCentered(Offset(500f, 400f), size, area))
        assertEquals(IntRect(20, 200, 320, 300), placeCentered(Offset(5f, 5f), size, area))
        assertEquals(IntRect(760, 2220, 1060, 2320), placeCentered(Offset(1075f, 2335f), size, area))
    }

    @Test
    fun aThirdChipBridgingTwoGroupsCombinesThemWithoutLosingOtherCodes() {
        val sizes = List(4) { IntSize(100, 100) }
        val groups = layoutCodeChips(
            listOf(50f, 210f, 130f, 600f).map { Rect(it - 5, 45f, it + 5, 55f) },
            sizes, sizes::get, IntRect(0, 0, 600, 100), clearance = 0, staggerGap = 4,
        )
        assertEquals(listOf(0, 1, 2), (groups.first() as PlacedCodeItem.Group).indices)
        assertEquals(3, (groups.last() as PlacedCodeItem.Single).index)
        assertEquals(IntRect(0, 0, 260, 100), groups.first().bounds)
    }

    @Test
    fun collidingPairDropsPathsFirstAndStaggersBeforeGrouping() {
        val area = IntRect(0, 0, 1000, 2000)
        // Two side-by-side QRs whose full chips collide, but compact (host-only) chips clear by 8px.
        val symbolsWide = listOf(Rect(100f, 400f, 400f, 700f), Rect(500f, 400f, 800f, 700f))
        val dropped = layoutCodeChips(
            symbols = symbolsWide,
            fullSizes = listOf(IntSize(480, 120), IntSize(480, 120)),
            compactSize = { IntSize(320, 120) },
            area = area,
            clearance = 20,
            staggerGap = 10,
        )
        assertEquals(2, dropped.size)
        val firstDropped = dropped[0] as PlacedCodeItem.Single
        val secondDropped = dropped[1] as PlacedCodeItem.Single
        assertTrue(firstDropped.compact && secondDropped.compact)
        assertTrue(hitBoxesClear(firstDropped.bounds, secondDropped.bounds, 20))
        // Neither had to stagger vertically once dropping paths cleared them.
        assertEquals(firstDropped.bounds.top, secondDropped.bounds.top)

        // Two closer side-by-side QRs where even compact chips collide horizontally, so stagger separates them.
        val symbolsTight = listOf(Rect(100f, 400f, 420f, 720f), Rect(460f, 400f, 780f, 720f))
        val staggered = layoutCodeChips(
            symbols = symbolsTight,
            fullSizes = listOf(IntSize(520, 120), IntSize(520, 120)),
            compactSize = { IntSize(440, 120) },
            area = area,
            clearance = 20,
            staggerGap = 10,
        )
        assertEquals(2, staggered.size)
        val a = staggered[0] as PlacedCodeItem.Single
        val b = staggered[1] as PlacedCodeItem.Single
        assertTrue(hitBoxesClear(a.bounds, b.bounds, 20))
        assertTrue(a.bounds.bottom + 20 <= b.bounds.top)
        assertTrue(symbolsTight[0].contains(Offset((a.bounds.left + a.bounds.right) / 2f, (a.bounds.top + a.bounds.bottom) / 2f)))
        assertTrue(symbolsTight[1].contains(Offset((b.bounds.left + b.bounds.right) / 2f, (b.bounds.top + b.bounds.bottom) / 2f)))

        // Tiny symbols where staggering would push the chip center outside its symbol must coalesce into a group.
        val tinySymbols = listOf(Rect(200f, 500f, 280f, 580f), Rect(300f, 500f, 380f, 580f))
        val grouped = layoutCodeChips(
            symbols = tinySymbols,
            fullSizes = listOf(IntSize(400, 120), IntSize(400, 120)),
            compactSize = { IntSize(400, 120) },
            area = area,
            clearance = 20,
            staggerGap = 10,
        )
        assertEquals(1, grouped.size)
        assertEquals(listOf(0, 1), (grouped.single() as PlacedCodeItem.Group).indices)

        // If an overlay control occupies the staggered zone, reject stagger and group instead.
        val blocked = layoutCodeChips(
            symbols = symbolsTight,
            fullSizes = listOf(IntSize(520, 120), IntSize(520, 120)),
            compactSize = { IntSize(440, 120) },
            area = area,
            clearance = 20,
            staggerGap = 10,
            avoid = listOf(IntRect(0, 400, 1000, 750)),
        )
        assertEquals(1, blocked.size)
        assertEquals(listOf(0, 1), (blocked.single() as PlacedCodeItem.Group).indices)
    }

    @Test
    fun groupedCodesOrderByVisualRowAndReadingDirectionKeepingDuplicatesDistinct() {
        val dupTopRight = ScreenCode(DetectedEntity(EntityKind.QR_CODE, "https://example.org/same"), PixelRegion(500, 100, 700, 300))
        val dupTopLeft = ScreenCode(DetectedEntity(EntityKind.QR_CODE, "https://example.org/same"), PixelRegion(100, 110, 300, 310))
        val bottom = ScreenCode(DetectedEntity(EntityKind.QR_CODE, "https://example.com/bottom"), PixelRegion(200, 500, 400, 700))

        val ltr = orderCodesForList(listOf(bottom, dupTopRight, dupTopLeft), rtl = false)
        assertEquals(listOf(dupTopLeft, dupTopRight, bottom), ltr)

        val rtl = orderCodesForList(listOf(bottom, dupTopLeft, dupTopRight), rtl = true)
        assertEquals(listOf(dupTopRight, dupTopLeft, bottom), rtl)
    }
}
