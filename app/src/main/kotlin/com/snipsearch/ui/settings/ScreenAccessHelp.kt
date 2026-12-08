package com.snipsearch.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.snipsearch.R

/** Where Choose digital assistant sits in the SnipSearch Settings photo, as fractions. */
private val ChooseAssistantButton = Rect(0.058f, 0.096f, 0.942f, 0.461f)

/**
 * Shown in the assistant window when no screenshot arrives, which usually means "Use screen and
 * app data" is off. It pictures the way back to that switch from the SnipSearch app and offers a
 * shortcut to the system page. Holds no screen content. Tapping outside the card closes it.
 */
@Composable
internal fun ScreenAccessHelp(onOpenAssistantSettings: () -> Unit, onClose: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose)
            .safeDrawingPadding()
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            // Taps inside the card must not reach the backdrop.
            Modifier.widthIn(max = 520.dp).clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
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
                HelpStep(1, R.string.screen_help_step_open) { AppIcon() }
                HelpStep(2, R.string.screen_help_step_choose) {
                    ReferencePhoto(R.drawable.screen_help_settings, ChooseAssistantButton, R.string.screen_help_settings_photo)
                }
                HelpStep(3, R.string.screen_help_step_switch) {
                    ReferencePhoto(R.drawable.setup_assistant_page, ScreenDataSwitch, R.string.setup_screen_photo)
                }
                OpensElsewhereButton(R.string.setup_screen_button, onClick = onOpenAssistantSettings)
                TextButton(
                    onClick = onClose,
                    modifier = Modifier.align(Alignment.End).defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) { Text(stringResource(R.string.overlay_close)) }
            }
        }
    }
}

@Composable
private fun HelpStep(number: Int, @StringRes text: Int, picture: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                number.toString(),
                Modifier.padding(end = 12.dp).clearAndSetSemantics {},
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(stringResource(text), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        }
        picture()
    }
}

/** The launcher icon, drawn from its adaptive layers. */
@Composable
private fun AppIcon() {
    Box(
        Modifier.padding(start = 24.dp).size(48.dp).clip(CircleShape).background(colorResource(R.color.ic_launcher_background)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = stringResource(R.string.app_name),
            // An adaptive icon's 108 dp foreground shows its middle 72 dp.
            modifier = Modifier.requiredSize(72.dp),
        )
    }
}
