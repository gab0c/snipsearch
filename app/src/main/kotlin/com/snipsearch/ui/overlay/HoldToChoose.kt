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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.input.pointer.PointerEventPass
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.snipsearch.ui.theme.FADE_MILLIS
import kotlin.math.roundToInt

/** One thing a held button can do instead of its usual action. */
internal class HoldChoice(
    /** Shown beside the icon. */
    val name: String,
    /** What a screen reader offers on the button, a whole phrase such as "Search with Startpage". */
    val action: String,
    /** Null when the name says it all, as for a language. */
    val icon: (@Composable () -> Unit)?,
    val pick: () -> Unit,
)

/** The choices on screen while a button is held, in the layer's coordinates. */
internal class OpenHold(
    val choices: List<HoldChoice>,
    val button: Rect,
    val column: Boolean = false,
) {
    /** Set when the layer places the choices. */
    var rects by mutableStateOf(emptyList<Rect>())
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

    fun show(button: LayoutCoordinates?, choices: List<HoldChoice>, column: Boolean = false): OpenHold? {
        val layer = layer?.takeIf { it.isAttached } ?: return null
        if (button == null || !button.isAttached || choices.isEmpty()) return null
        val topLeft = layer.localPositionOf(button, Offset.Zero)
        val bounds = Rect(topLeft, topLeft + Offset(button.size.width.toFloat(), button.size.height.toFloat()))
        return OpenHold(choices, bounds, column).also { open = it }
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
 * With a [label] the content's own semantics are replaced by it. [inBar] is for a button on a bar that
 * drags: the bar can take the finger until the choices open, and they open in a column over or under it.
 */
@Composable
internal fun HoldButton(
    onClick: () -> Unit,
    choices: List<HoldChoice>,
    modifier: Modifier = Modifier,
    label: String? = null,
    shape: Shape = CircleShape,
    inBar: Boolean = false,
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
            placed[0]?.let { host?.show(it, offered, inBar) }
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
                            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitRelease(down.id, inBar) }
                        } else {
                            awaitRelease(down.id, inBar)
                        }
                        if (released == true) {
                            completed = true
                            click()
                        } else if (released == null) {
                            hold = host?.show(placed[0], offered, inBar)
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

/**
 * True once the finger lifts inside the button, false when it leaves or something else takes the
 * gesture. With [yields] a drag handler around the button may take it.
 */
private suspend fun AwaitPointerEventScope.awaitRelease(id: PointerId, yields: Boolean): Boolean {
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == id } ?: return false
        if (change.isConsumed || change.isOutOfBounds(size, extendedTouchPadding)) return false
        val up = change.changedToUpIgnoreConsumed()
        if (up || !yields) change.consume()
        if (up) return true
        // Whatever is around the button sees the move after it, so look again once they have.
        if (yields && awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == id && it.isConsumed }) return false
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
    val nameStyle = MaterialTheme.typography.labelLarge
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
        val spacing = HoldSpacing(GAP.toPx(), CLEARANCE.toPx(), BOW.toPx())
        val widest = if (opened == null) 0f else {
            // Android enlarges small text more than large values, so everything here follows the letter size.
            val letters = nameStyle.fontSize.toPx()
            val line = letters * (nameStyle.lineHeight.value / nameStyle.fontSize.value)
            // A column opens over or under its button, so the room beside it doesn't matter.
            val readable = if (opened.column) Float.POSITIVE_INFINITY
            else minOf(PILL_MAX.toPx(), (PILL_HEIGHT + PILL_END).toPx() + letters * NAME_READABLE)
            val tallest = maxOf(PILL_HEIGHT.toPx(), 2 * (line + PILL_TEXT_MARGIN.toPx()))
            minOf(PILL_MAX.toPx(), widestHoldChoice(measurables.size, tallest, opened.button, area, spacing, readable))
        }
        val tiles = measurables.map { it.measure(Constraints(maxWidth = widest.toInt())) }
        val rects = if (opened == null) emptyList() else holdChoiceRects(
            tiles.map { IntSize(it.width, it.height) }, opened.button, area,
            spacing, layoutDirection == LayoutDirection.Rtl, opened.column,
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
    Surface(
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
        shape = CircleShape,
        color = if (lit) colors.primary else colors.surfaceContainerHigh,
        contentColor = if (lit) colors.onPrimary else colors.onSurface,
        shadowElevation = 6.dp,
    ) {
        Layout(
            content = {
                Box(Modifier.size(if (choice.icon == null) PILL_END else PILL_HEIGHT, PILL_HEIGHT), contentAlignment = Alignment.Center) {
                    choice.icon?.invoke()
                }
                Text(
                    choice.name,
                    Modifier.padding(vertical = PILL_TEXT_MARGIN),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
        ) { (iconBox, name), constraints ->
            val icon = iconBox.measure(Constraints())
            val end = PILL_END.roundToPx()
            val text = name.measure(Constraints(maxWidth = (constraints.maxWidth - icon.width - end).coerceAtLeast(0)))
            val height = maxOf(icon.height, text.height)
            layout(icon.width + text.width + end, height) {
                // Left of the button the icons come last, so they line up along the arc. Rows read as usual.
                val iconLast = hold.rects.all { it.right <= hold.button.left }
                icon.place(if (iconLast) end + text.width else 0, (height - icon.height) / 2)
                text.place(if (iconLast) end else icon.width, (height - text.height) / 2)
            }
        }
    }
}

/** How far past a choice's edge a finger still picks it: about as far as a fingertip lands from its mark. */
private val REACH = 12.dp
private val GAP = 12.dp
/** From the button's edge to a choice level with it, so the fingertip covers neither. */
private val CLEARANCE = 20.dp
/** How much closer to the button the choices above and below it sit, which bends the fan into an arc. */
private val BOW = 16.dp
private val MARGIN = 8.dp
private val PILL_HEIGHT = 48.dp
private val PILL_END = 18.dp
private val PILL_MAX = 260.dp
private val PILL_TEXT_MARGIN = 6.dp
/** Room for a name such as "Copy with line breaks" on two lines, in letter heights. */
private const val NAME_READABLE = 5.3f
private const val FAN_DURATION_MILLIS = 150
private const val FAN_STAGGER_MILLIS = 25
private const val FAN_GROWTH = 1.06f
