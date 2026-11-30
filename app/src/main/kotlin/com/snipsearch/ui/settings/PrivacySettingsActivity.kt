package com.snipsearch.ui.settings

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
            var strict by remember { mutableStateOf(prefs.strict) }
            var confirm by remember { mutableStateOf(prefs.confirmBeforeUpload) }
            var minutes by remember { mutableStateOf(prefs.idleMinutes.toString()) }
            SnipTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(stringResource(R.string.privacy_title), style = MaterialTheme.typography.headlineMedium)
                        Text(stringResource(R.string.privacy_smart))
                        Text(stringResource(R.string.privacy_strict))
                        Switch(strict, { strict = it })
                        OutlinedTextField(minutes, { minutes = it }, label = { Text(stringResource(R.string.privacy_ttl)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                            isError = minutes.toIntOrNull() !in 1..1440)
                        Text(stringResource(R.string.privacy_confirm))
                        Switch(confirm, { confirm = it })
                        Button(enabled = minutes.toIntOrNull() in 1..1440, onClick = {
                            prefs.strict = strict
                            prefs.idleMinutes = minutes.toInt()
                            prefs.confirmBeforeUpload = confirm
                            cookies.refreshPolicy()
                            Toast.makeText(this@PrivacySettingsActivity, R.string.privacy_saved, Toast.LENGTH_SHORT).show()
                        }) { Text(stringResource(R.string.privacy_save)) }
                    }
                }
            }
        }
    }
}
