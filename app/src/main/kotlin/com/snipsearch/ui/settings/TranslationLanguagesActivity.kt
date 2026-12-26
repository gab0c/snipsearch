package com.snipsearch.ui.settings

import android.animation.ValueAnimator
import android.net.ConnectivityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import com.snipsearch.search.languageName
import java.text.Collator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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
    companion object {
        internal const val EXTRA_LANGUAGE = "language"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val downloads = OnDeviceTranslation.downloads(this)
        setContent {
            SnipTheme {
                SettingsFrame(stringResource(R.string.packs_title), onBack = ::finish) {
                    LanguagePacksScreen(downloads, intent.getStringExtra(EXTRA_LANGUAGE))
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
            code, tag, languageName(tag, locale),
            intoEnglishOnly = directions.none { it.from == "en" },
            fromEnglishOnly = directions.none { it.to == "en" },
        )
    }.sortedWith(compareBy(Collator.getInstance(locale)) { it.name })

internal val PackState.pending get() = this == PackState.Queued || this is PackState.Downloading

@Composable
private fun LanguagePacksScreen(downloads: PackDownloads, focus: String?) {
    val context = LocalContext.current
    val resources by rememberUpdatedState(LocalResources.current)
    val messages = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Freeze groups on entry. Progress, labels and storage update in place under the user's finger.
    val (downloaded, others) = remember(downloads) {
        val (installed, rest) = packLanguages().partition { downloads.state(it.code) == PackState.Installed }
        installed to rest.sortedBy { if (downloads.state(it.code).pending) 0 else 1 }
    }
    val languages = downloaded + others
    fun snapshot() = languages.associateWith { downloads.state(it.code) }
    var states by remember(downloads) { mutableStateOf(snapshot()) }
    DisposableEffect(downloads) {
        val subscription = downloads.observe {
            val next = snapshot()
            for ((language, state) in next) {
                if (states[language]?.pending != true || state.pending) continue
                val notice = when (state) {
                    PackState.Installed -> R.string.packs_done
                    is PackState.Failed -> R.string.packs_error
                    else -> R.string.packs_cancelled
                }
                scope.launch { messages.showSnackbar(resources.getString(notice, language.name)) }
            }
            states = next
        }
        onDispose { subscription.close() }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = ReadingWidth).verticalScroll(rememberScrollState()).padding(start = 24.dp, top = 8.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SettingsExplanation(
                stringResource(R.string.packs_intro),
                stringResource(R.string.packs_privacy),
                listOf(stringResource(R.string.packs_more_source), stringResource(R.string.packs_more_pivot)),
            )
            val used = states.filterValues { it == PackState.Installed }.keys.sumOf { downloads.size(it.code) }
            val rows: @Composable (List<PackLanguage>) -> Unit = { group ->
                for (language in group) {
                    LanguageRow(language, states.getValue(language), downloads, focus == language.tag) {
                        states = states + (language to PackState.Queued)
                        downloads.download(language.code)
                    }
                }
            }
            val storage = if (downloaded.isEmpty()) R.string.packs_storage else R.string.packs_downloaded
            SectionTitle(stringResource(storage, Formatter.formatShortFileSize(context, used)))
            rows(downloaded)
            if (downloaded.isNotEmpty()) SectionTitle(stringResource(R.string.packs_available), Modifier.padding(top = 8.dp))
            rows(others)
        }
        SnackbarHost(messages, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun Modifier.highlightLanguage(focus: Boolean): Modifier {
    if (!focus) return this
    val requester = remember { BringIntoViewRequester() }
    val flash = remember { Animatable(0f) }
    LaunchedEffect(requester) {
        withFrameNanos { }
        requester.bringIntoView()
        flash.snapTo(1f)
        if (ValueAnimator.areAnimatorsEnabled()) {
            delay(750)
            flash.animateTo(0f, tween(800))
        } else {
            delay(2500)
            flash.snapTo(0f)
        }
    }
    return bringIntoViewRequester(requester).background(
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = flash.value), MaterialTheme.shapes.medium,
    )
}

/** One language's size, progress or failure, and the button that acts on it. */
@Composable
internal fun LanguageRow(
    language: PackLanguage,
    state: PackState,
    downloads: PackDownloads,
    focus: Boolean = false,
    onStartDownload: () -> Unit,
) {
    val context = LocalContext.current
    val size = remember(language) { Formatter.formatShortFileSize(context, downloads.size(language.code)) }
    var confirm by remember(state) { mutableStateOf(false) }
    val delete = state == PackState.Installed
    if (confirm) {
        ConfirmDialog(
            stringResource(if (delete) R.string.packs_confirm_delete else R.string.packs_metered, language.name),
            stringResource(if (delete) R.string.packs_confirm_delete_body else R.string.packs_metered_body, size),
            stringResource(if (delete) R.string.packs_delete else R.string.packs_download),
            destructive = delete,
            onDismiss = { confirm = false },
        ) {
            confirm = false
            if (delete) downloads.delete(language.code) else onStartDownload()
        }
    }
    Column(Modifier.fillMaxWidth().highlightLanguage(focus).easeSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val info: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier) {
                Text(language.name, style = MaterialTheme.typography.titleMedium)
                val detail = when (state) {
                    PackState.Available -> size
                    PackState.Queued -> stringResource(R.string.packs_queued, size)
                    is PackState.Downloading -> stringResource(
                        R.string.packs_downloading,
                        (100 * state.received / state.total.coerceAtLeast(1)).toInt(),
                        size,
                    )
                    PackState.Installed -> stringResource(R.string.packs_installed, size)
                    is PackState.Failed -> stringResource(failureMessage(state.reason))
                }
                Text(
                    detail, style = MaterialTheme.typography.bodyMedium,
                    color = if (state is PackState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (language.intoEnglishOnly) Text(stringResource(R.string.packs_into_english_only), style = MaterialTheme.typography.bodyMedium)
                if (language.fromEnglishOnly) Text(stringResource(R.string.packs_from_english_only), style = MaterialTheme.typography.bodyMedium)
            }
        }
        val action: @Composable () -> Unit = {
            val size48 = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            when (state) {
                PackState.Available, is PackState.Failed -> OutlinedButton(onClick = {
                    val cm = context.getSystemService(ConnectivityManager::class.java)
                    val metered = try {
                        cm != null && cm.activeNetwork != null && cm.isActiveNetworkMetered
                    } catch (_: SecurityException) { false }
                    if (metered) confirm = true else onStartDownload()
                }, modifier = size48) {
                    if (state is PackState.Failed) ActionLabel(R.string.packs_retry, R.string.packs_retry_language, language.name)
                    else ActionLabel(R.string.packs_download, R.string.packs_download_language, language.name)
                }
                PackState.Queued, is PackState.Downloading -> TextButton(onClick = { downloads.cancel(language.code) }, modifier = size48) {
                    ActionLabel(R.string.packs_cancel, R.string.packs_cancel_language, language.name)
                }
                PackState.Installed -> TextButton(onClick = { confirm = true }, modifier = size48) {
                    ActionLabel(R.string.packs_delete, R.string.packs_delete_language, language.name)
                }
            }
        }
        BoxWithConstraints {
            if (maxWidth < 200.dp * LocalDensity.current.fontScale) {
                Column { info(Modifier.fillMaxWidth()); action() }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    info(Modifier.weight(1f).padding(end = 16.dp))
                    action()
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
