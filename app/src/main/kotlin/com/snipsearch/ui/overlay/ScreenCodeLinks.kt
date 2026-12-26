package com.snipsearch.ui.overlay

import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityKind
import com.snipsearch.extraction.ScreenCode
import com.snipsearch.ui.theme.rememberEntrance
import kotlin.math.roundToInt

@Composable
internal fun codeDescription(entity: DetectedEntity, info: CodePayloadInfo): String {
    return when (info.kind) {
        CodePayloadKind.WIFI -> if (info.detail != null) {
            stringResource(R.string.overlay_wifi, info.detail)
        } else {
            stringResource(R.string.overlay_wifi_unnamed)
        }
        CodePayloadKind.LOGIN -> stringResource(R.string.overlay_login_code)
        CodePayloadKind.PAYMENT -> stringResource(R.string.overlay_payment_code)
        CodePayloadKind.PRIVATE_KEY -> stringResource(R.string.overlay_private_key)
        CodePayloadKind.TOKEN -> stringResource(R.string.overlay_access_code)
        CodePayloadKind.BARCODE_DIGITS -> requireNotNull(info.detail)
        CodePayloadKind.TEXT -> info.detail ?: stringResource(
            if (entity.kind == EntityKind.BARCODE) R.string.overlay_barcode else R.string.overlay_qr_code,
        )
    }
}

@Composable
internal fun codeCopyLabel(entity: DetectedEntity, info: CodePayloadInfo = remember(entity) { classifyCodePayload(entity) }): String {
    return when (info.kind) {
        CodePayloadKind.WIFI -> if (info.detail != null) {
            stringResource(R.string.overlay_copy_wifi, info.detail)
        } else {
            stringResource(R.string.overlay_copy_wifi_unnamed)
        }
        CodePayloadKind.BARCODE_DIGITS -> stringResource(R.string.overlay_copy_barcode_value, requireNotNull(info.detail))
        else -> stringResource(R.string.overlay_copy_value, codeDescription(entity, info))
    }
}

@Composable
internal fun ScreenCodeLinkLayer(
    codes: List<ScreenCode>,
    viewport: CropViewport,
    onExternalAction: () -> Unit,
    modifier: Modifier = Modifier,
    onCopied: (Boolean) -> Unit = {},
    avoid: () -> List<Rect> = { emptyList() },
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
    val staggerGapPx = with(density) { 4.dp.roundToPx() }
    val browserSchemes = remember(context) {
        val probes = listOf("http", "https").map { DetectedEntity(EntityKind.URL, "$it://example.invalid/") }
        context.availableActions(probes).map { it.value.substringBefore(':') }
    }
    fun canOpen(url: String) = url.substringBefore(':') in browserSchemes

    // Freeze hit targets while a finger is down so newly arriving scan passes cannot retarget a press.
    var pressedCodes by remember { mutableStateOf<List<ScreenCode>?>(null) }
    val activeCodes = pressedCodes ?: codes

    var showing by remember { mutableStateOf<List<ScreenCode>>(emptyList()) }
    LaunchedEffect(codes) {
        if (showing.isNotEmpty() && showing.any { it !in codes }) showing = emptyList()
    }
    val orderedShowing = remember(showing, layoutDirection) {
        orderCodesForList(showing, rtl = layoutDirection == LayoutDirection.Rtl)
    }

    if (orderedShowing.isNotEmpty()) {
        ActionList(
            actions = orderedShowing.map { code ->
                if (code.webUrl != null) DetectedEntity(EntityKind.URL, code.entity.value) else code.entity
            },
            onExternalAction = onExternalAction,
            onCopied = onCopied,
            numbered = true,
            canOpen = ::canOpen,
            dismiss = { showing = emptyList() },
        )
    }

    val freezePointer = Modifier.pointerInput(activeCodes) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                pressedCodes = activeCodes.takeIf { event.changes.any { it.pressed } }
            }
        }
    }

    SubcomposeLayout(modifier.semantics { isTraversalGroup = true }) { constraints ->
        val area = IntRect(
            left = insets.getLeft(density, layoutDirection) + margin,
            top = insets.getTop(density) + topClearance,
            right = constraints.maxWidth - insets.getRight(density, layoutDirection) - margin,
            bottom = constraints.maxHeight - insets.getBottom(density) - margin,
        )
        if (area.width <= 0 || area.height <= 0) return@SubcomposeLayout layout(constraints.maxWidth, constraints.maxHeight) {}

        if (orderedShowing.isNotEmpty()) {
            val markers = subcompose("markers") {
                orderedShowing.forEachIndexed { index, code ->
                    key(code) { CodeNumberMarker(index + 1) }
                }
            }.map { it.measure(Constraints(maxWidth = area.width, maxHeight = area.height)) }
            return@SubcomposeLayout layout(constraints.maxWidth, constraints.maxHeight) {
                orderedShowing.forEachIndexed { index, code ->
                    val marker = markers[index]
                    val box = placeCentered(viewport.toCanvas(code.bounds).center, IntSize(marker.width, marker.height), area)
                    marker.place(box.left, box.top)
                }
            }
        }

        val maxChipWidthPx = minOf(320.dp.roundToPx(), (area.width - 16.dp.roundToPx()).coerceAtLeast(48.dp.roundToPx()))
            .coerceAtMost(area.width)
        val loose = Constraints(maxWidth = maxChipWidthPx, maxHeight = area.height)

        fun measureChips(items: List<ScreenCode>, slot: Int? = null) = subcompose(slot ?: "full") {
            FadingCodeChips(items, animate) { code, fade ->
                CodeChip(
                    code = code,
                    showPath = slot == null,
                    canOpen = code.webUrl?.let(::canOpen) == true,
                    onExternalAction = onExternalAction,
                    onCopied = onCopied,
                    modifier = freezePointer.graphicsLayer { alpha = fade.value },
                )
            }
        }.map { it.measure(loose) }

        val fullChips = measureChips(activeCodes)
        val symbols = activeCodes.map { viewport.toCanvas(it.bounds) }
        val fullSizes = fullChips.map { IntSize(it.width, it.height) }
        // A second composition is only needed for links that would overlap a neighbour.
        val compactByIndex = mutableMapOf<Int, Placeable>()
        fun compactSize(index: Int): IntSize {
            val code = activeCodes[index]
            if (code.webUrl?.let { linkDisplay(it).path } == null) return fullSizes[index]
            val chip = measureChips(listOf(code), index).single()
            compactByIndex[index] = chip
            return IntSize(chip.width, chip.height)
        }
        val avoidRects = avoid().map {
            IntRect(it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt())
        }
        val items = layoutCodeChips(symbols, fullSizes, ::compactSize, area, margin, staggerGapPx, avoidRects)
        val placed = items.map { item ->
            when (item) {
                is PlacedCodeItem.Single -> {
                    val chip = if (item.compact) compactByIndex.getValue(item.index) else fullChips[item.index]
                    chip to item.bounds
                }
                is PlacedCodeItem.Group -> {
                    val groupChip = subcompose(item.indices) {
                        CodeGroupChip(item.indices.size, freezePointer) {
                            showing = item.indices.map(activeCodes::get)
                        }
                    }.single().measure(Constraints(maxWidth = area.width, maxHeight = area.height))
                    val center = Offset((item.bounds.left + item.bounds.right) / 2f, (item.bounds.top + item.bounds.bottom) / 2f)
                    val box = placeCentered(center, IntSize(groupChip.width, groupChip.height), area)
                    groupChip to box
                }
            }
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placed.forEach { (chip, box) ->
                chip.place(box.left, box.top)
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
private fun CodeGroupChip(count: Int, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 8.dp,
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CodeChipIcon(CodeIconKind.QR, MaterialTheme.colorScheme.onSurface)
            Text(
                stringResource(R.string.overlay_codes, count),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                painterResource(R.drawable.ic_expand_more),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CodeNumberMarker(number: Int) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shadowElevation = 6.dp,
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.surface),
        modifier = Modifier.size(30.dp).clearAndSetSemantics {},
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = number.toString(),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun CodeChip(
    code: ScreenCode,
    showPath: Boolean,
    canOpen: Boolean,
    onExternalAction: () -> Unit,
    onCopied: (Boolean) -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val url = code.webUrl
    if (url != null) {
        val display = remember(code.entity.value) { linkDisplay(code.entity.value) }
        val openAction = {
            if (BrowserLinkLauncher.open(context, Uri.parse(url))) onExternalAction()
        }
        val copyAction = { onCopied(context.copyText(code.entity.value)) }
        val openDestination = stringResource(R.string.overlay_open_destination, url)
        val openClickLabel = stringResource(R.string.overlay_open_link)
        val copyLinkLabel = stringResource(R.string.overlay_copy_link)
        val copyLinkToHost = stringResource(R.string.overlay_copy_link_to, display.host)
        val startShape = RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)
        val endShape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp)
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = 8.dp,
            modifier = modifier
                .heightIn(min = 48.dp),
        ) {
            Row(
                Modifier.height(IntrinsicSize.Min),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val linkModifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxHeight()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(startShape)
                    .let { base ->
                        if (canOpen) {
                            base
                                .combinedClickable(
                                    role = Role.Button,
                                    onClickLabel = openClickLabel,
                                    onLongClickLabel = copyLinkLabel,
                                    onLongClick = copyAction,
                                    onClick = openAction,
                                )
                                .semantics { contentDescription = openDestination }
                        } else {
                            base.semantics(mergeDescendants = true) {
                                contentDescription = url
                            }
                        }
                    }
                    .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
                Row(
                    modifier = linkModifier,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CodeChipIcon(CodeIconKind.LINK, MaterialTheme.colorScheme.onSurface)
                    LinkAddressText(
                        display = display,
                        showPath = showPath,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
                VerticalDivider(
                    Modifier
                        .padding(horizontal = 4.dp)
                        .height(24.dp)
                        .width(1.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(endShape)
                        .clickable(role = Role.Button, onClick = copyAction)
                        .semantics { contentDescription = copyLinkToHost },
                    contentAlignment = Alignment.Center,
                ) {
                    CodeCopyIcon(MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    } else {
        val info = remember(code.entity) { classifyCodePayload(code.entity) }
        val label = codeDescription(code.entity, info)
        val spokenCopy = codeCopyLabel(code.entity, info)
        val copyAction = { onCopied(context.copyText(code.entity.value, sensitive = info.sensitive)) }
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = 8.dp,
            modifier = modifier
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.large)
                .clickable(role = Role.Button, onClick = copyAction)
                .semantics(mergeDescendants = true) {
                    contentDescription = spokenCopy
                },
        ) {
            Row(
                Modifier
                    .clearAndSetSemantics {}
                    .defaultMinSize(minHeight = 48.dp)
                    .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CodeChipIcon(iconForPayload(info.kind, code.entity.kind), MaterialTheme.colorScheme.onSurface)
                FadingSingleLineText(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(Modifier.padding(start = 4.dp), contentAlignment = Alignment.Center) {
                    CodeCopyIcon(MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** The unweighted host measures first. The path gets what is left, unless only a sliver of it would show. */
@Composable
private fun LinkAddressText(display: LinkDisplay, showPath: Boolean, modifier: Modifier) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(modifier) {
            Text(
                display.host,
                style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Ltr),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.StartEllipsis,
                modifier = Modifier.alignByBaseline(),
            )
            if (showPath && display.path != null) {
                FadingSingleLineText(
                    display.path,
                    MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
                    MaterialTheme.colorScheme.onSurfaceVariant,
                    Modifier.weight(1f, fill = false).alignByBaseline().layout { measurable, constraints ->
                        val path = measurable.measure(constraints)
                        val sliver = constraints.maxWidth < 32.dp.roundToPx() &&
                            measurable.maxIntrinsicWidth(constraints.maxHeight) > constraints.maxWidth
                        if (sliver) layout(0, 0) {} else layout(path.width, path.height) { path.place(0, 0) }
                    },
                )
            }
        }
    }
}

/** Single-line text that fades cleanly over its trailing 16 dp only when it overflows. */
@Composable
private fun FadingSingleLineText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    var overflow by remember(text) { mutableStateOf(false) }
    Text(
        text,
        style = style,
        color = color,
        maxLines = 1,
        softWrap = false,
        onTextLayout = { overflow = it.didOverflowWidth },
        modifier = modifier
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                if (overflow) {
                    val fade = minOf(16.dp.toPx(), size.width)
                    val rtl = layoutDirection == LayoutDirection.Rtl
                    val start = if (rtl) 0f else size.width - fade
                    drawRect(
                        Brush.horizontalGradient(
                            if (rtl) listOf(Color.Transparent, Color.Black) else listOf(Color.Black, Color.Transparent),
                            startX = start,
                            endX = start + fade,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
            },
    )
}

@Composable
internal fun WrappedLinkAddress(display: LinkDisplay, modifier: Modifier = Modifier) {
    val hostColor = MaterialTheme.colorScheme.onSurface
    val pathColor = MaterialTheme.colorScheme.onSurfaceVariant
    val hostStyle = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
    val pathStyle = MaterialTheme.typography.bodyMedium
    val text = buildAnnotatedString {
        withStyle(SpanStyle(color = hostColor, fontWeight = hostStyle.fontWeight, fontSize = hostStyle.fontSize)) {
            append(display.host)
        }
        if (display.path != null) {
            withStyle(SpanStyle(color = pathColor, fontSize = pathStyle.fontSize)) {
                append(display.path)
            }
        }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
        modifier = modifier,
    )
}

@Composable
internal fun RowNumberBadge(number: Int) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.size(26.dp).clearAndSetSemantics {},
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = number.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

internal enum class CodeIconKind { LINK, WIFI, KEY, PAYMENT, BARCODE, QR }

internal fun iconForPayload(kind: CodePayloadKind, entityKind: EntityKind): CodeIconKind = when (kind) {
    CodePayloadKind.WIFI -> CodeIconKind.WIFI
    CodePayloadKind.LOGIN, CodePayloadKind.PRIVATE_KEY, CodePayloadKind.TOKEN -> CodeIconKind.KEY
    CodePayloadKind.PAYMENT -> CodeIconKind.PAYMENT
    CodePayloadKind.BARCODE_DIGITS -> CodeIconKind.BARCODE
    CodePayloadKind.TEXT -> if (entityKind == EntityKind.BARCODE) CodeIconKind.BARCODE else CodeIconKind.QR
}

@Composable
internal fun CodeChipIcon(kind: CodeIconKind, color: Color, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 24f, this.size.height / 24f, pivot = Offset.Zero) {
            val stroke = Stroke(2.1f, cap = StrokeCap.Round)
            when (kind) {
                CodeIconKind.LINK -> drawPath(Path().apply {
                    moveTo(10f, 7f); lineTo(7f, 7f)
                    arcTo(Rect(2f, 7f, 12f, 17f), 270f, -180f, false)
                    lineTo(10f, 17f)
                    moveTo(14f, 7f); lineTo(17f, 7f)
                    arcTo(Rect(12f, 7f, 22f, 17f), 270f, 180f, false)
                    lineTo(14f, 17f)
                    moveTo(8f, 12f); lineTo(16f, 12f)
                }, color, style = stroke)
                CodeIconKind.WIFI -> {
                    drawArc(color, 225f, 90f, false, Offset(2f, 5f), Size(20f, 20f), style = stroke)
                    drawArc(color, 225f, 90f, false, Offset(5.5f, 8.5f), Size(13f, 13f), style = stroke)
                    drawArc(color, 225f, 90f, false, Offset(9f, 12f), Size(6f, 6f), style = stroke)
                    drawCircle(color, 1.7f, Offset(12f, 18.5f))
                }
                CodeIconKind.KEY -> {
                    drawCircle(color, 4.2f, Offset(7.5f, 12f), style = stroke)
                    drawLine(color, Offset(11.7f, 12f), Offset(21.5f, 12f), 2.1f, cap = StrokeCap.Round)
                    drawLine(color, Offset(17.5f, 12f), Offset(17.5f, 16f), 2.1f, cap = StrokeCap.Round)
                    drawLine(color, Offset(21f, 12f), Offset(21f, 15.5f), 2.1f, cap = StrokeCap.Round)
                }
                CodeIconKind.PAYMENT -> {
                    drawRoundRect(color, Offset(2.5f, 5f), Size(19f, 14f), CornerRadius(2.5f), style = stroke)
                    drawLine(color, Offset(2.5f, 10f), Offset(21.5f, 10f), 2.2f)
                }
                CodeIconKind.BARCODE -> {
                    for (x in listOf(4f, 7f, 11f, 13f, 17f, 20f)) drawLine(color, Offset(x, 5f), Offset(x, 19f), 1.8f)
                }
                CodeIconKind.QR -> {
                    for ((x, y) in listOf(3f to 3f, 14f to 3f, 3f to 14f)) {
                        drawRect(color, Offset(x, y), Size(7f, 7f), style = Stroke(2.1f))
                    }
                    drawRect(color, Offset(15f, 15f), Size(3f, 3f))
                    drawRect(color, Offset(19f, 19f), Size(2f, 2f))
                }
            }
        }
    }
}

@Composable
internal fun CodeCopyIcon(color: Color, size: Dp = 24.dp) {
    Canvas(Modifier.size(size)) {
        val stroke = 2.dp.toPx()
        drawRect(
            color,
            Offset(this.size.width * 0.32f, this.size.height * 0.25f),
            Size(this.size.width * 0.55f, this.size.height * 0.65f),
            style = Stroke(stroke),
        )
        drawLine(color, Offset(this.size.width * 0.12f, this.size.height * 0.7f), Offset(this.size.width * 0.12f, this.size.height * 0.08f), stroke)
        drawLine(color, Offset(this.size.width * 0.12f, this.size.height * 0.08f), Offset(this.size.width * 0.65f, this.size.height * 0.08f), stroke)
    }
}
