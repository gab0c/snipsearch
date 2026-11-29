package com.snipsearch.textsuite

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import com.snipsearch.extraction.PixelRegion
import kotlin.math.abs

internal data class IndependentWordRef(
    val wordId: String,
    val text: String,
    val bounds: PixelRegion,
    val inkedCoords: IntArray, // packed (x shl 16) or y relative to scene
)

internal data class GeometryOracleCheckResult(
    val passed: Boolean,
    val checkedWords: Int,
    val minCoverage: Double,
    val maxBorderSlackPx: Int,
    val occludedExcluded: Boolean,
    val swapNegativeCaught: Boolean,
    val failureReason: String? = null,
)

/**
 * Builds the 6-case geometry oracle fixture and verifies every word's [GroundTruthWord.inkBounds]
 * individually against an independent [ForegroundColorSpan] + [PorterDuff.Mode.CLEAR] pixel reference.
 */
internal object GeometryOracleVerifier {
    fun runSelfCheck(): GeometryOracleCheckResult {
        val width = 760
        val height = 1120
        val recorder = TextLayoutRecorder(
            width = width,
            height = height,
            id = "geometry_oracle_self_check",
            title = "Geometry Oracle 7-Case Acceptance",
            category = FixtureCategory.MULTILINGUAL_TYPOGRAPHY,
            darkMode = false,
        )
        recorder.fillSolid(Color.WHITE)

        val blocks = mutableListOf<OracleBlockSpec>()

        fun addBlock(
            text: String,
            x: Float,
            y: Float,
            maxWidth: Int,
            size: Float,
            typeface: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
            rotationDeg: Float = 0f,
            clipRect: RectF? = null,
        ) {
            val drawOrder = blocks.size
            recorder.drawTextBlock(
                text = text,
                x = x,
                y = y,
                maxWidth = maxWidth,
                textSizePx = size,
                color = Color.BLACK,
                regionId = "oracle_$drawOrder",
                role = RegionRole.ARTICLE_BODY,
                typeface = typeface,
                rotationDeg = rotationDeg,
                pivotX = x,
                pivotY = y,
                clipRect = clipRect,
            )
            blocks += OracleBlockSpec(drawOrder, text, x, y, maxWidth, size, typeface, rotationDeg, clipRect)
        }

        // Case 1: Combining mark & ligature
        addBlock("office cafe\u0301", 40f, 50f, 680, 48f)
        // Case 2: Italic overhang
        addBlock("tall fly", 40f, 150f, 680, 56f, Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC))
        // Case 3: Rotated word (-12 deg)
        addBlock("Rotated", 120f, 340f, 500, 44f, rotationDeg = -12f)
        // Case 4: Wrapped mixed-direction LTR+RTL line
        addBlock("Price 100 \u05E9\u05DC\u05D5\u05DD world", 40f, 430f, 250, 42f)
        // Case 5: Edge-clipped word
        addBlock("ClippedEdge", 580f, 600f, 400, 46f, clipRect = RectF(0f, 0f, 700f, 1120f))
        // Case 6: Long unspaced URL/token forced to wrap across two visual lines
        addBlock("https://example.org/archive/2026/release", 40f, 700f, 340, 38f)
        // Case 7: Occluded bottom word (completely covered by opaque sheet drawn later)
        addBlock("OccludedBottom", 40f, 990f, 600, 44f)
        val sheetRect = RectF(0f, 940f, 760f, 1120f)
        recorder.drawRect(sheetRect.left, sheetRect.top, sheetRect.right, sheetRect.bottom, Color.LTGRAY, occludePriorText = true)

        val rendered = recorder.build()
        try {
            val spec = rendered.spec
            val refs = measureIndependentRefs(width, height, blocks, listOf(6 to sheetRect))
            val wrappedFrags = spec.words.filter { it.regionId == "oracle_5" }
            val check = verifyWordsMatchRefs(spec.words, refs)

            val occludedExcluded = spec.words.none { it.text == "OccludedBottom" } &&
                "OccludedBottom" !in refs.map { it.text }
            val wrappedSplitOk = wrappedFrags.size >= 2 &&
                wrappedFrags.map { it.lineId }.distinct().size >= 2 &&
                wrappedFrags.joinToString("") { it.text } == "https://example.org/archive/2026/release"

            // Negative test: swap two visible words' inkBounds while union remains identical.
            val swapCaught = if (spec.words.size >= 2) {
                val swapped = spec.words.toMutableList()
                val a = swapped[0]
                val b = swapped[1]
                swapped[0] = a.copy(inkBounds = b.inkBounds)
                swapped[1] = b.copy(inkBounds = a.inkBounds)
                !verifyWordsMatchRefs(swapped, refs).passed
            } else {
                false
            }

            val allOk = check.passed && occludedExcluded && swapCaught && wrappedSplitOk
            val reason = when {
                !check.passed -> check.failureReason
                !wrappedSplitOk -> "Long wrapped token did not split into per-line fragments: ${wrappedFrags.map { it.text }}"
                !occludedExcluded -> "Occluded word was not excluded"
                !swapCaught -> "Swapped word bounds were not caught"
                else -> null
            }
            return check.copy(
                passed = allOk,
                occludedExcluded = occludedExcluded,
                swapNegativeCaught = swapCaught,
                failureReason = reason,
            )
        } finally {
            rendered.close()
        }
    }

    internal fun verifyWordsMatchRefs(
        words: List<GroundTruthWord>,
        refs: List<IndependentWordRef>,
    ): GeometryOracleCheckResult {
        if (words.size != refs.size) {
            return GeometryOracleCheckResult(
                passed = false,
                checkedWords = words.size,
                minCoverage = 0.0,
                maxBorderSlackPx = Int.MAX_VALUE,
                occludedExcluded = false,
                swapNegativeCaught = false,
                failureReason = "Word count mismatch: gt=${words.size}, refs=${refs.size}",
            )
        }
        val refById = refs.associateBy { it.wordId }
        var minCoverage = 1.0
        var maxSlack = 0
        for (word in words) {
            val ref = refById[word.id]
                ?: return GeometryOracleCheckResult(
                    passed = false,
                    checkedWords = words.size,
                    minCoverage = 0.0,
                    maxBorderSlackPx = Int.MAX_VALUE,
                    occludedExcluded = false,
                    swapNegativeCaught = false,
                    failureReason = "Missing independent ref for ${word.id}",
                )
            val totalPixels = ref.inkedCoords.size
            if (totalPixels == 0) continue
            var covered = 0
            val b = word.inkBounds
            for (packed in ref.inkedCoords) {
                val px = packed ushr 16
                val py = packed and 0xffff
                if (px in b.left until b.right && py in b.top until b.bottom) {
                    covered++
                }
            }
            val coverage = covered.toDouble() / totalPixels
            minCoverage = minOf(minCoverage, coverage)
            val slack = maxOf(
                abs(b.left - ref.bounds.left),
                abs(b.top - ref.bounds.top),
                abs(b.right - ref.bounds.right),
                abs(b.bottom - ref.bounds.bottom),
            )
            maxSlack = maxOf(maxSlack, slack)
            if (coverage < 0.98 || slack > 1) {
                return GeometryOracleCheckResult(
                    passed = false,
                    checkedWords = words.size,
                    minCoverage = minCoverage,
                    maxBorderSlackPx = maxSlack,
                    occludedExcluded = false,
                    swapNegativeCaught = false,
                    failureReason = "Word ${word.id} ('${word.text}') failed: cov=$coverage slack=$slack gt=${word.inkBounds} ref=${ref.bounds}",
                )
            }
        }
        return GeometryOracleCheckResult(
            passed = true,
            checkedWords = words.size,
            minCoverage = minCoverage,
            maxBorderSlackPx = maxSlack,
            occludedExcluded = true,
            swapNegativeCaught = true,
        )
    }

    private fun measureIndependentRefs(
        width: Int,
        height: Int,
        blocks: List<OracleBlockSpec>,
        occlusions: List<Pair<Int, RectF>>,
    ): List<IndependentWordRef> {
        val wordPattern = Regex("\\S+")
        val clearPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        val refs = mutableListOf<IndependentWordRef>()

        for ((blockIndex, block) in blocks.withIndex()) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = block.size
                color = Color.BLACK
                typeface = block.typeface
                textLocale = java.util.Locale.US
            }
            val layout = StaticLayout.Builder.obtain(block.text, 0, block.text.length, paint, block.maxWidth)
                .setLineSpacing(0f, 1.15f)
                .setIncludePad(false)
                .build()
            val matrix = Matrix().apply {
                postTranslate(block.x, block.y)
                if (block.rotationDeg != 0f) postRotate(block.rotationDeg, block.x, block.y)
            }
            val perLine = TextLayoutRecorder.splitBlockTokensByVisualLine(block.text, layout)
            val laterOcc = occlusions.filter { it.first >= block.drawOrder }.map { it.second }

            for ((lineIdx, tokens) in perLine) {
                val lineId = "geometry_oracle_self_check_b${blockIndex}_l$lineIdx"
                var visIdx = 0
                for (tok in tokens) {
                    val start = tok.start
                    val end = tok.end
                    val spannable = SpannableString(block.text).apply {
                        if (start > 0) {
                            setSpan(ForegroundColorSpan(Color.TRANSPARENT), 0, start, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        setSpan(ForegroundColorSpan(Color.BLACK), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        if (end < block.text.length) {
                            setSpan(ForegroundColorSpan(Color.TRANSPARENT), end, block.text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                    val spanLayout = StaticLayout.Builder.obtain(spannable, 0, spannable.length, paint, block.maxWidth)
                        .setLineSpacing(0f, 1.15f)
                        .setIncludePad(false)
                        .build()

                    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    val pixels = IntArray(width * height)
                    try {
                        val c = Canvas(bmp)
                        c.save()
                        block.clipRect?.let { c.clipRect(it) }
                        c.concat(matrix)
                        spanLayout.draw(c)
                        c.restore()

                        var unoccluded = 0
                        if (laterOcc.isNotEmpty()) {
                            bmp.getPixels(pixels, 0, width, 0, 0, width, height)
                            for (px in pixels) if ((px ushr 24) >= 16) unoccluded++
                            for (occ in laterOcc) c.drawRect(occ, clearPaint)
                        }
                        bmp.getPixels(pixels, 0, width, 0, 0, width, height)
                        val coords = mutableListOf<Int>()
                        var minX = width
                        var minY = height
                        var maxX = -1
                        var maxY = -1
                        for (py in 0 until height) {
                            val rowOff = py * width
                            for (px in 0 until width) {
                                if ((pixels[rowOff + px] ushr 24) >= 16) {
                                    coords += (px shl 16) or py
                                    if (px < minX) minX = px
                                    if (px > maxX) maxX = px
                                    if (py < minY) minY = py
                                    if (py > maxY) maxY = py
                                }
                            }
                        }
                        if (coords.isNotEmpty() && !(laterOcc.isNotEmpty() && unoccluded > 0 && coords.size * 20 < unoccluded)) {
                            refs += IndependentWordRef(
                                wordId = "${lineId}_w${visIdx++}",
                                text = tok.text,
                                bounds = PixelRegion(minX, minY, maxX + 1, maxY + 1),
                                inkedCoords = coords.toIntArray(),
                            )
                        }
                    } finally {
                        pixels.fill(0)
                        bmp.eraseColor(Color.TRANSPARENT)
                        bmp.recycle()
                    }
                }
            }
        }
        return refs
    }

    private data class OracleBlockSpec(
        val drawOrder: Int,
        val text: String,
        val x: Float,
        val y: Float,
        val maxWidth: Int,
        val size: Float,
        val typeface: Typeface,
        val rotationDeg: Float,
        val clipRect: RectF?,
    )
}
