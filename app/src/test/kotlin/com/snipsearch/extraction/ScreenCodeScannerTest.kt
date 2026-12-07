package com.snipsearch.extraction

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenCodeScannerTest {
    private val width = 720
    private val height = 1400

    @Test
    fun findsEveryCodeOnScreenWithItsPositionIncludingInvertedAndOneDimensionalCodes() {
        val plane = blankScreen()
        draw(plane, "https://example.org/a", BarcodeFormat.QR_CODE, 40, 60, 200, 200)
        draw(plane, "https://qrto.org/rpcEum", BarcodeFormat.QR_CODE, 420, 300, 240, 240)
        draw(plane, "WIFI:S:home;T:WPA;P:secret;;", BarcodeFormat.QR_CODE, 60, 700, 220, 220, inverted = true)
        draw(plane, "ORDER-4321", BarcodeFormat.CODE_128, 360, 1150, 320, 100)
        val progress = mutableListOf<Int>()

        val codes = ScreenCodeScanner.scan(plane, width, height, onProgress = { progress += it.size })

        assertEquals(
            setOf(
                DetectedEntity(EntityKind.QR_CODE, "https://example.org/a"),
                DetectedEntity(EntityKind.QR_CODE, "https://qrto.org/rpcEum"),
                DetectedEntity(EntityKind.QR_CODE, "WIFI:S:home;T:WPA;P:secret;;"),
                DetectedEntity(EntityKind.BARCODE, "ORDER-4321"),
            ),
            codes.map { it.entity }.toSet(),
        )
        assertEquals(4, codes.size)
        assertCenteredIn(codes, "https://example.org/a", PixelRegion(40, 60, 240, 260))
        assertCenteredIn(codes, "https://qrto.org/rpcEum", PixelRegion(420, 300, 660, 540))
        assertCenteredIn(codes, "WIFI:S:home;T:WPA;P:secret;;", PixelRegion(60, 700, 280, 920))
        assertCenteredIn(codes, "ORDER-4321", PixelRegion(360, 1150, 680, 1250))
        // QR codes are reported before the slower passes for other formats.
        assertTrue(progress.first() < 4)
        assertEquals(4, progress.last())
    }

    @Test
    fun restoresThePlaneAndOffsetsCodesIntoScreenshotCoordinates() {
        val plane = ByteArray(300 * 300) { 0xff.toByte() }
        drawInto(plane, 300, "https://example.org/region", BarcodeFormat.QR_CODE, 40, 40, 220, 220)
        val before = plane.copyOf()

        val codes = ScreenCodeScanner.scan(plane, 300, 300, offsetX = 500, offsetY = 900)

        assertEquals(1, codes.size)
        assertTrue(codes.single().isInside(PixelRegion(540, 940, 760, 1160)))
        assertTrue("the caller's plane keeps its polarity", before.contentEquals(plane))
        assertEquals("https://example.org/region", codes.single().webUrl)
    }

    @Test
    fun stopsBetweenPassesOnceCancelledAndIgnoresBlankScreens() {
        val plane = blankScreen()
        draw(plane, "https://example.org/a", BarcodeFormat.QR_CODE, 40, 60, 200, 200)
        assertEquals(emptyList<ScreenCode>(), ScreenCodeScanner.scan(plane, width, height, isCancelled = { true }))
        draw(plane, "ORDER-4321", BarcodeFormat.CODE_128, 360, 1150, 320, 100)
        val before = plane.copyOf()
        var checks = 0
        // Cancelled once the dark QR pass returns: the light QR code is kept, barcode passes never run.
        val partial = ScreenCodeScanner.scan(plane, width, height, isCancelled = { checks++ >= 3 })
        assertEquals(listOf("https://example.org/a"), partial.map { it.entity.value })
        assertTrue("the plane is restored after a cancelled dark pass", before.contentEquals(plane))
        assertEquals(emptyList<ScreenCode>(), ScreenCodeScanner.scan(blankScreen(), width, height))
    }

    @Test
    fun aFullScreenScanCanSkipDarkNonQrCodesButStillFindsDarkQrCodes() {
        val plane = blankScreen()
        draw(plane, "https://example.org/dark", BarcodeFormat.QR_CODE, 40, 60, 220, 220, inverted = true)
        draw(plane, "ORDER-4321", BarcodeFormat.CODE_128, 360, 1150, 320, 100, inverted = true)

        val skipped = ScreenCodeScanner.scan(plane, width, height, invertedOtherFormats = false)
        assertEquals(listOf("https://example.org/dark"), skipped.map { it.entity.value })
        val all = ScreenCodeScanner.scan(plane, width, height)
        assertEquals(setOf("https://example.org/dark", "ORDER-4321"), all.map { it.entity.value }.toSet())
    }

    @Test
    fun onlyACodeWithAWebAddressIsALink() {
        val bounds = PixelRegion(0, 0, 10, 10)
        assertEquals("https://a.example/", ScreenCode(DetectedEntity(EntityKind.QR_CODE, "https://a.example/"), bounds).webUrl)
        assertNull(ScreenCode(DetectedEntity(EntityKind.QR_CODE, "javascript:alert(1)"), bounds).webUrl)
        assertNull(ScreenCode(DetectedEntity(EntityKind.QR_CODE, "https://user@a.example/"), bounds).webUrl)
        assertEquals(
            "a Data Matrix or Aztec link opens too",
            "https://a.example/",
            ScreenCode(DetectedEntity(EntityKind.BARCODE, "https://a.example/"), bounds).webUrl,
        )
        assertNull(ScreenCode(DetectedEntity(EntityKind.BARCODE, "ORDER-4321"), bounds).webUrl)
        assertEquals(
            "QR alphanumeric links get a scheme Android can resolve",
            "https://QRTO.EXAMPLE/RPCEUM",
            ScreenCode(DetectedEntity(EntityKind.QR_CODE, "HTTPS://QRTO.EXAMPLE/RPCEUM"), bounds).webUrl,
        )
    }

    @Test
    fun mergesTheSameSymbolFoundTwiceButKeepsRepeatedCodesElsewhere() {
        val entity = DetectedEntity(EntityKind.QR_CODE, "https://a.example/")
        val full = ScreenCode(entity, PixelRegion(100, 100, 300, 300))
        val regionScan = ScreenCode(entity, PixelRegion(104, 98, 296, 302))
        val elsewhere = ScreenCode(entity, PixelRegion(100, 900, 300, 1100))
        val other = ScreenCode(DetectedEntity(EntityKind.QR_CODE, "https://b.example/"), PixelRegion(100, 100, 300, 300))

        assertTrue(full.sameCodeAs(regionScan))
        assertFalse(full.sameCodeAs(elsewhere))
        assertEquals(listOf(full, elsewhere, other), listOf(full).mergedWith(listOf(regionScan, elsewhere, other)))
    }

    @Test
    fun boundsPadFinderPatternsAndGiveOneDimensionalCodesHeight() {
        val qr = ScreenCodeScanner.codeBounds(listOf(100f to 300f, 100f to 100f, 300f to 100f), 1000, 1000)
        assertEquals(PixelRegion(70, 70, 330, 330), qr)
        val row = ScreenCodeScanner.codeBounds(listOf(100f to 500f, 400f to 500f), 1000, 1000)
        assertEquals(500, (row.top + row.bottom) / 2)
        assertTrue(row.height > 40)
        val edge = ScreenCodeScanner.codeBounds(listOf(0f to 0f, 5f to 5f), 6, 6)
        assertEquals(PixelRegion(0, 0, 6, 6), edge)
    }

    private fun assertCenteredIn(codes: List<ScreenCode>, value: String, region: PixelRegion) {
        val code = codes.single { it.entity.value == value }
        assertTrue("$value at ${code.bounds} is outside $region", code.isInside(region))
    }

    private fun blankScreen() = ByteArray(width * height) { 0xf0.toByte() }

    private fun draw(
        plane: ByteArray, value: String, format: BarcodeFormat,
        left: Int, top: Int, w: Int, h: Int, inverted: Boolean = false,
    ) = drawInto(plane, width, value, format, left, top, w, h, inverted)

    private fun drawInto(
        plane: ByteArray, stride: Int, value: String, format: BarcodeFormat,
        left: Int, top: Int, w: Int, h: Int, inverted: Boolean = false,
    ) {
        val matrix = MultiFormatWriter().encode(value, format, w, h)
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            val dark = matrix[x, y] xor inverted
            plane[(top + y) * stride + left + x] = if (dark) 0 else 0xff.toByte()
        }
    }
}
