package com.snipsearch.ui.settings

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.search.CookieSessionManager
import com.snipsearch.search.PrivacyPreferences
import com.snipsearch.ui.theme.SnipTheme

/** Separate entry point so privacy controls remain usable independently of provider settings. */
class PrivacySettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = PrivacyPreferences(this)
        val cookies = CookieSessionManager.get(this)
        setContent {
            var strict by rememberSaveable { mutableStateOf(prefs.strict) }
            var confirm by rememberSaveable { mutableStateOf(prefs.confirmBeforeUpload) }
            var minutes by rememberSaveable { mutableStateOf(prefs.idleMinutes.toString()) }
            var clearRequested by remember { mutableStateOf(false) }
            LaunchedEffect(cookies.busy, clearRequested) {
                if (clearRequested && !cookies.busy) {
                    Toast.makeText(this@PrivacySettingsActivity,
                        if (cookies.clearFailed) R.string.privacy_clear_failed else R.string.privacy_cleared,
                        Toast.LENGTH_SHORT).show()
                    clearRequested = false
                }
            }
            SnipTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(stringResource(R.string.privacy_title), style = MaterialTheme.typography.headlineMedium)
                        Text(stringResource(R.string.privacy_smart))
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(strict, role = Role.Switch, onValueChange = { strict = it }), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.privacy_strict), Modifier.weight(1f))
                            Switch(strict, onCheckedChange = null)
                        }
                        OutlinedTextField(minutes, { minutes = it }, label = { Text(stringResource(R.string.privacy_ttl)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                            isError = minutes.toIntOrNull() !in 1..1440)
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(confirm, role = Role.Switch, onValueChange = { confirm = it }), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.privacy_confirm), Modifier.weight(1f))
                            Switch(confirm, onCheckedChange = null)
                        }
                        Button(enabled = minutes.toIntOrNull() in 1..1440, onClick = {
                            prefs.strict = strict
                            prefs.idleMinutes = minutes.toInt()
                            prefs.confirmBeforeUpload = confirm
                            cookies.refreshPolicy()
                            Toast.makeText(this@PrivacySettingsActivity, R.string.privacy_saved, Toast.LENGTH_SHORT).show()
                        }) { Text(stringResource(R.string.privacy_save)) }
                        Button(enabled = !cookies.busy, onClick = { clearRequested = true; cookies.clearSession() }) {
                            Text(stringResource(R.string.privacy_clear_session))
                        }
                    }
                }
            }
        }
    }
}
