package com.snipsearch.ui.settings

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.search.BuiltInProviders
import com.snipsearch.storage.ProviderSelectionStore
import com.snipsearch.ui.theme.SnipTheme

class SettingsActivity : ComponentActivity() {
    internal var assistantEnabled by mutableStateOf(false)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val store = ProviderSelectionStore(this)
        // Read the role before the first frame so it never shows a stale status.
        refreshAssistantStatus()
        setContent {
            var textId by remember { mutableStateOf(store.textProvider.id) }
            var visualId by remember { mutableStateOf(store.visualProvider.id) }
            SnipTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.fillMaxSize().safeDrawingPadding()
                            .verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(stringResource(R.string.app_name), modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                        Text(stringResource(if (assistantEnabled) R.string.settings_assistant_active else R.string.settings_assistant_inactive), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        Button(onClick = { openAssistantSettings() }) { Text(stringResource(R.string.settings_assistant_button)) }
                        OutlinedButton(onClick = { startActivity(Intent(this@SettingsActivity, PrivacySettingsActivity::class.java)) }) { Text(stringResource(R.string.privacy_title)) }
                        Text(stringResource(R.string.settings_text_provider), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.settings_text_scope))
                        Column(Modifier.selectableGroup()) {
                            BuiltInProviders.textPresets.forEach { preset ->
                                val select = { store.textProvider = preset.config; textId = store.textProvider.id }
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(textId == preset.config.id, role = Role.RadioButton, onClick = select).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = textId == preset.config.id, onClick = null)
                                    Text(preset.config.displayName, Modifier.padding(start = 12.dp))
                                }
                            }
                        }
                        Text(stringResource(R.string.settings_visual_provider), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        if (store.supportsVisualSearch) {
                            Text(stringResource(R.string.settings_visual_scope_active), style = MaterialTheme.typography.bodySmall)
                            Column(Modifier.selectableGroup()) {
                                store.supportedVisualProviders.forEach { provider ->
                                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(visualId == provider.id, role = Role.RadioButton, onClick = {
                                        store.visualProvider = provider
                                        visualId = store.visualProvider.id
                                    }).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        RadioButton(selected = visualId == provider.id, onClick = null)
                                        Text(provider.displayName, Modifier.padding(start = 12.dp))
                                    }
                                }
                            }
                        } else {
                            Text(store.visualProvider.displayName)
                            Text(stringResource(R.string.settings_visual_scope), style = MaterialTheme.typography.bodySmall)
                        }

                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAssistantStatus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshAssistantStatus()
    }

    private fun refreshAssistantStatus() {
        assistantEnabled = try {
            getSystemService(RoleManager::class.java)?.let {
                it.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && it.isRoleHeld(RoleManager.ROLE_ASSISTANT)
            } == true
        } catch (_: RuntimeException) { false }
    }

    internal fun openAssistantSettings() {
        if (!launchSettings(::startActivity)) {
            Toast.makeText(this, R.string.settings_assistant_unavailable, Toast.LENGTH_SHORT).show()
        }
    }
}

/** Some Android variants omit the assistant settings activity. */
internal fun launchSettings(launch: (Intent) -> Unit): Boolean {
    for (action in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_SETTINGS)) {
        try {
            launch(Intent(action))
            return true
        } catch (_: ActivityNotFoundException) {
            // Try general system settings next.
        } catch (_: SecurityException) {
            // A managed device may prohibit this settings activity.
        }
    }
    return false
}
