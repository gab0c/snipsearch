package com.snipsearch.search

import org.json.JSONArray
import java.net.URLEncoder

internal const val GOOGLE_TRANSLATE_ORIGIN = "https://translate.google.com"
internal const val GOOGLE_TRANSLATE_ENDPOINT =
    "$GOOGLE_TRANSLATE_ORIGIN/_/TranslateWebserverUi/data/batchexecute?rpcids=MkEWBc&hl=en"

/**
 * Google Translate's web protocol, which may change independently of SnipSearch. Each paragraph
 * gets its own RPC so even reordered replies and multi-sentence translations retain their bounds.
 */
internal fun googleTranslationBody(request: TranslationRequest): ByteArray {
    val calls = JSONArray()
    request.texts.forEachIndexed { index, text ->
        val args = JSONArray().put(text).put(request.source).put(request.target).put(true)
        val payload = JSONArray().put(args).put(JSONArray().put(null as Any?))
        calls.put(JSONArray().put("MkEWBc").put(payload.toString()).put(null as Any?).put((index + 1).toString()))
    }
    return ("f.req=" + URLEncoder.encode(JSONArray().put(calls).toString(), "UTF-8")).toByteArray()
}

internal fun parseGoogleTranslation(body: String, request: TranslationRequest): TranslationResult {
    if (!body.startsWith(")]}'")) return TranslationResult.Failed
    return try {
        val rows = JSONArray(body.substring(4).trim())
        val texts = MutableList(request.texts.size) { "" }
        val languages = mutableMapOf<String, Int>()
        var unidentified = false
        for (i in 0 until rows.length()) {
            val row = rows.getJSONArray(i)
            if (row.optString(0) != "wrb.fr" || row.optString(1) != "MkEWBc") continue
            val index = row.getString(6).toInt() - 1
            if (index !in texts.indices || texts[index].isNotEmpty()) return TranslationResult.Failed
            val result = JSONArray(row.getString(2)).getJSONArray(1)
            val variant = result.getJSONArray(0).getJSONArray(0)
            val sentences = variant.optJSONArray(5)
            val text = if (sentences == null) variant.get(0) as String else {
                (0 until sentences.length()).joinToString(" ") { sentences.getJSONArray(it).get(0) as String }
            }
            if (text.isBlank() || text.length > 8192) return TranslationResult.Failed
            texts[index] = text
            if (request.source != "auto") continue
            val code = when (val source = result.optString(3)) {
                "iw" -> "he"
                "in" -> "id"
                "zh" -> "zh-CN"
                else -> source
            }
            when {
                request.texts[index].none(Char::isLetter) -> Unit
                code == request.target -> texts[index] = request.texts[index]
                !code.matches(Regex("[a-z]{2,3}(-[A-Z]{2})?")) || code == "und" -> unidentified = true
                else -> languages.merge(code, 1, Int::plus)
            }
        }
        if (texts.any(String::isEmpty)) TranslationResult.Failed
        else TranslationResult.Success(texts, languages, unidentified = unidentified)
    } catch (_: Exception) {
        TranslationResult.Failed
    }
}
