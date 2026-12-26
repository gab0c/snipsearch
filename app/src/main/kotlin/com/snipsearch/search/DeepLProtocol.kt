package com.snipsearch.search

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal const val DEEPL_FREE_ENDPOINT = "https://api-free.deepl.com/v2/translate"
internal const val DEEPL_PRO_ENDPOINT = "https://api.deepl.com/v2/translate"
internal const val DEEPL_MAX_BATCH_TEXTS = 50

internal val DEEPL_TARGETS = listOf(
    "ace", "af", "an", "ar", "as", "ay", "az", "ba", "be", "bg", "bho", "bn", "br", "bs", "ca",
    "ceb", "ckb", "cs", "cy", "da", "de", "de-CH", "el", "en-US", "en-GB", "eo", "es", "es-419",
    "et", "eu", "fa", "fi", "fr", "fr-CA", "ga", "gl", "gn", "gom", "gu", "ha", "he", "hi", "hr",
    "ht", "hu", "hy", "id", "ig", "is", "it", "ja", "jv", "ka", "kk", "kmr", "ko", "ky", "la", "lb",
    "lmo", "ln", "lt", "lv", "mai", "mg", "mi", "mk", "ml", "mn", "mr", "ms", "mt", "my", "nb",
    "ne", "nl", "oc", "om", "pa", "pag", "pam", "pl", "prs", "ps", "pt-BR", "pt-PT", "qu", "ro",
    "ru", "sa", "scn", "sk", "sl", "sq", "sr", "st", "su", "sv", "sw", "ta", "te", "tg", "th",
    "tk", "tl", "tn", "tr", "ts", "tt", "uk", "ur", "uz", "vi", "wo", "xh", "yi", "yue", "zh-CN",
    "zh-TW", "zu",
)

internal val DEEPL_SOURCES = listOf(
    "ace", "af", "an", "ar", "ay", "az", "ba", "be", "bg", "bho", "br", "bs", "ca", "ceb", "ckb",
    "cs", "cy", "da", "de", "el", "en", "eo", "es", "et", "eu", "fa", "fi", "fr", "ga", "gl", "gn",
    "gom", "ha", "he", "hi", "hr", "ht", "hu", "id", "ig", "is", "it", "ja", "jv", "kk", "kmr", "ko",
    "ky", "la", "lb", "lmo", "ln", "lt", "lv", "mai", "mg", "mi", "mk", "mn", "mr", "ms", "mt", "nb",
    "ne", "nl", "oc", "om", "pag", "pam", "pl", "prs", "ps", "pt", "qu", "ro", "ru", "sa", "scn",
    "sk", "sl", "sq", "sr", "st", "su", "sv", "sw", "tg", "th", "tk", "tl", "tn", "tr", "ts", "tt",
    "uk", "ur", "uz", "vi", "wo", "xh", "yi", "yue", "zh", "zu",
)

private val DETECTED_TAG = Regex("[A-Za-z]{2,3}(-([A-Za-z]{2}|[0-9]{3}))?")

internal fun isFreeDeepLKey(key: String): Boolean = key.endsWith(":fx")

internal fun isValidDeepLKey(key: String): Boolean =
    key.length in 1..256 && key.all { it.code in 0x21..0x7E }

internal fun deepLLanguageCode(tag: String): String = when (tag) {
    "zh-CN" -> "ZH-HANS"
    "zh-TW" -> "ZH-HANT"
    else -> tag.uppercase(Locale.ROOT)
}

internal fun deepLTranslationBody(texts: List<String>, source: String, target: String): ByteArray {
    val payload = JSONObject()
    payload.put("text", JSONArray().apply { texts.forEach(::put) })
    if (source != "auto") payload.put("source_lang", deepLLanguageCode(source))
    payload.put("target_lang", deepLLanguageCode(target))
    payload.put("preserve_formatting", true)
    return payload.toString().toByteArray(Charsets.UTF_8)
}

internal data class DeepLBatchResult(
    val texts: List<String>,
    val languages: Map<String, Int>,
    val unidentified: Boolean,
) {
    override fun toString() = "DeepLBatchResult(${texts.size} blocks)"
}

internal fun parseDeepLBatch(
    body: String,
    originals: List<String>,
    source: String,
    target: String,
): DeepLBatchResult? = try {
    val items = JSONObject(body).getJSONArray("translations")
    if (items.length() != originals.size) return null
    val out = ArrayList<String>(originals.size)
    val languages = mutableMapOf<String, Int>()
    var unidentified = false
    val targetBase = target.substringBefore('-')
    for (i in originals.indices) {
        val item = items.getJSONObject(i)
        val text = item.opt("text") as? String ?: return null
        if (text.isBlank() || text.length > 8192) return null
        val original = originals[i]
        if (source != "auto") {
            out += text
            continue
        }
        val detected = parseDetectedTag(item.opt("detected_source_language") as? String)
        val detectedBase = detected?.substringBefore('-')
        when {
            original.none(Char::isLetter) -> out += text
            detectedBase == null -> {
                out += text
                unidentified = true
            }
            targetBase == "zh" && detectedBase == "zh" -> {
                out += text
                if (text != original) languages.merge("zh", 1, Int::plus)
            }
            detectedBase == targetBase -> out += original
            else -> {
                out += text
                languages.merge(detected, 1, Int::plus)
            }
        }
    }
    DeepLBatchResult(out, languages, unidentified)
} catch (_: Exception) {
    null
}

private fun parseDetectedTag(raw: String?): String? {
    val tag = raw?.trim()?.takeIf { it.isNotEmpty() && DETECTED_TAG.matches(it) } ?: return null
    val base = tag.substringBefore('-').lowercase(Locale.ROOT)
    return base.takeUnless { it == "und" }
}
