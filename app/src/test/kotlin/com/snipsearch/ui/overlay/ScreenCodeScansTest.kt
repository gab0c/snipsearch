package com.snipsearch.ui.overlay

import android.graphics.Bitmap
import com.snipsearch.extraction.CodeLuminance
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityKind
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.extraction.ScreenCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenCodeScansTest {
    private val top = code("https://top.example/", PixelRegion(100, 100, 300, 300))
    private val bottom = code("https://bottom.example/", PixelRegion(100, 1500, 300, 1700))
    private val screenshot by lazy { Bitmap.createBitmap(400, 2000, Bitmap.Config.ARGB_8888).apply { eraseColor(-1) } }

    private class Call(val plane: CodeLuminance, val region: PixelRegion?) {
        val offsetX get() = region?.left ?: 0
        val offsetY get() = region?.top ?: 0
    }

    private val calls = mutableListOf<Call>()
    private var results: (Call) -> List<ScreenCode> = { listOf(top, bottom) }

    private fun scans() = ScreenCodeScans(Dispatchers.Unconfined, Dispatchers.Unconfined) { plane, region, _, _ ->
        val call = Call(plane, region)
        calls += call
        results(call)
    }

    @Test
    fun selectionsAfterTheFullScanReuseItsCodesWithoutScanningAgain() {
        val scans = scans()
        assertNull("nothing is known before a scan", scans.codesIn(PixelRegion(0, 0, 400, 1000)))

        scans.startFullScan(screenshot)
        scans.startFullScan(screenshot)
        assertEquals(1, calls.size)
        assertEquals(400 * 2000, calls.single().plane.bytes.size)
        assertEquals(ScreenCodeScans.Status.COMPLETE, scans.fullScan)

        val upper = PixelRegion(0, 0, 400, 1000)
        scans.scanRegion(screenshot, upper, upper)
        assertEquals("a selection is answered from the cache", 1, calls.size)
        assertEquals(listOf(top), scans.codesIn(upper))
        assertEquals(listOf(bottom), scans.codesIn(PixelRegion(0, 1000, 400, 2000)))
        assertEquals(emptyList<ScreenCode>(), scans.codesIn(PixelRegion(300, 0, 400, 100)))
        assertEquals("links outside the selection are hidden", listOf(top), scans.visibleCodes(upper))
        assertEquals(listOf(top, bottom), scans.visibleCodes(null))
        assertTrue("the luminance copy is zeroed once scanned", calls.single().plane.bytes.all { it == 0.toByte() })
    }

    @Test
    fun aSelectionBeforeTheFullScanIsScannedOnceAndJoinsTheCache() {
        val scans = scans()
        val region = PixelRegion(50, 1400, 350, 1800)
        results = { listOf(code("https://bottom.example/", PixelRegion(102, 1498, 298, 1702))) }

        scans.scanRegion(screenshot, region, region)
        scans.scanRegion(screenshot, region, region)
        assertEquals(1, calls.size)
        assertEquals(300 * 400, calls.single().plane.bytes.size)
        assertEquals(50 to 1400, calls.single().offsetX to calls.single().offsetY)
        assertEquals(1, scans.codesIn(region)?.size)
        assertNull("another selection still needs a scan", scans.codesIn(PixelRegion(0, 0, 400, 400)))

        results = { listOf(top, bottom) }
        scans.startFullScan(screenshot)
        assertEquals(2, calls.size)
        assertEquals("the same symbol is not listed twice", 2, scans.codes.size)
        assertEquals(listOf("https://top.example/"), scans.codesIn(PixelRegion(0, 0, 400, 400))?.map { it.entity.value })
    }

    @Test
    fun aLockedCropIsScannedFromItsOwnPixelsInScreenshotCoordinates() {
        val scans = scans()
        val crop = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(-1) }
        scans.scanRegion(crop, PixelRegion(0, 0, 200, 300), PixelRegion(80, 90, 280, 390))
        assertEquals(80 to 90, calls.single().offsetX to calls.single().offsetY)
        assertEquals(listOf(top), scans.codesIn(PixelRegion(80, 90, 280, 390)))
    }

    @Test
    fun lockingACropStopsTheFullScanAndLetsTheCropBeScanned() {
        val queued = ArrayDeque<Runnable>()
        val scans = ScreenCodeScans(
            java.util.concurrent.Executor { queued += it }.asCoroutineDispatcher(),
            Dispatchers.Unconfined,
        ) { plane, region, _, _ ->
            calls += Call(plane, region)
            listOf(top)
        }
        scans.startFullScan(screenshot)
        assertEquals(ScreenCodeScans.Status.RUNNING, scans.fullScan)
        assertNull(scans.codesIn(PixelRegion(0, 0, 400, 400)))

        scans.lockTo(PixelRegion(80, 90, 280, 390))
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals("the uncropped pixels were never read", 0, calls.size)
        assertEquals(ScreenCodeScans.Status.IDLE, scans.fullScan)

        val crop = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888)
        scans.scanRegion(crop, PixelRegion(0, 0, 200, 300), PixelRegion(80, 90, 280, 390))
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals(listOf(PixelRegion(80, 90, 280, 390)), calls.map { it.region })
    }

    @Test
    fun lockingACropStopsTheScanOfAnEarlierWiderSelection() {
        val queued = ArrayDeque<Runnable>()
        val scans = ScreenCodeScans(
            java.util.concurrent.Executor { queued += it }.asCoroutineDispatcher(),
            Dispatchers.Unconfined,
        ) { plane, region, _, _ ->
            calls += Call(plane, region)
            listOf(top, bottom)
        }
        val wide = PixelRegion(0, 0, 400, 2000)
        val crop = PixelRegion(0, 0, 400, 1000)
        scans.scanRegion(screenshot, wide, wide)
        scans.lockTo(crop)
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals("the wide selection's pixels were never read", 0, calls.size)
        assertEquals(emptyList<ScreenCode>(), scans.codes)
        assertNull("the crop still needs its own scan", scans.codesIn(crop))
    }

    @Test
    fun clearingTheSelectionStopsItsScanButKeepsFinishedResults() {
        val queued = ArrayDeque<Runnable>()
        val scans = ScreenCodeScans(
            java.util.concurrent.Executor { queued += it }.asCoroutineDispatcher(),
            Dispatchers.Unconfined,
        ) { plane, region, _, _ ->
            calls += Call(plane, region)
            listOf(top)
        }
        val done = PixelRegion(0, 0, 400, 400)
        scans.scanRegion(screenshot, done, done)
        while (queued.isNotEmpty()) queued.removeFirst().run()
        val cleared = PixelRegion(0, 1000, 400, 2000)
        scans.scanRegion(screenshot, cleared, cleared)

        scans.cancelRegionScan()
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals("the cleared selection's pixels were never read", listOf(done), calls.map { it.region })
        assertEquals(listOf(top), scans.codesIn(done))
        assertNull(scans.codesIn(cleared))
        // Selecting the same area again scans it from scratch.
        scans.scanRegion(screenshot, cleared, cleared)
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals(listOf(done, cleared), calls.map { it.region })
    }

    @Test
    fun resizingBackToAScannedAreaStopsTheScanInFlight() {
        val queued = ArrayDeque<Runnable>()
        val scans = ScreenCodeScans(
            java.util.concurrent.Executor { queued += it }.asCoroutineDispatcher(),
            Dispatchers.Unconfined,
        ) { plane, region, _, _ ->
            calls += Call(plane, region)
            listOf(top)
        }
        val cached = PixelRegion(0, 0, 400, 400)
        scans.scanRegion(screenshot, cached, cached)
        while (queued.isNotEmpty()) queued.removeFirst().run()
        val larger = PixelRegion(0, 0, 400, 1200)
        scans.scanRegion(screenshot, larger, larger)

        scans.cancelRegionScan(keep = larger)
        scans.cancelRegionScan(keep = cached)
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals("the larger area's pixels were never read", listOf(cached), calls.map { it.region })
        assertEquals(listOf(top), scans.codesIn(cached))
        assertNull(scans.codesIn(larger))
    }

    @Test
    fun lockingACropAfterTheFullScanKeepsOnlyCodesInsideIt() {
        val scans = scans()
        scans.startFullScan(screenshot)
        scans.lockTo(PixelRegion(0, 0, 400, 1000))
        assertEquals(listOf(top), scans.codes)
        assertEquals(ScreenCodeScans.Status.COMPLETE, scans.fullScan)
        assertEquals(listOf(top), scans.codesIn(PixelRegion(0, 0, 400, 1000)))
        assertEquals(1, calls.size)
    }

    @Test
    fun closingDropsEveryCodeAndRefusesNewScans() {
        val scans = scans()
        scans.startFullScan(screenshot)
        scans.close()
        assertEquals(emptyList<ScreenCode>(), scans.codes)
        scans.scanRegion(screenshot, PixelRegion(0, 0, 10, 10), PixelRegion(0, 0, 10, 10))
        assertEquals(1, calls.size)
    }

    @Test
    fun aRecycledScreenshotIsNeverRead() {
        val scans = scans()
        val recycled = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { recycle() }
        scans.startFullScan(recycled)
        assertEquals(0, calls.size)
        assertEquals(ScreenCodeScans.Status.IDLE, scans.fullScan)
    }

    @Test
    fun codeChipsBecomeEntityChipsWithAnOpenActionForLinks() {
        val wifi = ScreenCode(DetectedEntity(EntityKind.QR_CODE, "WIFI:S:x;;"), PixelRegion(0, 0, 10, 10))
        assertEquals(
            listOf(top.entity, DetectedEntity(EntityKind.URL, "https://top.example/"), wifi.entity),
            listOf(top, wifi).toEntities(),
        )
    }

    private fun code(value: String, bounds: PixelRegion) =
        ScreenCode(DetectedEntity(EntityKind.QR_CODE, value), bounds)
}
