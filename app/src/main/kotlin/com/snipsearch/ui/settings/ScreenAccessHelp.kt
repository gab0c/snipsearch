package com.snipsearch.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.ui.theme.appear

/**
 * Shown in the assistant window when Android refuses the screenshot, which usually means "Use
 * screen and app data" is off. It pictures that switch and offers a shortcut to the system page
 * that holds it.
 */
@Composable
internal fun ScreenAccessHelp(onOpenAssistantSettings: () -> Unit, onClose: () -> Unit) {
    HelpCard(R.string.screen_help_title, R.string.screen_help_body, onClose) {
        ReferencePhoto(R.drawable.setup_assistant_page, ScreenDataSwitch, R.string.setup_screen_photo)
        OpensElsewhereButton(R.string.setup_screen_button, likely = true, onClick = onOpenAssistantSettings)
    }
}

/**
 * Shown when the screenshot never came. Nothing says why, so this suggests another attempt first
 * and the settings second.
 */
@Composable
internal fun CaptureTimeoutHelp(onRetry: () -> Unit, onOpenAssistantSettings: () -> Unit, onClose: () -> Unit) {
    HelpCard(R.string.timeout_help_title, R.string.timeout_help_body, onClose) {
        FullWidthButton(R.string.timeout_help_retry, onRetry)
        Text(stringResource(R.string.timeout_help_settings), style = MaterialTheme.typography.bodyMedium)
        OpensElsewhereButton(R.string.setup_screen_button, onClick = onOpenAssistantSettings)
    }
}

/**
 * Shown when the tile was tapped but Android has no SnipSearch session to open: SnipSearch lost the
 * assistant role ([roleHeld] false), or Android has not started its service.
 */
@Composable
internal fun AssistantNotReadyHelp(roleHeld: Boolean, onSetUp: () -> Unit, onClose: () -> Unit) {
    if (roleHeld) {
        HelpCard(R.string.not_ready_title, R.string.not_ready_starting, onClose) {
            OpensElsewhereButton(R.string.setup_screen_button, likely = true, onClick = onSetUp)
        }
    } else {
        HelpCard(R.string.not_ready_title, R.string.not_ready_no_role, onClose) {
            FullWidthButton(R.string.settings_card_button, onSetUp)
        }
    }
}

@Composable
private fun FullWidthButton(@StringRes label: Int, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)) { Text(stringResource(label)) }
}

/**
 * A card over the current app. It holds no screen content. Tapping outside it closes it; the taps
 * carry no semantics, so TalkBack reads the card's own content and uses Close or Back.
 */
@Composable
private fun HelpCard(@StringRes title: Int, @StringRes body: Int, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .appear()
            .background(Color.Black.copy(alpha = 0.6f))
            .pointerInput(onClose) { detectTapGestures { onClose() } }
            .safeDrawingPadding()
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            // Taps inside the card must not reach the backdrop.
            Modifier.widthIn(max = 520.dp).pointerInput(Unit) { detectTapGestures { } },
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    stringResource(title),
                    Modifier.semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    },
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(stringResource(body))
                content()
                TextButton(
                    onClick = onClose,
                    modifier = Modifier.align(Alignment.End).defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) { Text(stringResource(R.string.overlay_close)) }
            }
        }
    }
}
