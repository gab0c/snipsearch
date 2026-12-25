package com.snipsearch.extraction.ocr

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Normalized horizontal and vertical word span inside a rectified line crop (`[0.0, 1.0]`). */
internal data class RefinedWordSpan(
    val hStart: Double,
    val hEnd: Double,
    val vStart: Double,
    val vEnd: Double,
)

/** Reusable per-worker scratch buffers for [WordBoundsRefiner], scrubbed after every line. */
internal class WordBoundsScratch {
    var rawTb = FloatArray(0); private set
    var rawTg = FloatArray(0); private set
    var rawTr = FloatArray(0); private set
    var rawBb = FloatArray(0); private set
    var rawBg = FloatArray(0); private set
    var rawBr = FloatArray(0); private set
    var bgTb = FloatArray(0); private set
    var bgTg = FloatArray(0); private set
    var bgTr = FloatArray(0); private set
    var bgBb = FloatArray(0); private set
    var bgBg = FloatArray(0); private set
    var bgBr = FloatArray(0); private set
    var colNoise = FloatArray(0); private set
    var horizJitter = FloatArray(0); private set
    var diff = FloatArray(0); private set
    var colCnt = IntArray(0); private set
    var colSplitCnt = IntArray(0); private set
    var colMax = FloatArray(0); private set
    var colSplitMax = FloatArray(0); private set
    val hist = IntArray(101)
    val devBuf = FloatArray(6)

    fun ensure(contentWidth: Int, height: Int) {
        if (rawTb.size < contentWidth) {
            rawTb.fill(0f); rawTb = FloatArray(contentWidth)
            rawTg.fill(0f); rawTg = FloatArray(contentWidth)
            rawTr.fill(0f); rawTr = FloatArray(contentWidth)
            rawBb.fill(0f); rawBb = FloatArray(contentWidth)
            rawBg.fill(0f); rawBg = FloatArray(contentWidth)
            rawBr.fill(0f); rawBr = FloatArray(contentWidth)
            bgTb.fill(0f); bgTb = FloatArray(contentWidth)
            bgTg.fill(0f); bgTg = FloatArray(contentWidth)
            bgTr.fill(0f); bgTr = FloatArray(contentWidth)
            bgBb.fill(0f); bgBb = FloatArray(contentWidth)
            bgBg.fill(0f); bgBg = FloatArray(contentWidth)
            bgBr.fill(0f); bgBr = FloatArray(contentWidth)
            colNoise.fill(0f); colNoise = FloatArray(contentWidth)
            horizJitter.fill(0f); horizJitter = FloatArray(contentWidth)
            colCnt.fill(0); colCnt = IntArray(contentWidth)
            colSplitCnt.fill(0); colSplitCnt = IntArray(contentWidth)
            colMax.fill(0f); colMax = FloatArray(contentWidth)
            colSplitMax.fill(0f); colSplitMax = FloatArray(contentWidth)
        }
        val diffSize = height * contentWidth
        if (diff.size < diffSize) {
            diff.fill(0f)
            diff = FloatArray(diffSize)
        }
    }

    fun scrub(usedWidth: Int? = null, usedHeight: Int? = null) {
        val cw = minOf(usedWidth ?: rawTb.size, rawTb.size)
        if (cw > 0) {
            rawTb.fill(0f, 0, cw)
            rawTg.fill(0f, 0, cw)
            rawTr.fill(0f, 0, cw)
            rawBb.fill(0f, 0, cw)
            rawBg.fill(0f, 0, cw)
            rawBr.fill(0f, 0, cw)
            bgTb.fill(0f, 0, cw)
            bgTg.fill(0f, 0, cw)
            bgTr.fill(0f, 0, cw)
            bgBb.fill(0f, 0, cw)
            bgBg.fill(0f, 0, cw)
            bgBr.fill(0f, 0, cw)
            colNoise.fill(0f, 0, cw)
            horizJitter.fill(0f, 0, cw)
            colCnt.fill(0, 0, cw)
            colSplitCnt.fill(0, 0, cw)
            colMax.fill(0f, 0, cw)
            colSplitMax.fill(0f, 0, cw)
        }
        if (diff.isNotEmpty()) {
            val diffLimit = if (usedWidth != null && usedHeight != null) {
                minOf(usedWidth * usedHeight, diff.size)
            } else {
                diff.size
            }
            if (diffLimit > 0) diff.fill(0f, 0, diffLimit)
        }
        hist.fill(0)
        devBuf.fill(0f)
    }
}

/**
 * Refines coarse CTC step spans using calibrated CTC priors and per-line foreground ink bounds
 * measured directly from the rectified recognizer input tensor.
 */
internal object WordBoundsRefiner {
    private const val CTC_LEFT_SHIFT_STEPS = 0.90
    private const val CTC_RIGHT_SHIFT_STEPS = 0.10
    private const val FALLBACK_V_START = 0.16
    private const val FALLBACK_V_END = 0.84
    private const val MAX_BORDER_DIFF = 0.16f
    private const val MAX_LINE_NOISE = 0.12f
    private const val MIN_PEAK_SIGNAL = 0.14f
    private const val MIN_SNR = 5.0f
    private const val NOISE_THRESH_MULT = 3.0f
    private const val MIN_INK_THRESH = 0.08f
    private const val PEAK_INK_RATIO = 0.22f
    private const val PEAK_STRONG_RATIO = 0.30f

    fun refine(
        planar: FloatArray,
        width: Int,
        contentWidth: Int,
        height: Int,
        steps: Int,
        words: List<DecodedWord>,
        scratch: WordBoundsScratch? = null,
    ): List<RefinedWordSpan> {
        if (words.isEmpty()) return emptyList()
        val n = words.size
        if (contentWidth <= 0 || steps <= 0) {
            return List(n) { RefinedWordSpan(0.0, 1.0, FALLBACK_V_START, FALLBACK_V_END) }
        }

        val stepPx = width.toDouble() / steps
        val contentLimit = contentWidth.toDouble()
        val pL = DoubleArray(n)
        val pR = DoubleArray(n)
        for (i in 0 until n) {
            val left = ((words[i].firstStep - CTC_LEFT_SHIFT_STEPS) * stepPx).coerceIn(0.0, contentLimit)
            val right = ((words[i].endStep + CTC_RIGHT_SHIFT_STEPS) * stepPx).coerceIn(left, contentLimit)
            pL[i] = left
            pR[i] = right
        }
        for (i in 1 until n) {
            if (pL[i] < pR[i - 1]) {
                val mid = 0.5 * (pR[i - 1] + pL[i])
                pR[i - 1] = mid
                pL[i] = mid
            }
        }

        if (width < contentWidth || height < 12 || planar.size < 3 * width * height) {
            return fallback(n, pL, pR, contentLimit)
        }

        val lineX0 = floor(pL[0] - stepPx).toInt().coerceIn(0, contentWidth)
        val lineX1 = ceil(pR[n - 1] + stepPx).toInt().coerceIn(lineX0, contentWidth)
        if (lineX1 <= lineX0) {
            return fallback(n, pL, pR, contentLimit)
        }

        val activeScratch = scratch ?: WordBoundsScratch()
        activeScratch.ensure(contentWidth, height)
        val rowCounts = IntArray(height)
        val rowMax = FloatArray(height)
        val rowFullHits = IntArray(height)
        val splits = IntArray(n + 1)
        val splitHasUnderline = BooleanArray(n + 1)

        try {
            val plane = width * height
            val plane2 = 2 * plane
            computeBorderMedians(planar, width, contentWidth, height, plane, plane2, activeScratch)
            val lineNoise = smoothBordersAndNoise(planar, width, contentWidth, height, plane, plane2, activeScratch)
            if (lineNoise > MAX_LINE_NOISE) {
                return fallback(n, pL, pR, contentLimit)
            }

            val coreTop = (height * 0.21).toInt().coerceIn(1, height - 2)
            val coreBot = (height * 0.78).toInt().coerceIn(coreTop, height - 2)
            activeScratch.hist.fill(0)
            val coreCount = computeDiffAndHist(
                planar, width, contentWidth, height, plane, plane2, coreTop, coreBot, lineX0, lineX1, activeScratch,
            )
            if (coreCount == 0) {
                return fallback(n, pL, pR, contentLimit)
            }

            val target = maxOf(1, (coreCount * 0.96).toInt())
            var acc = 0
            var peakSignal = 0f
            for (bIdx in 0..100) {
                acc += activeScratch.hist[bIdx]
                if (acc >= target) {
                    peakSignal = (bIdx + 0.5f) / 50f
                    break
                }
            }
            if (peakSignal < maxOf(MIN_PEAK_SIGNAL, lineNoise * MIN_SNR)) {
                return fallback(n, pL, pR, contentLimit)
            }

            val inkThresh = maxOf(MIN_INK_THRESH, lineNoise * NOISE_THRESH_MULT, peakSignal * PEAK_INK_RATIO)
            val strongThresh = maxOf(inkThresh, peakSignal * PEAK_STRONG_RATIO)

            computeRowStats(activeScratch.diff, contentWidth, height, lineX0, lineX1, inkThresh, rowCounts, rowMax, rowFullHits)

            var peakY = coreTop
            for (y in (coreTop + 1)..coreBot) {
                if (rowCounts[y] > rowCounts[peakY]) peakY = y
            }
            if (rowCounts[peakY] == 0) {
                return fallback(n, pL, pR, contentLimit)
            }

            val dividerLimit = contentWidth * 0.85
            var inkTop = peakY
            var vGap = 0
            for (y in (peakY - 1) downTo 0) {
                val active = rowCounts[y] >= 2 || (rowCounts[y] >= 1 && rowMax[y] >= strongThresh)
                val divider = (y < 6 || y > height - 7) && rowFullHits[y] > dividerLimit
                if (active && !divider) {
                    inkTop = y
                    vGap = 0
                } else if (++vGap > 4) {
                    break
                }
            }

            var inkBot = peakY
            vGap = 0
            for (y in (peakY + 1) until height) {
                val active = rowCounts[y] >= 2 || (rowCounts[y] >= 1 && rowMax[y] >= strongThresh)
                val divider = (y < 6 || y > height - 7) && rowFullHits[y] > dividerLimit
                if (active && !divider) {
                    inkBot = y
                    vGap = 0
                } else if (++vGap > 4) {
                    break
                }
            }

            val inkH = inkBot - inkTop + 1
            if (inkH < 6) {
                return fallback(n, pL, pR, contentLimit)
            }

            val vPad = (inkH * 0.10).coerceIn(2.0, 4.0)
            val vStart = ((inkTop - vPad) / height).coerceIn(0.0, 1.0)
            val vEnd = ((inkBot + 1 + vPad) / height).coerceIn(vStart, 1.0)

            val underlineMargin = if (inkH >= 16) maxOf(3, (inkH * 0.14).roundToInt()) else 0
            val splitBot = (inkBot - underlineMargin).coerceIn(minOf(inkTop + 4, inkBot), inkBot)
            activeScratch.colCnt.fill(0, 0, contentWidth)
            activeScratch.colSplitCnt.fill(0, 0, contentWidth)
            activeScratch.colMax.fill(0f, 0, contentWidth)
            activeScratch.colSplitMax.fill(0f, 0, contentWidth)
            computeColStats(
                activeScratch.diff, contentWidth, inkTop, inkBot, splitBot, inkThresh,
                activeScratch.colCnt, activeScratch.colSplitCnt, activeScratch.colMax, activeScratch.colSplitMax,
            )

            return resolveWordSpans(
                n, contentWidth, contentLimit, stepPx, pL, pR, inkH, vStart, vEnd, strongThresh,
                activeScratch, splits, splitHasUnderline,
            )
        } finally {
            activeScratch.scrub(contentWidth, height)
            rowCounts.fill(0)
            rowMax.fill(0f)
            rowFullHits.fill(0)
            splits.fill(0)
            splitHasUnderline.fill(false)
        }
    }

    /** The line's ink from top to bottom with a small margin, as fractions of its height, or null when unclear. */
    fun inkRows(planar: FloatArray, width: Int, contentWidth: Int, height: Int, scratch: WordBoundsScratch): ClosedFloatingPointRange<Double>? {
        val steps = (width / 8).coerceAtLeast(1)
        val whole = refine(planar, width, contentWidth, height, steps, listOf(DecodedWord("-", 0, steps)), scratch).single()
        if (whole.vStart == FALLBACK_V_START && whole.vEnd == FALLBACK_V_END) return null
        return whole.vStart..whole.vEnd
    }

    private fun fallback(
        n: Int,
        pL: DoubleArray,
        pR: DoubleArray,
        contentLimit: Double,
    ): List<RefinedWordSpan> = List(n) { i ->
        val start = (pL[i] / contentLimit).coerceIn(0.0, 1.0)
        val end = (pR[i] / contentLimit).coerceIn(start, 1.0)
        RefinedWordSpan(start, end, FALLBACK_V_START, FALLBACK_V_END)
    }

    private fun computeBorderMedians(
        planar: FloatArray,
        width: Int,
        contentWidth: Int,
        height: Int,
        plane: Int,
        plane2: Int,
        sc: WordBoundsScratch,
    ) {
        val w2 = 2 * width
        val w3 = 3 * width
        val w4 = 4 * width
        val bRow0 = (height - 5) * width
        val bRow1 = bRow0 + width
        val bRow2 = bRow1 + width
        val bRow3 = bRow2 + width
        val bRow4 = bRow3 + width
        val rawTb = sc.rawTb
        val rawTg = sc.rawTg
        val rawTr = sc.rawTr
        val rawBb = sc.rawBb
        val rawBg = sc.rawBg
        val rawBr = sc.rawBr
        var x = 0
        while (x < contentWidth) {
            rawTb[x] = median5(planar[x], planar[width + x], planar[w2 + x], planar[w3 + x], planar[w4 + x])
            rawTg[x] = median5(
                planar[plane + x],
                planar[plane + width + x],
                planar[plane + w2 + x],
                planar[plane + w3 + x],
                planar[plane + w4 + x],
            )
            rawTr[x] = median5(
                planar[plane2 + x],
                planar[plane2 + width + x],
                planar[plane2 + w2 + x],
                planar[plane2 + w3 + x],
                planar[plane2 + w4 + x],
            )
            rawBb[x] = median5(planar[bRow0 + x], planar[bRow1 + x], planar[bRow2 + x], planar[bRow3 + x], planar[bRow4 + x])
            rawBg[x] = median5(
                planar[plane + bRow0 + x],
                planar[plane + bRow1 + x],
                planar[plane + bRow2 + x],
                planar[plane + bRow3 + x],
                planar[plane + bRow4 + x],
            )
            rawBr[x] = median5(
                planar[plane2 + bRow0 + x],
                planar[plane2 + bRow1 + x],
                planar[plane2 + bRow2 + x],
                planar[plane2 + bRow3 + x],
                planar[plane2 + bRow4 + x],
            )
            x++
        }
    }

    private fun smoothBordersAndNoise(
        planar: FloatArray,
        width: Int,
        contentWidth: Int,
        height: Int,
        plane: Int,
        plane2: Int,
        sc: WordBoundsScratch,
    ): Float {
        val rawTb = sc.rawTb
        val rawTg = sc.rawTg
        val rawTr = sc.rawTr
        val rawBb = sc.rawBb
        val rawBg = sc.rawBg
        val rawBr = sc.rawBr
        val sStep = maxOf(1, contentWidth / 32)
        val sampleCount = ((contentWidth + sStep - 1) / sStep) * 2
        val globSampleB = FloatArray(sampleCount)
        val globSampleG = FloatArray(sampleCount)
        val globSampleR = FloatArray(sampleCount)
        try {
            var sIdx = 0
            var sx = 0
            while (sx < contentWidth) {
                globSampleB[sIdx] = rawTb[sx]
                globSampleG[sIdx] = rawTg[sx]
                globSampleR[sIdx] = rawTr[sx]
                sIdx++
                globSampleB[sIdx] = rawBb[sx]
                globSampleG[sIdx] = rawBg[sx]
                globSampleR[sIdx] = rawBr[sx]
                sIdx++
                sx += sStep
            }
            val globB = medianInPlace(globSampleB, sIdx)
            val globG = medianInPlace(globSampleG, sIdx)
            val globR = medianInPlace(globSampleR, sIdx)

            val bgTb = sc.bgTb
            val bgTg = sc.bgTg
            val bgTr = sc.bgTr
            val bgBb = sc.bgBb
            val bgBg = sc.bgBg
            val bgBr = sc.bgBr
            val colNoise = sc.colNoise
            val horizJitter = sc.horizJitter
            val devBuf = sc.devBuf
            val cwM1 = contentWidth - 1
            var x = 0
            while (x < contentWidth) {
                val xl = if (x > 0) x - 1 else 0
                val xr = if (x < cwM1) x + 1 else cwM1
                var tb = median3(rawTb[xl], rawTb[x], rawTb[xr])
                var tg = median3(rawTg[xl], rawTg[x], rawTg[xr])
                var tr = median3(rawTr[xl], rawTr[x], rawTr[xr])
                var bb = median3(rawBb[xl], rawBb[x], rawBb[xr])
                var bg = median3(rawBg[xl], rawBg[x], rawBg[xr])
                var br = median3(rawBr[xl], rawBr[x], rawBr[xr])
                if (maxAbs3(tb - bb, tg - bg, tr - br) > MAX_BORDER_DIFF) {
                    val dt = maxAbs3(tb - globB, tg - globG, tr - globR)
                    val db = maxAbs3(bb - globB, bg - globG, br - globR)
                    if (dt <= db) {
                        bb = tb; bg = tg; br = tr
                    } else {
                        tb = bb; tg = bg; tr = br
                    }
                }
                bgTb[x] = tb; bgTg[x] = tg; bgTr[x] = tr
                bgBb[x] = bb; bgBg[x] = bg; bgBr[x] = br

                var k = 0
                while (k <= 2) {
                    val topOff = (1 + k) * width + x
                    devBuf[k] = maxAbs3(planar[topOff] - tb, planar[plane + topOff] - tg, planar[plane2 + topOff] - tr)
                    val botOff = (height - 4 + k) * width + x
                    devBuf[3 + k] = maxAbs3(planar[botOff] - bb, planar[plane + botOff] - bg, planar[plane2 + botOff] - br)
                    k++
                }
                devBuf.sort()
                colNoise[x] = devBuf[3]

                val x2 = if (x + 3 < contentWidth) x + 3 else cwM1
                val dt3 = maxAbs3(rawTb[x] - rawTb[x2], rawTg[x] - rawTg[x2], rawTr[x] - rawTr[x2])
                val db3 = maxAbs3(rawBb[x] - rawBb[x2], rawBg[x] - rawBg[x2], rawBr[x] - rawBr[x2])
                horizJitter[x] = if (dt3 < db3) dt3 else db3
                x++
            }
            val n1 = medianInPlace(colNoise, contentWidth)
            val n2 = medianInPlace(horizJitter, contentWidth)
            return if (n1 > n2) n1 else n2
        } finally {
            globSampleB.fill(0f)
            globSampleG.fill(0f)
            globSampleR.fill(0f)
        }
    }

    private fun computeDiffAndHist(
        planar: FloatArray,
        width: Int,
        contentWidth: Int,
        height: Int,
        plane: Int,
        plane2: Int,
        coreTop: Int,
        coreBot: Int,
        lineX0: Int,
        lineX1: Int,
        sc: WordBoundsScratch,
    ): Int {
        val diff = sc.diff
        val hist = sc.hist
        val bgTb = sc.bgTb
        val bgTg = sc.bgTg
        val bgTr = sc.bgTr
        val bgBb = sc.bgBb
        val bgBg = sc.bgBg
        val bgBr = sc.bgBr
        var flat = true
        run {
            var x = 0
            while (x < contentWidth) {
                if (bgTb[x] != bgBb[x] || bgTg[x] != bgBg[x] || bgTr[x] != bgBr[x]) {
                    flat = false
                    break
                }
                x++
            }
        }
        val invHm1 = 1.0f / (height - 1)
        var coreCount = 0
        var y = 0
        if (flat) {
            while (y < height) {
                val rowDOff = y * contentWidth
                val rowPOff = y * width
                val rowP1 = plane + rowPOff
                val rowP2 = plane2 + rowPOff
                if (y in coreTop..coreBot) {
                    var x = 0
                    while (x < lineX0) {
                        diff[rowDOff + x] = pixelDiffFlat(planar[rowPOff + x], planar[rowP1 + x], planar[rowP2 + x], bgTb[x], bgTg[x], bgTr[x])
                        x++
                    }
                    while (x < lineX1) {
                        val d = pixelDiffFlat(planar[rowPOff + x], planar[rowP1 + x], planar[rowP2 + x], bgTb[x], bgTg[x], bgTr[x])
                        diff[rowDOff + x] = d
                        hist[histBucket(d)]++
                        x++
                    }
                    coreCount += (lineX1 - lineX0)
                    while (x < contentWidth) {
                        diff[rowDOff + x] = pixelDiffFlat(planar[rowPOff + x], planar[rowP1 + x], planar[rowP2 + x], bgTb[x], bgTg[x], bgTr[x])
                        x++
                    }
                } else {
                    var x = 0
                    while (x < contentWidth) {
                        diff[rowDOff + x] = pixelDiffFlat(planar[rowPOff + x], planar[rowP1 + x], planar[rowP2 + x], bgTb[x], bgTg[x], bgTr[x])
                        x++
                    }
                }
                y++
            }
        } else {
            while (y < height) {
                val t = y * invHm1
                val rowDOff = y * contentWidth
                val rowPOff = y * width
                val rowP1 = plane + rowPOff
                val rowP2 = plane2 + rowPOff
                if (y in coreTop..coreBot) {
                    var x = 0
                    while (x < lineX0) {
                        diff[rowDOff + x] = pixelDiff(
                            planar[rowPOff + x], planar[rowP1 + x], planar[rowP2 + x],
                            bgTb[x], bgTg[x], bgTr[x], bgBb[x], bgBg[x], bgBr[x], t,
                        )
                        x++
                    }
                    while (x < lineX1) {
                        val d = pixelDiff(
                            planar[rowPOff + x], planar[rowP1 + x], planar[rowP2 + x],
                            bgTb[x], bgTg[x], bgTr[x], bgBb[x], bgBg[x], bgBr[x], t,
                        )
                        diff[rowDOff + x] = d
                        hist[histBucket(d)]++
                        x++
                    }
                    coreCount += (lineX1 - lineX0)
                    while (x < contentWidth) {
                        diff[rowDOff + x] = pixelDiff(
                            planar[rowPOff + x], planar[rowP1 + x], planar[rowP2 + x],
                            bgTb[x], bgTg[x], bgTr[x], bgBb[x], bgBg[x], bgBr[x], t,
                        )
                        x++
                    }
                } else {
                    var x = 0
                    while (x < contentWidth) {
                        diff[rowDOff + x] = pixelDiff(
                            planar[rowPOff + x], planar[rowP1 + x], planar[rowP2 + x],
                            bgTb[x], bgTg[x], bgTr[x], bgBb[x], bgBg[x], bgBr[x], t,
                        )
                        x++
                    }
                }
                y++
            }
        }
        return coreCount
    }

    private fun computeRowStats(
        diff: FloatArray,
        contentWidth: Int,
        height: Int,
        lineX0: Int,
        lineX1: Int,
        inkThresh: Float,
        rowCounts: IntArray,
        rowMax: FloatArray,
        rowFullHits: IntArray,
    ) {
        var y = 0
        while (y < height) {
            var cnt = 0
            var mx = 0f
            var fullHits = 0
            val rowDOff = y * contentWidth
            var x = 0
            while (x < lineX0) {
                if (diff[rowDOff + x] >= inkThresh) fullHits++
                x++
            }
            while (x < lineX1) {
                val d = diff[rowDOff + x]
                if (d >= inkThresh) {
                    fullHits++
                    cnt++
                }
                if (d > mx) mx = d
                x++
            }
            while (x < contentWidth) {
                if (diff[rowDOff + x] >= inkThresh) fullHits++
                x++
            }
            rowCounts[y] = cnt
            rowMax[y] = mx
            rowFullHits[y] = fullHits
            y++
        }
    }

    private fun computeColStats(
        diff: FloatArray,
        contentWidth: Int,
        inkTop: Int,
        inkBot: Int,
        splitBot: Int,
        inkThresh: Float,
        colCnt: IntArray,
        colSplitCnt: IntArray,
        colMax: FloatArray,
        colSplitMax: FloatArray,
    ) {
        var y = inkTop
        while (y <= splitBot) {
            val rowDOff = y * contentWidth
            var x = 0
            while (x < contentWidth) {
                val d = diff[rowDOff + x]
                if (d >= inkThresh) {
                    colCnt[x]++
                    colSplitCnt[x]++
                }
                if (d > colMax[x]) colMax[x] = d
                if (d > colSplitMax[x]) colSplitMax[x] = d
                x++
            }
            y++
        }
        while (y <= inkBot) {
            val rowDOff = y * contentWidth
            var x = 0
            while (x < contentWidth) {
                val d = diff[rowDOff + x]
                if (d >= inkThresh) colCnt[x]++
                if (d > colMax[x]) colMax[x] = d
                x++
            }
            y++
        }
    }

    private fun resolveWordSpans(
        n: Int,
        contentWidth: Int,
        contentLimit: Double,
        stepPx: Double,
        pL: DoubleArray,
        pR: DoubleArray,
        inkH: Int,
        vStart: Double,
        vEnd: Double,
        strongThresh: Float,
        sc: WordBoundsScratch,
        splits: IntArray,
        splitHasUnderline: BooleanArray,
    ): List<RefinedWordSpan> {
        val colCnt = sc.colCnt
        val colSplitCnt = sc.colSplitCnt
        val colMax = sc.colMax
        val colSplitMax = sc.colSplitMax

        splits[0] = 0
        splits[n] = contentWidth
        for (i in 1 until n) {
            val estGap = 0.5 * (pR[i - 1] + pL[i])
            val prevSpan = maxOf(stepPx, pR[i - 1] - pL[i - 1])
            val nextSpan = maxOf(stepPx, pR[i] - pL[i])
            val sL = maxOf(
                splits[i - 1] + 1,
                floor(maxOf(pL[i - 1] + prevSpan * 0.35, estGap - 2.0 * stepPx)).toInt(),
            )
            val sR = minOf(
                contentWidth - 1,
                ceil(minOf(pR[i] - nextSpan * 0.35, estGap + 2.0 * stepPx)).toInt(),
            )
            if (sL >= sR) {
                splits[i] = estGap.roundToInt().coerceIn(splits[i - 1], contentWidth)
            } else {
                var minV = Int.MAX_VALUE
                for (x in sL..sR) {
                    if (colSplitCnt[x] < minV) minV = colSplitCnt[x]
                }
                var bestScore = Double.NEGATIVE_INFINITY
                var bestMid = estGap.roundToInt().coerceIn(sL, sR)
                var rx = sL
                while (rx <= sR) {
                    if (colSplitCnt[rx] <= minV) {
                        val r0 = rx
                        while (rx <= sR && colSplitCnt[rx] <= minV) rx++
                        val r1 = rx - 1
                        val center = 0.5 * (r0 + r1)
                        val runWidth = r1 - r0 + 1
                        val score = runWidth * 1.5 - abs(center - estGap)
                        if (score > bestScore) {
                            bestScore = score
                            bestMid = center.roundToInt()
                        }
                    } else {
                        rx++
                    }
                }
                splits[i] = bestMid.coerceIn(splits[i - 1], contentWidth)
                if (bestMid in 0 until contentWidth && colCnt[bestMid] > colSplitCnt[bestMid]) {
                    splitHasUnderline[i] = true
                }
            }
        }

        val maxIntraGap = maxOf(5, (inkH * 0.24).roundToInt())
        val hPad = 1.0
        val out = ArrayList<RefinedWordSpan>(n)
        for (i in 0 until n) {
            var lo = splits[i]
            var hi = splits[i + 1]
            if (i == 0) lo = maxOf(lo, floor(pL[0] - 3.0 * stepPx).toInt())
            if (i == n - 1) hi = minOf(hi, ceil(pR[n - 1] + 2.5 * stepPx).toInt())
            if (hi <= lo) {
                val start = (pL[i] / contentLimit).coerceIn(0.0, 1.0)
                val end = (pR[i] / contentLimit).coerceIn(start, 1.0)
                out += RefinedWordSpan(start, end, vStart, vEnd)
                continue
            }

            val useBodyLeft = splitHasUnderline[i]
            val useBodyRight = splitHasUnderline[i + 1]
            val seedBody = useBodyLeft || useBodyRight
            val seedL = maxOf(lo, floor(pL[i] - 0.5 * stepPx).toInt())
            val seedR = minOf(hi, ceil(pR[i] + 0.5 * stepPx).toInt())
            var sFirst = -1
            var sLast = -1
            for (x in seedL until seedR) {
                if (isActiveCol(colCnt, colSplitCnt, colMax, colSplitMax, x, seedBody, strongThresh)) {
                    if (sFirst < 0) sFirst = x
                    sLast = x
                }
            }
            if (sFirst < 0) {
                for (x in lo until hi) {
                    if (isActiveCol(colCnt, colSplitCnt, colMax, colSplitMax, x, false, strongThresh)) {
                        if (sFirst < 0) sFirst = x
                        sLast = x
                    }
                }
            }
            if (sFirst < 0) {
                val start = (pL[i] / contentLimit).coerceIn(0.0, 1.0)
                val end = (pR[i] / contentLimit).coerceIn(start, 1.0)
                out += RefinedWordSpan(start, end, vStart, vEnd)
                continue
            }

            var wl = sFirst
            var gap = 0
            for (x in (wl - 1) downTo lo) {
                if (isActiveCol(colCnt, colSplitCnt, colMax, colSplitMax, x, useBodyLeft, strongThresh)) {
                    wl = x
                    gap = 0
                } else if (++gap > maxIntraGap) {
                    break
                }
            }

            var wr = sLast
            gap = 0
            for (x in (wr + 1) until hi) {
                if (isActiveCol(colCnt, colSplitCnt, colMax, colSplitMax, x, useBodyRight, strongThresh)) {
                    wr = x
                    gap = 0
                } else if (++gap > maxIntraGap) {
                    break
                }
            }

            val fl = maxOf(splits[i].toDouble(), wl - hPad)
            val fr = minOf(splits[i + 1].toDouble(), wr + 1.0 + hPad)
            val hStart = (fl / contentLimit).coerceIn(0.0, 1.0)
            val hEnd = (fr / contentLimit).coerceIn(hStart, 1.0)
            out += RefinedWordSpan(hStart, hEnd, vStart, vEnd)
        }
        return out
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun isActiveCol(
        colCnt: IntArray,
        colSplitCnt: IntArray,
        colMax: FloatArray,
        colSplitMax: FloatArray,
        x: Int,
        bodyOnly: Boolean,
        strongThresh: Float,
    ): Boolean = if (bodyOnly) {
        colSplitCnt[x] >= 2 || (colSplitCnt[x] >= 1 && colSplitMax[x] >= strongThresh)
    } else {
        colCnt[x] >= 2 || (colCnt[x] >= 1 && colMax[x] >= strongThresh)
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun histBucket(d: Float): Int =
        if (d >= 0f && d < 2.02f) {
            val b = (d * 50f).toInt()
            if (b > 100) 100 else b
        } else if (d.isFinite() && d > 0f) {
            100
        } else {
            0
        }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun pixelDiffFlat(pb: Float, pg: Float, pr: Float, tb: Float, tg: Float, tr: Float): Float {
        var db = pb - tb; if (db < 0f) db = -db
        var dg = pg - tg; if (dg < 0f) dg = -dg
        var dr = pr - tr; if (dr < 0f) dr = -dr
        var m = if (db > dg) db else dg
        if (dr > m) m = dr
        return m
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun pixelDiff(
        pb: Float,
        pg: Float,
        pr: Float,
        tb: Float,
        tg: Float,
        tr: Float,
        bb: Float,
        bg: Float,
        br: Float,
        t: Float,
    ): Float {
        var db = pb - (tb + (bb - tb) * t); if (db < 0f) db = -db
        var dg = pg - (tg + (bg - tg) * t); if (dg < 0f) dg = -dg
        var dr = pr - (tr + (br - tr) * t); if (dr < 0f) dr = -dr
        var m = if (db > dg) db else dg
        if (dr > m) m = dr
        return m
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun maxAbs3(a: Float, b: Float, c: Float): Float {
        val aa = if (a < 0f) -a else a
        val ab = if (b < 0f) -b else b
        val ac = if (c < 0f) -c else c
        val m = if (aa > ab) aa else ab
        return if (ac > m) ac else m
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun median3(a: Float, b: Float, c: Float): Float {
        var x = a
        var y = b
        var z = c
        if (x > y) {
            val t = x
            x = y
            y = t
        }
        if (y > z) {
            y = z
        }
        if (x > y) {
            y = x
        }
        return y
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun median5(a: Float, b: Float, c: Float, d: Float, e: Float): Float {
        var x0 = a
        var x1 = b
        var x2 = c
        var x3 = d
        var x4 = e
        if (x0 > x1) { val t = x0; x0 = x1; x1 = t }
        if (x3 > x4) { val t = x3; x3 = x4; x4 = t }
        if (x0 > x3) {
            val t0 = x0; x0 = x3; x3 = t0
            val t1 = x1; x1 = x4; x4 = t1
        }
        if (x2 > x1) { val t = x2; x2 = x1; x1 = t }
        if (x3 > x1) {
            return if (x2 < x3) (if (x1 < x3) x1 else x3) else (if (x2 < x4) x2 else x4)
        }
        return if (x4 < x2) (if (x2 < x4) x2 else x4) else (if (x1 < x4) x1 else x4)
    }

    // Mutates `values` in place; callers must scrub the array before returning.
    private fun medianInPlace(values: FloatArray, count: Int): Float {
        if (count <= 0) return 0f
        values.sort(0, count)
        return values[count / 2]
    }
}
