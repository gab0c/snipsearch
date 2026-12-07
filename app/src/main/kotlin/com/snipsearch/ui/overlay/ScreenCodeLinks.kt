package com.snipsearch.ui.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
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
 * Places chips of [sizes] centered on [anchors] inside [canvas], keeping [margin] from its edges.
 * A chip that would cover an earlier one moves below it, or above it when there is no room below.
 */
internal fun placeCodeChips(
    anchors: List<Offset>,
    sizes: List<IntSize>,
    canvas: IntSize,
    margin: Int,
    gap: Int,
): List<IntOffset> {
    require(anchors.size == sizes.size)
    val placed = arrayOfNulls<IntOffset>(anchors.size)
    val rects = mutableListOf<Rect>()
    val order = anchors.indices.sortedWith(compareBy({ anchors[it].y }, { anchors[it].x }))
    for (index in order) {
        val size = sizes[index]
        val maxX = (canvas.width - margin - size.width).coerceAtLeast(margin)
        val maxY = (canvas.height - margin - size.height).coerceAtLeast(margin)
        val x = (anchors[index].x - size.width / 2f).roundToInt().coerceIn(margin, maxX)
        var y = (anchors[index].y - size.height / 2f).roundToInt().coerceIn(margin, maxY)
        fun rectAt(top: Int) = Rect(
            x.toFloat(), top.toFloat(), (x + size.width).toFloat(), (top + size.height).toFloat(),
        )
        var attempts = 0
        while (attempts++ < rects.size + 1) {
            val blocker = rects.firstOrNull { it.overlaps(rectAt(y)) } ?: break
            val below = blocker.bottom.roundToInt() + gap
            y = if (below <= maxY) below else (blocker.top.roundToInt() - gap - size.height).coerceAtLeast(margin)
        }
        rects += rectAt(y)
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
) {
    if (codes.isEmpty()) return
    val density = androidx.compose.ui.platform.LocalDensity.current
    val margin = with(density) { 8.dp.roundToPx() }
    val gap = with(density) { 6.dp.roundToPx() }
    Layout(
        content = { codes.forEach { CodeChip(it, onExternalAction) } },
        modifier = modifier,
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val chips = measurables.map { it.measure(loose) }
        val anchors = codes.map { code ->
            val rect = viewport.toCanvas(code.bounds)
            Offset(rect.center.x, rect.center.y)
        }
        val canvas = IntSize(constraints.maxWidth, constraints.maxHeight)
        val offsets = placeCodeChips(anchors, chips.map { IntSize(it.width, it.height) }, canvas, margin, gap)
        layout(constraints.maxWidth, constraints.maxHeight) {
            chips.forEachIndexed { index, chip -> chip.place(offsets[index]) }
        }
    }
}

@Composable
private fun CodeChip(code: ScreenCode, onExternalAction: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val url = code.webUrl
    val description = when {
        url != null -> stringResource(R.string.overlay_open_url, url)
        code.entity.kind == EntityKind.BARCODE -> stringResource(R.string.overlay_copy_barcode)
        else -> stringResource(R.string.overlay_copy_qr)
    }
    val copyLabel = stringResource(if (url != null) R.string.overlay_copy_link else R.string.overlay_copy_qr)
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = MaterialTheme.colorScheme.primary,
        shadowElevation = 6.dp,
        modifier = Modifier
            .widthIn(max = 280.dp)
            .heightIn(min = 48.dp)
            .semantics { contentDescription = description }
            .combinedClickable(
                onClickLabel = description,
                onLongClickLabel = copyLabel,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    context.copyCode(code.entity.value)
                },
                onClick = {
                    if (url != null) {
                        if (BrowserLinkLauncher.open(context, Uri.parse(url))) onExternalAction()
                    } else {
                        context.copyCode(code.entity.value)
                    }
                },
            ),
    ) {
        Row(
            Modifier.padding(start = 14.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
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
