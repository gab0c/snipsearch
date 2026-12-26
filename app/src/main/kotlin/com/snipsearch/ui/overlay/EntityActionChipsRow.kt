package com.snipsearch.ui.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityAndQrDetector
import com.snipsearch.extraction.EntityKind

@Composable
private fun DetectedEntity.label(): String = when (kind) {
    EntityKind.URL -> stringResource(R.string.overlay_open_destination, requireNotNull(EntityAndQrDetector.webUrl(value)))
    EntityKind.EMAIL -> stringResource(R.string.overlay_email, value)
    EntityKind.PHONE -> stringResource(R.string.overlay_dial, value)
    EntityKind.ADDRESS -> stringResource(R.string.overlay_map, value)
    EntityKind.DATE_TIME -> stringResource(R.string.overlay_calendar, value)
    EntityKind.FLIGHT -> stringResource(R.string.overlay_flight, value)
    EntityKind.COUPON -> stringResource(R.string.overlay_copy_coupon, value)
    EntityKind.TRACKING -> stringResource(R.string.overlay_copy_tracking, value)
    EntityKind.QR_CODE, EntityKind.BARCODE -> codeCopyLabel(this)
}

/** One secondary slot even for a whole page of contacts. A single link opens directly on tap. */
@Composable
internal fun EntityActions(
    entities: List<DetectedEntity>,
    onExternalAction: () -> Unit,
    onCopied: (Boolean) -> Unit,
    onFlight: (String) -> Unit,
) {
    val context = LocalContext.current
    val actions = remember(context, entities) { context.availableActions(entities) }
    if (actions.isEmpty()) return
    val single = actions.singleOrNull()
    var show by remember(actions) { mutableStateOf(false) }
    DescribedIconButton(
        label = single?.label() ?: stringResource(R.string.overlay_more_actions, actions.size),
        onClick = {
            if (single == null) show = true
            else context.actOn(single, onExternalAction, onCopied, onFlight)
        },
    ) { ActionIcon(single?.kind) }
    if (show) ActionList(actions, onExternalAction, onCopied, onFlight) { show = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActionList(
    actions: List<DetectedEntity>,
    onExternalAction: () -> Unit,
    onCopied: (Boolean) -> Unit,
    onFlight: (String) -> Unit = {},
    numbered: Boolean = false,
    canOpen: (String) -> Boolean = { true },
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = { BottomSheetDefaults.DragHandle() },
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal) },
    ) {
        LazyColumn(
            Modifier.fillMaxWidth().padding(bottom = 16.dp),
        ) {
            itemsIndexed(actions) { index, entity ->
                if (index > 0) {
                    HorizontalDivider(
                        Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
                ActionRow(
                    entity = entity,
                    number = if (numbered) index + 1 else null,
                    canOpen = canOpen,
                    onAction = {
                        dismiss()
                        context.actOn(entity, onExternalAction, onCopied, onFlight)
                    },
                    onCopy = {
                        val code = entity.kind == EntityKind.QR_CODE || entity.kind == EntityKind.BARCODE
                        onCopied(context.copyText(entity.value, sensitive = code && isSensitiveCodePayload(entity)))
                        dismiss()
                    },
                )
            }
        }
    }
}

/** Grouped codes and selected entities share the same primary and copy targets. */
@Composable
private fun ActionRow(
    entity: DetectedEntity,
    number: Int?,
    canOpen: (String) -> Boolean,
    onAction: () -> Unit,
    onCopy: () -> Unit,
) {
    val isCode = entity.kind == EntityKind.QR_CODE || entity.kind == EntityKind.BARCODE
    val copyOnly = isCode || entity.kind == EntityKind.COUPON || entity.kind == EntityKind.TRACKING
    val url = if (entity.kind == EntityKind.URL) EntityAndQrDetector.webUrl(entity.value) else null
    val link = url?.let { remember(it) { linkDisplay(it) } }
    val label = entity.label()
    val spoken = if (number == null) label else "$number. $label"
    val primary = when {
        copyOnly -> Modifier.clickable(role = Role.Button, onClick = onCopy)
        url == null -> Modifier.clickable(role = Role.Button, onClick = onAction)
        canOpen(url) -> Modifier.combinedClickable(
            role = Role.Button,
            onClickLabel = stringResource(R.string.overlay_open_link),
            onLongClickLabel = stringResource(R.string.overlay_copy_link),
            onLongClick = onCopy,
            onClick = onAction,
        )
        else -> Modifier
    }
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).fillMaxHeight().defaultMinSize(minHeight = 56.dp)
                .then(primary)
                .semantics(mergeDescendants = true) { contentDescription = spoken }
                .padding(start = 16.dp, end = if (copyOnly) 16.dp else 8.dp, top = 12.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (number != null) RowNumberBadge(number)
            val info = if (isCode) remember(entity) { classifyCodePayload(entity) } else null
            if (info != null) {
                CodeChipIcon(iconForPayload(info.kind, entity.kind), MaterialTheme.colorScheme.onSurfaceVariant)
            } else ActionIcon(entity.kind)
            val text = Modifier.weight(1f).clearAndSetSemantics {}
            if (link != null) WrappedLinkAddress(link, text)
            else Text(if (info != null) codeDescription(entity, info) else label, text, style = MaterialTheme.typography.bodyLarge)
            if (copyOnly) CodeCopyIcon(MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!copyOnly) {
            val copyLabel = if (link == null) stringResource(R.string.overlay_copy_value, entity.value)
                else stringResource(R.string.overlay_copy_link_to, link.host)
            VerticalDivider(Modifier.height(24.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Box(
                Modifier.fillMaxHeight().defaultMinSize(minWidth = 56.dp, minHeight = 56.dp)
                    .clickable(role = Role.Button, onClick = onCopy)
                    .semantics { contentDescription = copyLabel }
                    .padding(end = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                CodeCopyIcon(MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun ActionIcon(kind: EntityKind?) {
    val color = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.size(24.dp)) {
        scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
            val stroke = Stroke(1.8f)
            when (kind) {
                null -> for (x in listOf(5f, 12f, 19f)) drawCircle(color, 2f, Offset(x, 12f))
                EntityKind.ADDRESS -> {
                    drawPath(Path().apply {
                        moveTo(12f, 22f)
                        cubicTo(10f, 19f, 4f, 13f, 4f, 10f)
                        cubicTo(4f, -1f, 20f, -1f, 20f, 10f)
                        cubicTo(20f, 13f, 14f, 19f, 12f, 22f)
                    }, color, style = stroke)
                    drawCircle(color, 2.6f, Offset(12f, 10f), style = stroke)
                }
                EntityKind.DATE_TIME -> {
                    drawRoundRect(color, Offset(3f, 5f), Size(18f, 16f), CornerRadius(2f), style = stroke)
                    drawLine(color, Offset(3f, 10f), Offset(21f, 10f), 1.8f)
                    for (x in listOf(7f, 17f)) drawLine(color, Offset(x, 2f), Offset(x, 7f), 1.8f)
                    drawLine(color, Offset(12f, 12f), Offset(12f, 19f), 1.8f)
                    drawLine(color, Offset(8.5f, 15.5f), Offset(15.5f, 15.5f), 1.8f)
                }
                EntityKind.FLIGHT -> drawPath(Path().apply {
                    moveTo(12f, 1f); lineTo(13.5f, 3f); lineTo(13.5f, 9f)
                    lineTo(22f, 14f); lineTo(22f, 16f); lineTo(13.5f, 13f)
                    lineTo(13.5f, 18f); lineTo(16f, 20f); lineTo(16f, 22f)
                    lineTo(12f, 21f); lineTo(8f, 22f); lineTo(8f, 20f)
                    lineTo(10.5f, 18f); lineTo(10.5f, 13f); lineTo(2f, 16f)
                    lineTo(2f, 14f); lineTo(10.5f, 9f); lineTo(10.5f, 3f); close()
                }, color)
                EntityKind.EMAIL -> {
                    drawRoundRect(color, Offset(2f, 4f), Size(20f, 16f),
                        CornerRadius(2f), style = stroke)
                    drawPath(Path().apply {
                        moveTo(2f, 5f); lineTo(12f, 13f); lineTo(22f, 5f)
                    }, color, style = stroke)
                }
                EntityKind.PHONE -> drawPath(Path().apply {
                    moveTo(6.6f, 10.8f)
                    cubicTo(8.1f, 13.9f, 10.1f, 15.9f, 13.2f, 17.4f)
                    lineTo(15.4f, 15.2f); lineTo(21f, 17f); lineTo(21f, 21f)
                    cubicTo(11f, 22f, 2f, 13f, 3f, 3f)
                    lineTo(7f, 3f); lineTo(8.8f, 8.6f); close()
                }, color, style = stroke)
                EntityKind.URL -> {
                    drawPath(Path().apply {
                        moveTo(11f, 4f); lineTo(4f, 4f); lineTo(4f, 20f); lineTo(20f, 20f); lineTo(20f, 13f)
                        moveTo(13f, 3f); lineTo(21f, 3f); lineTo(21f, 11f)
                        moveTo(21f, 3f); lineTo(11f, 13f)
                    }, color, style = stroke)
                }
                // Copyable entities use the same copy glyph plus a small identifying mark.
                else -> {
                    drawRect(color, Offset(8f, 7f), Size(13f, 15f), style = stroke)
                    drawPath(Path().apply {
                        moveTo(5f, 17f); lineTo(3f, 17f); lineTo(3f, 2f); lineTo(16f, 2f); lineTo(16f, 4f)
                    }, color, style = stroke)
                    if (kind == EntityKind.BARCODE) {
                        for (x in listOf(11f, 14f, 18f)) drawLine(color, Offset(x, 11f), Offset(x, 18f), 1f)
                    } else {
                        drawRect(color, Offset(11f, 11f), Size(3f, 3f), style = stroke)
                    }
                }
            }
        }
    }
}
