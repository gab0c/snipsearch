package com.snipsearch.ui.settings

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.search.DeepLKeyCheck
import com.snipsearch.search.UploadNetworkCheck
import com.snipsearch.search.checkDeepLKey
import com.snipsearch.search.isValidDeepLKey
import com.snipsearch.security.SecretBytes
import com.snipsearch.storage.DeepLKeyStore
import com.snipsearch.ui.theme.SnipTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Adds or removes the user's DeepL API key without ever displaying or preserving a saved key. */
class DeepLActivity : ComponentActivity() {
    internal var saved by mutableStateOf(false)
        private set
    internal var draft by mutableStateOf("")
        private set
    internal var checking by mutableStateOf(false)
        private set
    internal var status by mutableStateOf<String?>(null)
        private set

    private lateinit var store: DeepLKeyStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        store = keyStoreFactory(this)
        saved = store.saved
        setContent {
            val scope = rememberCoroutineScope()
            SnipTheme {
                SettingsPage(stringResource(R.string.deepl_key_row), onBack = ::finish) {
                    DeepLKeyContent(
                        saved = saved,
                        draft = draft,
                        checking = checking,
                        status = status,
                        onOpenKeys = ::openDeepLKeysPage,
                        onDraftChange = ::editDraft,
                        onPaste = ::pasteFromClipboard,
                        onSubmit = { scope.launch { submitDraft() } },
                        onRemove = ::removeSavedKey,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::store.isInitialized) saved = store.saved
    }

    internal fun editDraft(value: String) {
        if (checking) return
        draft = value
        status = null
    }

    private fun pasteFromClipboard() {
        if (checking) return
        val clip = getSystemService(ClipboardManager::class.java)?.primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        if (text.isNullOrBlank()) {
            status = getString(R.string.deepl_clipboard_empty)
        } else {
            draft = text.trim()
            status = null
        }
    }

    internal suspend fun submitDraft() {
        if (checking || saved) return
        val candidate = draft.trim()
        if (!isValidDeepLKey(candidate)) {
            status = getString(R.string.deepl_key_invalid)
            return
        }
        if (!onlineCheck(this)) {
            status = getString(R.string.translate_offline, getString(R.string.translate_deepl))
            return
        }
        checking = true
        status = null
        try {
            val check = checkKey(candidate)
            when (check) {
                DeepLKeyCheck.Accepted, DeepLKeyCheck.QuotaUsed -> {
                    val encoded = candidate.toByteArray(Charsets.US_ASCII)
                    val secret = SecretBytes.adopt(encoded)
                    val stored = try {
                        withContext(Dispatchers.IO) {
                            secret.use { store.save(it) }
                        }
                        true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                    if (stored) {
                        draft = ""
                        saved = true
                        status = if (check == DeepLKeyCheck.QuotaUsed) getString(R.string.deepl_quota_saved) else null
                    } else {
                        status = getString(R.string.deepl_save_failed)
                    }
                }
                DeepLKeyCheck.Rejected -> status = getString(R.string.deepl_check_rejected)
                DeepLKeyCheck.Busy -> status = getString(R.string.deepl_busy)
                DeepLKeyCheck.Unreachable -> status = getString(R.string.deepl_unreachable)
                DeepLKeyCheck.Failed -> status = getString(R.string.deepl_check_failed)
            }
        } finally {
            checking = false
        }
    }

    internal fun removeSavedKey() {
        if (checking) return
        store.remove()
        saved = store.saved
        draft = ""
        status = null
    }

    private fun openDeepLKeysPage() {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.deepl_keys_url))).addCategory(Intent.CATEGORY_BROWSABLE),
            )
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.about_no_browser, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        @VisibleForTesting
        internal var keyStoreFactory: (Context) -> DeepLKeyStore = { DeepLKeyStore(it) }

        @VisibleForTesting
        internal var onlineCheck: (Context) -> Boolean = { UploadNetworkCheck.hasInternetCapability(it) }

        @VisibleForTesting
        internal var checkKey: suspend (String) -> DeepLKeyCheck = { checkDeepLKey(it) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeepLKeyContent(
    saved: Boolean,
    draft: String,
    checking: Boolean,
    status: String?,
    onOpenKeys: () -> Unit,
    onDraftChange: (String) -> Unit,
    onPaste: () -> Unit,
    onSubmit: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (saved) {
            Text(stringResource(R.string.deepl_key_added), style = MaterialTheme.typography.titleMedium)
            if (status != null) {
                Text(
                    status,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            OutlinedButton(
                onClick = onRemove,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Text(stringResource(R.string.deepl_remove))
            }
        } else {
            Text(stringResource(R.string.deepl_intro), style = MaterialTheme.typography.bodyMedium)
            OpensElsewhereButton(R.string.deepl_open_keys, onClick = onOpenKeys)
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                enabled = !checking,
                singleLine = true,
                label = { Text(stringResource(R.string.deepl_key_field)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { if (!checking) onSubmit() }),
                isError = status != null,
                supportingText = status?.let { msg ->
                    { Text(msg, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            if (checking) {
                val checkingLabel = stringResource(R.string.deepl_checking)
                LinearProgressIndicator(
                    Modifier.fillMaxWidth().semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = checkingLabel
                    },
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onPaste,
                    enabled = !checking,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.deepl_paste))
                }
                Button(
                    onClick = onSubmit,
                    enabled = !checking,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.deepl_check_save))
                }
            }
        }
    }
}
