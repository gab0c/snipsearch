package com.snipsearch.textsuite

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.PixelRegion
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Deterministic RAM-only canvas renderer and geometry oracle.
 *
 * Scene rendering and per-word ink measurement share the exact same [StaticLayout], [Matrix],
 * and [clipRect] inputs. Later opaque occlusions are subtracted from earlier text masks with
 * [PorterDuff.Mode.CLEAR] so occluded words are excluded and partially occluded words tighten.
 */
internal class TextLayoutRecorder(
    private val width: Int,
    private val height: Int,
    private val id: String,
    private val title: String,
    private val category: FixtureCategory,
    private val darkMode: Boolean,
    private val density: Float = TextSuiteVersions.PINNED_DENSITY,
    private val fontScale: Float = 1.0f,
) {
    private val bitmap: Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val canvas: Canvas = Canvas(bitmap)
    private val clearPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }

    private var drawCounter = 0
    private val blockDraws = mutableListOf<RecordedTextBlock>()
    private val occlusions = mutableListOf<RecordedOcclusion>()
    private val regionOrder = linkedSetOf<String>()
    private val nonTextZones = mutableListOf<NonTextZone>()
    private val columnGutters = mutableListOf<ColumnGutter>()
    private val assistBlocks = mutableListOf<AssistTextBlock>()
    private val assistCases = mutableListOf<AssistCorrectionCase>()
    private val expectedEntities = mutableListOf<DetectedEntity>()
    private val forbiddenEntities = mutableListOf<DetectedEntity>()
    private val qrChecks = mutableListOf<QrRegionCheck>()
    private val gestureCases = mutableListOf<GestureCase>()
    private val cropChecks = mutableListOf<CropCheck>()

    fun fillSolid(color: Int) {
        canvas.drawColor(color)
    }

    fun fillGradient(left: Float, top: Float, right: Float, bottom: Float, colors: IntArray, horizontal: Boolean = false) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                left,
                top,
                if (horizontal) right else left,
                if (horizontal) top else bottom,
                colors,
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(left, top, right, bottom, paint)
    }

    fun drawCard(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        fillColor: Int,
        radius: Float = 24f,
        strokeColor: Int? = null,
        strokeWidth: Float = 2f,
        occludePriorText: Boolean = false,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = fillColor
        }
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
        if (strokeColor != null) {
            paint.style = Paint.Style.STROKE
            paint.color = strokeColor
            paint.strokeWidth = strokeWidth
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
        }
        if (occludePriorText) {
            recordOcclusion(RectF(left, top, right, bottom))
        }
    }

    fun drawRect(left: Float, top: Float, right: Float, bottom: Float, color: Int, occludePriorText: Boolean = false) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = color
        }
        canvas.drawRect(left, top, right, bottom, paint)
        if (occludePriorText) {
            recordOcclusion(RectF(left, top, right, bottom))
        }
    }

    fun drawDivider(left: Float, y: Float, right: Float, color: Int, thickness: Float = 2f) {
        val paint = Paint().apply {
            this.color = color
            strokeWidth = thickness
        }
        canvas.drawLine(left, y, right, y, paint)
    }

    fun drawTexturedPanel(left: Float, top: Float, right: Float, bottom: Float, seed: Int, darkBase: Boolean) {
        val rng = Random(seed)
        val base = if (darkBase) Color.rgb(34, 42, 54) else Color.rgb(212, 224, 236)
        fillGradient(
            left, top, right, bottom,
            intArrayOf(
                base,
                if (darkBase) Color.rgb(66, 48, 72) else Color.rgb(176, 198, 220),
                if (darkBase) Color.rgb(26, 62, 64) else Color.rgb(228, 210, 192),
            ),
            horizontal = true,
        )
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        repeat(28) {
            p.color = Color.argb(
                rng.nextInt(32, 96),
                rng.nextInt(40, 235),
                rng.nextInt(40, 235),
                rng.nextInt(40, 235),
            )
            val cx = left + rng.nextFloat() * (right - left)
            val cy = top + rng.nextFloat() * (bottom - top)
            val r = rng.nextFloat() * 72f + 14f
            canvas.drawCircle(cx, cy, r, p)
        }
        repeat(16) {
            p.color = Color.argb(rng.nextInt(30, 80), 255, 255, 255)
            p.strokeWidth = rng.nextFloat() * 4f + 1.5f
            val x0 = left + rng.nextFloat() * (right - left)
            val y0 = top + rng.nextFloat() * (bottom - top)
            val x1 = x0 + rng.nextFloat() * 140f - 70f
            val y1 = y0 + rng.nextFloat() * 90f - 45f
            canvas.drawLine(x0, y0, x1, y1, p)
        }
        canvas.restore()
    }

    fun drawBarcode(
        left: Int,
        top: Int,
        reqWidth: Int,
        reqHeight: Int,
        value: String,
        format: BarcodeFormat,
        expectedKind: EntityKindForCode,
        padding: Int = 12,
    ) {
        val bg = Paint().apply { color = Color.WHITE }
        canvas.drawRect(
            (left - padding).toFloat(),
            (top - padding).toFloat(),
            (left + reqWidth + padding).toFloat(),
            (top + reqHeight + padding).toFloat(),
            bg,
        )
        val matrix = MultiFormatWriter().encode(value, format, reqWidth, reqHeight)
        val codeBmp = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
        val row = IntArray(matrix.width)
        try {
            for (y in 0 until matrix.height) {
                for (x in 0 until matrix.width) {
                    row[x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
                }
                codeBmp.setPixels(row, 0, matrix.width, 0, y, matrix.width, 1)
            }
            canvas.drawBitmap(codeBmp, left.toFloat(), top.toFloat(), null)
        } finally {
            row.fill(0)
            codeBmp.eraseColor(Color.TRANSPARENT)
            codeBmp.recycle()
        }
        val zone = PixelRegion(
            max(0, left - padding),
            max(0, top - padding),
            min(width, left + matrix.width + padding),
            min(height, top + matrix.height + padding),
        )
        addNonTextZone("${expectedKind.name.lowercase()}_$value", expectedKind.label, zone)
        val kind = when (expectedKind) {
            EntityKindForCode.QR -> com.snipsearch.extraction.EntityKind.QR_CODE
            EntityKindForCode.BARCODE -> com.snipsearch.extraction.EntityKind.BARCODE
        }
        qrChecks += QrRegionCheck("${expectedKind.name.lowercase()}_check_${qrChecks.size}", zone, kind, value)
    }

    enum class EntityKindForCode(val label: String) {
        QR("qr_code"),
        BARCODE("barcode"),
    }

    fun drawToggle(cx: Float, cy: Float, checked: Boolean, trackColor: Int, thumbColor: Int, id: String) {
        val halfW = 38f
        val halfH = 22f
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trackColor }
        canvas.drawRoundRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH, halfH, halfH, p)
        p.color = thumbColor
        val tx = if (checked) cx + 16f else cx - 16f
        canvas.drawCircle(tx, cy, 16f, p)
        addNonTextZone(id, "toggle", PixelRegion((cx - halfW).toInt() - 4, (cy - halfH).toInt() - 4, (cx + halfW).toInt() + 4, (cy + halfH).toInt() + 4))
    }

    fun drawCheckbox(cx: Float, cy: Float, size: Float, checked: Boolean, strokeColor: Int, fillColor: Int, id: String) {
        val half = size / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (checked) {
            p.style = Paint.Style.FILL
            p.color = fillColor
            canvas.drawRoundRect(cx - half, cy - half, cx + half, cy + half, 6f, 6f, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 4.5f
            p.color = Color.WHITE
            canvas.drawLine(cx - half * 0.45f, cy, cx - half * 0.1f, cy + half * 0.35f, p)
            canvas.drawLine(cx - half * 0.1f, cy + half * 0.35f, cx + half * 0.45f, cy - half * 0.35f, p)
        } else {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 4f
            p.color = strokeColor
            canvas.drawRoundRect(cx - half, cy - half, cx + half, cy + half, 6f, 6f, p)
        }
        addNonTextZone(id, "checkbox", PixelRegion((cx - half).toInt() - 4, (cy - half).toInt() - 4, (cx + half).toInt() + 4, (cy + half).toInt() + 4))
    }

    fun drawIcon(kind: IconKind, cx: Float, cy: Float, radius: Float, color: Int, id: String) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = max(3.5f, radius * 0.18f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        when (kind) {
            IconKind.BACK_ARROW -> {
                canvas.drawLine(cx + radius * 0.6f, cy, cx - radius * 0.6f, cy, p)
                canvas.drawLine(cx - radius * 0.6f, cy, cx - radius * 0.05f, cy - radius * 0.55f, p)
                canvas.drawLine(cx - radius * 0.6f, cy, cx - radius * 0.05f, cy + radius * 0.55f, p)
            }
            IconKind.CHEVRON_RIGHT -> {
                canvas.drawLine(cx - radius * 0.25f, cy - radius * 0.5f, cx + radius * 0.35f, cy, p)
                canvas.drawLine(cx + radius * 0.35f, cy, cx - radius * 0.25f, cy + radius * 0.5f, p)
            }
            IconKind.CLOSE_X -> {
                canvas.drawCircle(cx, cy, radius, p)
                val d = radius * 0.42f
                canvas.drawLine(cx - d, cy - d, cx + d, cy + d, p)
                canvas.drawLine(cx + d, cy - d, cx - d, cy + d, p)
            }
            IconKind.INFO_CIRCLE -> {
                canvas.drawCircle(cx, cy, radius, p)
                canvas.drawLine(cx, cy - radius * 0.1f, cx, cy + radius * 0.45f, p)
                p.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy - radius * 0.42f, radius * 0.12f, p)
            }
            IconKind.SEARCH_LENS -> {
                val r = radius * 0.55f
                canvas.drawCircle(cx - radius * 0.15f, cy - radius * 0.15f, r, p)
                canvas.drawLine(cx + radius * 0.22f, cy + radius * 0.22f, cx + radius * 0.7f, cy + radius * 0.7f, p)
            }
            IconKind.GEAR -> {
                canvas.drawCircle(cx, cy, radius * 0.45f, p)
                for (i in 0 until 8) {
                    val angle = i * Math.PI / 4.0
                    val x0 = cx + (radius * 0.62f * kotlin.math.cos(angle)).toFloat()
                    val y0 = cy + (radius * 0.62f * kotlin.math.sin(angle)).toFloat()
                    val x1 = cx + (radius * 0.92f * kotlin.math.cos(angle)).toFloat()
                    val y1 = cy + (radius * 0.92f * kotlin.math.sin(angle)).toFloat()
                    canvas.drawLine(x0, y0, x1, y1, p)
                }
            }
            IconKind.HAMBURGER -> {
                val w = radius * 0.75f
                canvas.drawLine(cx - w, cy - radius * 0.45f, cx + w, cy - radius * 0.45f, p)
                canvas.drawLine(cx - w, cy, cx + w, cy, p)
                canvas.drawLine(cx - w, cy + radius * 0.45f, cx + w, cy + radius * 0.45f, p)
            }
            IconKind.DOTS_GRID -> {
                p.style = Paint.Style.FILL
                val step = radius * 0.55f
                for (gx in -1..1) for (gy in -1..1) {
                    canvas.drawCircle(cx + gx * step, cy + gy * step, max(3f, radius * 0.14f), p)
                }
            }
        }
        val pad = ceil(radius + p.strokeWidth + 4f).toInt()
        addNonTextZone(id, kind.name.lowercase(), PixelRegion(cx.toInt() - pad, cy.toInt() - pad, cx.toInt() + pad, cy.toInt() + pad))
    }

    enum class IconKind {
        BACK_ARROW, CHEVRON_RIGHT, CLOSE_X, INFO_CIRCLE, SEARCH_LENS, GEAR, HAMBURGER, DOTS_GRID
    }

    fun recordOcclusion(rect: RectF) {
        val clipped = RectF(
            rect.left.coerceIn(0f, width.toFloat()),
            rect.top.coerceIn(0f, height.toFloat()),
            rect.right.coerceIn(0f, width.toFloat()),
            rect.bottom.coerceIn(0f, height.toFloat()),
        )
        if (!clipped.isEmpty) {
            occlusions += RecordedOcclusion(drawCounter++, clipped)
        }
    }

    fun drawTextBlock(
        text: String,
        x: Float,
        y: Float,
        maxWidth: Int,
        textSizePx: Float,
        color: Int,
        regionId: String,
        role: RegionRole,
        columnIndex: Int = 0,
        typeface: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
        alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
        lineSpacingMult: Float = 1.15f,
        rotationDeg: Float = 0f,
        pivotX: Float = x,
        pivotY: Float = y,
        clipRect: RectF? = null,
        underlineColor: Int? = null,
        dropShadowColor: Int? = null,
        dropShadowOffset: Float = 3f,
    ): PixelRegion {
        regionOrder += regionId
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.textSize = textSizePx
            this.color = color
            this.typeface = typeface
            this.textLocale = java.util.Locale.US
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, maxWidth.coerceAtLeast(1))
            .setAlignment(alignment)
            .setLineSpacing(0f, lineSpacingMult)
            .setIncludePad(false)
            .build()

        val matrix = Matrix().apply {
            postTranslate(x, y)
            if (rotationDeg != 0f) {
                postRotate(rotationDeg, pivotX, pivotY)
            }
        }
        val copyClip = clipRect?.let { RectF(it) }

        canvas.save()
        if (copyClip != null) canvas.clipRect(copyClip)
        if (dropShadowColor != null) {
            val shadowPaint = TextPaint(paint).apply { this.color = dropShadowColor }
            val shadowLayout = StaticLayout.Builder.obtain(text, 0, text.length, shadowPaint, maxWidth.coerceAtLeast(1))
                .setAlignment(alignment)
                .setLineSpacing(0f, lineSpacingMult)
                .setIncludePad(false)
                .build()
            val shadowMatrix = Matrix(matrix).apply { postTranslate(dropShadowOffset, dropShadowOffset) }
            canvas.save()
            canvas.concat(shadowMatrix)
            shadowLayout.draw(canvas)
            canvas.restore()
        }
        canvas.save()
        canvas.concat(matrix)
        layout.draw(canvas)
        if (underlineColor != null) {
            val uPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = underlineColor
                this.strokeWidth = max(2f, textSizePx * 0.06f)
            }
            for (line in 0 until layout.lineCount) {
                val uy = layout.getLineBaseline(line) + max(3f, textSizePx * 0.14f)
                canvas.drawLine(layout.getLineLeft(line), uy, layout.getLineRight(line), uy, uPaint)
            }
        }
        canvas.restore()
        canvas.restore()

        val blockIdx = drawCounter++
        blockDraws += RecordedTextBlock(
            drawOrder = blockIdx,
            text = text,
            paint = paint,
            layout = layout,
            maxWidth = maxWidth.coerceAtLeast(1),
            alignment = alignment,
            lineSpacingMult = lineSpacingMult,
            matrix = matrix,
            clipRect = copyClip,
            regionId = regionId,
            role = role,
            columnIndex = columnIndex,
        )

        val localBox = RectF(0f, 0f, layout.width.toFloat(), layout.height.toFloat())
        val mapped = RectF()
        matrix.mapRect(mapped, localBox)
        copyClip?.let { mapped.intersect(it) }
        return PixelRegion(
            floor(mapped.left).toInt().coerceIn(0, width),
            floor(mapped.top).toInt().coerceIn(0, height),
            ceil(mapped.right).toInt().coerceIn(0, width),
            ceil(mapped.bottom).toInt().coerceIn(0, height),
        )
    }

    fun addNonTextZone(id: String, label: String, bounds: PixelRegion) {
        val clamped = bounds.intersection(PixelRegion(0, 0, width, height)) ?: return
        nonTextZones += NonTextZone(id, label, clamped)
    }

    fun addColumnGutter(id: String, leftColRightX: Int, rightColLeftX: Int, topY: Int, bottomY: Int) {
        columnGutters += ColumnGutter(id, leftColRightX, rightColLeftX, topY, bottomY)
    }

    fun addAssistBlock(block: AssistTextBlock) {
        assistBlocks += block
    }

    fun addAssistCorrectionCase(case: AssistCorrectionCase) {
        assistCases += case
    }

    fun addExpectedEntities(vararg entities: DetectedEntity) {
        expectedEntities += entities
    }

    fun addForbiddenEntities(vararg entities: DetectedEntity) {
        forbiddenEntities += entities
    }

    fun addGestureCase(case: GestureCase) {
        gestureCases += case
    }

    fun addCropCheck(check: CropCheck) {
        cropChecks += check
    }

    /**
     * Finalizes the ground-truth word/line lists (applying visibility and occlusion exclusion) and
     * computes [RenderedFixture.inputBitmapSha256] without modifying the scene bitmap.
     */
    fun build(postBuild: ((TextFixtureSpec) -> TextFixtureSpec)? = null): RenderedFixture {
        val canvasRect = PixelRegion(0, 0, width, height)
        val gtWords = mutableListOf<GroundTruthWord>()
        val gtLines = mutableListOf<GroundTruthLine>()
        var gtWordOrder = 0
        var gtLineOrder = 0

        for ((blockIndex, block) in blockDraws.withIndex()) {
            val activeOcclusions = occlusions.filter { it.drawOrder > block.drawOrder }.map { it.rect }
            val perLineTokens = splitBlockTokensByVisualLine(block.text, block.layout)

            for ((layoutLineIdx, lineTokens) in perLineTokens) {
                val visibleWordsInLine = mutableListOf<GroundTruthWord>()
                val lineId = "${id}_b${blockIndex}_l$layoutLineIdx"
                val prevLineMaxY = if (layoutLineIdx > 0) {
                    val prevDescBottom = (block.layout.getLineBaseline(layoutLineIdx - 1) + block.layout.getLineDescent(layoutLineIdx - 1)).toFloat()
                    val currAscTop = (block.layout.getLineBaseline(layoutLineIdx) + block.layout.getLineAscent(layoutLineIdx)).toFloat()
                    0.5f * (prevDescBottom + currAscTop)
                } else {
                    Float.NEGATIVE_INFINITY
                }
                val nextLineMinY = if (layoutLineIdx < block.layout.lineCount - 1) {
                    val currDescBottom = (block.layout.getLineBaseline(layoutLineIdx) + block.layout.getLineDescent(layoutLineIdx)).toFloat()
                    val nextAscTop = (block.layout.getLineBaseline(layoutLineIdx + 1) + block.layout.getLineAscent(layoutLineIdx + 1)).toFloat()
                    0.5f * (currDescBottom + nextAscTop)
                } else {
                    Float.POSITIVE_INFINITY
                }
                val tokenLocalBounds = lineTokens.map { tok ->
                    selectionBoundsLocal(block.layout, tok.start, tok.end)
                }
                val tokenSelectionBounds = tokenLocalBounds.map { local ->
                    RectF().also { block.matrix.mapRect(it, local) }
                }

                lineTokens.forEachIndexed { tokIdx, tok ->
                    val wordStart = tok.start
                    val wordEnd = tok.end
                    val wordText = tok.text
                    val localSel = tokenLocalBounds[tokIdx]
                    val selScene = tokenSelectionBounds[tokIdx]
                    val prevLocal = tokenLocalBounds.getOrNull(tokIdx - 1)
                    val nextLocal = tokenLocalBounds.getOrNull(tokIdx + 1)

                    val measured = measureRecorderWordInk(
                        block = block,
                        wordStart = wordStart,
                        wordEnd = wordEnd,
                        localSel = localSel,
                        prevLocal = prevLocal,
                        nextLocal = nextLocal,
                        prevLineMaxY = prevLineMaxY,
                        nextLineMinY = nextLineMinY,
                        activeOcclusions = activeOcclusions,
                    )
                    if (measured.occluded || measured.inkBounds == null) {
                        return@forEachIndexed
                    }

                    val targetRectF = RectF(selScene)
                    block.clipRect?.let { targetRectF.intersect(it) }
                    var targetRegion = PixelRegion(
                        floor(targetRectF.left).toInt().coerceIn(0, width),
                        floor(targetRectF.top).toInt().coerceIn(0, height),
                        ceil(targetRectF.right).toInt().coerceIn(0, width),
                        ceil(targetRectF.bottom).toInt().coerceIn(0, height),
                    ).intersection(canvasRect) ?: measured.inkBounds

                    // Keep target bounds aligned to visible portion when occluded.
                    if (activeOcclusions.isNotEmpty()) {
                        targetRegion = targetRegion.union(measured.inkBounds)
                    }

                    val wordId = "${lineId}_w${visibleWordsInLine.size}"
                    val gtWord = GroundTruthWord(
                        id = wordId,
                        text = wordText,
                        inkBounds = measured.inkBounds,
                        targetBounds = targetRegion,
                        lineId = lineId,
                        regionId = block.regionId,
                        role = block.role,
                        columnIndex = block.columnIndex,
                        sourceUtf16Range = wordStart until wordEnd,
                        gtOrder = gtWordOrder++,
                        lineOrder = gtLineOrder,
                        wordOrderInLine = visibleWordsInLine.size,
                    )
                    visibleWordsInLine += gtWord
                    gtWords += gtWord
                }

                if (visibleWordsInLine.isNotEmpty()) {
                    val lineBounds = visibleWordsInLine.map { it.inkBounds }.reduce { a, b -> a.union(b) }
                    gtLines += GroundTruthLine(
                        id = lineId,
                        text = visibleWordsInLine.joinToString(" ") { it.text },
                        bounds = lineBounds,
                        regionId = block.regionId,
                        columnIndex = block.columnIndex,
                        lineOrder = gtLineOrder,
                        wordIds = visibleWordsInLine.map { it.id },
                    )
                    gtLineOrder++
                }
            }
        }

        val spec = TextFixtureSpec(
            id = id,
            title = title,
            category = category,
            width = width,
            height = height,
            density = density,
            fontScale = fontScale,
            darkMode = darkMode,
            words = gtWords,
            lines = gtLines,
            regionOrder = regionOrder.toList(),
            nonTextZones = nonTextZones.toList(),
            columnGutters = columnGutters.toList(),
            assistBlocks = assistBlocks.toList(),
            assistCorrectionCases = assistCases.toList(),
            expectedEntities = expectedEntities.distinct(),
            forbiddenEntities = forbiddenEntities.distinct(),
            qrChecks = qrChecks.toList(),
            gestureCases = gestureCases.toList(),
            cropChecks = cropChecks.toList(),
            isNegativeControl = gtWords.isEmpty() && category == FixtureCategory.NEGATIVE_CONTROL,
            isCritical = id in CRITICAL_FIXTURE_IDS,
        )
        val finalSpec = postBuild?.invoke(spec) ?: spec
        return RenderedFixture(finalSpec, bitmap, computeBitmapSha256(bitmap))
    }

    /**
     * Independent pixel reference for GeometryOracleTest (zero dependence on [StaticLayout.getSelectionPath]).
     * Uses [ForegroundColorSpan] with [Color.TRANSPARENT] on non-target characters so StaticLayout
     * preserves exact shaping, kerning, ligatures, and BiDi visual runs while emitting only target ink.
     */
    internal fun measureIndependentWordInks(): Map<String, PixelRegion> {
        val out = linkedMapOf<String, PixelRegion>()
        for ((blockIndex, block) in blockDraws.withIndex()) {
            val activeOcclusions = occlusions.filter { it.drawOrder > block.drawOrder }.map { it.rect }
            val perLine = splitBlockTokensByVisualLine(block.text, block.layout)
            for ((lineIdx, lineTokens) in perLine) {
                val lineId = "${id}_b${blockIndex}_l$lineIdx"
                var visibleIndex = 0
                for (tok in lineTokens) {
                    val wordStart = tok.start
                    val wordEnd = tok.end
                    val roi = fullBlockRoi(block)
                    if (roi.width <= 0 || roi.height <= 0) continue

                    val spannable = SpannableString(block.text).apply {
                        if (wordStart > 0) {
                            setSpan(ForegroundColorSpan(Color.TRANSPARENT), 0, wordStart, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        setSpan(ForegroundColorSpan(Color.BLACK), wordStart, wordEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        if (wordEnd < block.text.length) {
                            setSpan(ForegroundColorSpan(Color.TRANSPARENT), wordEnd, block.text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                    val maskedPaint = TextPaint(block.paint).apply { color = Color.BLACK }
                    val maskedLayout = StaticLayout.Builder.obtain(
                        spannable, 0, spannable.length, maskedPaint, block.maxWidth,
                    )
                        .setAlignment(block.alignment)
                        .setLineSpacing(0f, block.lineSpacingMult)
                        .setIncludePad(false)
                        .build()

                    val measurement = renderMaskAndMeasure(
                        roi = roi,
                        drawContent = { c ->
                            c.save()
                            block.clipRect?.let { c.clipRect(it) }
                            c.concat(block.matrix)
                            maskedLayout.draw(c)
                            c.restore()
                        },
                        activeOcclusions = activeOcclusions,
                    )
                    if (!measurement.occluded && measurement.bounds != null) {
                        val wordId = "${lineId}_w${visibleIndex++}"
                        out[wordId] = measurement.bounds
                    }
                }
            }
        }
        return out
    }

    private fun measureRecorderWordInk(
        block: RecordedTextBlock,
        wordStart: Int,
        wordEnd: Int,
        localSel: RectF,
        prevLocal: RectF?,
        nextLocal: RectF?,
        prevLineMaxY: Float,
        nextLineMinY: Float,
        activeOcclusions: List<RectF>,
    ): InkMeasurement {
        val italicPad = ceil(abs(block.paint.textSkewX) * block.paint.textSize).coerceAtLeast(2f) +
            ceil(block.paint.textSize * 0.14f)
        val vertPad = ceil(block.paint.textSize * 0.25f) + 4f

        val path = Path()
        block.layout.getSelectionPath(wordStart, wordEnd, path)
        val rawLocal = RectF()
        path.computeBounds(rawLocal, true)
        if (rawLocal.isEmpty) {
            rawLocal.set(localSel)
        }

        // Expand around local selection path for italic overhang and antialiasing while respecting
        // adjacent words on the same visual line AND vertical midpoints between wrapped lines.
        var clipLeft = rawLocal.left - italicPad
        var clipRight = rawLocal.right + italicPad
        val clipTop = max(prevLineMaxY, rawLocal.top - vertPad)
        val clipBottom = min(nextLineMinY, rawLocal.bottom + vertPad)

        fun clampAgainstNeighbor(neighbor: RectF?) {
            if (neighbor == null) return
            if (neighbor.right <= localSel.left + 2f) {
                clipLeft = max(clipLeft, 0.5f * (neighbor.right + localSel.left))
            }
            if (localSel.right <= neighbor.left + 2f) {
                clipRight = min(clipRight, 0.5f * (localSel.right + neighbor.left))
            }
        }
        clampAgainstNeighbor(prevLocal)
        clampAgainstNeighbor(nextLocal)

        val localClipRect = RectF(clipLeft, clipTop, max(clipLeft + 1f, clipRight), max(clipTop + 1f, clipBottom))
        val wordClipPath = Path().apply {
            addRect(localClipRect, Path.Direction.CW)
            transform(block.matrix)
        }
        val mappedBounds = RectF()
        wordClipPath.computeBounds(mappedBounds, true)
        block.clipRect?.let { mappedBounds.intersect(it) }
        val roi = PixelRegion(
            floor(mappedBounds.left).toInt().coerceIn(0, width),
            floor(mappedBounds.top).toInt().coerceIn(0, height),
            ceil(mappedBounds.right).toInt().coerceIn(0, width),
            ceil(mappedBounds.bottom).toInt().coerceIn(0, height),
        )
        if (roi.width <= 0 || roi.height <= 0) {
            return InkMeasurement(null, occluded = true)
        }

        // Draw ONLY the exact scene layout masked to this word's clip region (opaque alpha=255).
        val opaquePaintColor = Color.argb(255, Color.red(block.paint.color), Color.green(block.paint.color), Color.blue(block.paint.color))
        val prevColor = block.paint.color
        block.paint.color = opaquePaintColor
        val measurement = try {
            renderMaskAndMeasure(
                roi = roi,
                drawContent = { c ->
                    c.save()
                    block.clipRect?.let { c.clipRect(it) }
                    c.clipPath(wordClipPath)
                    c.concat(block.matrix)
                    block.layout.draw(c)
                    c.restore()
                },
                activeOcclusions = activeOcclusions,
            )
        } finally {
            block.paint.color = prevColor
        }
        return InkMeasurement(measurement.bounds, measurement.occluded)
    }

    private fun renderMaskAndMeasure(
        roi: PixelRegion,
        drawContent: (Canvas) -> Unit,
        activeOcclusions: List<RectF>,
    ): MaskScanResult {
        val scratch = Bitmap.createBitmap(roi.width, roi.height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(roi.width * roi.height)
        try {
            val c = Canvas(scratch)
            c.translate(-roi.left.toFloat(), -roi.top.toFloat())
            drawContent(c)

            var unoccludedPixels = 0
            val hasOcclusion = activeOcclusions.any { occ ->
                occ.right > roi.left && occ.left < roi.right && occ.bottom > roi.top && occ.top < roi.bottom
            }
            if (hasOcclusion) {
                scratch.getPixels(pixels, 0, roi.width, 0, 0, roi.width, roi.height)
                for (px in pixels) {
                    if ((px ushr 24) >= INK_ALPHA_THRESHOLD) unoccludedPixels++
                }
                for (occ in activeOcclusions) {
                    c.drawRect(occ, clearPaint)
                }
            }

            scratch.getPixels(pixels, 0, roi.width, 0, 0, roi.width, roi.height)
            var minX = roi.width
            var minY = roi.height
            var maxX = -1
            var maxY = -1
            var visiblePixels = 0
            for (y in 0 until roi.height) {
                val rowOff = y * roi.width
                for (x in 0 until roi.width) {
                    if ((pixels[rowOff + x] ushr 24) >= INK_ALPHA_THRESHOLD) {
                        visiblePixels++
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (visiblePixels == 0 || maxX < minX || maxY < minY) {
                return MaskScanResult(null, occluded = true)
            }
            if (hasOcclusion && unoccludedPixels > 0 && visiblePixels * 20 < unoccludedPixels) {
                return MaskScanResult(null, occluded = true)
            }
            val bounds = PixelRegion(
                roi.left + minX,
                roi.top + minY,
                roi.left + maxX + 1,
                roi.top + maxY + 1,
            )
            return MaskScanResult(bounds, occluded = false)
        } finally {
            pixels.fill(0)
            scratch.eraseColor(Color.TRANSPARENT)
            scratch.recycle()
        }
    }

    private fun fullBlockRoi(block: RecordedTextBlock): PixelRegion {
        val margin = ceil(block.paint.textSize * 0.6f).toInt() + 12
        val local = RectF(-margin.toFloat(), -margin.toFloat(), block.layout.width.toFloat() + margin, block.layout.height.toFloat() + margin)
        val mapped = RectF()
        block.matrix.mapRect(mapped, local)
        block.clipRect?.let { mapped.intersect(it) }
        return PixelRegion(
            floor(mapped.left).toInt().coerceIn(0, width),
            floor(mapped.top).toInt().coerceIn(0, height),
            ceil(mapped.right).toInt().coerceIn(0, width),
            ceil(mapped.bottom).toInt().coerceIn(0, height),
        )
    }

    private fun selectionBoundsLocal(layout: StaticLayout, start: Int, end: Int): RectF {
        val p = Path()
        layout.getSelectionPath(start, end, p)
        val local = RectF()
        p.computeBounds(local, true)
        return local
    }

    private data class RecordedTextBlock(
        val drawOrder: Int,
        val text: String,
        val paint: TextPaint,
        val layout: StaticLayout,
        val maxWidth: Int,
        val alignment: Layout.Alignment,
        val lineSpacingMult: Float,
        val matrix: Matrix,
        val clipRect: RectF?,
        val regionId: String,
        val role: RegionRole,
        val columnIndex: Int,
    )

    private data class RecordedOcclusion(val drawOrder: Int, val rect: RectF)
    private data class InkMeasurement(val inkBounds: PixelRegion?, val occluded: Boolean)
    private data class MaskScanResult(val bounds: PixelRegion?, val occluded: Boolean)

    companion object {
        private const val INK_ALPHA_THRESHOLD = 16
        private val WORD_PATTERN = Regex("\\S+")

        internal data class VisualTokenSlice(val start: Int, val end: Int, val text: String)

        /**
         * Splits non-whitespace tokens across wrapped visual lines so a long wrapped URL or
         * identifier produces consistent per-line fragments matching visual OCR line output.
         */
        internal fun splitBlockTokensByVisualLine(
            text: String,
            layout: StaticLayout,
        ): LinkedHashMap<Int, MutableList<VisualTokenSlice>> {
            val perLine = linkedMapOf<Int, MutableList<VisualTokenSlice>>()
            for (match in WORD_PATTERN.findAll(text)) {
                val tokStart = match.range.first
                val tokEnd = match.range.last + 1
                val firstLine = layout.getLineForOffset(tokStart)
                val lastLine = layout.getLineForOffset((tokEnd - 1).coerceAtLeast(tokStart))
                for (lineIdx in firstLine..lastLine) {
                    val lineStart = layout.getLineStart(lineIdx)
                    val lineEnd = layout.getLineVisibleEnd(lineIdx)
                    val fragStart = max(tokStart, lineStart)
                    val fragEnd = min(tokEnd, lineEnd)
                    if (fragStart < fragEnd) {
                        val fragText = text.substring(fragStart, fragEnd)
                        if (fragText.isNotBlank()) {
                            perLine.getOrPut(lineIdx) { mutableListOf() }.add(VisualTokenSlice(fragStart, fragEnd, fragText))
                        }
                    }
                }
            }
            return perLine
        }
        private val CRITICAL_FIXTURE_IDS = setOf(
            "light_article_reader",
            "dark_mode_feed",
            "two_column_layout",
            "app_ui_settings_and_files",
            "nontext_icons_negative",
        )

        internal fun computeBitmapSha256(bitmap: Bitmap): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val w = bitmap.width
            val h = bitmap.height
            val row = IntArray(w)
            val bytes = ByteArray(w * 4)
            try {
                for (y in 0 until h) {
                    bitmap.getPixels(row, 0, w, 0, y, w, 1)
                    var b = 0
                    for (x in 0 until w) {
                        val px = row[x]
                        bytes[b++] = ((px ushr 24) and 0xff).toByte()
                        bytes[b++] = ((px ushr 16) and 0xff).toByte()
                        bytes[b++] = ((px ushr 8) and 0xff).toByte()
                        bytes[b++] = (px and 0xff).toByte()
                    }
                    digest.update(bytes)
                }
                return digest.digest().joinToString("") { "%02x".format(it) }
            } finally {
                row.fill(0)
                bytes.fill(0)
            }
        }
    }
}

private fun PixelRegion.union(other: PixelRegion) = PixelRegion(
    minOf(left, other.left),
    minOf(top, other.top),
    maxOf(right, other.right),
    maxOf(bottom, other.bottom),
)
