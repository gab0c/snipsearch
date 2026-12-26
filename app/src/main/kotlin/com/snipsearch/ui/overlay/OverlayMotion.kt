package com.snipsearch.ui.overlay

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics

/**
 * Entrance, exit and back-swipe state for one overlay. The session drives it from window
 * callbacks; [OverlayMotionHost] turns it into the overlay's opacity and the strength of its dim
 * and border glow.
 */
internal class OverlayMotion {
    var resultsSheet: ResultsSheet? = null

    /** Set once the overlay should fade out; the host then calls its `onExited`. */
    var exiting by mutableStateOf(false)
        private set
    /** A back swipe that will close the overlay is in progress. */
    var backActive by mutableStateOf(false)
        private set
    /** How far that back swipe has gone, from 0 to 1. */
    var backProgress by mutableFloatStateOf(0f)
        private set

    /** What the back swipe in progress will do, fixed when it starts so its feedback stays true. */
    var backLevel = BackLevel.OVERLAY
        private set

    // Once the overlay is fading out, a further swipe changes nothing.
    fun onBackStarted() {
        if (exiting) return
        backLevel = resultsSheet?.backLevel() ?: BackLevel.OVERLAY
        backActive = backLevel == BackLevel.OVERLAY
        backProgress = 0f
    }

    /** The overlay ducks if it will close, and the sheet sinks if only the results will. */
    fun onBackProgressed(progress: Float) {
        if (exiting) return
        if (backActive) backProgress = progress.coerceIn(0f, 1f)
        else if (backLevel == BackLevel.RESULTS) resultsSheet?.previewClose(progress)
    }

    /** The swipe was abandoned: the dim, border and sheet come back. */
    fun onBackCancelled() {
        if (exiting) return
        if (backLevel == BackLevel.RESULTS) resultsSheet?.cancelClosePreview()
        backLevel = BackLevel.OVERLAY
        backActive = false
        backProgress = 0f
    }

    /** Fades out from the current state, keeping a back swipe's duck while it fades. */
    fun exit() {
        exiting = true
    }

    /** Showing again while fading out keeps the overlay: it fades back in, without the duck. */
    fun stayOpen() {
        exiting = false
        backActive = false
        backProgress = 0f
    }

    /** How strongly the dim and border show, from [MIN_EMPHASIS] at a full back swipe to 1. */
    val emphasisTarget: Float
        get() = if (backActive) 1f - (1f - MIN_EMPHASIS) * backProgress else 1f

    companion object {
        const val FADE_IN_MILLIS = 320
        const val FADE_OUT_MILLIS = 180
        const val DUCK_RETURN_MILLIS = 200
        const val MIN_EMPHASIS = 0.3f
        /** How thick the border glow stays at a full back swipe, relative to its resting width. */
        const val MIN_BORDER_WIDTH = 0.35f

        /** The border glow thins with the back swipe, from full width at rest to [MIN_BORDER_WIDTH]. */
        fun borderWidth(emphasis: Float): Float {
            val swipe = ((1f - emphasis) / (1f - MIN_EMPHASIS)).coerceIn(0f, 1f)
            return 1f - (1f - MIN_BORDER_WIDTH) * swipe
        }

        /**
         * How long to wait before hiding anyway, for a window that stops drawing before the fade
         * ends: longer than the fade at the system animation speed [animatorScale].
         */
        fun exitFallbackMillis(animatorScale: Float): Long =
            (FADE_OUT_MILLIS * animatorScale.coerceAtLeast(0f)).toLong() + 300L
    }
}

/**
 * Routes one predictive back gesture to the overlay it started on. A gesture that began before a
 * repeated show replaced the overlay neither ducks nor closes the new one. Back goes one level at a
 * time: the results page's history, then the results, then the overlay. A swipe does what its
 * feedback showed, even if the results page changed or closed under it. A Back without a gesture,
 * such as three-button Back, takes the same levels.
 */
internal class OverlayBackGesture(
    private val current: () -> OverlayMotion,
    private val close: () -> Unit,
) {
    private var started: OverlayMotion? = null

    fun onStarted() {
        val motion = current()
        started = motion
        motion.onBackStarted()
    }

    fun onProgressed(progress: Float) {
        started?.takeIf { it === current() }?.onBackProgressed(progress)
    }

    fun onCancelled() {
        started?.takeIf { it === current() }?.onBackCancelled()
        started = null
    }

    fun onInvoked() {
        val gesture = started
        started = null
        val motion = current()
        if (gesture != null && gesture !== motion) return
        val sheet = motion.resultsSheet
        when {
            motion.exiting -> close()
            gesture != null && motion.backLevel == BackLevel.RESULTS -> sheet?.closeResults()
            sheet?.goBack() == true -> motion.onBackCancelled()
            gesture == null || motion.backLevel == BackLevel.OVERLAY -> close()
        }
    }
}

internal val LocalOverlayMotion = staticCompositionLocalOf<OverlayMotion?> { null }

/**
 * Fades [content] in when it first composes and out once [motion] exits, then calls [onExited].
 * The content receives its fading modifier and the current dim and border emphasis, read at draw
 * time so a back swipe redraws without recomposing. With animations off, nothing fades.
 */
@Composable
internal fun OverlayMotionHost(
    motion: OverlayMotion,
    onExited: () -> Unit,
    content: @Composable (modifier: Modifier, emphasis: () -> Float) -> Unit,
) {
    val context = LocalContext.current
    val animate = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
    }
    val exited by rememberUpdatedState(onExited)
    val presence = remember { Animatable(if (animate) 0f else 1f) }
    // A replacement motion restarts the effect even if it is already exiting too.
    LaunchedEffect(motion, motion.exiting) {
        if (motion.exiting) {
            if (animate) presence.animateTo(0f, tween(OverlayMotion.FADE_OUT_MILLIS, easing = FastOutLinearInEasing))
            exited()
        } else if (animate) {
            presence.animateTo(1f, tween(OverlayMotion.FADE_IN_MILLIS, easing = LinearOutSlowInEasing))
        }
    }
    // The swipe drives the duck directly; letting go without going back eases it back.
    val emphasis by animateFloatAsState(
        motion.emphasisTarget,
        if (motion.backActive || !animate) snap() else tween(OverlayMotion.DUCK_RETURN_MILLIS),
        label = "overlayEmphasis",
    )
    val fade = Modifier.graphicsLayer { alpha = presence.value }
    // A closing overlay offers no accessibility actions, as it takes no touches or keys.
    CompositionLocalProvider(LocalOverlayMotion provides motion) {
        content(if (motion.exiting) fade.clearAndSetSemantics {} else fade) { emphasis }
    }
}
