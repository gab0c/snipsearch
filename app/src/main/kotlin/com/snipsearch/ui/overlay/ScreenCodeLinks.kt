package com.snipsearch.ui.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.snipsearch.R
import com.snipsearch.extraction.EntityKind
import com.snipsearch.extraction.ScreenCode
import kotlin.math.roundToInt

/** Longest label a code chip shows before it trails off. */
internal const val CODE_LABEL_MAX_CHARS = 24

/**
 * Short label for a code chip: a web link without its scheme, or the raw payload, cut to
 * [maxChars] code points with a trailing ellipsis.
 */
internal fun codeChipLabel(value: String, isUrl: Boolean, maxChars: Int = CODE_LABEL_MAX_CHARS): String {
    var label = value.trim().replace(Regex("\\s+"), " ")
    if (isUrl) {
        label = label.replaceFirst(Regex("^(?i)https?://"), "")
        if (label.indexOf('/') == label.length - 1) label = label.dropLast(1)
    }
    val length = label.codePointCount(0, label.length)
    if (length <= maxChars) return label
    val end = label.offsetByCodePoints(0, maxChars - 1)
    return label.substring(0, end).trimEnd() + "…"
}

/**
 * Places chips of [sizes] centered on [anchors] within [area] (left, top, right, bottom in canvas
 * pixels). A chip that would cover an earlier one moves below it. When there is no room below, it
 * moves above its original position instead, and keeps its original position only if neither fits.
 */
internal fun placeCodeChips(
    anchors: List<Offset>,
    sizes: List<IntSize>,
    area: IntRect,
    gap: Int,
): List<IntOffset> {
    require(anchors.size == sizes.size)
    val placed = arrayOfNulls<IntOffset>(anchors.size)
    val rects = mutableListOf<Rect>()
    val order = anchors.indices.sortedWith(compareBy({ anchors[it].y }, { anchors[it].x }))
    for (index in order) {
        val size = sizes[index]
        val maxX = (area.right - size.width).coerceAtLeast(area.left)
        val maxY = (area.bottom - size.height).coerceAtLeast(area.top)
        val x = (anchors[index].x - size.width / 2f).roundToInt().coerceIn(area.left, maxX)
        val start = (anchors[index].y - size.height / 2f).roundToInt().coerceIn(area.top, maxY)
        fun blockerAt(top: Int): Rect? {
            val rect = Rect(x.toFloat(), top.toFloat(), (x + size.width).toFloat(), (top + size.height).toFloat())
            return rects.firstOrNull { it.overlaps(rect) }
        }
        // Each step clears one earlier chip, so the search ends after at most rects.size moves.
        fun search(down: Boolean): Int? {
            var y = start
            while (true) {
                val blocker = blockerAt(y) ?: return y
                y = if (down) blocker.bottom.roundToInt() + gap else blocker.top.roundToInt() - gap - size.height
                if (y > maxY || y < area.top) return null
            }
        }
        val y = search(down = true) ?: search(down = false) ?: start
        rects += Rect(x.toFloat(), y.toFloat(), (x + size.width).toFloat(), (y + size.height).toFloat())
        placed[index] = IntOffset(x, y)
    }
    return placed.map { requireNotNull(it) }
}

/**
 * Chips for decoded codes, each centered on its code. A web link opens in a Custom Tab on tap and
 * is copied on long press; any other payload is copied either way.
 */
@Composable
internal fun ScreenCodeLinkLayer(
    codes: List<ScreenCode>,
    viewport: CropViewport,
    onExternalAction: () -> Unit,
    modifier: Modifier = Modifier,
    onCopied: () -> Unit = {},
) {
    if (codes.isEmpty()) return
    val context = LocalContext.current
    val animate = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
    }
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val layoutDirection = LocalLayoutDirection.current
    val margin = with(density) { 8.dp.roundToPx() }
    val gap = with(density) { 6.dp.roundToPx() }
    // Keep chips clear of system bars and the session's top Close and Search controls.
    val topClearance = with(density) { 60.dp.roundToPx() }
    Layout(
        content = {
            FadingCodeChips(codes, animate) { code, fade ->
                CodeChip(code, onExternalAction, onCopied, Modifier.graphicsLayer { alpha = fade.value })
            }
        },
        modifier = modifier.semantics { isTraversalGroup = true },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val chips = measurables.map { it.measure(loose) }
        val anchors = codes.map { code ->
            val rect = viewport.toCanvas(code.bounds)
            Offset(rect.center.x, rect.center.y)
        }
        val area = IntRect(
            left = insets.getLeft(density, layoutDirection) + margin,
            top = insets.getTop(density) + topClearance,
            right = constraints.maxWidth - insets.getRight(density, layoutDirection) - margin,
            bottom = constraints.maxHeight - insets.getBottom(density) - margin,
        )
        val offsets = placeCodeChips(anchors, chips.map { IntSize(it.width, it.height) }, area, gap)
        layout(constraints.maxWidth, constraints.maxHeight) {
            chips.forEachIndexed { index, chip -> chip.place(offsets[index]) }
        }
    }
}

/**
 * Scan passes append results and a crop can filter or reorder them. Keep the fade with the
 * printed symbol (including its bounds), even for repeated payloads. Read opacity at draw time.
 */
@Composable
internal fun FadingCodeChips(
    codes: List<ScreenCode>,
    animate: Boolean,
    chip: @Composable (ScreenCode, State<Float>) -> Unit,
) {
    codes.forEach { code ->
        key(code) {
            val fade = remember { Animatable(if (animate) 0f else 1f) }
            LaunchedEffect(Unit) {
                if (animate) fade.animateTo(1f, tween(140, easing = LinearOutSlowInEasing))
            }
            chip(code, fade.asState())
        }
    }
}

@Composable
private fun CodeChip(
    code: ScreenCode,
    onExternalAction: () -> Unit,
    onCopied: () -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val url = code.webUrl
    val description = when {
        url != null -> stringResource(R.string.overlay_open_link)
        code.entity.kind == EntityKind.BARCODE -> stringResource(R.string.overlay_copy_barcode)
        else -> stringResource(R.string.overlay_copy_qr)
    }
    val copyLabel = when {
        url != null -> stringResource(R.string.overlay_copy_link)
        code.entity.kind == EntityKind.BARCODE -> stringResource(R.string.overlay_copy_barcode)
        else -> stringResource(R.string.overlay_copy_qr)
    }
    val copied = url ?: code.entity.value
    // Screen readers get the kind and whole payload, not the shortened chip label.
    val spoken = when {
        url != null -> stringResource(R.string.overlay_code_link_description, url)
        code.entity.kind == EntityKind.BARCODE -> stringResource(R.string.overlay_code_barcode_description, code.entity.value)
        else -> stringResource(R.string.overlay_code_qr_description, code.entity.value)
    }
    val copyAction = {
        context.copyCode(copied)
        onCopied()
    }
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = MaterialTheme.colorScheme.primary,
        shadowElevation = 6.dp,
        modifier = modifier
            .widthIn(min = 48.dp, max = 280.dp)
            .heightIn(min = 48.dp)
            // Clip first so the press ripple follows the pill.
            .clip(CircleShape)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = description,
                onLongClickLabel = copyLabel,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    copyAction()
                },
                onClick = {
                    if (url != null) {
                        if (BrowserLinkLauncher.open(context, Uri.parse(url))) onExternalAction()
                    } else {
                        copyAction()
                    }
                },
            )
            .semantics(mergeDescendants = true) {
                contentDescription = spoken
                if (url != null) {
                    customActions = listOf(
                        CustomAccessibilityAction(copyLabel) {
                            copyAction()
                            true
                        },
                    )
                }
            },
    ) {
        Row(
            Modifier
                .clearAndSetSemantics {}
                .padding(start = 14.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CodeChipIcon(if (url != null) null else code.entity.kind, MaterialTheme.colorScheme.primary)
            Text(
                codeChipLabel(url ?: code.entity.value, isUrl = url != null),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

/** A chain link for web links ([kind] null), or a small code glyph for other payloads. */
@Composable
private fun CodeChipIcon(kind: EntityKind?, color: Color) {
    Canvas(Modifier.size(22.dp)) {
        scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
            val stroke = Stroke(2.2f)
            if (kind == null) {
                // Material's horizontal chain link: two open loops joined by a bar.
                drawPath(Path().apply {
                    moveTo(10f, 7f); lineTo(7f, 7f)
                    arcTo(Rect(2f, 7f, 12f, 17f), 270f, -180f, false)
                    lineTo(10f, 17f)
                    moveTo(14f, 7f); lineTo(17f, 7f)
                    arcTo(Rect(12f, 7f, 22f, 17f), 270f, 180f, false)
                    lineTo(14f, 17f)
                    moveTo(8f, 12f); lineTo(16f, 12f)
                }, color, style = stroke)
            } else if (kind == EntityKind.BARCODE) {
                for (x in listOf(4f, 7f, 11f, 13f, 17f, 20f)) drawLine(color, Offset(x, 5f), Offset(x, 19f), 1.8f)
            } else {
                for ((x, y) in listOf(3f to 3f, 14f to 3f, 3f to 14f)) {
                    drawRect(color, Offset(x, y), Size(7f, 7f), style = stroke)
                }
                drawRect(color, Offset(15f, 15f), Size(3f, 3f))
                drawRect(color, Offset(19f, 19f), Size(2f, 2f))
            }
        }
    }
}

private fun Context.copyCode(value: String) {
    val clip = ClipData.newPlainText(getString(R.string.overlay_clip_label), value)
    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
}
