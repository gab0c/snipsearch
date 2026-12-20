package com.snipsearch.ui.overlay

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.icu.text.BreakIterator
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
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
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

internal data class TranslationBlock(
    val text: String,
    val bounds: PixelRegion,
    val lines: List<PixelRegion> = listOf(bounds),
)

/**
 * Send wrapped sentences together. Keep independent columns and controls in their own boxes. [ink] gives a
 * row's text color, when known, so a label never joins text of another color, such as a grey button or byline.
 */
internal fun translationBlocks(lines: List<OcrLine>, ink: (PixelRegion) -> Int? = { null }): List<TranslationBlock> {
    val paragraphs = mutableListOf<MutableList<Row>>()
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
            if (next != null && maxOf(next.left - here.right, here.left - next.right) < limit) continue
            val text = line.text.substring(words[start].characters.first, words[i].characters.last + 1).trim()
            val bounds = words.subList(start, i + 1).map { it.bounds }.reduce(::union)
            val firstWidth = words[start].bounds.width
            val wordCount = i - start + 1
            start = i + 1
            if (bounds.width <= 0 || bounds.height <= 0) continue
            val hasLetters = text.any(Char::isLetter)
            if (!hasLetters && text.none(::isWrappedNumberOrUnitChar)) continue
            val row = Row(text, bounds, firstWidth, wordCount, ink(bounds), hasLetters)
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
        TranslationBlock(rows.joinToString(" ") { it.text }, boxes.reduce(::union), boxes)
    }
}

private class Row(
    val text: String,
    val bounds: PixelRegion,
    val firstWord: Int,
    val wordCount: Int,
    val ink: Int?,
    val hasLetters: Boolean,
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
    val margin = maxOf(next.right, paragraph.maxOf { it.bounds.right })
    // A list item's second line may hang under its text instead of its bullet.
    val hanging = paragraph.size == 1 && paragraph.first().text.first() in BULLETS && next.left - previous.left in 0..2 * height
    val wraps = abs(previous.height - next.height) <= height / 3 &&
        gap in -height / 6..height * 3 / 4 &&
        // A short line ends its paragraph, such as a comment's last word above a "Translate to English" button.
        previous.width >= maxOf(4 * height, next.width * 2 / 3) &&
        // A line wraps only when the next word didn't fit, so one ending well short of the margin ends its paragraph.
        previous.right + row.firstWord + height >= margin &&
        (minOf(abs(previous.left - next.left), abs(previous.right - next.right)) <= height / 2 || hanging) &&
        row.text.first() !in BULLETS &&
        // A byline or button in another colour stays apart.
        (last.ink == null || row.ink == null || sameColor(last.ink, row.ink, INK_TOLERANCE))
    if (!wraps) return false
    if (!row.hasLetters) {
        // A number row only ends a wrapped sentence ("1897.", "45 %.", "18:30."), starting at the line's left edge.
        // A counter ("Recent comments" / "42"), a badge or a bare time stays apart, untranslated in place.
        if (!endsWithTerminator(row.text) || abs(previous.left - next.left) > height / 2) return false
        if (paragraph.none { it.hasLetters }) return false
        if (endsSentence(last.text)) return false
        if (last.wordCount < 2 && paragraph.size == 1 && !isUnspacedScript(last.text)) return false
    }
    return true
}

private const val BULLETS = "•·◦▪‣●○■"

private val ORDINAL_OR_ABBREV_END = Regex(".*(?:^|\\s)(?:\\d{1,2}|[\\p{L}]|ca|nr|dr|mr|mrs|ms|prof|st|vs|etc|usw|bzw|vgl|abb|art|abs|mio|mrd|z\\.b|d\\.h|u\\.a|e\\.g|i\\.e)\\.$", RegexOption.IGNORE_CASE)

private fun isWrappedNumberOrUnitChar(c: Char) = c.isDigit() || c in "%‰€$£¥°′″"

private fun isPunctuation(line: OcrLine, word: OcrWord): Boolean =
    line.text.substring(word.characters.first, word.characters.last + 1).none(Char::isLetterOrDigit)

private fun isDash(line: OcrLine, word: OcrWord): Boolean =
    line.text.substring(word.characters.first, word.characters.last + 1).all { it in "-–—" }

private fun isUnspacedScript(text: String): Boolean = text.any { c ->
    val script = Character.UnicodeScript.of(c.code)
    script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA ||
        script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.THAI
}

private fun endsSentence(text: String): Boolean {
    val trimmed = text.trimEnd('"', '\'', '”', '’', '“', '‘', '»', '«', ')', ']', '}', '」', '』', '）', '】')
    val last = trimmed.lastOrNull() ?: return false
    if (last in "!?…。！？") return true
    return last == '.' && !ORDINAL_OR_ABBREV_END.matches(trimmed)
}

private fun endsWithTerminator(text: String): Boolean =
    text.trimEnd('"', '\'', '”', '’', '“', '‘', '»', '«', ')', ']', '}', '」', '』', '）', '】').lastOrNull()?.let { it in ".!?…。！？" } == true

private fun sameColor(a: Int, b: Int, tolerance: Int): Boolean {
    return abs(Color.red(a) - Color.red(b)) <= tolerance && abs(Color.green(a) - Color.green(b)) <= tolerance &&
        abs(Color.blue(a) - Color.blue(b)) <= tolerance
}

/** Antialiasing moves sampled ink a little; YouTube's grey (170) and white (241) text differ by 71. */
private const val INK_TOLERANCE = 48

/** Allow slight background gradients, but keep a stricter threshold than for antialiased ink. */
private const val BACKGROUND_TOLERANCE = 16

/**
 * A row's text color for grouping, or null when unclear: an uneven background such as a photo, or too few
 * contrasting samples. The upper quartile of the contrasting samples resists antialiasing and a stray pixel.
 */
internal fun rowInk(source: Bitmap, row: PixelRegion): Int? {
    val box = row.intersection(PixelRegion(0, 0, source.width, source.height)) ?: return null
    fun sample(i: Int, y: Int) = source.getPixel(box.left + i * box.width / 32, y)
    val edges = List(32) { sample(it, if (it % 2 == 0) box.top else box.bottom - 1) }.map(Color::luminance).sorted()
    val light = edges[edges.size / 2]
    if (edges[edges.size / 4] < light - 0.1f || edges[edges.size * 3 / 4] > light + 0.1f) return null
    fun contrast(color: Int) = Color.luminance(color).let { (maxOf(it, light) + 0.05f) / (minOf(it, light) + 0.05f) }
    val ink = (1..3).flatMap { r -> List(32) { sample(it, box.top + r * box.height / 4) } }.filter { contrast(it) > 3f }
    return if (ink.size < 4) null else ink.sortedBy(::contrast)[ink.size * 3 / 4]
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
            blocks.mapIndexedNotNull { index, block ->
                val text = translations[index]
                if (text.isBlank() || text == block.text) return@mapIndexedNotNull null
                val (background, foreground) = sampleColors(source, block.lines.first())
                val centered = block.lines.size == 1 &&
                    abs(block.bounds.left + block.bounds.right - source.width) <= block.bounds.height / 2
                val space = labelSpace(source, block, blocks, text, centered, background, row)
                // Keep the original line strips for erasing and replacing OCR words. Only the layout
                // and its selectable word bounds get the extra space.
                val expanded = block.copy(bounds = space)
                TranslatedLabel(expanded, background, fitTranslation(expanded, text, foreground, centered))
            }
        } finally {
            row.fill(0)
        }
    } ?: emptyList()
}

/**
 * A short label can become much wider in another script. Borrow only flat background beside
 * a single row, keeping its leading edge (or a centred heading's midpoint) fixed. Split the
 * gap between neighbours so two translations cannot claim the same pixels.
 */
private fun labelSpace(
    source: Bitmap,
    block: TranslationBlock,
    blocks: List<TranslationBlock>,
    text: String,
    centered: Boolean,
    background: Int,
    row: IntArray,
): PixelRegion {
    val box = block.bounds
    if (block.lines.size != 1 || box.left < 0 || box.top < 0 ||
        box.right > source.width || box.bottom > source.height) return box

    // OCR bounds hug the ink. Leave room for the font's ascent and descent, equally on both sides.
    var padding = minOf(box.height / 5, box.top, source.height - box.bottom)
    var left = 0
    var right = source.width
    for (other in blocks) {
        if (other === block) continue
        val b = other.bounds
        val gap = maxOf(b.top - box.bottom, box.top - b.bottom)
        if (gap >= padding + b.height / 5) continue
        when {
            b.left >= box.right -> right = minOf(right, (box.right + b.left) / 2)
            b.right <= box.left -> left = maxOf(left, (box.left + b.right + 1) / 2)
            else -> padding = minOf(padding, gap.coerceAtLeast(0) / 2)
        }
    }
    fun clear(y: Int): Boolean {
        source.getPixels(row, 0, box.width, box.left, y, box.width, 1)
        return (0 until box.width).all { sameColor(row[it], background, BACKGROUND_TOLERANCE) }
    }
    for (d in 1..padding) {
        if (!clear(box.top - d) || !clear(box.bottom + d - 1)) {
            padding = d - 1
            break
        }
    }

    val rtl = TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(text, 0, text.length)
    if (!centered) {
        if (rtl) right = box.right else left = box.left
    }
    // Read a row at a time, narrowing at the first non-background pixel. This catches
    // icons, rules and numbers too, even when they didn't produce a translation block.
    val margin = box.height / 5
    for (y in box.top - padding until box.bottom + padding) {
        if (left == box.left && right == box.right) break
        source.getPixels(row, left, source.width, left, y, right - left, 1)
        for (x in box.left - 1 downTo left) {
            if (!sameColor(row[x], background, BACKGROUND_TOLERANCE)) {
                left = minOf(box.left, x + 1 + margin)
                break
            }
        }
        for (x in box.right until right) {
            if (!sameColor(row[x], background, BACKGROUND_TOLERANCE)) {
                right = maxOf(box.right, x - margin)
                break
            }
        }
    }
    if (centered) {
        val extra = minOf(box.left - left, right - box.right)
        left = box.left - extra
        right = box.right + extra
    }
    return PixelRegion(left, box.top - padding, right, box.bottom + padding)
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

internal data class TranslatedLabel(val block: TranslationBlock, val background: Int, val layout: StaticLayout) {
    val text get() = layout.text.toString()

    /** Where the layout's first line starts, vertically centred in the paragraph's box. */
    val top get() = block.bounds.top + (block.bounds.height - layout.height) / 2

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
internal fun fitTranslation(
    block: TranslationBlock,
    text: String,
    foreground: Int,
    centered: Boolean = false,
): StaticLayout {
    val box = block.bounds
    fun layout(size: Int): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size.toFloat()
            color = foreground
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, box.width)
            .setAlignment(if (centered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .build()
    }
    var low = 1
    var high = if (block.lines.size == 1) box.height else block.lines.maxOf { it.height }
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
