package com.snipsearch.ui.overlay

import android.app.assist.AssistStructure.ViewNode.TEXT_STYLE_BOLD
import android.app.assist.AssistStructure.ViewNode.TEXT_STYLE_ITALIC
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.magnifier
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path as ComposePath
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.ui.theme.SnipColors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

internal data class SelectableWord(
    val block: Int,
    val characters: IntRange,
    val bounds: PixelRegion,
    val rtl: Boolean,
)

internal fun selectionHandleAnchor(words: List<SelectableWord>, rects: List<Rect>, index: Int, start: Boolean): Offset {
    val rect = rects[index]
    return Offset(if (start != words[index].rtl) rect.left else rect.right, rect.bottom)
}

internal enum class SelectionHandle { START, END }

internal fun activeSelectionHandle(words: List<SelectableWord>, rects: List<Rect>, selection: IntRange?, handle: SelectionHandle): Offset? {
    if (selection == null || selection.isEmpty() || selection.first !in words.indices || selection.last !in words.indices) return null
    val start = handle == SelectionHandle.START
    return selectionHandleAnchor(words, rects, if (start) selection.first else selection.last, start)
}

internal val wordPattern = Regex("\\S+")

/** Positions are estimates from Android's view bounds, line baselines and text size. */
internal fun selectableWords(blocks: List<AssistTextBlock>, screen: PixelRegion): List<SelectableWord> = buildList {
    for ((index, block) in blocks.withIndex()) {
        val region = block.bounds
        if (region.width <= 0 || region.height <= 0) continue
        val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = block.textSize.takeIf { it.isFinite() && it > 0f }?.coerceAtMost(region.height.toFloat())
                ?: (region.height * 0.55f).coerceIn(8f, 56f)
            val styleBits = TEXT_STYLE_BOLD or TEXT_STYLE_ITALIC
            typeface = when (block.textStyle and styleBits) {
                styleBits -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
                TEXT_STYLE_BOLD -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                TEXT_STYLE_ITALIC -> Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
                else -> Typeface.DEFAULT
            }
        }
        // A single-line file name may be ellipsized. Keep its first line in place
        // and clip the word bounds instead of introducing a wrapped second line.
        val singleLine = block.baseline != null ||
            ('\n' !in block.text && region.height < paint.fontSpacing * 1.6f)
        val layoutWidth = if (singleLine) {
            maxOf(region.width, ceil(Layout.getDesiredWidth(block.text, paint)).toInt())
        } else {
            region.width
        }
        val layout = StaticLayout.Builder.obtain(block.text, 0, block.text.length, paint, layoutWidth)
            .setIncludePad(false)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .build()
        val left = if (layout.getParagraphDirection(0) < 0) region.right - layoutWidth else region.left
        val top = if (block.baseline != null) {
            block.baseline - layout.getLineBaseline(0)
        } else {
            region.top + (region.height - layout.height).coerceAtLeast(0) / 2
        }
        val path = Path()
        val rect = RectF()
        for (match in wordPattern.findAll(block.text)) {
            if (layout.getLineForOffset(match.range.first) != layout.getLineForOffset(match.range.last)) continue
            path.reset()
            layout.getSelectionPath(match.range.first, match.range.last + 1, path)
            path.computeBounds(rect)
            if (rect.isEmpty) continue
            val bounds = PixelRegion(
                left + floor(rect.left).toInt(), top + floor(rect.top).toInt(),
                left + ceil(rect.right).toInt(), top + ceil(rect.bottom).toInt(),
            ).intersection(region)?.intersection(screen) ?: continue
            add(SelectableWord(index, match.range, bounds, layout.isRtlCharAt(match.range.first)))
        }
    }
}

internal fun selectedText(
    blocks: List<AssistTextBlock>,
    words: List<SelectableWord>,
    selection: IntRange?,
): String {
    // Each run of neighbouring words keeps the text between them; a word left out ends the run.
    val runs = mutableListOf<MutableList<Int>>()
    for (index in selectedWords(words, selection)) {
        val run = runs.lastOrNull()
        if (run != null && run.last() == index - 1 && words[run.last()].block == words[index].block) run += index
        else runs += mutableListOf(index)
    }
    return runs.joinToString("\n") { run ->
        blocks[words[run.first()].block].text.substring(words[run.first()].characters.first, words[run.last()].characters.last + 1)
    }
}

/** A gesture that waits for OCR. A tap with something selected only [clears] it, or selects a word. */
internal data class PendingStroke(val points: List<Offset>, val density: Float, val clears: Boolean = false)

internal class PendingSelection {
    var stroke by mutableStateOf<PendingStroke?>(null)
        private set

    fun clear() { stroke = null }

    fun queue(points: List<Offset>, density: Float, intent: GestureIntent?, clears: Boolean = false) {
        stroke = when (intent) {
            GestureIntent.ClearSelection -> PendingStroke(listOf(points.first()), density, clears)
            GestureIntent.Ambiguous -> PendingStroke(points.toList(), density)
            else -> null
        }
    }

    fun take(): PendingStroke? = stroke.also { clear() }
}

/**
 * Text selection over the screenshot, and the start of an image selection where [onSuggestCrop]
 * is set: a lasso suggests its bounds, and a tap away from text suggests a small square around the
 * tap. With text selected, or an image ([imageSelected]), such a tap clears it instead: text through
 * [onSelect] and the image through [onClearImage]. A selection stays until a gesture replaces or
 * clears it, so an unclear stroke or an interrupted one leaves it alone.
 *
 * While [pending], a tap or an unclear stroke waits for OCR. [onQueued] is told whether it was a tap,
 * and [onUnclear] is called if the stroke still means nothing once the words are known.
 * [priorityGestures] sees each touch first, so a crop box drawn above can claim its own handles
 * and leave every other touch to this layer. Without [onSuggestCrop], a tap that neither hits a
 * word nor clears a selection calls [onEmptyTap]. [onDragging] is true while a finger is moving a
 * handle or drawing a stroke.
 */
@Composable
internal fun SelectableTextLayer(
    words: List<SelectableWord>,
    viewport: CropViewport,
    screen: PixelRegion,
    selection: IntRange?,
    onSelect: (IntRange?) -> Unit,
    modifier: Modifier = Modifier,
    pending: Boolean = false,
    onActiveHandle: (SelectionHandle) -> Unit = {},
    onSuggestCrop: ((PixelRegion) -> Unit)? = null,
    imageSelected: Boolean = false,
    onClearImage: () -> Unit = {},
    onQueued: (tap: Boolean) -> Unit = {},
    onUnclear: () -> Unit = {},
    priorityGestures: Modifier = Modifier,
    onEmptyTap: () -> Unit = {},
    onDragging: (Boolean) -> Unit = {},
) {
    val rects = selectableWordCanvasRects(words, screen, viewport)
    val highlighted = selectionHighlightRects(words, rects, selectedWords(words, selection))
    val trail = rememberSelectionGlowTrail(viewport, screen)
    val wordsState by rememberUpdatedState(words)
    val rectsState by rememberUpdatedState(rects)
    val current by rememberUpdatedState(selection)
    val update by rememberUpdatedState(onSelect)
    val updateHandle by rememberUpdatedState(onActiveHandle)
    val suggestCrop by rememberUpdatedState(onSuggestCrop)
    val pendingState by rememberUpdatedState(pending)
    val queued by rememberUpdatedState(onQueued)
    val emptyTap by rememberUpdatedState(onEmptyTap)
    val imageSelectedState by rememberUpdatedState(imageSelected)
    val clearImage by rememberUpdatedState(onClearImage)
    val unclear by rememberUpdatedState(onUnclear)
    val dragging by rememberUpdatedState(onDragging)
    val haptics = LocalHapticFeedback.current
    var lens by remember(viewport, screen) { mutableStateOf<TextLens?>(null) }
    var livePreview by remember(viewport, screen) { mutableStateOf<GesturePreview>(GesturePreview.None) }
    val queue = remember(viewport, screen) { PendingSelection() }
    val pendingStroke = queue.stroke
    val pendingOutline = rememberPendingOutline(pendingStroke?.points)
    val pendingAge = rememberPendingStrokeAge(pendingStroke?.points)
    val highlight = SnipColors.SnipBlueGlow

    // One light tick when a selection lands, not one for every word a finger crosses.
    fun landed() = haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)

    fun applyIntent(intent: GestureIntent?, density: Float, origin: Offset, clears: Boolean) {
        when (intent) {
            is GestureIntent.TextSelection -> {
                val liveWords = wordsState
                if (intent.range.first in liveWords.indices && intent.range.last in liveWords.indices) {
                    updateHandle(intent.activeHandle)
                    update(intent.range)
                    landed()
                }
            }
            is GestureIntent.ImageCrop -> {
                val clamped = intent.bounds.clampedTo(viewport.frame)
                val region = viewport.selection(
                    clamped,
                    CROP_LASSO_PADDING_DP * density,
                    CROP_LASSO_MIN_DP * density,
                )
                suggestCrop?.let { crop ->
                    update(null)
                    crop(region)
                    landed()
                }
            }
            GestureIntent.ClearSelection -> {
                val crop = suggestCrop
                if (clears || crop == null) {
                    update(null)
                    clearImage()
                } else {
                    crop(tapSquare(viewport, origin, density))
                    landed()
                }
            }
            GestureIntent.Ambiguous, null -> unclear()
        }
    }

    LaunchedEffect(pending, pendingStroke) {
        if (pending) return@LaunchedEffect
        val stroke = queue.take() ?: return@LaunchedEffect
        val intent = resolveReleasedGesture(
            released = true,
            rawPoints = stroke.points,
            wordRects = rectsState,
            density = stroke.density,
            allowImageCrop = suggestCrop != null,
        )
        applyIntent(intent, stroke.density, stroke.points.first(), stroke.clears)
    }

    Canvas(modifier.textLens { lens }.pointerInput(viewport, screen) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val p = down.position
            val downWords = wordsState
            val downRects = rectsState
            val previous = current
            val handle = hitTextSelectionHandle(
                downWords, downRects, previous, p, TEXT_HANDLE_RADIUS_DP.dp.toPx(),
            )
            if (handle != null && previous != null) {
                queue.clear()
                updateHandle(handle)
                val start = handle == SelectionHandle.START
                val fixed = if (start) previous.last else previous.first
                var end = if (start) previous.first else previous.last
                down.consume()
                // A handle hangs below its word. The word is picked at the middle of its row, a fixed
                // distance from the finger, so touching a handle never moves it.
                val grip = selectionHandleAnchor(downWords, downRects, end, start) - Offset(0f, downRects[end].height / 2) - p
                var reach = HandleReach(downWords, downRects)
                var reachRects = downRects
                var moved = false
                var finished = false
                try {
                    do {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        if (change.position != change.previousPosition) {
                            val liveWords = wordsState
                            val liveRects = rectsState
                            if (!moved) {
                                moved = true
                                dragging(true)
                            }
                            if (liveRects !== reachRects) {
                                reach = HandleReach(liveWords, liveRects)
                                reachRects = liveRects
                            }
                            if (fixed in liveWords.indices && fixed in liveRects.indices) {
                                val target = change.position + grip
                                end = reach.wordAt(target, fixed, end, COLUMN_MARGIN_DP.dp.toPx())
                                if (end in liveWords.indices) {
                                    // Past a row's end the lens stays on its last word, not on the gap beyond.
                                    val word = liveRects[end]
                                    lens = TextLens(Offset(target.x.coerceIn(word.left, word.right), word.center.y), change.position)
                                    updateHandle(if (end < fixed) SelectionHandle.START else SelectionHandle.END)
                                    update(minOf(fixed, end)..maxOf(fixed, end))
                                }
                            }
                        }
                        change.consume()
                        if (!change.pressed) finished = true
                    } while (change.pressed)
                } finally {
                    if (moved && !finished) {
                        // Something else took the gesture over, so the drag never happened.
                        updateHandle(handle)
                        update(previous)
                    }
                    lens = null
                    trail.clear()
                    if (moved) dragging(false)
                }
            } else if (suggestCrop == null && !pendingState) {
                queue.clear()
                var fixed = nearestWord(downRects, p, TAP_WORD_TOLERANCE_DP.dp.toPx())
                down.consume()
                trail.start(p, down.uptimeMillis)
                var moved = false
                try {
                    var range = if (fixed >= 0) fixed..fixed else null
                    var endpoint = SelectionHandle.END
                    do {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        if (change.position != change.previousPosition) {
                            val liveRects = rectsState
                            if (!moved && (change.position - p).getDistance() > viewConfiguration.touchSlop) {
                                moved = true
                                dragging(true)
                            }
                            if (change.pressed) trail.extend(change.position, change.uptimeMillis, density)
                            if (fixed < 0) {
                                fixed = firstCrossedWord(liveRects, change.previousPosition, change.position)
                            }
                            if (fixed >= 0 && fixed in liveRects.indices) {
                                val end = nearestWord(liveRects, change.position)
                                if (end >= 0) {
                                    endpoint = if (end < fixed) SelectionHandle.START else SelectionHandle.END
                                    range = minOf(fixed, end)..maxOf(fixed, end)
                                }
                            }
                        }
                        if (!change.pressed && change.previousPressed) {
                            if (range != null) {
                                updateHandle(endpoint)
                                update(range)
                                landed()
                            } else if (!moved) {
                                if (previous != null) update(null) else emptyTap()
                            }
                        }
                        change.consume()
                    } while (change.pressed)
                } finally {
                    if (moved) dragging(false)
                    trail.clear()
                }
            } else {
                if (!viewport.frame.contains(p) &&
                    nearestWord(downRects, p, TAP_WORD_TOLERANCE_DP.dp.toPx()) < 0
                ) {
                    return@awaitEachGesture
                }
                down.consume()
                queue.clear()
                val clears = previous != null || imageSelectedState
                val rawPoints = ArrayList<Offset>(64).apply { add(p) }
                trail.start(p, down.uptimeMillis)
                livePreview = GesturePreview.Neutral
                var released = false
                var moved = false
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        if (change.position != change.previousPosition) {
                            appendStrokeSample(rawPoints, change.position)
                            if (!moved && (change.position - p).getDistance() > viewConfiguration.touchSlop) {
                                moved = true
                                dragging(true)
                            }
                            if (change.pressed) {
                                trail.extend(change.position, change.uptimeMillis, density)
                                livePreview = previewGestureIntent(rawPoints, density, allowImageCrop = suggestCrop != null)
                            }
                        }
                        change.consume()
                        if (!change.pressed) {
                            released = change.previousPressed
                            break
                        }
                    }
                    val intent = resolveReleasedGesture(
                        released, rawPoints, rectsState, density, allowImageCrop = suggestCrop != null,
                    )
                    if (released && pendingState && intent !is GestureIntent.ImageCrop) {
                        queue.queue(rawPoints, density, intent, clears)
                        if (queue.stroke != null) queued(intent == GestureIntent.ClearSelection)
                    } else {
                        applyIntent(intent, density, rawPoints.first(), clears)
                    }
                } finally {
                    if (moved) dragging(false)
                    trail.clear()
                    livePreview = GesturePreview.None
                }
            }
        }
    }.then(priorityGestures)) {
        if (selection != null && selection.first in rects.indices && selection.last in rects.indices) {
            drawTextHighlight(highlighted)
            // The handles step aside for a new stroke, which may replace the selection.
            if (livePreview == GesturePreview.None) {
                for (endpoint in listOf(
                    selectionHandleAnchor(words, rects, selection.first, true),
                    selectionHandleAnchor(words, rects, selection.last, false),
                )) {
                    drawCircle(HANDLE_EDGE, 8.dp.toPx(), endpoint)
                    drawCircle(Color.White, 7.dp.toPx(), endpoint)
                    drawCircle(highlight, 5.dp.toPx(), endpoint)
                }
            }
        }
        when (val preview = livePreview) {
            GesturePreview.None -> Unit
            GesturePreview.Neutral -> Unit
            is GesturePreview.ImageCrop -> {
                val outline = preview.bounds.clampedTo(viewport.frame)
                drawRect(
                    Color.Black.copy(alpha = 0.28f),
                    outline.topLeft,
                    outline.size,
                    style = Stroke(4.dp.toPx()),
                )
                drawRect(
                    Color.White.copy(alpha = 0.65f),
                    outline.topLeft,
                    outline.size,
                    style = Stroke(2.dp.toPx()),
                )
            }
        }
        pendingOutline?.draw(this, pendingAge.longValue)
        pendingStroke?.points?.singleOrNull()?.let { drawPendingTap(it, pendingAge.longValue) }
        trail.draw(this)
    }
}

/**
 * A blue tint with a thin white line inside a dark one. The tint alone disappears on blue, and one
 * line on a background of its own shade; together they show on light, dark, blue and photo backgrounds.
 */
internal fun DrawScope.drawTextHighlight(rows: List<Rect>) {
    val corner = CornerRadius(3.dp.toPx())
    val shape = ComposePath()
    for (row in rows) shape.op(shape, ComposePath().apply { addRoundRect(RoundRect(row, corner)) }, PathOperation.Union)
    drawPath(shape, SnipColors.SnipBlueGlow.copy(alpha = 0.42f))
    drawPath(shape, HANDLE_EDGE, style = Stroke(3.dp.toPx()))
    drawPath(shape, Color.White, style = Stroke(1.25.dp.toPx()))
}

/** What the lens shows, and the finger it stays clear of. */
private class TextLens(val text: Offset, val finger: Offset)

/** Magnifies the text a handle is at, above the finger, or below it at the top of the screen. */
private fun Modifier.textLens(lens: () -> TextLens?): Modifier = magnifier(
    sourceCenter = { lens()?.text ?: Offset.Unspecified },
    magnifierCenter = {
        val now = lens()
        if (now == null) Offset.Unspecified else {
            val above = minOf(now.text.y, now.finger.y) - 72.dp.toPx()
            Offset(now.finger.x, if (above > 64.dp.toPx()) above else maxOf(now.text.y, now.finger.y) + 96.dp.toPx())
        }
    },
    zoom = 1.6f,
    size = DpSize(148.dp, 52.dp),
    cornerRadius = 26.dp,
    elevation = 6.dp,
)

/** How far past its column's edge a finger must be to pull a handle into another column. */
private const val COLUMN_MARGIN_DP = 20f
private val HANDLE_EDGE = SnipColors.Blue10.copy(alpha = 0.55f)

/** Side of the square a tap away from text selects, like circling a small area. */
internal const val TAP_SQUARE_DP = 100f

/** A [TAP_SQUARE_DP] square of image pixels centred on [tap], moved inside the image at its edges. */
internal fun tapSquare(viewport: CropViewport, tap: Offset, density: Float): PixelRegion =
    viewport.selection(Rect(tap, tap), 0f, TAP_SQUARE_DP * density)

private fun Rect.clampedTo(frame: Rect): Rect {
    val leftEdge = left.coerceIn(frame.left, frame.right)
    val topEdge = top.coerceIn(frame.top, frame.bottom)
    val rightEdge = right.coerceIn(frame.left, frame.right)
    val bottomEdge = bottom.coerceIn(frame.top, frame.bottom)
    return Rect(minOf(leftEdge, rightEdge), minOf(topEdge, bottomEdge), maxOf(leftEdge, rightEdge), maxOf(topEdge, bottomEdge))
}

internal fun selectionHighlightRects(
    words: List<SelectableWord>,
    rects: List<Rect>,
    selection: Iterable<Int>,
): List<Rect> {
    val result = mutableListOf<Rect>()
    var runBlock = -1
    var runRect: Rect? = null
    for (index in selection) {
        if (index !in words.indices || index !in rects.indices) continue
        val word = words[index]
        val currRect = rects[index]
        val currentRun = runRect
        val canMerge = currentRun != null &&
            word.block == runBlock &&
            abs(currRect.top - currentRun.top) <= maxOf(4f, currentRun.height * 0.2f) &&
            abs(currRect.bottom - currentRun.bottom) <= maxOf(4f, currentRun.height * 0.2f) &&
            maxOf(currRect.left - currentRun.right, currentRun.left - currRect.right, 0f) <=
            maxOf(currentRun.height * 2.0f, 32f)
        if (canMerge) {
            runRect = Rect(
                minOf(currentRun.left, currRect.left),
                minOf(currentRun.top, currRect.top),
                maxOf(currentRun.right, currRect.right),
                maxOf(currentRun.bottom, currRect.bottom),
            )
        } else {
            if (currentRun != null) result += currentRun
            runBlock = word.block
            runRect = currRect
        }
    }
    if (runRect != null) result += runRect
    return result
}

internal fun nearestWord(
    rects: List<Rect>,
    point: Offset,
    tolerance: Float = Float.POSITIVE_INFINITY,
    toleranceY: Float = tolerance,
): Int {
    var index = -1
    var best = Float.POSITIVE_INFINITY
    for ((candidate, rect) in rects.withIndex()) {
        val horizontal = maxOf(rect.left - point.x, point.x - rect.right, 0f)
        val vertical = maxOf(rect.top - point.y, point.y - rect.bottom, 0f)
        if (horizontal > tolerance || vertical > toleranceY) continue
        val distance = horizontal + 3 * vertical + 0.001f * abs(rect.center.y - point.y)
        if (distance < best) {
            best = distance
            index = candidate
        }
    }
    return index
}

// Find the earliest intersection along the drag, including words between pointer samples.
internal fun firstCrossedWord(rects: List<Rect>, from: Offset, to: Offset): Int {
    val delta = to - from
    var earliest = Float.POSITIVE_INFINITY
    var hit = -1
    for ((index, rect) in rects.withIndex()) {
        var enter = 0f
        var exit = 1f
        fun crossesAxis(start: Float, step: Float, low: Float, high: Float): Boolean {
            if (step == 0f) return start in low..high
            val a = (low - start) / step
            val b = (high - start) / step
            enter = maxOf(enter, minOf(a, b))
            exit = minOf(exit, maxOf(a, b))
            return enter <= exit
        }
        if (crossesAxis(from.x, delta.x, rect.left, rect.right) &&
            crossesAxis(from.y, delta.y, rect.top, rect.bottom) && enter < earliest
        ) {
            earliest = enter
            hit = index
        }
    }
    return hit
}
