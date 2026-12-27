package com.snipsearch.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

internal enum class GestureDemo { CornerSwipe, Press, Drag, HoldCopy, HoldSearch, Circle, HoldChip, Translate, Back }

private class DemoColors(val content: Color, val accent: Color, val onAccent: Color, val touch: Color)

/**
 * A small drawing of one gesture. It plays twice when it appears and rests on the result, which is
 * all it shows with animations off. Decorative: the text beside it says the same.
 */
@Composable
internal fun GesturePicture(demo: GestureDemo) {
    val reducedMotion = rememberReducedMotion()
    val progress = remember(demo, reducedMotion) { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(demo, reducedMotion) {
        if (reducedMotion) return@LaunchedEffect
        repeat(PLAYS) { play ->
            progress.snapTo(0f)
            progress.animateTo(1f, tween(PLAY_MILLIS, easing = LinearEasing))
            if (play < PLAYS - 1) delay(PAUSE_MILLIS)
        }
    }
    val colors = DemoColors(
        content = MaterialTheme.colorScheme.outlineVariant,
        accent = MaterialTheme.colorScheme.primary,
        onAccent = MaterialTheme.colorScheme.onPrimary,
        touch = MaterialTheme.colorScheme.tertiary,
    )
    Canvas(
        Modifier.size(WIDTH.dp, HEIGHT.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        // Every drawing below uses a 96 by 72 grid.
        scale(size.width / WIDTH, size.height / HEIGHT, Offset.Zero) { draw(demo, progress.value, colors) }
    }
}

/** 0 before [from], 1 after [to]. */
private fun Float.phase(from: Float, to: Float) = ((this - from) / (to - from)).coerceIn(0f, 1f)

private fun DrawScope.draw(demo: GestureDemo, p: Float, colors: DemoColors) {
    // The touch ends with the gesture; the result stays.
    val lift = 1f - p.phase(0.85f, 0.95f)
    when (demo) {
        GestureDemo.CornerSwipe -> {
            textLines(colors)
            val swipe = p.phase(0.1f, 0.6f)
            val start = Offset(4f, 68f)
            val point = start + (Offset(44f, 34f) - start) * swipe
            drawLine(colors.touch.copy(alpha = 0.35f * lift), start, point, 7f, StrokeCap.Round)
            finger(point, colors, lift)
            drawRoundRect(
                colors.accent.copy(alpha = p.phase(0.6f, 0.8f)), Offset(2f, 2f), Size(92f, 68f), CornerRadius(14f), style = Stroke(3f),
            )
        }
        GestureDemo.Press -> {
            pill(Rect(24f, 24f, 72f, 48f), colors.accent)
            holdRing(Offset(48f, 36f), p.phase(0.1f, 0.7f), colors, lift)
        }
        GestureDemo.Drag -> {
            val drag = p.phase(0.1f, 0.75f)
            val end = 12f + 60f * drag
            if (drag > 0f) drawRoundRect(colors.accent.copy(alpha = 0.35f), Offset(10f, 27f), Size(end - 8f, 16f), CornerRadius(4f))
            textLines(colors)
            if (drag > 0f) for (x in listOf(10f, end + 2f)) drawCircle(colors.accent, 3.5f, Offset(x, 44f))
            finger(Offset(end, 38f), colors, lift)
        }
        GestureDemo.HoldCopy -> {
            val picked = p.phase(0.5f, 0.75f)
            for ((i, y) in listOf(16f, 56f).withIndex()) {
                val shown = p.phase(0.3f, 0.45f)
                val chosen = i == 0 && picked >= 1f
                pill(Rect(50f, y - 9f, 88f, y + 9f), (if (chosen) colors.accent else colors.content).copy(alpha = shown))
                // One block of text, or separate lines.
                val ink = (if (chosen) colors.onAccent else colors.accent).copy(alpha = shown)
                if (i == 0) drawRoundRect(ink, Offset(60f, y - 3f), Size(18f, 6f), CornerRadius(2f))
                else for (line in 0..2) drawLine(ink, Offset(60f, y - 4f + line * 4f), Offset(if (line == 1) 72f else 78f, y - 4f + line * 4f), 1.6f)
            }
            button(Offset(24f, 36f), colors) { ink ->
                drawRoundRect(ink, Offset(18f, 29f), Size(9f, 11f), CornerRadius(2f), style = Stroke(1.8f))
                drawRoundRect(ink, Offset(22f, 33f), Size(9f, 11f), CornerRadius(2f), style = Stroke(1.8f))
            }
            holdThenMove(Offset(24f, 36f), Offset(66f, 18f), p, picked, colors, lift)
        }
        GestureDemo.HoldSearch -> {
            val button = Offset(48f, 54f)
            val picked = p.phase(0.5f, 0.75f)
            val choices = listOf(Offset(18f, 34f), Offset(48f, 18f), Offset(78f, 34f))
            for ((i, at) in choices.withIndex()) {
                val shown = p.phase(0.3f, 0.45f)
                val chosen = i == 2 && picked >= 1f
                drawCircle((if (chosen) colors.accent else colors.content).copy(alpha = shown), if (chosen) 12f else 9f, at)
            }
            button(button, colors) { ink ->
                drawCircle(ink, 4.5f, button - Offset(1.5f, 1.5f), style = Stroke(2f))
                drawLine(ink, button + Offset(2f, 2f), button + Offset(6f, 6f), 2.4f, StrokeCap.Round)
            }
            holdThenMove(button, choices[2], p, picked, colors, lift)
        }
        GestureDemo.Circle -> {
            // A picture with a sun and a hill.
            drawRoundRect(colors.content, Offset(20f, 12f), Size(56f, 48f), CornerRadius(6f))
            drawCircle(colors.touch.copy(alpha = 0.6f), 6f, Offset(60f, 26f))
            drawPath(Path().apply { moveTo(26f, 54f); lineTo(42f, 28f); lineTo(58f, 54f); close() }, colors.accent.copy(alpha = 0.6f))
            val drawn = p.phase(0.05f, 0.7f)
            fun at(t: Float) = (-PI / 2 + 2 * PI * t).let { Offset(42f + 24f * cos(it).toFloat(), 40f + 21f * sin(it).toFloat()) }
            val cropped = p.phase(0.75f, 0.85f)
            val steps = (drawn * 40).toInt()
            for (i in 0 until steps) {
                drawLine(colors.touch.copy(alpha = 1f - cropped), at(i / 40f), at((i + 1) / 40f), 3f, StrokeCap.Round)
            }
            drawRoundRect(colors.accent.copy(alpha = cropped), Offset(18f, 19f), Size(48f, 42f), CornerRadius(6f), style = Stroke(3f))
            finger(at(drawn), colors, lift * (1f - cropped))
        }
        GestureDemo.HoldChip -> {
            val chip = Rect(12f, 24f, 84f, 48f)
            pill(chip, colors.accent)
            val copied = p.phase(0.7f, 0.8f)
            drawLine(colors.onAccent, Offset(38f, 36f), Offset(72f, 36f), 4f, StrokeCap.Round)
            // The link glyph becomes a check once the link is copied.
            if (copied < 0.5f) {
                for (x in listOf(22f, 28f)) drawCircle(colors.onAccent, 3.6f, Offset(x, 36f), style = Stroke(1.8f))
            } else {
                drawLine(colors.onAccent, Offset(20f, 36f), Offset(24f, 40f), 2.4f, StrokeCap.Round)
                drawLine(colors.onAccent, Offset(24f, 40f), Offset(31f, 32f), 2.4f, StrokeCap.Round)
            }
            holdRing(Offset(56f, 36f), p.phase(0.1f, 0.7f), colors, lift)
        }
        GestureDemo.Translate -> {
            val done = p.phase(0.4f, 0.75f)
            for ((i, y) in LINES.withIndex()) {
                val width = LINE_WIDTHS[i]
                drawLine(colors.content, Offset(12f, y), Offset(12f + width, y), 6f, StrokeCap.Round)
                if (done > 0f) drawLine(colors.accent, Offset(12f, y), Offset(12f + width * done, y), 6f, StrokeCap.Round)
            }
            holdRing(Offset(80f, 58f), p.phase(0.05f, 0.35f), colors, lift)
            drawCircle(colors.accent, 8f, Offset(80f, 58f))
        }
        GestureDemo.Back -> {
            val gone = p.phase(0.5f, 0.8f)
            textLines(colors)
            drawRoundRect(colors.accent.copy(alpha = 1f - gone), Offset(2f, 2f), Size(92f, 68f), CornerRadius(14f), style = Stroke(3f))
            val x = 3f + 30f * p.phase(0.1f, 0.5f)
            drawLine(colors.touch.copy(alpha = 0.35f * lift), Offset(3f, 36f), Offset(x, 36f), 7f, StrokeCap.Round)
            finger(Offset(x, 36f), colors, lift)
        }
    }
}

private fun DrawScope.textLines(colors: DemoColors) {
    for ((i, y) in LINES.withIndex()) drawLine(colors.content, Offset(12f, y), Offset(12f + LINE_WIDTHS[i], y), 6f, StrokeCap.Round)
}

private fun DrawScope.pill(rect: Rect, color: Color) = drawRoundRect(color, rect.topLeft, rect.size, CornerRadius(rect.height / 2))

private inline fun DrawScope.button(center: Offset, colors: DemoColors, icon: DrawScope.(Color) -> Unit) {
    drawCircle(colors.accent, 13f, center)
    icon(colors.onAccent)
}

private fun DrawScope.finger(at: Offset, colors: DemoColors, alpha: Float) {
    drawCircle(colors.touch.copy(alpha = 0.3f * alpha), 9f, at)
    drawCircle(colors.touch.copy(alpha = 0.9f * alpha), 9f, at, style = Stroke(1.8f))
}

/** A finger that stays put while a ring fills around it. */
private fun DrawScope.holdRing(at: Offset, held: Float, colors: DemoColors, alpha: Float) {
    if (held <= 0f) return
    finger(at, colors, alpha)
    drawArc(colors.touch.copy(alpha = alpha), -90f, 360f * held, false, at - Offset(13f, 13f), Size(26f, 26f), style = Stroke(2.4f))
}

private fun DrawScope.holdThenMove(from: Offset, to: Offset, p: Float, moved: Float, colors: DemoColors, alpha: Float) {
    if (moved <= 0f) holdRing(from, p.phase(0.05f, 0.35f), colors, alpha)
    else finger(from + (to - from) * moved, colors, alpha)
}

private const val WIDTH = 96f
private const val HEIGHT = 72f
private val LINES = listOf(20f, 35f, 50f)
private val LINE_WIDTHS = listOf(68f, 60f, 42f)
private const val PLAYS = 2
private const val PLAY_MILLIS = 2400
private const val PAUSE_MILLIS = 600L
