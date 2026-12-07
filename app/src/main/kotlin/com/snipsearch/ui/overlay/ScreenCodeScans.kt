package com.snipsearch.ui.overlay

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.snipsearch.extraction.CodeLuminance
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityKind
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.extraction.ScreenCode
import com.snipsearch.extraction.ScreenCodeScanner
import com.snipsearch.extraction.mergedWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Session cache of the codes decoded from one screenshot, in screenshot pixels.
 *
 * The full-screen scan runs once, after OCR. Until it completes, an image selection is scanned on
 * its own and its codes join the cache. Once it completes, every selection is answered from the
 * cache without scanning again. Call every method on the main thread. Pixels are copied before
 * a method returns, so the caller may recycle its bitmap right after. Codes live only in RAM and
 * [close] drops them.
 */
internal class ScreenCodeScans(
    private val worker: CoroutineDispatcher = Dispatchers.Default,
    private val publisher: CoroutineDispatcher = Dispatchers.Main,
    private val scanner: (CodeLuminance, PixelRegion?, () -> Boolean, (List<ScreenCode>) -> Unit) -> List<ScreenCode> =
        { plane, region, cancelled, progress ->
            ScreenCodeScanner.scan(
                plane.bytes, plane.width, plane.height,
                offsetX = region?.left ?: 0,
                offsetY = region?.top ?: 0,
                isCancelled = cancelled,
                // Dark non-QR codes are rare. Only a selection scanned before the full scan pays
                // for that pass; selections after it reuse its results without scanning again.
                invertedOtherFormats = region != null,
                onProgress = progress,
            )
        },
) {
    enum class Status { IDLE, RUNNING, COMPLETE }

    private val scope = CoroutineScope(SupervisorJob() + worker)
    private var fullJob: Job? = null
    private var regionJob: Job? = null
    private var regionInFlight: PixelRegion? = null
    private val scannedRegions = mutableSetOf<PixelRegion>()
    private var closed = false

    var fullScan by mutableStateOf(Status.IDLE)
        private set

    /** Every code found so far by the full-screen scan and by selection scans. */
    var codes by mutableStateOf<List<ScreenCode>>(emptyList())
        private set

    /** Bumped when a selection scan finishes, so readers of [codesIn] recompose. */
    private var regionScans by mutableStateOf(0)

    /** Starts the one full-screen scan. Later calls do nothing. */
    fun startFullScan(screenshot: Bitmap) {
        if (closed || fullScan != Status.IDLE || screenshot.isRecycled) return
        val plane = try {
            CodeLuminance.snapshot(screenshot, PixelRegion(0, 0, screenshot.width, screenshot.height))
        } catch (_: RuntimeException) {
            null
        }
        if (plane == null) {
            fullScan = Status.COMPLETE
            return
        }
        // A selection scan is now redundant; the full scan reports the same codes.
        regionJob?.cancel()
        regionJob = null
        regionInFlight = null
        fullScan = Status.RUNNING
        fullJob = launchScan(plane, null) { found, done ->
            codes = codes.mergedWith(found)
            if (done) fullScan = Status.COMPLETE
        }
    }

    /**
     * Scans [bitmapRegion] of [bitmap], which shows [imageRegion] of the screenshot at the same
     * size. Does nothing once the full scan has started, or when this region was already scanned.
     */
    fun scanRegion(bitmap: Bitmap, bitmapRegion: PixelRegion, imageRegion: PixelRegion) {
        if (closed || fullScan != Status.IDLE || bitmap.isRecycled) return
        if (imageRegion in scannedRegions || imageRegion == regionInFlight) return
        require(bitmapRegion.width == imageRegion.width && bitmapRegion.height == imageRegion.height)
        regionJob?.cancel()
        val plane = try {
            CodeLuminance.snapshot(bitmap, bitmapRegion)
        } catch (_: RuntimeException) {
            null
        }
        if (plane == null) {
            regionInFlight = null
            scannedRegions += imageRegion
            regionScans++
            return
        }
        regionInFlight = imageRegion
        regionJob = launchScan(plane, imageRegion) { found, done ->
            codes = codes.mergedWith(found)
            if (done) {
                scannedRegions += imageRegion
                if (regionInFlight == imageRegion) regionInFlight = null
                regionScans++
            }
        }
    }

    /**
     * Narrows the session to a locked crop. A running full-screen scan stops, so its uncropped
     * pixels are zeroed when the current decoding pass returns, and the crop can then be scanned
     * on its own. A scan of an earlier selection stops the same way. Codes outside [crop] are
     * dropped.
     */
    fun lockTo(crop: PixelRegion) {
        if (regionInFlight != null && regionInFlight != crop) {
            // An earlier, wider selection's pixels must not outlive the locked crop.
            regionJob?.cancel()
            regionJob = null
            regionInFlight = null
        }
        if (fullScan == Status.RUNNING) {
            fullJob?.cancel()
            fullJob = null
            fullScan = Status.IDLE
        }
        codes = codes.filter { it.isInside(crop) }
    }

    /**
     * Stops the scan of a selection the user cleared or changed, unless it is scanning [keep], so
     * it no longer competes with OCR or holds pixels outside the selection. Results of finished
     * scans stay cached.
     */
    fun cancelRegionScan(keep: PixelRegion? = null) {
        if (regionInFlight == null || regionInFlight == keep) return
        regionJob?.cancel()
        regionJob = null
        regionInFlight = null
    }

    /** Codes inside [region], or null while they are still being looked for. */
    fun codesIn(region: PixelRegion): List<ScreenCode>? {
        regionScans
        val known = when {
            fullScan == Status.COMPLETE -> true
            fullScan == Status.IDLE -> region in scannedRegions
            else -> false
        }
        return if (known) codes.filter { it.isInside(region) } else null
    }

    /** Codes to show over the screenshot: all of them, or only those inside [selection]. */
    fun visibleCodes(selection: PixelRegion?): List<ScreenCode> =
        if (selection == null) codes else codes.filter { it.isInside(selection) }

    fun close() {
        closed = true
        scope.cancel()
        fullJob = null
        regionJob = null
        regionInFlight = null
        scannedRegions.clear()
        codes = emptyList()
    }

    private fun launchScan(
        snapshot: CodeLuminance.Snapshot,
        region: PixelRegion?,
        publish: (List<ScreenCode>, Boolean) -> Unit,
    ): Job {
        val job = scope.launch {
            val started = System.nanoTime()
            val found = try {
                snapshot.take()?.use { plane ->
                    scanner(plane, region, { !isActive }) { partial ->
                        launch(publisher) { if (!closed) publish(partial, false) }
                    }
                }.orEmpty()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: RuntimeException) {
                emptyList()
            }
            // Counts and timings only; decoded payloads never reach the log.
            Log.i(TAG, "code_scan ${if (region == null) "full" else "region"} size=${snapshot.width}x${snapshot.height} " +
                "ms=${(System.nanoTime() - started) / 1_000_000L} codes=${found.size}")
            withContext(publisher) { if (!closed && isActive) publish(found, true) }
        }
        // Covers a job cancelled before its body took the pixels.
        job.invokeOnCompletion { snapshot.scrub() }
        return job
    }
}

private const val TAG = "SnipCodes"

/** Chip actions for [codes]: each code, plus an open-link action for a web link. */
internal fun List<ScreenCode>.toEntities(): List<DetectedEntity> = flatMap { code ->
    val url = code.webUrl
    if (url != null) listOf(code.entity, DetectedEntity(EntityKind.URL, url)) else listOf(code.entity)
}.distinct()
