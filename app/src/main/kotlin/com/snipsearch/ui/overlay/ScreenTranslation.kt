package com.snipsearch.ui.overlay

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.snipsearch.R
import com.snipsearch.search.GoogleTranslate
import com.snipsearch.search.ScreenTranslator
import com.snipsearch.search.TranslationProvider
import com.snipsearch.search.TranslationRequest
import com.snipsearch.search.TranslationResult
import com.snipsearch.search.UploadNetworkCheck
import com.snipsearch.storage.TranslationStore
import kotlinx.coroutines.CoroutineScope

/**
 * Screen words and replies belong to one composition. Only the target, the languages picked by hand,
 * the provider of the last submission and consent survive a dismissal.
 */
internal class ScreenTranslation(
    private val context: Context,
    private val scope: CoroutineScope,
    val providers: List<TranslationProvider>,
    private val online: () -> Boolean = { UploadNetworkCheck.hasInternetCapability(context) },
) {
    init {
        require(providers.isNotEmpty())
    }

    private val store = TranslationStore(context)
    /** The last provider used, otherwise the first that offers the saved target. */
    var provider by mutableStateOf(
        providers.firstOrNull { it.id == store.provider }
            ?: providers.firstOrNull { store.target in it.targets }
            ?: providers.first(),
    )
        private set
    val name get() = provider.name
    val remote get() = provider.remote
    private var translator: ScreenTranslator? = null
    var blocks by mutableStateOf<List<TranslationBlock>?>(null)
        private set
    var source by mutableStateOf("auto")
        private set
    var target by mutableStateOf(provider.target(store.target))
        private set
    var loading by mutableStateOf(false)
        private set
    var result by mutableStateOf<TranslationResult?>(null)
        private set
    var message by mutableStateOf<Int?>(null)
        private set
    /** Languages found by the last automatic detection, by block count. They stay while a source is set by hand. */
    var onScreen by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    /** Where the language bar sits between the top (0) and the bottom (1). It stays there until the translation closes. */
    var controlsPosition by mutableFloatStateOf(1f)
        private set
    val needsConsent get() = remote && !store.confirmed(provider.id)
    val clearing get() = result == TranslationResult.Clearing
    val success get() = result as? TranslationResult.Success
    val isOpen get() = blocks != null
    val verification get() = (translator as? GoogleTranslate)?.takeIf { result == TranslationResult.Challenge }

    /** A local provider, or a remote one the user already confirmed, translates right away. */
    fun open(lines: List<TranslationBlock>) {
        blocks = lines
        if (lines.isEmpty()) message = R.string.translate_empty
        else if (!provider.remote || store.confirmed(provider.id)) submit()
    }

    /** Translates [lines] with [chosen], asking first when it is remote and was never confirmed. */
    fun openWith(chosen: TranslationProvider, lines: List<TranslationBlock>) {
        choose(chosen)
        open(lines)
    }

    /**
     * The user picked a language. That cancels any request in flight. It translates again only for a local provider or
     * a remote one the user already confirmed; it never authorizes a remote provider by itself.
     */
    fun languages(from: String, to: String) {
        if (from == source && to == target) return
        if (from != source) store.addPicked(from, source = true)
        if (to != target) store.addPicked(to, source = false)
        reset()
        source = from
        target = to
        if (!blocks.isNullOrEmpty() && (!provider.remote || store.confirmed(provider.id))) submit()
    }

    /**
     * Switching providers cancels any request in flight and keeps the languages the new one offers. Like a
     * language change, it translates again only for a local provider or a remote one the user already confirmed.
     */
    fun choose(next: TranslationProvider) {
        if (next === provider || next !in providers) return
        reset()
        provider = next
        if (source != "auto") source = pickedForm(source, true, next.sources) ?: offeredTag(source, next.sources) ?: "auto"
        target = pickedForm(target, false, next.targets) ?: next.target(target)
        if (!blocks.isNullOrEmpty() && (!next.remote || store.confirmed(next.id))) submit()
    }

    /**
     * The form of [tag] the user last picked by hand, when [options] has it. A service that knows only plain English
     * or plain Chinese in between must not undo British English or Traditional Chinese.
     */
    private fun pickedForm(tag: String, source: Boolean, options: List<String>): String? =
        picked(source).firstOrNull { it in options && offeredTag(it, listOf(tag)) != null }

    /** Languages picked by hand on earlier screens too, the latest first. */
    fun picked(source: Boolean) = store.picked(source)

    /** Moves the bar by a fraction of its travel, following a finger. */
    fun dragControls(delta: Float) {
        controlsPosition = (controlsPosition + delta).coerceIn(0f, 1f)
    }

    /** Sends the bar to the end of the screen it is farther from. */
    fun moveControls() {
        controlsPosition = if (controlsPosition < 0.5f) 1f else 0f
    }

    fun retryClear() {
        if (result != TranslationResult.ClearFailed) return
        val client = translator as? GoogleTranslate ?: return
        client.clearSession { if (translator === client) finish(it) }
    }

    /**
     * Translates again by itself once a download that [stopped] waited for is installed. By then the user may have
     * moved to another service, which only a tap may send text to.
     */
    fun resume(stopped: TranslationResult) {
        if (result === stopped && !needsConsent) submit()
    }

    /** The user's own tap on Translate, which also agrees to a remote service the bar has just described. */
    fun submit() {
        val paragraphs = blocks ?: return
        if (loading || clearing || paragraphs.isEmpty()) return
        val request = TranslationRequest(paragraphs.map { it.text }, source, target)
        val problem = when {
            source == target -> R.string.translate_same
            !request.isValid() -> R.string.translate_limit
            provider.remote && !online() -> R.string.translate_offline
            else -> null
        }
        if (problem != null) {
            // Drop any earlier reply or provider page so the message is what the user sees.
            reset()
            message = problem
            return
        }
        store.target = target
        store.provider = provider.id
        if (provider.remote) store.confirm(provider.id)
        loading = true
        result = null
        try {
            val client = translator ?: provider.create(context, scope).also { translator = it }
            // A closed translator's late reply must not replace a newer one.
            client.submit(request) { if (translator === client) finish(it) }
        } catch (_: RuntimeException) {
            finish(TranslationResult.Failed)
        }
    }

    private fun finish(reply: TranslationResult) {
        loading = false
        result = reply
        if (reply is TranslationResult.Success && source == "auto") onScreen = reply.sources
        message = when (reply) {
            TranslationResult.Failed -> R.string.translate_failed
            is TranslationResult.Refused -> reply.message
            TranslationResult.Clearing -> R.string.privacy_clearing
            TranslationResult.Cleared -> R.string.privacy_cleared
            TranslationResult.ClearFailed -> R.string.privacy_clear_failed
            else -> null
        }
    }

    private fun reset() {
        translator?.close()
        translator = null
        loading = false
        result = null
        message = null
    }

    fun close() {
        reset()
        blocks = null
        onScreen = emptyMap()
        source = "auto"
        controlsPosition = 1f
    }
}
