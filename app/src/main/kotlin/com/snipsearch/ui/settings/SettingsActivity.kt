package com.snipsearch.ui.settings

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.snipsearch.BuildConfig
import com.snipsearch.R
import com.snipsearch.ui.theme.appear
import com.snipsearch.ui.theme.easeSize
import com.snipsearch.search.BuiltInProviders
import com.snipsearch.search.PrivacyPreferences
import com.snipsearch.search.SearchProviderConfig
import com.snipsearch.search.TranslationProviders
import com.snipsearch.storage.DeepLKeyStore
import com.snipsearch.storage.ProviderSelectionStore
import com.snipsearch.storage.SetupStore
import com.snipsearch.storage.TranslationStore
import com.snipsearch.translation.ondevice.OnDeviceTranslation
import com.snipsearch.translation.packs.PackState
import com.snipsearch.ui.theme.SnipTheme

/** What the main page shows about the rest of the app; read again whenever the user comes back to it. */
internal data class SettingsStatus(
    val roleHeld: Boolean,
    val tileAdded: Boolean,
    val installedLanguages: Int,
    val deepLKeySaved: Boolean,
    /** Remote translation services that may receive screen text without asking. */
    val consented: Set<String>,
    val cookiesStrict: Boolean,
    val cookiesIdleMinutes: Int,
)

class SettingsActivity : ComponentActivity() {
    internal var status by mutableStateOf<SettingsStatus?>(null)
        private set
    private var downloads: AutoCloseable? = null
    private val languages by lazy { packLanguages() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val store = ProviderSelectionStore(this)
        // Setup opens by itself once. A user who skips it finds it again on the card below. Someone
        // holding the tile asked for these settings.
        if (savedInstanceState == null && intent.action != TileService.ACTION_QS_TILE_PREFERENCES &&
            !SetupStore(this).setupShown
        ) openPage(SetupActivity::class.java)
        refresh()
        setContent {
            SnipTheme {
                SettingsPage(stringResource(R.string.app_name), onBack = null) {
                    status?.let { MainSettings(it, store) }
                }
            }
        }
    }

    @Composable
    private fun MainSettings(status: SettingsStatus, store: ProviderSelectionStore) {
        if (!status.roleHeld) SetupCard { openPage(SetupActivity::class.java) }

        SettingsSection(stringResource(R.string.settings_section_assistant))
        SettingsRow(
            stringResource(R.string.settings_assistant_row),
            stringResource(if (status.roleHeld) R.string.settings_assistant_active else R.string.settings_assistant_inactive),
            onClick = ::openAssistantSettingsOrExplain,
            icon = R.drawable.ic_north_east,
        )
        TileRow(status.tileAdded, onChanged = ::refresh)
        SettingsRow(
            stringResource(R.string.settings_setup_row),
            stringResource(R.string.settings_setup_summary),
            onClick = { openPage(SetupActivity::class.java) },
        )

        SettingsSection(stringResource(R.string.settings_section_search))
        var text by remember { mutableStateOf(store.textProvider) }
        ProviderRow(
            stringResource(R.string.settings_text_provider),
            stringResource(R.string.settings_text_scope),
            BuiltInProviders.textPresets.map { it.config },
            text,
        ) { store.textProvider = it; text = store.textProvider }
        var visual by remember { mutableStateOf(store.visualProvider) }
        if (store.supportsVisualSearch) {
            ProviderRow(
                stringResource(R.string.settings_visual_provider),
                stringResource(R.string.settings_visual_scope_active),
                store.supportedVisualProviders,
                visual,
            ) { store.visualProvider = it; visual = store.visualProvider }
        } else {
            SettingsRow(stringResource(R.string.settings_visual_provider), stringResource(R.string.settings_visual_scope))
        }

        SettingsSection(stringResource(R.string.settings_section_translation))
        SettingsRow(
            stringResource(R.string.packs_title),
            if (status.installedLanguages == 0) stringResource(R.string.settings_packs_none)
            else pluralStringResource(R.plurals.settings_packs_count, status.installedLanguages, status.installedLanguages),
            onClick = { openPage(TranslationLanguagesActivity::class.java) },
        )
        SettingsRow(
            stringResource(R.string.deepl_key_row),
            stringResource(if (status.deepLKeySaved) R.string.deepl_key_added else R.string.deepl_key_not_added),
            onClick = { openPage(DeepLActivity::class.java) },
        )
        for (provider in TranslationProviders.remote(this)) {
            ConsentRow(stringResource(provider.name), provider.id in status.consented) {
                TranslationStore(this).withdraw(provider.id)
                refresh()
            }
        }

        SettingsSection(stringResource(R.string.settings_section_privacy))
        SettingsRow(
            stringResource(R.string.privacy_title),
            if (status.cookiesStrict) stringResource(R.string.settings_cookies_strict)
            else pluralStringResource(R.plurals.settings_cookies_keep, status.cookiesIdleMinutes, status.cookiesIdleMinutes),
            onClick = { openPage(PrivacySettingsActivity::class.java) },
        )

        SettingsSection(stringResource(R.string.settings_section_help))
        SettingsRow(
            stringResource(R.string.help_title),
            stringResource(R.string.settings_help_summary),
            onClick = { openPage(HelpActivity::class.java) },
        )
        SettingsRow(
            stringResource(R.string.practice_title),
            stringResource(R.string.settings_practice_summary),
            onClick = { openPage(PracticeActivity::class.java) },
        )
        SettingsRow(
            stringResource(R.string.about_title),
            stringResource(R.string.settings_about_summary, BuildConfig.VERSION_NAME),
            onClick = { openPage(AboutActivity::class.java) },
        )
    }

    internal fun refresh() {
        val packs = OnDeviceTranslation.downloads(this)
        val consent = TranslationStore(this)
        val cookies = PrivacyPreferences(this)
        status = SettingsStatus(
            roleHeld = isAssistantRoleHeld(),
            tileAdded = SetupStore(this).tileAdded,
            installedLanguages = languages.count { packs.state(it.code) == PackState.Installed },
            deepLKeySaved = DeepLKeyStore(this).saved,
            consented = TranslationProviders.remote(this).map { it.id }.filterTo(mutableSetOf(), consent::confirmed),
            cookiesStrict = cookies.strict,
            cookiesIdleMinutes = cookies.idleMinutes,
        )
    }

    override fun onStart() {
        super.onStart()
        // A language can finish downloading while this page is open.
        downloads = OnDeviceTranslation.downloads(this).observe(::refresh)
    }

    override fun onStop() {
        downloads?.close()
        downloads = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The assistant settings page and Quick Settings can close without pausing this activity.
        if (hasFocus) refresh()
    }

    private fun openPage(page: Class<out ComponentActivity>) = startActivity(Intent(this, page))
}

/** Stands in for setup while SnipSearch cannot open, without interrupting someone who skipped it. */
@Composable
private fun SetupCard(onSetUp: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.settings_card_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.settings_card_body))
            Button(onSetUp, Modifier.align(Alignment.End).defaultMinSize(minHeight = 48.dp)) {
                Text(stringResource(R.string.settings_card_button))
            }
        }
    }
}

/** Whether the tile is in Quick Settings, and the request to add it when it is not. */
@Composable
private fun TileRow(added: Boolean, onChanged: () -> Unit) {
    val context = LocalContext.current
    var tile by rememberSaveable { mutableStateOf(TileStatus.Idle) }
    val manual = tile.message?.takeIf { !added }
    SettingsRow(
        stringResource(R.string.settings_tile_row),
        stringResource(if (added) R.string.settings_tile_added else manual ?: R.string.setup_tile_body),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        icon = if (added) R.drawable.ic_check else null,
        trailing = if (added || !tile.canRequest) null else {
            {
                OutlinedButton(
                    onClick = {
                        requestQuickSettingsTile(context) {
                            tile = it
                            onChanged()
                        }
                    },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) { Text(stringResource(R.string.setup_tile_button)) }
            }
        },
    )
}

/** Whether translating with [service] asks first. Consent can only be taken back here, never given. */
@Composable
private fun ConsentRow(service: String, given: Boolean, onWithdraw: () -> Unit) {
    val label = stringResource(R.string.settings_consent_withdraw_label, service)
    SettingsRow(
        service,
        stringResource(if (given) R.string.settings_consent_given else R.string.settings_consent_asks, service),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        trailing = if (!given) null else {
            {
                OutlinedButton(onWithdraw, Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)) {
                    Text(stringResource(R.string.settings_consent_withdraw), Modifier.clearAndSetSemantics { contentDescription = label })
                }
            }
        },
    )
}

/** The current search engine, and the others one tap away. */
@Composable
private fun ProviderRow(
    title: String,
    scope: String,
    providers: List<SearchProviderConfig>,
    selected: SearchProviderConfig,
    onSelect: (SearchProviderConfig) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.easeSize()) {
        SettingsRow(
            title,
            selected.displayName,
            onClick = { expanded = !expanded },
            onClickLabel = stringResource(if (expanded) R.string.settings_collapse else R.string.settings_expand),
            trailing = {
                Icon(
                    painterResource(R.drawable.ic_expand_more),
                    contentDescription = null,
                    Modifier.size(24.dp).rotate(if (expanded) 180f else 0f),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
        if (expanded) {
            Column(Modifier.padding(start = 16.dp, end = 24.dp, bottom = 12.dp).appear()) {
                ProviderRadioGroup(title, providers, selected, onSelect)
                Text(
                    scope,
                    Modifier.padding(start = 8.dp, top = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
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

/** Radio rows for one provider kind. The caller owns the selection and saves each choice. */
@Composable
private fun ProviderRadioGroup(
    title: String,
    providers: List<SearchProviderConfig>,
    selected: SearchProviderConfig,
    onSelect: (SearchProviderConfig) -> Unit,
) {
    val groupState = stringResource(R.string.settings_group_selected, selected.displayName)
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
            val isSelected = selected.id == provider.id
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
