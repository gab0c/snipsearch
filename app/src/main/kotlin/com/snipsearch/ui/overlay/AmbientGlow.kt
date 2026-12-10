package com.snipsearch.ui.overlay

import android.graphics.ComposeShader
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.RadialGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SweepGradientShader
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import com.snipsearch.ui.theme.SnipColors
import kotlin.math.abs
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

internal const val AMBIENT_GLOW_PEAK_ALPHA = 0.55f

/** Away from every pool of light the band keeps this share of its strength. */
internal const val AMBIENT_GLOW_FLOOR = 0.45f

/** How far along the edge a pool's light reaches, as a fraction of the screen's shorter side. */
private const val POOL_REACH_FRACTION = 0.55f
private const val GLOW_STOPS = 8

/** Points sampled along each edge for the pools' brightness. */
private const val MASK_SAMPLES = 16

/** Depth of the glow band, in pixels, along the top and bottom edges and along the left and right edges. */
internal data class AmbientGlowBands(val topBottom: Float, val leftRight: Float)

/**
 * A pool of brighter light that drifts along one screen edge. [start] is its place on the
 * perimeter in edge units, clockwise from the top-left corner with each edge one unit long and
 * edges 0 and 2 the short ones; [travel] is how far it moves over the drift and [weight] how
 * bright it is.
 */
internal data class GlowPool(val start: Float, val travel: Float, val weight: Float)

/**
 * Full-strength pools ride the two short edges and never leave them; half-strength ones drift on
 * the long edges. So the short edges stay the brightest however far the light has drifted.
 */
internal val ambientGlowPools = listOf(
    GlowPool(start = 0.2f, travel = 0.6f, weight = 1f),
    GlowPool(start = 2.25f, travel = 0.5f, weight = 1f),
    GlowPool(start = 3.35f, travel = 0.3f, weight = 0.5f),
    GlowPool(start = 1.65f, travel = -0.3f, weight = 0.5f),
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
 * Distance along the screen edge, in pixels, clockwise from the top-left corner, of the point at
 * edge-unit [position] (see [GlowPool]). In landscape the units turn one edge clockwise, so edges
 * 0 and 2 are still the short ones.
 */
internal fun perimeterArc(position: Float, width: Float, height: Float): Float {
    val turned = if (width > height) position + 1f else position
    val wrapped = turned - 4f * kotlin.math.floor(turned / 4f)
    val edge = wrapped.toInt().coerceIn(0, 3)
    val f = wrapped - edge
    return when (edge) {
        0 -> f * width
        1 -> width + f * height
        2 -> width + height + f * width
        else -> 2 * width + height + f * height
    }
}

/** Glow opacity at [depth] into a band, as a fraction of the band: full at the screen edge, none at the inner end. */
internal fun ambientFalloff(depth: Float): Float {
    val d = depth.coerceIn(0f, 1f)
    val falloff = 1f - d * d * (3f - 2f * d)
    return falloff * falloff
}

/** The pools' places along the edge, in pixels (see [perimeterArc]), after [drift] of the drift. */
internal fun ambientGlowPoolArcs(width: Float, height: Float, drift: Float): FloatArray =
    FloatArray(ambientGlowPools.size) { perimeterArc(ambientGlowPools[it].start + ambientGlowPools[it].travel * drift, width, height) }

/**
 * Share of the band's strength at [arc] along the edge: [AMBIENT_GLOW_FLOOR] away from the pools,
 * rising smoothly to 1 at a full-strength pool's centre.
 */
internal fun ambientGlowMask(arc: Float, poolArcs: FloatArray, width: Float, height: Float): Float {
    val perimeter = 2 * (width + height)
    val reach = POOL_REACH_FRACTION * minOf(width, height)
    var light = 0f
    for (i in poolArcs.indices) {
        val gap = abs(arc - poolArcs[i]).let { minOf(it, perimeter - it) }
        light += ambientGlowPools[i].weight * ambientFalloff(gap / reach)
    }
    return AMBIENT_GLOW_FLOOR + (1f - AMBIENT_GLOW_FLOOR) * light.coerceAtMost(1f)
}

/**
 * Soft blue light that blooms in along every screen edge when the overlay opens and has no visible
 * edge. Wide pools of brighter light drift slowly along it, then settle. It ducks out for good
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
    val shaders = remember { AmbientGlowShaders() }
    Canvas(modifier) {
        val strength = bloom.value * presence.value * emphasis().coerceIn(0f, 1f)
        if (strength <= 0.004f || size.width <= 0f || size.height <= 0f) return@Canvas
        // The band grows in from the edges as it blooms.
        val bands = ambientGlowBands(size.width, size.height, density, reach = 0.6f + 0.4f * bloom.value)
        drawAmbientGlow(bands, AMBIENT_GLOW_PEAK_ALPHA * strength, drift.value, shaders)
    }
}

/**
 * The glow's brushes, kept across frames. The band gradients depend only on the canvas size and
 * band depth; the composed brushes also on the drift. A redraw that only changes the opacity (the
 * fade after a touch, a back swipe) reuses them all.
 */
internal class AmbientGlowShaders(private val color: Color = SnipColors.SnipBlueGlow) {
    private var bandKey: List<Float> = emptyList()
    private lateinit var top: Shader
    private lateinit var bottom: Shader
    private lateinit var left: Shader
    private lateinit var right: Shader

    /** Corner gradients in each corner's squashed space, clockwise from the top-left. */
    private lateinit var corners: List<Shader>

    private var brushKey: List<Float> = emptyList()
    private var brushes: GlowBrushes? = null

    /** How many times the composed brushes have been built, for tests. */
    var builds = 0
        private set

    fun brushes(width: Float, height: Float, bands: AmbientGlowBands, drift: Float): GlowBrushes {
        val key = listOf(width, height, bands.topBottom, bands.leftRight, drift)
        brushes?.let { if (key == brushKey) return it }
        updateBands(width, height, bands)
        brushKey = key
        builds++
        return composeBrushes(width, height, bands, drift).also { brushes = it }
    }

    private fun updateBands(width: Float, height: Float, bands: AmbientGlowBands) {
        val key = listOf(width, height, bands.topBottom, bands.leftRight)
        if (key == bandKey) return
        bandKey = key
        val tb = bands.topBottom
        val lr = bands.leftRight
        val depths = List(GLOW_STOPS + 1) { it.toFloat() / GLOW_STOPS }
        // Opaque at the screen edge, fading to nothing at the band's inner end.
        val inward = depths.map { color.copy(alpha = ambientFalloff(it)) }
        top = LinearGradientShader(Offset(0f, 0f), Offset(0f, tb), inward, depths)
        bottom = LinearGradientShader(Offset(0f, height), Offset(0f, height - tb), inward, depths)
        left = LinearGradientShader(Offset(0f, 0f), Offset(lr, 0f), inward, depths)
        right = LinearGradientShader(Offset(width, 0f), Offset(width - lr, 0f), inward, depths)
        // From the band's inner corner (radius 0) out to the edge (radius lr), squashed to lr by tb.
        val outward = depths.map { color.copy(alpha = ambientFalloff(1f - it)) }
        corners = cornerCentres(width, height, bands).map { RadialGradientShader(it, lr, outward, depths) }
    }

    /**
     * Folds the pools' brightness along the edge into each piece's shader (a [ComposeShader] in
     * DST_IN mode), so nothing else on the canvas is touched and no offscreen layer is needed.
     */
    private fun composeBrushes(w: Float, h: Float, bands: AmbientGlowBands, drift: Float): GlowBrushes {
        val tb = bands.topBottom
        val lr = bands.leftRight
        val pools = ambientGlowPoolArcs(w, h, drift)
        fun mask(arc: Float) = Color.Black.copy(alpha = ambientGlowMask(arc, pools, w, h))

        // Each edge's brightness, sampled between its two corner pieces. Arcs run clockwise.
        fun alongEdge(from: Offset, to: Offset, arcFrom: Float, arcTo: Float): Shader {
            val stops = List(MASK_SAMPLES) { it.toFloat() / (MASK_SAMPLES - 1) }
            return LinearGradientShader(from, to, stops.map { mask(arcFrom + (arcTo - arcFrom) * it) }, stops)
        }
        fun brush(band: Shader, brightness: Shader) = ShaderBrush(ComposeShader(band, brightness, android.graphics.BlendMode.DST_IN))

        // Each corner's brightness turns from one band's end to the other's around the ellipse centre.
        // Sweep positions count clockwise from 3 o'clock: 0.25 is down, 0.5 left, 0.75 up.
        val leftTop = mask(2 * w + 2 * h - tb)
        val topLeft = mask(lr)
        val topRight = mask(w - lr)
        val rightTop = mask(w + tb)
        val rightBottom = mask(w + h - tb)
        val bottomRight = mask(w + h + lr)
        val bottomLeft = mask(2 * w + h - lr)
        val leftBottom = mask(2 * w + h + tb)
        val sweeps = listOf(
            listOf(0f to leftTop, 0.5f to leftTop, 0.75f to topLeft, 1f to topLeft),
            listOf(0f to rightTop, 0.75f to topRight, 1f to rightTop),
            listOf(0f to rightBottom, 0.25f to bottomRight, 0.5f to bottomRight, 1f to rightBottom),
            listOf(0f to bottomLeft, 0.25f to bottomLeft, 0.5f to leftBottom, 1f to leftBottom),
        )
        val centres = cornerCentres(w, h, bands)
        return GlowBrushes(
            // The bottom edge runs right to left along the perimeter, the left edge bottom to top.
            top = brush(top, alongEdge(Offset(lr, 0f), Offset(w - lr, 0f), lr, w - lr)),
            bottom = brush(bottom, alongEdge(Offset(w - lr, h), Offset(lr, h), w + h + lr, 2 * w + h - lr)),
            right = brush(right, alongEdge(Offset(w, tb), Offset(w, h - tb), w + tb, w + h - tb)),
            left = brush(left, alongEdge(Offset(0f, h - tb), Offset(0f, tb), 2 * w + h + tb, 2 * w + 2 * h - tb)),
            corners = List(4) { i ->
                brush(corners[i], SweepGradientShader(centres[i], sweeps[i].map { it.second }, sweeps[i].map { it.first }))
            },
        )
    }
}

/** One brush per piece of the glow: the four edge bands, and the corners clockwise from the top-left. */
internal class GlowBrushes(
    val top: ShaderBrush,
    val bottom: ShaderBrush,
    val right: ShaderBrush,
    val left: ShaderBrush,
    val corners: List<ShaderBrush>,
)

/** Where each corner piece's ellipse is centred: the inner corner of the two bands, clockwise from the top-left. */
private fun cornerCentres(width: Float, height: Float, bands: AmbientGlowBands) = listOf(
    Offset(bands.leftRight, bands.topBottom),
    Offset(width - bands.leftRight, bands.topBottom),
    Offset(width - bands.leftRight, height - bands.topBottom),
    Offset(bands.leftRight, height - bands.topBottom),
)

/**
 * Draws the glow: each edge band fades inward and each corner piece is an elliptical gradient
 * centred where the two bands end, so the contours are rounded rectangles with no bright spot
 * where bands meet. [alpha] is the band's opacity at the screen edge under a full pool.
 */
internal fun DrawScope.drawAmbientGlow(bands: AmbientGlowBands, alpha: Float, drift: Float, shaders: AmbientGlowShaders) {
    val w = size.width
    val h = size.height
    val tb = bands.topBottom
    val lr = bands.leftRight
    if (tb <= 0f || lr <= 0f || alpha <= 0f) return
    val brushes = shaders.brushes(w, h, bands, drift)
    val middleWidth = w - 2 * lr
    val middleHeight = h - 2 * tb
    if (middleWidth > 0f) {
        drawRect(brushes.top, Offset(lr, 0f), Size(middleWidth, tb), alpha)
        drawRect(brushes.bottom, Offset(lr, h - tb), Size(middleWidth, tb), alpha)
    }
    if (middleHeight > 0f) {
        drawRect(brushes.right, Offset(w - lr, tb), Size(lr, middleHeight), alpha)
        drawRect(brushes.left, Offset(0f, tb), Size(lr, middleHeight), alpha)
    }
    val centres = cornerCentres(w, h, bands)
    val squash = tb / lr
    for (i in 0..3) {
        val centre = centres[i]
        val cornerX = if (i == 0 || i == 3) 0f else w - lr
        val cornerY = if (i < 2) 0f else h - tb
        scale(scaleX = 1f, scaleY = squash, pivot = centre) {
            // In the squashed space the corner box is lr square, with its inner corner at centre.
            val top = centre.y - (centre.y - cornerY) / squash
            drawRect(brushes.corners[i], Offset(cornerX, top), Size(lr, lr), alpha)
        }
    }
}
