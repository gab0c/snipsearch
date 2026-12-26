package com.snipsearch.extraction

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class EntityAndQrDetectorTest {
    @Test
    fun extractsTypedEntitiesInOrderWithoutDuplicatesOrOverlaps() {
        val text = """
            See (https://example.org/archive_(2026)), then email person+tag@example.org.
            Call +1 (415) 555-2671. Coupon code: SAVE-20. Tracking: 1234567890.
            Updated 2026-11-19. https://example.org/archive_(2026)
        """.trimIndent()
        assertEquals(
            listOf(
                DetectedEntity(EntityKind.URL, "https://example.org/archive_(2026)"),
                DetectedEntity(EntityKind.EMAIL, "person+tag@example.org"),
                DetectedEntity(EntityKind.PHONE, "+14155552671"),
                DetectedEntity(EntityKind.COUPON, "SAVE-20"),
                DetectedEntity(EntityKind.TRACKING, "1234567890"),
                DetectedEntity(EntityKind.DATE_TIME, "2026-11-19"),
            ),
            EntityAndQrDetector.extract(text),
        )
    }

    @Test
    fun onlyDispatchesWellFormedHttpAndHttpsUrls() {
        listOf(
            "javascript:alert(1)", "intent://example.org", "file:///private",
            "https://trusted.example@attacker.example/", "https://", "https://example.org/\n",
        ).forEach { assertFalse(it, EntityAndQrDetector.isWebUrl(it)) }
    }

    @Test
    fun linksKeepTheirSpellingAndOnlyInferHttpsForWholeKnownDomains() {
        val text = "HTTPS://EXAMPLE.org/Path www.example.ca, example.com/a?b=2. notes.md v1.2.3 " +
            "sample.com.exe ftp://example.com user@example.com https://good.org@evil.com"
        val links = EntityAndQrDetector.extract(text).filter { it.kind == EntityKind.URL }
        assertEquals(listOf("HTTPS://EXAMPLE.org/Path", "www.example.ca", "example.com/a?b=2"), links.map { it.value })
        assertEquals(listOf("https://EXAMPLE.org/Path", "https://www.example.ca", "https://example.com/a?b=2"),
            links.map { EntityAndQrDetector.webUrl(it.value) })
    }

    @Test
    fun identifiersHashNumbersAndBareLongDigitsAreNotPhoneNumbersButRealNumbersStillDial() {
        val text = """
            Order #1234567890, Qrder#1234567890, Qrder #1234567890, #1234567890, #5551234, #415-555-0199, Qrder # 1234567890
            Reference number: 123-456-7890, Tracking 4567891234, Ref. 7771234567
            9876543210, 9876543210 2 items, 1234567890 12.50, Item 012345678905 3.99
            Phone: +1 (415) 555-0199, 212-555-0123, Call 4155550199 or 4155550200
            Call support at 8005551234, Phone (mobile): 02079460958, Contact: 07700900123
            9998887776 3.50
            Phone
            6175550100
            Call us at
            3125550199
            Call us if you need help
            1234567890
            Phone # 206-555-0199
        """.trimIndent()
        assertEquals(
            listOf(
                "+14155550199", "2125550123", "4155550199", "4155550200", "8005551234",
                "02079460958", "07700900123", "6175550100", "3125550199", "2065550199",
            ),
            EntityAndQrDetector.extract(text).filter { it.kind == EntityKind.PHONE }.map { it.value },
        )
    }

    @Test
    fun findsDistinctStreetAddressesAndValidCalendarDraftsWithoutFlightButtons() {
        val text = "Order #1234 is on the way. 2 items are on the way. 3 hr drive. " +
            "123 Main St and 221B Baker Street; AC 123 BA249 ZZ123; 2028-02-29 at 9:30 pm, 2027-02-29, 25:75"
        assertEquals(listOf(
            DetectedEntity(EntityKind.ADDRESS, "123 Main St"),
            DetectedEntity(EntityKind.ADDRESS, "221B Baker Street"),
            DetectedEntity(EntityKind.DATE_TIME, "2028-02-29 at 9:30 pm"),
        ), EntityAndQrDetector.extract(text))
    }

    @Test
    fun calendarUsesLocalTimeButAllDayDatesUseUtcMidnight() {
        val zone = java.time.ZoneId.of("America/Toronto")
        val today = java.time.LocalDate.of(2027, 1, 2)
        val midnight = java.time.Instant.parse("2027-01-02T00:00:00Z").toEpochMilli()
        assertEquals(CalendarSelection(midnight, midnight + 86400000, true), CalendarSelection.parse("2027-01-02", zone))
        val noon = java.time.Instant.parse("2027-01-02T17:00:00Z").toEpochMilli()
        val expected = CalendarSelection(noon, noon + 3600000, false)
        assertEquals(expected, CalendarSelection.parse("January 2, 2027 at 12 PM", zone))
        assertEquals(expected, CalendarSelection.parse("12:00", zone, today))
        assertNull(CalendarSelection.parse("13 pm", zone))
    }

    @Test
    fun decodesNormalAndInvertedQrCodePixels() {
        val value = "https://example.org/qr?id=7"
        val expected = DetectedEntity(EntityKind.QR_CODE, value)
        assertEquals(expected, decode(value, BarcodeFormat.QR_CODE))
        assertEquals(expected, decode(value, BarcodeFormat.QR_CODE, inverted = true))
    }

    @Test
    fun decodesCode128AndIgnoresAnEmptyImage() {
        assertEquals(
            DetectedEntity(EntityKind.BARCODE, "ORDER-4321"),
            decode("ORDER-4321", BarcodeFormat.CODE_128),
        )
        assertNull(EntityAndQrDetector.decode(IntArray(64 * 64) { -1 }, 64, 64))
    }

    private fun decode(value: String, format: BarcodeFormat, inverted: Boolean = false): DetectedEntity? {
        val matrix = MultiFormatWriter().encode(value, format, 240, 120)
        val pixels = IntArray(matrix.width * matrix.height) { index ->
            if (matrix[index % matrix.width, index / matrix.width] xor inverted) 0xff000000.toInt() else -1
        }
        return EntityAndQrDetector.decode(pixels, matrix.width, matrix.height)
    }
}
