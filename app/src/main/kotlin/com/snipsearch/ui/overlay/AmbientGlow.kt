package com.snipsearch.ui.overlay

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.snipsearch.ui.theme.SnipColors

internal const val AMBIENT_GLOW_IN_MILLIS = 600
internal const val AMBIENT_GLOW_DUCK_MILLIS = 260
private const val GLOW_STOPS = 8

/**
 * One soft blob of the ambient glow. [x] and [y] place its centre as fractions of the width and
 * height, [radius] is a fraction of the shorter side, and [alpha] is its opacity at the centre.
 */
internal data class GlowBlob(val x: Float, val y: Float, val radius: Float, val color: Color, val alpha: Float)

/** Blue light pooled along the edges and corners, strongest at the bottom where the gesture starts. */
internal val ambientGlowBlobs = listOf(
    GlowBlob(0.05f, 1.02f, 1.15f, SnipColors.SnipBlueGlow, 0.5f),
    GlowBlob(0.95f, 0.92f, 0.95f, SnipColors.SnipBlue, 0.4f),
    GlowBlob(1.02f, 0.06f, 1.0f, SnipColors.Blue80, 0.36f),
    GlowBlob(-0.04f, 0.32f, 0.8f, SnipColors.SnipBlueGlow, 0.3f),
)

/** Opacity of a blob at [distance] from its centre, as a fraction of its radius: no visible edge. */
internal fun ambientFalloff(distance: Float): Float {
    val d = distance.coerceIn(0f, 1f)
    val falloff = 1f - d * d * (3f - 2f * d)
    return falloff * falloff
}

/**
 * Soft blue light that blooms in from the screen edges when the overlay opens and has no visible
 * edge. It ducks out for good once [touched] turns true, so the screenshot is clear while the user
 * selects. [emphasis] dims it during a back swipe, read at draw time. Draws nothing and takes no
 * input or semantics.
 */
@Composable
internal fun AmbientGlow(touched: Boolean, emphasis: () -> Float, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val animate = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
    }
    val bloom = remember { Animatable(if (animate) 0f else 1f) }
    val presence = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        if (animate) bloom.animateTo(1f, tween(AMBIENT_GLOW_IN_MILLIS, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(touched) {
        if (!touched) return@LaunchedEffect
        if (animate) {
            presence.animateTo(0f, tween(AMBIENT_GLOW_DUCK_MILLIS, easing = FastOutLinearInEasing))
        } else {
            presence.snapTo(0f)
        }
    }
    Canvas(modifier) {
        val strength = bloom.value * presence.value * emphasis().coerceIn(0f, 1f)
        if (strength <= 0.004f || size.width <= 0f || size.height <= 0f) return@Canvas
        val shortSide = minOf(size.width, size.height)
        // The blobs grow from the edges as they bloom in.
        val reach = 0.7f + 0.3f * bloom.value
        for (blob in ambientGlowBlobs) {
            val radius = blob.radius * shortSide * reach
            val colorStops = Array(GLOW_STOPS + 1) { i ->
                val t = i.toFloat() / GLOW_STOPS
                t to blob.color.copy(alpha = blob.alpha * strength * ambientFalloff(t))
            }
            drawCircle(
                Brush.radialGradient(
                    colorStops = colorStops,
                    center = Offset(blob.x * size.width, blob.y * size.height),
                    radius = radius,
                ),
                radius = radius,
                center = Offset(blob.x * size.width, blob.y * size.height),
            )
        }
    }
}
