package com.snipsearch.textsuite

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.PowerManager
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrTiming
import com.snipsearch.extraction.ocr.OcrCoordinator
import com.snipsearch.extraction.ocr.OcrScanSnapshot
import com.snipsearch.extraction.ocr.SessionOcrRunner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/**
 * In-memory Android Instrumentation runner executing real PP-OCRv6 Tiny ONNX inference over
 * synthetic RAM-rendered fixtures and streaming integrity-checked results via [sendStatus].
 */
class TextSuiteInstrumentation : Instrumentation() {
    private lateinit var invocationId: String
    private lateinit var phase: String
    private lateinit var fixtureIds: List<String>
    private var coldProbeOnly: Boolean = false
    private var warmups: Int = 2
    private var warmTrials: Int = 5
    private var emitPreviews: Boolean = false
    private var runGeometryOracle: Boolean = false
    private var runLifecycleCheck: Boolean = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        invocationId = arguments?.getString("invocation_id")?.trim().orEmpty().ifEmpty { "warm-main" }
        phase = arguments?.getString("phase")?.trim().orEmpty().ifEmpty { "warm" }
        val rawFixtures = arguments?.getString("fixtures")?.trim().orEmpty()
        fixtureIds = if (rawFixtures.isEmpty()) {
            FixtureCatalog.allIds()
        } else {
            rawFixtures.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }
        coldProbeOnly = arguments?.getString("cold_probe_only")?.equals("true", ignoreCase = true) == true
        warmups = arguments?.getString("warmups")?.toIntOrNull()?.coerceIn(0, 20) ?: 2
        warmTrials = arguments?.getString("warm_trials")?.toIntOrNull()?.coerceIn(0, 50) ?: 5
        emitPreviews = arguments?.getString("emit_previews")?.equals("true", ignoreCase = true) == true
        runGeometryOracle = arguments?.getString("run_geometry_oracle")?.equals("true", ignoreCase = true) == true
        runLifecycleCheck = arguments?.getString("run_lifecycle_check")?.equals("true", ignoreCase = true) == true
        start()
    }

    override fun onStart() {
        super.onStart()
        val recorder = TextSuiteProtocol.StreamRecorder(invocationId)
        fun emit(evt: ProtocolEvent) {
            sendStatus(0, evt.toBundle())
        }

        var passed = true
        try {
            emit(
                recorder.singleEvent(
                    TextSuiteProtocol.TYPE_BEGIN,
                    "begin",
                    TextSuiteJson.obj {
                        put("invocationId", invocationId)
                        put("phase", phase)
                    },
                ),
            )
            emit(
                recorder.singleEvent(
                    TextSuiteProtocol.TYPE_META,
                    "meta",
                    TextSuiteReportCodec.encodeMeta(
                        invocationId = invocationId,
                        phase = phase,
                        deviceModel = Build.MODEL.orEmpty(),
                        androidApi = Build.VERSION.SDK_INT,
                        abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
                        detSha256 = assetSha256(targetContext, "ocr/PP-OCRv6_tiny_det_infer.onnx"),
                        recSha256 = assetSha256(targetContext, "ocr/PP-OCRv6_tiny_rec_infer.onnx"),
                        keysSha256 = assetSha256(targetContext, "ocr/ppocrv6_tiny_keys.txt"),
                        requestedFixtures = fixtureIds,
                    ),
                ),
            )

            if (runGeometryOracle) {
                val oracle = GeometryOracleVerifier.runSelfCheck()
                if (!oracle.passed) passed = false
                emit(
                    recorder.singleEvent(
                        TextSuiteProtocol.TYPE_GEOMETRY_ORACLE,
                        "geometry_oracle",
                        TextSuiteReportCodec.encodeGeometryOracle(oracle),
                    ),
                )
            }

            if (phase == "cold") {
                val targetId = fixtureIds.first()
                runColdFixture(targetId, recorder, ::emit)
            } else {
                val warmOk = runWarmFixtures(recorder, ::emit)
                if (!warmOk) passed = false
                if (runLifecycleCheck) {
                    val lifecycleOk = runRealEngineLifecycleCheck(recorder, ::emit)
                    if (!lifecycleOk) passed = false
                }
            }

            val complete = recorder.completeEvent(passed = passed)
            sendStatus(0, complete.toBundle())
            finish(
                if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED,
                Bundle().apply {
                    putBoolean("passed", passed)
                    putString("invocationId", invocationId)
                    putString("phase", phase)
                },
            )
        } catch (t: Throwable) {
            val type = t.javaClass.simpleName.ifEmpty { "Throwable" }
            val errJson = TextSuiteJson.obj {
                put("errorType", type)
                put("message", t.message?.take(400) ?: "")
            }
            runCatching { emit(recorder.singleEvent(TextSuiteProtocol.TYPE_ERROR, "error", errJson)) }
            runCatching { sendStatus(0, recorder.completeEvent(passed = false).toBundle()) }
            finish(
                Activity.RESULT_CANCELED,
                Bundle().apply {
                    putBoolean("passed", false)
                    putString("errorType", type)
                },
            )
        }
    }

    private fun runColdFixture(
        fixtureId: String,
        recorder: TextSuiteProtocol.StreamRecorder,
        emit: (ProtocolEvent) -> Unit,
    ) {
        val rendered = FixtureCatalog.render(fixtureId)
        val coordinator = OcrCoordinator(targetContext)
        val runner = SessionOcrRunner(coordinator)
        try {
            val (trial, lines) = runTimedScan(runner, rendered.bitmap, trialIndex = 0, phase = "cold")
            val score = TextSuiteScorer.scoreFixture(rendered.spec, lines, rendered.bitmap)
            val payload = TextSuiteReportCodec.encodeFixturePayload(
                spec = rendered.spec,
                inputBitmapSha256 = rendered.inputBitmapSha256,
                phase = "cold",
                isColdProbeOnly = coldProbeOnly,
                warmupCount = 0,
                score = score,
                trials = listOf(trial),
            )
            recorder.chunkedJsonEvents(
                TextSuiteProtocol.TYPE_FIXTURE_CHUNK,
                TextSuiteProtocol.TYPE_FIXTURE_END,
                fixtureId,
                payload,
                fixtureCompletedId = fixtureId,
            ).forEach(emit)
        } finally {
            runner.onSessionDestroy()
            coordinator.destroy()
            rendered.close()
        }
    }

    private fun runWarmFixtures(
        recorder: TextSuiteProtocol.StreamRecorder,
        emit: (ProtocolEvent) -> Unit,
    ): Boolean {
        val coordinator = OcrCoordinator(targetContext, idleReleaseDelayMs = 120_000L)
        val runner = SessionOcrRunner(coordinator)
        var allOk = true
        try {
            if (warmups > 0) {
                val warmupId = fixtureIds.firstOrNull { !FixtureCatalog.entry(it).isNegativeControl }
                    ?: FixtureCatalog.allIds().first()
                val warmupRendered = FixtureCatalog.render(warmupId)
                try {
                    repeat(warmups) { idx ->
                        runTimedScan(runner, warmupRendered.bitmap, trialIndex = -1 - idx, phase = "warmup")
                    }
                } finally {
                    warmupRendered.close()
                }
            }

            for (fixtureId in fixtureIds) {
                val rendered = FixtureCatalog.render(fixtureId)
                try {
                    val trialCount = if (phase == "accuracy" && warmTrials == 0) 1 else warmTrials.coerceAtLeast(1)
                    val trials = ArrayList<TrialTimingRecord>(trialCount)
                    var canonicalLines: List<OcrLine> = emptyList()
                    for (t in 0 until trialCount) {
                        val (record, lines) = runTimedScan(runner, rendered.bitmap, trialIndex = t, phase = if (phase == "accuracy") "accuracy" else "warm")
                        if (t == 0) canonicalLines = lines
                        if (warmTrials > 0) trials += record
                    }
                    val score = TextSuiteScorer.scoreFixture(rendered.spec, canonicalLines, rendered.bitmap)
                    val payload = TextSuiteReportCodec.encodeFixturePayload(
                        spec = rendered.spec,
                        inputBitmapSha256 = rendered.inputBitmapSha256,
                        phase = if (warmTrials > 0) "warm" else "accuracy",
                        isColdProbeOnly = false,
                        warmupCount = warmups,
                        score = score,
                        trials = trials,
                    )
                    recorder.chunkedJsonEvents(
                        TextSuiteProtocol.TYPE_FIXTURE_CHUNK,
                        TextSuiteProtocol.TYPE_FIXTURE_END,
                        fixtureId,
                        payload,
                        fixtureCompletedId = fixtureId,
                    ).forEach(emit)

                    if (emitPreviews) {
                        val pngBytes = ByteArrayOutputStream().use { baos ->
                            rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
                            baos.toByteArray()
                        }
                        recorder.chunkedBytesEvents(
                            TextSuiteProtocol.TYPE_PREVIEW_CHUNK,
                            TextSuiteProtocol.TYPE_PREVIEW_END,
                            "$fixtureId.png",
                            pngBytes,
                        ).forEach(emit)
                        val overlayJson = TextSuiteReportCodec.encodeOverlayBoxes(rendered.spec, canonicalLines)
                        recorder.chunkedJsonEvents(
                            TextSuiteProtocol.TYPE_PREVIEW_CHUNK,
                            TextSuiteProtocol.TYPE_PREVIEW_END,
                            "$fixtureId.overlay.json",
                            overlayJson,
                        ).forEach(emit)
                    }
                } catch (t: Throwable) {
                    allOk = false
                    throw t
                } finally {
                    rendered.close()
                }
            }
            return allOk
        } finally {
            runner.onSessionDestroy()
            coordinator.destroy()
        }
    }

    private fun runRealEngineLifecycleCheck(
        recorder: TextSuiteProtocol.StreamRecorder,
        emit: (ProtocolEvent) -> Unit,
    ): Boolean = runBlocking {
        val sampleId = fixtureIds.firstOrNull { !FixtureCatalog.entry(it).isNegativeControl }
            ?: FixtureCatalog.allIds().first()
        val rendered = FixtureCatalog.render(sampleId)
        val coordinator = OcrCoordinator(targetContext, idleReleaseDelayMs = 100L)
        val runner = SessionOcrRunner(coordinator)
        var recycleOk = true
        var cancelCycleOk = true
        var hardwareOk = true
        var evictionOk = true
        try {
            val expected = runTimedScan(runner, rendered.bitmap, 0, "lifecycle").second
            repeat(3) {
                val copy = rendered.bitmap.copy(Bitmap.Config.ARGB_8888, true)!!
                val id = runner.nextScanId()
                try {
                    runner.startScan(id, copy)
                } finally {
                    copy.eraseColor(Color.TRANSPARENT)
                    copy.recycle()
                }
                if (!copy.isRecycled) recycleOk = false
                withTimeout(SCAN_TIMEOUT_MS) {
                    runner.state.first { it.scanId == id && it.detectedRegionCount != null }
                }
                runner.onSessionHide()
                if (runner.state.value != OcrScanSnapshot.IDLE) cancelCycleOk = false
                delay(20)
                if (runner.state.value != OcrScanSnapshot.IDLE) cancelCycleOk = false
                val reopened = runTimedScan(runner, rendered.bitmap, 0, "lifecycle").second
                if (reopened != expected) cancelCycleOk = false
            }
            val hardware = rendered.bitmap.copy(Bitmap.Config.HARDWARE, false)!!
            try {
                val hwLines = runTimedScan(runner, hardware, 0, "lifecycle").second
                if (hwLines != expected) hardwareOk = false
            } finally {
                hardware.recycle()
            }
            runner.onSessionHide()
            delay(500)
            evictionOk = !coordinator.warmUp(cancelIdleRelease = false).reused
            val allPassed = recycleOk && cancelCycleOk && hardwareOk && evictionOk
            val payload = TextSuiteJson.obj {
                put("passed", allPassed)
                put("recycleOk", recycleOk)
                put("cancelCycleOk", cancelCycleOk)
                put("hardwareOk", hardwareOk)
                put("evictionOk", evictionOk)
            }
            emit(recorder.singleEvent(TextSuiteProtocol.TYPE_LIFECYCLE, "lifecycle", payload))
            allPassed
        } finally {
            runner.onSessionDestroy()
            coordinator.destroy()
            rendered.close()
        }
    }

    private fun runTimedScan(
        runner: SessionOcrRunner,
        bitmap: Bitmap,
        trialIndex: Int,
        phase: String,
    ): Pair<TrialTimingRecord, List<OcrLine>> = runBlocking {
        val logs = CopyOnWriteArrayList<String>()
        val timing = OcrTiming.start(invocationType = 1, logger = { logs += it })
        val pm = targetContext.getSystemService(PowerManager::class.java)
        val thermalBefore = pm?.currentThermalStatus ?: -1
        val interactiveBefore = pm?.isInteractive
        val heapBefore = Debug.getNativeHeapAllocatedSize()

        val scanId = runner.nextScanId()
        val startNanos = System.nanoTime()
        runner.startScan(scanId, bitmap, timing)
        val snapshot = withTimeout(SCAN_TIMEOUT_MS) {
            runner.state.first {
                it.scanId == scanId &&
                    (it.status == OcrScanSnapshot.Status.COMPLETE || it.status == OcrScanSnapshot.Status.FAILED)
            }
        }
        val wallTotalMs = (System.nanoTime() - startNanos) / 1_000_000.0
        val heapAfter = Debug.getNativeHeapAllocatedSize()
        val thermalAfter = pm?.currentThermalStatus ?: -1
        val interactiveAfter = pm?.isInteractive
        check(snapshot.status == OcrScanSnapshot.Status.COMPLETE) { "OcrScanFailed" }

        val copyMs = parseLongMetric(logs, "event=ocr_pixels_copied", "copyMs")
        val initMs = parseLongMetric(logs, "event=ocr_engine_ready", "initMs")
        val detMs = parseLongMetric(logs, "event=ocr_detect_done", "detMs")
        val postDetectRemainderMs = if (copyMs != null && initMs != null && detMs != null) {
            maxOf(0.0, wallTotalMs - copyMs - initMs - detMs)
        } else {
            null
        }
        val wordCount = snapshot.lines.sumOf { it.words.size }

        val record = TrialTimingRecord(
            trialIndex = trialIndex,
            phase = phase,
            wallTotalMs = wallTotalMs,
            copyMs = copyMs,
            engineReadyInitMs = initMs,
            detectAndRegionMs = detMs,
            postDetectRemainderMs = postDetectRemainderMs,
            detectedRegionCount = snapshot.detectedRegionCount ?: 0,
            outputLineCount = snapshot.lines.size,
            outputWordCount = wordCount,
            reusedEngine = snapshot.reusedEngine,
            outputDigestSha256 = TextSuiteScorer.canonicalOutputDigest(snapshot.lines),
            thermalBefore = thermalBefore,
            thermalAfter = thermalAfter,
            interactiveBefore = interactiveBefore,
            interactiveAfter = interactiveAfter,
            nativeHeapDeltaBytes = heapAfter - heapBefore,
        )
        record to snapshot.lines
    }

    private fun parseLongMetric(logs: List<String>, eventToken: String, field: String): Long? {
        val line = logs.firstOrNull { eventToken in it } ?: return null
        val match = Regex("""\b$field=(\d+)ms""").find(line) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    private fun assetSha256(context: Context, assetPath: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        context.assets.open(assetPath).use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        buf.fill(0)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val SCAN_TIMEOUT_MS = 60_000L
    }
}
