package com.snipsearch.ui.settings

import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.ui.theme.appear
import com.snipsearch.storage.SetupStore
import com.snipsearch.ui.theme.SnipColors
import kotlinx.coroutines.delay

/** One page of the setup slideshow, in the order the user needs them. */
internal enum class SetupSlide(@StringRes val title: Int) {
    Role(R.string.setup_role_title),
    ScreenData(R.string.setup_screen_title),
    Tile(R.string.setup_tile_title),
    Open(R.string.setup_open_title),
}

/**
 * Where each highlight sits in its reference photo, as fractions of the photo. The photos are
 * GrapheneOS Settings and System UI screens from a Pixel 7 Pro on Android 17, light and dark.
 */
private val RoleRow = Rect(0.039f, 0.166f, 0.961f, 0.385f)
internal val ScreenDataSwitch = Rect(0.039f, 0.694f, 0.961f, 0.966f)
private val AddTileButton = Rect(0.730f, 0.827f, 0.937f, 0.932f)

/**
 * [active] is true while this slide is the one the pager rests on. The pager composes the next
 * slide before it scrolls into view, so its animations wait for [active] rather than playing
 * off screen.
 */
@Composable
internal fun SetupSlideContent(
    slide: SetupSlide,
    index: Int,
    count: Int,
    roleHeld: Boolean,
    guide: OpenGuide,
    onOpenAssistantSettings: () -> Unit,
    onPractice: () -> Unit,
    active: Boolean = true,
) = Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
    Column(
        Modifier.widthIn(max = ReadingWidth).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.setup_step_counter, index + 1, count),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge,
        )
        Text(stringResource(slide.title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        when (slide) {
            SetupSlide.Role -> RoleSlide(roleHeld, onOpenAssistantSettings, active)
            SetupSlide.ScreenData -> ScreenDataSlide(onOpenAssistantSettings, active)
            SetupSlide.Tile -> TileSlide(active)
            SetupSlide.Open -> OpenSlide(guide, active, onPractice.takeIf { roleHeld })
        }
    }
}

@Composable
private fun ColumnScope.RoleSlide(roleHeld: Boolean, onOpenAssistantSettings: () -> Unit, active: Boolean) {
    ReferencePhoto(R.drawable.setup_assistant_page, RoleRow, R.string.setup_role_photo, Modifier.align(Alignment.CenterHorizontally), active = active)
    SettingsExplanation(stringResource(R.string.setup_role_body))
    Row(
        Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (roleHeld) {
            Icon(
                painterResource(R.drawable.ic_check),
                contentDescription = null,
                modifier = Modifier.padding(end = 8.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        Text(
            stringResource(if (roleHeld) R.string.settings_assistant_active else R.string.settings_assistant_inactive),
            style = MaterialTheme.typography.titleSmall,
        )
    }
    OpensElsewhereButton(R.string.settings_assistant_button, onClick = onOpenAssistantSettings)
}

@Composable
private fun ColumnScope.ScreenDataSlide(onOpenAssistantSettings: () -> Unit, active: Boolean) {
    ReferencePhoto(R.drawable.setup_assistant_page, ScreenDataSwitch, R.string.setup_screen_photo, Modifier.align(Alignment.CenterHorizontally), active = active)
    SettingsExplanation(stringResource(R.string.setup_screen_body), stringResource(R.string.setup_screen_privacy))
    LearnMore(listOf(stringResource(R.string.setup_screen_other)), label = R.string.setup_screen_missing)
    Text(stringResource(R.string.setup_screen_note), style = MaterialTheme.typography.bodyMedium)
    OpensElsewhereButton(R.string.setup_screen_button, onClick = onOpenAssistantSettings)
}

@Composable
private fun ColumnScope.TileSlide(active: Boolean) {
    val context = LocalContext.current
    // Already seen in Quick Settings: nothing to add.
    var tile by rememberSaveable {
        mutableStateOf(if (SetupStore(context).tileAdded) TileStatus.AlreadyAdded else TileStatus.Idle)
    }
    ReferencePhoto(
        R.drawable.setup_tile_dialog,
        AddTileButton,
        R.string.setup_tile_photo,
        Modifier.align(Alignment.CenterHorizontally),
        framed = false,
        active = active,
    )
    SettingsExplanation(stringResource(R.string.setup_tile_body))
    if (tile.canRequest) Text(stringResource(R.string.setup_tile_steps))
    tile.message?.let {
        Text(
            stringResource(it),
            Modifier.appear().semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleSmall,
        )
    }
    if (tile.canRequest) {
        OutlinedButton(
            onClick = { requestQuickSettingsTile(context) { tile = it } },
            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
        ) { Text(stringResource(R.string.setup_tile_button)) }
    }
}

@Composable
private fun ColumnScope.OpenSlide(guide: OpenGuide, active: Boolean, onPractice: (() -> Unit)?) {
    OpenGestureIllustration(guide.trigger, active, Modifier.align(Alignment.CenterHorizontally))
    if (guide.trigger != SetupTrigger.Tile) Bullet(guide.trigger.instruction)
    Bullet(R.string.setup_open_tile)
    guide.hint?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
    if (onPractice != null) {
        OutlinedButton(onPractice, Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)) {
            Text(stringResource(R.string.practice_offer))
        }
    }
}

/**
 * A screenshot of the screen the user will see, with the control to use outlined. The outline
 * closes in on the control each time the photo becomes [active], then stays.
 */
@Composable
internal fun ReferencePhoto(
    @DrawableRes image: Int,
    highlight: Rect,
    @StringRes description: Int,
    modifier: Modifier = Modifier,
    framed: Boolean = true,
    active: Boolean = true,
) {
    val painter = painterResource(image)
    val ratio = painter.intrinsicSize.run { if (height > 0f) width / height else 1f }
    val outline = MaterialTheme.colorScheme.primary
    val reducedMotion = rememberReducedMotion()
    val reveal = remember { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(active, reducedMotion) {
        if (reducedMotion) return@LaunchedEffect
        // Hidden until the slide is on screen, so it never finishes out of sight.
        reveal.snapTo(0f)
        if (active) reveal.animateTo(1f, tween(HIGHLIGHT_MILLIS, delayMillis = HIGHLIGHT_DELAY_MILLIS, easing = FastOutSlowInEasing))
    }
    val shape = RoundedCornerShape(16.dp)
    Box(modifier.widthIn(max = 480.dp).fillMaxWidth().aspectRatio(ratio)) {
        Image(
            painter,
            contentDescription = stringResource(description),
            modifier = Modifier.fillMaxSize().then(
                if (framed) Modifier.clip(shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape) else Modifier,
            ),
            contentScale = ContentScale.Fit,
        )
        Canvas(Modifier.fillMaxSize()) {
            val progress = reveal.value
            if (progress <= 0f) return@Canvas
            val grow = (6.dp.toPx() + (1f - progress) * 18.dp.toPx())
            val target = Rect(
                highlight.left * size.width - grow,
                highlight.top * size.height - grow,
                highlight.right * size.width + grow,
                highlight.bottom * size.height + grow,
            )
            drawRoundRect(
                outline.copy(alpha = progress),
                topLeft = target.topLeft,
                size = target.size,
                cornerRadius = CornerRadius(14.dp.toPx()),
                style = Stroke(3.dp.toPx()),
            )
        }
    }
}

/** The demonstrated action ends with the same edge glow for every way of opening SnipSearch. */
@Composable
private fun OpenGestureIllustration(trigger: SetupTrigger, active: Boolean, modifier: Modifier = Modifier) {
    val description = stringResource(trigger.illustration)
    val tileIcon = if (trigger == SetupTrigger.Tile) painterResource(R.drawable.ic_qs_snipsearch) else null
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val reducedMotion = rememberReducedMotion()
    val progress = remember(trigger, reducedMotion) { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(active, reducedMotion, trigger) {
        if (reducedMotion) return@LaunchedEffect
        if (!active) {
            progress.snapTo(0f)
            return@LaunchedEffect
        }
        repeat(GESTURE_PLAYS) { play ->
            progress.snapTo(0f)
            progress.animateTo(1f, tween(GESTURE_MILLIS, easing = LinearEasing))
            if (play < GESTURE_PLAYS - 1) delay(GESTURE_PAUSE_MILLIS)
        }
    }
    val frame = MaterialTheme.colorScheme.onSurfaceVariant
    val content = MaterialTheme.colorScheme.surfaceVariant
    val touch = MaterialTheme.colorScheme.primary
    val glow = SnipColors.SnipBlueGlow
    Canvas(
        modifier.width(168.dp).aspectRatio(9f / 17f).clearAndSetSemantics { contentDescription = description },
    ) {
        val corner = CornerRadius(22.dp.toPx())
        val inset = 10.dp.toPx()
        // Reserve the top of the screen for the Quick Settings grid.
        val firstBar = if (tileIcon == null) 0 else 4
        val barHeight = 10.dp.toPx()
        for (i in firstBar until 6) {
            val top = inset + 28.dp.toPx() + i * 22.dp.toPx()
            val width = (size.width - 2 * inset - 16.dp.toPx()) * (if (i % 3 == 2) 0.55f else 0.9f)
            drawRoundRect(content, Offset(inset + 8.dp.toPx(), top), Size(width, barHeight), CornerRadius(barHeight / 2))
        }
        val p = progress.value
        // 0–45%: the action; 40–60%: the glow comes in; the rest holds the opened state.
        val action = (p / 0.45f).coerceIn(0f, 1f)
        val opened = ((p - 0.4f) / 0.2f).coerceIn(0f, 1f)
        val touchAlpha = if (reducedMotion) 1f else 1f - ((p - 0.45f) / 0.15f).coerceIn(0f, 1f)
        for (layer in 0 until 4) {
            val spread = layer * 3.dp.toPx()
            drawRoundRect(
                glow.copy(alpha = opened * (0.55f - layer * 0.12f)),
                topLeft = Offset(spread, spread),
                size = Size(size.width - 2 * spread, size.height - 2 * spread),
                cornerRadius = CornerRadius((corner.x - spread).coerceAtLeast(0f)),
                style = Stroke(4.dp.toPx()),
            )
        }
        drawRoundRect(frame, cornerRadius = corner, style = Stroke(3.dp.toPx()))
        when (trigger) {
            SetupTrigger.Corner -> {
                val start = Offset(inset + 4.dp.toPx(), size.height - inset - 4.dp.toPx())
                val end = Offset(size.width * 0.45f, size.height * 0.66f)
                val swipe = FastOutSlowInEasing.transform(action)
                val point = start + (end - start) * swipe
                if (touchAlpha > 0f && swipe > 0f) {
                    val trail = lerp(touch, glow, 0.3f).copy(alpha = 0.4f * touchAlpha)
                    drawLine(trail, start, point, 10.dp.toPx(), StrokeCap.Round)
                    drawCircle(touch.copy(alpha = 0.85f * touchAlpha), 12.dp.toPx(), point)
                }
            }
            SetupTrigger.Power -> {
                val button = Offset(size.width + 2.dp.toPx(), size.height * 0.3f)
                val half = Offset(0f, 18.dp.toPx())
                drawLine(touch, button - half, button + half, 7.dp.toPx(), StrokeCap.Round)
                drawPress(button, touch, action, touchAlpha)
            }
            SetupTrigger.Home -> {
                val home = Offset(center.x, size.height - 25.dp.toPx())
                drawNavigationButtons(home, frame)
                drawPress(home, touch, action, touchAlpha)
            }
            SetupTrigger.Tile -> {
                val tile = drawQuickSettings(requireNotNull(tileIcon), content, touch, onPrimary)
                drawPress(tile, touch, ((action - 0.6f) / 0.4f).coerceAtLeast(0f), touchAlpha)
            }
        }
    }
}

private fun DrawScope.drawPress(point: Offset, color: Color, progress: Float, alpha: Float) {
    val opacity = (progress * 6f).coerceAtMost(1f) * alpha
    val radius = (12 + 13 * progress).dp.toPx()
    drawCircle(color.copy(alpha = 0.22f * opacity), radius, point)
    drawCircle(color.copy(alpha = 0.85f * opacity), radius, point, style = Stroke(2.dp.toPx()))
}

private fun DrawScope.drawNavigationButtons(home: Offset, color: Color) {
    val r = 7.dp.toPx()
    val gap = size.width * 0.26f
    val back = Path().apply {
        moveTo(home.x - gap - r, home.y)
        lineTo(home.x - gap + r, home.y - r)
        lineTo(home.x - gap + r, home.y + r)
        close()
    }
    drawPath(back, color)
    drawCircle(color, r, home, style = Stroke(2.dp.toPx()))
    drawRoundRect(color, home + Offset(gap - r, -r), Size(2 * r, 2 * r), CornerRadius(2.dp.toPx()))
}

private fun DrawScope.drawQuickSettings(icon: Painter, content: Color, tile: Color, tint: Color): Offset {
    val width = size.width * 0.38f
    val height = 36.dp.toPx()
    val target = Offset(size.width * 0.71f, 86.dp.toPx())
    for (i in 0..3) {
        val x = size.width * (if (i % 2 == 0) 0.29f else 0.71f)
        val y = if (i < 2) 44.dp.toPx() else target.y
        drawRoundRect(
            if (i == 3) tile else content, Offset(x - width / 2, y - height / 2),
            Size(width, height), CornerRadius(height / 2),
        )
    }
    val side = 22.dp.toPx()
    translate(target.x - side / 2, target.y - side / 2) {
        with(icon) { draw(Size(side, side), colorFilter = ColorFilter.tint(tint)) }
    }
    return target
}

@Composable
private fun Bullet(@StringRes text: Int) {
    Row {
        Text(
            stringResource(R.string.setup_bullet),
            Modifier.alignByBaseline().padding(end = 8.dp).clearAndSetSemantics {},
        )
        Text(stringResource(text), Modifier.weight(1f).alignByBaseline())
    }
}

@Composable
internal fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

private const val HIGHLIGHT_MILLIS = 500
private const val HIGHLIGHT_DELAY_MILLIS = 250
private const val GESTURE_MILLIS = 2600
private const val GESTURE_PAUSE_MILLIS = 700L
private const val GESTURE_PLAYS = 4
