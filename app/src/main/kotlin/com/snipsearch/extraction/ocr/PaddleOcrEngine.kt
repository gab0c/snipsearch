package com.snipsearch.extraction.ocr

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.res.AssetFileDescriptor
import android.os.Process
import android.util.Log
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal class PaddleOcrEngine private constructor(
    private val environment: OrtEnvironment,
    private val detector: OrtSession,
    private val recBundleFuture: CompletableFuture<OpenedRecognizer<OrtSession>>,
    private val recInitThread: Thread,
    private val initClosed: AtomicBoolean,
    private val recWorkerCount: Int,
    private val detScratch: DirectFloatScratch,
    private val detRegionScratch: TextDetectorScratch,
    private val recScratches: Array<DirectFloatScratch>,
    private val recRefineScratches: Array<WordBoundsScratch>,
    private val recExecutor: ExecutorService,
    private val readers: Map<ScriptReader, LazyRecognizer<OrtSession>> = emptyMap(),
) : OcrEngine {
    override fun recognize(
        argb: IntBuffer,
        width: Int,
        height: Int,
        stride: Int,
        isCancelled: () -> Boolean,
        onDetected: (regionCount: Int, detectMs: Long) -> Unit,
    ): List<OcrLine> = recognize(
        argb = argb,
        width = width,
        height = height,
        stride = stride,
        isCancelled = isCancelled,
        onDetected = onDetected,
        pixelFormat = OcrCoordinator.PixelFormat.ARGB,
    )

    override fun recognize(
        argb: IntBuffer,
        width: Int,
        height: Int,
        stride: Int,
        isCancelled: () -> Boolean,
        onDetected: (regionCount: Int, detectMs: Long) -> Unit,
        pixelFormat: OcrCoordinator.PixelFormat,
    ): List<OcrLine> {
        if (isCancelled()) return emptyList()
        val isRgba = pixelFormat == OcrCoordinator.PixelFormat.RGBA
        val detStartNanos = System.nanoTime()
        val dims = detectorDimensions(width, height)
        val detWidth = dims.detWidth
        val detHeight = dims.detHeight
        val scaleX = dims.scaleX
        val scaleY = dims.scaleY

        val regions = infer(
            session = detector,
            scratch = detScratch,
            width = detWidth,
            height = detHeight,
            fill = { input, scratch ->
                fillDetectorInput(
                    argb = argb,
                    width = width,
                    height = height,
                    stride = stride,
                    detWidth = detWidth,
                    detHeight = detHeight,
                    scaleX = scaleX,
                    scaleY = scaleY,
                    input = input,
                    scratch = scratch,
                    isRgba = isRgba,
                    executor = recExecutor,
                    maxThreads = minOf(4, recWorkerCount),
                    isCancelled = isCancelled,
                )
            },
        ) { shape, output, _, _ ->
            require(shape.contentEquals(longArrayOf(1, 1, detHeight.toLong(), detWidth.toLong())))
            TextDetector.regions(output.floatBuffer!!, detWidth, detHeight, detRegionScratch)
        } ?: return emptyList()
        val detMs = (System.nanoTime() - detStartNanos) / 1_000_000L
        onDetected(regions.size, detMs)
        if (regions.isEmpty()) releaseUnusedReaders()
        if (regions.isEmpty() || isCancelled()) return emptyList()

        val recBundle = awaitRecognizer(isCancelled) ?: return emptyList()
        val results = arrayOfNulls<OcrLine>(regions.size)
        val pixels = PixelSource(argb, width, height, stride, isRgba)
        val scripts = arrayOfNulls<LineScript>(regions.size)
        recognizeRegions(pixels, regions.indices.toList(), regions, scaleX, scaleY, isCancelled) { index, worker ->
            val reading = recognizeLine(recBundle, worker, regions[index], scaleX, scaleY, probeScript = readers.isNotEmpty())
            results[index] = assembleOcrLine(reading)
            scripts[index] = reading.script
        }
        if (readers.isNotEmpty() && !isCancelled()) {
            val reread = rereadScripts(recBundle, pixels, regions, scaleX, scaleY, results, scripts, isCancelled)
            if (!isCancelled()) rereadCyrillic(pixels, regions, scaleX, scaleY, results, reread, isCancelled)
            releaseUnusedReaders()
        }
        return if (isCancelled()) emptyList() else RightToLeftLine.normalizePersian(results.filterNotNull())
    }

    /** Each open recognizer takes 75 MB or more, and the next scan is most likely of the same screen or language. */
    private fun releaseUnusedReaders() = readers.values.forEach { it.releaseUnlessUsed() }

    /** One recognition worker's image view and scratch buffers. */
    private class Worker(val image: CropImage, val scratch: DirectFloatScratch, val refineScratch: WordBoundsScratch)

    /** A line read by one recognizer: its words from left to right, and Tiny's guess at its script. */
    private class LineReading(val words: List<RightToLeftLine.VisualWord>, val script: LineScript?)

    private fun assembleOcrLine(reading: LineReading): OcrLine? {
        val text = StringBuilder()
        val words = ArrayList<OcrWord>(reading.words.size)
        for ((index, word) in reading.words.withIndex()) {
            if (index > 0) text.append(' ')
            val start = text.length
            text.append(word.text)
            if (word.bounds.width > 0 && word.bounds.height > 0) words += OcrWord(start until text.length, word.bounds)
        }
        return assembleOcrLine(text.toString(), words)
    }

    private class PixelSource(val argb: IntBuffer, val width: Int, val height: Int, val stride: Int, val isRgba: Boolean) {
        fun image() = CropImage(argb.duplicate(), width, height, stride, isRgba)
    }

    /** Runs [read] for each of [indices], spread over the recognition workers. */
    private fun recognizeRegions(
        pixels: PixelSource,
        indices: List<Int>,
        regions: List<TextRegion>,
        scaleX: Double,
        scaleY: Double,
        isCancelled: () -> Boolean,
        read: (index: Int, worker: Worker) -> Unit,
    ) {
        if (indices.isEmpty()) return
        fun worker(id: Int) = Worker(pixels.image(), recScratches[id], recRefineScratches[id])
        if (indices.size == 1 || recWorkerCount <= 1) {
            val worker = worker(0)
            for (index in indices) {
                if (isCancelled()) break
                read(index, worker)
            }
            return
        }
        // Longest-first scheduling keeps wide lines from forming a serial tail.
        val order = indices.sortedByDescending { regions[it].aspectRatio(scaleX, scaleY) }.toIntArray()
        val nextTask = AtomicInteger(0)
        val aborted = AtomicBoolean(false)
        executeAndAwaitAll(
            executor = recExecutor,
            taskCount = minOf(recWorkerCount, order.size),
            onAbort = { aborted.set(true) },
        ) { workerId ->
            val worker = worker(workerId)
            while (!isCancelled() && !aborted.get()) {
                val orderIdx = nextTask.getAndIncrement()
                if (orderIdx >= order.size) break
                read(order[orderIdx], worker)
            }
        }
    }

    /**
     * Reads the lines [LineScript.plan] picked again with the recognizer of their script. Its reading replaces
     * Tiny's only when it has letters of that script. Returns the lines replaced. A failure keeps Tiny's lines.
     */
    private fun rereadScripts(
        tiny: OpenedRecognizer<OrtSession>,
        pixels: PixelSource,
        regions: List<TextRegion>,
        scaleX: Double,
        scaleY: Double,
        results: Array<OcrLine?>,
        scripts: Array<LineScript?>,
        isCancelled: () -> Boolean,
    ): Set<Int> {
        val replaced = HashSet<Int>()
        for ((script, candidates) in LineScript.plan(scripts.asList())) {
            val recognizer = readers[script] ?: continue
            reread(script, recognizer, candidates.size, regions.size) { opened ->
                val lines = arrayOfNulls<OcrLine>(regions.size)
                recognizeRegions(pixels, candidates, regions, scaleX, scaleY, isCancelled) { index, worker ->
                    lines[index] = if (script.rightToLeft) {
                        val words = scripts[index]!!.segments.flatMap { segment ->
                            val part = regions[index].slice(segment.start, segment.end)
                            if (segment.foreign) {
                                recognizeLine(opened, worker, part, scaleX, scaleY, script).words
                            } else {
                                recognizeLine(tiny, worker, part, scaleX, scaleY).words
                            }
                        }
                        RightToLeftLine.assemble(words)
                    } else {
                        assembleOcrLine(recognizeLine(opened, worker, regions[index], scaleX, scaleY, script))
                    }
                }
                if (isCancelled()) return@reread 0
                val accepted = candidates.filter { lines[it] != null && LineScript.accept(script, lines[it]!!.text, hanLine = scripts[it]?.reader == null) }
                for (index in accepted) results[index] = lines[index]
                replaced += accepted
                accepted.size
            }
            if (isCancelled()) break
        }
        return replaced
    }

    /**
     * Tiny has no Cyrillic keys and reads Cyrillic as Latin look-alikes. Lines that look like that are read
     * again with the Cyrillic recognizer, and its reading replaces Tiny's only where it is mostly Cyrillic.
     */
    private fun rereadCyrillic(
        pixels: PixelSource,
        regions: List<TextRegion>,
        scaleX: Double,
        scaleY: Double,
        results: Array<OcrLine?>,
        alreadyReread: Set<Int>,
        isCancelled: () -> Boolean,
    ) {
        val recognizer = readers[ScriptReader.CYRILLIC] ?: return
        val candidates = CyrillicReading.candidates(results.mapIndexed { index, line -> line?.text.takeIf { index !in alreadyReread } })
        if (candidates.isEmpty()) return
        reread(ScriptReader.CYRILLIC, recognizer, candidates.size, regions.size) { opened ->
            val lines = arrayOfNulls<OcrLine>(regions.size)
            recognizeRegions(pixels, candidates, regions, scaleX, scaleY, isCancelled) { index, worker ->
                lines[index] = assembleOcrLine(recognizeLine(opened, worker, regions[index], scaleX, scaleY))
            }
            if (isCancelled()) return@reread 0
            candidates.count { index ->
                // A low-confidence reading of a large heading drops every word; Tiny's look-alikes may still map back.
                val read = lines[index] ?: results[index] ?: return@count false
                val line = read.copy(text = CyrillicReading.unmixScripts(read.text))
                CyrillicReading.accept(line.text).also { if (it) results[index] = line }
            }
        }
    }

    /** Opens [recognizer] if needed and logs what [read] kept. A failure leaves the lines as they are. */
    private fun reread(
        script: ScriptReader,
        recognizer: LazyRecognizer<OrtSession>,
        candidates: Int,
        total: Int,
        read: (OpenedRecognizer<OrtSession>) -> Int,
    ) {
        val name = script.name.lowercase(Locale.ROOT)
        val start = System.nanoTime()
        try {
            val opened = recognizer.get() ?: return
            val openMs = (System.nanoTime() - start) / 1_000_000L
            val kept = read(opened)
            runCatching {
                Log.i(TAG, "$name: reread $candidates of $total lines, kept $kept, " +
                    "${(System.nanoTime() - start) / 1_000_000L} ms (opening $openMs ms)")
            }
        } catch (failure: Exception) {
            runCatching { Log.w(TAG, "$name recognizer failed: ${failure.javaClass.simpleName}") }
        }
    }

    private fun awaitRecognizer(isCancelled: () -> Boolean): OpenedRecognizer<OrtSession>? {
        while (true) {
            if (isCancelled()) return null
            try {
                return recBundleFuture.get(25, TimeUnit.MILLISECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
                // Keep checking cancellation while cold recognizer initialization finishes.
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
    }

    /**
     * [region] cut to its ink. The detector's box grows with a superscript or a tall neighbour, and the script
     * recognizers, Arabic above all, misread letters that fill much less of the height than they were trained on.
     */
    private fun trimToInk(region: TextRegion, worker: Worker, scaleX: Double, scaleY: Double): TextRegion {
        val height = 48
        val contentWidth = ceil(height * region.aspectRatio(scaleX, scaleY)).toInt().coerceIn(16, REC_MAX_WIDTH)
        val floatCount = 3 * contentWidth * height
        val planar = worker.scratch.planarArray(floatCount)
        try {
            fillRecognizerInput(worker.image, region, scaleX, scaleY, contentWidth, contentWidth, height, planar)
            val rows = WordBoundsRefiner.inkRows(planar, contentWidth, contentWidth, height, worker.refineScratch) ?: return region
            return region.trim(rows.start, rows.endInclusive)
        } finally {
            planar.fill(0f, 0, floatCount)
        }
    }

    /** Reads one line, or a part of it. [reader] is null for Tiny. Tiny reports the line's script if [probeScript]. */
    private fun recognizeLine(
        recognizer: OpenedRecognizer<OrtSession>,
        worker: Worker,
        line: TextRegion,
        scaleX: Double,
        scaleY: Double,
        reader: ScriptReader? = null,
        probeScript: Boolean = false,
    ): LineReading {
        val image = worker.image
        val region = if (reader == null) line else trimToInk(line, worker, scaleX, scaleY)
        val height = 48
        val aspectRatio = region.aspectRatio(scaleX, scaleY)
        val natural = ceil(height * aspectRatio).toInt().coerceIn(16, REC_MAX_WIDTH)
        // PP-OCRv6_tiny_rec has exact horizontal stride 8 (3x stride-2 downsamples), as do the other recognizers.
        val width = (((natural + 7) / 8) * 8).coerceAtLeast(16)
        val mirrored = reader?.mirrored == true
        // A flipped line fills its last step, so its steps line up with the unflipped pixels.
        val contentWidth = if (mirrored) width else natural
        val floatCount = 3 * width * height
        val planar = worker.scratch.planarArray(floatCount)
        return infer(
            session = recognizer.session,
            scratch = worker.scratch,
            width = width,
            height = height,
            fill = { input, _ ->
                fillRecognizerInput(image, region, scaleX, scaleY, contentWidth, width, height, planar)
                input.position(0)
                if (mirrored) putMirrored(planar, width, floatCount, input) else input.put(planar, 0, floatCount)
                true
            },
        ) { shape, output, tokenOutput, scriptOutput ->
            val steps = shape[1].toInt()
            require(shape.contentEquals(longArrayOf(1, steps.toLong())) && output.type == OnnxJavaType.FLOAT)
            val ids = tokenOutput ?: error("Recognizer token output is missing")
            val tokenIds = ids.longBuffer ?: error("Recognizer token output has no INT64 buffer")
            val maxProbabilities = output.floatBuffer ?: error("Recognizer confidence output has no FLOAT buffer")
            require(ids.type == OnnxJavaType.INT64 && tokenIds.capacity() == steps)
            require(maxProbabilities.capacity() == steps)
            val decoder = recognizer.decoder
            val script = if (probeScript) {
                val scores = scriptOutput?.floatBuffer ?: error("Recognizer script output is missing")
                require(scores.capacity() == steps * LineScript.SCRIPTS)
                // Steps past the line's end hold padding.
                val contentSteps = minOf(steps, (contentWidth + 7) / 8)
                val probabilities = FloatArray(contentSteps * LineScript.SCRIPTS)
                scores.duplicate().get(probabilities)
                try {
                    LineScript.of(probabilities, contentSteps) { decoder.glyphs(tokenIds, maxProbabilities, contentSteps) }
                        .inFractionsOf(contentWidth / 8.0)
                } finally {
                    probabilities.fill(0f)
                }
            } else {
                null
            }
            val decodedWords = if (reader == ScriptReader.ARABIC) {
                val stops = FullStops.find(planar, width, contentWidth, height)
                FullStops.insert(decoder.glyphs(tokenIds, maxProbabilities, steps), stops).toWords()
            } else {
                decoder.decodeTokensWithConfidence(tokenIds, maxProbabilities, steps).asAppears(mirrored, steps)
            }
            val words = filterRecognizedWords(
                decodedWords, width.toDouble() / (contentWidth * steps) * aspectRatio,
            )
            if (words.isEmpty()) return@infer LineReading(emptyList(), script)
            // `planar` already holds the rectified float tensor written during fill().
            val refinedSpans = WordBoundsRefiner.refine(planar, width, contentWidth, height, steps, words, worker.refineScratch)
            LineReading(
                words.mapIndexed { index, word ->
                    val span = refinedSpans[index]
                    val box = region.bounds(
                        start = span.hStart,
                        end = span.hEnd,
                        scaleX = scaleX,
                        scaleY = scaleY,
                        width = image.width,
                        height = image.height,
                        vStart = span.vStart,
                        vEnd = span.vEnd,
                    )
                    RightToLeftLine.VisualWord(word.text, box)
                },
                script,
            )
        } ?: LineReading(emptyList(), null)
    }

    /** Copies the planes of [planar] with every row reversed. */
    private fun putMirrored(planar: FloatArray, width: Int, floatCount: Int, input: FloatBuffer) {
        val row = FloatArray(width)
        try {
            for (start in 0 until floatCount step width) {
                for (x in 0 until width) row[x] = planar[start + width - 1 - x]
                input.put(row)
            }
        } finally {
            row.fill(0f)
        }
    }

    private fun fillRecognizerInput(
        image: CropImage,
        region: TextRegion,
        scaleX: Double,
        scaleY: Double,
        contentWidth: Int,
        width: Int,
        height: Int,
        out: FloatArray,
    ) {
        if (abs(region.dy) < 1e-6) {
            fillHorizontalRecognizerInput(image, region, scaleX, scaleY, contentWidth, width, height, out)
        } else {
            fillAngledRecognizerInput(image, region, scaleX, scaleY, contentWidth, width, height, out)
        }
    }

    private fun fillHorizontalRecognizerInput(
        image: CropImage,
        region: TextRegion,
        scaleX: Double,
        scaleY: Double,
        contentWidth: Int,
        width: Int,
        height: Int,
        out: FloatArray,
    ) {
        val plane = width * height
        val plane2 = 2 * plane
        val x0Table = IntArray(contentWidth)
        val x1Table = IntArray(contentWidth)
        val wxTable = FloatArray(contentWidth)
        var minSrcX = image.width - 1
        var maxSrcX = 0
        val maxX = image.width - 1
        val maxY = image.height - 1
        for (x in 0 until contentWidth) {
            var sx = region.x((x + 0.5) / contentWidth, 0.5) * scaleX - 0.5
            if (sx < 0.0) sx = 0.0 else if (sx > maxX) sx = maxX.toDouble()
            val x0 = sx.toInt()
            val x1 = if (x0 < maxX) x0 + 1 else maxX
            x0Table[x] = x0
            x1Table[x] = x1
            wxTable[x] = (sx - x0).toFloat()
            if (x0 < minSrcX) minSrcX = x0
            if (x1 > maxSrcX) maxSrcX = x1
        }
        for (x in 0 until contentWidth) {
            x0Table[x] -= minSrcX
            x1Table[x] -= minSrcX
        }
        val spanWidth = maxSrcX - minSrcX + 1
        val rowA = IntArray(spanWidth)
        val rowB = IntArray(spanWidth)
        var rowAIndex = -1
        var rowBIndex = -1
        try {
            var y = 0
            while (y < height) {
                var sy = region.y(0.5, (y + 0.5) / height) * scaleY - 0.5
                if (sy < 0.0) sy = 0.0 else if (sy > maxY) sy = maxY.toDouble()
                val y0 = sy.toInt()
                val y1 = if (y0 < maxY) y0 + 1 else maxY
                val wy = (sy - y0).toFloat()
                val topRow = when {
                    y0 == rowAIndex -> rowA
                    y0 == rowBIndex -> rowB
                    rowAIndex != y1 -> { image.copySpan(y0, minSrcX, spanWidth, rowA); rowAIndex = y0; rowA }
                    else -> { image.copySpan(y0, minSrcX, spanWidth, rowB); rowBIndex = y0; rowB }
                }
                val bottomRow = when {
                    y1 == rowAIndex -> rowA
                    y1 == rowBIndex -> rowB
                    rowAIndex != y0 -> { image.copySpan(y1, minSrcX, spanWidth, rowA); rowAIndex = y1; rowA }
                    else -> { image.copySpan(y1, minSrcX, spanWidth, rowB); rowBIndex = y1; rowB }
                }
                val off = y * width
                if (image.isRgba) {
                    interpRecRowRgba(topRow, bottomRow, x0Table, x1Table, wxTable, contentWidth, width, wy, out, off, plane + off, plane2 + off)
                } else {
                    interpRecRowArgb(topRow, bottomRow, x0Table, x1Table, wxTable, contentWidth, width, wy, out, off, plane + off, plane2 + off)
                }
                y++
            }
        } finally {
            rowA.fill(0)
            rowB.fill(0)
            x0Table.fill(0)
            x1Table.fill(0)
            wxTable.fill(0f)
        }
    }

    private fun fillAngledRecognizerInput(
        image: CropImage,
        region: TextRegion,
        scaleX: Double,
        scaleY: Double,
        contentWidth: Int,
        width: Int,
        height: Int,
        out: FloatArray,
    ) {
        val plane = width * height
        val plane2 = 2 * plane
        var y = 0
        while (y < height) {
            val vertical = (y + 0.5) / height
            val off = y * width
            var x = 0
            while (x < contentWidth) {
                val horizontal = (x + 0.5) / contentWidth
                image.sampleRgbToPlanar(
                    out, off + x, plane + off + x, plane2 + off + x,
                    region.x(horizontal, vertical) * scaleX,
                    region.y(horizontal, vertical) * scaleY,
                )
                x++
            }
            while (x < width) {
                out[off + x] = 0f
                out[plane + off + x] = 0f
                out[plane2 + off + x] = 0f
                x++
            }
            y++
        }
    }

    private fun <T> infer(
        session: OrtSession,
        scratch: DirectFloatScratch,
        width: Int,
        height: Int,
        fill: (FloatBuffer, DirectFloatScratch) -> Boolean,
        read: (LongArray, InferenceOutput, InferenceOutput?, InferenceOutput?) -> T,
    ): T? {
        val floatCount = 3 * width * height
        val input = scratch.floatBuffer(floatCount)
        try {
            if (!fill(input, scratch)) return null
            input.clear()
            input.limit(floatCount)
            val shape = longArrayOf(1, 3, height.toLong(), width.toLong())
            OnnxTensor.createTensor(environment, input, shape).use { tensor ->
                session.run(mapOf(session.inputNames.single() to tensor)).use { result ->
                    val output = result[0] as OnnxTensor
                    fun extra(index: Int) = if (result.size() > index) inferenceOutput(result[index] as OnnxTensor) else null
                    inferenceOutput(output).use { outputData ->
                        extra(1).use { tokens ->
                            extra(2).use { scripts ->
                                return read(output.info.shape, outputData, tokens, scripts)
                            }
                        }
                    }
                }
            }
        } finally {
            // The previous inference already scrubbed unused retained capacity. Only these
            // row prefixes can have been populated by this inference, including on failure.
            scratch.scrub(floatCount, usedRowWidth = width)
        }
    }

    private fun inferenceOutput(tensor: OnnxTensor) = InferenceOutput(
        type = tensor.info.type,
        floatBuffer = if (tensor.info.type == OnnxJavaType.FLOAT) tensor.floatBuffer else null,
        longBuffer = if (tensor.info.type == OnnxJavaType.INT64) tensor.longBuffer else null,
    )

    override fun close() {
        closeEngineResources(
            initClosed = initClosed,
            recInitThread = recInitThread,
            recExecutor = recExecutor,
            recBundleFuture = recBundleFuture,
            detector = detector,
            scrubScratches = {
                readers.values.forEach { it.close() }
                detRegionScratch.scrub()
                detScratch.scrub()
                recScratches.forEach { it.scrub() }
                recRefineScratches.forEach { it.scrub() }
            },
        )
    }

    internal data class OpenedRecognizer<S : AutoCloseable>(
        val session: S,
        val decoder: CtcBeamDecoder,
    )

    /** A recognizer opened when a scan needs it, kept while each scan does, and closed with the engine. */
    internal class LazyRecognizer<S : AutoCloseable>(private val open: () -> OpenedRecognizer<S>) : Closeable {
        private var opened: OpenedRecognizer<S>? = null
        private var used = false
        private var closed = false

        @Synchronized
        fun get(): OpenedRecognizer<S>? {
            if (closed) return null
            used = true
            return opened ?: open().also { opened = it }
        }

        /** Ends a scan: closes the recognizer if the scan didn't use it. */
        @Synchronized
        fun releaseUnlessUsed() {
            if (!used) release()
            used = false
        }

        @Synchronized
        override fun close() {
            closed = true
            release()
        }

        private fun release() {
            opened?.let { runCatching { it.session.close() } }
            opened = null
        }
    }

    internal data class OpenedResources<S : AutoCloseable>(
        val detector: S,
        val recBundleFuture: CompletableFuture<OpenedRecognizer<S>>,
        val recInitThread: Thread,
        val initClosed: AtomicBoolean,
        val recExecutor: ExecutorService,
    )

    internal data class DetectorDims(
        val detWidth: Int,
        val detHeight: Int,
        val scaleX: Double,
        val scaleY: Double,
    )

    internal sealed class ModelSource : Closeable {
        abstract fun createSession(environment: OrtEnvironment, options: OrtSession.SessionOptions): OrtSession

        class Mapped(internal val buffer: ByteBuffer) : ModelSource() {
            override fun createSession(environment: OrtEnvironment, options: OrtSession.SessionOptions): OrtSession =
                environment.createSession(buffer.duplicate().also { it.rewind() }, options)

            override fun close() = Unit
        }

        class Bytes(internal val data: ByteArray) : ModelSource() {
            override fun createSession(environment: OrtEnvironment, options: OrtSession.SessionOptions): OrtSession =
                environment.createSession(data, options)

            override fun close() {
                data.fill(0)
            }
        }
    }

    companion object {
        private const val TAG = "SnipOcrEngine"
        private const val DET_MAX_SIDE = 736.0
        private const val REC_MAX_WIDTH = 1280
        private val DET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val DET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        private val DET_SCALE = FloatArray(3) { c -> 1f / (255f * DET_STD[c]) }
        private val DET_BIAS = FloatArray(3) { c -> -DET_MEAN[c] / DET_STD[c] }
        private const val REC_SCALE = 1f / (255f * 0.5f)
        private const val REC_BIAS = -1f
        private val ZERO_FLOATS = FloatArray(4096)
        private val ZERO_LONGS = LongArray(1024)

        internal fun detectorDimensions(width: Int, height: Int): DetectorDims {
            val scale = minOf(1.0, DET_MAX_SIDE / maxOf(width, height))
            val detWidth = ((width * scale / 32).roundToInt()).coerceAtLeast(1) * 32
            val detHeight = ((height * scale / 32).roundToInt()).coerceAtLeast(1) * 32
            return DetectorDims(
                detWidth = detWidth,
                detHeight = detHeight,
                scaleX = width.toDouble() / detWidth,
                scaleY = height.toDouble() / detHeight,
            )
        }

        internal fun executeAndAwaitAll(
            executor: ExecutorService,
            taskCount: Int,
            onAbort: () -> Unit = {},
            task: (index: Int) -> Unit,
        ) {
            val done = CountDownLatch(taskCount)
            val failure = AtomicReference<Throwable?>(null)
            var submitted = 0
            var submitFailure: Throwable? = null
            var interrupted: InterruptedException? = null
            try {
                for (index in 0 until taskCount) {
                    executor.execute {
                        try {
                            task(index)
                        } catch (t: Throwable) {
                            failure.compareAndSet(null, t)
                            onAbort()
                        } finally {
                            done.countDown()
                        }
                    }
                    submitted++
                }
            } catch (t: Throwable) {
                submitFailure = t
                onAbort()
            } finally {
                repeat(taskCount - submitted) { done.countDown() }
                while (true) {
                    try {
                        done.await()
                        break
                    } catch (e: InterruptedException) {
                        if (interrupted == null) interrupted = e
                        onAbort()
                    }
                }
                if (interrupted != null) {
                    Thread.currentThread().interrupt()
                }
            }
            if (submitFailure != null) {
                interrupted?.let { submitFailure.addSuppressed(it) }
                throw submitFailure
            }
            if (interrupted != null) throw interrupted
            failure.get()?.let { throw it }
        }

        internal fun joinUninterruptibly(thread: Thread) {
            var interrupted = false
            try {
                while (true) {
                    try {
                        thread.join()
                        return
                    } catch (_: InterruptedException) {
                        interrupted = true
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt()
            }
        }

        internal fun shutdownAndAwaitUninterruptibly(executor: ExecutorService) {
            executor.shutdownNow()
            var interrupted = false
            try {
                while (!executor.isTerminated) {
                    try {
                        executor.awaitTermination(1, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        interrupted = true
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt()
            }
        }

        internal fun fillDetectorInput(
            argb: IntBuffer,
            width: Int,
            height: Int,
            stride: Int,
            detWidth: Int,
            detHeight: Int,
            scaleX: Double,
            scaleY: Double,
            input: FloatBuffer,
            scratch: DirectFloatScratch,
            isRgba: Boolean,
            executor: ExecutorService?,
            maxThreads: Int,
            isCancelled: () -> Boolean = { false },
        ): Boolean {
            if (width == detWidth && height == detHeight) {
                if (isCancelled()) return false
                AlignedDetectorInput.fill(argb, width, height, stride, input, scratch, DET_SCALE, DET_BIAS, isRgba = isRgba)
                return !isCancelled()
            }
            val plane = detWidth * detHeight
            val floatCount = 3 * plane
            val out = scratch.planarArray(floatCount)
            val x0Table = IntArray(detWidth)
            val x1Table = IntArray(detWidth)
            val wxTable = FloatArray(detWidth)
            val maxX = width - 1
            try {
                for (x in 0 until detWidth) {
                    var sx = (x + 0.5) * scaleX - 0.5
                    if (sx < 0.0) sx = 0.0 else if (sx > maxX) sx = maxX.toDouble()
                    val x0 = sx.toInt()
                    x0Table[x] = x0
                    x1Table[x] = if (x0 < maxX) x0 + 1 else maxX
                    wxTable[x] = (sx - x0).toFloat()
                }
                if (executor != null && maxThreads > 1 && detHeight >= 64) {
                    val cancelled = AtomicBoolean(false)
                    executeAndAwaitAll(
                        executor = executor,
                        taskCount = maxThreads,
                        onAbort = { cancelled.set(true) },
                    ) { t ->
                        val yStart = (t * detHeight) / maxThreads
                        val yEnd = ((t + 1) * detHeight) / maxThreads
                        val ok = fillDetectorSlice(
                            argbView = argb.duplicate(),
                            width = width,
                            height = height,
                            stride = stride,
                            detWidth = detWidth,
                            detHeight = detHeight,
                            scaleY = scaleY,
                            x0Table = x0Table,
                            x1Table = x1Table,
                            wxTable = wxTable,
                            out = out,
                            yStart = yStart,
                            yEnd = yEnd,
                            isRgba = isRgba,
                            isCancelled = { isCancelled() || cancelled.get() },
                        )
                        if (!ok) cancelled.set(true)
                    }
                    if (cancelled.get() || isCancelled()) return false
                } else {
                    val ok = fillDetectorSlice(
                        argbView = argb.duplicate(),
                        width = width,
                        height = height,
                        stride = stride,
                        detWidth = detWidth,
                        detHeight = detHeight,
                        scaleY = scaleY,
                        x0Table = x0Table,
                        x1Table = x1Table,
                        wxTable = wxTable,
                        out = out,
                        yStart = 0,
                        yEnd = detHeight,
                        isRgba = isRgba,
                        isCancelled = isCancelled,
                    )
                    if (!ok || isCancelled()) return false
                }
                input.position(0)
                input.put(out, 0, floatCount)
                return true
            } finally {
                x0Table.fill(0)
                x1Table.fill(0)
                wxTable.fill(0f)
            }
        }

        private fun fillDetectorSlice(
            argbView: IntBuffer,
            width: Int,
            height: Int,
            stride: Int,
            detWidth: Int,
            detHeight: Int,
            scaleY: Double,
            x0Table: IntArray,
            x1Table: IntArray,
            wxTable: FloatArray,
            out: FloatArray,
            yStart: Int,
            yEnd: Int,
            isRgba: Boolean,
            isCancelled: () -> Boolean,
        ): Boolean {
            val plane = detWidth * detHeight
            val plane2 = 2 * plane
            val rowA = IntArray(width)
            val rowB = IntArray(width)
            var rowAIndex = -1
            var rowBIndex = -1
            val maxY = height - 1
            val s0 = DET_SCALE[0]
            val s1 = DET_SCALE[1]
            val s2 = DET_SCALE[2]
            val b0 = DET_BIAS[0]
            val b1 = DET_BIAS[1]
            val b2 = DET_BIAS[2]
            try {
                var y = yStart
                while (y < yEnd) {
                    if (isCancelled()) return false
                    var sy = (y + 0.5) * scaleY - 0.5
                    if (sy < 0.0) sy = 0.0 else if (sy > maxY) sy = maxY.toDouble()
                    val y0 = sy.toInt()
                    val y1 = if (y0 < maxY) y0 + 1 else maxY
                    val wy = (sy - y0).toFloat()
                    val topRow = when {
                        y0 == rowAIndex -> rowA
                        y0 == rowBIndex -> rowB
                        rowAIndex != y1 -> { argbView.position(y0 * stride); argbView.get(rowA, 0, width); rowAIndex = y0; rowA }
                        else -> { argbView.position(y0 * stride); argbView.get(rowB, 0, width); rowBIndex = y0; rowB }
                    }
                    val bottomRow = when {
                        y1 == rowAIndex -> rowA
                        y1 == rowBIndex -> rowB
                        rowAIndex != y0 -> { argbView.position(y1 * stride); argbView.get(rowA, 0, width); rowAIndex = y1; rowA }
                        else -> { argbView.position(y1 * stride); argbView.get(rowB, 0, width); rowBIndex = y1; rowB }
                    }
                    val off = y * detWidth
                    if (isRgba) {
                        interpDetRowRgba(topRow, bottomRow, x0Table, x1Table, wxTable, detWidth, wy, out, off, plane + off, plane2 + off, s0, s1, s2, b0, b1, b2)
                    } else {
                        interpDetRowArgb(topRow, bottomRow, x0Table, x1Table, wxTable, detWidth, wy, out, off, plane + off, plane2 + off, s0, s1, s2, b0, b1, b2)
                    }
                    y++
                }
                return true
            } finally {
                rowA.fill(0)
                rowB.fill(0)
            }
        }

        private fun interpDetRowArgb(
            topRow: IntArray,
            botRow: IntArray,
            x0T: IntArray,
            x1T: IntArray,
            wxT: FloatArray,
            detW: Int,
            wy: Float,
            out: FloatArray,
            offB: Int,
            offG: Int,
            offR: Int,
            s0: Float,
            s1: Float,
            s2: Float,
            b0: Float,
            b1: Float,
            b2: Float,
        ) {
            var x = 0
            while (x < detW) {
                val x0 = x0T[x]
                val x1 = x1T[x]
                val wx = wxT[x]
                val tl = topRow[x0]
                val tr = topRow[x1]
                val bl = botRow[x0]
                val br = botRow[x1]

                val tlb = tl and 0xff
                val blb = bl and 0xff
                val tb = tlb + ((tr and 0xff) - tlb) * wx
                val bb = blb + ((br and 0xff) - blb) * wx
                out[offB + x] = (tb + (bb - tb) * wy) * s0 + b0

                val tlg = (tl ushr 8) and 0xff
                val blg = (bl ushr 8) and 0xff
                val tg = tlg + (((tr ushr 8) and 0xff) - tlg) * wx
                val bg = blg + (((br ushr 8) and 0xff) - blg) * wx
                out[offG + x] = (tg + (bg - tg) * wy) * s1 + b1

                val tlr = (tl ushr 16) and 0xff
                val blr = (bl ushr 16) and 0xff
                val tred = tlr + (((tr ushr 16) and 0xff) - tlr) * wx
                val bred = blr + (((br ushr 16) and 0xff) - blr) * wx
                out[offR + x] = (tred + (bred - tred) * wy) * s2 + b2
                x++
            }
        }

        private fun interpDetRowRgba(
            topRow: IntArray,
            botRow: IntArray,
            x0T: IntArray,
            x1T: IntArray,
            wxT: FloatArray,
            detW: Int,
            wy: Float,
            out: FloatArray,
            offB: Int,
            offG: Int,
            offR: Int,
            s0: Float,
            s1: Float,
            s2: Float,
            b0: Float,
            b1: Float,
            b2: Float,
        ) {
            var x = 0
            while (x < detW) {
                val x0 = x0T[x]
                val x1 = x1T[x]
                val wx = wxT[x]
                val tl = topRow[x0]
                val tr = topRow[x1]
                val bl = botRow[x0]
                val br = botRow[x1]

                val tlb = (tl ushr 16) and 0xff
                val blb = (bl ushr 16) and 0xff
                val tb = tlb + (((tr ushr 16) and 0xff) - tlb) * wx
                val bb = blb + (((br ushr 16) and 0xff) - blb) * wx
                out[offB + x] = (tb + (bb - tb) * wy) * s0 + b0

                val tlg = (tl ushr 8) and 0xff
                val blg = (bl ushr 8) and 0xff
                val tg = tlg + (((tr ushr 8) and 0xff) - tlg) * wx
                val bg = blg + (((br ushr 8) and 0xff) - blg) * wx
                out[offG + x] = (tg + (bg - tg) * wy) * s1 + b1

                val tlr = tl and 0xff
                val blr = bl and 0xff
                val tred = tlr + ((tr and 0xff) - tlr) * wx
                val bred = blr + ((br and 0xff) - blr) * wx
                out[offR + x] = (tred + (bred - tred) * wy) * s2 + b2
                x++
            }
        }

        private fun interpRecRowArgb(
            topRow: IntArray,
            botRow: IntArray,
            lx0T: IntArray,
            lx1T: IntArray,
            wxT: FloatArray,
            contentWidth: Int,
            width: Int,
            wy: Float,
            out: FloatArray,
            offB: Int,
            offG: Int,
            offR: Int,
        ) {
            var x = 0
            while (x < contentWidth) {
                val lx0 = lx0T[x]
                val lx1 = lx1T[x]
                val wx = wxT[x]
                val tl = topRow[lx0]
                val tr = topRow[lx1]
                val bl = botRow[lx0]
                val br = botRow[lx1]

                val tlb = tl and 0xff
                val blb = bl and 0xff
                val tb = tlb + ((tr and 0xff) - tlb) * wx
                val bb = blb + ((br and 0xff) - blb) * wx
                out[offB + x] = (tb + (bb - tb) * wy) * REC_SCALE + REC_BIAS

                val tlg = (tl ushr 8) and 0xff
                val blg = (bl ushr 8) and 0xff
                val tg = tlg + (((tr ushr 8) and 0xff) - tlg) * wx
                val bg = blg + (((br ushr 8) and 0xff) - blg) * wx
                out[offG + x] = (tg + (bg - tg) * wy) * REC_SCALE + REC_BIAS

                val tlr = (tl ushr 16) and 0xff
                val blr = (bl ushr 16) and 0xff
                val tred = tlr + (((tr ushr 16) and 0xff) - tlr) * wx
                val bred = blr + (((br ushr 16) and 0xff) - blr) * wx
                out[offR + x] = (tred + (bred - tred) * wy) * REC_SCALE + REC_BIAS
                x++
            }
            while (x < width) {
                out[offB + x] = 0f
                out[offG + x] = 0f
                out[offR + x] = 0f
                x++
            }
        }

        private fun interpRecRowRgba(
            topRow: IntArray,
            botRow: IntArray,
            lx0T: IntArray,
            lx1T: IntArray,
            wxT: FloatArray,
            contentWidth: Int,
            width: Int,
            wy: Float,
            out: FloatArray,
            offB: Int,
            offG: Int,
            offR: Int,
        ) {
            var x = 0
            while (x < contentWidth) {
                val lx0 = lx0T[x]
                val lx1 = lx1T[x]
                val wx = wxT[x]
                val tl = topRow[lx0]
                val tr = topRow[lx1]
                val bl = botRow[lx0]
                val br = botRow[lx1]

                val tlb = (tl ushr 16) and 0xff
                val blb = (bl ushr 16) and 0xff
                val tb = tlb + (((tr ushr 16) and 0xff) - tlb) * wx
                val bb = blb + (((br ushr 16) and 0xff) - blb) * wx
                out[offB + x] = (tb + (bb - tb) * wy) * REC_SCALE + REC_BIAS

                val tlg = (tl ushr 8) and 0xff
                val blg = (bl ushr 8) and 0xff
                val tg = tlg + (((tr ushr 8) and 0xff) - tlg) * wx
                val bg = blg + (((br ushr 8) and 0xff) - blg) * wx
                out[offG + x] = (tg + (bg - tg) * wy) * REC_SCALE + REC_BIAS

                val tlr = tl and 0xff
                val blr = bl and 0xff
                val tred = tlr + ((tr and 0xff) - tlr) * wx
                val bred = blr + ((br and 0xff) - blr) * wx
                out[offR + x] = (tred + (bred - tred) * wy) * REC_SCALE + REC_BIAS
                x++
            }
            while (x < width) {
                out[offB + x] = 0f
                out[offG + x] = 0f
                out[offR + x] = 0f
                x++
            }
        }

        internal fun zeroFloatBuffer(buffer: FloatBuffer, count: Int = buffer.capacity()) {
            val target = minOf(count, buffer.capacity())
            buffer.clear()
            var offset = 0
            while (offset < target) {
                val step = minOf(ZERO_FLOATS.size, target - offset)
                buffer.put(ZERO_FLOATS, 0, step)
                offset += step
            }
            buffer.clear()
        }

        internal fun zeroLongBuffer(buffer: java.nio.LongBuffer, count: Int = buffer.capacity()) {
            val target = minOf(count, buffer.capacity())
            buffer.clear()
            var offset = 0
            while (offset < target) {
                val step = minOf(ZERO_LONGS.size, target - offset)
                buffer.put(ZERO_LONGS, 0, step)
                offset += step
            }
            buffer.clear()
        }

        fun open(
            detector: AssetFileDescriptor,
            recognizer: AssetFileDescriptor,
            dictionary: AssetFileDescriptor,
            /** Reads a script's recognizer and its keys, called only when a screen first needs them. */
            loadReader: ((ScriptReader) -> Pair<ModelSource, ByteArray>)? = null,
        ): PaddleOcrEngine {
            val environment = OrtEnvironment.getEnvironment()
            environment.setTelemetry(false)
            val cpuCount = Runtime.getRuntime().availableProcessors()
            val detIntraThreads = cpuCount.coerceIn(1, 2)
            val recWorkers = cpuCount.coerceIn(2, 6)
            return openEngineResources(
                loadDetSource = { readModelSource(detector) },
                loadRecSource = { readModelSource(recognizer) },
                // Copy the 27 KB dictionary bytes synchronously before the caller closes the FD,
                // then parse UTF-8 lines asynchronously inside recInitThread off the detector path.
                loadDictBytes = { readModelBytes(dictionary) },
                createRecExecutor = {
                    Executors.newFixedThreadPool(recWorkers) { runnable ->
                        Thread({
                            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
                            runnable.run()
                        }, "snip-ocr-rec").apply { isDaemon = true }
                    }
                },
                openDetectorSession = { detSource ->
                    openSession(
                        environment = environment,
                        source = detSource,
                        intraThreads = detIntraThreads,
                        preferXnnpack = true,
                    )
                },
                openRecognizerSession = { recSource ->
                    openSession(
                        environment = environment,
                        source = recSource,
                        intraThreads = 1,
                        preferXnnpack = false,
                    ).first
                },
                onDetOpened = { detXnnpack ->
                    runCatching {
                        Log.i(TAG, "opened detThreads=$detIntraThreads recWorkers=$recWorkers xnnpack=det:$detXnnpack/rec:false")
                    }
                },
                buildEngine = { resources ->
                    PaddleOcrEngine(
                        environment = environment,
                        detector = resources.detector,
                        recBundleFuture = resources.recBundleFuture,
                        recInitThread = resources.recInitThread,
                        initClosed = resources.initClosed,
                        recWorkerCount = recWorkers,
                        detScratch = DirectFloatScratch(),
                        detRegionScratch = TextDetectorScratch(),
                        recScratches = Array(recWorkers) { DirectFloatScratch() },
                        recRefineScratches = Array(recWorkers) { WordBoundsScratch() },
                        recExecutor = resources.recExecutor,
                        readers = if (loadReader == null) emptyMap() else ScriptReader.entries.associateWith { script ->
                            LazyRecognizer {
                                val (source, keys) = loadReader(script)
                                try {
                                    val alphabet = keys.inputStream().bufferedReader(Charsets.UTF_8).use { it.readLines() }
                                    require(alphabet.isNotEmpty())
                                    val session = openSession(environment, source, intraThreads = 1, preferXnnpack = false).first
                                    OpenedRecognizer(session, CtcBeamDecoder(alphabet + " "))
                                } finally {
                                    source.close()
                                    keys.fill(0)
                                }
                            }
                        },
                    )
                },
            )
        }

        internal fun <S : AutoCloseable, R> openEngineResources(
            loadDetSource: () -> ModelSource,
            loadRecSource: () -> ModelSource,
            loadDictBytes: () -> ByteArray,
            createRecExecutor: () -> ExecutorService,
            openDetectorSession: (ModelSource) -> Pair<S, Boolean>,
            openRecognizerSession: (ModelSource) -> S,
            onDetOpened: (detXnnpack: Boolean) -> Unit = {},
            buildEngine: (OpenedResources<S>) -> R,
        ): R {
            var detSource: ModelSource? = null
            var recSource: ModelSource? = null
            var dictBytes: ByteArray? = null
            var recExecutor: ExecutorService? = null
            var detSession: S? = null
            val initClosed = AtomicBoolean(false)
            val recBundleFuture = CompletableFuture<OpenedRecognizer<S>>()
            var recInitThread: Thread? = null
            var recInitStarted = false
            try {
                detSource = loadDetSource()
                recSource = loadRecSource()
                dictBytes = loadDictBytes()
                recExecutor = createRecExecutor()
                val (openedDet, detXnnpack) = try {
                    openDetectorSession(detSource)
                } finally {
                    detSource.close()
                }
                detSession = openedDet

                val recSourceOwned = recSource
                val dictBytesOwned = dictBytes
                val thread = Thread({
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
                    var openedRec: S? = null
                    try {
                        if (initClosed.get()) {
                            recBundleFuture.cancel(false)
                            return@Thread
                        }
                        val alphabet = dictBytesOwned.inputStream().bufferedReader(Charsets.UTF_8).use { it.readLines() }
                        require(alphabet.isNotEmpty())
                        if (initClosed.get()) {
                            recBundleFuture.cancel(false)
                            return@Thread
                        }
                        val session = openRecognizerSession(recSourceOwned)
                        openedRec = session
                        if (initClosed.get()) {
                            runCatching { session.close() }
                            recBundleFuture.cancel(false)
                        } else {
                            onDetOpened(detXnnpack)
                            recBundleFuture.complete(OpenedRecognizer(session, CtcBeamDecoder(alphabet + " ")))
                        }
                    } catch (failure: Throwable) {
                        openedRec?.let { runCatching { it.close() } }
                        recBundleFuture.completeExceptionally(failure)
                    } finally {
                        try {
                            recSourceOwned.close()
                        } finally {
                            dictBytesOwned.fill(0)
                        }
                    }
                }, "snip-ocr-rec-init").apply {
                    isDaemon = true
                }
                recInitThread = thread
                thread.start()
                recInitStarted = true

                return buildEngine(
                    OpenedResources(
                        detector = openedDet,
                        recBundleFuture = recBundleFuture,
                        recInitThread = thread,
                        initClosed = initClosed,
                        recExecutor = recExecutor,
                    ),
                )
            } catch (failure: Throwable) {
                initClosed.set(true)
                if (recInitStarted) {
                    recInitThread?.let(::joinUninterruptibly)
                }
                if (recBundleFuture.isDone && !recBundleFuture.isCancelled && !recBundleFuture.isCompletedExceptionally) {
                    runCatching { recBundleFuture.getNow(null)?.session?.close() }
                }
                detSource?.let { runCatching { it.close() } }
                recSource?.let { runCatching { it.close() } }
                dictBytes?.fill(0)
                recExecutor?.let { runCatching { shutdownAndAwaitUninterruptibly(it) } }
                detSession?.let { runCatching { it.close() } }
                throw failure
            }
        }

        internal fun <S : AutoCloseable> closeEngineResources(
            initClosed: AtomicBoolean,
            recInitThread: Thread,
            recExecutor: ExecutorService,
            recBundleFuture: CompletableFuture<OpenedRecognizer<S>>,
            detector: S,
            scrubScratches: () -> Unit,
        ) {
            initClosed.set(true)
            joinUninterruptibly(recInitThread)
            shutdownAndAwaitUninterruptibly(recExecutor)
            scrubScratches()
            var firstFailure: Throwable? = null
            if (recBundleFuture.isDone && !recBundleFuture.isCancelled && !recBundleFuture.isCompletedExceptionally) {
                try {
                    recBundleFuture.getNow(null)?.session?.close()
                } catch (t: Throwable) {
                    firstFailure = t
                }
            }
            try {
                detector.close()
            } catch (t: Throwable) {
                if (firstFailure == null) firstFailure = t
            }
            firstFailure?.let { throw it }
        }

        private fun openSession(
            environment: OrtEnvironment,
            source: ModelSource,
            intraThreads: Int,
            preferXnnpack: Boolean,
        ): Pair<OrtSession, Boolean> {
            if (preferXnnpack) {
                val xnnpackAttempt = createSessionOptions(intraThreads, useXnnpack = true)
                if (xnnpackAttempt.second) {
                    try {
                        return xnnpackAttempt.first.use { options ->
                            source.createSession(environment, options) to true
                        }
                    } catch (_: Exception) {
                        // Fall back cleanly to default CPU EP if XNNPACK rejects any graph node.
                    }
                } else {
                    xnnpackAttempt.first.close()
                }
            }
            return createSessionOptions(intraThreads, useXnnpack = false).first.use { options ->
                source.createSession(environment, options) to false
            }
        }

        private fun createSessionOptions(
            intraThreads: Int,
            useXnnpack: Boolean,
        ): Pair<OrtSession.SessionOptions, Boolean> {
            val options = OrtSession.SessionOptions()
            try {
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.EXTENDED_OPT)
                options.setCPUArenaAllocator(true)
                options.setInterOpNumThreads(1)
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
                options.addConfigEntry("session.use_env_allocators", "1")
                options.addConfigEntry("optimization.enable_gelu_approximation", "1")
                options.addConfigEntry("mlas.enable_gemm_fastmath_arm64_bfloat16", "1")
                val xnnpackActive = if (useXnnpack) {
                    try {
                        options.addXnnpack(mapOf("intra_op_num_threads" to intraThreads.toString()))
                        true
                    } catch (_: Throwable) {
                        false
                    }
                } else {
                    false
                }
                // Per ORT XnnpackExecutionProvider guidance, keep ORT's own intra-op pool at 1
                // when XNNPACK's internal pthreadpool is active to avoid dual-pool contention.
                options.setIntraOpNumThreads(if (xnnpackActive) 1 else intraThreads)
                return options to xnnpackActive
            } catch (failure: Throwable) {
                options.close()
                throw failure
            }
        }

        internal fun readModelSource(
            afd: AssetFileDescriptor,
            mapChannel: (FileChannel, Long, Long) -> ByteBuffer = { channel, offset, size ->
                channel.map(FileChannel.MapMode.READ_ONLY, offset, size)
            },
        ): ModelSource {
            val length = afd.length
            require(length in 1..32L * 1024 * 1024)
            return afd.createInputStream().use { stream ->
                val mapped = try {
                    mapChannel(stream.channel, afd.startOffset, length)
                } catch (_: Exception) {
                    null
                }
                if (mapped != null) {
                    ModelSource.Mapped(mapped)
                } else {
                    val bytes = stream.readNBytes(length.toInt())
                    try {
                        require(bytes.size.toLong() == length)
                        ModelSource.Bytes(bytes)
                    } catch (failure: Throwable) {
                        bytes.fill(0)
                        throw failure
                    }
                }
            }
        }

        internal fun readModelBytes(afd: AssetFileDescriptor): ByteArray {
            val length = afd.length
            require(length in 1..32L * 1024 * 1024)
            return afd.createInputStream().use { stream ->
                val bytes = stream.readNBytes(length.toInt())
                try {
                    require(bytes.size.toLong() == length)
                    bytes
                } catch (failure: Throwable) {
                    bytes.fill(0)
                    throw failure
                }
            }
        }
    }
}

internal data class InferenceOutput(
    val type: OnnxJavaType,
    val floatBuffer: FloatBuffer?,
    val longBuffer: java.nio.LongBuffer?,
) : AutoCloseable {
    override fun close() {
        floatBuffer?.let { PaddleOcrEngine.zeroFloatBuffer(it) }
        longBuffer?.let { PaddleOcrEngine.zeroLongBuffer(it) }
    }
}

internal class DirectFloatScratch {
    private var floatBuffer: FloatBuffer? = null
    private var planar: FloatArray = FloatArray(0)
    private var rowBlue: FloatArray = FloatArray(0)
    private var rowGreen: FloatArray = FloatArray(0)
    private var rowRed: FloatArray = FloatArray(0)

    fun floatBuffer(floatCount: Int): FloatBuffer {
        val current = floatBuffer
        if (current != null && current.capacity() >= floatCount) {
            current.clear()
            current.limit(floatCount)
            return current
        }
        zeroFloatBuffer(current)
        val allocated = ByteBuffer.allocateDirect(floatCount * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        floatBuffer = allocated
        return allocated
    }

    fun planarArray(floatCount: Int): FloatArray {
        if (planar.size < floatCount) {
            planar.fill(0f)
            planar = FloatArray(floatCount)
        }
        return planar
    }

    fun rowBlue(width: Int): FloatArray {
        if (rowBlue.size < width) {
            rowBlue.fill(0f)
            rowBlue = FloatArray(width)
        }
        return rowBlue
    }

    fun rowGreen(width: Int): FloatArray {
        if (rowGreen.size < width) {
            rowGreen.fill(0f)
            rowGreen = FloatArray(width)
        }
        return rowGreen
    }

    fun rowRed(width: Int): FloatArray {
        if (rowRed.size < width) {
            rowRed.fill(0f)
            rowRed = FloatArray(width)
        }
        return rowRed
    }

    fun scrub(usedFloats: Int? = null, usedRowWidth: Int? = null) {
        scrubRow(rowBlue, usedRowWidth)
        scrubRow(rowGreen, usedRowWidth)
        scrubRow(rowRed, usedRowWidth)
        scrubRow(planar, usedFloats)
        zeroFloatBuffer(floatBuffer, usedFloats)
    }

    private fun scrubRow(row: FloatArray, usedRowWidth: Int?) {
        if (row.isNotEmpty()) {
            val limit = minOf(usedRowWidth ?: row.size, row.size)
            row.fill(0f, 0, limit)
        }
    }

    private fun zeroFloatBuffer(buffer: FloatBuffer?, usedFloats: Int? = null) {
        buffer ?: return
        PaddleOcrEngine.zeroFloatBuffer(buffer, usedFloats ?: buffer.capacity())
    }
}

private class CropImage(
    private val argb: IntBuffer,
    val width: Int,
    val height: Int,
    private val stride: Int,
    val isRgba: Boolean,
) {
    fun copySpan(y: Int, xStart: Int, count: Int, dest: IntArray) {
        argb.position(y * stride + xStart)
        argb.get(dest, 0, count)
    }

    fun sampleRgbToPlanar(
        out: FloatArray,
        blueIndex: Int,
        greenIndex: Int,
        redIndex: Int,
        x: Double,
        y: Double,
    ) {
        val sx = (x - 0.5).coerceIn(0.0, width - 1.0)
        val sy = (y - 0.5).coerceIn(0.0, height - 1.0)
        val x0 = floor(sx).toInt()
        val y0 = floor(sy).toInt()
        val x1 = minOf(width - 1, x0 + 1)
        val y1 = minOf(height - 1, y0 + 1)
        val wx = (sx - x0).toFloat()
        val wy = (sy - y0).toFloat()
        val topLeft = argb[y0 * stride + x0]
        val topRight = argb[y0 * stride + x1]
        val bottomLeft = argb[y1 * stride + x0]
        val bottomRight = argb[y1 * stride + x1]
        val scale = 1f / (255f * 0.5f)

        val blueShift = if (isRgba) 16 else 0
        val redShift = if (isRgba) 0 else 16

        val tlb = (topLeft ushr blueShift) and 0xff
        val blb = (bottomLeft ushr blueShift) and 0xff
        val tb = tlb + (((topRight ushr blueShift) and 0xff) - tlb) * wx
        val bb = blb + (((bottomRight ushr blueShift) and 0xff) - blb) * wx
        out[blueIndex] = (tb + (bb - tb) * wy) * scale - 1f

        val tlg = (topLeft ushr 8) and 0xff
        val blg = (bottomLeft ushr 8) and 0xff
        val tg = tlg + (((topRight ushr 8) and 0xff) - tlg) * wx
        val bg = blg + (((bottomRight ushr 8) and 0xff) - blg) * wx
        out[greenIndex] = (tg + (bg - tg) * wy) * scale - 1f

        val tlr = (topLeft ushr redShift) and 0xff
        val blr = (bottomLeft ushr redShift) and 0xff
        val tred = tlr + (((topRight ushr redShift) and 0xff) - tlr) * wx
        val bred = blr + (((bottomRight ushr redShift) and 0xff) - blr) * wx
        out[redIndex] = (tred + (bred - tred) * wy) * scale - 1f
    }
}
