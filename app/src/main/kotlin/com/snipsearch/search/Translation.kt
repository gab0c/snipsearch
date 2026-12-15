package com.snipsearch.search

/** One explicit screen translation. The block index is also its position in the response. */
internal data class TranslationRequest(val texts: List<String>, val source: String, val target: String) {
    fun isValid(): Boolean = (source == "auto" || language.matches(source)) &&
        language.matches(target) && source != target && texts.size in 1..128 &&
        texts.all { it.isNotBlank() && '\n' !in it && '\r' !in it } &&
        texts.sumOf { it.length } <= 4800

    override fun toString() = "TranslationRequest(${texts.size} blocks)"

    private companion object {
        val language = Regex("[a-z]{2,3}(-[A-Z]{2})?")
    }
}

internal sealed interface TranslationResult {
    data class Success(val texts: List<String>, val detectedSource: String?) : TranslationResult {
        override fun toString() = "Success(${texts.size} blocks)"
    }
    data object Failed : TranslationResult
    data object Challenge : TranslationResult
}
