package com.snipsearch.ui.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.snipsearch.extraction.PixelRegion
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun AdjustableCropBox(
    region: PixelRegion,
    viewport: CropViewport,
    onChange: (PixelRegion) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rect = viewport.toCanvas(region)
    val currentRegion by rememberUpdatedState(region)
    val update by rememberUpdatedState(onChange)

    Canvas(modifier.pointerInput(viewport) {
        val hitRadius = 32.dp.toPx()
        val minimum = (24.dp.toPx() / viewport.scale).roundToInt().coerceAtLeast(1)
        awaitEachGesture {
            val down = awaitFirstDown()
            val initial = currentRegion
            val target = cropDragTarget(viewport.toCanvas(initial), down.position, hitRadius)
                ?: return@awaitEachGesture
            var movement = Offset.Zero
            val dragStart = awaitTouchSlopOrCancellation(down.id) { change, overSlop ->
                // A moved box follows the whole displacement, so the finger keeps its exact offset;
                // later steps accumulate per-pointer changes, which keeps pointer handoff working.
                // After a handoff before slop, positions belong to another finger: use its own delta.
                movement = if (target == CropDrag.Move && change.id == down.id) change.position - down.position else overSlop
                change.consume()
            } ?: return@awaitEachGesture
            // Every step is measured from the original box, so the pointer keeps its offset.
            update(target.apply(initial, movement / viewport.scale, viewport.image, minimum))
            drag(dragStart.id) { change ->
                movement += change.positionChange()
                change.consume()
                update(target.apply(initial, movement / viewport.scale, viewport.image, minimum))
            }
        }
    }) {
        val scrim = Color.Black.copy(alpha = 0.55f)
        drawRect(scrim, size = Size(size.width, rect.top.coerceAtLeast(0f)))
        drawRect(scrim, Offset(0f, rect.bottom), Size(size.width, (size.height - rect.bottom).coerceAtLeast(0f)))
        drawRect(scrim, Offset(0f, rect.top), Size(rect.left.coerceAtLeast(0f), rect.height))
        drawRect(scrim, Offset(rect.right, rect.top), Size((size.width - rect.right).coerceAtLeast(0f), rect.height))
        drawRect(Color.White, rect.topLeft, rect.size, style = Stroke(4.dp.toPx()))
        for (corner in CropCorner.entries) {
            val center = corner.anchor(rect)
            drawCircle(Color.Black.copy(alpha = 0.7f), 11.dp.toPx(), center)
            drawCircle(Color.White, 9.dp.toPx(), center)
        }
    }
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

internal enum class CropCorner(val left: Boolean, val top: Boolean) {
    TOP_LEFT(true, true), TOP_RIGHT(false, true), BOTTOM_LEFT(true, false), BOTTOM_RIGHT(false, false);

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
