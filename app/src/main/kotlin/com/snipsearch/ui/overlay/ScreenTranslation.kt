package com.snipsearch.ui.overlay

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.snipsearch.R
import com.snipsearch.search.GoogleTranslate
import com.snipsearch.search.TranslationRequest
import com.snipsearch.search.TranslationResult
import com.snipsearch.search.UploadNetworkCheck
import com.snipsearch.search.libreTranslate
import com.snipsearch.storage.TranslationStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Screen words and replies belong to one composition. Only settings survive a dismissal. */
internal class ScreenTranslation(private val context: Context, private val scope: CoroutineScope) {
    private val store = TranslationStore(context)
    val libre = store.libre
    val provider = if (libre) R.string.translate_libre else R.string.translate_google
    private var google: GoogleTranslate? = null
    private var job: Job? = null
    var blocks by mutableStateOf<List<TranslationBlock>?>(null)
        private set
    var source by mutableStateOf("auto")
        private set
    var target by mutableStateOf(store.target)
        private set
    var loading by mutableStateOf(false)
        private set
    var result by mutableStateOf<TranslationResult?>(null)
        private set
    var message by mutableStateOf<Int?>(null)
        private set
    val success get() = result as? TranslationResult.Success
    val verification get() = google?.takeIf { result == TranslationResult.Challenge }
    val isOpen get() = blocks != null

    fun open(lines: List<TranslationBlock>) {
        blocks = lines
        if (lines.isEmpty()) message = R.string.translate_empty
        else if (store.confirmed) submit()
    }

    /** Edits and opening a provider for the first time never authorize a submission. */
    fun languages(from: String, to: String) {
        if (from == source && to == target) return
        reset()
        source = from
        target = to
    }

    fun submit() {
        val paragraphs = blocks ?: return
        if (loading || paragraphs.isEmpty()) return
        val request = TranslationRequest(paragraphs.map { it.text }, source, target)
        message = when {
            source == target -> R.string.translate_same
            !request.isValid() -> R.string.translate_limit
            !UploadNetworkCheck.hasInternetCapability(context) -> R.string.translate_offline
            else -> null
        }
        if (message != null) return
        store.target = target
        store.confirmed = true
        loading = true
        result = null
        if (libre) {
            job = scope.launch { finish(libreTranslate(store.endpoint, request, store.loopbackProxyPort)) }
        } else {
            try {
                val client = google ?: GoogleTranslate(context, scope).also { google = it }
                client.submit(request, ::finish)
            } catch (_: RuntimeException) {
                finish(TranslationResult.Failed)
            }
        }
    }

    private fun finish(reply: TranslationResult) {
        loading = false
        result = reply
        message = if (reply == TranslationResult.Failed) R.string.translate_failed else null
    }

    private fun reset() {
        job?.cancel()
        job = null
        google?.close()
        google = null
        loading = false
        result = null
        message = null
    }

    fun close() {
        reset()
        blocks = null
        source = "auto"
    }
}
