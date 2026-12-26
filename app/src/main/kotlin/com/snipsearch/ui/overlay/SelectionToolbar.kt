package com.snipsearch.ui.overlay

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntSize
import com.snipsearch.R
import com.snipsearch.ui.theme.SLIDE_MILLIS
import com.snipsearch.ui.theme.appear
import com.snipsearch.ui.theme.easeSize
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.PixelRegion
import kotlin.math.roundToInt

/** Prefer below the selection, fall back above, then clamp to the safe viewport. */
internal fun selectionToolbarPosition(anchor: Offset?, canvas: IntSize, toolbar: IntSize, gap: Float,
    inset: Float, topInset: Float, bottomInset: Float, leftInset: Float = 0f, rightInset: Float = 0f): IntOffset {
    val minX = leftInset + inset
    val maxX = (canvas.width - rightInset - toolbar.width - inset).coerceAtLeast(minX)
    if (anchor == null) return IntOffset(minX.roundToInt(), (topInset + inset).roundToInt())
    val minY = topInset + inset
    val maxY = (canvas.height - bottomInset - toolbar.height - inset).coerceAtLeast(minY)
    val rightX = anchor.x + gap
    val leftX = anchor.x - gap - toolbar.width
    val x = if (rightX <= maxX) rightX else leftX
    val y = if (anchor.y + gap + toolbar.height <= canvas.height - bottomInset - inset) anchor.y + gap
        else anchor.y - gap - toolbar.height
    return IntOffset(x.coerceIn(minX, maxX).roundToInt(), y.coerceIn(minY, maxY).roundToInt())
}

/**
 * Android shows a preview of anything copied in the bottom left corner for a few seconds, above the
 * overlay. After a copy the toolbar stays out of that corner, and doesn't come back until the
 * selection changes, so it moves at most once.
 */
internal class ClipboardPreviewSpace {
    /** Whether the preview may be on screen. */
    var showing by mutableStateOf(false)
    var copies by mutableIntStateOf(0)
        private set
    private var copied by mutableStateOf<Any?>(null)

    fun copied(selection: Any?) {
        copied = selection
        showing = true
        copies++
    }

    /** [position] for a bottom inset, or the one that clears the preview when that would be under it. */
    fun place(selection: Any?, toolbar: IntSize, canvas: IntSize, preview: IntSize, bottomInset: Float, position: (Float) -> IntOffset): IntOffset {
        val usual = position(bottomInset)
        val kept = copied != null && copied == selection
        val covered = usual.x < preview.width && usual.y + toolbar.height > canvas.height - preview.height
        return if ((showing || kept) && covered) position(maxOf(bottomInset, preview.height.toFloat())) else usual
    }
}

/** The size of Android's clipboard preview from the bottom left corner, with room for its action buttons. */
internal val clipboardPreviewSize = DpSize(320.dp, 152.dp)

/**
 * Centres an image selection's toolbar under [box], or above it when there is no room below, and
 * keeps it inside the safe viewport. A box that leaves no room above or below gets the toolbar
 * beside it, level with its middle, or over its middle, away from the corner handles.
 */
internal fun imageToolbarPosition(box: Rect, canvas: IntSize, toolbar: IntSize, gap: Float,
    inset: Float, topInset: Float, bottomInset: Float, leftInset: Float = 0f, rightInset: Float = 0f): IntOffset {
    val minY = topInset + inset
    val maxY = (canvas.height - bottomInset - toolbar.height - inset).coerceAtLeast(minY)
    val minX = leftInset + inset
    val maxX = (canvas.width - rightInset - toolbar.width - inset).coerceAtLeast(minX)
    val below = box.bottom + gap
    val above = box.top - gap - toolbar.height
    val centredX = box.center.x - toolbar.width / 2f
    val (x, y) = when {
        below <= maxY -> centredX to below
        above >= minY -> centredX to above
        else -> {
            val middle = box.center.y - toolbar.height / 2f
            when {
                box.right + gap + toolbar.width <= maxX + toolbar.width -> box.right + gap to middle
                box.left - gap - toolbar.width >= minX -> box.left - gap - toolbar.width to middle
                else -> centredX to middle
            }
        }
    }
    return IntOffset(x.coerceIn(minX, maxX).roundToInt(), y.coerceIn(minY, maxY).roundToInt())
}

@Composable
private fun CopyIcon() {
    val color = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val stroke = 2.dp.toPx()
        drawRect(color, Offset(size.width * 0.32f, size.height * 0.25f), Size(size.width * 0.55f, size.height * 0.65f), style = Stroke(stroke))
        drawLine(color, Offset(size.width * 0.12f, size.height * 0.7f), Offset(size.width * 0.12f, size.height * 0.08f), stroke)
        drawLine(color, Offset(size.width * 0.12f, size.height * 0.08f), Offset(size.width * 0.65f, size.height * 0.08f), stroke)
    }
}

/** The other ways to copy selected text, offered while Copy is held. */
internal class CopyChoices(val asParagraph: () -> Unit, val withLineBreaks: () -> Unit)

/** Copies on a tap. With [choices], holding it and dragging up or down copies the text another way. */
@Composable
private fun CopyButton(label: String, onCopy: () -> Unit, choices: CopyChoices?) {
    if (choices == null) {
        DescribedIconButton(label, onCopy) { CopyIcon() }
        return
    }
    val paragraph = stringResource(R.string.overlay_copy_paragraph)
    val lines = stringResource(R.string.overlay_copy_lines)
    HoldButton(
        onClick = onCopy,
        label = label,
        arrangement = HoldArrangement.UP_DOWN,
        choices = listOf(
            HoldChoice(paragraph, paragraph, { Icon(painterResource(R.drawable.ic_copy_paragraph), null) }, choices.asParagraph),
            HoldChoice(lines, lines, { Icon(painterResource(R.drawable.ic_copy_lines), null) }, choices.withLineBreaks),
        ),
    ) { CopyIcon() }
}

/** The tooltip consumes a hold; only a normal tap invokes the action. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DescribedIconButton(label: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics {
                    contentDescription = label
                    role = Role.Button
                },
            content = content,
        )
    }
}

internal val primaryActionsWidth = 105.dp

/** Primary controls are one indivisible item: entity actions can only follow or wrap below. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SelectionActionsBubble(
    entities: List<DetectedEntity>,
    engine: SearchEngine,
    engines: List<SearchEngine>,
    onSearch: (SearchEngine) -> Unit,
    onCopy: () -> Unit,
    onExternalAction: () -> Unit,
    modifier: Modifier = Modifier,
    onCopied: (Boolean) -> Unit = {},
    copyChoices: CopyChoices? = null,
    image: Boolean = false,
    onFlight: (String) -> Unit = {},
) {
    Surface(
        modifier.appear().semantics { isTraversalGroup = true },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 8.dp,
    ) {
        FlowRow(Modifier.easeSize()) {
            Row(Modifier.width(primaryActionsWidth), verticalAlignment = Alignment.CenterVertically) {
                SearchButton(engine, engines - engine, image, onSearch)
                VerticalDivider(
                    Modifier.padding(horizontal = 4.dp).height(24.dp).width(1.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                CopyButton(stringResource(if (image) R.string.overlay_copy_image else R.string.overlay_copy_text), onCopy, copyChoices)
            }
            EntityActions(entities, onExternalAction, onCopied, onFlight)
        }
    }
}

/**
 * The image selection's Search and Copy actions, and any codes found inside it, in the same
 * bubble as a text selection's, below the selected area or above it when there is no room.
 */
@Composable
internal fun ImageSelectionActions(
    region: PixelRegion,
    viewport: CropViewport,
    entities: List<DetectedEntity>,
    engine: SearchEngine,
    engines: List<SearchEngine>,
    onSearch: (SearchEngine) -> Unit,
    onCopy: () -> Unit,
    onExternalAction: () -> Unit,
    onCopied: (Boolean) -> Unit,
    preview: ClipboardPreviewSpace,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    val insets = WindowInsets.safeDrawing
    // Clear of the corner handles' touch targets, the session's top controls and the system bars.
    val gap = with(density) { (CROP_HANDLE_REACH_DP + 4).dp.toPx() }
    val inset = with(density) { 12.dp.toPx() }
    val topInset = insets.getTop(density) + with(density) { 60.dp.toPx() }
    val bottomInset = insets.getBottom(density).toFloat()
    // Physical sides, like the canvas: a landscape navigation bar can sit on either.
    val leftInset = insets.getLeft(density, LayoutDirection.Ltr).toFloat()
    val rightInset = insets.getRight(density, LayoutDirection.Ltr).toFloat()
    val measured = if (size == IntSize.Zero) IntSize(with(density) { primaryActionsWidth.roundToPx() }, 0) else size
    val target = preview.place(region, measured, viewport.canvas, with(density) { clipboardPreviewSize.toSize().roundToIntSize() }, bottomInset) {
        imageToolbarPosition(viewport.toCanvas(region), viewport.canvas, measured, gap, inset, topInset, it, leftInset, rightInset)
    }
    val position by animateIntOffsetAsState(target, toolbarMove(preview), label = "imageToolbar")
    val maxWidth = with(density) { (viewport.canvas.width - leftInset - rightInset - 2 * inset).coerceAtLeast(0f).toDp() }
    SelectionActionsBubble(
        entities = entities,
        engine = engine,
        engines = engines,
        onSearch = onSearch,
        onCopy = onCopy,
        onExternalAction = onExternalAction,
        onCopied = onCopied,
        image = true,
        modifier = modifier
            .absoluteOffset { position }
            .widthIn(max = maxWidth)
            .onSizeChanged { size = it },
    )
}

/** The toolbar slides away from the clipboard preview, and otherwise is simply where it belongs. */
@Composable
internal fun toolbarMove(preview: ClipboardPreviewSpace): AnimationSpec<IntOffset> =
    if (preview.showing) tween(SLIDE_MILLIS) else snap()
