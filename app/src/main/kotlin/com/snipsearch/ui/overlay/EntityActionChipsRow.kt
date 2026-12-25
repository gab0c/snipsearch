package com.snipsearch.ui.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.snipsearch.R
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityAndQrDetector
import com.snipsearch.extraction.EntityKind
import java.net.URI

@Composable
private fun DetectedEntity.label(): String = when (kind) {
    EntityKind.URL -> stringResource(R.string.overlay_inspect_link, linkHost(value))
    EntityKind.EMAIL -> stringResource(R.string.overlay_email, value)
    EntityKind.PHONE -> stringResource(R.string.overlay_dial, value)
    EntityKind.ADDRESS -> stringResource(R.string.overlay_map, value)
    EntityKind.DATE_TIME -> stringResource(R.string.overlay_calendar, value)
    EntityKind.FLIGHT -> stringResource(R.string.overlay_flight, value)
    EntityKind.COUPON -> stringResource(R.string.overlay_copy_coupon, value)
    EntityKind.TRACKING -> stringResource(R.string.overlay_copy_tracking, value)
    EntityKind.QR_CODE, EntityKind.BARCODE -> codeDescription(this)
}

internal fun linkHost(value: String): String {
    val uri = URI(requireNotNull(EntityAndQrDetector.webUrl(value)))
    return uri.host + if (uri.scheme == "http") " · HTTP" else ""
}

/** One secondary slot even for a whole page of contacts. A single link also gets inspection. */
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
            if (single == null || single.kind == EntityKind.URL) show = true
            else context.actOn(single, onExternalAction, onCopied, onFlight)
        },
    ) { ActionIcon(single?.kind) }
    if (show) ActionList(actions, onExternalAction, onCopied, onFlight) { show = false }
}

@Composable
internal fun ActionList(
    actions: List<DetectedEntity>,
    onExternalAction: () -> Unit,
    onCopied: (Boolean) -> Unit,
    onFlight: (String) -> Unit = {},
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    Dialog(onDismissRequest = dismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.padding(vertical = 12.dp)) {
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(actions) { entity ->
                        val link = entity.kind == EntityKind.URL
                        val copyOnly = entity.kind in listOf(EntityKind.QR_CODE, EntityKind.BARCODE, EntityKind.COUPON, EntityKind.TRACKING)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                ActionIcon(entity.kind)
                                Text(if (link) linkHost(entity.value) else entity.label(), style = MaterialTheme.typography.titleMedium)
                            }
                            if (link) {
                                Text(
                                    requireNotNull(EntityAndQrDetector.webUrl(entity.value)),
                                    Modifier.padding(top = 8.dp),
                                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
                                )
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = {
                                    onCopied(context.copyText(entity.value))
                                    dismiss()
                                }) { Text(stringResource(android.R.string.copy)) }
                                if (!copyOnly) {
                                    TextButton(onClick = {
                                        dismiss()
                                        context.actOn(entity, onExternalAction, onCopied, onFlight)
                                    }) { Text(stringResource(if (link) R.string.overlay_open_link else R.string.overlay_use_action)) }
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
                TextButton(onClick = dismiss, modifier = Modifier.align(Alignment.End).padding(end = 16.dp)) {
                    Text(stringResource(android.R.string.cancel))
                }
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
