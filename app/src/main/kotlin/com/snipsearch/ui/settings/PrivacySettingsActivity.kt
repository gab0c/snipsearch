package com.snipsearch.ui.settings

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.ui.theme.appear
import com.snipsearch.ui.theme.easeSize
import com.snipsearch.search.CookieSessionManager
import com.snipsearch.search.PrivacyPreferences
import com.snipsearch.ui.theme.SnipTheme

/** Separate entry point so privacy controls remain usable independently of provider settings. */
class PrivacySettingsActivity : ComponentActivity() {
    @VisibleForTesting internal lateinit var model: PrivacySettingsModel
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val cookies = cookieSessions(this)
        model = PrivacySettingsModel(PrivacyPreferences(this), cookies::refreshPolicy,
            savedInstanceState?.getString(DRAFT_KEY))
        val appContext = applicationContext
        setContent {
            var clearStatus by remember { mutableStateOf("") }
            SnipTheme {
                SettingsPage(stringResource(R.string.privacy_title), onBack = ::finish) {
                    Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(stringResource(R.string.privacy_intro))
                        RetentionChoice(model, cookies)
                        Text(
                            stringResource(R.string.privacy_clear_heading),
                            Modifier.padding(top = 8.dp).semantics { heading() },
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(stringResource(R.string.privacy_clear_body))
                        val clearingMessage = stringResource(R.string.privacy_clearing)
                        val clearedMessage = stringResource(R.string.privacy_cleared)
                        val clearFailedMessage = stringResource(R.string.privacy_clear_failed)
                        Button(
                            enabled = !cookies.busy,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                            onClick = {
                                clearStatus = clearingMessage
                                cookies.clearSession { success ->
                                    clearStatus = if (success) clearedMessage else clearFailedMessage
                                    Toast.makeText(appContext,
                                        if (success) R.string.privacy_cleared else R.string.privacy_clear_failed,
                                        Toast.LENGTH_SHORT).show()
                                }
                            },
                        ) {
                            Icon(painterResource(R.drawable.ic_clear_session), contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize))
                            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.privacy_clear_session))
                        }
                        if (clearStatus.isNotEmpty()) {
                            Text(
                                clearStatus,
                                Modifier.appear().semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::model.isInitialized) outState.putString(DRAFT_KEY, model.draft)
    }

    companion object {
        private const val DRAFT_KEY = "privacy_idle_minutes_draft"

        /** Replaced only by host tests, which cannot use the platform cookie jar. */
        @VisibleForTesting
        internal var cookieSessions: (Context) -> CookieSessionManager = CookieSessionManager::get
    }
}

/**
 * Keep for a while (the default) or clear every time, each explained beside its radio button.
 * The idle time belongs to the first option, so it appears under it while it is chosen.
 */
@Composable
private fun RetentionChoice(model: PrivacySettingsModel, cookies: CookieSessionManager) {
    val title = stringResource(R.string.privacy_between_searches)
    val chosen = stringResource(if (model.strict) R.string.privacy_strict else R.string.privacy_keep)
    val groupState = stringResource(R.string.settings_group_selected, chosen)
    val selectedState = stringResource(R.string.settings_selected)
    val notSelectedState = stringResource(R.string.settings_not_selected)
    Text(title, Modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.privacy_switch_clears), style = MaterialTheme.typography.bodyMedium)
    Column(
        Modifier.selectableGroup().semantics {
            contentDescription = title
            stateDescription = groupState
        },
    ) {
        for (strict in listOf(false, true)) {
            val selected = model.strict == strict
            if (strict) Spacer(Modifier.height(8.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(selected, role = Role.RadioButton, onClick = { model.changeStrict(strict) })
                    .semantics { stateDescription = if (selected) selectedState else notSelectedState }
                    .padding(vertical = 8.dp),
            ) {
                RadioButton(selected = selected, onClick = null)
                Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(if (strict) R.string.privacy_strict else R.string.privacy_keep),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        stringResource(if (strict) R.string.privacy_strict_body else R.string.privacy_keep_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!strict) {
                // Remove the editable field immediately when switching to Strict. Only its
                // space collapses, so the other radio option travels with the field.
                Box(Modifier.fillMaxWidth().easeSize()) {
                    if (!model.strict) IdleTimeoutField(model, Modifier.padding(start = 48.dp, top = 8.dp).appear())
                }
            }
        }
    }
    if (model.modeSwitched) {
        // The switch queues its clear at once, so an idle manager has finished it.
        Text(
            stringResource(
                when {
                    cookies.busy -> R.string.privacy_clearing
                    cookies.clearFailed -> R.string.privacy_switch_clear_failed
                    model.strict -> R.string.privacy_switched_strict
                    else -> R.string.privacy_switched_keep
                },
            ),
            Modifier.appear().semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleSmall,
        )
    }
}

/** The idle time with a trailing checkmark that applies a valid, changed value once. */
@Composable
private fun IdleTimeoutField(model: PrivacySettingsModel, modifier: Modifier = Modifier) {
    val valid = model.draftMinutes != null
    val fullLabel = stringResource(R.string.privacy_ttl)
    val invalidMessage = stringResource(R.string.privacy_ttl_invalid)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(fullLabel, style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = model.draft,
            onValueChange = model::edit,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.privacy_ttl_short)) },
            singleLine = true,
            isError = !valid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { model.applyTimeout() }),
            supportingText = {
                Text(
                    when {
                        !valid -> invalidMessage
                        model.isSaved -> pluralStringResource(R.plurals.privacy_ttl_saved_minutes, model.savedMinutes, model.savedMinutes)
                        else -> stringResource(R.string.privacy_ttl_unsaved)
                    },
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            },
            trailingIcon = {
                val check = painterResource(R.drawable.ic_check)
                when {
                    model.canApply -> FilledIconButton(
                        onClick = { model.applyTimeout() },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(check, stringResource(R.string.privacy_ttl_apply))
                    }
                    model.isSaved -> Icon(check, stringResource(R.string.privacy_ttl_saved),
                        Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.primary)
                    else -> IconButton(
                        onClick = {},
                        enabled = false,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(check, stringResource(R.string.privacy_ttl_apply))
                    }
                }
            },
        )
    }
}
