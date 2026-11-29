package com.snipsearch.textsuite

import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSuiteScorerTest {
    private fun gtWord(
        id: String,
        text: String,
        box: PixelRegion,
        order: Int,
        lineId: String = "l0",
        regionId: String = "r0",
        lineOrder: Int = 0,
        wordOrder: Int = order,
    ) = GroundTruthWord(
        id = id,
        text = text,
        inkBounds = box,
        targetBounds = box,
        lineId = lineId,
        regionId = regionId,
        role = RegionRole.ARTICLE_BODY,
        columnIndex = 0,
        sourceUtf16Range = 0 until text.length,
        gtOrder = order,
        lineOrder = lineOrder,
        wordOrderInLine = wordOrder,
    )

    private fun predWord(idx: Int, text: String, box: PixelRegion, lineIdx: Int = 0, wordIdx: Int = idx) =
        PredictedWordFlat(idx, lineIdx, wordIdx, text, box)

    private fun fixtureFromWords(
        id: String,
        words: List<GroundTruthWord>,
        gutters: List<ColumnGutter> = emptyList(),
        isNegative: Boolean = false,
    ): TextFixtureSpec {
        val lines = words.groupBy { it.lineId }.entries.mapIndexed { idx, (lineId, ws) ->
            val bounds = ws.map { it.inkBounds }.reduce { a, b ->
                PixelRegion(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))
            }
            GroundTruthLine(
                id = lineId,
                text = ws.joinToString(" ") { it.text },
                bounds = bounds,
                regionId = ws.first().regionId,
                columnIndex = ws.first().columnIndex,
                lineOrder = idx,
                wordIds = ws.map { it.id },
            )
        }
        return TextFixtureSpec(
            id = id,
            title = id,
            category = if (isNegative) FixtureCategory.NEGATIVE_CONTROL else FixtureCategory.LIGHT_MODE,
            width = 1000,
            height = 1000,
            density = 2.625f,
            fontScale = 1f,
            darkMode = false,
            words = words,
            lines = lines,
            regionOrder = words.map { it.regionId }.distinct(),
            columnGutters = gutters,
            isNegativeControl = isNegative,
        )
    }

    @Test
    fun cardinalityStrictlyBeatsHigherSingleEdgeIou() {
        // gtA=(100,100,200,140) [4000], gtB=(100,120,200,152) [3200].
        // predA=(100,100,200,116) [1600] -> IoU(predA, gtA) = 0.40, INELIGIBLE with gtB (disjoint & center y=108 < 112).
        // predB=(100,104,200,140) [3600] -> IoU(predB, gtA) = 0.90, IoU(predB, gtB) = 2000/4800 = 0.4167.
        // Cardinality-1 {0->1} has IoU sum 0.90 > Cardinality-2 {0->0, 1->1} sum 0.8167,
        // so non-lexicographic IoU sum would pick {0->1}; lexicographic solver MUST pick {0->0, 1->1}.
        val gtA = gtWord("g0", "alpha", PixelRegion(100, 100, 200, 140), 0)
        val gtB = gtWord("g1", "beta", PixelRegion(100, 120, 200, 152), 1, wordOrder = 1)
        val predA = predWord(0, "alpha", PixelRegion(100, 100, 200, 116))
        val predB = predWord(1, "beta", PixelRegion(100, 104, 200, 140))

        assertEquals(0.90, TextSuiteScorer.iou(predB.bounds, gtA.inkBounds), 0.001)
        assertEquals(0.40, TextSuiteScorer.iou(predA.bounds, gtA.inkBounds), 0.001)
        assertTrue(TextSuiteScorer.iou(predB.bounds, gtB.inkBounds) >= 0.40)
        assertFalse(TextSuiteScorer.isSpatiallyEligible(predA.bounds, gtB.inkBounds))

        val pairs = TextSuiteScorer.solveLexicographicAssignment(listOf(gtA, gtB), listOf(predA, predB), lexicalFilter = null)
        assertEquals(listOf(0 to 0, 1 to 1), pairs)
    }

    @Test
    fun oneUnitQuantizedIouBeatsCloserCenterProximityAtEqualCardinality() {
        // g0 = (0, 0, 100, 100) [center (50, 50)].
        // p0 = (0, 0, 100, 99) -> IoU = 0.99, center (50, 49.5) [dist = 0.5]
        // Wait: we want LOWER center proximity (farther center!) to have SLIGHTLY HIGHER IoU!
        // Symmetric around (50,50) vs asymmetric:
        // p0 = (10, 10, 90, 90) -> centered EXACTLY on (50, 50) (centerDist = 0.0!), area = 6400, IoU = 0.64.
        // p1 = (0, 0, 81, 80) -> center at (40.5, 40) (farther! dist = 13.8 px), area = 6480, IoU = 0.6480!
        // Wait: test tiny 1-unit quantized IoU difference (e.g. 640001 vs 640000):
        // g0 = (0, 0, 1000, 1000) [area 1_000_000, center (500, 500)]
        // p0 = (100, 100, 900, 900) -> 800x800 = 640_000 -> IoU = 0.640000, centerDist = 0.0!
        // p1 = (0, 0, 801, 799) -> 801*799 = 639_999 (wait 801*800 = 640_800, or make 640_001: 1000*640 + 1 -> (0, 0, 1000, 640) plus?
        // Use g0 = (0, 0, 1000, 1000):
        // p0 = (100, 100, 900, 900) -> 800*800 = 640_000 -> iouQ = 640_000, centerDist = 0.0!
        // p1 = (0, 0, 800, 800) with right=801, top=1? No: 800*800 = 640_000; 799*801 = 639_999; 801*801 = 641_601 (farther center (400.5, 400.5), dist 140px!).
        // Make p1 only 1-unit IoU higher: g0=(0,0,1000000,1) -> area 1_000_000!
        // p0 = (100000, 0, 900000, 1) -> 800_000 / 1_000_000 -> iouQ = 800_000, centerDist = 0.0!
        // p1 = (0, 0, 800001, 1) -> 800_001 / 1_000_000 -> iouQ = 800_001 (ONLY +1 unit!), centerDist = 99999.5!
        val g0 = gtWord("g0", "x", PixelRegion(0, 0, 1_000_000, 100), 0)
        val p0 = predWord(0, "x", PixelRegion(100_000, 0, 900_000, 100))
        val p1 = predWord(1, "x", PixelRegion(0, 0, 800_001, 100))
        val pairs = TextSuiteScorer.solveLexicographicAssignment(listOf(g0), listOf(p0, p1), lexicalFilter = null)
        assertEquals(listOf(0 to 1), pairs)
    }

    @Test
    fun equalWeightOptimaAlwaysProduceDeterministicAssignment() {
        val g0 = gtWord("g0", "dup", PixelRegion(0, 0, 100, 20), 0)
        val g1 = gtWord("g1", "dup", PixelRegion(0, 40, 100, 60), 1, lineId = "l1", lineOrder = 1, wordOrder = 0)
        // Both predictions overlap both GT? No, place p0 & p1 identically sized inside g0 & g1 symmetrically?
        // Actually: make 2 GT words stacked tightly so both p0 & p1 have exact equal IoU with both g0 & g1:
        // g0=(0,0,100,40), g1=(0,20,100,60). p0=(0,10,50,50), p1=(50,10,100,50).
        // Both p0 and p1 cover exact half of the 20..40 overlap + equal slices -> symmetric cost matrix!
        val gt0 = gtWord("g0", "dup", PixelRegion(0, 0, 100, 40), 0)
        val gt1 = gtWord("g1", "dup", PixelRegion(0, 20, 100, 60), 1, lineId = "l1", lineOrder = 1, wordOrder = 0)
        val pr0 = predWord(0, "dup", PixelRegion(0, 10, 50, 50))
        val pr1 = predWord(1, "dup", PixelRegion(50, 10, 100, 50))
        val firstRun = TextSuiteScorer.solveLexicographicAssignment(listOf(gt0, gt1), listOf(pr0, pr1), null)
        repeat(10) {
            assertEquals(firstRun, TextSuiteScorer.solveLexicographicAssignment(listOf(gt0, gt1), listOf(pr0, pr1), null))
        }
        assertEquals(2, firstRun.size)
    }

    @Test
    fun repeatedLabelsInDifferentColumnsCannotCrossMatch() {
        val left = gtWord("l", "Downloads", PixelRegion(40, 100, 200, 130), 0, regionId = "left")
        val right = gtWord("r", "Downloads", PixelRegion(600, 100, 760, 130), 1, regionId = "right", lineId = "l1", lineOrder = 1, wordOrder = 0)
        val spec = fixtureFromWords("two_col", listOf(left, right))
        // Model only predicted right column, missed left column completely
        val pred = listOf(OcrLine("Downloads", listOf(OcrWord(0..8, PixelRegion(600, 100, 760, 130)))))
        val score = TextSuiteScorer.scoreFixture(spec, pred)
        assertEquals(1, score.exactWordMatch.tp)
        assertEquals(0, score.exactWordMatch.fp)
        assertEquals(1, score.exactWordMatch.fn)
        assertEquals(listOf(1 to 0), score.exactWordMatch.matchedPairs)
    }

    @Test
    fun wordSplitsMergesSwappedLinesLineRecallThresholdAndMissedFixture() {
        // 5-word line for testing 1-of-5 (false) and 3-of-5 (true) line recall, split, merge, and swapped lines
        val words = listOf(
            gtWord("w0", "Alpha", PixelRegion(20, 20, 90, 45), 0, lineId = "l0", lineOrder = 0, wordOrder = 0),
            gtWord("w1", "Beta", PixelRegion(100, 20, 160, 45), 1, lineId = "l0", lineOrder = 0, wordOrder = 1),
            gtWord("w2", "Gamma", PixelRegion(170, 20, 250, 45), 2, lineId = "l0", lineOrder = 0, wordOrder = 2),
            gtWord("w3", "Delta", PixelRegion(260, 20, 330, 45), 3, lineId = "l0", lineOrder = 0, wordOrder = 3),
            gtWord("w4", "Epsilon", PixelRegion(340, 20, 420, 45), 4, lineId = "l0", lineOrder = 0, wordOrder = 4),
            gtWord("w5", "SecondLine", PixelRegion(20, 70, 180, 95), 5, lineId = "l1", lineOrder = 1, wordOrder = 0),
        )
        val spec = fixtureFromWords("multi", words)

        // 1) Completely missed fixture -> predWords == 0
        val emptyScore = TextSuiteScorer.scoreFixture(spec, emptyList())
        assertEquals(0.0, emptyScore.exactWordMatch.precision, 1e-9)
        assertEquals(0.0, emptyScore.exactWordMatch.recall!!, 1e-9)
        assertEquals(1.0, emptyScore.exactCer!!, 1e-9)
        assertEquals(0.0, emptyScore.localizationRecall!!, 1e-9)
        assertEquals(0, emptyScore.recognizedLines)

        // 2) Only 1 of 5 words matched on l0 (rejected for line recall: ceil(0.5*5)=3), plus l1 matched before l0 (swapped!)
        val swappedAndSplit = listOf(
            OcrLine("SecondLine", listOf(OcrWord(0..9, PixelRegion(20, 70, 180, 95)))),
            OcrLine("Alpha Be ta", listOf(
                OcrWord(0..4, PixelRegion(20, 20, 90, 45)),
                OcrWord(6..7, PixelRegion(100, 20, 125, 45)),
                OcrWord(9..10, PixelRegion(130, 20, 160, 45)),
            )),
        )
        val scoreSwapped = TextSuiteScorer.scoreFixture(spec, swappedAndSplit)
        assertEquals(1, scoreSwapped.recognizedLines) // l1 recognized (1/1), l0 NOT recognized (1/5 < 3)
        assertEquals(0.5, scoreSwapped.recognizedLineRecall!!, 1e-9)
        // Concordance drops because SecondLine (gtOrder 5) precedes Alpha & Beta (gtOrder 0, 1)
        assertTrue(scoreSwapped.readingOrderConcordance!! < 1.0)

        // 3) Misread word at exact GT location -> localizationRecall=1.0, meanInkIoU=1.0, exact F1=0.0
        val singleSpec = fixtureFromWords("single", listOf(words.first()))
        val misreadScore = TextSuiteScorer.scoreFixture(
            singleSpec,
            listOf(OcrLine("Alpho", listOf(OcrWord(0..4, PixelRegion(20, 20, 90, 45))))),
        )
        assertEquals(1.0, misreadScore.localizationRecall!!, 1e-9)
        assertEquals(1.0, misreadScore.meanInkIoU!!, 1e-9)
        assertEquals(0.0, misreadScore.exactWordMatch.f1!!, 1e-9)
        assertTrue(misreadScore.exactCer!! > 0.0)
    }

    @Test
    fun negativeControlReportsActualFalsePositivesAndNullRecallMetrics() {
        val negSpec = fixtureFromWords("neg", emptyList(), isNegative = true)
        val clean = TextSuiteScorer.scoreFixture(negSpec, emptyList())
        assertTrue(clean.negativeControlPassed!!)
        assertEquals(0, clean.falsePositiveWordCount)
        assertNull(clean.exactWordMatch.recall)
        assertNull(clean.exactWordMatch.f1)
        assertNull(clean.exactCer)
        assertNull(clean.meanInkIoU)

        val polluted = TextSuiteScorer.scoreFixture(
            negSpec,
            listOf(OcrLine("x +", listOf(OcrWord(0..0, PixelRegion(10, 10, 25, 25)), OcrWord(2..2, PixelRegion(40, 10, 55, 25))))),
        )
        assertFalse(polluted.negativeControlPassed!!)
        assertEquals(2, polluted.falsePositiveWordCount)
        assertEquals(2, polluted.falsePositiveCharCount)
        assertNull(polluted.exactWordMatch.recall)
    }

    @Test
    fun contiguousCjkTokensUseWhitespaceTokenizationAndNfcCodePointCer() {
        val cjk = gtWord("c0", "\u6771\u4EAC", PixelRegion(20, 20, 120, 60), 0)
        val spec = fixtureFromWords("cjk", listOf(cjk))
        val ok = TextSuiteScorer.scoreFixture(spec, listOf(OcrLine("\u6771\u4EAC", listOf(OcrWord(0..1, PixelRegion(20, 20, 120, 60))))))
        assertEquals(1.0, ok.exactWordMatch.f1!!, 1e-9)
        assertEquals(0.0, ok.exactCer!!, 1e-9)

        // NFC equivalence: decomposed "cafe\u0301" vs precomposed "caf\u00E9"
        val decomposed = gtWord("n0", "cafe\u0301", PixelRegion(20, 20, 120, 60), 0)
        val nfcSpec = fixtureFromWords("nfc", listOf(decomposed))
        val nfcScore = TextSuiteScorer.scoreFixture(
            nfcSpec,
            listOf(OcrLine("caf\u00E9", listOf(OcrWord(0..3, PixelRegion(20, 20, 120, 60))))),
        )
        assertEquals(1.0, nfcScore.exactWordMatch.f1!!, 1e-9)
        assertEquals(0.0, nfcScore.exactCer!!, 1e-9)
    }

    @Test
    fun declaredQrChecksFailWithFullTotalWhenBitmapIsAbsent() {
        val base = fixtureFromWords("qr_missing", emptyList(), isNegative = true)
        val withQr = base.copy(
            qrChecks = listOf(
                QrRegionCheck("qr_0", PixelRegion(0, 0, 120, 120), com.snipsearch.extraction.EntityKind.QR_CODE, "https://example.org"),
                QrRegionCheck("bc_1", PixelRegion(0, 140, 200, 220), com.snipsearch.extraction.EntityKind.BARCODE, "ORDER-123"),
            ),
        )
        val score = TextSuiteScorer.scoreFixture(withQr, emptyList(), renderedBitmap = null)
        assertEquals(2, score.qrChecksTotal)
        assertEquals(0, score.qrChecksPassed)
        assertFalse(score.qrCheckResults[0].passed)
        assertFalse(score.qrCheckResults[1].passed)
    }
}
