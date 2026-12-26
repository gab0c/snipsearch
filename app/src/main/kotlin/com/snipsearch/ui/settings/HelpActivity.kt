package com.snipsearch.ui.settings

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.ui.theme.SnipTheme

/** What SnipSearch can do and what it sends, on one page that needs no network. */
class HelpActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val trigger = readOpenGuide().trigger
        setContent {
            SnipTheme {
                SettingsFrame(stringResource(R.string.help_title), onBack = ::finish) { HelpPage(trigger) }
            }
        }
    }
}

/** A gesture, pictured by [demo]. */
internal enum class HelpTopic(val demo: GestureDemo, @StringRes val title: Int, @StringRes val body: Int) {
    Select(GestureDemo.Drag, R.string.help_select_title, R.string.help_select_body),
    Copy(GestureDemo.HoldCopy, R.string.help_copy_title, R.string.help_copy_body),
    Search(GestureDemo.HoldSearch, R.string.help_search_title, R.string.help_search_body),
    Picture(GestureDemo.Circle, R.string.help_image_title, R.string.help_image_body),
    Code(GestureDemo.HoldChip, R.string.help_code_title, R.string.help_code_body),
    Translate(GestureDemo.Translate, R.string.help_translate_title, R.string.help_translate_body),
    Back(GestureDemo.Back, R.string.help_back_title, R.string.help_back_body),
}

/** What leaves the phone, and the action that sends it. */
internal enum class SentTopic(@StringRes val title: Int, @StringRes val body: Int) {
    Nothing(R.string.help_sent_nothing_title, R.string.help_sent_nothing_body),
    Text(R.string.help_sent_text_title, R.string.help_sent_text_body),
    Image(R.string.help_sent_image_title, R.string.help_sent_image_body),
    Google(R.string.help_sent_google_title, R.string.help_sent_google_body),
    DeepL(R.string.help_sent_deepl_title, R.string.help_sent_deepl_body),
    OnDevice(R.string.help_sent_device_title, R.string.help_sent_device_body),
    Links(R.string.help_sent_browser_title, R.string.help_sent_browser_body),
}

@Composable
private fun HelpPage(trigger: SetupTrigger) {
    // Lazy, so each picture plays as it scrolls into view rather than all at once.
    LazyColumn(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        item { Centered { SettingsSection(stringResource(R.string.help_section_gestures)) } }
        item {
            Centered {
                val open = if (trigger == SetupTrigger.Tile) stringResource(trigger.instruction)
                else stringResource(trigger.instruction) + " " + stringResource(R.string.help_open_tile)
                Topic(
                    stringResource(R.string.help_open_title),
                    open,
                    if (trigger == SetupTrigger.Corner) GestureDemo.CornerSwipe else GestureDemo.Press,
                )
            }
        }
        items(HelpTopic.entries) { Centered { Topic(stringResource(it.title), stringResource(it.body), it.demo) } }
        item { Centered { SettingsSection(stringResource(R.string.help_section_sent)) } }
        items(SentTopic.entries) { Centered { Topic(stringResource(it.title), stringResource(it.body)) } }
        item { Box(Modifier.padding(bottom = 24.dp)) }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Column(Modifier.widthIn(max = ReadingWidth).fillMaxWidth()) { content() }
}

@Composable
private fun Topic(title: String, body: String, demo: GestureDemo? = null) {
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 24.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (demo != null) GesturePicture(demo)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
