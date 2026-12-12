package com.snipsearch.ui.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
 */
@Composable
internal fun rememberCropBoxGestures(
    region: PixelRegion,
    viewport: CropViewport,
    onChange: (PixelRegion) -> Unit,
): Modifier {
    val currentRegion by rememberUpdatedState(region)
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
            // Every step is measured from the original box, so the pointer keeps its offset.
            update(target.apply(initial, movement / viewport.scale, viewport.image, minExtent))
            drag(dragStart.id) { change ->
                movement += change.positionChange()
                change.consume()
                update(target.apply(initial, movement / viewport.scale, viewport.image, minExtent))
            }
        }
    }
}

internal val CropScrim = Color.Black.copy(alpha = 0.55f)

/**
 * The selected image area: a scrim around it, a white border and corner handles, with screen
 * reader nodes that move and resize it. With [handleGestures] off, the caller handles touches,
 * usually through [rememberCropBoxGestures]. [onClear] adds an action that ends the selection.
 */
@Composable
internal fun AdjustableCropBox(
    region: PixelRegion,
    viewport: CropViewport,
    onChange: (PixelRegion) -> Unit,
    modifier: Modifier = Modifier,
    handleGestures: Boolean = true,
    onClear: (() -> Unit)? = null,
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

    Box(modifier.semantics { isTraversalGroup = true }) {
        Canvas(Modifier.fillMaxSize().then(if (handleGestures) rememberCropBoxGestures(region, viewport, onChange) else Modifier)) {
            val scrim = CropScrim
            drawRect(scrim, size = Size(size.width, rect.top.coerceAtLeast(0f)))
            drawRect(scrim, Offset(0f, rect.bottom), Size(size.width, (size.height - rect.bottom).coerceAtLeast(0f)))
            drawRect(scrim, Offset(0f, rect.top), Size(rect.left.coerceAtLeast(0f), rect.height))
            drawRect(scrim, Offset(rect.right, rect.top), Size((size.width - rect.right).coerceAtLeast(0f), rect.height))
            drawCropHalo(rect)
            drawCropFrame(rect, grips)
        }

        // Non-touch-consuming semantic nodes for TalkBack: the crop box and its 48 dp corner handles.
        val handleSizePx = with(density) { 48.dp.roundToPx() }
        val boxWidthPx = rect.width.roundToInt().coerceAtLeast(handleSizePx)
        val boxHeightPx = rect.height.roundToInt().coerceAtLeast(handleSizePx)
        val boxX = (rect.center.x.roundToInt() - boxWidthPx / 2).coerceIn(0, (viewport.canvas.width - boxWidthPx).coerceAtLeast(0))
        val boxY = (rect.center.y.roundToInt() - boxHeightPx / 2).coerceIn(0, (viewport.canvas.height - boxHeightPx).coerceAtLeast(0))
        val nudgeBox: (Offset) -> Boolean = { delta ->
            val updated = moveCrop(currentRegion, delta, viewport.image)
            if (updated != currentRegion) {
                update(updated)
                true
            } else {
                false
            }
        }
        Box(
            Modifier
                .offset { IntOffset(boxX, boxY) }
                .size(with(density) { boxWidthPx.toDp() }, with(density) { boxHeightPx.toDp() })
                .semantics {
                    contentDescription = boxDescription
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
                val updated = corner.resize(currentRegion, delta, viewport.image, minimum.value)
                if (updated != currentRegion) {
                    update(updated)
                    true
                } else {
                    false
                }
            }
            Box(
                Modifier
                    .offset { IntOffset(handleX, handleY) }
                    .size(48.dp)
                    .semantics {
                        contentDescription = handleLabel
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

/** Fade outwards only, leaving even a small crop's pixels untouched. */
internal fun DrawScope.drawCropHalo(rect: Rect) {
    val blue = SnipColors.SnipBlueGlow
    clipRect(rect.left, rect.top, rect.right, rect.bottom, ClipOp.Difference) {
        // Overlapping translucent strokes keep the glow local without another blurred screen layer.
        for (step in 12 downTo 1) {
            val alpha = (13 - step) * 0.006f
            drawRect(blue.copy(alpha = alpha), rect.topLeft, rect.size, style = Stroke(step * 3.dp.toPx(), join = StrokeJoin.Round))
        }
        drawRect(blue.copy(alpha = 0.65f), rect.topLeft, rect.size, style = Stroke(2.dp.toPx()))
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
    fun apply(region: PixelRegion, delta: Offset, image: IntSize, minimum: Int): PixelRegion

    data class Resize(val corner: CropCorner) : CropDrag {
        override fun apply(region: PixelRegion, delta: Offset, image: IntSize, minimum: Int) =
            corner.resize(region, delta, image, minimum)
    }

    data object Move : CropDrag {
        override fun apply(region: PixelRegion, delta: Offset, image: IntSize, minimum: Int) =
            moveCrop(region, delta, image)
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

/** Translates [region] by [delta] image pixels, keeping its size and its edges inside [image]. */
internal fun moveCrop(region: PixelRegion, delta: Offset, image: IntSize): PixelRegion {
    val left = (region.left + delta.x.roundToInt()).coerceIn(0, (image.width - region.width).coerceAtLeast(0))
    val top = (region.top + delta.y.roundToInt()).coerceIn(0, (image.height - region.height).coerceAtLeast(0))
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

    fun resize(region: PixelRegion, delta: Offset, image: IntSize, minimum: Int): PixelRegion {
        val dx = delta.x.roundToInt()
        val dy = delta.y.roundToInt()
        // Preserve a smaller existing extent if a crop was made before the viewport changed size.
        val minWidth = minOf(minimum, region.width)
        val minHeight = minOf(minimum, region.height)
        return PixelRegion(
            if (left) (region.left + dx).coerceIn(0, region.right - minWidth) else region.left,
            if (top) (region.top + dy).coerceIn(0, region.bottom - minHeight) else region.top,
            if (left) region.right else (region.right + dx).coerceIn(region.left + minWidth, image.width),
            if (top) region.bottom else (region.bottom + dy).coerceIn(region.top + minHeight, image.height),
        )
    }
}
