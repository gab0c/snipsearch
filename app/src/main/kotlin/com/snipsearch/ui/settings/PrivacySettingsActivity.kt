package com.snipsearch.ui.settings

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.snipsearch.R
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
            SnipTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(stringResource(R.string.privacy_title), style = MaterialTheme.typography.headlineMedium)
                        Text(stringResource(R.string.privacy_smart))
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(model.strict, role = Role.Switch, onValueChange = model::changeStrict),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.privacy_strict), Modifier.weight(1f))
                            Switch(model.strict, onCheckedChange = null)
                        }
                        if (!model.strict) IdleTimeoutField(model)
                        Button(enabled = !cookies.busy, onClick = {
                            cookies.clearSession { success ->
                                Toast.makeText(appContext,
                                    if (success) R.string.privacy_cleared else R.string.privacy_clear_failed,
                                    Toast.LENGTH_SHORT).show()
                            }
                        }) {
                            Icon(painterResource(R.drawable.ic_clear_session), contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize))
                            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.privacy_clear_session))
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

/** The Smart timeout with a trailing checkmark that applies a valid, changed value once. */
@Composable
private fun IdleTimeoutField(model: PrivacySettingsModel) {
    val valid = model.draftMinutes != null
    OutlinedTextField(
        value = model.draft,
        onValueChange = model::edit,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.privacy_ttl)) },
        singleLine = true,
        isError = !valid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { model.applyTimeout() }),
        supportingText = {
            Text(when {
                !valid -> stringResource(R.string.privacy_ttl_invalid)
                model.isSaved -> pluralStringResource(R.plurals.privacy_ttl_saved_minutes, model.savedMinutes, model.savedMinutes)
                else -> stringResource(R.string.privacy_ttl_unsaved)
            })
        },
        trailingIcon = {
            val check = painterResource(R.drawable.ic_check)
            when {
                model.canApply -> FilledIconButton(onClick = { model.applyTimeout() }) {
                    Icon(check, stringResource(R.string.privacy_ttl_apply))
                }
                model.isSaved -> Icon(check, stringResource(R.string.privacy_ttl_saved),
                    Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.primary)
                else -> IconButton(onClick = {}, enabled = false) {
                    Icon(check, stringResource(R.string.privacy_ttl_apply))
                }
            }
        },
    )
}
