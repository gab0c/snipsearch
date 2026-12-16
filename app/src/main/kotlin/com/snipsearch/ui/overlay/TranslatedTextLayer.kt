package com.snipsearch.ui.overlay

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.graphics.withSave
import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.PixelRegion
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

internal data class TranslationBlock(
    val text: String,
    val bounds: PixelRegion,
    val lines: List<PixelRegion> = listOf(bounds),
)

/** Send wrapped sentences together. Keep independent columns and controls in their own boxes. */
internal fun translationBlocks(lines: List<OcrLine>): List<TranslationBlock> {
    val paragraphs = mutableListOf<MutableList<TranslationBlock>>()
    for (line in lines.sortedBy { it.words.firstOrNull()?.bounds?.top }) {
        val words = line.words
        var start = 0
        for (i in words.indices) {
            // The detector can return two widely separated labels as a single row, in either direction.
            val here = words[i].bounds
            val next = words.getOrNull(i + 1)?.bounds
            if (next != null && maxOf(next.left - here.right, here.left - next.right) < 2 * here.height) continue
            val text = line.text.substring(words[start].characters.first, words[i].characters.last + 1).trim()
            val bounds = words.subList(start, i + 1).map { it.bounds }.reduce(::union)
            start = i + 1
            if (bounds.width <= 0 || bounds.height <= 0 || text.none(Char::isLetter)) continue
            val row = TranslationBlock(text, bounds)
            val paragraph = paragraphs.lastOrNull { canWrap(it.last().bounds, bounds) }
            if (paragraph == null) paragraphs.add(mutableListOf(row)) else paragraph.add(row)
        }
    }
    return paragraphs.map { rows ->
        val boxes = rows.map { it.bounds }
        TranslationBlock(rows.joinToString(" ") { it.text }, boxes.reduce(::union), boxes)
    }
}

private fun union(a: PixelRegion, b: PixelRegion) = PixelRegion(
    minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom),
)

private fun canWrap(previous: PixelRegion, next: PixelRegion): Boolean {
    val height = maxOf(previous.height, next.height)
    val gap = next.top - previous.bottom
    return abs(previous.height - next.height) <= height / 3 &&
        gap in -height / 6..height * 3 / 4 &&
        previous.width >= maxOf(4 * height, next.width * 2 / 3) &&
        minOf(abs(previous.left - next.left), abs(previous.right - next.right)) <= height / 2
}

/**
 * Each translated paragraph with its sampled colors and fitted layout. [TranslatedTextLayer] draws
 * them, and [withTranslatedText] makes the same words selectable. Blank or unchanged replies get no
 * label, so the original pixels and their OCR words stay in place.
 */
internal fun translatedLabels(
    bitmap: Bitmap,
    blocks: List<TranslationBlock>,
    translations: List<String>,
): List<TranslatedLabel> {
    if (bitmap.isRecycled || blocks.size != translations.size) return emptyList()
    // Sample on the session thread so teardown cannot recycle the source while it is being read.
    val colors = bitmap.withSoftwarePixels { source ->
        blocks.map { sampleColors(source, it.lines.first()) }
    } ?: return emptyList()
    return blocks.mapIndexedNotNull { index, block ->
        val text = translations[index]
        if (text.isBlank() || text == block.text) return@mapIndexedNotNull null
        val (background, foreground) = colors[index]
        TranslatedLabel(block, background, fitTranslation(block, text, foreground))
    }
}

@Composable
internal fun TranslatedTextLayer(
    viewport: CropViewport,
    labels: List<TranslatedLabel>,
    description: String,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.fillMaxSize().semantics { contentDescription = description }) {
        drawContext.canvas.nativeCanvas.withSave {
            translate(viewport.offset.x, viewport.offset.y)
            scale(viewport.scale, viewport.scale)
            val paint = Paint()
            for (label in labels) {
                val block = label.block
                // Only cover line strips, leaving the rest of the app, including inline icons, visible.
                paint.color = label.background
                for (line in block.lines) {
                    drawRect(line.left.toFloat(), line.top.toFloat(), line.right.toFloat(), line.bottom.toFloat(), paint)
                }
                val box = block.bounds
                withSave {
                    clipRect(box.left, box.top, box.right, box.bottom)
                    translate(box.left.toFloat(), label.top.toFloat())
                    label.layout.draw(this)
                }
            }
        }
    }
}

internal data class TranslatedLabel(val block: TranslationBlock, val background: Int, val layout: StaticLayout) {
    val text get() = layout.text.toString()

    /** Where the layout's first line starts, vertically centred in the paragraph's box. */
    val top get() = block.bounds.top + (block.bounds.height - layout.height) / 2

    /** Each drawn word's characters, image-pixel bounds and direction, clipped to the box like the drawing. */
    fun words(): List<Triple<IntRange, PixelRegion, Boolean>> {
        val box = block.bounds
        val path = Path()
        val rect = RectF()
        return wordPattern.findAll(text).mapNotNull { match ->
            val range = match.range
            if (layout.getLineForOffset(range.first) != layout.getLineForOffset(range.last)) return@mapNotNull null
            path.reset()
            layout.getSelectionPath(range.first, range.last + 1, path)
            path.computeBounds(rect)
            if (rect.isEmpty) return@mapNotNull null
            val bounds = PixelRegion(
                box.left + floor(rect.left).toInt(), top + floor(rect.top).toInt(),
                box.left + ceil(rect.right).toInt(), top + ceil(rect.bottom).toInt(),
            ).intersection(box) ?: return@mapNotNull null
            Triple(range, bounds, layout.isRtlCharAt(range.first))
        }.toList()
    }
}

/**
 * Selection over a translated screen: words under a translated paragraph give way to its translated
 * words, in the reading position of the first one they replace. [toScreen] maps image pixels to the
 * screen coordinates of [base].
 */
internal fun withTranslatedText(
    base: ResolvedTextOptions,
    labels: List<TranslatedLabel>,
    toScreen: (PixelRegion) -> PixelRegion,
): ResolvedTextOptions {
    if (labels.isEmpty()) return base
    val blocks = base.blocks.toMutableList()
    val strips = labels.map { label -> label.block.lines.map(toScreen) }
    val translated = labels.map { label ->
        val index = blocks.size
        blocks += AssistTextBlock(label.text, toScreen(label.block.bounds))
        label.words().map { (range, bounds, rtl) -> SelectableWord(index, range, toScreen(bounds), rtl) }
    }
    val placed = BooleanArray(labels.size)
    val words = buildList {
        for (word in base.words) {
            val x = (word.bounds.left + word.bounds.right) / 2
            val y = (word.bounds.top + word.bounds.bottom) / 2
            val label = strips.indexOfFirst { lines -> lines.any { x in it.left until it.right && y in it.top until it.bottom } }
            if (label < 0) {
                add(word)
            } else if (!placed[label]) {
                placed[label] = true
                addAll(translated[label])
            }
        }
        for (label in labels.indices) if (!placed[label]) addAll(translated[label])
    }
    return ResolvedTextOptions(blocks, words)
}

/** Estimate the background at the padded edges and the ink from contrasting pixels inside. */
internal fun sampleColors(source: Bitmap, line: PixelRegion): Pair<Int, Int> {
    val box = line.intersection(PixelRegion(0, 0, source.width, source.height)) ?: return Color.BLACK to Color.WHITE
    fun sample(i: Int, y: Int) = source.getPixel(box.left + i * box.width / 32, y)
    val edges = IntArray(32) { sample(it, if (it % 2 == 0) box.top else box.bottom - 1) }
    edges.sort()
    val background = edges[edges.size / 2]
    edges.fill(0)
    val light = Color.luminance(background)
    var foreground = if (light > 0.18f) Color.BLACK else Color.WHITE
    var bestContrast = 3f
    for (row in 1..3) {
        for (i in 0 until 32) {
            val ink = sample(i, box.top + row * box.height / 4)
            val value = Color.luminance(ink)
            val contrast = (maxOf(value, light) + 0.05f) / (minOf(value, light) + 0.05f)
            if (contrast > bestContrast) {
                foreground = ink
                bestContrast = contrast
            }
        }
    }
    return background to foreground
}

/** StaticLayout handles script shaping, line breaks and the translated paragraph's direction. */
internal fun fitTranslation(block: TranslationBlock, text: String, foreground: Int): StaticLayout {
    val box = block.bounds
    fun layout(size: Int): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size.toFloat()
            color = foreground
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, box.width)
            .setIncludePad(false)
            .build()
    }
    var low = 1
    var high = block.lines.maxOf { it.height }
    while (low < high) {
        val mid = (low + high + 1) / 2
        val candidate = layout(mid)
        if (candidate.height <= box.height && (0 until candidate.lineCount).all { candidate.getLineMax(it) <= box.width }) {
            low = mid
        } else {
            high = mid - 1
        }
    }
    return layout(low)
}
