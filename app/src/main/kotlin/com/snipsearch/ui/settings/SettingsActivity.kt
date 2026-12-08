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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
                        AssistantSetupCard(assistantEnabled, onOpenAssistantSettings = ::openAssistantSettings)
                        OutlinedButton(
                            onClick = { startActivity(Intent(this@SettingsActivity, PrivacySettingsActivity::class.java)) },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) { Text(stringResource(R.string.privacy_title)) }
                        val textProviderTitle = stringResource(R.string.settings_text_provider)
                        val selectedTextName = BuiltInProviders.textPresets.firstOrNull { it.config.id == textId }?.config?.displayName
                            ?: store.textProvider.displayName
                        val textGroupState = stringResource(R.string.settings_group_selected, selectedTextName)
                        val selectedState = stringResource(R.string.settings_selected)
                        val notSelectedState = stringResource(R.string.settings_not_selected)
                        Text(textProviderTitle, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.settings_text_scope))
                        Column(
                            Modifier
                                .selectableGroup()
                                .semantics {
                                    contentDescription = textProviderTitle
                                    stateDescription = textGroupState
                                },
                        ) {
                            BuiltInProviders.textPresets.forEach { preset ->
                                val isSelected = textId == preset.config.id
                                val select = { store.textProvider = preset.config; textId = store.textProvider.id }
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .selectable(isSelected, role = Role.RadioButton, onClick = select)
                                        .semantics {
                                            stateDescription = if (isSelected) selectedState else notSelectedState
                                        }
                                        .padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = isSelected, onClick = null)
                                    Text(preset.config.displayName, Modifier.weight(1f).padding(start = 12.dp))
                                }
                            }
                        }
                        val visualProviderTitle = stringResource(R.string.settings_visual_provider)
                        Text(visualProviderTitle, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        if (store.supportsVisualSearch) {
                            val selectedVisualName = store.supportedVisualProviders.firstOrNull { it.id == visualId }?.displayName
                                ?: store.visualProvider.displayName
                            val visualGroupState = stringResource(R.string.settings_group_selected, selectedVisualName)
                            Text(stringResource(R.string.settings_visual_scope_active), style = MaterialTheme.typography.bodySmall)
                            Column(
                                Modifier
                                    .selectableGroup()
                                    .semantics {
                                        contentDescription = visualProviderTitle
                                        stateDescription = visualGroupState
                                    },
                            ) {
                                store.supportedVisualProviders.forEach { provider ->
                                    val isSelected = visualId == provider.id
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .selectable(isSelected, role = Role.RadioButton, onClick = {
                                                store.visualProvider = provider
                                                visualId = store.visualProvider.id
                                            })
                                            .semantics {
                                                stateDescription = if (isSelected) selectedState else notSelectedState
                                            }
                                            .padding(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        RadioButton(selected = isSelected, onClick = null)
                                        Text(provider.displayName, Modifier.weight(1f).padding(start = 12.dp))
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
