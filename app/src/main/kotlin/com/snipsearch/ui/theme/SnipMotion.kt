package com.snipsearch.ui.theme

import android.animation.ValueAnimator
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

internal const val FADE_MILLIS = 140
internal const val SLIDE_MILLIS = 200

/**
 * Reveal the current content without keeping an outgoing action, screen capture or WebView
 * alive. Read progress in the layer so a fade doesn't recompose or remeasure its children.
 * Compose applies the system duration scale. Start at the destination when motion is off.
 */
@Composable
internal fun Modifier.appear(slideFromBottom: Boolean = false): Modifier {
    val progress = rememberEntrance(duration = if (slideFromBottom) SLIDE_MILLIS else FADE_MILLIS)
    return graphicsLayer {
        if (slideFromBottom) translationY = size.height * (1f - progress.value)
        else alpha = progress.value
    }
}

@Composable
internal fun rememberEntrance(
    animate: Boolean = ValueAnimator.areAnimatorsEnabled(),
    duration: Int = FADE_MILLIS,
): State<Float> {
    val progress = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(progress) {
        if (animate) progress.animateTo(1f, tween(duration, easing = LinearOutSlowInEasing))
    }
    return progress.asState()
}

/** Keep neighbouring controls moving with a changing status or disclosure. */
internal fun Modifier.easeSize(): Modifier = animateContentSize(tween(SLIDE_MILLIS))
