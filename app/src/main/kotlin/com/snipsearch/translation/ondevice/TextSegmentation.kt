package com.snipsearch.translation.ondevice

import java.util.Locale

/**
 * Splits a block of screen text into sentences, which is what the sentence-level models translate. A
 * sentence ends at `.`, `!`, `?` or `…` (plus closing quotes or brackets) followed by a space and a
 * character that can start a sentence, or right after the CJK full stops `。！？`. Initials and common
 * abbreviations don't end one.
 */
internal object SentenceSplitter {
    private const val TERMINATORS = ".!?…"
    private const val CJK_TERMINATORS = "。！？"
    private const val CLOSERS = "\"'”’“‘»«)]}」』）】"  // after a terminator, German „…“ and French «…» quotes close too
    private val ABBREVIATIONS = setOf(
        "mr", "mrs", "ms", "dr", "prof", "st", "vs", "etc", "e.g", "i.e", "no", "jr", "sr", "inc", "ltd", "co",
        "z.b", "bzw", "usw", "ca", "nr", "hr", "fr", "ggf", "u.a", "d.h", "s", "vgl", "p", "pp", "fig", "approx",
    )

    fun split(text: String): List<String> {
        val sentences = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            var end = -1
            if (c in CJK_TERMINATORS) {
                end = i + 1
                while (end < text.length && text[end] in CLOSERS) end++
            } else if (c in TERMINATORS) {
                var j = i + 1
                while (j < text.length && (text[j] in TERMINATORS || text[j] in CLOSERS)) j++
                if (j < text.length && text[j].isWhitespace()) {
                    var k = j
                    while (k < text.length && text[k].isWhitespace()) k++
                    if (k < text.length && canStartSentence(text[k]) && !(c == '.' && isAbbreviation(text, start, i))) end = j
                }
            }
            if (end > 0) {
                text.substring(start, end).trim().takeIf { it.isNotEmpty() }?.let(sentences::add)
                start = end
                i = end
            } else {
                i++
            }
        }
        text.substring(start).trim().takeIf { it.isNotEmpty() }?.let(sentences::add)
        return sentences
    }

    private fun canStartSentence(c: Char) =
        c.isUpperCase() || c.isDigit() || c in "\"'“‘«(¿¡" || (c.isLetter() && !c.isLowerCase())

    private fun isAbbreviation(text: String, sentenceStart: Int, period: Int): Boolean {
        var w = period
        while (w > sentenceStart && !text[w - 1].isWhitespace()) w--
        val word = text.substring(w, period).trimStart('(', '"', '\'', '“', '«').lowercase(Locale.ROOT)
        return word.length == 1 && word[0].isLetter() || word in ABBREVIATIONS
    }
}

/**
 * Guesses the source language of screen text among the languages the installed packs translate from:
 * by writing system first, then, for Latin script, by common short words.
 */
internal object SourceLanguageGuess {
    private val FUNCTION_WORDS = mapOf(
        "en" to setOf("the", "and", "of", "to", "is", "in", "you", "your", "for", "with", "this", "that", "are", "on", "not"),
        "de" to setOf("der", "die", "das", "und", "ist", "nicht", "mit", "sie", "ein", "eine", "zu", "auf", "für", "den", "ich", "sich", "von"),
        "fr" to setOf("le", "la", "les", "et", "est", "des", "une", "pour", "dans", "vous", "pas", "que", "du", "sur", "avec"),
        "es" to setOf("el", "la", "los", "las", "y", "es", "una", "para", "que", "por", "con", "del", "su", "como", "está"),
        "it" to setOf("il", "la", "che", "di", "e", "è", "per", "una", "non", "con", "del", "della", "sono", "gli", "le"),
        "pt" to setOf("o", "a", "os", "as", "e", "é", "um", "uma", "para", "que", "com", "não", "do", "da", "em"),
        "nl" to setOf("de", "het", "een", "en", "is", "van", "niet", "met", "voor", "op", "dat", "je", "zijn", "te"),
        "pl" to setOf("i", "w", "nie", "się", "na", "jest", "to", "z", "do", "że", "co", "jak", "ale", "dla"),
        "cs" to setOf("a", "je", "se", "na", "v", "to", "že", "s", "z", "do", "pro", "jak", "ale", "není"),
        "sv" to setOf("och", "är", "att", "det", "som", "en", "på", "för", "med", "inte", "av", "till", "jag"),
        "tr" to setOf("ve", "bir", "bu", "için", "de", "da", "ile", "çok", "ne", "mi", "değil", "olarak"),
    )

    fun guess(texts: List<String>, candidates: Collection<String>): String? {
        if (candidates.isEmpty()) return null
        var latin = 0
        var cyrillic = 0
        var kana = 0
        var han = 0
        var hangul = 0
        for (text in texts) {
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                when (Character.UnicodeScript.of(cp)) {
                    Character.UnicodeScript.LATIN -> latin++
                    Character.UnicodeScript.CYRILLIC -> cyrillic++
                    Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> kana++
                    Character.UnicodeScript.HAN -> han++
                    Character.UnicodeScript.HANGUL -> hangul++
                    else -> Unit
                }
                i += Character.charCount(cp)
            }
        }
        val scripts = listOf(
            listOf("ru", "uk", "bg") to cyrillic,
            listOf("ja") to kana + if (kana > 0) han else 0,
            listOf("zh") to if (kana == 0) han else 0,
            listOf("ko") to hangul,
        )
        val (languages, count) = scripts.maxBy { it.second }
        if (count > latin) return languages.firstOrNull { it in candidates }
        val latinCandidates = candidates.filter { it in FUNCTION_WORDS || it !in NON_LATIN }
        if (latinCandidates.size <= 1) return latinCandidates.firstOrNull()
        val counts = HashMap<String, Int>()
        for (text in texts) {
            for (word in text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}]+"))) {
                for ((language, words) in FUNCTION_WORDS) if (language in latinCandidates && word in words) counts.merge(language, 1, Int::plus)
            }
        }
        return counts.maxByOrNull { it.value }?.key ?: latinCandidates.firstOrNull { it == "en" } ?: latinCandidates.first()
    }

    private val NON_LATIN = setOf("ru", "uk", "bg", "ja", "zh", "ko", "ar", "fa", "he", "el", "hi", "th")
}
