package com.snipsearch.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
 * Shown in the assistant window when no screenshot arrives, which usually means "Use screen and
 * app data" is off. It pictures that switch and offers a shortcut to the system page that holds
 * it. Holds no screen content. Tapping outside the card closes it; the taps carry no semantics, so
 * TalkBack reads the card's own content and uses Close or Back.
 */
@Composable
internal fun ScreenAccessHelp(onOpenAssistantSettings: () -> Unit, onClose: () -> Unit) {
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
                    stringResource(R.string.screen_help_title),
                    Modifier.semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    },
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(stringResource(R.string.screen_help_body))
                ReferencePhoto(R.drawable.setup_assistant_page, ScreenDataSwitch, R.string.setup_screen_photo)
                OpensElsewhereButton(R.string.setup_screen_button, onClick = onOpenAssistantSettings)
                TextButton(
                    onClick = onClose,
                    modifier = Modifier.align(Alignment.End).defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) { Text(stringResource(R.string.overlay_close)) }
            }
        }
    }
}
