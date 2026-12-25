package com.snipsearch.ui.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.ui.theme.SnipColors
import kotlin.math.abs
import kotlin.math.roundToInt

/** How far outside the box a corner's touch target reaches. */
internal const val CROP_HANDLE_REACH_DP = 32f

/** Centered 70% default crop region for accessibility actions that enter crop mode without drawing. */
internal fun defaultCropRegion(image: IntSize): PixelRegion {
    val left = (image.width * 15 / 100).coerceIn(0, (image.width - 1).coerceAtLeast(0))
    val top = (image.height * 15 / 100).coerceIn(0, (image.height - 1).coerceAtLeast(0))
    val right = (image.width * 85 / 100).coerceIn((left + 1).coerceAtMost(image.width), image.width)
    val bottom = (image.height * 85 / 100).coerceIn((top + 1).coerceAtMost(image.height), image.height)
    return PixelRegion(left, top, right, bottom)
}

/**
 * Drags that move the box or resize it from a corner. A touch that hits neither is left
 * unconsumed for whatever handles the rest of the screen; one that does is consumed on down.
 * [onDragging] is told when a drag starts changing the box and when it ends.
 */
@Composable
internal fun rememberCropBoxGestures(
    region: PixelRegion,
    viewport: CropViewport,
    onDragging: (Boolean) -> Unit = {},
    onChange: (PixelRegion) -> Unit,
): Modifier {
    val currentRegion by rememberUpdatedState(region)
    val dragging by rememberUpdatedState(onDragging)
    val update by rememberUpdatedState(onChange)
    return Modifier.pointerInput(viewport) {
        val hitRadius = CROP_HANDLE_REACH_DP.dp.toPx()
        val minExtent = (24.dp.toPx() / viewport.scale).roundToInt().coerceAtLeast(1)
        awaitEachGesture {
            val down = awaitFirstDown()
            val initial = currentRegion
            val target = cropDragTarget(viewport.toCanvas(initial), down.position, hitRadius)
                ?: return@awaitEachGesture
            down.consume()
            var movement = Offset.Zero
            val dragStart = awaitTouchSlopOrCancellation(down.id) { change, overSlop ->
                // A moved box follows the whole displacement, so the finger keeps its exact offset;
                // later steps accumulate per-pointer changes, which keeps pointer handoff working.
                // After a handoff before slop, positions belong to another finger: use its own delta.
                movement = if (target == CropDrag.Move && change.id == down.id) change.position - down.position else overSlop
                change.consume()
            } ?: return@awaitEachGesture
            dragging(true)
            var finished = false
            try {
                // Every step is measured from the original box, so the pointer keeps its offset.
                update(target.apply(initial, movement / viewport.scale, viewport.visible, minExtent))
                finished = drag(dragStart.id) { change ->
                    movement += change.positionChange()
                    change.consume()
                    update(target.apply(initial, movement / viewport.scale, viewport.visible, minExtent))
                }
            } finally {
                // Something else took the gesture over, so the drag never happened.
                if (!finished) update(initial)
                dragging(false)
            }
        }
    }
}

internal val CropScrim = Color.Black.copy(alpha = 0.55f)

/**
 * The selected image area: a scrim around it, a white border and corner handles, with screen
 * reader nodes that move and resize it. With [handleGestures] off, the caller handles touches,
 * usually through [rememberCropBoxGestures]. [onClear] adds an action that ends the selection.
 * [onAnnounce] speaks when a screen reader action finds the box already at the edge.
 */
@Composable
internal fun AdjustableCropBox(
    region: PixelRegion,
    viewport: CropViewport,
    onChange: (PixelRegion) -> Unit,
    modifier: Modifier = Modifier,
    handleGestures: Boolean = true,
    onClear: (() -> Unit)? = null,
    onAnnounce: (String) -> Unit = {},
) {
    val rect = viewport.toCanvas(region)
    val grips = remember { Path() }
    val currentRegion by rememberUpdatedState(region)
    val update by rememberUpdatedState(onChange)
    val density = LocalDensity.current
    val minimum = rememberUpdatedState((with(density) { 24.dp.toPx() } / viewport.scale).roundToInt().coerceAtLeast(1))
    val nudgeStep = with(density) { 24.dp.toPx() } / viewport.scale

    val boxDescription = stringResource(R.string.overlay_crop_box_description)
    val moveLeftLabel = stringResource(R.string.overlay_crop_move_left)
    val moveRightLabel = stringResource(R.string.overlay_crop_move_right)
    val moveUpLabel = stringResource(R.string.overlay_crop_move_up)
    val moveDownLabel = stringResource(R.string.overlay_crop_move_down)
    val clearLabel = stringResource(R.string.overlay_clear_image_selection)
    val place = cropPlace(region, viewport.visible)
    val sizeText = stringResource(R.string.overlay_crop_size, place.width, place.height)
    val edges = cropEdges(place)
    val boxState = listOfNotNull(sizeText, stringResource(R.string.overlay_crop_position, place.left, place.top), edges).joinToString(". ")
    val cornerState = listOfNotNull(sizeText, edges).joinToString(". ")
    val leftEdge = stringResource(R.string.overlay_crop_at_left)
    val topEdge = stringResource(R.string.overlay_crop_at_top)
    val rightEdge = stringResource(R.string.overlay_crop_at_right)
    val bottomEdge = stringResource(R.string.overlay_crop_at_bottom)
    val smallest = stringResource(R.string.overlay_crop_smallest)
    fun edgeTowards(delta: Offset) = when {
        delta.x < 0 -> leftEdge
        delta.x > 0 -> rightEdge
        delta.y < 0 -> topEdge
        else -> bottomEdge
    }

    // Physical coordinates, like the screenshot's, also in right-to-left layouts.
    Box(modifier.semantics { isTraversalGroup = true }, contentAlignment = AbsoluteAlignment.TopLeft) {
        Canvas(Modifier.fillMaxSize().then(if (handleGestures) rememberCropBoxGestures(region, viewport, onChange = onChange) else Modifier)) {
            val scrim = CropScrim
            drawRect(scrim, size = Size(size.width, rect.top.coerceAtLeast(0f)))
            drawRect(scrim, Offset(0f, rect.bottom), Size(size.width, (size.height - rect.bottom).coerceAtLeast(0f)))
            drawRect(scrim, Offset(0f, rect.top), Size(rect.left.coerceAtLeast(0f), rect.height))
            drawRect(scrim, Offset(rect.right, rect.top), Size((size.width - rect.right).coerceAtLeast(0f), rect.height))
            drawCropFrame(rect, grips)
        }

        // Non-touch-consuming semantic nodes for TalkBack: the crop box and its 48 dp corner handles.
        val handleSizePx = with(density) { 48.dp.roundToPx() }
        val boxWidthPx = rect.width.roundToInt().coerceAtLeast(handleSizePx)
        val boxHeightPx = rect.height.roundToInt().coerceAtLeast(handleSizePx)
        val boxX = (rect.center.x.roundToInt() - boxWidthPx / 2).coerceIn(0, (viewport.canvas.width - boxWidthPx).coerceAtLeast(0))
        val boxY = (rect.center.y.roundToInt() - boxHeightPx / 2).coerceIn(0, (viewport.canvas.height - boxHeightPx).coerceAtLeast(0))
        val nudgeBox: (Offset) -> Boolean = { delta ->
            val updated = moveCrop(currentRegion, delta, viewport.visible)
            if (updated != currentRegion) update(updated) else onAnnounce(edgeTowards(delta))
            true
        }
        Box(
            Modifier
                .absoluteOffset { IntOffset(boxX, boxY) }
                .size(with(density) { boxWidthPx.toDp() }, with(density) { boxHeightPx.toDp() })
                .semantics {
                    contentDescription = boxDescription
                    stateDescription = boxState
                    customActions = listOfNotNull(
                        CustomAccessibilityAction(moveLeftLabel) { nudgeBox(Offset(-nudgeStep, 0f)) },
                        CustomAccessibilityAction(moveRightLabel) { nudgeBox(Offset(nudgeStep, 0f)) },
                        CustomAccessibilityAction(moveUpLabel) { nudgeBox(Offset(0f, -nudgeStep)) },
                        CustomAccessibilityAction(moveDownLabel) { nudgeBox(Offset(0f, nudgeStep)) },
                        onClear?.let { clear -> CustomAccessibilityAction(clearLabel) { clear(); true } },
                    )
                },
        )

        val maxHandleX = (viewport.canvas.width - handleSizePx).coerceAtLeast(0)
        val maxHandleY = (viewport.canvas.height - handleSizePx).coerceAtLeast(0)
        for (corner in CropCorner.entries) {
            val anchor = corner.anchor(rect)
            val handleX = (anchor.x.roundToInt() - handleSizePx / 2).coerceIn(0, maxHandleX)
            val handleY = (anchor.y.roundToInt() - handleSizePx / 2).coerceIn(0, maxHandleY)
            val handleLabel = stringResource(corner.labelRes)
            val nudgeCorner: (Offset) -> Boolean = { delta ->
                val updated = corner.resize(currentRegion, delta, viewport.visible, minimum.value)
                if (updated != currentRegion) update(updated) else {
                    val outward = (if (corner.left) delta.x < 0 else delta.x > 0) || (if (corner.top) delta.y < 0 else delta.y > 0)
                    onAnnounce(if (outward) edgeTowards(delta) else smallest)
                }
                true
            }
            Box(
                Modifier
                    .absoluteOffset { IntOffset(handleX, handleY) }
                    .size(48.dp)
                    .semantics {
                        contentDescription = handleLabel
                        stateDescription = cornerState
                        role = Role.Button
                        customActions = listOf(
                            CustomAccessibilityAction(moveLeftLabel) { nudgeCorner(Offset(-nudgeStep, 0f)) },
                            CustomAccessibilityAction(moveRightLabel) { nudgeCorner(Offset(nudgeStep, 0f)) },
                            CustomAccessibilityAction(moveUpLabel) { nudgeCorner(Offset(0f, -nudgeStep)) },
                            CustomAccessibilityAction(moveDownLabel) { nudgeCorner(Offset(0f, nudgeStep)) },
                        )
                    },
            )
        }
    }
}

/** A crop's size and position as percentages of the visible screen, and the edges it touches. */
internal data class CropPlace(
    val width: Int, val height: Int, val left: Int, val top: Int,
    val atLeft: Boolean, val atTop: Boolean, val atRight: Boolean, val atBottom: Boolean,
)

internal fun cropPlace(region: PixelRegion, screen: PixelRegion): CropPlace {
    fun percent(part: Int, whole: Int) = (part * 100f / whole.coerceAtLeast(1)).roundToInt().coerceIn(0, 100)
    return CropPlace(
        percent(region.width, screen.width).coerceAtLeast(1), percent(region.height, screen.height).coerceAtLeast(1),
        percent(region.left - screen.left, screen.width), percent(region.top - screen.top, screen.height),
        region.left <= screen.left, region.top <= screen.top, region.right >= screen.right, region.bottom >= screen.bottom,
    )
}

/** "At the left edge. At the top edge", or null when the crop touches none. */
@Composable
private fun cropEdges(place: CropPlace): String? = listOfNotNull(
    if (place.atLeft) stringResource(R.string.overlay_crop_at_left) else null,
    if (place.atTop) stringResource(R.string.overlay_crop_at_top) else null,
    if (place.atRight) stringResource(R.string.overlay_crop_at_right) else null,
    if (place.atBottom) stringResource(R.string.overlay_crop_at_bottom) else null,
).takeIf { it.isNotEmpty() }?.joinToString(". ")

/** Fade outwards only, leaving even a small crop's pixels untouched. */
internal fun DrawScope.drawCropHalo(rect: Rect) {
    val blue = SnipColors.SnipBlueGlow
    clipRect(rect.left, rect.top, rect.right, rect.bottom, ClipOp.Difference) {
        // Overlapping translucent strokes keep the glow local without another blurred screen layer.
        for (step in 8 downTo 1) {
            val alpha = (9 - step) * 0.004f
            drawRect(blue.copy(alpha = alpha), rect.topLeft, rect.size, style = Stroke(step * 3.dp.toPx(), join = StrokeJoin.Round))
        }
        drawRect(blue.copy(alpha = 0.15f), rect.topLeft, rect.size, style = Stroke(2.dp.toPx()))
    }
}

/** Paint only. The scrim, selected pixels, touch targets and semantics use the exact rectangle. */
internal fun DrawScope.drawCropFrame(rect: Rect, grips: Path) {
    val side = rect.minDimension
    if (side <= 0f) return
    val radius = minOf(8.dp.toPx(), side / 6f)
    val edge = minOf(3.dp.toPx(), side / 8f)
    val grip = minOf(7.dp.toPx(), side / 4f)
    val outline = minOf(1.25.dp.toPx(), side / 20f)
    val contrast = Color.Black.copy(alpha = 0.72f)
    val rounding = CornerRadius(radius)
    drawRoundRect(contrast, rect.topLeft, rect.size, rounding, style = Stroke(edge + 2 * outline))
    drawRoundRect(Color.White, rect.topLeft, rect.size, rounding, style = Stroke(edge))

    // Even the round caps stay in the resize zones, leaving the middle free to move a small box.
    fun arm(length: Float) = minOf(24.dp.toPx(), length / 3f - grip / 2f)
    grips.rewind()
    for (corner in CropCorner.entries) {
        val anchor = corner.anchor(rect)
        val x = if (corner.left) 1f else -1f
        val y = if (corner.top) 1f else -1f
        val center = anchor + Offset(x, y) * radius
        grips.moveTo(anchor.x + x * arm(rect.width), anchor.y)
        grips.lineTo(center.x, anchor.y)
        grips.arcTo(Rect(center, radius), if (corner.top) 270f else 90f, -90f * x * y, false)
        grips.lineTo(anchor.x, anchor.y + y * arm(rect.height))
    }
    drawPath(grips, contrast, style = Stroke(grip + 2 * outline, cap = StrokeCap.Round))
    drawPath(grips, Color.White, style = Stroke(grip, cap = StrokeCap.Round))
}

/** What a drag starting at [touch] adjusts; corner handles win over moving the whole box. */
internal sealed interface CropDrag {
    fun apply(region: PixelRegion, delta: Offset, bounds: PixelRegion, minimum: Int): PixelRegion

    data class Resize(val corner: CropCorner) : CropDrag {
        override fun apply(region: PixelRegion, delta: Offset, bounds: PixelRegion, minimum: Int) =
            corner.resize(region, delta, bounds, minimum)
    }

    data object Move : CropDrag {
        override fun apply(region: PixelRegion, delta: Offset, bounds: PixelRegion, minimum: Int) =
            moveCrop(region, delta, bounds)
    }
}

/**
 * Outside the box, each corner keeps its full [radius] target. Inside, a corner claims at most a
 * third of the box on each axis, so even a minimum-size box keeps a central core that moves it.
 */
internal fun cropDragTarget(rect: Rect, touch: Offset, radius: Float): CropDrag? {
    if (!rect.contains(touch)) return hitCropCorner(rect, touch, radius)?.let(CropDrag::Resize)
    val corner = CropCorner.entries.minBy { (touch - it.anchor(rect)).getDistanceSquared() }
    val delta = touch - corner.anchor(rect)
    val inCorner = abs(delta.x) <= minOf(radius, rect.width / 3) && abs(delta.y) <= minOf(radius, rect.height / 3)
    return if (inCorner) CropDrag.Resize(corner) else CropDrag.Move
}

/** Translates [region] by [delta] image pixels, keeping its size and its edges inside [bounds]. */
internal fun moveCrop(region: PixelRegion, delta: Offset, bounds: PixelRegion): PixelRegion {
    val left = (region.left + delta.x.roundToInt()).coerceIn(bounds.left, (bounds.right - region.width).coerceAtLeast(bounds.left))
    val top = (region.top + delta.y.roundToInt()).coerceIn(bounds.top, (bounds.bottom - region.height).coerceAtLeast(bounds.top))
    return PixelRegion(left, top, left + region.width, top + region.height)
}

internal fun hitCropCorner(rect: Rect, touch: Offset, radius: Float): CropCorner? {
    val corner = CropCorner.entries.minBy { (touch - it.anchor(rect)).getDistanceSquared() }
    val delta = touch - corner.anchor(rect)
    return corner.takeIf { abs(delta.x) <= radius && abs(delta.y) <= radius }
}

internal enum class CropCorner(val left: Boolean, val top: Boolean, val labelRes: Int) {
    TOP_LEFT(true, true, R.string.overlay_crop_handle_top_left),
    TOP_RIGHT(false, true, R.string.overlay_crop_handle_top_right),
    BOTTOM_LEFT(true, false, R.string.overlay_crop_handle_bottom_left),
    BOTTOM_RIGHT(false, false, R.string.overlay_crop_handle_bottom_right);

    fun anchor(rect: Rect) = Offset(if (left) rect.left else rect.right, if (top) rect.top else rect.bottom)

    fun resize(region: PixelRegion, delta: Offset, bounds: PixelRegion, minimum: Int): PixelRegion {
        val dx = delta.x.roundToInt()
        val dy = delta.y.roundToInt()
        // Preserve a smaller existing extent if a crop was made before the viewport changed size.
        val minWidth = minOf(minimum, region.width)
        val minHeight = minOf(minimum, region.height)
        return PixelRegion(
            if (left) (region.left + dx).coerceIn(bounds.left, region.right - minWidth) else region.left,
            if (top) (region.top + dy).coerceIn(bounds.top, region.bottom - minHeight) else region.top,
            if (left) region.right else (region.right + dx).coerceIn(region.left + minWidth, bounds.right),
            if (top) region.bottom else (region.bottom + dy).coerceIn(region.top + minHeight, bounds.bottom),
        )
    }
}
