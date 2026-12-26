package com.snipsearch.search

import android.content.Context
import android.icu.util.ULocale
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.snipsearch.R
import com.snipsearch.storage.DeepLKeyStore
import com.snipsearch.translation.ondevice.OnDeviceTranslation
import java.util.Locale
import kotlinx.coroutines.CoroutineScope

/** Target languages offered in the overlay. */
internal val TRANSLATION_LANGUAGES = listOf(
    "ar", "bg", "ca", "zh-CN", "zh-TW", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el",
    "he", "hi", "hu", "id", "ga", "it", "ja", "ko", "lv", "lt", "ms", "fa", "pl", "pt", "ro",
    "ru", "sk", "sl", "es", "sv", "th", "tr", "uk", "vi",
)

/** Name the writing system rather than a country for the two Chinese choices. */
internal fun languageName(tag: String, locale: Locale = Locale.getDefault()): String {
    val displayTag = when (tag) {
        "zh-CN" -> "zh-Hans"
        "zh-TW" -> "zh-Hant"
        else -> tag
    }
    // ICU words a script for use inside a name, as in "Chinese (Simplified)", which java.util.Locale doesn't.
    return ULocale.getDisplayName(displayTag, ULocale.forLocale(locale))
}

/** The offered language closest to [locale], or English when the system language is not offered. */
internal fun systemTranslationTarget(locale: Locale = Locale.getDefault()): String = offeredLanguage(locale) ?: "en"

/** The offered language closest to [locale], or null. */
internal fun offeredLanguage(locale: Locale): String? {
    val tag = when (val language = locale.language) {
        "zh" -> if (locale.script == "Hant" || (locale.script.isEmpty() && locale.country in setOf("TW", "HK", "MO"))) "zh-TW" else "zh-CN"
        "iw" -> "he"
        "in" -> "id"
        else -> language
    }
    return tag.takeIf { it in TRANSLATION_LANGUAGES }
}

/** One explicit screen translation. The block index is also its position in the response. */
internal data class TranslationRequest(val texts: List<String>, val source: String, val target: String) {
    fun isValid(): Boolean = (source == "auto" || language.matches(source)) &&
        language.matches(target) && source != target && texts.size in 1..128 &&
        texts.all { it.isNotBlank() && '\n' !in it && '\r' !in it } &&
        texts.sumOf { it.length } <= 4800

    override fun toString() = "TranslationRequest(${texts.size} blocks)"

    private companion object {
        val language = Regex("[a-z]{2,3}(-([A-Z]{2}|[0-9]{3}))?")
    }
}

internal sealed interface TranslationResult {
    data class Success(
        val texts: List<String>,
        /** Non-target languages by block count, including those without an installed model. */
        val sources: Map<String, Int> = emptyMap(),
        val missing: Set<String> = emptySet(),
        val unidentified: Boolean = false,
    ) : TranslationResult {
        val detectedSource get() = sources.maxByOrNull { it.value }?.key
        override fun toString() = "Success(${texts.size} blocks)"
    }
    /** The service said no, or couldn't be reached. [message] tells the user what to do. */
    data class Refused(@param:StringRes val message: Int) : TranslationResult
    data object Failed : TranslationResult
    data object Clearing : TranslationResult
    data object Cleared : TranslationResult
    data object ClearFailed : TranslationResult
    /** The provider needs the user to complete an interactive check before a retry. */
    data object Challenge : TranslationResult
}

/** Main-thread owner of one overlay's submissions. Closing it cancels work and drops any pending callback. */
internal interface ScreenTranslator : AutoCloseable {
    fun submit(request: TranslationRequest, callback: (TranslationResult) -> Unit)
}

/**
 * A translation backend the overlay can offer. A [remote] provider receives screen text, so the user
 * confirms it once before the first submission, and it needs network access. [sources] (besides
 * "auto") and [targets] are the languages its menus offer.
 */
internal class TranslationProvider(
    val id: String,
    @param:StringRes val name: Int,
    val remote: Boolean,
    val sources: List<String> = TRANSLATION_LANGUAGES,
    val targets: List<String> = TRANSLATION_LANGUAGES,
    @param:DrawableRes val icon: Int = if (remote) R.drawable.ic_translate else R.drawable.ic_on_device,
    val brandIcon: Boolean = false,
    @param:StringRes val caution: Int? = null,
    val create: (Context, CoroutineScope) -> ScreenTranslator,
) {
    /** [preferred] when this provider offers it, otherwise another variant, the system language, English, or its first target. */
    fun target(preferred: String, locale: Locale = Locale.getDefault()): String =
        matchTarget(preferred, locale)
            ?: matchTarget(systemTranslationTarget(locale), locale)
            ?: matchTarget("en", locale)
            ?: targets.first()

    private fun matchTarget(tag: String, locale: Locale): String? {
        if (tag in targets) return tag
        val base = tag.substringBefore('-')
        // Never swap Simplified and Traditional Chinese.
        if (base == "zh") return null
        val variants = targets.filter { it == base || it.startsWith("$base-") }
        if (variants.isEmpty()) return null
        val country = locale.country
        if (country.isNotEmpty()) {
            variants.firstOrNull { it == "$base-$country" }?.let { return it }
        }
        return variants.first()
    }
}

internal object TranslationProviders {
    private val google = TranslationProvider("google", R.string.translate_google, remote = true) { context, scope ->
        GoogleTranslate(context, scope)
    }

    private val deepl = TranslationProvider(
        "deepl",
        R.string.translate_deepl,
        remote = true,
        sources = DEEPL_SOURCES,
        targets = DEEPL_TARGETS,
        icon = R.drawable.ic_service_deepl,
        brandIcon = true,
        caution = R.string.deepl_caution,
    ) { context, scope ->
        val keys = DeepLKeyStore(context)
        DeepLTranslate(scope, { UploadNetworkCheck.hasInternetCapability(context) }, keys::read)
    }

    /** The providers that receive screen text, and so need the user's agreement. */
    fun remote(context: Context): List<TranslationProvider> =
        if (DeepLKeyStore(context).saved) listOf(google, deepl) else listOf(google)

    /**
     * The providers the overlay offers, in order of preference. On-device translation comes first,
     * because screen text never leaves the phone. Without a language it needs, the overlay offers the download.
     */
    fun available(context: Context): List<TranslationProvider> = listOf(OnDeviceTranslation.provider(context)) + remote(context)
}
