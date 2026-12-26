package com.snipsearch.ui.overlay

import android.content.Intent
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import com.snipsearch.search.languageName
import com.snipsearch.search.offeredLanguage
import com.snipsearch.translation.ondevice.OnDeviceTranslation
import com.snipsearch.translation.packs.PackState
import com.snipsearch.ui.settings.TranslationLanguagesActivity
import com.snipsearch.ui.settings.packLanguages
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.snipsearch.R
import com.snipsearch.ui.theme.appear
import com.snipsearch.ui.theme.easeSize
import com.snipsearch.ui.theme.SLIDE_MILLIS
import com.snipsearch.search.GoogleTranslate
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Translates with [provider] on a tap. Holding it offers [services], each translating this screen
 * when picked. Nothing is sent before a tap or a pick.
 */
@Composable
internal fun TranslateButton(provider: Int, services: List<TranslateService>, onClick: () -> Unit, modifier: Modifier) {
    val label = stringResource(R.string.translate_screen)
    Surface(
        modifier, shape = CircleShape, shadowElevation = 2.dp,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        contentColor = MaterialTheme.colorScheme.primary,
    ) {
        HoldButton(
            onClick = onClick,
            choices = services.map { service ->
                val name = stringResource(service.name)
                HoldChoice(
                    name, stringResource(R.string.translate_screen_with, name),
                    { ServiceIcon(service.icon, service.brandIcon, 6.dp) },
                    service.pick,
                )
            },
        ) {
            Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_translate), label)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(provider), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** A service's own mark keeps its colors on a white disc; the others take the text color. */
@Composable
private fun ServiceIcon(@DrawableRes icon: Int, brand: Boolean, rim: Dp) {
    if (brand) {
        Box(Modifier.background(Color.White, CircleShape).padding(rim)) { Image(painterResource(icon), null, Modifier.size(24.dp)) }
    } else {
        Icon(painterResource(icon), null, Modifier.size(24.dp))
    }
}

/** One service the held Translate button offers. */
internal class TranslateService(
    @param:StringRes val name: Int,
    @param:DrawableRes val icon: Int,
    val brandIcon: Boolean = false,
    val pick: () -> Unit,
)

@Composable
internal fun TranslationControls(state: ScreenTranslation) {
    val challenge = state.verification
    if (challenge != null) {
        VerificationPanel(challenge, state::submit, state::close)
        return
    }
    val scroll = rememberScrollState()
    // Dragging the bar, or a tap away from the translated text, uncovers what is beneath it. A drag
    // follows the finger; the other moves slide.
    var dragging by remember { mutableStateOf(false) }
    val settled = animateFloatAsState(
        state.controlsPosition, if (dragging) snap() else tween(SLIDE_MILLIS), label = "translationBar",
    )
    var travel by remember { mutableFloatStateOf(0f) }
    Surface(
        Modifier.safeDrawingPadding().padding(16.dp)
            .layout { measurable, constraints ->
                val bar = measurable.measure(constraints.copy(
                    minWidth = 0, minHeight = 0, maxHeight = (constraints.maxHeight - 52.dp.roundToPx()).coerceAtLeast(0),
                ))
                // At the top the bar also clears the 48 dp Close button and a 4 dp gap.
                val room = (constraints.maxHeight - bar.height - 52.dp.roundToPx()).coerceAtLeast(0)
                travel = room.toFloat()
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val position = if (dragging) state.controlsPosition else settled.value
                    bar.place(
                        (constraints.maxWidth - bar.width) / 2,
                        constraints.maxHeight - bar.height - ((1f - position) * room).roundToInt(),
                    )
                }
            }
            .widthIn(max = 460.dp).fillMaxWidth()
            // The whole bar drags, except by text that scrolls. Its buttons still take taps.
            .pointerInput(state) {
                detectVerticalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, distance ->
                    change.consume()
                    if (travel > 0f) state.dragControls(distance / travel)
                }
            }
            .appear(),
        shape = RoundedCornerShape(32.dp), shadowElevation = 8.dp,
    ) {
        Column(
            Modifier.padding(start = 8.dp, top = 2.dp, end = 8.dp, bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DragHandle(state::moveControls)
            // Large text scrolls here, above the languages, which stay on one row in reach.
            Column(
                Modifier.weight(1f, fill = false).easeSize().verticalScroll(scroll, enabled = scroll.maxValue > 0),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (state.providers.size > 1) ProviderChoice(state)
                if (!state.loading) TranslationStatus(state)
                if (state.success == null && !state.loading && !state.blocks.isNullOrEmpty()) {
                    val failed = state.message == R.string.privacy_clear_failed
                    Button(if (failed) state::retryClear else state::submit, enabled = !state.clearing) {
                        Text(stringResource(when {
                            failed -> R.string.privacy_clear_session
                            state.message == null || state.needsConsent -> R.string.translate_submit
                            else -> R.string.translate_retry
                        }))
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            if (!state.blocks.isNullOrEmpty() && !state.clearing) LanguagePair(state)
            else TextButton(onClick = state::close) { Text(stringResource(R.string.translate_exit)) }
        }
    }
}

/** From, to and back, always on one row. Text that doesn't fit shrinks a little, then fades. */
@Composable
private fun LanguagePair(state: ScreenTranslation) {
    val context = LocalContext.current
    val locales = LocalConfiguration.current.locales
    val system = remember(locales) { (0 until locales.size()).mapNotNull { offeredLanguage(locales[it]) } }
    // English needs no download. A download that finishes translates again, which changes the result.
    val installed = remember(context, state.result) {
        val downloads = OnDeviceTranslation.downloads(context)
        listOf("en") + packLanguages().filter { downloads.state(it.code) == PackState.Installed }.map { it.tag }
    }
    val auto = state.source == "auto"
    // Keep the detected languages while the next translation loads.
    val detected = state.onScreen.entries.sortedByDescending { it.value }.map { it.key }.takeIf { auto }.orEmpty()
    val source = languageNameParts(
        if (auto && detected.isEmpty()) stringResource(R.string.translate_detect) else languageName(detected.firstOrNull() ?: state.source),
    )
    val target = languageNameParts(languageName(state.target))
    val twoLines = source.second != null || target.second != null
    @Composable
    fun RowScope.choice(from: Boolean, name: Pair<String, String?>, description: String) {
        val options = if (from) state.provider.sources else state.provider.targets
        LanguageButton(
            from, if (from) state.source else state.target, options,
            remember(from, state.source, state.target, options, state.onScreen, system, installed) {
                languageMenu(from, state.source, state.target, options, state.onScreen, state.picked(from), system, installed)
            },
            if (from) state.onScreen else emptyMap(), description, Modifier.weight(1f).fillMaxHeight(),
            select = { if (from) state.languages(it, state.target) else state.languages(state.source, it) },
        ) {
            LanguageLabel(name.first, name.second, if (from) detected.size - 1 else 0, from && detected.isNotEmpty(), twoLines)
        }
    }
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        choice(true, source, when {
            detected.isNotEmpty() -> stringResource(R.string.translate_source_detected, languageList(detected))
            auto -> stringResource(R.string.translate_detect_language)
            else -> stringResource(R.string.translate_source, languageName(state.source))
        })
        Icon(
            painterResource(R.drawable.ic_arrow_back), null, Modifier.size(20.dp).rotate(180f),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        choice(false, target, stringResource(R.string.translate_target, languageName(state.target)))
        OriginalButton(state)
    }
}

@Composable
private fun OriginalButton(state: ScreenTranslation) {
    FilledIconButton(onClick = state::close, modifier = Modifier.size(48.dp)) {
        if (state.loading) {
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(30.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp)
                Icon(painterResource(R.drawable.ic_cancel_translation), stringResource(R.string.translate_cancel), Modifier.size(18.dp))
            }
        } else Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.translate_exit))
    }
}

@Composable
private fun TranslationStatus(state: ScreenTranslation) {
    val context = LocalContext.current
    val result = state.success
    val error = state.message
    fun downloads(tag: String? = null) {
        context.startActivity(
            Intent(context, TranslationLanguagesActivity::class.java)
                .putExtra(TranslationLanguagesActivity.EXTRA_LANGUAGE, tag)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }
    val notice = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }
    if (state.needsConsent && !state.blocks.isNullOrEmpty()) {
        val base = stringResource(R.string.translate_disclosure, stringResource(state.name))
        val disclosure = state.provider.caution?.let { "$base ${stringResource(it)}" } ?: base
        Text(disclosure, notice, style = MaterialTheme.typography.bodyMedium)
    }
    if (error != null) {
        val text = if (error == R.string.translate_offline) stringResource(error, stringResource(state.name)) else stringResource(error)
        Text(text, notice, style = MaterialTheme.typography.bodyMedium)
    }
    if ((state.needsConsent && !state.blocks.isNullOrEmpty()) || error == R.string.translate_offline) {
        val local = state.providers.firstOrNull { !it.remote }
        if (local != null) {
            TextButton(onClick = { state.choose(local) }) { Text(stringResource(R.string.translate_use_local)) }
        }
        TextButton(onClick = { downloads() }) { Text(stringResource(R.string.translate_downloads)) }
    }
    if (result == null) return
    val unchanged = result.texts == state.blocks?.map { it.text }
    val message = when {
        result.unidentified -> stringResource(R.string.translate_unknown)
        !unchanged || result.missing.isNotEmpty() -> null
        result.sources.isEmpty() && state.source == "auto" && result.texts.any { it.any(Char::isLetter) } ->
            stringResource(R.string.translate_already, languageName(state.target))
        else -> stringResource(R.string.translate_unchanged)
    }
    if (message != null) Text(message, notice, style = MaterialTheme.typography.bodyMedium)
    if (result.missing.isNotEmpty()) {
        LanguageDownloads(
            result.missing, remember(context) { OnDeviceTranslation.downloads(context) },
            openSettings = ::downloads, onReady = { state.resume(result) },
        )
    }
}

/** Shows that the bar can be dragged. A screen reader moves the bar by activating it. */
@Composable
private fun DragHandle(move: () -> Unit) {
    val name = stringResource(R.string.translate_bar)
    val action = stringResource(R.string.translate_bar_move)
    Box(
        Modifier.size(width = 64.dp, height = 12.dp).semantics {
            contentDescription = name
            role = Role.Button
            onClick(action) { move(); true }
        },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(width = 32.dp, height = 4.dp)
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), CircleShape),
        )
    }
}

/** The other services, when there are any. Picking one translates again, or asks first for an unconfirmed remote one. */
@Composable
private fun ProviderChoice(state: ScreenTranslation) {
    var expanded by remember { mutableStateOf(false) }
    val name = stringResource(state.name)
    val description = stringResource(R.string.translate_provider, name)
    Box {
        TextButton(
            onClick = { expanded = true }, enabled = !state.clearing, contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
        ) {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.padding(start = 4.dp).size(18.dp))
        }
        DropdownMenu(expanded, { expanded = false }) {
            for (provider in state.providers.filter { it !== state.provider }) {
                DropdownMenuItem(
                    text = { Text(stringResource(provider.name)) },
                    onClick = { expanded = false; state.choose(provider) },
                    leadingIcon = { ServiceIcon(provider.icon, provider.brandIcon, 2.dp) },
                )
            }
        }
    }
}

/** A pill on one line. On two, corners any rounder would cut into the text. */
private val LanguageShape = RoundedCornerShape(24.dp)

/** Tap for every language, or hold for the likely ones. */
@Composable
private fun LanguageButton(
    from: Boolean, current: String, options: List<String>, menu: LanguageMenu, counts: Map<String, Int>,
    description: String, modifier: Modifier, select: (String) -> Unit, label: @Composable () -> Unit,
) {
    var searching by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalContentColor provides colors.onSecondaryContainer) {
        HoldButton(
            onClick = { searching = true },
            choices = menu.held.map { tag ->
                val name = if (tag == "auto") stringResource(R.string.translate_detect_language) else languageName(tag)
                val action = if (tag == "auto") name
                else stringResource(if (from) R.string.translate_from_language else R.string.translate_to_language, name)
                HoldChoice(name, action, null) { select(tag) }
            },
            modifier = modifier.background(colors.secondaryContainer, LanguageShape),
            label = description, shape = LanguageShape, inBar = true, content = label,
        )
    }
    if (searching) {
        LanguagePicker(from, current, options, menu, counts, dismiss = { searching = false }) {
            searching = false
            select(it)
        }
    }
}

/**
 * A language with its qualifier under it, as in "Chinese" over "Simplified". [more] counts further
 * detected languages. "Detected" shows only where it costs no height: beside a qualifier, or on a
 * second line when there is one anyway ([twoLines]) or the text is small enough.
 */
@Composable
private fun LanguageLabel(name: String, qualifier: String?, more: Int, detected: Boolean, twoLines: Boolean) {
    val style = MaterialTheme.typography.labelLarge
    val small = MaterialTheme.typography.labelSmall
    val room = twoLines || with(LocalDensity.current) { style.lineHeight.toDp() + small.lineHeight.toDp() } <= 48.dp
    Column(
        Modifier.padding(horizontal = 8.dp, vertical = if (twoLines) 4.dp else 0.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val note = stringResource(R.string.translate_detected)
        if (more > 0) {
            NameAndCount(name, stringResource(R.string.translate_more, more), style, stack = qualifier == null) {
                if (qualifier == null && room) TextIfItFits(note, small) {}
            }
        } else FittedText(name, style)
        when {
            qualifier != null && detected -> TextIfItFits("$qualifier · $note", small) { FittedText(qualifier, small) }
            qualifier != null -> FittedText(qualifier, small)
            detected && more == 0 && room -> TextIfItFits(note, small) {}
        }
    }
}

/** [count] after [name], with [note] below, or under it in place of the note if it may [stack] and would cut the name short. */
@Composable
private fun NameAndCount(name: String, count: String, style: TextStyle, stack: Boolean, note: @Composable () -> Unit) = Layout(
    { FittedText(name, style); Text(count, style = style, maxLines = 1, softWrap = false); Box { note() } },
) { (nameLine, countLine, noteLine), constraints ->
    val loose = constraints.copy(minWidth = 0, minHeight = 0)
    val gap = 4.dp.roundToPx()
    val second = countLine.measure(loose)
    // Not second.width: asked only for a height, as by the row, Compose measures without real widths.
    val room = (loose.maxWidth - gap - countLine.maxIntrinsicWidth(Constraints.Infinity)).coerceAtLeast(0)
    if (stack && nameLine.maxIntrinsicWidth(Constraints.Infinity) * SMALLEST_LABEL > room) {
        val first = nameLine.measure(loose)
        val width = maxOf(first.width, second.width)
        layout(width, first.height + second.height) {
            first.placeRelative((width - first.width) / 2, 0)
            second.placeRelative((width - second.width) / 2, first.height)
        }
    } else {
        val first = nameLine.measure(loose.copy(maxWidth = room))
        val below = noteLine.measure(loose)
        val top = first.width + gap + second.width
        val width = maxOf(top, below.width)
        layout(width, maxOf(first.height, second.height) + below.height) {
            first.placeRelative((width - top) / 2, 0)
            second.placeRelative((width - top) / 2 + first.width + gap, 0)
            below.placeRelative((width - below.width) / 2, maxOf(first.height, second.height))
        }
    }
}

/** [text] where there is width for all of it, otherwise [instead]. */
@Composable
private fun TextIfItFits(text: String, style: TextStyle, instead: @Composable () -> Unit) = Layout(
    { Text(text, style = style, maxLines = 1, softWrap = false); instead() },
) { options, constraints ->
    val shown = if (options[0].maxIntrinsicWidth(Constraints.Infinity) <= constraints.maxWidth) options[0] else options.getOrNull(1)
    val placeable = shown?.measure(constraints.copy(minWidth = 0, minHeight = 0))
    layout(placeable?.width ?: 0, placeable?.height ?: 0) { placeable?.place(0, 0) }
}

/** One line that shrinks slightly to fit, then fades out at its end. */
@Composable
private fun FittedText(text: String, style: TextStyle) {
    var cut by remember { mutableStateOf(false) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Text(
        text,
        Modifier.graphicsLayer {
            clip = cut
            compositingStrategy = if (cut) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        }.drawWithContent {
            drawContent()
            if (cut) {
                val end = if (rtl) 0f else size.width
                val fade = 16.dp.toPx()
                drawRect(
                    Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), if (rtl) fade else end - fade, end),
                    blendMode = BlendMode.DstIn,
                )
            }
        }.layout { measurable, constraints ->
            val line = measurable.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
            val scale = (constraints.maxWidth / line.width.coerceAtLeast(1).toFloat()).coerceIn(SMALLEST_LABEL, 1f)
            val width = ceil(line.width * scale).toInt().coerceAtMost(constraints.maxWidth)
            cut = line.width * scale > constraints.maxWidth + 1f
            layout(width, line.height) {
                line.placeWithLayer(if (rtl) width - line.width else 0, 0) {
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.5f)
                }
            }
        },
        style = style, maxLines = 1, softWrap = false,
    )
}

/** How small a long language name gets before it fades instead. */
private const val SMALLEST_LABEL = 0.7f

@Composable
private fun VerificationPanel(google: GoogleTranslate, retry: () -> Unit, close: () -> Unit) {
    val web = google.challenge ?: return
    Surface(Modifier.fillMaxSize().appear(slideFromBottom = true)) {
        Column(Modifier.safeDrawingPadding().imePadding()) {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(close) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.translate_exit)) }
                Text(stringResource(R.string.translate_verify), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                IconButton({ google.clearSession() }) {
                    Icon(painterResource(R.drawable.ic_clear_session), stringResource(R.string.privacy_clear_session))
                }
                TextButton(retry) { Text(stringResource(R.string.translate_retry)) }
            }
            key(web) {
                AndroidView(
                    factory = { web },
                    modifier = Modifier.fillMaxSize().pointerInput(google) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.any { it.pressed && !it.previousPressed }) google.noteInteraction()
                            }
                        }
                    },
                )
            }
        }
    }
}
