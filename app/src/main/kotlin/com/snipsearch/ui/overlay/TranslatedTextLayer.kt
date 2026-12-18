package com.snipsearch.ui.overlay

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.icu.text.BreakIterator
import android.text.Layout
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

/**
 * Send wrapped sentences together. Keep independent columns, headings, labels and controls in their own boxes.
 * [ink] and [background] give a row's sampled colors when known, so a label, pill, grey button or byline
 * never joins differently styled text around it.
 */
internal fun translationBlocks(
    lines: List<OcrLine>,
    ink: (PixelRegion) -> Int? = { null },
    background: (PixelRegion) -> Int? = { null },
): List<TranslationBlock> {
    val paragraphs = mutableListOf<MutableList<Row>>()
    for (line in lines.sortedBy { it.words.firstOrNull()?.bounds?.top }) {
        val words = line.words
        var start = 0
        for (i in words.indices) {
            // The detector can return two widely separated labels as a single row, in either direction.
            // Use the taller neighbor so thin punctuation such as "–" or "•" never splits one line in two.
            val here = words[i].bounds
            val next = words.getOrNull(i + 1)?.bounds
            if (next != null && maxOf(next.left - here.right, here.left - next.right) < 2 * maxOf(here.height, next.height)) continue
            val text = line.text.substring(words[start].characters.first, words[i].characters.last + 1).trim()
            val bounds = words.subList(start, i + 1).map { it.bounds }.reduce(::union)
            val firstText = line.text.substring(words[start].characters)
            val firstWidth = if (start < i && firstText.none(Char::isLetterOrDigit)) {
                words[start + 1].bounds.right - words[start].bounds.left
            } else {
                words[start].bounds.width
            }
            val wordCount = i - start + 1
            start = i + 1
            if (bounds.width <= 0 || bounds.height <= 0) continue
            val hasLetters = text.any(Char::isLetter)
            if (!hasLetters && text.none(::isWrappedNumberOrUnitChar)) continue
            val row = Row(text, bounds, firstWidth, wordCount, ink(bounds), background(bounds), hasLetters)
            val paragraph = paragraphs.lastOrNull { canWrap(it, row) }
            if (paragraph != null) {
                paragraph.add(row)
            } else if (hasLetters) {
                paragraphs.add(mutableListOf(row))
            }
        }
    }
    // A number row joins only as part of a sentence: it must end that sentence ("1897.", "45 %.") or be followed by
    // more of it. A trailing counter or value ("Recent comments" / "42") stays apart, untranslated in place.
    for (rows in paragraphs) {
        while (rows.size > 1 && !rows.last().hasLetters && !endsSentence(rows.last().text)) rows.removeAt(rows.lastIndex)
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
    val background: Int?,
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
    val listParagraph = startsListItem(paragraph.first().text)
    val leftAligned = abs(previous.left - next.left) <= height / 2
    // A list item's later lines may hang under its text instead of its bullet or number.
    val hanging = listParagraph && next.left - paragraph.first().bounds.left in 0..height * 5 / 2
    // OCR boxes of one font vary with ascenders, descenders, accents and CJK, so allow a third.
    if (abs(previous.height - next.height) * 3 > height) return false
    if (gap !in -height / 6..height * 3 / 4) return false
    if (paragraph.size >= 2) {
        // A wider gap than the paragraph's own line spacing starts a new paragraph; OCR moves gaps a little.
        val maxPriorGap = (1 until paragraph.size).maxOf { paragraph[it].bounds.top - paragraph[it - 1].bounds.bottom }.coerceAtLeast(0)
        if (gap > maxPriorGap + height / 2) return false
    }
    if (!sameColor(last.ink, row.ink, INK_TOLERANCE) || !sameColor(last.background, row.background, BACKGROUND_TOLERANCE)) {
        return false
    }
    val rtl = isRtl(last.text) || isRtl(row.text)
    val rightAligned = abs(previous.right - next.right) <= height / 2 &&
        (rtl || (row.hasLetters && next.left <= previous.left + height / 2))
    if (!leftAligned && !rightAligned && !hanging) return false
    if (startsNewListItem(paragraph, row, leftAligned)) return false
    // A line wraps only when the next word didn't fit, so one ending well short of the margin ends its paragraph.
    val reachedMargin = if (rtl) {
        val leftMargin = minOf(next.left, paragraph.minOf { it.bounds.left })
        previous.left - row.firstWord - height / 2 <= leftMargin
    } else {
        previous.right + row.firstWord + height / 2 >= margin
    }
    if (!reachedMargin) return false
    // A short line ends its paragraph, such as a comment's last word above a "Translate to English" button.
    // Only a number row may be narrow mid-sentence ("zwischen 1894 und" / "1897" / "erbaut").
    if (last.hasLetters && previous.width < maxOf(4 * height, next.width * 2 / 3)) return false
    // Keep an all-caps kicker and a single-word label apart from the capitalized headline below. A lowercase start
    // continues the sentence, so "DO NOT" / "take with food" stays one block.
    if (paragraph.size == 1 && isAllCapsRow(last.text) && row.text.any(Char::isLowerCase) && startsWithUpperCaseLetter(row.text)) {
        return false
    }
    if (paragraph.size == 1 && last.wordCount == 1 && !isUnspacedScript(last.text) &&
        !last.text.endsWith("-") && startsWithUpperCaseLetter(row.text)
    ) {
        return false
    }
    if (!row.hasLetters) {
        if (paragraph.none { it.hasLetters }) return false
        if (endsSentence(last.text)) return false
        if (last.wordCount < 2 && paragraph.size == 1 && !isUnspacedScript(last.text)) return false
        if (isBareClockTime(row.text)) return false
    }
    return true
}

private const val BULLETS = "•·◦▪‣●○■"

private val DASH_BULLET = Regex("^[-–—*]\\s+\\S.*")
private val NUMBERED_LIST = Regex("^(\\d{1,3})[.)]\\s+\\S.*")
private val CLOCK_TIME = Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$")
private val ORDINAL_OR_ABBREV_END = Regex(".*(?:^|\\s)(?:\\d{1,2}|[\\p{L}]|ca|nr|dr|mr|mrs|ms|prof|st|vs|etc|usw|bzw|vgl|abb|art|abs|mio|mrd|z\\.b|d\\.h|u\\.a|e\\.g|i\\.e)\\.$", RegexOption.IGNORE_CASE)
private val ORDINAL_LEAD = Regex(".*(?:^|\\s)(?:am|im|vom|zum|zur|den|dem|der|die|das|des|seit|bis|ab)$", RegexOption.IGNORE_CASE)

private fun isWrappedNumberOrUnitChar(c: Char) = c.isDigit() || c in "%‰€$£¥°′″"

private fun startsListItem(text: String): Boolean =
    text.first() in BULLETS || DASH_BULLET.matches(text) || NUMBERED_LIST.matches(text)

private fun startsNewListItem(paragraph: List<Row>, row: Row, leftAligned: Boolean): Boolean {
    val text = row.text
    if (text.first() in BULLETS) return true
    if (leftAligned && DASH_BULLET.matches(text)) return true
    val numbered = NUMBERED_LIST.matchEntire(text) ?: return false
    val number = numbered.groupValues[1].toIntOrNull() ?: return false
    val lastText = paragraph.last().text
    if (NUMBERED_LIST.matches(paragraph.first().text)) return true
    if (endsSentence(lastText) || lastText.endsWith(":")) return true
    return leftAligned && number == 1 && !ORDINAL_LEAD.matches(lastText)
}

private fun isAllCapsRow(text: String): Boolean {
    var upper = 0
    for (c in text) {
        if (c.isLowerCase()) return false
        if (c.isUpperCase()) upper++
    }
    return upper >= 2
}

private fun startsWithUpperCaseLetter(text: String): Boolean {
    val first = text.firstOrNull(Char::isLetter) ?: return false
    return first.isUpperCase()
}

private fun isUnspacedScript(text: String): Boolean = text.any { c ->
    val script = Character.UnicodeScript.of(c.code)
    script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA ||
        script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.THAI
}

private fun isRtl(text: String): Boolean = text.any { c ->
    val dir = Character.getDirectionality(c)
    dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT || dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
}

private fun endsSentence(text: String): Boolean {
    val trimmed = text.trimEnd('"', '\'', '”', '’', '“', '‘', '»', '«', ')', ']', '}', '」', '』', '）', '】')
    val last = trimmed.lastOrNull() ?: return false
    if (last in "!?…。！？") return true
    return last == '.' && !ORDINAL_OR_ABBREV_END.matches(trimmed)
}

private fun isBareClockTime(text: String): Boolean = CLOCK_TIME.matches(text.trim())

private fun sameColor(a: Int?, b: Int?, tolerance: Int): Boolean {
    if (a == null || b == null) return true
    return abs(Color.red(a) - Color.red(b)) <= tolerance && abs(Color.green(a) - Color.green(b)) <= tolerance &&
        abs(Color.blue(a) - Color.blue(b)) <= tolerance
}

/** Antialiasing moves sampled ink a little; YouTube's grey (170) and white (241) text differ by 71. */
private const val INK_TOLERANCE = 48

/**
 * Edge background has less antialiasing. A tinted pill such as (220, 232, 255) differs from white by 35, while
 * two rows of a dark photo scrim may differ by about 32 and must stay together.
 */
private const val BACKGROUND_TOLERANCE = 33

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

/** A row's uniform edge background color for grouping, or null when uneven (such as text over a photo). */
internal fun rowBackground(source: Bitmap, row: PixelRegion): Int? {
    val box = row.intersection(PixelRegion(0, 0, source.width, source.height)) ?: return null
    fun sample(i: Int, y: Int) = source.getPixel(box.left + i * box.width / 32, y)
    val edges = List(32) { sample(it, if (it % 2 == 0) box.top else box.bottom - 1) }.sortedBy(Color::luminance)
    val median = edges[edges.size / 2]
    val light = Color.luminance(median)
    if (Color.luminance(edges[edges.size / 4]) < light - 0.1f || Color.luminance(edges[edges.size * 3 / 4]) > light + 0.1f) {
        return null
    }
    if (!sameColor(edges[edges.size / 4], median, BACKGROUND_TOLERANCE) ||
        !sameColor(edges[edges.size * 3 / 4], median, BACKGROUND_TOLERANCE)
    ) {
        return null
    }
    return median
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
