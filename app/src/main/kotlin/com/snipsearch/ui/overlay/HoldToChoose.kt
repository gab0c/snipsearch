package com.snipsearch.ui.overlay

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.snipsearch.ui.theme.FADE_MILLIS
import kotlin.math.roundToInt

/** One thing a held button can do instead of its usual action. */
internal class HoldChoice(
    /** Shown under the round icon. */
    val name: String,
    /** What a screen reader offers on the button, a whole phrase such as "Search with Startpage". */
    val action: String,
    val icon: @Composable () -> Unit,
    val pick: () -> Unit,
)

/** The choices on screen while a button is held, in the layer's coordinates. */
internal class OpenHold(
    val choices: List<HoldChoice>,
    val button: Rect,
) {
    /** Set when the layer places the choices. */
    var rects: List<Rect> = emptyList()
    var highlighted by mutableIntStateOf(-1)

    /** Highlights the choice at [point]. Returns true when a different choice lights up. */
    fun moveTo(point: Offset, reach: Float): Boolean {
        val next = heldChoiceAt(point, button, rects, reach)
        if (next == highlighted) return false
        highlighted = next
        return next >= 0
    }
}

/** Shows one held button's choices at a time, above everything else in the overlay. */
internal class HoldChoicesHost {
    var open by mutableStateOf<OpenHold?>(null)
        private set

    /** The layer that draws the choices; choices can't open before it is placed. */
    internal var layer: LayoutCoordinates? = null

    fun show(button: LayoutCoordinates?, choices: List<HoldChoice>): OpenHold? {
        val layer = layer?.takeIf { it.isAttached } ?: return null
        if (button == null || !button.isAttached || choices.isEmpty()) return null
        val topLeft = layer.localPositionOf(button, Offset.Zero)
        val bounds = Rect(topLeft, topLeft + Offset(button.size.width.toFloat(), button.size.height.toFloat()))
        return OpenHold(choices, bounds).also { open = it }
    }

    fun close(hold: OpenHold?) {
        if (hold != null && open === hold) open = null
    }
}

internal val LocalHoldChoices = staticCompositionLocalOf<HoldChoicesHost?> { null }

/**
 * A button that taps as usual. Holding it fans [choices] out beside the button in fixed slots.
 * Dragging onto one without lifting highlights it, and lifting picks it. Lifting on the button, or
 * away from every choice, cancels. The choices need a [HoldChoicesLayer] above; without one only
 * the tap works.
 *
 * Each choice is also a custom accessibility action. With a keyboard, holding Enter, or Menu or
 * Shift+F10, opens the choices; the arrow keys move between them, Enter picks and Escape cancels.
 *
 * With a [label] the content's own semantics are replaced by it.
 */
@Composable
internal fun HoldButton(
    onClick: () -> Unit,
    choices: List<HoldChoice>,
    modifier: Modifier = Modifier,
    label: String? = null,
    shape: Shape = CircleShape,
    content: @Composable () -> Unit,
) {
    val host = LocalHoldChoices.current
    val haptics = LocalHapticFeedback.current
    val interactions = remember { MutableInteractionSource() }
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val click by rememberUpdatedState(onClick)
    val offered by rememberUpdatedState(choices)
    val keys = remember(host, haptics) {
        HoldKeys({ click() }, haptics, host) {
            placed[0]?.let { host?.show(it, offered) }
        }
    }
    DisposableEffect(keys) { onDispose(keys::cancel) }
    Box(
        modifier
            .defaultMinSize(48.dp, 48.dp)
            .onPlaced { placed[0] = it }
            .clip(shape)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (label != null) contentDescription = label
                onClick { click(); true }
                if (choices.isNotEmpty()) {
                    customActions = choices.map { CustomAccessibilityAction(it.action) { it.pick(); true } }
                }
            }
            .onFocusChanged { if (!it.isFocused) keys.cancel() }
            .onKeyEvent(keys::onKey)
            .focusable(interactionSource = interactions)
            .indication(interactions, ripple())
            .pointerInput(host) {
                val reach = REACH.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val press = PressInteraction.Press(down.position)
                    interactions.tryEmit(press)
                    var hold: OpenHold? = null
                    var completed = false
                    try {
                        val canHold = host != null && offered.isNotEmpty()
                        val released = if (canHold) {
                            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitRelease(down.id) }
                        } else {
                            awaitRelease(down.id)
                        }
                        if (released == true) {
                            completed = true
                            click()
                        } else if (released == null) {
                            hold = host?.show(placed[0], offered)
                            val opened = hold ?: return@awaitEachGesture
                            val layers = host ?: return@awaitEachGesture
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                // A cancelled gesture arrives as a release that is already consumed.
                                if (change.isConsumed) break
                                change.consume()
                                val at = layers.layer?.takeIf { it.isAttached }
                                    ?.let { layer -> placed[0]?.takeIf { it.isAttached }?.let { layer.localPositionOf(it, change.position) } }
                                    ?: break
                                val lit = opened.highlighted
                                val changed = opened.moveTo(at, reach)
                                if (change.changedToUpIgnoreConsumed()) {
                                    // Only a choice that was already lit counts, never one reached by lifting.
                                    val picked = opened.choices.getOrNull(lit)?.takeIf { opened.highlighted == lit } ?: break
                                    layers.close(opened)
                                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                    picked.pick()
                                    break
                                }
                                if (changed) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            }
                        }
                    } finally {
                        host?.close(hold)
                        interactions.tryEmit(if (completed) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (label != null) Box(Modifier.clearAndSetSemantics {}) { content() } else content()
    }
}

/** True once the finger lifts inside the button, false when it leaves or something else takes the gesture. */
private suspend fun AwaitPointerEventScope.awaitRelease(id: PointerId): Boolean {
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == id } ?: return false
        if (change.isConsumed || change.isOutOfBounds(size, extendedTouchPadding)) return false
        change.consume()
        if (change.changedToUpIgnoreConsumed()) return true
    }
}

/** Keyboard use of one [HoldButton]. */
private class HoldKeys(
    private val click: () -> Unit,
    private val haptics: HapticFeedback,
    private val host: HoldChoicesHost?,
    private val show: () -> OpenHold?,
) {
    private var hold: OpenHold? = null

    /** The press that will act when released. The press that opened the choices never does. */
    private var armed = false

    fun cancel() {
        host?.close(hold)
        hold = null
        armed = false
    }

    fun onKey(event: KeyEvent): Boolean {
        val down = event.type == KeyEventType.KeyDown
        val opened = hold?.takeIf { host?.open === it }
        if (event.key in ENTER) {
            if (down) {
                if (event.nativeKeyEvent.repeatCount == 0) armed = true
                else if (opened == null && armed) { armed = false; open() }
            } else if (armed) {
                armed = false
                if (opened == null) click() else pick(opened)
            }
            return true
        }
        if (opened == null) {
            val menu = event.key == Key.Menu || (event.key == Key.F10 && event.isShiftPressed)
            if (menu && down) open()
            return menu
        }
        if (down) when (event.key) {
            Key.DirectionLeft -> move(opened, -1, 0)
            Key.DirectionRight -> move(opened, 1, 0)
            Key.DirectionUp -> move(opened, 0, -1)
            Key.DirectionDown -> move(opened, 0, 1)
            Key.Escape -> cancel()
            Key.Tab -> { cancel(); return false }
        }
        return true
    }

    private fun open() {
        hold = show()?.also {
            it.highlighted = 0
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    private fun move(opened: OpenHold, dx: Int, dy: Int) {
        val next = choiceTowards(opened.rects, opened.highlighted, dx, dy)
        if (next == opened.highlighted) return
        opened.highlighted = next
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }

    private fun pick(opened: OpenHold) {
        val picked = opened.choices.getOrNull(opened.highlighted)
        cancel()
        if (picked == null) return
        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        picked.pick()
    }

    private companion object {
        val ENTER = setOf(Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar)
    }
}

/**
 * Draws the held button's choices. Put it last in the overlay so it covers everything. It never
 * takes touches: the finger stays with the button it pressed. Screen readers use the button's
 * custom actions instead.
 */
@Composable
internal fun HoldChoicesLayer(host: HoldChoicesHost, modifier: Modifier = Modifier) {
    DisposableEffect(host) { onDispose { host.layer = null } }
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val opened = host.open
    Layout(
        content = {
            opened?.choices?.forEachIndexed { index, choice ->
                key(opened, index) { ChoiceTile(choice, opened, index) }
            }
        },
        modifier = modifier.fillMaxSize().onPlaced { host.layer = it }.clearAndSetSemantics {},
    ) { measurables, constraints ->
        val canvas = IntSize(constraints.maxWidth, constraints.maxHeight)
        val margin = MARGIN.toPx()
        val area = Rect(
            insets.getLeft(density, LayoutDirection.Ltr) + margin,
            insets.getTop(density) + margin,
            canvas.width - insets.getRight(density, LayoutDirection.Ltr) - margin,
            canvas.height - insets.getBottom(density) - margin,
        )
        val gapPx = GAP.toPx()
        val count = measurables.size.coerceAtLeast(1)
        val rowFit = ((area.width - gapPx * (count - 1)) / count).roundToInt().coerceAtLeast(ICON_DISC.roundToPx())
        val maxWidth = minOf(TILE_MAX.roundToPx(), rowFit, area.width.roundToInt().coerceAtLeast(0))
        val tiles = measurables.map { it.measure(Constraints(maxWidth = maxWidth)) }
        val rects = if (opened == null) emptyList() else holdChoiceRects(
            tiles.map { IntSize(it.width, it.height) }, opened.button, area,
            HoldSpacing(gapPx, CLEARANCE.toPx(), BOW.toPx()), layoutDirection == LayoutDirection.Rtl,
        )
        opened?.rects = rects
        layout(canvas.width, canvas.height) {
            tiles.forEachIndexed { index, tile ->
                val rect = rects[index]
                tile.place(
                    (rect.center.x - tile.width / 2f).roundToInt(), (rect.center.y - tile.height / 2f).roundToInt(),
                    // The one that grew covers its neighbours.
                    if (opened?.highlighted == index) 1f else 0f,
                )
            }
        }
    }
}

@Composable
private fun ChoiceTile(choice: HoldChoice, hold: OpenHold, index: Int) {
    val lit = hold.highlighted == index
    val animate = ValueAnimator.areAnimatorsEnabled()
    val entrance = remember(hold, index) { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(hold, index) {
        if (animate) {
            entrance.animateTo(
                1f,
                tween(FAN_DURATION_MILLIS, delayMillis = index * FAN_STAGGER_MILLIS, easing = FastOutSlowInEasing),
            )
        }
    }
    // Compose scales animations by the system setting, so with animations off this jumps too.
    val growth by animateFloatAsState(if (lit) FAN_GROWTH else 1f, tween(FADE_MILLIS), label = "choice")
    val colors = MaterialTheme.colorScheme
    val surface = if (lit) colors.primary else colors.surfaceContainerHigh
    val content = if (lit) colors.onPrimary else colors.onSurface
    Column(
        Modifier.graphicsLayer {
            val t = entrance.value
            val rect = hold.rects.getOrNull(index)
            if (rect != null && t < 1f) {
                translationX = (hold.button.center.x - rect.center.x) * (1f - t)
                translationY = (hold.button.center.y - rect.center.y) * (1f - t)
            }
            alpha = t
            val s = growth * (0.72f + 0.28f * t)
            scaleX = s
            scaleY = s
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            Modifier.size(ICON_DISC),
            shape = CircleShape,
            color = surface,
            contentColor = content,
            shadowElevation = 6.dp,
        ) {
            Box(contentAlignment = Alignment.Center) { choice.icon() }
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = surface,
            contentColor = content,
            shadowElevation = 4.dp,
        ) {
            Text(
                choice.name,
                Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                color = LocalContentColor.current,
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** How far past a choice's edge a finger still picks it: about as far as a fingertip lands from its mark. */
private val REACH = 12.dp
private val GAP = 8.dp
/** Minimum space between the button edge and any choice, keeping choices clear of the fingertip. */
private val CLEARANCE = 20.dp
/** How far outer fan slots curve inward around the button when vertically clear of it. */
private val BOW = 14.dp
private val MARGIN = 8.dp
private val ICON_DISC = 48.dp
private val TILE_MAX = 108.dp
private const val FAN_DURATION_MILLIS = 150
private const val FAN_STAGGER_MILLIS = 25
private const val FAN_GROWTH = 1.14f
