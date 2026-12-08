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
import com.snipsearch.search.SearchProviderConfig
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
                        Text(textProviderTitle, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.settings_text_scope))
                        ProviderRadioGroup(
                            title = textProviderTitle,
                            providers = BuiltInProviders.textPresets.map { it.config },
                            selectedId = textId,
                            fallbackName = { store.textProvider.displayName },
                            onSelect = { store.textProvider = it; textId = store.textProvider.id },
                        )
                        val visualProviderTitle = stringResource(R.string.settings_visual_provider)
                        Text(visualProviderTitle, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        if (store.supportsVisualSearch) {
                            Text(stringResource(R.string.settings_visual_scope_active), style = MaterialTheme.typography.bodySmall)
                            ProviderRadioGroup(
                                title = visualProviderTitle,
                                providers = store.supportedVisualProviders,
                                selectedId = visualId,
                                fallbackName = { store.visualProvider.displayName },
                                onSelect = { store.visualProvider = it; visualId = store.visualProvider.id },
                            )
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

/** Radio rows for one provider kind. The caller owns the selected ID and saves each choice. */
@Composable
private fun ProviderRadioGroup(
    title: String,
    providers: List<SearchProviderConfig>,
    selectedId: String,
    fallbackName: () -> String,
    onSelect: (SearchProviderConfig) -> Unit,
) {
    val selectedName = providers.firstOrNull { it.id == selectedId }?.displayName ?: fallbackName()
    val groupState = stringResource(R.string.settings_group_selected, selectedName)
    val selectedState = stringResource(R.string.settings_selected)
    val notSelectedState = stringResource(R.string.settings_not_selected)
    Column(
        Modifier
            .selectableGroup()
            .semantics {
                contentDescription = title
                stateDescription = groupState
            },
    ) {
        providers.forEach { provider ->
            val isSelected = selectedId == provider.id
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(isSelected, role = Role.RadioButton, onClick = { onSelect(provider) })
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
