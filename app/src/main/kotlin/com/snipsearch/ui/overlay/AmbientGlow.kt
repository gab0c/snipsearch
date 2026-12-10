package com.snipsearch.ui.overlay

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import com.snipsearch.ui.theme.SnipColors
import kotlin.math.floor
import kotlin.math.roundToInt

internal const val AMBIENT_GLOW_IN_MILLIS = 600
internal const val AMBIENT_GLOW_DUCK_MILLIS = 260

/** How long the light keeps drifting along the edges before it settles. Finite, so tests can idle. */
internal const val AMBIENT_GLOW_DRIFT_MILLIS = 24_000

/** How far the glow reaches in from the two short edges (top and bottom in portrait). */
internal const val AMBIENT_GLOW_SHORT_EDGE_DP = 120f

/** How far the glow reaches in from the two long edges (the sides in portrait). */
internal const val AMBIENT_GLOW_LONG_EDGE_DP = 44f

/** Neither band covers more than this fraction of the screen side it runs across. */
internal const val AMBIENT_GLOW_MAX_FRACTION = 0.2f

private const val AMBIENT_GLOW_PEAK_ALPHA = 0.55f

/** Away from every pool of light the band keeps this share of its strength. */
private const val AMBIENT_GLOW_FLOOR = 0.45f

/** Pool radius as a fraction of the screen's shorter side: wide, so neighbouring pools blend. */
private const val POOL_RADIUS_FRACTION = 0.55f
private const val GLOW_STOPS = 8

/** Depth of the glow band, in pixels, along the top and bottom edges and along the left and right edges. */
internal data class AmbientGlowBands(val topBottom: Float, val leftRight: Float)

/**
 * A pool of brighter light that drifts along the screen edges. [start] is its place on the
 * perimeter in edge units (see [perimeterPoint]) and [travel] how far it moves over the drift.
 */
internal data class GlowPool(val start: Float, val travel: Float)

/** Two pools start on the short edges, so the glow is fullest at the top and bottom in portrait. */
internal val ambientGlowPools = listOf(
    GlowPool(start = 0.45f, travel = 0.9f),
    GlowPool(start = 2.55f, travel = -0.8f),
    GlowPool(start = 3.4f, travel = 0.6f),
)

/**
 * Band depths for a [width] by [height] canvas. The short edges get the deeper band, so the glow
 * is strongest at the top and bottom in portrait and at the sides in landscape. [reach] scales both,
 * for the bloom-in.
 */
internal fun ambientGlowBands(width: Float, height: Float, density: Float, reach: Float = 1f): AmbientGlowBands {
    val portrait = height >= width
    val topBottomDp = if (portrait) AMBIENT_GLOW_SHORT_EDGE_DP else AMBIENT_GLOW_LONG_EDGE_DP
    val leftRightDp = if (portrait) AMBIENT_GLOW_LONG_EDGE_DP else AMBIENT_GLOW_SHORT_EDGE_DP
    // Whole pixels, so the edge bands and corner pieces meet without a seam.
    fun depth(dp: Float, across: Float) =
        (minOf(dp * density, across * AMBIENT_GLOW_MAX_FRACTION) * reach.coerceIn(0f, 1f)).roundToInt().toFloat()
    return AmbientGlowBands(topBottom = depth(topBottomDp, height), leftRight = depth(leftRightDp, width))
}

/**
 * The point at [position] along the edge of a [width] by [height] canvas, clockwise from the
 * top-left corner. Each edge spans one unit whatever its length, so a pool spends as long on a
 * short edge as on a long one; the position wraps every four units.
 */
internal fun perimeterPoint(position: Float, width: Float, height: Float): Offset {
    val wrapped = position - 4f * floor(position / 4f)
    val edge = wrapped.toInt().coerceIn(0, 3)
    val f = wrapped - edge
    return when (edge) {
        0 -> Offset(f * width, 0f)
        1 -> Offset(width, f * height)
        2 -> Offset((1f - f) * width, height)
        else -> Offset(0f, (1f - f) * height)
    }
}

/** Glow opacity at [depth] into a band, as a fraction of the band: full at the screen edge, none at the inner end. */
internal fun ambientFalloff(depth: Float): Float {
    val d = depth.coerceIn(0f, 1f)
    val falloff = 1f - d * d * (3f - 2f * d)
    return falloff * falloff
}

/**
 * Soft blue light that blooms in along every screen edge when the overlay opens and has no visible
 * edge. Wide pools of brighter light drift slowly through it, then settle. It ducks out for good
 * once [touched] turns true, so the screenshot is clear while the user selects. [emphasis] dims it
 * during a back swipe, read at draw time. Draws nothing and takes no input or semantics.
 */
@Composable
internal fun AmbientGlow(touched: Boolean, emphasis: () -> Float, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val animate = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
    }
    val bloom = remember { Animatable(if (animate) 0f else 1f) }
    val presence = remember { Animatable(1f) }
    val drift = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (animate) bloom.animateTo(1f, tween(AMBIENT_GLOW_IN_MILLIS, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(touched) {
        if (touched || !animate) return@LaunchedEffect
        drift.animateTo(1f, tween(AMBIENT_GLOW_DRIFT_MILLIS, easing = LinearOutSlowInEasing))
    }
    LaunchedEffect(touched) {
        if (!touched) return@LaunchedEffect
        if (animate) {
            presence.animateTo(0f, tween(AMBIENT_GLOW_DUCK_MILLIS, easing = FastOutLinearInEasing))
        } else {
            presence.snapTo(0f)
        }
    }
    val layerPaint = remember { Paint() }
    val maskPaint = remember { Paint().apply { blendMode = BlendMode.DstIn } }
    Canvas(modifier) {
        val strength = bloom.value * presence.value * emphasis().coerceIn(0f, 1f)
        if (strength <= 0.004f || size.width <= 0f || size.height <= 0f) return@Canvas
        // The band grows in from the edges as it blooms.
        val bands = ambientGlowBands(size.width, size.height, density, reach = 0.6f + 0.4f * bloom.value)
        val bounds = Rect(Offset.Zero, size)
        // Draw the band in its own layer, then keep only as much of it as the pools' mask allows,
        // so the pools brighten the band where they pass and never show up as shapes of their own.
        drawIntoCanvas { it.saveLayer(bounds, layerPaint) }
        drawEdgeGlow(bands, SnipColors.SnipBlueGlow, AMBIENT_GLOW_PEAK_ALPHA * strength)
        drawIntoCanvas { it.saveLayer(bounds, maskPaint) }
        drawRect(Color.Black.copy(alpha = AMBIENT_GLOW_FLOOR))
        drawPools(drift.value)
        drawIntoCanvas {
            it.restore()
            it.restore()
        }
    }
}

/** The pools' mask: opaque at each pool's centre, fading smoothly to nothing at its radius. */
private fun DrawScope.drawPools(drift: Float) {
    val radius = POOL_RADIUS_FRACTION * minOf(size.width, size.height)
    val stops = Array(GLOW_STOPS + 1) { i ->
        val t = i.toFloat() / GLOW_STOPS
        t to Color.Black.copy(alpha = ambientFalloff(t))
    }
    for (pool in ambientGlowPools) {
        val centre = perimeterPoint(pool.start + pool.travel * drift, size.width, size.height)
        drawCircle(Brush.radialGradient(*stops, center = centre, radius = radius), radius, centre)
    }
}

/**
 * Fills each edge band with a gradient that fades inward and each corner with an elliptical one
 * centred where the two bands end, so the glow's contours are rounded rectangles: even along every
 * edge, with no bright spot where two bands overlap.
 */
private fun DrawScope.drawEdgeGlow(bands: AmbientGlowBands, color: Color, peak: Float) {
    val w = size.width
    val h = size.height
    val tb = bands.topBottom
    val lr = bands.leftRight
    if (tb <= 0f || lr <= 0f) return
    // Stop i sits at depth i/GLOW_STOPS into the band.
    val inward = Array(GLOW_STOPS + 1) { i ->
        val t = i.toFloat() / GLOW_STOPS
        t to color.copy(alpha = peak * ambientFalloff(t))
    }
    // Corner gradients run from the band's inner end (radius 0) out to the edge (radius 1).
    val outward = Array(GLOW_STOPS + 1) { i ->
        val t = i.toFloat() / GLOW_STOPS
        t to color.copy(alpha = peak * ambientFalloff(1f - t))
    }
    val middleWidth = w - 2 * lr
    val middleHeight = h - 2 * tb
    if (middleWidth > 0f) {
        drawRect(Brush.verticalGradient(*inward, startY = 0f, endY = tb), Offset(lr, 0f), Size(middleWidth, tb))
        drawRect(Brush.verticalGradient(*inward, startY = h, endY = h - tb), Offset(lr, h - tb), Size(middleWidth, tb))
    }
    if (middleHeight > 0f) {
        drawRect(Brush.horizontalGradient(*inward, startX = 0f, endX = lr), Offset(0f, tb), Size(lr, middleHeight))
        drawRect(Brush.horizontalGradient(*inward, startX = w, endX = w - lr), Offset(w - lr, tb), Size(lr, middleHeight))
    }
    // Each corner: a circular gradient of radius lr, squashed vertically to an ellipse lr by tb.
    val squash = tb / lr
    for ((cornerX, cornerY) in listOf(0f to 0f, w - lr to 0f, 0f to h - tb, w - lr to h - tb)) {
        val centre = Offset(if (cornerX == 0f) lr else w - lr, if (cornerY == 0f) tb else h - tb)
        scale(scaleX = 1f, scaleY = squash, pivot = centre) {
            // In the squashed space the corner box is lr square, with its inner corner at centre.
            val top = centre.y - (centre.y - cornerY) / squash
            drawRect(
                Brush.radialGradient(*outward, center = centre, radius = lr),
                Offset(cornerX, top),
                Size(lr, lr),
            )
        }
    }
}
