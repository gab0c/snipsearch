package com.snipsearch.ui.settings

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.ui.theme.appear
import com.snipsearch.ui.theme.easeSize

/**
 * How a Settings page explains itself: what it is for in one sentence, what it shares, and the rest
 * behind Learn more. Anything a person needs before they act belongs in [intro], [privacy] or a
 * [WarningNote] beside the control, never in [more].
 */
@Composable
internal fun SettingsExplanation(intro: String, privacy: String? = null, more: List<String> = emptyList()) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(intro, style = MaterialTheme.typography.bodyLarge)
        if (privacy != null) PrivacyNote(privacy)
        if (more.isNotEmpty()) LearnMore(more)
    }
}

/** What leaves the phone, or doesn't. */
@Composable
internal fun PrivacyNote(text: String, modifier: Modifier = Modifier) = Note(R.drawable.ic_info, text, modifier)

/** What a control does beyond its label. Put it right before that control. */
@Composable
internal fun WarningNote(text: String) {
    val colors = MaterialTheme.colorScheme
    Note(
        R.drawable.ic_warning, text,
        Modifier.fillMaxWidth().background(colors.secondaryContainer, MaterialTheme.shapes.medium).padding(12.dp),
        colors.onSecondaryContainer,
    )
}

@Composable
private fun Note(@DrawableRes icon: Int, text: String, modifier: Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val style = MaterialTheme.typography.bodyMedium
    // The icon sits on the first line at any text size.
    val line = with(LocalDensity.current) { style.lineHeight.toDp() }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(icon), null, Modifier.height(line.coerceAtLeast(20.dp)).width(20.dp), tint = color)
        Text(text, color = color, style = style)
    }
}

/** Background that nobody needs before acting, opened in place. */
@Composable
internal fun LearnMore(paragraphs: List<String>, @StringRes label: Int = R.string.settings_learn_more) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.easeSize()) {
        TextButton(
            onClick = { open = !open },
            // The label, not the button's edge, lines up with the text around it.
            modifier = Modifier.offset(x = (-12).dp).heightIn(min = 48.dp).semantics {
                if (open) collapse { open = false; true } else expand { open = true; true }
            },
            contentPadding = ButtonDefaults.TextButtonContentPadding,
        ) {
            Text(stringResource(label))
            Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.padding(start = 4.dp).size(20.dp).rotate(if (open) 180f else 0f))
        }
        if (open) {
            Column(Modifier.appear(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (paragraph in paragraphs) {
                    Text(paragraph, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/** Asks before [action], which the [title] names and the [consequence] explains. Cancel, Back and a tap outside all keep things as they are. */
@Composable
internal fun ConfirmDialog(
    title: String, consequence: String, action: String, destructive: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(consequence) },
        confirmButton = {
            Button(
                onConfirm,
                colors = if (destructive) ButtonDefaults.buttonColors(colors.error, colors.onError) else ButtonDefaults.buttonColors(),
            ) { Text(action) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.packs_cancel)) } },
    )
}
