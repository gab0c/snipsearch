package com.snipsearch.ui.settings

import android.os.Bundle
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.ui.theme.appear
import com.snipsearch.ui.theme.easeSize
import com.snipsearch.search.TRANSLATION_LANGUAGES
import com.snipsearch.translation.ondevice.OnDeviceScreenTranslator
import com.snipsearch.translation.ondevice.OnDeviceTranslation
import com.snipsearch.translation.packs.PackCatalog
import com.snipsearch.translation.packs.PackDownloads
import com.snipsearch.translation.packs.PackState
import com.snipsearch.ui.theme.SnipTheme
import java.util.Locale

/** Downloads and deletes the languages on-device translation can use. */
class TranslationLanguagesActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val downloads = OnDeviceTranslation.downloads(this)
        setContent {
            SnipTheme {
                Surface(Modifier.fillMaxSize()) {
                    LanguagePacksScreen(downloads)
                }
            }
        }
    }
}

/** A downloadable language: its pack code, the app's tag for it, and whether Mozilla has both directions. */
internal class PackLanguage(val code: String, val tag: String, val name: String, val intoEnglishOnly: Boolean, val fromEnglishOnly: Boolean)

/** Every catalogued language the app offers, by name in the current locale. */
internal fun packLanguages(locale: Locale = Locale.getDefault()): List<PackLanguage> =
    PackCatalog.languages.mapNotNull { (code, directions) ->
        val tag = TRANSLATION_LANGUAGES.firstOrNull { OnDeviceScreenTranslator.language(it) == code } ?: return@mapNotNull null
        PackLanguage(
            code, tag, Locale.forLanguageTag(tag).getDisplayName(locale),
            intoEnglishOnly = directions.none { it.from == "en" },
            fromEnglishOnly = directions.none { it.to == "en" },
        )
    }.sortedBy { it.name.lowercase(locale) }

@Composable
private fun LanguagePacksScreen(downloads: PackDownloads) {
    // Bumped by every state change, so the rows read the downloads' current state.
    var version by remember { mutableIntStateOf(0) }
    DisposableEffect(downloads) {
        val subscription = downloads.observe { version++ }
        onDispose { subscription.close() }
    }
    val languages = remember { packLanguages() }
    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.packs_title),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(stringResource(R.string.packs_intro))
        Text(stringResource(R.string.packs_privacy), style = MaterialTheme.typography.bodySmall)
        version.let { _ ->
            languages.forEach { language -> LanguageRow(language, downloads.state(language.code), downloads) }
        }
    }
}

@Composable
private fun LanguageRow(language: PackLanguage, state: PackState, downloads: PackDownloads) {
    val context = LocalContext.current
    val size = Formatter.formatShortFileSize(context, downloads.size(language.code))
    Column(Modifier.fillMaxWidth().easeSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Text(language.name, style = MaterialTheme.typography.titleMedium)
                val detail = when (state) {
                    PackState.Available -> size
                    is PackState.Downloading -> stringResource(
                        R.string.packs_downloading,
                        (100 * state.received / state.total.coerceAtLeast(1)).toInt(),
                        size,
                    )
                    PackState.Installed -> stringResource(R.string.packs_installed, size)
                    is PackState.Failed -> stringResource(failureMessage(state.reason))
                }
                Text(
                    detail,
                    Modifier.semantics { if (state is PackState.Failed) liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state is PackState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (language.intoEnglishOnly) Text(stringResource(R.string.packs_into_english_only), style = MaterialTheme.typography.bodySmall)
                if (language.fromEnglishOnly) Text(stringResource(R.string.packs_from_english_only), style = MaterialTheme.typography.bodySmall)
            }
            val size48 = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            when (state) {
                PackState.Available, is PackState.Failed -> OutlinedButton(onClick = { downloads.download(language.code) }, modifier = size48) {
                    ActionLabel(if (state is PackState.Failed) R.string.packs_retry else R.string.packs_download, R.string.packs_download_language, language.name)
                }
                is PackState.Downloading -> TextButton(onClick = { downloads.cancel(language.code) }, modifier = size48) {
                    ActionLabel(R.string.packs_cancel, R.string.packs_cancel_language, language.name)
                }
                PackState.Installed -> TextButton(onClick = { downloads.delete(language.code) }, modifier = size48) {
                    ActionLabel(R.string.packs_delete, R.string.packs_delete_language, language.name)
                }
            }
        }
        if (state is PackState.Downloading) {
            LinearProgressIndicator(
                progress = { state.received.toFloat() / state.total.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth().appear(),
            )
        }
    }
}

/** A button's short label, which screen readers hear with the language named, since they may reach it on its own. */
@Composable
private fun ActionLabel(@StringRes visible: Int, @StringRes spoken: Int, language: String) {
    val label = stringResource(spoken, language)
    Text(stringResource(visible), Modifier.clearAndSetSemantics { contentDescription = label })
}

private fun failureMessage(reason: PackState.Reason) = when (reason) {
    PackState.Reason.Offline -> R.string.packs_failed_offline
    PackState.Reason.NoSpace -> R.string.packs_failed_space
    PackState.Reason.Network -> R.string.packs_failed_network
    PackState.Reason.Mismatch -> R.string.packs_failed_mismatch
}
