package com.snipsearch.ui.settings

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.ui.theme.appear
import com.snipsearch.ui.theme.easeSize
import com.snipsearch.search.BuiltInProviders
import com.snipsearch.search.SearchProviderConfig
import com.snipsearch.storage.ProviderSelectionStore
import com.snipsearch.storage.SetupStore
import com.snipsearch.ui.theme.SnipTheme

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val store = ProviderSelectionStore(this)
        val setup = SetupStore(this)
        // A fresh launch shows setup the first time, and whenever SnipSearch is not the assistant.
        if (savedInstanceState == null && (!setup.setupShown || !isAssistantRoleHeld())) openSetup()
        setContent {
            var textId by remember { mutableStateOf(store.textProvider.id) }
            var visualId by remember { mutableStateOf(store.visualProvider.id) }
            // Read once per launch, so the row stays in place after the user adds the tile here.
            val offerTile = rememberSaveable { !setup.tileAdded }
            SnipTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.fillMaxSize().safeDrawingPadding()
                            .verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(stringResource(R.string.app_name), modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                        OutlinedButton(
                            onClick = { startActivity(Intent(this@SettingsActivity, PrivacySettingsActivity::class.java)) },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) { Text(stringResource(R.string.privacy_title)) }
                        OutlinedButton(
                            onClick = { startActivity(Intent(this@SettingsActivity, TranslationLanguagesActivity::class.java)) },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) { Text(stringResource(R.string.packs_button)) }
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
                        if (offerTile) AddTileRow()
                        Spacer(Modifier.height(12.dp))
                        OpensElsewhereButton(R.string.settings_assistant_button, onClick = ::openAssistantSettingsOrExplain)
                        OpensElsewhereButton(R.string.settings_open_setup, onClick = ::openSetup)
                    }
                }
            }
        }
    }

    private fun openSetup() = startActivity(Intent(this, SetupActivity::class.java))
}

/** Offers the Quick Settings tile: the explanation on the left, the request on the right. */
@Composable
private fun AddTileRow() {
    val context = LocalContext.current
    var tile by rememberSaveable { mutableStateOf(TileStatus.Idle) }
    Column(Modifier.easeSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.setup_tile_title),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.setup_tile_body), Modifier.weight(1f).padding(end = 16.dp))
            if (tile.canRequest) {
                OutlinedButton(
                    onClick = { requestQuickSettingsTile(context) { tile = it } },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) { Text(stringResource(R.string.setup_tile_button)) }
            } else if (tile.inQuickSettings) {
                Icon(
                    painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        tile.message?.let {
            Text(
                stringResource(it),
                Modifier.appear().semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** A full-width button whose northeast arrow says it leaves this screen. */
@Composable
internal fun OpensElsewhereButton(@StringRes label: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
    ) {
        Text(stringResource(label))
        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
        Icon(
            painterResource(R.drawable.ic_north_east),
            contentDescription = null,
            modifier = Modifier.size(ButtonDefaults.IconSize),
        )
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

/** Whether SnipSearch holds the assistant role. */
internal fun Context.isAssistantRoleHeld(): Boolean = try {
    getSystemService(RoleManager::class.java)?.let {
        it.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && it.isRoleHeld(RoleManager.ROLE_ASSISTANT)
    } == true
} catch (_: RuntimeException) { false }

/** Opens the system assistant settings, or says where to find them. */
internal fun Context.openAssistantSettingsOrExplain() {
    if (!launchSettings(::startActivity)) {
        Toast.makeText(this, R.string.settings_assistant_unavailable, Toast.LENGTH_SHORT).show()
    }
}
