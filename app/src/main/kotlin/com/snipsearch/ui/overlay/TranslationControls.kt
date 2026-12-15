package com.snipsearch.ui.overlay

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.snipsearch.R
import com.snipsearch.search.GoogleTranslate
import com.snipsearch.search.TRANSLATION_LANGUAGES
import java.util.Locale

@Composable
internal fun TranslateButton(provider: Int, onClick: () -> Unit, modifier: Modifier) {
    val label = stringResource(R.string.translate_screen)
    Surface(
        modifier, shape = CircleShape, shadowElevation = 2.dp,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
    ) {
        TextButton(onClick, contentPadding = PaddingValues(horizontal = 14.dp), modifier = Modifier.heightIn(min = 48.dp)) {
            Icon(painterResource(R.drawable.ic_translate), label)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(provider))
        }
    }
}

@Composable
internal fun BoxScope.TranslationControls(state: ScreenTranslation) {
    val challenge = state.verification
    if (challenge != null) {
        VerificationPanel(challenge, state::submit, state::close)
        return
    }
    val translated = state.success
    val error = state.message
    val providerName = stringResource(state.name)
    // A tap away from the translated text moves the bar, to read the bottom of the page without a second request.
    val controlsAtTop = state.controlsAtTop
    Surface(
        Modifier.align(if (controlsAtTop && translated != null) Alignment.TopCenter else Alignment.BottomCenter)
            .safeDrawingPadding().padding(horizontal = 16.dp)
            .padding(top = if (controlsAtTop && translated != null) 68.dp else 16.dp, bottom = 16.dp)
            .widthIn(max = 460.dp).fillMaxWidth(),
        shape = RoundedCornerShape(32.dp), shadowElevation = 8.dp,
    ) {
        Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (translated == null && !state.loading) {
                Text(
                    if (error != null) stringResource(error)
                    else if (state.remote) stringResource(R.string.translate_disclosure, providerName)
                    else stringResource(R.string.translate_local),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!state.blocks.isNullOrEmpty()) {
                    LanguageChoice(state.source, translated?.detectedSource?.takeIf { state.source == "auto" }, true) {
                        state.languages(it, state.target)
                    }
                    Text("→", style = MaterialTheme.typography.titleLarge)
                    LanguageChoice(state.target, null, false) {
                        state.languages(state.source, it)
                    }
                }
                if (translated != null || state.loading || state.blocks.isNullOrEmpty()) {
                    val exit = stringResource(R.string.translate_exit)
                    FilledIconButton(onClick = state::close, modifier = Modifier.size(48.dp)) {
                        if (state.loading) {
                            val loading = stringResource(R.string.translate_busy)
                            CircularProgressIndicator(
                                Modifier.size(24.dp).semantics { contentDescription = "$loading $exit" },
                                color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp,
                            )
                        } else Icon(painterResource(R.drawable.ic_translate), exit)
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

@Composable
private fun RowScope.LanguageChoice(
    code: String, detected: String?, from: Boolean, select: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val auto = stringResource(R.string.translate_detect)
    fun name(tag: String) = if (tag == "auto") auto else Locale.forLanguageTag(tag).displayName
    val label = name(detected ?: code)
    val description = stringResource(if (from) R.string.translate_source else R.string.translate_target, label)
    Box(Modifier.weight(1f)) {
        FilledTonalButton(
            onClick = { expanded = true }, contentPadding = PaddingValues(horizontal = 8.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = description },
        ) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.heightIn(max = 380.dp)) {
            val options = if (from) listOf("auto") + TRANSLATION_LANGUAGES else TRANSLATION_LANGUAGES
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
    Surface(Modifier.fillMaxSize()) {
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
