package com.snipsearch.textsuite

import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.PixelRegion

internal data class TrialTimingRecord(
    val trialIndex: Int,
    val phase: String,
    val wallTotalMs: Double,
    val copyMs: Long?,
    val engineReadyInitMs: Long?,
    val detectAndRegionMs: Long?,
    val postDetectRemainderMs: Double?,
    val detectedRegionCount: Int,
    val outputLineCount: Int,
    val outputWordCount: Int,
    val reusedEngine: Boolean,
    val outputDigestSha256: String,
    val thermalBefore: Int,
    val thermalAfter: Int,
    val interactiveBefore: Boolean?,
    val interactiveAfter: Boolean?,
    val nativeHeapDeltaBytes: Long,
)

internal object TextSuiteReportCodec {
    fun encodeMeta(
        invocationId: String,
        phase: String,
        deviceModel: String,
        androidApi: Int,
        abi: String,
        detSha256: String,
        recSha256: String,
        keysSha256: String,
        requestedFixtures: List<String>,
    ): String = TextSuiteJson.obj {
        put("schemaVersion", TextSuiteVersions.SCHEMA_VERSION)
        put("protocolVersion", TextSuiteVersions.PROTOCOL_VERSION)
        put("fixtureCatalogVersion", TextSuiteVersions.FIXTURE_CATALOG_VERSION)
        put("scorerVersion", TextSuiteVersions.SCORER_VERSION)
        put("normalizationVersion", TextSuiteVersions.NORMALIZATION_VERSION)
        put("invocationId", invocationId)
        put("phase", phase)
        put("deviceModel", deviceModel)
        put("androidApi", androidApi)
        put("abi", abi)
        putRaw(
            "modelAssets",
            TextSuiteJson.obj {
                put("detSha256", detSha256)
                put("recSha256", recSha256)
                put("keysSha256", keysSha256)
            },
        )
        putRaw("requestedFixtures", TextSuiteJson.stringArr(requestedFixtures))
    }

    fun encodeGeometryOracle(result: GeometryOracleCheckResult): String = TextSuiteJson.obj {
        put("passed", result.passed)
        put("checkedWords", result.checkedWords)
        put("minCoverage", result.minCoverage)
        put("maxBorderSlackPx", result.maxBorderSlackPx)
        put("occludedExcluded", result.occludedExcluded)
        put("swapNegativeCaught", result.swapNegativeCaught)
        put("failureReason", result.failureReason)
    }

    fun encodeFixturePayload(
        spec: TextFixtureSpec,
        inputBitmapSha256: String,
        phase: String,
        isColdProbeOnly: Boolean,
        warmupCount: Int,
        score: FixtureScoreReport,
        trials: List<TrialTimingRecord>,
    ): String = TextSuiteJson.obj {
        put("fixtureId", spec.id)
        put("title", spec.title)
        put("category", spec.category.name)
        put("width", spec.width)
        put("height", spec.height)
        put("density", spec.density.toDouble())
        put("fontScale", spec.fontScale.toDouble())
        put("darkMode", spec.darkMode)
        put("phase", phase)
        put("isColdProbeOnly", isColdProbeOnly)
        put("inputBitmapSha256", inputBitmapSha256)
        put("warmupCount", warmupCount)
        putRaw("accuracy", encodeScore(score))
        putRaw("trials", TextSuiteJson.arr(trials.map(::encodeTrial)))
    }

    fun encodeOverlayBoxes(
        spec: TextFixtureSpec,
        rawLines: List<OcrLine>,
    ): String {
        val predWords = TextSuiteScorer.flattenPredictedWords(rawLines)
        return TextSuiteJson.obj {
            put("fixtureId", spec.id)
            put("width", spec.width)
            put("height", spec.height)
            putRaw(
                "gtWords",
                TextSuiteJson.arr(
                    spec.words.map { w ->
                        TextSuiteJson.obj {
                            put("id", w.id)
                            put("text", w.text)
                            putRaw("inkBounds", encodeBox(w.inkBounds))
                            putRaw("targetBounds", encodeBox(w.targetBounds))
                        }
                    },
                ),
            )
            putRaw(
                "predWords",
                TextSuiteJson.arr(
                    predWords.map { p ->
                        TextSuiteJson.obj {
                            put("text", p.text)
                            putRaw("bounds", encodeBox(p.bounds))
                        }
                    },
                ),
            )
            putRaw(
                "nonTextZones",
                TextSuiteJson.arr(
                    spec.nonTextZones.map { z ->
                        TextSuiteJson.obj {
                            put("label", z.label)
                            putRaw("bounds", encodeBox(z.bounds))
                        }
                    },
                ),
            )
            putRaw(
                "columnGutters",
                TextSuiteJson.arr(
                    spec.columnGutters.map { g ->
                        TextSuiteJson.obj {
                            put("left", g.leftColRightX)
                            put("top", g.topY)
                            put("right", g.rightColLeftX)
                            put("bottom", g.bottomY)
                        }
                    },
                ),
            )
        }
    }

    private fun encodeBox(b: PixelRegion): String = "[${b.left},${b.top},${b.right},${b.bottom}]"

    private fun encodeTrial(t: TrialTimingRecord): String = TextSuiteJson.obj {
        put("trialIndex", t.trialIndex)
        put("phase", t.phase)
        put("wallTotalMs", t.wallTotalMs)
        put("copyMs", t.copyMs)
        put("engineReadyInitMs", t.engineReadyInitMs)
        put("detectAndRegionMs", t.detectAndRegionMs)
        put("postDetectRemainderMs", t.postDetectRemainderMs)
        put("detectedRegionCount", t.detectedRegionCount)
        put("outputLineCount", t.outputLineCount)
        put("outputWordCount", t.outputWordCount)
        put("reusedEngine", t.reusedEngine)
        put("outputDigestSha256", t.outputDigestSha256)
        put("thermalBefore", t.thermalBefore)
        put("thermalAfter", t.thermalAfter)
        put("interactiveBefore", t.interactiveBefore)
        put("interactiveAfter", t.interactiveAfter)
        put("nativeHeapDeltaBytes", t.nativeHeapDeltaBytes)
    }

    private fun encodeScore(s: FixtureScoreReport): String = TextSuiteJson.obj {
        put("isNegativeControl", s.isNegativeControl)
        put("isCritical", s.isCritical)
        put("gtWords", s.gtWords)
        put("gtLines", s.gtLines)
        put("predWords", s.predWords)
        put("predLines", s.predLines)
        put("outputDigestSha256", s.outputDigestSha256)
        put("localizationCount", s.localizationCount)
        put("localizationRecall", s.localizationRecall)
        put("meanInkIoU", s.meanInkIoU)
        put("medianInkIoU", s.medianInkIoU)
        put("medianTargetIoU", s.medianTargetIoU)
        put("inkIou50Rate", s.inkIou50Rate)
        put("medianCenterOffsetPx", s.medianCenterOffsetPx)
        put("maxCenterOffsetPx", s.maxCenterOffsetPx)
        put("targetBoxHitRate", s.targetBoxHitRate)
        putRaw("exactWordMatch", encodeMatch(s.exactWordMatch))
        putRaw("normalizedWordMatch", encodeMatch(s.normalizedWordMatch))
        put("exactCer", s.exactCer)
        put("exactCharAccuracy", s.exactCharAccuracy)
        put("exactEditOps", s.exactEditOps)
        put("normalizedCer", s.normalizedCer)
        put("normalizedCharAccuracy", s.normalizedCharAccuracy)
        put("normalizedEditOps", s.normalizedEditOps)
        put("refCodePoints", s.refCodePoints)
        put("recognizedLines", s.recognizedLines)
        put("recognizedLineRecall", s.recognizedLineRecall)
        put("concordantOrderPairs", s.concordantOrderPairs)
        put("totalOrderPairs", s.totalOrderPairs)
        put("readingOrderConcordance", s.readingOrderConcordance)
        put("outOfBoundsWordCount", s.outOfBoundsWordCount)
        put("nonTextZoneFalsePositives", s.nonTextZoneFalsePositives)
        put("falsePositiveWordCount", s.falsePositiveWordCount)
        put("falsePositiveCharCount", s.falsePositiveCharCount)
        put("negativeControlPassed", s.negativeControlPassed ?: false)
        put("hasNegativeControl", s.negativeControlPassed != null)
        put("crossColumnMergeCount", s.crossColumnMergeCount)
        put("assistCorrectedWordF1", s.assistCorrectedWordF1)
        put("assistCorrectedCer", s.assistCorrectedCer)
        put("assistCorrectionCasesPassed", s.assistCorrectionCasesPassed)
        put("assistCorrectionCasesTotal", s.assistCorrectionCasesTotal)
        put("entityPrecision", s.entityPrecision)
        put("entityRecall", s.entityRecall)
        put("entityF1", s.entityF1)
        put("forbiddenEntityViolations", s.forbiddenEntityViolations)
        put("qrChecksPassed", s.qrChecksPassed)
        put("qrChecksTotal", s.qrChecksTotal)
        put("gatedGesturesPassed", s.gatedGesturesPassed)
        put("gatedGesturesTotal", s.gatedGesturesTotal)
        putRaw(
            "gestureResults",
            TextSuiteJson.arr(
                s.gestureResults.map { g ->
                    TextSuiteJson.obj {
                        put("id", g.id)
                        put("kind", g.kind.name)
                        put("expectation", g.expectation.name)
                        put("passed", g.passed)
                        put("expectedText", g.expectedText)
                        put("actualSelectedText", g.actualSelectedText)
                        put("actualIsImageCrop", g.actualIsImageCrop)
                        putRaw("leakedTerms", TextSuiteJson.stringArr(g.leakedTerms))
                    }
                },
            ),
        )
        putRaw(
            "cropCheckResults",
            TextSuiteJson.arr(
                s.cropCheckResults.map { c ->
                    TextSuiteJson.obj {
                        put("id", c.id)
                        put("passed", c.passed)
                        putRaw("actualWords", TextSuiteJson.stringArr(c.actualWords))
                    }
                },
            ),
        )
        putRaw(
            "qrCheckResults",
            TextSuiteJson.arr(
                s.qrCheckResults.map { q ->
                    TextSuiteJson.obj {
                        put("id", q.id)
                        put("passed", q.passed)
                        put("actualKind", q.actualKind)
                        put("actualValue", q.actualValue)
                    }
                },
            ),
        )
    }

    private fun encodeMatch(m: MatchingCounts): String = TextSuiteJson.obj {
        put("tp", m.tp)
        put("fp", m.fp)
        put("fn", m.fn)
        put("gtWords", m.gtWords)
        put("predWords", m.predWords)
        put("precision", m.precision)
        put("recall", m.recall)
        put("f1", m.f1)
    }
}
