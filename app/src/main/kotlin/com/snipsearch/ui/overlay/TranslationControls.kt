package com.snipsearch.ui.overlay

import androidx.annotation.DrawableRes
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
import java.util.Locale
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
                    { Icon(painterResource(service.icon), null, Modifier.size(28.dp)) }, service.pick,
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
internal class TranslateService(@param:StringRes val name: Int, @param:DrawableRes val icon: Int, val pick: () -> Unit)

@Composable
internal fun TranslationControls(state: ScreenTranslation) {
    val challenge = state.verification
    if (challenge != null) {
        VerificationPanel(challenge, state::submit, state::close)
        return
    }
    val translated = state.success
    val error = state.message
    val providerName = stringResource(state.name)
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
                val bar = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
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
            Modifier.easeSize().padding(start = 8.dp, top = 2.dp, end = 8.dp, bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DragHandle(state::moveControls)
            if (state.providers.size > 1) ProviderChoice(state)
            if (translated == null && !state.loading) {
                Text(
                    if (error != null) stringResource(error)
                    else if (state.remote) stringResource(R.string.translate_disclosure, providerName)
                    else stringResource(R.string.translate_local),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp).appear().semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!state.blocks.isNullOrEmpty()) {
                    // With Detect, name the language found: on a mixed screen, the one most blocks were translated from.
                    val detected = translated?.detectedSource?.takeIf { state.source == "auto" }
                    LanguageChoice(state.source, detected, listOf("auto") + state.provider.sources, true) {
                        state.languages(it, state.target)
                    }
                    Text("→", style = MaterialTheme.typography.titleLarge)
                    LanguageChoice(state.target, null, state.provider.targets, false) {
                        state.languages(state.source, it)
                    }
                }
                if (translated != null || state.loading || state.blocks.isNullOrEmpty()) {
                    val exit = stringResource(R.string.translate_exit)
                    FilledIconButton(onClick = state::close, modifier = Modifier.size(48.dp)) {
                        if (state.loading) {
                            val loading = stringResource(R.string.translate_busy)
                            CircularProgressIndicator(
                                Modifier.size(24.dp).appear().semantics { contentDescription = "$loading $exit" },
                                color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp,
                            )
                        } else Icon(painterResource(R.drawable.ic_translate), exit, Modifier.appear())
                    }
                }
            }
            if (translated == null && !state.loading && !state.blocks.isNullOrEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = state::close) { Text(stringResource(R.string.translate_exit)) }
                    Button(onClick = state::submit) { Text(stringResource(R.string.translate_submit)) }
                }
            }
        }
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
            onClick = { expanded = true }, contentPadding = PaddingValues(horizontal = 12.dp),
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
private fun RowScope.LanguageChoice(
    code: String, detected: String?, options: List<String>, from: Boolean, select: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val auto = stringResource(R.string.translate_detect)
    fun name(tag: String) = if (tag == "auto") auto else Locale.forLanguageTag(tag).displayName
    val label = name(detected ?: code)
    val description = when {
        detected != null -> stringResource(R.string.translate_source_detected, label)
        else -> stringResource(if (from) R.string.translate_source else R.string.translate_target, label)
    }
    Box(Modifier.weight(1f)) {
        FilledTonalButton(
            onClick = { expanded = true }, contentPadding = PaddingValues(horizontal = 8.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = description },
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // Marks a guessed language apart from one the user picked.
                if (detected != null) Text(stringResource(R.string.translate_detected), style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.heightIn(max = 380.dp)) {
            for (tag in options) {
                DropdownMenuItem(
                    text = { Text(name(tag)) },
                    onClick = { expanded = false; select(tag) },
                )
            }
        }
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
