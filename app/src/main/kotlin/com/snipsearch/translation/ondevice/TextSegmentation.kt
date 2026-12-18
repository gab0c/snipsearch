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
 * Guesses each block's source language among the languages the installed packs translate from, so a screen
 * that mixes languages, such as English UI around Chinese titles, translates each block from its own.
 * Writing systems decide per block. A Latin block goes by its own common short words and letters with
 * diacritics, and a block with neither by the whole screen's common words: short labels such as "Play all"
 * carry no evidence of their own.
 */
internal object SourceLanguageGuess {
    // Each language's most common short words. A word several languages share, such as "de", counts for each
    // of them: it still tells them from the languages that lack it.
    private val FUNCTION_WORDS = mapOf(
        "en" to setOf("the", "and", "of", "to", "is", "in", "you", "your", "for", "with", "this", "that", "are", "on",
            "not", "it", "be", "as", "at", "by", "from", "or", "have", "was", "will", "can", "a"),
        "de" to setOf("der", "die", "das", "und", "ist", "nicht", "mit", "sie", "ein", "eine", "zu", "auf", "für", "den",
            "ich", "sich", "von", "des", "dem", "im", "es", "auch", "wird", "oder", "sind"),
        "fr" to setOf("le", "la", "les", "et", "est", "des", "une", "pour", "dans", "vous", "pas", "que", "du", "sur",
            "avec", "de", "en", "un", "au", "il", "ce", "qui", "par", "plus", "sont"),
        "es" to setOf("el", "la", "los", "las", "y", "es", "una", "para", "que", "por", "con", "del", "su", "como",
            "está", "de", "en", "un", "lo", "no", "se", "al", "más", "pero", "hay", "muy"),
        "it" to setOf("il", "la", "che", "di", "e", "è", "per", "una", "non", "con", "del", "della", "sono", "gli", "le",
            "un", "in", "si", "da", "al", "lo", "ha", "anche", "più"),
        "pt" to setOf("o", "a", "os", "as", "e", "é", "um", "uma", "para", "que", "com", "não", "do", "da", "em", "de",
            "no", "na", "se", "por", "mais", "dos", "das", "ao"),
        "nl" to setOf("de", "het", "een", "en", "is", "van", "niet", "met", "voor", "op", "dat", "je", "zijn", "te",
            "in", "die", "er", "ook", "aan", "maar", "om", "als", "bij", "wordt"),
        "pl" to setOf("i", "w", "nie", "się", "na", "jest", "to", "z", "do", "że", "co", "jak", "ale", "dla", "od",
            "po", "tak", "przez", "oraz"),
        "cs" to setOf("a", "je", "se", "na", "v", "to", "že", "s", "z", "do", "pro", "jak", "ale", "není", "k", "by",
            "jsou", "jako", "tak"),
        "sv" to setOf("och", "är", "att", "det", "som", "en", "på", "för", "med", "inte", "av", "till", "jag", "den",
            "i", "har", "om", "ett", "kan"),
        "tr" to setOf("ve", "bir", "bu", "için", "de", "da", "ile", "çok", "ne", "mi", "değil", "olarak", "daha", "gibi",
            "en", "var", "ama"),
    )

    /** Letters that point to a few languages, which is what a short label often has instead of common words. */
    private val LETTERS = mapOf(
        'ß' to listOf("de"), 'ä' to listOf("de", "sv", "fi", "et"), 'ö' to listOf("de", "sv", "fi", "et", "hu", "tr"),
        'ü' to listOf("de", "tr", "hu", "et"), 'ñ' to listOf("es"), '¿' to listOf("es"), '¡' to listOf("es"),
        'ç' to listOf("fr", "pt", "tr", "ca"), 'è' to listOf("fr", "it", "ca"), 'ê' to listOf("fr", "pt"),
        'à' to listOf("fr", "it", "pt", "ca"), 'ã' to listOf("pt"), 'õ' to listOf("pt", "et"), 'å' to listOf("sv", "da"),
        'ø' to listOf("da"), 'æ' to listOf("da"), 'ł' to listOf("pl"), 'ą' to listOf("pl"), 'ę' to listOf("pl"),
        'ś' to listOf("pl"), 'ż' to listOf("pl"), 'ź' to listOf("pl"), 'ř' to listOf("cs"), 'ů' to listOf("cs"),
        'ě' to listOf("cs"), 'ğ' to listOf("tr"), 'ı' to listOf("tr"), 'ş' to listOf("tr", "ro"), 'ș' to listOf("ro"),
        'ț' to listOf("ro"), 'ă' to listOf("ro", "vi"), 'ő' to listOf("hu"), 'ű' to listOf("hu"), 'ā' to listOf("lv"),
        'ē' to listOf("lv"), 'ī' to listOf("lv"), 'ū' to listOf("lv", "lt"), 'ė' to listOf("lt"), 'ų' to listOf("lt"),
        'đ' to listOf("vi"), 'ơ' to listOf("vi"), 'ư' to listOf("vi"),
        // Acute vowels set Spanish, Portuguese and others apart from English, German and Dutch.
        'á' to listOf("es", "pt", "cs", "sk", "hu", "vi", "ga"), 'é' to listOf("fr", "es", "pt", "it", "cs", "sk", "hu", "ca", "vi", "ga"),
        'í' to listOf("es", "pt", "cs", "sk", "hu", "ca", "vi", "ga"), 'ó' to listOf("es", "pt", "pl", "sk", "hu", "ca", "vi", "ga"),
        'ú' to listOf("es", "pt", "cs", "sk", "hu", "ca", "vi", "ga"),
    )

    private class Scripts(var latin: Int = 0, var cyrillic: Int = 0, var greek: Int = 0, var kana: Int = 0, var han: Int = 0, var hangul: Int = 0)

    private fun scripts(text: String) = Scripts().also { s ->
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            when (Character.UnicodeScript.of(cp)) {
                Character.UnicodeScript.LATIN -> s.latin++
                Character.UnicodeScript.CYRILLIC -> s.cyrillic++
                Character.UnicodeScript.GREEK -> s.greek++
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> s.kana++
                Character.UnicodeScript.HAN -> s.han++
                Character.UnicodeScript.HANGUL -> s.hangul++
                else -> Unit
            }
            i += Character.charCount(cp)
        }
    }

    /** Common short words of each Latin language in one block. */
    private fun wordEvidence(text: String, languages: Collection<String>): Map<String, Int> {
        val counts = HashMap<String, Int>()
        for (word in text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}]+"))) {
            for ((language, words) in FUNCTION_WORDS) if (language in languages && word in words) counts.merge(language, 1, Int::plus)
        }
        return counts
    }

    /** A block's own evidence: each common word counts twice, each telling letter once or, if only one language has it, twice. */
    private fun blockEvidence(text: String, words: Map<String, Int>, languages: Collection<String>): Map<String, Int> {
        val counts = HashMap<String, Int>()
        words.forEach { (language, n) -> counts[language] = 2 * n }
        for (c in text.lowercase(Locale.ROOT).toSet()) {
            // Each letter once, as repeating an accent says little. A letter only one language has, such as ß, counts twice.
            val owners = LETTERS[c] ?: continue
            for (language in owners) if (language in languages) counts.merge(language, if (owners.size == 1) 2 else 1, Int::plus)
        }
        return counts
    }

    /** A block whose writing system no candidate covers. */
    const val UNKNOWN = "und"

    /**
     * Each block's language among [candidates], [UNKNOWN] when its writing system matches none of them, or
     * null when it has no letters. Han without kana counts as Japanese when another block has kana.
     */
    fun guessEach(texts: List<String>, candidates: Collection<String>): List<String?> {
        if (candidates.isEmpty()) return texts.map { null }
        val scripts = texts.map(::scripts)
        val japanese = scripts.any { it.kana > 0 }
        val latinCandidates = candidates.filter { it in FUNCTION_WORDS || it !in NON_LATIN }
        val words = texts.map { wordEvidence(it, latinCandidates) }
        val evidence = texts.indices.map { blockEvidence(texts[it], words[it], latinCandidates) }
        // The screen's default comes from common words only: one "Größe" shouldn't make every English label German.
        val screen = HashMap<String, Int>().apply { words.forEach { block -> block.forEach { (k, v) -> merge(k, v, Int::plus) } } }
        val screenBest = screen.values.maxOrNull()
        val screenLeaders = screen.filterValues { it == screenBest }.keys
        val screenLatin = screenLeaders.firstOrNull { it == "en" } ?: screenLeaders.minOrNull()
            ?: latinCandidates.firstOrNull { it == "en" } ?: latinCandidates.firstOrNull()
        val traditionalScreen = texts.sumOf(::traditionalForms) > texts.sumOf(::simplifiedForms)
        return texts.indices.map { i ->
            val s = scripts[i]
            val (languages, count) = listOf(
                CYRILLIC to s.cyrillic,
                listOf("el") to s.greek,
                listOf("ja") to s.kana + if (s.kana > 0 || japanese) s.han else 0,
                chinese(texts[i], traditionalScreen) to if (s.kana == 0 && !japanese) s.han else 0,
                listOf("ko") to s.hangul,
            ).maxBy { it.second }
            when {
                // A Cyrillic or Greek letter weighs as much as a Latin one, a kana, Han or Hangul character about two.
                (if (languages.first() in CYRILLIC || languages.first() == "el") count else 2 * count) > s.latin -> languages.firstOrNull { it in candidates } ?: UNKNOWN
                s.latin == 0 -> null
                else -> {
                    // The screen's language gets a point, so one shared letter doesn't move a block away from it,
                    // and wins ties: "de" alone could be Spanish, French or Dutch.
                    val scores = HashMap(evidence[i]).apply { screenLatin?.let { merge(it, 1, Int::plus) } }
                    val best = scores.values.maxOrNull()
                    val leaders = scores.filterValues { it == best }.keys
                    if (leaders.isEmpty() || screenLatin in leaders) screenLatin else leaders.min()
                }
            }
        }
    }

    private val CYRILLIC = listOf("ru", "uk", "bg")

    private val NON_LATIN = setOf("ru", "uk", "bg", "ja", "zh", "zh_hant", "ko", "ar", "fa", "he", "el", "hi", "th")

    // Common characters written differently in Simplified and Traditional Chinese, in the same order. Only
    // Traditional forms the OCR dictionary has: it reads the others as their Simplified forms.
    const val SIMPLIFIED = "们这时国会来对过发问开间无为个与还进动学长见门东车书电话语实现经气关点给难员头买卖观网设视载务业级后于辑当样种应机图号历条际热万写乐标题类双线处据压带欢运达录钟传"
    const val TRADITIONAL = "們這時國會來對過發問開間無為個與還進動學長見門東車書電話語實現經氣關點給難員頭買賣觀網設視載務業級後於輯當樣種應機圖號歷條際熱萬寫樂標題類雙線處據壓帶歡運達錄鐘傳"

    private fun traditionalForms(text: String) = text.count { it in TRADITIONAL }

    private fun simplifiedForms(text: String) = text.count { it in SIMPLIFIED }

    /**
     * Chinese packs in the order a block's characters suggest: Traditional first when it has more Traditional
     * forms, or as many and the whole screen has more.
     */
    private fun chinese(text: String, traditionalScreen: Boolean): List<String> {
        val traditional = traditionalForms(text)
        val simplified = simplifiedForms(text)
        return if (traditional > simplified || traditional == simplified && traditionalScreen) listOf("zh_hant", "zh") else listOf("zh", "zh_hant")
    }
}
