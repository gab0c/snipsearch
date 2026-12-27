package com.snipsearch.ui.overlay

import android.graphics.Paint
import android.graphics.PathMeasure
import android.os.SystemClock
import android.animation.ValueAnimator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.snipsearch.ui.theme.SnipColors
import kotlinx.coroutines.flow.collectLatest

private const val SPEED_MEMORY_MILLIS = 140L
private const val HALO_FADE_MILLIS = 240L
internal const val PENDING_SWEEP_MILLIS = 1400L
private val haloColor = SnipColors.SnipBlueGlow

@Composable
internal fun rememberSelectionGlowTrail(vararg keys: Any?): SelectionGlowTrail {
    val trail = remember(*keys) { SelectionGlowTrail() }
    LaunchedEffect(trail) {
        snapshotFlow { trail.lastMovementAt }.collectLatest { lastMovementAt ->
            if (lastMovementAt == null) return@collectLatest
            do {
                val now = withFrameNanos { SystemClock.uptimeMillis() }
                trail.advanceClock(now)
            } while (now - lastMovementAt < HALO_FADE_MILLIS)
        }
    }
    return trail
}

internal class SelectionGlowTrail {
    private var stroke = Path()
    private var lastPoint: Offset? = null
    private val halos = ArrayDeque<Halo>()
    private var lastSampleAt = 0L
    private var motion by mutableStateOf<Motion?>(null)
    private var frameTime by mutableLongStateOf(0L)

    val lastMovementAt: Long? get() = motion?.uptimeMillis

    fun start(point: Offset, uptimeMillis: Long) {
        clear()
        stroke.moveTo(point.x, point.y)
        lastPoint = point
        lastSampleAt = uptimeMillis
    }

    fun extend(point: Offset, uptimeMillis: Long, density: Float) {
        val previous = lastPoint ?: return
        val distance = (point - previous).getDistance()
        if (distance < density) return

        val elapsed = (uptimeMillis - lastSampleAt).coerceAtLeast(1L)
        val speed = distance / density / elapsed
        val previousWeight = (1f - elapsed.toFloat() / SPEED_MEMORY_MILLIS).coerceIn(0f, 0.55f)
        val smoothedSpeed = speed * (1f - previousWeight) + (motion?.speed ?: speed) * previousWeight
        val acceleration = (smoothedSpeed - (motion?.speed ?: smoothedSpeed)) / elapsed
        stroke.lineTo(point.x, point.y)
        lastPoint = point
        lastSampleAt = uptimeMillis
        val radius = haloRadiusDp(acceleration)
        halos.addLast(Halo(point, radius, uptimeMillis))
        motion = Motion(smoothedSpeed, uptimeMillis)
        frameTime = uptimeMillis
    }

    fun advanceClock(uptimeMillis: Long) {
        while (halos.isNotEmpty() && uptimeMillis - halos.first().time >= HALO_FADE_MILLIS) {
            halos.removeFirst()
        }
        frameTime = uptimeMillis
    }

    fun clear() {
        stroke = Path()
        lastPoint = null
        halos.clear()
        motion = null
    }

    fun draw(scope: DrawScope) = with(scope) {
        if (motion == null) return@with
        for (halo in halos) {
            val opacity = haloOpacity(frameTime - halo.time)
            val haloRadius = halo.radiusDp.dp.toPx()
            drawCircle(
                Brush.radialGradient(
                    0f to haloColor.copy(alpha = 0.12f * opacity),
                    0.35f to haloColor.copy(alpha = 0.06f * opacity),
                    1f to haloColor.copy(alpha = 0f),
                    center = halo.point,
                    radius = haloRadius,
                ),
                radius = haloRadius,
                center = halo.point,
            )
        }
        drawPath(
            stroke,
            Color.Black.copy(alpha = 0.4f),
            style = Stroke(7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawPath(
            stroke,
            Color.White,
            style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }

    private data class Halo(val point: Offset, val radiusDp: Float, val time: Long)
    private data class Motion(val speed: Float, val uptimeMillis: Long)
}

internal fun haloRadiusDp(accelerationDpPerMillisecondSquared: Float): Float {
    val acceleration = (accelerationDpPerMillisecondSquared / 0.02f).coerceIn(0f, 1f)
    return 48f - 26f * acceleration
}

internal fun haloOpacity(idleMillis: Long): Float {
    val progress = (idleMillis.toFloat() / HALO_FADE_MILLIS).coerceIn(0f, 1f)
    return 1f - progress * progress * (3f - 2f * progress)
}

@Composable
internal fun rememberPendingStrokeAge(points: List<Offset>?): androidx.compose.runtime.LongState {
    val age = remember(points) { mutableLongStateOf(0L) }
    LaunchedEffect(points) {
        if (points == null) return@LaunchedEffect
        if (!ValueAnimator.areAnimatorsEnabled()) {
            age.longValue = 180L
            return@LaunchedEffect
        }
        val start = SystemClock.uptimeMillis()
        while (true) {
            val now = withFrameNanos { SystemClock.uptimeMillis() }
            age.longValue = now - start
        }
    }
    return age
}

@Composable
internal fun rememberPendingOutline(points: List<Offset>?): PendingOutline? {
    val density = LocalDensity.current
    return remember(points, density) {
        if (points == null || points.size < 2) null
        else PendingOutline(points, with(density) { 6.dp.toPx() })
    }
}

internal fun pendingLapMillis(perimeterPx: Float, referenceWidthPx: Float): Double {
    // A straight screen-wide stroke has two long edges to travel per lap.
    val referencePerimeter = 2.0 * referenceWidthPx.coerceAtLeast(1f)
    return PENDING_SWEEP_MILLIS * maxOf(1.0, perimeterPx / referencePerimeter)
}

internal class PendingOutline(points: List<Offset>, width: Float) {
    private val contour = android.graphics.Path()
    private val measure: PathMeasure
    private val segment = android.graphics.Path()
    private val segmentPath = segment.asComposePath()
    private val centerline = Path()

    init {
        val nativeLine = android.graphics.Path().apply {
            moveTo(points.first().x, points.first().y)
            for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
        }
        centerline.addPath(nativeLine.asComposePath())
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = width
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }.getFillPath(nativeLine, contour)
        measure = PathMeasure(contour, true)
    }

    fun draw(scope: DrawScope, ageMillis: Long) = with(scope) {
        val length = measure.length
        if (length <= 0f) return@with
        drawPath(centerline, Color.Black.copy(alpha = 0.4f), style = Stroke(7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        val lapMillis = pendingLapMillis(length, size.minDimension)
        val phase = ((ageMillis % lapMillis) / lapMillis).toFloat()
        val fade = (ageMillis / 180f).coerceIn(0f, 1f)
        val opacity = fade * fade * (3f - 2f * fade)
        val halfSpan = minOf(length * 0.11f, 38.dp.toPx())
        for (chaser in 0..1) {
            val center = ((phase + chaser * 0.5f) % 1f) * length
            // Nested arcs add light toward the middle and feather both ends.
            for (layer in 0 until 12) {
                val span = halfSpan * (12 - layer) / 12f
                val start = (center - span + length) % length
                val end = start + 2f * span
                segment.rewind()
                measure.getSegment(start, minOf(end, length), segment, true)
                if (end > length) measure.getSegment(0f, end - length, segment, true)
                drawPath(segmentPath, haloColor.copy(alpha = 0.06f * opacity), style = Stroke(1.2.dp.toPx(), cap = StrokeCap.Butt))
                drawPath(segmentPath, haloColor.copy(alpha = 0.22f * opacity), style = Stroke(0.75.dp.toPx(), cap = StrokeCap.Butt))
            }
        }
        // Keep the white interior clear even where a tight bend overlaps the perimeter.
        drawPath(centerline, Color.White, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/**
 * Marks a tap that waits for OCR: a white ring at the finger's spot with a blue pulse spreading from
 * it, so the tap visibly registered. With animations off the ring stays still.
 */
internal fun DrawScope.drawPendingTap(point: Offset, ageMillis: Long) {
    val phase = (ageMillis % PENDING_TAP_PULSE_MILLIS) / PENDING_TAP_PULSE_MILLIS.toFloat()
    val ring = 11.dp.toPx()
    drawCircle(haloColor.copy(alpha = 0.55f * (1f - phase)), ring + phase * 14.dp.toPx(), point)
    drawCircle(Color.Black.copy(alpha = 0.4f), ring, point, style = Stroke(5.dp.toPx()))
    drawCircle(Color.White, ring, point, style = Stroke(3.dp.toPx()))
    drawCircle(Color.White, 3.dp.toPx(), point)
}

private const val PENDING_TAP_PULSE_MILLIS = 900L
