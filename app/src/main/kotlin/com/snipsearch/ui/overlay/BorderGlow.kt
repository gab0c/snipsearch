package com.snipsearch.ui.overlay

import android.graphics.PathMeasure
import android.graphics.RectF
import android.provider.Settings
import android.view.DisplayShape
import android.view.RoundedCorner
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.snipsearch.ui.theme.SnipColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

internal const val GLOW_FADE_IN_MILLIS = 300
internal const val TRACE_FADE_IN_MILLIS = 180
internal const val COMET_LAP_MILLIS = 3600L
internal const val COMET_TAIL_MILLIS = 1370L
internal const val COMET_COUNT = 2
internal const val COMET_TAIL_SAMPLES = 52
internal const val COMET_SLOWDOWN = 0.75f
internal const val TRACE_LEAD_FRACTION = 0.05f
internal const val GLOW_LAYER_COUNT = 16
internal const val GLOW_EXTENT_DP = 24f
internal const val GLOW_PEAK_ALPHA = 0.72f

private const val LAP_NANOS = COMET_LAP_MILLIS * 1_000_000L
private const val TAIL_FEATHER_MAX_LAP = 0.035f
private const val TIP_MERGE_START = 0.78f

private val glowColor = SnipColors.SnipBlueGlow

private enum class GlowPhase {
    LOADING,
    MERGING,
    SETTLED,
}

internal fun traceTailLapSpan(): Float = COMET_TAIL_MILLIS.toFloat() / COMET_LAP_MILLIS

internal fun traceMergeGapLap(): Float = (1f / COMET_COUNT) - traceTailLapSpan()

internal fun mergeDurationMillis(gapLap: Float): Long =
    (140f + 220f * gapLap.coerceIn(0f, 1f)).coerceIn(160f, 260f).toLong()

/**
 * Soft glow that hugs all four screen edges and follows the display's rounded corners. While
 * [loading] is true, two luminous traces grow progressively along the edges they have swept;
 * when loading completes, their fronts quickly sweep the remaining gap while the feathered tails
 * grow smoothly into the settled border glow. [widthFactor] scales the glow's reach, read at draw
 * time, so a back swipe can thin it without recomposing. The composable is non-interactive and
 * stops its frame loop once settled.
 */
@Composable
internal fun BorderGlow(loading: Boolean, modifier: Modifier = Modifier, widthFactor: () -> Float = { 1f }) {
    val view = LocalView.current
    val context = LocalContext.current
    val reducedMotion = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val traceWanted = loading && !reducedMotion
    val tailSpan = traceTailLapSpan()

    var phase by remember { mutableStateOf(if (traceWanted) GlowPhase.LOADING else GlowPhase.SETTLED) }
    val steadyGlowAlpha = remember { Animatable(if (traceWanted) 0f else 1f) }
    val entrance = remember { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!reducedMotion) entrance.animateTo(1f, tween(GLOW_FADE_IN_MILLIS, easing = FastOutSlowInEasing))
    }
    var elapsedNanos by remember { mutableLongStateOf(0L) }
    var mergeStartNanos by remember { mutableLongStateOf(0L) }
    var mergeStartLap by remember { mutableFloatStateOf(0f) }
    var mergeStartDrawnSpan by remember { mutableFloatStateOf(0f) }
    var mergeGapLap by remember { mutableFloatStateOf(0f) }
    var mergeDurationNanos by remember { mutableLongStateOf(1L) }

    LaunchedEffect(traceWanted) {
        if (traceWanted) {
            val hadSteady = phase == GlowPhase.SETTLED || steadyGlowAlpha.value > 0f
            phase = GlowPhase.LOADING
            if (hadSteady) {
                steadyGlowAlpha.animateTo(0f, tween(TRACE_FADE_IN_MILLIS, easing = FastOutSlowInEasing))
            }
        } else {
            when (phase) {
                GlowPhase.LOADING -> {
                    val elapsedLap = elapsedNanos.toFloat() / LAP_NANOS
                    val drawn = min(elapsedLap, tailSpan)
                    val gap = ((1f / COMET_COUNT) - drawn).coerceAtLeast(0f)
                    mergeStartNanos = elapsedNanos
                    mergeStartLap = wrap01(elapsedLap)
                    mergeStartDrawnSpan = drawn
                    mergeGapLap = gap
                    mergeDurationNanos = mergeDurationMillis(gap) * 1_000_000L
                    phase = GlowPhase.MERGING
                }
                GlowPhase.MERGING, GlowPhase.SETTLED -> Unit
            }
        }
    }

    val running = phase == GlowPhase.LOADING || phase == GlowPhase.MERGING
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        elapsedNanos = 0L
        var start = -1L
        while (true) {
            withFrameNanos { now ->
                if (start < 0L) start = now
                elapsedNanos = now - start
            }
            if (phase == GlowPhase.MERGING) {
                val mergeElapsed = (elapsedNanos - mergeStartNanos).coerceAtLeast(0L)
                if (mergeElapsed >= mergeDurationNanos) {
                    steadyGlowAlpha.snapTo(1f)
                    phase = GlowPhase.SETTLED
                    break
                }
            }
        }
    }

    val layers = remember { glowLayers(GLOW_LAYER_COUNT, GLOW_EXTENT_DP, GLOW_PEAK_ALPHA) }
    val tracePath = remember { Path() }
    var layoutSize by remember { mutableStateOf(IntSize.Zero) }
    var geometry by remember { mutableStateOf<DisplayGeometry?>(null) }

    // The overlay fills the host view. Recheck after layout, including when insets arrive
    // piecemeal without a size change. Leave Compose's own insets listener untouched.
    DisposableEffect(view) {
        val observer = view.viewTreeObserver
        val refresh = ViewTreeObserver.OnGlobalLayoutListener {
            geometry = readDisplayGeometry(view, layoutSize)
        }
        observer.addOnGlobalLayoutListener(refresh)
        onDispose {
            if (observer.isAlive) observer.removeOnGlobalLayoutListener(refresh)
        }
    }

    val outline = remember(layoutSize, geometry) {
        val screen = geometry ?: return@remember null
        if (layoutSize.width <= 0 || layoutSize.height <= 0) return@remember null
        val radii = screen.radii
        screen.shape?.path?.let { displayPerimeter(it, screen.origin, layoutSize) }
            ?: RoundedPerimeter(
                layoutSize.width.toFloat(), layoutSize.height.toFloat(),
                radii.topLeft, radii.topRight, radii.bottomRight, radii.bottomLeft,
            )
    }
    val borderPath = remember(outline) { outline?.closedPath() }

    Canvas(
        modifier
            .graphicsLayer { alpha = entrance.value; clip = true }
            .onSizeChanged {
                layoutSize = it
                geometry = readDisplayGeometry(view, it)
            },
    ) {
        val perimeter = outline ?: return@Canvas
        val closedPath = borderPath ?: return@Canvas
        // Strokes are centered on the display edge: increasing their width reveals the
        // halo inward without moving the outline away from the physical corners.
        val widthScale = entrance.value * widthFactor().coerceIn(0f, 1f)
        if (widthScale <= 0f) return@Canvas

        when (phase) {
            GlowPhase.SETTLED -> drawGlowStack(closedPath, layers, 1f, widthScale)
            GlowPhase.LOADING -> {
                val steadyOpacity = steadyGlowAlpha.value
                if (steadyOpacity > 0f) {
                    drawGlowStack(closedPath, layers, steadyOpacity, widthScale)
                }
                val elapsedLap = elapsedNanos.toFloat() / LAP_NANOS
                val drawnSpan = min(elapsedLap, tailSpan)
                if (drawnSpan > 1e-4f) {
                    repeat(COMET_COUNT) { index ->
                        val headLap = wrap01(elapsedLap + index.toFloat() / COMET_COUNT)
                        drawGlowTrace(
                            outline = perimeter,
                            layers = layers,
                            headLap = headLap,
                            drawnAtFreeze = drawnSpan,
                            tailSpan = tailSpan,
                            extraLap = 0f,
                            mergeProgress = 0f,
                            scratchPath = tracePath,
                            widthScale = widthScale,
                        )
                    }
                }
            }
            GlowPhase.MERGING -> {
                val mergeElapsed = (elapsedNanos - mergeStartNanos).coerceAtLeast(0L)
                val p = if (mergeDurationNanos > 0L) (mergeElapsed.toFloat() / mergeDurationNanos).coerceIn(0f, 1f) else 1f
                if (p >= 1f) {
                    drawGlowStack(closedPath, layers, 1f, widthScale)
                } else {
                    val extraLap = p * mergeGapLap
                    repeat(COMET_COUNT) { index ->
                        val headLap = wrap01(mergeStartLap + index.toFloat() / COMET_COUNT + extraLap)
                        drawGlowTrace(
                            outline = perimeter,
                            layers = layers,
                            headLap = headLap,
                            drawnAtFreeze = mergeStartDrawnSpan,
                            tailSpan = tailSpan,
                            extraLap = extraLap,
                            mergeProgress = p,
                            scratchPath = tracePath,
                            widthScale = widthScale,
                        )
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawGlowStack(path: Path, layers: List<GlowLayer>, alpha: Float, widthScale: Float) {
    if (alpha <= 0f) return
    for (layer in layers) {
        drawPath(
            path,
            glowColor.copy(alpha = (layer.alpha * alpha).coerceIn(0f, 1f)),
            style = Stroke(2f * layer.halfWidthDp.dp.toPx() * widthScale),
        )
    }
}

private fun DrawScope.drawGlowTrace(
    outline: GlowPerimeter,
    layers: List<GlowLayer>,
    headLap: Float,
    drawnAtFreeze: Float,
    tailSpan: Float,
    extraLap: Float,
    mergeProgress: Float,
    scratchPath: Path,
    widthScale: Float,
) {
    val arcSpan = drawnAtFreeze + extraLap
    if (arcSpan <= 1e-4f) return
    val samples = ((COMET_TAIL_SAMPLES * (arcSpan / tailSpan)).toInt()).coerceIn(12, 72)
    val distances = traceSegmentDistances(outline, headLap, arcSpan, samples, COMET_SLOWDOWN)
    val segments = samples - 1
    for (i in 0 until segments) {
        val dStart = distances[i + 1]
        val dEnd = distances[i]
        if (dEnd - dStart <= 1e-3f) continue
        val backLap = arcSpan * (i + 0.5f) / segments
        val profile = traceProfile(backLap, drawnAtFreeze, tailSpan, extraLap, mergeProgress)
        if (profile.alphaScale <= 0.002f) continue
        scratchPath.rewind()
        outline.appendSegment(scratchPath, dStart, dEnd)
        for (layer in layers) {
            drawPath(
                scratchPath,
                glowColor.copy(alpha = (layer.alpha * profile.alphaScale).coerceIn(0f, 1f)),
                style = Stroke(
                    width = 2f * layer.halfWidthDp.dp.toPx() * profile.widthScale * widthScale,
                    cap = StrokeCap.Butt,
                    join = StrokeJoin.Miter,
                ),
            )
        }
    }
}

internal data class CornerRadii(
    val topLeft: Float,
    val topRight: Float,
    val bottomRight: Float,
    val bottomLeft: Float,
) {
    companion object {
        val None = CornerRadii(0f, 0f, 0f, 0f)
    }
}

private data class DisplayGeometry(val shape: DisplayShape?, val origin: IntOffset, val radii: CornerRadii)

private fun readDisplayGeometry(view: View, size: IntSize): DisplayGeometry {
    val insets = view.rootWindowInsets
    val display = view.display
    val location = IntArray(2)
    view.getLocationInWindow(location)
    val windowOrigin = IntOffset(location[0], location[1])
    view.getLocationOnScreen(location)
    val screenOrigin = IntOffset(location[0], location[1])
    val radii = resolveCornerRadii(
        size, windowOrigin, screenOrigin,
        windowCorner = { insets?.getRoundedCorner(it) },
        displayCorner = { display?.getRoundedCorner(it) },
    )
    val windowShape = insets?.displayShape
    return if (windowShape != null) DisplayGeometry(windowShape, windowOrigin, radii)
        else DisplayGeometry(display?.shape, screenOrigin, radii)
}

/**
 * Insets report window coordinates and can omit individual corners. Fall back to the same
 * physical corner in screen coordinates, never to a neighbouring corner or a fixed phone radius.
 * An edge already inside the corner's centre (e.g. a split window) stays square.
 */
internal fun resolveCornerRadii(
    size: IntSize,
    windowOrigin: IntOffset,
    screenOrigin: IntOffset,
    windowCorner: (Int) -> RoundedCorner?,
    displayCorner: (Int) -> RoundedCorner?,
): CornerRadii {
    fun radius(position: Int, left: Boolean, top: Boolean): Float {
        fun local(corner: RoundedCorner?, origin: IntOffset): Float? {
            if (corner == null || corner.radius <= 0) return null
            val center = corner.center
            val x = center.x - origin.x
            val y = center.y - origin.y
            val dx = if (left) x else size.width - x
            val dy = if (top) y else size.height - y
            if (dx !in 1..size.width || dy !in 1..size.height) return null
            // Clamp a partially visible corner to the available run on both edges.
            return minOf(corner.radius, dx, dy).toFloat()
        }
        return local(windowCorner(position), windowOrigin)
            ?: local(displayCorner(position), screenOrigin)
            ?: 0f
    }
    return CornerRadii(
        radius(RoundedCorner.POSITION_TOP_LEFT, left = true, top = true),
        radius(RoundedCorner.POSITION_TOP_RIGHT, left = false, top = true),
        radius(RoundedCorner.POSITION_BOTTOM_RIGHT, left = false, top = false),
        radius(RoundedCorner.POSITION_BOTTOM_LEFT, left = true, top = false),
    )
}

/** One stroke of the glow stack. [halfWidthDp] is the inward reach from the path. */
internal data class GlowLayer(val halfWidthDp: Float, val alpha: Float)

/** Opacity and stroke-width multipliers along a glowing perimeter trace (`0` = tip, `1` = tail). */
internal data class TraceSampleProfile(val alphaScale: Float, val widthScale: Float)

private fun smoothstep(x: Float): Float {
    val u = x.coerceIn(0f, 1f)
    return u * u * (3f - 2f * u)
}

/**
 * Computes opacity and stroke-width scales [backLap] behind the leading front for a trace whose
 * loading length at merge start is [drawnAtFreeze] (capped at [tailSpan]) and whose front has
 * swept [extraLap] further during completion merge (`mergeProgress` advancing `0 -> 1`).
 *
 * The trailing end remains softly feathered to `0` against any unlit gap until the opposing front
 * kisses it during the final stretch (`TIP_MERGE_START..1`), avoiding abrupt cut-off edges.
 */
internal fun traceProfile(
    backLap: Float,
    drawnAtFreeze: Float,
    tailSpan: Float,
    extraLap: Float = 0f,
    mergeProgress: Float = 0f,
): TraceSampleProfile {
    val arcSpan = drawnAtFreeze + extraLap
    if (arcSpan <= 1e-5f) return TraceSampleProfile(0f, 0.45f)
    val leadLap = min(TRACE_LEAD_FRACTION * tailSpan, arcSpan * 0.40f)
    val p = mergeProgress.coerceIn(0f, 1f)
    val peakAlpha = 1.12f + (1f - 1.12f) * p
    val tipMerge = smoothstep((p - TIP_MERGE_START) / (1f - TIP_MERGE_START))

    if (backLap < leadLap) {
        val lead = smoothstep(backLap / leadLap)
        val loadingWidth = 0.45f + 0.55f * lead
        return TraceSampleProfile(
            alphaScale = peakAlpha * (lead + (1f - lead) * tipMerge),
            widthScale = loadingWidth + (1f - loadingWidth) * tipMerge,
        )
    }

    val bodySpan = (arcSpan - leadLap).coerceAtLeast(1e-5f)
    val olderSpan = (drawnAtFreeze - leadLap).coerceAtLeast(0f)
    val grownAlpha: Float
    val grownWidth: Float
    if (olderSpan > 1e-5f && backLap > leadLap + extraLap) {
        val t = ((backLap - leadLap - extraLap) / olderSpan).coerceIn(0f, 1f)
        val baseAlpha = (1f - t).pow(1.45f)
        val loadingWidth = 0.50f + 0.50f * (1f - t).pow(0.7f)
        grownAlpha = baseAlpha + (1f - baseAlpha) * p
        grownWidth = loadingWidth + (1f - loadingWidth) * p
    } else {
        // Newly swept border behind the leading nose: zero tail decay.
        grownAlpha = 1f
        grownWidth = 1f
    }

    // Keep the trailing end softly feathered to 0 against the unlit gap until the opposing
    // leading front physically meets it during the final stretch (tipMerge: 0 -> 1).
    val distFromTailEnd = (arcSpan - backLap).coerceAtLeast(0f)
    val tailFeatherLap = min(TAIL_FEATHER_MAX_LAP, bodySpan * 0.45f).coerceAtLeast(1e-5f)
    val backEdge = smoothstep(distFromTailEnd / tailFeatherLap)
    val backFeather = backEdge + (1f - backEdge) * tipMerge

    return TraceSampleProfile(
        alphaScale = peakAlpha * grownAlpha * backFeather,
        widthScale = 0.45f + (grownWidth - 0.45f) * backFeather,
    )
}

/**
 * Stroke stack whose composite opacity falls off smoothly from [peakAlpha] at the path to zero
 * at [extentDp]. Layers are ordered from the narrowest to the widest. Each layer's alpha is
 * chosen so that stacking all layers that cover a given distance reproduces the target profile.
 */
internal fun glowLayers(count: Int, extentDp: Float, peakAlpha: Float): List<GlowLayer> {
    val composite = FloatArray(count) { index ->
        val distance = index.toFloat() / count
        peakAlpha * (1f - distance).pow(2.4f)
    }
    return List(count) { index ->
        val covered = composite[index]
        val outer = if (index + 1 < count) composite[index + 1] else 0f
        GlowLayer(extentDp * (index + 1) / count, 1f - (1f - covered) / (1f - outer))
    }
}

/** Composite opacity at [distanceDp] from the path for a stack made by [glowLayers]. */
internal fun glowOpacityAt(layers: List<GlowLayer>, distanceDp: Float): Float {
    var transparent = 1f
    for (layer in layers) if (layer.halfWidthDp >= distanceDp) transparent *= 1f - layer.alpha
    return 1f - transparent
}

internal fun wrap01(value: Float): Float = value - floor(value)

/** Eased progress within a lap segment. Speed is `1 - k cos(2 pi f)`: slowest at the ends. */
internal fun easedSegmentProgress(f: Float, k: Float = COMET_SLOWDOWN): Float =
    f - k * sin(2f * PI.toFloat() * f) / (2f * PI.toFloat())

/** Derivative of [easedSegmentProgress], relative to the mean speed. */
internal fun segmentSpeed(f: Float, k: Float = COMET_SLOWDOWN): Float = 1f - k * cos(2f * PI.toFloat() * f)

internal abstract class GlowPerimeter {
    abstract val length: Float
    protected abstract val cornerMids: FloatArray
    abstract fun closedPath(): Path
    abstract fun appendSegment(path: Path, startDistance: Float, endDistance: Float)

    /**
     * Distance travelled at [lap] (0..1) of a lap that is split into four segments between the
     * middles of consecutive corner arcs. Each segment takes time proportional to its length,
     * so the mean speed is uniform. Within a segment the eased progress makes the head slowest
     * at the corners and fastest mid-edge. The result is relative to the start of the path
     * and may be negative before the first segment boundary, so callers wrap it.
     */
    fun distanceAtLap(lap: Float, k: Float = COMET_SLOWDOWN): Float {
        if (length <= 0f) return 0f
        val u = wrap01(lap)
        var elapsed = 0f
        for (i in 0 until 4) {
            val from = cornerMids[i]
            val to = if (i == 3) cornerMids[0] + length else cornerMids[i + 1]
            val segment = to - from
            val share = segment / length
            if (u < elapsed + share || i == 3) {
                val f = if (share > 0f) ((u - elapsed) / share).coerceIn(0f, 1f) else 0f
                return from + segment * easedSegmentProgress(f, k)
            }
            elapsed += share
        }
        return cornerMids[0]
    }
}

/**
 * An OEM can describe the actual bezel with a path, including corners that are not circular.
 * Reject rectangular placeholders, partial windows and disconnected contours. Never offset
 * the framework's own cached path. All measuring is done once per geometry change.
 */
internal fun displayPerimeter(
    reported: android.graphics.Path,
    origin: IntOffset,
    size: IntSize,
): GlowPerimeter? {
    if (reported.isEmpty || reported.isRect(null)) return null
    val local = android.graphics.Path(reported).apply { offset(-origin.x.toFloat(), -origin.y.toFloat()) }
    val bounds = RectF()
    local.computeBounds(bounds)
    if (abs(bounds.left) > 1f || abs(bounds.top) > 1f ||
        abs(bounds.right - size.width) > 1f || abs(bounds.bottom - size.height) > 1f
    ) return null
    val measure = PathMeasure(local, false)
    if (!measure.isClosed || measure.length <= 0f || measure.nextContour()) return null
    measure.setPath(local, false)

    // Find the four slow points in the manufacturer's traversal order. Only timing uses
    // this approximation. Both the animated segments and steady glow use the original curves.
    val samples = local.approximate(0.5f)
    val corners = FloatArray(4) { i ->
        val x = if (i < 2) 0f else size.width.toFloat()
        val y = if (i % 2 == 0) 0f else size.height.toFloat()
        val nearest = (samples.indices step 3).minBy { at ->
            val dx = samples[at + 1] - x
            val dy = samples[at + 2] - y
            dx * dx + dy * dy
        }
        samples[nearest] * measure.length
    }
    corners.sort()
    val outline = local.asComposePath()
    return object : GlowPerimeter() {
        override val length = measure.length
        override val cornerMids = corners
        override fun closedPath() = outline
        override fun appendSegment(path: Path, startDistance: Float, endDistance: Float) {
            if (endDistance <= startDistance) return
            val start = startDistance - floor(startDistance / length) * length
            val end = start + min(endDistance - startDistance, length)
            measure.getSegment(start, min(end, length), path.asAndroidPath(), true)
            if (end > length) measure.getSegment(0f, end - length, path.asAndroidPath(), false)
        }
    }
}

/**
 * Clockwise rounded-rectangle outline starting at the left end of the top edge. Distances wrap
 * around [length]. Radii are clamped so adjacent corners fit on each side.
 */
internal class RoundedPerimeter(
    val width: Float,
    val height: Float,
    topLeft: Float,
    topRight: Float,
    bottomRight: Float,
    bottomLeft: Float,
) : GlowPerimeter() {
    private val limit = min(width, height) / 2f
    val topLeft = topLeft.coerceIn(0f, limit)
    val topRight = topRight.coerceIn(0f, limit)
    val bottomRight = bottomRight.coerceIn(0f, limit)
    val bottomLeft = bottomLeft.coerceIn(0f, limit)

    private class Piece(
        val start: Float,
        val length: Float,
        val arcCenter: Offset?,
        val radius: Float,
        val from: Offset,
        val to: Offset,
        val startAngle: Float,
    )

    private val pieces: List<Piece>
    override val length: Float

    /** Distance of the middle of each corner arc: top-left (as a negative distance), top-right, bottom-right, bottom-left. */
    override val cornerMids: FloatArray

    init {
        val list = ArrayList<Piece>(8)
        var cursor = 0f
        fun edge(from: Offset, to: Offset) {
            val len = (to - from).getDistance()
            list += Piece(cursor, len, null, 0f, from, to, 0f)
            cursor += len
        }
        fun arc(center: Offset, radius: Float, startAngle: Float) {
            val len = radius * (PI.toFloat() / 2f)
            list += Piece(cursor, len, center, radius, Offset.Zero, Offset.Zero, startAngle)
            cursor += len
        }
        val halfPi = PI.toFloat() / 2f
        edge(Offset(this.topLeft, 0f), Offset(width - this.topRight, 0f))
        arc(Offset(width - this.topRight, this.topRight), this.topRight, -halfPi)
        edge(Offset(width, this.topRight), Offset(width, height - this.bottomRight))
        arc(Offset(width - this.bottomRight, height - this.bottomRight), this.bottomRight, 0f)
        edge(Offset(width - this.bottomRight, height), Offset(this.bottomLeft, height))
        arc(Offset(this.bottomLeft, height - this.bottomLeft), this.bottomLeft, halfPi)
        edge(Offset(0f, height - this.bottomLeft), Offset(0f, this.topLeft))
        arc(Offset(this.topLeft, this.topLeft), this.topLeft, 2f * halfPi)
        pieces = list
        length = cursor
        cornerMids = floatArrayOf(
            pieces[7].start + pieces[7].length / 2f - cursor,
            pieces[1].start + pieces[1].length / 2f,
            pieces[3].start + pieces[3].length / 2f,
            pieces[5].start + pieces[5].length / 2f,
        )
    }

    /** Point at [distance] along the outline, wrapping in both directions. */
    fun pointAt(distance: Float): Offset {
        if (length <= 0f) return Offset.Zero
        val d = distance - floor(distance / length) * length
        val piece = pieces.lastOrNull { it.start <= d } ?: pieces.first()
        val local = (d - piece.start).coerceIn(0f, piece.length)
        val center = piece.arcCenter
        return if (center == null) {
            val t = if (piece.length > 0f) local / piece.length else 0f
            piece.from + (piece.to - piece.from) * t
        } else {
            val angle = piece.startAngle + if (piece.radius > 0f) local / piece.radius else 0f
            center + Offset(cos(angle), sin(angle)) * piece.radius
        }
    }

    /** Use the same arcs and edges for the settled glow as for the moving traces. */
    override fun closedPath() = Path().apply {
        appendSegment(this, 0f, length)
        close()
    }

    /** Appends the clockwise perimeter sub-path from [startDistance] to [endDistance] onto [path]. */
    override fun appendSegment(path: Path, startDistance: Float, endDistance: Float) {
        if (length <= 0f || endDistance <= startDistance) return
        var remaining = min(endDistance - startDistance, length)
        val startPt = pointAt(startDistance)
        path.moveTo(startPt.x, startPt.y)

        var d = startDistance - floor(startDistance / length) * length
        var pieceIdx = pieces.indexOfLast { it.length > 1e-4f && d >= it.start - 1e-4f && d < it.start + it.length - 1e-4f }
        if (pieceIdx < 0) {
            d = 0f
            pieceIdx = pieces.indexOfFirst { it.length > 1e-4f }
            if (pieceIdx < 0) return
        }

        val radToDeg = 180f / PI.toFloat()
        var steps = 0
        while (remaining > 1e-4f && steps < 16) {
            steps++
            val piece = pieces[pieceIdx]
            if (piece.length <= 1e-4f) {
                pieceIdx = (pieceIdx + 1) % pieces.size
                d = if (pieceIdx == 0) 0f else pieces[pieceIdx].start
                continue
            }
            val localStart = (d - piece.start).coerceIn(0f, piece.length)
            val avail = piece.length - localStart
            if (avail <= 1e-4f) {
                pieceIdx = (pieceIdx + 1) % pieces.size
                d = if (pieceIdx == 0) 0f else pieces[pieceIdx].start
                continue
            }
            val step = min(remaining, avail)
            val localEnd = localStart + step
            val center = piece.arcCenter
            if (center == null) {
                val pt = piece.from + (piece.to - piece.from) * (localEnd / piece.length)
                path.lineTo(pt.x, pt.y)
            } else if (piece.radius > 0f) {
                val startDeg = (piece.startAngle + localStart / piece.radius) * radToDeg
                val sweepDeg = (step / piece.radius) * radToDeg
                path.arcTo(
                    Rect(center.x - piece.radius, center.y - piece.radius, center.x + piece.radius, center.y + piece.radius),
                    startDeg,
                    sweepDeg,
                    forceMoveTo = false,
                )
            }
            remaining -= step
            if (remaining > 1e-4f) {
                pieceIdx = (pieceIdx + 1) % pieces.size
                d = if (pieceIdx == 0) 0f else pieces[pieceIdx].start
            }
        }
    }

    /** Position of the leading edge at [lap]. */
    fun cometPoint(lap: Float, k: Float = COMET_SLOWDOWN): Offset = pointAt(distanceAtLap(lap, k))
}

/**
 * Samples monotonically non-increasing perimeter distances backward in time over [tailLapSpan] laps,
 * starting with the leading edge at index `0`. Wrapping across the perimeter seam is unwrapped so
 * adjacent entries always form valid `[distances[i + 1], distances[i]]` spans.
 */
internal fun traceSegmentDistances(
    path: GlowPerimeter,
    headLap: Float,
    tailLapSpan: Float,
    samples: Int,
    k: Float = COMET_SLOWDOWN,
): FloatArray {
    val distances = FloatArray(samples)
    if (samples <= 0) return distances
    distances[0] = path.distanceAtLap(wrap01(headLap), k)
    if (samples == 1 || path.length <= 0f) return distances
    for (i in 1 until samples) {
        val lap = wrap01(headLap - tailLapSpan * i / (samples - 1))
        var raw = path.distanceAtLap(lap, k)
        while (raw > distances[i - 1] + 1e-4f) {
            raw -= path.length
        }
        if (raw > distances[i - 1]) {
            raw = distances[i - 1]
        }
        distances[i] = raw
    }
    return distances
}
