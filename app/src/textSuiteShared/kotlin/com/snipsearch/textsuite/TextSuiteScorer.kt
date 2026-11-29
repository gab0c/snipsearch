package com.snipsearch.textsuite

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityAndQrDetector
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrTextCorrection
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.ui.overlay.CropViewport
import com.snipsearch.ui.overlay.GestureIntent
import com.snipsearch.ui.overlay.classifyGestureIntent
import com.snipsearch.ui.overlay.cropOcrLines
import com.snipsearch.ui.overlay.mapBetween
import com.snipsearch.ui.overlay.resolveOverlayTextOptions
import com.snipsearch.ui.overlay.selectableWordCanvasRects
import com.snipsearch.ui.overlay.selectedText
import java.security.MessageDigest
import java.text.Normalizer
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal data class PredictedWordFlat(
    val globalIndex: Int,
    val lineIndex: Int,
    val wordIndexInLine: Int,
    val text: String,
    val bounds: PixelRegion,
)

internal data class MatchingCounts(
    val tp: Int,
    val fp: Int,
    val fn: Int,
    val gtWords: Int,
    val predWords: Int,
    val precision: Double,
    val recall: Double?,
    val f1: Double?,
    val matchedPairs: List<Pair<Int, Int>>,
)

internal data class GestureEvaluationResult(
    val id: String,
    val kind: GestureCaseKind,
    val expectation: GestureExpectation,
    val passed: Boolean,
    val expectedText: String?,
    val actualSelectedText: String?,
    val actualIsImageCrop: Boolean,
    val leakedTerms: List<String>,
)

internal data class AssistCaseEvaluationResult(
    val id: String,
    val passed: Boolean,
    val boundsUnchanged: Boolean,
    val actualTexts: List<String>,
)

internal data class CropCheckEvaluationResult(
    val id: String,
    val passed: Boolean,
    val actualWords: List<String>,
)

internal data class QrCheckEvaluationResult(
    val id: String,
    val passed: Boolean,
    val actualKind: String?,
    val actualValue: String?,
)

internal data class FixtureScoreReport(
    val fixtureId: String,
    val isNegativeControl: Boolean,
    val isCritical: Boolean,
    val gtWords: Int,
    val gtLines: Int,
    val predWords: Int,
    val predLines: Int,
    val outputDigestSha256: String,
    val localizationCount: Int,
    val localizationRecall: Double?,
    val meanInkIoU: Double?,
    val medianInkIoU: Double?,
    val medianTargetIoU: Double?,
    val inkIou50Rate: Double?,
    val medianCenterOffsetPx: Double?,
    val maxCenterOffsetPx: Double?,
    val targetBoxHitRate: Double?,
    val exactWordMatch: MatchingCounts,
    val normalizedWordMatch: MatchingCounts,
    val exactCer: Double?,
    val exactCharAccuracy: Double?,
    val exactEditOps: Int,
    val normalizedCer: Double?,
    val normalizedCharAccuracy: Double?,
    val normalizedEditOps: Int,
    val refCodePoints: Int,
    val recognizedLines: Int,
    val recognizedLineRecall: Double?,
    val concordantOrderPairs: Int,
    val totalOrderPairs: Int,
    val readingOrderConcordance: Double?,
    val outOfBoundsWordCount: Int,
    val nonTextZoneFalsePositives: Int,
    val falsePositiveWordCount: Int,
    val falsePositiveCharCount: Int,
    val negativeControlPassed: Boolean?,
    val crossColumnMergeCount: Int,
    val assistCorrectedWordF1: Double?,
    val assistCorrectedCer: Double?,
    val assistCorrectionCasesPassed: Int,
    val assistCorrectionCasesTotal: Int,
    val entityPrecision: Double?,
    val entityRecall: Double?,
    val entityF1: Double?,
    val forbiddenEntityViolations: Int,
    val qrChecksPassed: Int,
    val qrChecksTotal: Int,
    val gatedGesturesPassed: Int,
    val gatedGesturesTotal: Int,
    val gestureResults: List<GestureEvaluationResult>,
    val assistCaseResults: List<AssistCaseEvaluationResult>,
    val cropCheckResults: List<CropCheckEvaluationResult>,
    val qrCheckResults: List<QrCheckEvaluationResult>,
)

internal object TextSuiteScorer {
    fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

    fun normalizeText(text: String): String {
        val folded = buildString(text.length) {
            for (ch in nfc(text).lowercase(java.util.Locale.US)) {
                when (ch) {
                    '\u2018', '\u2019', '\u201A', '\u201B' -> append('\'')
                    '\u201C', '\u201D', '\u201E', '\u201F' -> append('"')
                    '\u2013', '\u2014', '\u2212' -> append('-')
                    else -> append(ch)
                }
            }
        }
        return folded.replace(WHITESPACE_REGEX, " ").trim()
    }

    fun iou(a: PixelRegion, b: PixelRegion): Double {
        val inter = a.intersection(b) ?: return 0.0
        val interArea = inter.width.toLong() * inter.height
        val unionArea = a.width.toLong() * a.height + b.width.toLong() * b.height - interArea
        return if (unionArea <= 0L) 0.0 else interArea.toDouble() / unionArea
    }

    fun isSpatiallyEligible(pred: PixelRegion, gtInk: PixelRegion): Boolean {
        if (iou(pred, gtInk) >= 0.10) return true
        val pad = maxOf(8, (0.25 * gtInk.height).roundToInt())
        val cx = (pred.left + pred.right) * 0.5
        val cy = (pred.top + pred.bottom) * 0.5
        val insideExpanded = cx >= (gtInk.left - pad) && cx <= (gtInk.right + pad) &&
            cy >= (gtInk.top - pad) && cy <= (gtInk.bottom + pad)
        if (!insideExpanded) return false
        val gx = (gtInk.left + gtInk.right) * 0.5
        val gy = (gtInk.top + gtInk.bottom) * 0.5
        return hypot(cx - gx, cy - gy) <= maxOf(gtInk.width, gtInk.height).toDouble()
    }

    /**
     * Exact 64-bit lexicographic Hungarian assignment maximizing:
     *   1. Matched cardinality (primary, strictly dominant weight `W_COUNT`)
     *   2. Total quantized IoU in `[0..1_000_000]` (secondary, zero proximity bias)
     *   3. Deterministic canonical matrix ordering (tertiary)
     * Unmatched rows/columns are permitted at weight `0L`; forbidden pairs cannot be chosen.
     */
    fun solveLexicographicAssignment(
        gtWords: List<GroundTruthWord>,
        predWords: List<PredictedWordFlat>,
        lexicalFilter: ((GroundTruthWord, PredictedWordFlat) -> Boolean)?,
    ): List<Pair<Int, Int>> {
        val gCount = gtWords.size
        val pCount = predWords.size
        if (gCount == 0 || pCount == 0) return emptyList()

        val n = maxOf(gCount, pCount)
        val wCount = (n.toLong() + 1L) * 2_000_000L
        val maxWeight = wCount + 1_000_000L
        val forbidden = (gCount.toLong() + 2L) * maxWeight
        val cols = pCount + gCount

        // Classic 1-indexed rectangular Jonker-Volgenant / Hungarian min-cost assignment (rows <= cols).
        val u = LongArray(gCount + 1)
        val v = LongArray(cols + 1)
        val p = IntArray(cols + 1)
        val way = IntArray(cols + 1)
        val costRow = LongArray(cols + 1)

        fun edgeCost(gIdx0: Int, col1: Int): Long {
            if (col1 > pCount) {
                return if (col1 - pCount - 1 == gIdx0) maxWeight else forbidden
            }
            val pIdx0 = col1 - 1
            val gt = gtWords[gIdx0]
            val pred = predWords[pIdx0]
            if (!isSpatiallyEligible(pred.bounds, gt.inkBounds)) return forbidden
            if (lexicalFilter != null && !lexicalFilter(gt, pred)) return forbidden
            val iouQ = (iou(pred.bounds, gt.inkBounds) * 1_000_000.0).roundToLong().coerceIn(0L, 1_000_000L)
            return maxWeight - (wCount + iouQ)
        }

        for (i in 1..gCount) {
            p[0] = i
            var j0 = 0
            val minv = LongArray(cols + 1) { Long.MAX_VALUE }
            val used = BooleanArray(cols + 1)
            for (c in 1..cols) {
                costRow[c] = edgeCost(i - 1, c)
            }
            do {
                used[j0] = true
                val i0 = p[j0]
                var delta = Long.MAX_VALUE
                var j1 = 0
                val i0Zero = i0 - 1
                for (j in 1..cols) {
                    if (!used[j]) {
                        val c = if (i0 == i) costRow[j] else edgeCost(i0Zero, j)
                        val cur = c - u[i0] - v[j]
                        if (cur < minv[j]) {
                            minv[j] = cur
                            way[j] = j0
                        }
                        if (minv[j] < delta) {
                            delta = minv[j]
                            j1 = j
                        }
                    }
                }
                for (j in 0..cols) {
                    if (used[j]) {
                        u[p[j]] += delta
                        v[j] -= delta
                    } else {
                        minv[j] -= delta
                    }
                }
                j0 = j1
            } while (p[j0] != 0)
            do {
                val j1 = way[j0]
                p[j0] = p[j1]
                j0 = j1
            } while (j0 != 0)
        }

        val result = mutableListOf<Pair<Int, Int>>()
        for (j in 1..pCount) {
            if (p[j] > 0) {
                result += (p[j] - 1) to (j - 1)
            }
        }
        return result.sortedBy { it.first }
    }

    fun editDistanceCodePoints(a: IntArray, b: IntArray): Int {
        if (a.isEmpty()) return b.size
        if (b.isEmpty()) return a.size
        var prev = IntArray(b.size + 1) { it }
        var curr = IntArray(b.size + 1)
        for (i in a.indices) {
            curr[0] = i + 1
            val ai = a[i]
            for (j in b.indices) {
                val sub = prev[j] + if (ai == b[j]) 0 else 1
                val ins = curr[j] + 1
                val del = prev[j + 1] + 1
                curr[j + 1] = minOf(sub, ins, del)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.size]
    }

    fun flattenPredictedWords(lines: List<OcrLine>): List<PredictedWordFlat> = buildList {
        var globalIdx = 0
        lines.forEachIndexed { lineIdx, line ->
            line.words.forEachIndexed { wordIdx, word ->
                val token = if (!word.characters.isEmpty() && word.characters.first >= 0 && word.characters.last < line.text.length) {
                    line.text.substring(word.characters)
                } else {
                    ""
                }
                add(
                    PredictedWordFlat(
                        globalIndex = globalIdx++,
                        lineIndex = lineIdx,
                        wordIndexInLine = wordIdx,
                        text = token,
                        bounds = word.bounds,
                    ),
                )
            }
        }
    }

    fun canonicalOutputDigest(lines: List<OcrLine>): String {
        val canonical = buildString {
            lines.forEach { line ->
                append(line.text).append('\n')
                line.words.forEach { w ->
                    append(w.characters.first).append(':').append(w.characters.last)
                        .append('@').append(w.bounds.left).append(',').append(w.bounds.top)
                        .append(',').append(w.bounds.right).append(',').append(w.bounds.bottom)
                        .append(';')
                }
                append('\n')
            }
        }
        val bytes = canonical.toByteArray(Charsets.UTF_8)
        return try {
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        } finally {
            bytes.fill(0)
        }
    }

    fun scoreFixture(
        spec: TextFixtureSpec,
        rawOcrLines: List<OcrLine>,
        renderedBitmap: android.graphics.Bitmap? = null,
    ): FixtureScoreReport {
        val gtWords = spec.words
        val predWords = flattenPredictedWords(rawOcrLines)
        val isNeg = spec.isNegativeControl || gtWords.isEmpty()

        val locPairs = solveLexicographicAssignment(gtWords, predWords, lexicalFilter = null)
        val exactPairs = solveLexicographicAssignment(gtWords, predWords) { g, p ->
            nfc(g.text) == nfc(p.text)
        }
        val normPairs = solveLexicographicAssignment(gtWords, predWords) { g, p ->
            normalizeText(g.text) == normalizeText(p.text)
        }

        val exactMatch = buildMatchingCounts(gtWords.size, predWords.size, exactPairs, isNeg)
        val normMatch = buildMatchingCounts(gtWords.size, predWords.size, normPairs, isNeg)

        val locIoUs = locPairs.map { (gIdx, pIdx) -> iou(predWords[pIdx].bounds, gtWords[gIdx].inkBounds) }
        val locTargetIoUs = locPairs.map { (gIdx, pIdx) -> iou(predWords[pIdx].bounds, gtWords[gIdx].targetBounds) }
        val centerOffsets = locPairs.map { (gIdx, pIdx) ->
            val gt = gtWords[gIdx].inkBounds
            val pr = predWords[pIdx].bounds
            hypot(((pr.left + pr.right) - (gt.left + gt.right)) * 0.5, ((pr.top + pr.bottom) - (gt.top + gt.bottom)) * 0.5)
        }
        val targetHits = locPairs.count { (gIdx, pIdx) ->
            val pr = predWords[pIdx].bounds
            val cx = (pr.left + pr.right) / 2
            val cy = (pr.top + pr.bottom) / 2
            val tgt = gtWords[gIdx].targetBounds
            cx in tgt.left until tgt.right && cy in tgt.top until tgt.bottom
        }

        val cerStats = computeRegionOrderedCer(spec, gtWords, predWords)
        val recognizedLineCount = computeRecognizedLines(spec, gtWords, normPairs)
        val orderStats = computeReadingOrderConcordance(spec, gtWords, predWords, locPairs)

        val oobCount = predWords.count {
            val b = it.bounds
            b.left < 0 || b.top < 0 || b.right > spec.width || b.bottom > spec.height || b.width <= 0 || b.height <= 0
        }
        val nonTextFPs = predWords.count { pw ->
            spec.nonTextZones.any { zone ->
                val inter = pw.bounds.intersection(zone.bounds) ?: return@any false
                val area = pw.bounds.width.toLong() * pw.bounds.height
                area > 0L && inter.width.toLong() * inter.height * 2L >= area
            }
        }
        val crossColMerges = rawOcrLines.count { line ->
            if (line.words.isEmpty()) false else {
                val minL = line.words.minOf { it.bounds.left }
                val maxR = line.words.maxOf { it.bounds.right }
                val minT = line.words.minOf { it.bounds.top }
                val maxB = line.words.maxOf { it.bounds.bottom }
                spec.columnGutters.any { gutter ->
                    minL < gutter.leftColRightX && maxR > gutter.rightColLeftX &&
                        maxB > gutter.topY && minT < gutter.bottomY
                }
            }
        }

        // Assist-corrected score (separate from raw OCR score)
        val correctedLines = OcrTextCorrection.correct(rawOcrLines, spec.assistBlocks)
        val correctedPreds = flattenPredictedWords(correctedLines)
        val correctedNormPairs = solveLexicographicAssignment(gtWords, correctedPreds) { g, p ->
            normalizeText(g.text) == normalizeText(p.text)
        }
        val correctedMatch = buildMatchingCounts(gtWords.size, correctedPreds.size, correctedNormPairs, isNeg)
        val correctedCer = computeRegionOrderedCer(spec, gtWords, correctedPreds)

        val assistCaseResults = spec.assistCorrectionCases.map { ac ->
            val out = OcrTextCorrection.correct(ac.ocrLines, ac.assistBlocks)
            val boundsOk = !ac.verifyBoundsUnchanged || (
                out.size == ac.ocrLines.size && out.indices.all { i ->
                    out[i].words.map { it.bounds } == ac.ocrLines[i].words.map { it.bounds } &&
                        out[i].words.all { it.characters.first >= 0 && it.characters.last < out[i].text.length }
                }
            )
            val textsOk = out.map { it.text } == ac.expectedTexts
            AssistCaseEvaluationResult(ac.id, boundsOk && textsOk, boundsOk, out.map { it.text })
        }

        // Entity checks on raw OCR text
        val fullPredText = rawOcrLines.joinToString("\n") { it.text }
        val extractedEntities = EntityAndQrDetector.extract(fullPredText)
        val entityMetrics = scoreEntities(spec.expectedEntities, spec.forbiddenEntities, extractedEntities)

        // QR / Barcode checks (declared checks fail if bitmap is unavailable so required counts are preserved)
        val qrResults = if (spec.qrChecks.isEmpty()) {
            emptyList()
        } else if (renderedBitmap != null && !renderedBitmap.isRecycled) {
            spec.qrChecks.map { qc ->
                val reg = qc.region
                val pixels = IntArray(reg.width * reg.height)
                try {
                    renderedBitmap.getPixels(pixels, 0, reg.width, reg.left, reg.top, reg.width, reg.height)
                    val decoded = EntityAndQrDetector.decode(pixels, reg.width, reg.height)
                    val ok = decoded != null && decoded.kind == qc.expectedKind && decoded.value == qc.expectedValue
                    QrCheckEvaluationResult(qc.id, ok, decoded?.kind?.name, decoded?.value)
                } finally {
                    pixels.fill(0)
                }
            }
        } else {
            spec.qrChecks.map { qc ->
                QrCheckEvaluationResult(qc.id, passed = false, actualKind = null, actualValue = null)
            }
        }

        // Gesture evaluation using production resolveOverlayTextOptions + selectableWordCanvasRects
        val gestureResults = spec.gestureCases.map { gc ->
            evaluateGestureCase(spec, gc, rawOcrLines)
        }

        // Crop reuse checks
        val cropResults = spec.cropChecks.map { cc ->
            val cropped = cropOcrLines(rawOcrLines, cc.region)
            val actualWords = cropped.flatMap { line ->
                line.words.map { w -> line.text.substring(w.characters) }
            }
            val passed = if (cc.expectEmpty) {
                cropped.isEmpty() && actualWords.isEmpty()
            } else {
                actualWords == cc.expectedWords && cropped.flatMap { it.words }.all { w ->
                    w.bounds.left >= 0 && w.bounds.top >= 0 &&
                        w.bounds.right <= cc.region.width && w.bounds.bottom <= cc.region.height
                }
            }
            CropCheckEvaluationResult(cc.id, passed, actualWords)
        }

        val gatedGestures = gestureResults.filter { it.expectation == GestureExpectation.GATED_PASS }
        val fpChars = if (isNeg) predWords.sumOf { it.text.codePointCount(0, it.text.length) } else 0

        return FixtureScoreReport(
            fixtureId = spec.id,
            isNegativeControl = isNeg,
            isCritical = spec.isCritical,
            gtWords = gtWords.size,
            gtLines = spec.lines.size,
            predWords = predWords.size,
            predLines = rawOcrLines.size,
            outputDigestSha256 = canonicalOutputDigest(rawOcrLines),
            localizationCount = locPairs.size,
            localizationRecall = if (isNeg) null else locPairs.size.toDouble() / gtWords.size,
            meanInkIoU = when {
                isNeg -> null
                predWords.isEmpty() || locIoUs.isEmpty() -> 0.0
                else -> locIoUs.average()
            },
            medianInkIoU = when {
                isNeg -> null
                predWords.isEmpty() || locIoUs.isEmpty() -> 0.0
                else -> median(locIoUs)
            },
            medianTargetIoU = when {
                isNeg -> null
                predWords.isEmpty() || locTargetIoUs.isEmpty() -> 0.0
                else -> median(locTargetIoUs)
            },
            inkIou50Rate = when {
                isNeg -> null
                gtWords.isEmpty() -> null
                else -> locIoUs.count { it >= 0.50 }.toDouble() / gtWords.size
            },
            medianCenterOffsetPx = if (isNeg || centerOffsets.isEmpty()) null else median(centerOffsets),
            maxCenterOffsetPx = if (isNeg || centerOffsets.isEmpty()) null else centerOffsets.maxOrNull(),
            targetBoxHitRate = if (isNeg) null else targetHits.toDouble() / gtWords.size,
            exactWordMatch = exactMatch,
            normalizedWordMatch = normMatch,
            exactCer = if (isNeg) null else cerStats.exactCer,
            exactCharAccuracy = if (isNeg) null else (1.0 - cerStats.exactCer).coerceAtLeast(0.0),
            exactEditOps = cerStats.exactEdits,
            normalizedCer = if (isNeg) null else cerStats.normCer,
            normalizedCharAccuracy = if (isNeg) null else (1.0 - cerStats.normCer).coerceAtLeast(0.0),
            normalizedEditOps = cerStats.normEdits,
            refCodePoints = cerStats.refCodePoints,
            recognizedLines = recognizedLineCount,
            recognizedLineRecall = if (isNeg || spec.lines.isEmpty()) null else recognizedLineCount.toDouble() / spec.lines.size,
            concordantOrderPairs = orderStats.first,
            totalOrderPairs = orderStats.second,
            readingOrderConcordance = if (orderStats.second == 0) null else orderStats.first.toDouble() / orderStats.second,
            outOfBoundsWordCount = oobCount,
            nonTextZoneFalsePositives = nonTextFPs,
            falsePositiveWordCount = if (isNeg) predWords.size else exactMatch.fp,
            falsePositiveCharCount = fpChars,
            negativeControlPassed = if (isNeg) predWords.isEmpty() else null,
            crossColumnMergeCount = crossColMerges,
            assistCorrectedWordF1 = correctedMatch.f1,
            assistCorrectedCer = if (isNeg) null else correctedCer.normCer,
            assistCorrectionCasesPassed = assistCaseResults.count { it.passed },
            assistCorrectionCasesTotal = assistCaseResults.size,
            entityPrecision = entityMetrics.precision,
            entityRecall = entityMetrics.recall,
            entityF1 = entityMetrics.f1,
            forbiddenEntityViolations = entityMetrics.forbiddenViolations,
            qrChecksPassed = qrResults.count { it.passed },
            qrChecksTotal = qrResults.size,
            gatedGesturesPassed = gatedGestures.count { it.passed },
            gatedGesturesTotal = gatedGestures.size,
            gestureResults = gestureResults,
            assistCaseResults = assistCaseResults,
            cropCheckResults = cropResults,
            qrCheckResults = qrResults,
        )
    }

    private fun buildMatchingCounts(
        gtCount: Int,
        predCount: Int,
        pairs: List<Pair<Int, Int>>,
        isNeg: Boolean,
    ): MatchingCounts {
        val tp = pairs.size
        val fp = (predCount - tp).coerceAtLeast(0)
        val fn = (gtCount - tp).coerceAtLeast(0)
        val precision = when {
            predCount == 0 && gtCount == 0 -> 1.0
            predCount == 0 -> 0.0
            else -> tp.toDouble() / predCount
        }
        val recall = if (isNeg || gtCount == 0) null else tp.toDouble() / gtCount
        val f1 = if (recall == null) {
            null
        } else if (precision + recall == 0.0) {
            0.0
        } else {
            2.0 * precision * recall / (precision + recall)
        }
        return MatchingCounts(tp, fp, fn, gtCount, predCount, precision, recall, f1, pairs)
    }

    private data class CerStats(val exactEdits: Int, val normEdits: Int, val refCodePoints: Int, val exactCer: Double, val normCer: Double)

    private fun computeRegionOrderedCer(
        spec: TextFixtureSpec,
        gtWords: List<GroundTruthWord>,
        predWords: List<PredictedWordFlat>,
    ): CerStats {
        if (gtWords.isEmpty()) return CerStats(0, 0, 0, 0.0, 0.0)
        val gtByRegion = gtWords.groupBy { it.regionId }
        val regionBoxes = gtByRegion.mapValues { (_, words) ->
            words.map { it.inkBounds }.reduce { a, b ->
                PixelRegion(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))
            }
        }
        val predByRegion = mutableMapOf<String, MutableList<PredictedWordFlat>>()
        val unassigned = mutableListOf<PredictedWordFlat>()
        for (pw in predWords) {
            var bestRegion: String? = null
            var bestArea = 0L
            for ((rId, rBox) in regionBoxes) {
                val inter = pw.bounds.intersection(rBox) ?: continue
                val area = inter.width.toLong() * inter.height
                if (area > bestArea) {
                    bestArea = area
                    bestRegion = rId
                }
            }
            if (bestRegion != null) {
                predByRegion.getOrPut(bestRegion) { mutableListOf() }.add(pw)
            } else {
                unassigned += pw
            }
        }

        val allRegions = (spec.regionOrder + gtByRegion.keys).distinct()
        var exactEdits = 0
        var normEdits = 0
        var totalRefCp = 0

        for (rId in allRegions) {
            val gWords = gtByRegion[rId].orEmpty().sortedWith(compareBy({ it.lineOrder }, { it.wordOrderInLine }, { it.gtOrder }))
            val pWords = predByRegion[rId].orEmpty().sortedBy { it.globalIndex }
            val refExact = gWords.joinToString(" ") { nfc(it.text) }
            val predExact = pWords.joinToString(" ") { nfc(it.text) }
            val refNorm = gWords.joinToString(" ") { normalizeText(it.text) }
            val predNorm = pWords.joinToString(" ") { normalizeText(it.text) }

            val refExactCp = refExact.codePoints().toArray()
            val predExactCp = predExact.codePoints().toArray()
            val refNormCp = refNorm.codePoints().toArray()
            val predNormCp = predNorm.codePoints().toArray()

            totalRefCp += refExactCp.size
            exactEdits += editDistanceCodePoints(refExactCp, predExactCp)
            normEdits += editDistanceCodePoints(refNormCp, predNormCp)
        }
        val unassignedExactCp = unassigned.sumOf { nfc(it.text).codePointCount(0, nfc(it.text).length) }
        val unassignedNormCp = unassigned.sumOf { normalizeText(it.text).let { n -> n.codePointCount(0, n.length) } }
        exactEdits += unassignedExactCp
        normEdits += unassignedNormCp

        val exactCer = if (totalRefCp == 0) 0.0 else exactEdits.toDouble() / totalRefCp
        val normCer = if (totalRefCp == 0) 0.0 else normEdits.toDouble() / totalRefCp
        return CerStats(exactEdits, normEdits, totalRefCp, exactCer, normCer)
    }

    private fun computeRecognizedLines(
        spec: TextFixtureSpec,
        gtWords: List<GroundTruthWord>,
        normPairs: List<Pair<Int, Int>>,
    ): Int {
        if (spec.lines.isEmpty()) return 0
        val matchedGtIds = normPairs.mapTo(hashSetOf()) { gtWords[it.first].id }
        return spec.lines.count { line ->
            val n = line.wordIds.size
            if (n == 0) false else {
                val threshold = ceil(0.5 * n).toInt()
                line.wordIds.count { it in matchedGtIds } >= threshold
            }
        }
    }

    private fun computeReadingOrderConcordance(
        spec: TextFixtureSpec,
        gtWords: List<GroundTruthWord>,
        predWords: List<PredictedWordFlat>,
        locPairs: List<Pair<Int, Int>>,
    ): Pair<Int, Int> {
        val gtToPred = locPairs.associate { (gIdx, pIdx) -> gIdx to predWords[pIdx].globalIndex }
        val byRegion = gtWords.indices.filter { it in gtToPred }.groupBy { gtWords[it].regionId }
        var concordant = 0
        var totalPairs = 0
        for ((_, indices) in byRegion) {
            val ordered = indices.sortedBy { gtWords[it].gtOrder }
            for (i in ordered.indices) {
                for (j in (i + 1) until ordered.size) {
                    totalPairs++
                    if (gtToPred.getValue(ordered[i]) < gtToPred.getValue(ordered[j])) {
                        concordant++
                    }
                }
            }
        }
        return concordant to totalPairs
    }

    private data class EntityMetrics(
        val precision: Double?,
        val recall: Double?,
        val f1: Double?,
        val forbiddenViolations: Int,
    )

    private fun scoreEntities(
        expected: List<DetectedEntity>,
        forbidden: List<DetectedEntity>,
        extracted: List<DetectedEntity>,
    ): EntityMetrics {
        val forbiddenHits = forbidden.count { it in extracted }
        if (expected.isEmpty()) {
            return EntityMetrics(null, null, null, forbiddenHits)
        }
        val tp = expected.count { it in extracted }
        val p = if (extracted.isEmpty()) 0.0 else tp.toDouble() / extracted.size
        val r = tp.toDouble() / expected.size
        val f1 = if (p + r == 0.0) 0.0 else 2.0 * p * r / (p + r)
        return EntityMetrics(p, r, f1, forbiddenHits)
    }

    private fun evaluateGestureCase(
        spec: TextFixtureSpec,
        gc: GestureCase,
        rawOcrLines: List<OcrLine>,
    ): GestureEvaluationResult {
        val full = PixelRegion(0, 0, spec.width, spec.height)
        val cfg = gc.viewportOverride ?: ViewportConfig(
            cropRegion = full,
            imageBounds = full,
            screenBounds = full,
            canvasWidth = spec.width,
            canvasHeight = spec.height,
            density = spec.density,
        )
        val linesForRegion = if (cfg.cropRegion == full) rawOcrLines else cropOcrLines(rawOcrLines, cfg.cropRegion)
        val resolved = resolveOverlayTextOptions(
            ocrLines = linesForRegion,
            assist = spec.assistBlocks,
            region = cfg.cropRegion,
            imageBounds = cfg.imageBounds,
            screen = cfg.screenBounds,
        )
        val viewport = CropViewport(
            IntSize(cfg.imageBounds.width, cfg.imageBounds.height),
            IntSize(cfg.canvasWidth, cfg.canvasHeight),
        )
        val canvasRects = if (resolved != null) {
            selectableWordCanvasRects(resolved.words, cfg.screenBounds, viewport)
        } else {
            emptyList()
        }
        val canvasPoints = gc.screenPoints.map { (sx, sy) ->
            screenPointToCanvas(sx, sy, cfg.screenBounds, viewport)
        }
        val intent = classifyGestureIntent(
            rawPoints = canvasPoints,
            wordRects = canvasRects,
            density = cfg.density,
            allowImageCrop = true,
        )
        return when (intent) {
            is GestureIntent.ImageCrop -> {
                val ok = gc.expectImageCrop
                GestureEvaluationResult(gc.id, gc.kind, gc.expectation, ok, gc.expectedText, null, true, emptyList())
            }
            is GestureIntent.TextSelection -> {
                val actual = if (resolved != null) selectedText(resolved.blocks, resolved.words, intent.range) else ""
                val leaks = gc.forbiddenLeakTerms.filter { term -> actual.contains(term) }
                val ok = !gc.expectImageCrop && gc.expectedText == actual && leaks.isEmpty()
                GestureEvaluationResult(gc.id, gc.kind, gc.expectation, ok, gc.expectedText, actual, false, leaks)
            }
            GestureIntent.ClearSelection, GestureIntent.Ambiguous -> {
                GestureEvaluationResult(gc.id, gc.kind, gc.expectation, false, gc.expectedText, null, false, emptyList())
            }
        }
    }

    internal fun screenPointToCanvas(
        screenX: Float,
        screenY: Float,
        screen: PixelRegion,
        viewport: CropViewport,
    ): Offset {
        val normX = (screenX - screen.left) / screen.width.toFloat()
        val normY = (screenY - screen.top) / screen.height.toFloat()
        val imgX = viewport.imageBounds.left + normX * viewport.imageBounds.width
        val imgY = viewport.imageBounds.top + normY * viewport.imageBounds.height
        return Offset(viewport.offset.x + imgX * viewport.scale, viewport.offset.y + imgY * viewport.scale)
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    private val WHITESPACE_REGEX = Regex("\\s+")
}
