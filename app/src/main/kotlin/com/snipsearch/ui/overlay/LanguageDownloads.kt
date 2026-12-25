package com.snipsearch.ui.overlay

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.translation.packs.PackDownloads
import com.snipsearch.translation.packs.PackState
import com.snipsearch.ui.settings.LanguageRow
import com.snipsearch.ui.settings.packLanguages
import com.snipsearch.ui.settings.pending

/** Rows shown in the language bar. A screen that seems to need more is likelier a wrong guess than a reader of them all. */
private const val MAX_ROWS = 2

/**
 * Offers the languages in [missing], given as the app's tags with the most useful first, for download where
 * the translation stopped for lack of them. Nothing downloads before a tap. [onReady] runs once a language
 * is installed and none of them is still downloading. [openSettings] shows a language that has no row here.
 */
@Composable
internal fun LanguageDownloads(missing: Set<String>, downloads: PackDownloads, openSettings: (String) -> Unit, onReady: () -> Unit) {
    val order = missing.toList()
    val needed = remember(order) { packLanguages().filter { it.tag in missing }.sortedBy { order.indexOf(it.tag) } }
    fun snapshot() = needed.associateWith { downloads.state(it.code) }
    var states by remember(needed) { mutableStateOf(snapshot()) }
    DisposableEffect(downloads, needed) {
        val subscription = downloads.observe { states = snapshot() }
        onDispose { subscription.close() }
    }
    val ready = readyToTranslate(states.values)
    LaunchedEffect(ready) { if (ready) onReady() }

    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.translate_needs_download),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
        )
        for ((language, state) in states.entries.take(MAX_ROWS)) {
            // An installed language is about to translate the screen, not to be deleted from here.
            if (state != PackState.Installed) LanguageRow(language, state, downloads) { downloads.download(language.code) }
        }
        Text(
            stringResource(R.string.translate_download_source),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val more = needed.drop(MAX_ROWS)
        if (more.isNotEmpty()) {
            TextButton(onClick = { openSettings(more.first().tag) }) {
                Text(pluralStringResource(R.plurals.translate_more_downloads, more.size, more.size))
            }
        }
    }
}

/** Whether to translate again: a needed language arrived, and none is still on its way. */
internal fun readyToTranslate(states: Collection<PackState>) = PackState.Installed in states && states.none { it.pending }
