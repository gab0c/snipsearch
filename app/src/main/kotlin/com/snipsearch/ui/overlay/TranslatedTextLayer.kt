package com.snipsearch.ui.overlay

import android.graphics.Bitmap
import android.graphics.Canvas as BitmapCanvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.icu.text.BreakIterator
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal data class TranslationBlock(
    val text: String,
    val bounds: PixelRegion,
    val lines: List<PixelRegion> = listOf(bounds),
    /** The recognized text of each of [lines]. */
    val lineTexts: List<String> = listOf(text),
)

/**
 * Send wrapped sentences together. Keep independent columns and controls in their own boxes. [ink] gives a
 * row's text color, when known, so a label never joins text of another color, such as a grey button or byline.
 */
internal fun translationBlocks(lines: List<OcrLine>, ink: (PixelRegion) -> RowInk? = { null }): List<TranslationBlock> {
    val paragraphs = mutableListOf<MutableList<Row>>()
    val unit = textPaint(UNIT)
    val glyphs = Rect()
    for (line in lines.sortedBy { it.words.firstOrNull()?.bounds?.top }) {
        val words = line.words
        var start = 0
        for (i in words.indices) {
            // The detector can return two widely separated labels as a single row, in either direction. A thin dash,
            // or a bullet that starts the row, measures the gap after it by the next word's height, up to word
            // spacing, so "XI) – NO" stays one phrase while a trailing bullet still ends a row before a button.
            val here = words[i].bounds
            val next = words.getOrNull(i + 1)?.bounds
            val thin = isPunctuation(line, words[i]) && (i == start || isDash(line, words[i]))
            val limit = if (next != null && thin) {
                maxOf(2 * here.height, next.height * 3 / 5)
            } else {
                2 * here.height
            }
            if (next != null && emptySpace(here, next, words) < limit) continue
            val text = line.text.substring(words[start].characters.first, words[i].characters.last + 1).trim()
            val bounds = words.subList(start, i + 1).map { it.bounds }.reduce(::union)
            val firstWidth = words[start].bounds.width
            val wordCount = i - start + 1
            start = i + 1
            if (bounds.width <= 0 || bounds.height <= 0) continue
            val hasLetters = text.any(Char::isLetter)
            if (!hasLetters && text.none(::isWrappedNumberOrUnitChar)) continue
            unit.getTextBounds(text, 0, text.length, glyphs)
            val row = Row(
                text, bounds, firstWidth, wordCount, ink(bounds), hasLetters,
                sizeByWidth = bounds.width.toFloat() / glyphs.width().coerceAtLeast(1),
                sizeByHeight = bounds.height.toFloat() / glyphs.height().coerceAtLeast(1),
            )
            val paragraph = paragraphs.lastOrNull { canWrap(it, row) }
            if (paragraph != null) {
                paragraph.add(row)
            } else if (hasLetters) {
                paragraphs.add(mutableListOf(row))
            }
        }
    }
    return paragraphs.map { rows ->
        val boxes = rows.map { it.bounds }
        TranslationBlock(joinRows(rows.map { it.text }), boxes.reduce(::union), boxes, rows.map { it.text })
    }
}

/**
 * The widest empty stretch between two neighbors in reading order. In a right-to-left line, the other words of a
 * Latin name can stand between them.
 */
private fun emptySpace(a: PixelRegion, b: PixelRegion, words: List<OcrWord>): Int {
    var edge = minOf(a.right, b.right)
    val end = maxOf(a.left, b.left)
    var widest = 0
    for (word in words.map { it.bounds }.sortedBy { it.left }) {
        if (word.right <= edge || word.left >= end) continue
        widest = maxOf(widest, word.left - edge)
        edge = word.right
    }
    return maxOf(widest, end - edge)
}

/** Japanese, Chinese and Thai wrap inside a sentence without a space, other scripts at one. */
private fun joinRows(rows: List<String>): String = buildString {
    for (row in rows) {
        if (isNotEmpty() && !(isUnspaced(last()) && isUnspaced(row.first()))) append(' ')
        append(row)
    }
}

private fun isUnspaced(c: Char) = isUnspacedScript(c.toString()) || c in "、。，！？：；「」『』（）・ー"

private class Row(
    val text: String,
    val bounds: PixelRegion,
    val firstWord: Int,
    val wordCount: Int,
    val ink: RowInk?,
    val hasLetters: Boolean,
    /** The text size, relative to other rows, that its width and its height each suggest. */
    val sizeByWidth: Float,
    val sizeByHeight: Float,
)

private fun union(a: PixelRegion, b: PixelRegion) = PixelRegion(
    minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom),
)

private fun canWrap(paragraph: List<Row>, row: Row): Boolean {
    val last = paragraph.last()
    val previous = last.bounds
    val next = row.bounds
    val height = maxOf(previous.height, next.height)
    val gap = next.top - previous.bottom
    // Arabic and Hebrew start at the right edge and end at the left one.
    val rightToLeft = TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(last.text, 0, last.text.length)
    val indent = if (rightToLeft) previous.right - next.right else next.left - previous.left
    val spare = if (rightToLeft) {
        previous.left - minOf(next.left, paragraph.minOf { it.bounds.left })
    } else {
        maxOf(next.right, paragraph.maxOf { it.bounds.right }) - previous.right
    }
    // A list item's second line may hang under its text instead of its bullet.
    val hanging = paragraph.size == 1 && paragraph.first().text.first() in BULLETS && indent in 0..2 * height
    // Japanese and Chinese lines sit further apart for their height, and an opening bracket such as 「 leaves half
    // a character empty before it.
    val ideographic = isIdeographic(last.text) && isIdeographic(row.text)
    val wraps = abs(previous.height - next.height) <= height / 3 &&
        gap in -height / 6..(if (ideographic) height else height * 3 / 4) &&
        // A short line ends its paragraph, such as a comment's last word above a "Translate to English" button.
        previous.width >= maxOf(4 * height, next.width * 2 / 3) &&
        // A line wraps only when the next word didn't fit, so one ending well short of the margin ends its paragraph.
        row.firstWord + height >= spare &&
        (minOf(abs(previous.left - next.left), abs(previous.right - next.right)) <= (if (ideographic) height else height / 2) || hanging) &&
        row.text.first() !in BULLETS &&
        // A title's details are smaller. Width tells sizes apart within a few percent; height, which a clipped
        // bracket can skew, has to agree so that a line in another font stays with its sentence.
        (paragraph.size > 1 || last.text.first() in BULLETS ||
            last.sizeByWidth < row.sizeByWidth * TITLE_SCALE || last.sizeByHeight < row.sizeByHeight * 1.1f) &&
        // A byline or button in another colour stays apart, but a sentence's rows can each mix text and links.
        (last.ink == null || row.ink == null || sameColor(last.ink.main, row.ink.main, INK_TOLERANCE) ||
            (last.ink.has(row.ink.main) && row.ink.has(last.ink.main)))
    if (!wraps) return false
    if (!row.hasLetters) {
        // A number row only ends a wrapped sentence ("1897.", "45 %.", "18:30."), starting at the line's edge.
        // A counter ("Recent comments" / "42"), a badge or a bare time stays apart, untranslated in place.
        if (!endsWithTerminator(row.text) || abs(indent) > height / 2) return false
        if (paragraph.none { it.hasLetters }) return false
        if (endsSentence(last.text)) return false
        if (last.wordCount < 2 && paragraph.size == 1 && !isUnspacedScript(last.text)) return false
    }
    return true
}

/** A first row this much larger than the next is a title, such as 16 sp over 12 sp details. */
private const val TITLE_SCALE = 1.25f

private const val BULLETS = "•·◦▪‣●○■"

private val ORDINAL_OR_ABBREV_END = Regex(".*(?:^|\\s)(?:\\d{1,2}|[\\p{L}]|ca|nr|dr|mr|mrs|ms|prof|st|vs|etc|usw|bzw|vgl|abb|art|abs|mio|mrd|z\\.b|d\\.h|u\\.a|e\\.g|i\\.e)\\.$", RegexOption.IGNORE_CASE)

private fun isWrappedNumberOrUnitChar(c: Char) = c.isDigit() || c in "%‰€$£¥°′″"

private fun isPunctuation(line: OcrLine, word: OcrWord): Boolean =
    line.text.substring(word.characters.first, word.characters.last + 1).none(Char::isLetterOrDigit)

private fun isDash(line: OcrLine, word: OcrWord): Boolean =
    line.text.substring(word.characters.first, word.characters.last + 1).all { it in "-–—" }

private fun isUnspacedScript(text: String): Boolean =
    isIdeographic(text) || text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.THAI }

private fun isIdeographic(text: String): Boolean = text.any { c ->
    val script = Character.UnicodeScript.of(c.code)
    script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA
}

private fun endsSentence(text: String): Boolean {
    val trimmed = text.trimEnd('"', '\'', '”', '’', '“', '‘', '»', '«', ')', ']', '}', '」', '』', '）', '】')
    val last = trimmed.lastOrNull() ?: return false
    if (last in "!?…。！？؟۔।") return true
    return last == '.' && !ORDINAL_OR_ABBREV_END.matches(trimmed)
}

private fun endsWithTerminator(text: String): Boolean =
    text.trimEnd('"', '\'', '”', '’', '“', '‘', '»', '«', ')', ']', '}', '」', '』', '）', '】').lastOrNull()?.let { it in ".!?…。！？؟۔।" } == true

private fun sameColor(a: Int, b: Int, tolerance: Int): Boolean {
    return abs(Color.red(a) - Color.red(b)) <= tolerance && abs(Color.green(a) - Color.green(b)) <= tolerance &&
        abs(Color.blue(a) - Color.blue(b)) <= tolerance
}

/** Antialiasing moves sampled ink a little; YouTube's grey (170) and white (241) text differ by 71. */
private const val INK_TOLERANCE = 48

/** Allow slight background gradients, but keep a stricter threshold than for antialiased ink. */
private const val BACKGROUND_TOLERANCE = 16

/** A row's [main] text color, with [samples] of all its text, which can include links. */
internal class RowInk(val main: Int, private val samples: List<Int> = emptyList()) {
    /** Whether the row also has text in [color]. One sample could be a stray pixel. */
    fun has(color: Int) = samples.count { sameColor(it, color, INK_TOLERANCE) } >= 2
}

/**
 * A row's text colors for grouping, or null when unclear: an uneven background such as a photo, or too few
 * contrasting samples. The upper quartile of the contrasting samples resists antialiasing and a stray pixel.
 */
internal fun rowInk(source: Bitmap, row: PixelRegion): RowInk? {
    val box = row.intersection(PixelRegion(0, 0, source.width, source.height)) ?: return null
    fun sample(i: Int, y: Int) = source.getPixel(box.left + i * box.width / 64, y)
    val edges = List(64) { sample(it, if (it % 2 == 0) box.top else box.bottom - 1) }.map(Color::luminance).sorted()
    val light = edges[edges.size / 2]
    if (edges[edges.size / 4] < light - 0.1f || edges[edges.size * 3 / 4] > light + 0.1f) return null
    fun contrast(color: Int) = Color.luminance(color).let { (maxOf(it, light) + 0.05f) / (minOf(it, light) + 0.05f) }
    val ink = (1..3).flatMap { r -> List(64) { sample(it, box.top + r * box.height / 4) } }.filter { contrast(it) > 3f }
    return if (ink.size < 8) null else RowInk(ink.sortedBy(::contrast)[ink.size * 3 / 4], ink)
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
    // The source may be a temporary software copy. Finish reading it before returning any labels.
    return bitmap.withSoftwarePixels { source ->
        val row = IntArray(source.width)
        try {
            val styles = evenStyles(blocks.map { sourceStyle(source, it, row) })
            blocks.mapIndexedNotNull { index, block ->
                val text = translations[index]
                if (text.isBlank() || text == block.text) return@mapIndexedNotNull null
                var style = styles[index]
                // A Latin letter fills about half of the square a Chinese character does, so a label at the
                // same nominal size reads as smaller. Other scripts keep the size they had.
                if (block.lines.size == 1 && isDenseScript(block.text) && !isDenseScript(text)) {
                    style = style.copy(size = style.size * DENSE_LABEL_SCALE)
                }
                val (space, centered) = labelSpace(source, block, blocks, text, style, row)
                // Keep the original line strips for erasing and replacing OCR words. Only the layout
                // and its selectable word bounds get the extra space.
                fitTranslation(block.copy(bounds = space), text, style, centered)
            }
        } finally {
            row.fill(0)
        }
    } ?: emptyList()
}

/** How a paragraph was set on the screen, so its translation can be set the same way. Lengths are image pixels. */
internal data class SourceStyle(
    val size: Float,
    /** The first line's baseline. */
    val baseline: Float,
    val background: Int,
    val foreground: Int,
    /** Distance between baselines, or null for a single line. */
    val pitch: Float? = null,
    val weight: Int = REGULAR,
    /** Where the first line starts, before its first letter's side bearing, or null when unclear. */
    val left: Int? = null,
    /** The size its width suggests: a little large when letters are spaced, but steady across one style's labels. */
    val sizeByWidth: Float = size,
)

private const val REGULAR = 400
private const val MEDIUM = 500
private const val BOLD = 700

private const val DENSE_LABEL_SCALE = 1.25f

/** Labels this close in size share a style; Material's nearest sizes, such as 22 and 24 sp, are 9% apart. */
private const val SAME_SIZE = 1.07f

private fun isDenseScript(text: String): Boolean {
    val dense = text.count {
        when (Character.UnicodeScript.of(it.code)) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
            Character.UnicodeScript.HANGUL -> true
            else -> false
        }
    }
    return dense * 2 > text.count(Char::isLetter)
}

private fun textPaint(size: Float, weight: Int = REGULAR) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = size
    if (weight != REGULAR) typeface = Typeface.create(Typeface.DEFAULT, weight, false)
}

/**
 * Labels that share a text style measure a pixel or so apart. Give each run of close sizes its median. Medium and
 * bold are also easy to confuse, so the heavier labels of a size share a weight.
 */
internal fun evenStyles(styles: List<SourceStyle>): List<SourceStyle> {
    val result = styles.toMutableList()
    val order = styles.indices.sortedBy { styles[it].sizeByWidth }
    var start = 0
    while (start < order.size) {
        var end = start + 1
        while (end < order.size && styles[order[end]].sizeByWidth <= styles[order[start]].sizeByWidth * SAME_SIZE) end++
        val size = order.subList(start, end).map { styles[it].size }.sorted()[(end - start) / 2]
        val heavy = order.subList(start, end).map { styles[it].weight }.filter { it != REGULAR }.sorted()
        for (i in order.subList(start, end)) {
            val style = styles[i]
            // The lower median: a tie is more likely medium, the usual weight for controls.
            val weight = if (style.weight == REGULAR) REGULAR else heavy[(heavy.size - 1) / 2]
            result[i] = style.copy(size = size, weight = weight)
        }
        start = end
    }
    return result
}

/**
 * Measure the recognized text in the system font and compare it with the ink on the screen. The height gives
 * the size whatever the letter spacing, and the width catches a height that includes an underline or icon.
 */
private fun sourceStyle(source: Bitmap, block: TranslationBlock, row: IntArray): SourceStyle {
    val (background, foreground) = sampleColors(source, block.lines.first())
    val unit = textPaint(UNIT)
    val glyphs = Rect()
    val sizes = mutableListOf<Float>()
    val widths = mutableListOf<Float>()
    // How much taller than its outline text looks once drawn, which depends on its color.
    var spread = 0f
    val baselines = mutableListOf<Float>()
    var weight = REGULAR
    var left: Int? = null
    block.lines.forEachIndexed { i, line ->
        val text = block.lineTexts.getOrElse(i) { block.text }
        unit.getTextBounds(text, 0, text.length, glyphs)
        val ink = lineInk(source, line, background, foreground, row)
        // Recognized boxes keep a small margin around the ink.
        val top = ink?.top ?: (line.top + line.height / 12f)
        val bottom = ink?.bottom ?: (line.bottom - line.height / 12f)
        val byWidth = line.width * UNIT / glyphs.width().coerceAtLeast(1)
        fun size(): Float {
            val byHeight = (bottom - top - spread) * UNIT / glyphs.height().coerceAtLeast(1)
            // A line of dashes or "一" is too thin to size by its height.
            return if (glyphs.height() < UNIT * 0.4f) minOf(byWidth, line.height.toFloat())
                else minOf(byWidth, byHeight).coerceAtLeast(byHeight * 0.8f)
        }
        var size = size()
        if (i == 0 && ink != null) {
            val regular = drawnInk(text, size, REGULAR, foreground)
            val bold = drawnInk(text, size, BOLD, foreground)
            spread = (regular.height - glyphs.height() * size / UNIT).coerceIn(-2f, 2f)
            val drawnAt = size
            size = size()
            // Chinese, Japanese and Korean aren't letter-spaced, so a line wider than its recognized text and the
            // box's margin has ink the recognition missed, such as kana misread as something simpler.
            val drawn = glyphs.width() * size / UNIT
            val missed = if (isDenseScript(text)) ((line.width - line.height / 8f) / drawn).coerceAtLeast(1f) else 1f
            weight = inkWeight(ink.area * (drawnAt / size) * (drawnAt / size) / missed, regular.area, bold.area)
            left = ink.left?.let { (it - glyphs.left * size / UNIT).roundToInt() }
        }
        sizes += size
        widths += byWidth
        baselines += (top + bottom - (glyphs.top + glyphs.bottom) * size / UNIT) / 2
    }
    return SourceStyle(
        size = sizes.sorted()[sizes.size / 2].coerceAtLeast(1f),
        baseline = baselines.first(),
        background = background,
        foreground = foreground,
        pitch = if (baselines.size > 1) (baselines.last() - baselines.first()) / (baselines.size - 1) else null,
        weight = weight,
        left = left,
        sizeByWidth = widths.sorted()[widths.size / 2],
    )
}

/** Text is measured at this size and scaled, so hinting and rounding don't matter. */
private const val UNIT = 100f

private class LineInk(val top: Float, val bottom: Float, val left: Int?, val area: Float)

/** Where [line] holds ink and how much of it, or null when the background is too uneven to tell. */
private fun lineInk(source: Bitmap, line: PixelRegion, background: Int, foreground: Int, row: IntArray): LineInk? {
    // The box can clip a bracket or descender by a pixel or two.
    val slack = line.height / 8
    val screen = PixelRegion(0, 0, source.width, source.height)
    val box = line.intersection(screen) ?: return null
    val outer = PixelRegion(line.left - slack, line.top - slack, line.right + slack, line.bottom + slack).intersection(screen) ?: return null
    fun distance(color: Int) = abs(Color.red(color) - Color.red(background)) +
        abs(Color.green(color) - Color.green(background)) + abs(Color.blue(color) - Color.blue(background))
    val full = distance(foreground).toFloat()
    if (full == 0f) return null
    var left = outer.right
    var area = 0f
    fun hasInk(y: Int): Boolean {
        source.getPixels(row, 0, source.width, outer.left, y, outer.width, 1)
        var ink = false
        for (x in 0 until outer.width) {
            val coverage = (distance(row[x]) / full).coerceAtMost(1f)
            area += coverage
            if (coverage > INK_COVERAGE) {
                ink = true
                left = minOf(left, outer.left + x)
            }
        }
        return ink
    }
    var top = -1
    var bottom = -1
    for (y in box.top until box.bottom) {
        if (hasInk(y)) {
            if (top < 0) top = y
            bottom = y + 1
        }
    }
    if (top < 0) return null
    if (top == box.top) while (top > outer.top && hasInk(top - 1)) top--
    if (bottom == box.bottom) while (bottom < outer.bottom && hasInk(bottom)) bottom++
    // Ink past both edges is a photo or gradient, not a line of text.
    if (top == outer.top && bottom == outer.bottom) return null
    return LineInk(top.toFloat(), bottom.toFloat(), left.takeIf { it > outer.left }, area)
}

/** A pixel this much of the way from the background to the text color counts as ink, not antialiasing. */
private const val INK_COVERAGE = 0.4f

/** Tell regular, medium and bold text apart by the ink [area] it covers, next to the same text drawn both ways. */
private fun inkWeight(area: Float, regular: Float, bold: Float): Int {
    if (regular <= 0f) return REGULAR
    val boldness = (area - regular) / (bold - regular).coerceAtLeast(regular * 0.05f)
    return when {
        boldness > 0.77f -> BOLD
        boldness > 0.25f -> MEDIUM
        else -> REGULAR
    }
}

private class DrawnInk(val height: Int, val area: Float)

/** Draw [text] and measure it as [lineInk] does. Android draws light and dark text with different edges, hence [color]. */
private fun drawnInk(text: String, size: Float, weight: Int, color: Int): DrawnInk {
    val paint = textPaint(size, weight).apply { this.color = color }
    val bitmap = createBitmap(ceil(paint.measureText(text)).toInt() + 2, ceil(size * 1.5f).toInt(), Bitmap.Config.ALPHA_8)
    val pixels = ByteArray(bitmap.byteCount)
    try {
        BitmapCanvas(bitmap).drawText(text, 1f, floor(size * 1.1f), paint)
        bitmap.copyPixelsToBuffer(ByteBuffer.wrap(pixels))
        var area = 0L
        var top = -1
        var bottom = 0
        val stride = bitmap.rowBytes
        for (y in 0 until bitmap.height) {
            var most = 0
            for (i in y * stride until (y + 1) * stride) {
                val alpha = pixels[i].toInt() and 0xFF
                area += alpha
                if (alpha > most) most = alpha
            }
            if (most > INK_COVERAGE * 255) {
                if (top < 0) top = y
                bottom = y + 1
            }
        }
        return DrawnInk(if (top < 0) 0 else bottom - top, area / 255f)
    } finally {
        pixels.fill(0)
        bitmap.eraseColor(Color.TRANSPARENT)
        bitmap.recycle()
    }
}

/**
 * The room a translation may use, and whether to centre it. It borrows only flat background: enough above and
 * below for the font's ascent and descent, and width beside the text, keeping its leading edge (or a centred
 * label's midpoint) fixed. Neighbours split the gap between them so two translations cannot claim the same pixels.
 */
private fun labelSpace(
    source: Bitmap,
    block: TranslationBlock,
    blocks: List<TranslationBlock>,
    text: String,
    style: SourceStyle,
    row: IntArray,
): Pair<PixelRegion, Boolean> {
    val box = block.bounds
    if (box.left < 0 || box.top < 0 || box.right > source.width || box.bottom > source.height) return box to false

    val metrics = textPaint(style.size).fontMetrics
    val lastBaseline = style.baseline + (style.pitch ?: 0f) * (block.lines.size - 1)
    var top = floor(style.baseline + metrics.ascent).toInt().coerceIn(0, box.top)
    var bottom = ceil(lastBaseline + metrics.descent).toInt().coerceIn(box.bottom, source.height)
    var leftLimit = 0
    var rightLimit = source.width
    for (other in blocks) {
        if (other === block) continue
        val b = other.bounds
        when {
            b.top >= box.bottom -> bottom = minOf(bottom, (box.bottom + b.top) / 2)
            b.bottom <= box.top -> top = maxOf(top, (box.top + b.bottom + 1) / 2)
            b.left >= box.right -> rightLimit = minOf(rightLimit, (box.right + b.left) / 2)
            b.right <= box.left -> leftLimit = maxOf(leftLimit, (box.left + b.right + 1) / 2)
            else -> {
                top = box.top
                bottom = box.bottom
            }
        }
    }
    fun clear(y: Int): Boolean {
        source.getPixels(row, 0, source.width, box.left, y, box.width, 1)
        return (0 until box.width).all { sameColor(row[it], style.background, BACKGROUND_TOLERANCE) }
    }
    for (y in box.top - 1 downTo top) {
        if (!clear(y)) {
            top = y + 1
            break
        }
    }
    for (y in box.bottom until bottom) {
        if (!clear(y)) {
            bottom = y
            break
        }
    }

    // Read a row at a time, narrowing at the first non-background pixel. This catches
    // icons, rules and numbers too, even when they didn't produce a translation block.
    var left = 0
    var right = source.width
    for (y in top until bottom) {
        if (left == box.left && right == box.right) break
        source.getPixels(row, left, source.width, left, y, right - left, 1)
        for (x in box.left - 1 downTo left) {
            if (!sameColor(row[x], style.background, BACKGROUND_TOLERANCE)) {
                left = x + 1
                break
            }
        }
        for (x in box.right until right) {
            if (!sameColor(row[x], style.background, BACKGROUND_TOLERANCE)) {
                right = x
                break
            }
        }
    }

    val height = block.lines.first().height
    val centered = block.lines.size == 1 && (
        // A label in the middle of its button, or a heading in the middle of the screen. A wide line that starts
        // where other text does is only a full one.
        (left > 0 && right < source.width && abs((box.left - left) - (right - box.right)) <= height / 4) ||
            (abs(box.left + box.right - source.width) <= height / 2 && blocks.none {
                it !== block && abs(it.bounds.left - box.left) <= height / 4 && abs(it.bounds.right - box.right) > height
            })
        )
    // Stay inside the margins the screen's own text keeps, and off a button's edge or an icon.
    val page = minOf(blocks.minOf { it.bounds.left }, source.width - blocks.maxOf { it.bounds.right }).coerceIn(0, source.width / 12)
    fun margin(gap: Int) = maxOf(height / 5, minOf(gap / 3, height))
    left = if (left == 0) page else left + margin(box.left - left)
    right = if (right == source.width) right - page else right - margin(right - box.right)
    left = maxOf(left, leftLimit).coerceAtMost(box.left)
    right = minOf(right, rightLimit).coerceAtLeast(box.right)
    if (block.lines.size > 1) {
        // A paragraph's column ends less than a word past its longest line.
        left = maxOf(left, box.left - 2 * height)
        right = minOf(right, box.right + 2 * height)
    }
    if (centered) {
        val extra = minOf(box.left - left, right - box.right)
        left = box.left - extra
        right = box.right + extra
    } else if (TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(text, 0, text.length)) {
        right = box.right
    } else {
        // Letters start at different distances from the line's edge. Start from that edge so rows stay aligned.
        left = style.left?.takeIf { abs(it - box.left) <= height / 4 }?.coerceIn(leftLimit.coerceAtMost(box.left), box.right - 1) ?: box.left
    }
    return PixelRegion(left, top, right, bottom) to centered
}

@Composable
internal fun TranslatedTextLayer(
    viewport: CropViewport,
    labels: List<TranslatedLabel>,
    blocks: List<TranslationBlock>,
    texts: List<String>,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().semantics { isTraversalGroup = true }, contentAlignment = AbsoluteAlignment.TopLeft) {
        DrawTranslations(viewport, labels)
        // Keep the original reading order and include paragraphs that needed no translation.
        val density = LocalDensity.current
        blocks.forEachIndexed { index, block ->
            val text = texts.getOrNull(index) ?: return@forEachIndexed
            val bounds = viewport.toCanvas(block.bounds)
            Spacer(
                Modifier.absoluteOffset { IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) }
                    .size(with(density) { bounds.width.toDp() }, with(density) { bounds.height.toDp() })
                    .semantics {
                        contentDescription = text
                        traversalIndex = index.toFloat()
                    },
            )
        }
    }
}

@Composable
private fun DrawTranslations(viewport: CropViewport, labels: List<TranslatedLabel>) {
    Canvas(Modifier.fillMaxSize()) {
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
                    // Also cover where each translated line falls, so an emoji beside a short original line
                    // doesn't show through the new text.
                    val layout = label.layout
                    for (i in 0 until layout.lineCount) {
                        drawRect(layout.getLineLeft(i), layout.getLineTop(i).toFloat(), layout.getLineRight(i), layout.getLineBottom(i).toFloat(), paint)
                    }
                    layout.draw(this)
                }
            }
        }
    }
}

/** [top] is where the layout's first line starts, in image pixels like the block's bounds. */
internal data class TranslatedLabel(
    val block: TranslationBlock,
    val background: Int,
    val layout: StaticLayout,
    val top: Int,
) {
    val text get() = layout.text.toString()

    /**
     * Each drawn word's characters, image-pixel bounds and direction, clipped to the box like the drawing.
     * Words come from [selectableRanges], so wrapped tokens and text without spaces stay selectable.
     */
    fun words(): List<Triple<IntRange, PixelRegion, Boolean>> {
        val box = block.bounds
        val path = Path()
        val rect = RectF()
        return selectableRanges(text, layout).mapNotNull { range ->
            path.reset()
            layout.getSelectionPath(range.first, range.last + 1, path)
            path.computeBounds(rect)
            if (rect.isEmpty) return@mapNotNull null
            val bounds = PixelRegion(
                box.left + floor(rect.left).toInt(), top + floor(rect.top).toInt(),
                box.left + ceil(rect.right).toInt(), top + ceil(rect.bottom).toInt(),
            ).intersection(box) ?: return@mapNotNull null
            Triple(range, bounds, layout.isRtlCharAt(range.first))
        }
    }
}

/**
 * Non-blank runs, cut where the layout wraps and between dictionary words, so Chinese, Japanese and
 * Thai select by word instead of by paragraph. Punctuation stays attached to the word before it.
 */
internal fun selectableRanges(text: String, layout: Layout): List<IntRange> {
    val cuts = BooleanArray(text.length + 1)
    val words = BreakIterator.getWordInstance().apply { setText(text) }
    var previousWord = false
    var start = words.first()
    var end = words.next()
    while (end != BreakIterator.DONE) {
        val word = words.ruleStatus != BreakIterator.WORD_NONE
        if (word && previousWord) cuts[start] = true
        // Full-width punctuation such as 、 and 。 ends a word but separates nothing, so the next word
        // still starts a new range. Spaces and ASCII punctuation keep "well-known" and "(Lisbon)" whole.
        if (word) previousWord = true else if (text[start].isWhitespace() || text[start].code < 128) previousWord = false
        start = end
        end = words.next()
    }
    for (line in 1 until layout.lineCount) cuts[layout.getLineStart(line)] = true
    return buildList {
        for (match in wordPattern.findAll(text)) {
            var from = match.range.first
            for (i in from + 1..match.range.last) {
                if (cuts[i]) {
                    add(from until i)
                    from = i
                }
            }
            add(from..match.range.last)
        }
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
    val cover = base.words.map { word ->
        val x = (word.bounds.left + word.bounds.right) / 2
        val y = (word.bounds.top + word.bounds.bottom) / 2
        strips.indexOfFirst { lines -> lines.any { x in it.left until it.right && y in it.top until it.bottom } }
    }
    // An original line that lost words keeps each remaining run as its own text, so a selection
    // across it never copies the replaced words between them.
    val split = base.words.indices.filter { cover[it] >= 0 }.mapTo(HashSet()) { base.words[it].block }
    val placed = BooleanArray(labels.size)
    val words = mutableListOf<SelectableWord>()
    val run = mutableListOf<SelectableWord>()
    fun flush() {
        if (run.isEmpty()) return
        val from = run.first().characters.first
        val original = base.blocks[run.first().block]
        val index = blocks.size
        blocks += original.copy(text = original.text.substring(from, run.last().characters.last + 1))
        run.mapTo(words) { it.copy(block = index, characters = it.characters.first - from..it.characters.last - from) }
        run.clear()
    }
    for ((i, word) in base.words.withIndex()) {
        val label = cover[i]
        when {
            label >= 0 -> {
                flush()
                if (!placed[label]) {
                    placed[label] = true
                    words += translated[label]
                }
            }
            word.block in split -> {
                if (run.isNotEmpty() && run.last().block != word.block) flush()
                run += word
            }
            else -> {
                flush()
                words += word
            }
        }
    }
    flush()
    for (label in labels.indices) if (!placed[label]) words += translated[label]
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
    var bestContrast = 4.5f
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

/**
 * Set the translation in the original's size, weight, line spacing and position. When it needs more room than
 * the block's bounds, close up the lines first, then shrink the text. StaticLayout handles script shaping, line
 * breaks and the translated paragraph's direction.
 */
internal fun fitTranslation(
    block: TranslationBlock,
    text: String,
    style: SourceStyle,
    centered: Boolean = false,
): TranslatedLabel {
    val box = block.bounds
    fun layout(size: Float, spacing: Float): StaticLayout {
        val paint = textPaint(size, style.weight).apply { color = style.foreground }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, box.width)
            .setAlignment(if (centered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(spacing, 1f)
            .build()
    }
    val glyphs = Rect()
    fun inkTop(layout: StaticLayout): Int {
        layout.paint.getTextBounds(text, 0, layout.getLineEnd(0), glyphs)
        return layout.getLineBaseline(0) + glyphs.top
    }
    fun inkBottom(layout: StaticLayout): Int {
        val last = layout.lineCount - 1
        layout.paint.getTextBounds(text, layout.getLineStart(last), layout.getLineEnd(last), glyphs)
        return layout.getLineBaseline(last) + glyphs.bottom
    }
    // Only the ink has to fit: a font's ascent and descent can reach past a tight row or button.
    fun fits(layout: StaticLayout) = inkBottom(layout) - inkTop(layout) <= box.height &&
        (0 until layout.lineCount).all { layout.getLineMax(it) <= box.width }

    // The original's extra space between lines, which is negative for a tightly set headline.
    val extra = style.pitch?.let { it / style.size - textPaint(UNIT).fontSpacing / UNIT } ?: 0f
    fun tight(size: Float) = layout(size, minOf(extra, 0f) * size)
    fun largest(maxLines: Int): Float {
        fun ok(size: Float) = tight(size).let { it.lineCount <= maxLines && fits(it) }
        if (ok(style.size)) return style.size
        var low = minOf(1f, style.size)
        var high = style.size
        while (high - low > 0.25f) {
            val mid = (low + high) / 2
            if (ok(mid)) low = mid else high = mid
        }
        return low
    }
    var size = largest(Int.MAX_VALUE)
    if (block.lines.size == 1 && size < style.size) {
        // Two lines squeezed into a label's row look crowded, so wrap only for clearly larger text.
        val oneLine = largest(1)
        if (oneLine >= size * 0.8f) size = oneLine
    }
    var result = tight(size)
    if (extra > 0f && result.lineCount > 1) {
        val room = (box.height - inkBottom(result) + inkTop(result)).toFloat() / (result.lineCount - 1)
        // Each line's position is rounded, so leave a pixel for it.
        result = layout(size, minOf(extra * size, room - 1f).coerceAtLeast(0f))
    }

    val top = if (block.lines.size == 1 && result.lineCount > 1) {
        box.top + (box.height - inkBottom(result) - inkTop(result)) / 2
    } else {
        // Sit on the original baseline. Smaller text moves up to keep the middle of its capitals in place.
        val capitals = if (block.lines.size == 1) (style.size - size) * 0.71f / 2 else 0f
        (style.baseline - capitals).roundToInt() - result.getLineBaseline(0)
    }
    val highest = box.top - inkTop(result)
    return TranslatedLabel(block, style.background, result, top.coerceIn(highest, maxOf(highest, box.bottom - inkBottom(result))))
}
