package com.snipsearch.extraction.ocr

import android.content.Context
import android.graphics.Bitmap
import android.os.Process
import com.snipsearch.extraction.OcrLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal data class OcrReadyInfo(val initMs: Long, val reused: Boolean)

internal interface OcrEngine : Closeable {
    fun recognize(
        argb: IntBuffer,
        width: Int,
        height: Int,
        stride: Int,
        isCancelled: () -> Boolean,
        onDetected: (regionCount: Int, detectMs: Long) -> Unit,
    ): List<OcrLine>

    fun recognize(
        argb: IntBuffer,
        width: Int,
        height: Int,
        stride: Int,
        isCancelled: () -> Boolean,
        onDetected: (regionCount: Int, detectMs: Long) -> Unit,
        pixelFormat: OcrCoordinator.PixelFormat,
    ): List<OcrLine> = recognize(argb, width, height, stride, isCancelled, onDetected)
}

/** Owns in-process ONNX sessions and serialized access to detector scratch/model state. */
internal class OcrCoordinator(
    context: Context,
    private val idleReleaseDelayMs: Long = DEFAULT_IDLE_RELEASE_DELAY_MS,
    private val engineFactory: (Context) -> OcrEngine = ::openEngine,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    internal enum class PixelFormat {
        ARGB,
        RGBA,
    }

    private val context = context.applicationContext
    private val workerDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
            runnable.run()
        }, "snip-ocr-worker").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateLock = Any()
    private val scanAdmission = Mutex()
    private var engine: OcrEngine? = null
    private var closed = false
    private var idleGeneration = 0L
    private var idleJob: Job? = null

    suspend fun warmUp(cancelIdleRelease: Boolean = true): OcrReadyInfo {
        if (cancelIdleRelease) retainModels()
        return withContext(workerDispatcher) {
            check(!isClosed()) { "OCR coordinator is destroyed" }
            val reused = engine != null
            val start = System.nanoTime()
            if (!reused) {
                val created = engineFactory(context)
                if (isClosed()) {
                    runCatching { created.close() }
                    throw CancellationException("OCR coordinator destroyed during initialization")
                }
                engine = created
            }
            val elapsed = (System.nanoTime() - start) / 1_000_000L
            OcrReadyInfo(initMs = if (reused) 0L else elapsed, reused = reused)
        }
    }

    suspend fun recognize(
        pixels: CropPixels,
        onReady: (OcrReadyInfo) -> Unit = {},
        onDetect: (Int, Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): List<OcrLine> = scanAdmission.withLock {
        // Waiters cancel before entering the worker queue, so superseded inputs can
        // be scrubbed even while an earlier native call is still running.
        withContext(workerDispatcher) {
            check(!isClosed()) { "OCR coordinator is destroyed" }
            val reused = engine != null
            val start = System.nanoTime()
            val activeEngine = engine ?: engineFactory(context).also {
                if (isClosed()) {
                    runCatching { it.close() }
                    throw CancellationException("OCR coordinator destroyed during initialization")
                }
                engine = it
            }
            val initMs = if (reused) 0L else (System.nanoTime() - start) / 1_000_000L
            onReady(OcrReadyInfo(initMs, reused))
            try {
                activeEngine.recognize(
                    argb = pixels.buffer,
                    width = pixels.width,
                    height = pixels.height,
                    stride = pixels.width,
                    isCancelled = isCancelled,
                    onDetected = onDetect,
                    pixelFormat = pixels.pixelFormat,
                )
            } catch (failure: Throwable) {
                if (engine === activeEngine) closeEngineLocked()
                throw failure
            }
        }
    }

    fun scheduleIdleRelease() {
        val scheduledAtNanos = nanoTime()
        val generation = synchronized(stateLock) {
            if (closed) return
            idleJob?.cancel()
            ++idleGeneration
        }
        // The shared Default pool may be busy after inference. Queue on the same dedicated
        // worker that owns the engine, and count idle time from hide rather than queue admission.
        val job = lifecycleScope.launch(workerDispatcher) {
            val elapsedMs = ((nanoTime() - scheduledAtNanos) / 1_000_000L).coerceAtLeast(0L)
            delay((idleReleaseDelayMs.coerceAtLeast(0L) - elapsedMs).coerceAtLeast(0L))
            if (!isClosed() && synchronized(stateLock) { idleGeneration == generation }) closeEngineLocked()
        }
        synchronized(stateLock) { if (!closed && idleGeneration == generation) idleJob = job else job.cancel() }
    }

    /** Destruction is queued on the worker so a VoiceInteractionSession callback never waits on native close. */
    fun destroy() {
        synchronized(stateLock) {
            if (closed) return
            closed = true
            idleGeneration++
            idleJob?.cancel()
            idleJob = null
        }
        lifecycleScope.launch {
            withContext(workerDispatcher) { closeEngineLocked() }
            lifecycleScope.cancel()
            workerDispatcher.close()
        }
    }

    private fun closeEngineLocked() {
        val current = engine ?: return
        engine = null
        runCatching { current.close() }
    }

    private fun isClosed(): Boolean = synchronized(stateLock) { closed }

    // Called synchronously when a session requests work, before it can be hidden.
    fun retainModels() {
        synchronized(stateLock) {
            check(!closed) { "OCR coordinator is destroyed" }
            idleJob?.cancel()
            idleJob = null
            idleGeneration++
        }
    }

    internal class CropPixels private constructor(
        val width: Int,
        val height: Int,
        private val storage: ByteBuffer,
        val pixelFormat: PixelFormat = PixelFormat.ARGB,
    ) : Closeable {
        val buffer: IntBuffer = storage.order(ByteOrder.nativeOrder()).asIntBuffer()
        private val disposed = AtomicBoolean(false)

        fun argbAt(index: Int): Int {
            val raw = buffer.get(index)
            return if (pixelFormat == PixelFormat.ARGB) {
                raw
            } else {
                (raw and 0xff00ff00.toInt()) or ((raw and 0xff) shl 16) or ((raw ushr 16) and 0xff)
            }
        }

        override fun close() {
            if (!disposed.compareAndSet(false, true)) return
            buffer.clear()
            while (buffer.hasRemaining()) buffer.put(0)
            buffer.clear()
        }

        companion object {
            private const val STRIP_ROWS = 128

            internal fun parseCopyPixelsProbeWord(word: Int): PixelFormat? = when (word) {
                0xff332211.toInt() -> PixelFormat.RGBA
                0xff112233.toInt() -> PixelFormat.ARGB
                else -> null
            }

            private val copyPixelsBufferFormat: PixelFormat? by lazy {
                val probe = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                try {
                    probe.eraseColor(0xff112233.toInt())
                    val buf = ByteBuffer.allocateDirect(Int.SIZE_BYTES).order(ByteOrder.nativeOrder())
                    probe.copyPixelsToBuffer(buf)
                    buf.rewind()
                    parseCopyPixelsProbeWord(buf.int)
                } catch (_: Exception) {
                    null
                } finally {
                    probe.recycle()
                }
            }

            fun copy(
                bitmap: Bitmap,
                isCancelled: () -> Boolean = { false },
                onAllocated: (CropPixels) -> Unit = {},
                afterStrip: ((nextY: Int) -> Unit)? = null,
            ): CropPixels? = copyInternal(
                bitmap = bitmap,
                isCancelled = isCancelled,
                onAllocated = onAllocated,
                afterStrip = afterStrip,
                directCopyFormat = copyPixelsBufferFormat,
            )

            internal fun copyInternal(
                bitmap: Bitmap,
                isCancelled: () -> Boolean = { false },
                onAllocated: (CropPixels) -> Unit = {},
                afterStrip: ((nextY: Int) -> Unit)? = null,
                directCopyFormat: PixelFormat? = copyPixelsBufferFormat,
            ): CropPixels? {
                if (bitmap.isRecycled || isCancelled()) return null
                if (bitmap.config == Bitmap.Config.HARDWARE) {
                    return withMutableArgbCopy(bitmap) { software ->
                        copyInternal(software, isCancelled, onAllocated, afterStrip, directCopyFormat)
                    }
                }
                val width = bitmap.width
                val height = bitmap.height
                require(width in 1..8192 && height in 1..8192 && width.toLong() * height <= 16_777_216L)
                // copyPixelsToBuffer preserves raw premultiplied bytes, whereas getPixels
                // un-premultiplies translucent pixels; restrict the direct fast path to
                // bitmaps whose RGB channels cannot differ under premultiplication and
                // whose probed native buffer format is explicitly recognized.
                if (
                    directCopyFormat != null &&
                    bitmap.config == Bitmap.Config.ARGB_8888 &&
                    (!bitmap.hasAlpha() || !bitmap.isPremultiplied) &&
                    afterStrip == null
                ) {
                    val bytes = ByteBuffer.allocateDirect(width * height * Int.SIZE_BYTES).order(ByteOrder.nativeOrder())
                    val pixels = CropPixels(width, height, bytes, directCopyFormat)
                    try {
                        onAllocated(pixels)
                        if (bitmap.isRecycled || isCancelled()) {
                            pixels.close()
                            return null
                        }
                        bitmap.copyPixelsToBuffer(bytes)
                        if (isCancelled()) {
                            pixels.close()
                            return null
                        }
                        pixels.buffer.position(0)
                        pixels.buffer.limit(width * height)
                        return pixels
                    } catch (failure: Throwable) {
                        pixels.close()
                        throw failure
                    }
                }
                val bytes = ByteBuffer.allocateDirect(width * height * Int.SIZE_BYTES).order(ByteOrder.nativeOrder())
                val pixels = CropPixels(width, height, bytes, PixelFormat.ARGB)
                val stripHeight = minOf(STRIP_ROWS, height)
                var strip: IntArray? = null
                try {
                    onAllocated(pixels)
                    strip = IntArray(width * stripHeight)
                    var y = 0
                    while (y < height) {
                        if (bitmap.isRecycled || isCancelled()) {
                            pixels.close()
                            return null
                        }
                        val rows = minOf(stripHeight, height - y)
                        bitmap.getPixels(strip, 0, width, 0, y, width, rows)
                        pixels.buffer.put(strip, 0, width * rows)
                        y += rows
                        afterStrip?.invoke(y)
                    }
                    if (isCancelled()) { pixels.close(); return null }
                    pixels.buffer.flip()
                    return pixels
                } catch (failure: Throwable) {
                    pixels.close()
                    throw failure
                } finally {
                    strip?.fill(0)
                }
            }
        }
    }

    companion object {
        const val DEFAULT_IDLE_RELEASE_DELAY_MS = 60_000L
        private fun openEngine(context: Context): OcrEngine =
            context.assets.openFd("ocr/PP-OCRv6_tiny_det_infer.onnx").use { det ->
                context.assets.openFd("ocr/PP-OCRv6_tiny_rec_infer.onnx").use { rec ->
                    context.assets.openFd("ocr/ppocrv6_tiny_keys.txt").use { keys ->
                        PaddleOcrEngine.open(det, rec, keys) {
                            context.assets.openFd("ocr/cyrillic_PP-OCRv5_mobile_rec_infer.onnx").use { cyrillic ->
                                context.assets.openFd("ocr/ppocrv5_cyrillic_keys.txt").use { cyrillicKeys ->
                                    val source = PaddleOcrEngine.readModelSource(cyrillic)
                                    try {
                                        source to PaddleOcrEngine.readModelBytes(cyrillicKeys)
                                    } catch (failure: Throwable) {
                                        source.close()
                                        throw failure
                                    }
                                }
                            }
                        }
                    }
                }
            }
    }
}

internal fun <T> withMutableArgbCopy(bitmap: Bitmap, action: (Bitmap) -> T): T {
    val software = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        ?: throw IOException("Could not copy screenshot pixels")
    return try {
        action(software)
    } finally {
        if (!software.isRecycled) {
            if (software.isMutable) runCatching { software.eraseColor(0) }
            software.recycle()
        }
    }
}
