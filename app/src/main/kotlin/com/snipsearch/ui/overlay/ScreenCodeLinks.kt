package com.snipsearch.ui.overlay

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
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
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.snipsearch.R
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityKind
import com.snipsearch.extraction.ScreenCode
import com.snipsearch.ui.theme.rememberEntrance
import kotlin.math.roundToInt

/** Only the SSID field is public. Escaped delimiters in other fields must not start an SSID. */
internal fun wifiName(payload: String): String? {
    if (!payload.startsWith("WIFI:", ignoreCase = true)) return null
    val field = StringBuilder()
    var escaped = false
    for (c in payload.drop(5)) {
        when {
            escaped -> { field.append(c); escaped = false }
            c == '\\' -> escaped = true
            c == ';' -> {
                if (field.startsWith("S:", ignoreCase = true)) return field.substring(2).ifBlank { null }
                field.clear()
            }
            else -> field.append(c)
        }
    }
    return null
}

/** Never guess whether arbitrary code contents are safe to display or speak. */
@Composable
internal fun codeDescription(entity: DetectedEntity): String {
    val value = entity.value
    val network = wifiName(value)
    return when {
        network != null -> stringResource(R.string.overlay_wifi, network)
        value.startsWith("otpauth", ignoreCase = true) -> stringResource(R.string.overlay_auth_code)
        entity.kind == EntityKind.BARCODE && value.all(Char::isDigit) -> stringResource(R.string.overlay_code_barcode_description, value)
        entity.kind == EntityKind.BARCODE -> stringResource(R.string.overlay_private_barcode)
        else -> stringResource(R.string.overlay_private_qr)
    }
}

internal data class CodeGroup(val indices: List<Int>, val bounds: IntRect)

/** Coalesce touching clusters until their bounding rectangles are disjoint, even at screen edges. */
internal fun groupCodeChips(anchors: List<Offset>, sizes: List<IntSize>, area: IntRect): List<CodeGroup> {
    val groups = mutableListOf<CodeGroup>()
    anchors.forEachIndexed { i, anchor ->
        val size = sizes[i]
        val x = (anchor.x - size.width / 2f).roundToInt().coerceIn(area.left, area.right - size.width)
        val y = (anchor.y - size.height / 2f).roundToInt().coerceIn(area.top, area.bottom - size.height)
        var box = IntRect(x, y, x + size.width, y + size.height)
        val members = mutableListOf(i)
        while (true) {
            val hit = groups.firstOrNull { it.bounds.overlaps(box) } ?: break
            groups.remove(hit)
            members += hit.indices
            val other = hit.bounds
            box = IntRect(minOf(box.left, other.left), minOf(box.top, other.top),
                maxOf(box.right, other.right), maxOf(box.bottom, other.bottom))
        }
        groups += CodeGroup(members.sorted(), box)
    }
    return groups
}

@Composable
internal fun ScreenCodeLinkLayer(
    codes: List<ScreenCode>,
    viewport: CropViewport,
    onExternalAction: () -> Unit,
    modifier: Modifier = Modifier,
    onCopied: (Boolean) -> Unit = {},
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
    val topClearance = with(density) { 60.dp.roundToPx() }
    var showing by remember(codes) { mutableStateOf<List<ScreenCode>>(emptyList()) }
    if (showing.isNotEmpty()) {
        val actions = remember(showing, context) {
            val links = context.availableActions(showing.toEntities()).toSet()
            // A code still copies when there is no browser.
            showing.map { code ->
                val link = DetectedEntity(EntityKind.URL, code.entity.value)
                if (link in links) link else code.entity
            }
        }
        ActionList(actions, onExternalAction, onCopied) { showing = emptyList() }
    }
    SubcomposeLayout(modifier.semantics { isTraversalGroup = true }) { constraints ->
        val area = IntRect(
            left = insets.getLeft(density, layoutDirection) + margin,
            top = insets.getTop(density) + topClearance,
            right = constraints.maxWidth - insets.getRight(density, layoutDirection) - margin,
            bottom = constraints.maxHeight - insets.getBottom(density) - margin,
        )
        if (area.width <= 0 || area.height <= 0) return@SubcomposeLayout layout(constraints.maxWidth, constraints.maxHeight) {}
        val loose = Constraints(maxWidth = area.width, maxHeight = area.height)
        val chips = subcompose("chips") {
            FadingCodeChips(codes, animate) { code, fade ->
                CodeChip(code, { showing = listOf(code) }, onCopied, Modifier.graphicsLayer { alpha = fade.value })
            }
        }.map { it.measure(loose) }
        val groups = groupCodeChips(codes.map { viewport.toCanvas(it.bounds).center }, chips.map { IntSize(it.width, it.height) }, area)
        val placed = groups.map { (indices, box) ->
            val chip = if (indices.size == 1) chips[indices.first()] else subcompose(indices) {
                Surface(
                    onClick = { showing = indices.map(codes::get) },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    contentColor = MaterialTheme.colorScheme.primary,
                    shadowElevation = 6.dp,
                ) {
                    Text(stringResource(R.string.overlay_codes, indices.size), Modifier.padding(horizontal = 18.dp, vertical = 14.dp))
                }
            }.single().measure(Constraints(maxWidth = box.width, maxHeight = box.height))
            chip to box
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placed.forEach { (chip, box) ->
                chip.place(box.left + (box.width - chip.width) / 2, box.top + (box.height - chip.height) / 2)
            }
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
            chip(code, rememberEntrance(animate))
        }
    }
}

@Composable
private fun CodeChip(
    code: ScreenCode,
    inspect: () -> Unit,
    onCopied: (Boolean) -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val url = code.webUrl
    val copyLabel = when {
        url != null -> stringResource(R.string.overlay_copy_link)
        code.entity.kind == EntityKind.BARCODE -> stringResource(R.string.overlay_copy_barcode)
        else -> stringResource(R.string.overlay_copy_qr)
    }
    val label = if (url == null) codeDescription(code.entity) else linkHost(code.entity.value)
    val spoken = if (url == null) label else stringResource(R.string.overlay_code_link_description, label)
    val description = if (url == null) copyLabel else stringResource(R.string.overlay_inspect_link, label)
    val copyAction = { onCopied(context.copyText(code.entity.value)) }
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
                onClick = if (url == null) copyAction else inspect,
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
            Column {
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Text(stringResource(R.string.overlay_hold_copy), style = MaterialTheme.typography.labelSmall)
            }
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
