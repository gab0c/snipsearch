package com.snipsearch.ui.overlay

import android.content.Intent
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Dialog
import com.snipsearch.search.languageName
import com.snipsearch.translation.ondevice.OnDeviceTranslation
import com.snipsearch.ui.settings.TranslationLanguagesActivity
import java.text.Collator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.snipsearch.R
import com.snipsearch.ui.theme.appear
import com.snipsearch.ui.theme.easeSize
import com.snipsearch.ui.theme.SLIDE_MILLIS
import com.snipsearch.search.GoogleTranslate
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
                    {
                        if (service.brandIcon) {
                            Box(Modifier.background(Color.White, CircleShape).padding(6.dp)) {
                                Image(painterResource(service.icon), null, Modifier.size(24.dp))
                            }
                        } else {
                            Icon(painterResource(service.icon), null, Modifier.size(28.dp))
                        }
                    },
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

/** One service the held Translate button offers. */
internal class TranslateService(
    @param:StringRes val name: Int,
    @param:DrawableRes val icon: Int,
    val brandIcon: Boolean = false,
    val pick: () -> Unit,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranslationControls(state: ScreenTranslation) {
    val challenge = state.verification
    if (challenge != null) {
        VerificationPanel(challenge, state::submit, state::close)
        return
    }
    val translated = state.success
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
            // The whole bar drags. Its buttons still take taps.
            .pointerInput(state, scroll.maxValue) {
                if (scroll.maxValue > 0) return@pointerInput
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
            Modifier.easeSize().verticalScroll(scroll, enabled = scroll.maxValue > 0).padding(start = 8.dp, top = 2.dp, end = 8.dp, bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DragHandle(state::moveControls)
            if (state.providers.size > 1) ProviderChoice(state)
            if (!state.loading) TranslationStatus(state)
            if (!state.blocks.isNullOrEmpty() && !state.clearing) {
                BoxWithConstraints {
                    val counts = translated?.sources.orEmpty()
                    val source: @Composable (Modifier) -> Unit = { modifier ->
                        LanguageChoice(state.source, state.provider.sources, true, counts, modifier) {
                            state.languages(it, state.target)
                        }
                    }
                    val target: @Composable (Modifier) -> Unit = { modifier ->
                        LanguageChoice(state.target, state.provider.targets, false, emptyMap(), modifier) { state.languages(state.source, it) }
                    }
                    val detected = translated?.detectedSource?.takeIf { state.source == "auto" }
                    val sourceLabel = when {
                        detected != null && counts.size > 1 -> stringResource(R.string.translate_more, languageName(detected), counts.size - 1)
                        detected != null -> languageName(detected)
                        state.source == "auto" -> stringResource(R.string.translate_detect)
                        else -> languageName(state.source)
                    }
                    val longest = maxOf(sourceLabel.length, languageName(state.target).length)
                    val minimum = if (longest > 12) 390.dp else 270.dp
                    val stacked = maxWidth < minimum * LocalDensity.current.fontScale
                    if (stacked) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            source(Modifier.fillMaxWidth())
                            target(Modifier.fillMaxWidth())
                            if (translated != null || state.loading) Box(Modifier.align(Alignment.CenterHorizontally)) { OriginalButton(state) }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            source(Modifier.weight(1f))
                            Text(if (LocalLayoutDirection.current == LayoutDirection.Rtl) "←" else "→", style = MaterialTheme.typography.titleLarge)
                            target(Modifier.weight(1f))
                            if (translated != null || state.loading) OriginalButton(state)
                        }
                    }
                }
            }
            if (translated == null && !state.loading) {
                FlowRow(horizontalArrangement = Arrangement.Center, verticalArrangement = Arrangement.Center) {
                    TextButton(onClick = state::close) { Text(stringResource(R.string.translate_exit)) }
                    if (!state.blocks.isNullOrEmpty()) {
                        if (state.message == R.string.privacy_clear_failed) {
                            Button(onClick = state::retryClear) { Text(stringResource(R.string.privacy_clear_session)) }
                        } else {
                            Button(onClick = state::submit, enabled = !state.clearing) {
                                Text(stringResource(if (state.message == null || state.needsConsent) R.string.translate_submit else R.string.translate_retry))
                            }
                        }
                    }
                }
            }
        }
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
            openSettings = ::downloads, onReady = state::submit,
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

/** Offered only when several providers exist. Picking one translates again, or asks first for an unconfirmed remote one. */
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
            for (provider in state.providers) {
                DropdownMenuItem(
                    text = { Text(stringResource(provider.name)) },
                    onClick = { expanded = false; state.choose(provider) },
                    leadingIcon = if (provider === state.provider) {
                        { Icon(painterResource(R.drawable.ic_check), null) }
                    } else null,
                )
            }
        }
    }
}

@Composable
private fun LanguageChoice(
    code: String, options: List<String>, from: Boolean, counts: Map<String, Int>, modifier: Modifier, select: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val auto = stringResource(R.string.translate_detect)
    val detected = counts.maxByOrNull { it.value }?.key?.takeIf { code == "auto" }
    val name = if (code == "auto" && detected == null) auto else languageName(detected ?: code)
    val label = if (detected != null && counts.size > 1) stringResource(R.string.translate_more, name, counts.size - 1) else name
    val description = when {
        detected != null -> stringResource(R.string.translate_source_detected, label)
        else -> stringResource(if (from) R.string.translate_source else R.string.translate_target, label)
    }
    FilledTonalButton(
        onClick = { expanded = true }, contentPadding = PaddingValues(horizontal = 8.dp),
        modifier = modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label)
            if (detected != null) Text(stringResource(R.string.translate_detected), style = MaterialTheme.typography.labelSmall)
        }
    }
    if (expanded) {
        Dialog(onDismissRequest = { expanded = false }) {
            Surface(shape = MaterialTheme.shapes.extraLarge) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    var query by remember { mutableStateOf("") }
                    val sorted = remember(options, counts) {
                        val byName = compareBy(Collator.getInstance()) { tag: String -> languageName(tag) }
                        options.sortedWith(compareByDescending<String> { counts[it] ?: 0 }.then(byName))
                    }
                    val filtered = sorted.filter { languageName(it).contains(query.trim(), ignoreCase = true) }
                    val selectedIndex = sorted.indexOf(code).coerceAtLeast(0)
                    val list = rememberLazyListState(selectedIndex)
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        label = { Text(stringResource(R.string.translate_find)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (from) LanguageOption(auto, code == "auto", null) { expanded = false; select("auto") }
                    LaunchedEffect(query) {
                        list.scrollToItem(if (query.isBlank()) selectedIndex else 0)
                    }
                    if (filtered.isEmpty()) Text(stringResource(R.string.translate_no_match), Modifier.padding(12.dp))
                    LazyColumn(state = list) {
                        items(filtered, key = { it }) { tag ->
                            LanguageOption(languageName(tag), tag == code, counts[tag]) { expanded = false; select(tag) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguageOption(name: String, current: Boolean, count: Int?, pick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { selected = current }.clickable(onClick = pick).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name)
            if (count != null) Text(pluralStringResource(R.plurals.translate_blocks, count, count), style = MaterialTheme.typography.labelSmall)
        }
        if (current) Icon(painterResource(R.drawable.ic_check), null)
    }
}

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
