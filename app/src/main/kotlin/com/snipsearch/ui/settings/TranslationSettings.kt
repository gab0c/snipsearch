package com.snipsearch.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.search.validLibreEndpoint
import com.snipsearch.storage.TranslationStore

@Composable
internal fun TranslationSettings() {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val store = remember(context) { TranslationStore(context) }
    var libre by remember { mutableStateOf(store.libre) }
    var endpoint by remember { mutableStateOf(store.endpoint) }
    var port by remember { mutableStateOf(store.loopbackProxyPort?.toString().orEmpty()) }
    var saved by remember { mutableStateOf(true) }
    val url = endpoint.trim()
    val validUrl = validLibreEndpoint(url)
    val validPort = port.isEmpty() || (port.toIntOrNull() ?: 0) in 1..65535

    Text(stringResource(R.string.translation_settings_title), Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.translation_settings_scope), style = MaterialTheme.typography.bodyMedium)
    Column(Modifier.selectableGroup()) {
        for (option in listOf(false, true)) {
            val selected = libre == option
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected, role = Role.RadioButton) {
                        if (!selected) {
                            libre = option
                            saved = false
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected, onClick = null)
                Text(stringResource(if (option) R.string.translation_settings_libre else R.string.translation_settings_google),
                    Modifier.padding(start = 12.dp))
            }
        }
    }
    if (libre) {
        OutlinedTextField(
            value = endpoint,
            onValueChange = { endpoint = it; saved = false },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.translation_settings_endpoint)) },
            supportingText = { Text(stringResource(R.string.translation_settings_endpoint_hint)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            singleLine = true,
            isError = url.isNotEmpty() && !validUrl,
        )
        OutlinedTextField(
            value = port,
            onValueChange = { port = it; saved = false },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.translation_settings_proxy)) },
            supportingText = { Text(stringResource(if (validPort) R.string.translation_settings_proxy_hint
                else R.string.translation_settings_proxy_invalid)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            isError = !validPort,
        )
    }
    Button(
        onClick = {
            saved = store.save(libre, url, port.toIntOrNull())
            focus.clearFocus()
        },
        enabled = !saved && (!libre || (validUrl && validPort)),
        modifier = Modifier.heightIn(min = 48.dp).semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(stringResource(if (saved) R.string.translation_settings_saved else R.string.translation_settings_save))
    }
}
