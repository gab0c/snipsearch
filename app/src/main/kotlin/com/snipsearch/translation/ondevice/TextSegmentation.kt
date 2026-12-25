package com.snipsearch.translation.ondevice

import java.text.Normalizer
import java.util.Locale

/**
 * Splits a block of screen text into sentences, which is what the sentence-level models translate. A
 * sentence ends at `.`, `!`, `?`, `…`, the Arabic `؟` and `۔` or the Hindi `।` (plus closing quotes or
 * brackets) followed by a space and a character that can start a sentence, or right after the CJK full stops `。！？`. Initials and common
 * abbreviations don't end one.
 */
internal object SentenceSplitter {
    private const val TERMINATORS = ".!?…؟۔।"
    private const val CJK_TERMINATORS = "。！？"
    private const val CLOSERS = "\"'”’“‘»«)]}」』）】"  // after a terminator, German „…“ and French «…» quotes close too
    private val ABBREVIATIONS = setOf(
        "mr", "mrs", "ms", "dr", "prof", "st", "vs", "etc", "e.g", "i.e", "no", "jr", "sr", "inc", "ltd", "co",
        "z.b", "bzw", "usw", "ca", "nr", "hr", "fr", "ggf", "u.a", "d.h", "s", "vgl", "p", "pp", "fig", "approx",
    )

    /**
     * Abbreviations that are ordinary words in other languages ("mind", "tab", "art", "est"), so they hold a
     * sentence together only when the block's language is known to be theirs.
     */
    private val LANGUAGE_ABBREVIATIONS = mapOf(
        "de" to setOf(
            "u.s.w", "art", "abs", "mio", "mrd", "geb", "abb", "tab", "jh", "bd", "str", "tel", "inkl", "zzgl", "evtl",
            "mind", "max", "min", "std", "sek", "jan", "feb", "mär", "apr", "jun", "jul", "aug", "sep", "sept", "okt",
            "nov", "dez",
        ),
        "en" to setOf("vol", "dept", "jan", "feb", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec"),
        "fr" to setOf("mme", "mlle"),
        "es" to setOf("sra", "srta"),
        "it" to setOf("dott", "sig"),
    )

    /** German ordinals: "Am 12. Mai", "Im 19. Jahrhundert", "Der 1. Platz". */
    private val ORDINAL_MONTHS_OR_UNITS = setOf(
        "januar", "februar", "märz", "april", "mai", "juni", "juli", "august", "september", "oktober", "november", "dezember",
        "jan", "feb", "mär", "apr", "jun", "jul", "aug", "sep", "sept", "okt", "nov", "dez",
        "jahrhundert", "jahrhunderts", "jh", "platz", "weltkrieg", "weltkriegs", "stock", "etage", "klasse",
        "quartal", "quartals", "halbjahr", "semester", "spieltag", "runde", "jahrestag", "geburtstag",
    )
    private val ORDINAL_PRECEDERS = setOf(
        "am", "im", "vom", "zum", "zur", "den", "dem", "der", "die", "das", "des",
        "ein", "eine", "einem", "einen", "einer",
    )

    /** Splits [text]; [language], the block's source language code when known, enables its abbreviations and ordinals. */
    fun split(text: String, language: String? = null): List<String> {
        val lang = language?.substringBefore('-')?.lowercase(Locale.ROOT)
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
                    if (k < text.length && canStartSentence(text[k]) &&
                        !(c == '.' && (isAbbreviation(text, start, i, lang) || isOrdinalOrListNumber(text, start, i, k, lang)))
                    ) {
                        end = j
                    }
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

    private fun isAbbreviation(text: String, sentenceStart: Int, period: Int, lang: String?): Boolean {
        var w = period
        while (w > sentenceStart && !text[w - 1].isWhitespace()) w--
        val word = text.substring(w, period).trimStart('(', '"', '\'', '“', '«').lowercase(Locale.ROOT)
        return word.length == 1 && word[0].isLetter() || word in ABBREVIATIONS ||
            LANGUAGE_ABBREVIATIONS[lang]?.contains(word) == true
    }

    /**
     * Keeps numbered list prefixes ("1. Öffnen Sie...") and, in German, ordinals and dates ("Am 12. Mai 1897",
     * "Im 19. Jahrhundert", "Am 100. Jahrestag") inside their sentence, while still splitting after years
     * ("1897. Danach"), times ("um 8. Danach") or when another number starts the next sentence ("Version 2. 3 changes").
     */
    private fun isOrdinalOrListNumber(text: String, sentenceStart: Int, period: Int, nextStart: Int, lang: String?): Boolean {
        if (!text[nextStart].isLetter()) return false
        var w = period
        while (w > sentenceStart && !text[w - 1].isWhitespace()) w--
        val raw = text.substring(w, period)
        if (raw.length !in 1..3 || !raw.all { it in '0'..'9' }) return false
        val prefix = text.substring(sentenceStart, w).trim()
        if (raw.length <= 2 && (prefix.isEmpty() || prefix.all { it in "•·◦▪‣●○■-–—*" })) return true
        if (lang != "de") return false
        var nextEnd = nextStart
        while (nextEnd < text.length && text[nextEnd].isLetter()) nextEnd++
        val nextWord = text.substring(nextStart, nextEnd).lowercase(Locale.ROOT)
        if (nextWord in ORDINAL_MONTHS_OR_UNITS) return true
        val prevWord = prefix.substringAfterLast(' ').trimStart('(', '"', '\'', '“', '«').lowercase(Locale.ROOT)
        return prevWord in ORDINAL_PRECEDERS
    }
}

/**
 * Conservative, locale-aware casing normalization applied only to on-device Mozilla translation input.
 *
 * Mozilla Marian models degrade sharply on all-caps phrases and UI strings across cased European scripts
 * (for example Spanish "HASTA LUEGO" -> "SO FAR", German "DU FEHLST MIR." -> "YOU MISS ME.", Italian
 * "AGGIUNGI SEGNALIBRO" -> "ADDBOOK REPORT", Russian "ДО ВСТРЕЧИ" -> "BEFORE THE MEETING"). Normalizing
 * multi-word all-caps phrases to sentence case recovers near-normal-case accuracy while preserving
 * single-word labels, acronyms, identifiers, URLs, abbreviations, mixed-case text, and scripts without case.
 */
internal object UppercaseNormalizer {
    private val COMMON_ACRONYMS = setOf(
        "API", "URL", "URI", "UI", "UX", "IP", "UUID", "SSID", "WIFI", "WI-FI", "JSON", "YAML", "ASCII", "UTF", "ISO",
        "USB", "UDP", "CPU", "GPU", "APK", "OCR", "HDMI", "AES", "SHA", "RSA",
        "NATO", "NASA", "UNESCO", "AOSP", "UEFI", "BIOS", "LTE", "VOIP", "CDN", "ISP", "OEM", "FAQ",
        "EUR", "USD", "GBP", "JPY", "CHF", "CAD", "AUD", "IMEI", "SIM", "PIN", "RAM", "ROM", "LED", "OLED",
        "JPEG", "WEBP", "AVIF", "HEIC", "AAC", "FLAC", "OGG", "OPUS", "GZIP", "MIME", "CORS", "AJAX", "REST",
        "SOAP", "OIDC", "SAML", "OAUTH", "IMAP", "LDAP", "RAID", "SATA", "PCI", "PCIE", "MAC", "LAN", "WAN",
        "WLAN", "NAT", "OTA", "EULA", "GDPR", "CCPA", "USA", "UK", "EU",
        // Consonant-only, listed so they stay protected where vowelless words exist too (Czech, Croatian).
        "DNS", "VPN", "HTTP", "HTTPS", "HTML", "CSS", "XML", "PDF", "SMS", "MMS", "NFC", "GPS", "TV", "PC", "QR",
    )
    private val TITLE_ABBREVIATIONS = setOf(
        "MR", "MRS", "MS", "DR", "PROF", "ST", "SR", "SRA", "SRTA", "JR", "MME", "MLLE", "DOTT", "SIG",
    )
    private val SYLLABIC_CONSONANT_LANGUAGES = setOf("cs", "sk", "hr", "sr", "sl", "bs", "mk")
    private const val VOWELS =
        "AEIOUYÀÁÂÃÄÅÆÈÉÊËÌÍÎÏÒÓÔÕÖØÙÚÛÜÝĀĂĄĒĔĖĘĚĪĬĮİŌŎŐŒŪŬŮŰŲŸАЕЁИОУЫЭЮЯЄІЇΑΕΗΙΟΥΩΆΈΉΊΌΎΏ"

    fun normalize(text: String, sourceLanguage: String): String {
        if (text.none(Char::isUpperCase) || text.any(Char::isLowerCase)) return text
        val lang = sourceLanguage.substringBefore('-').lowercase(Locale.ROOT)
        val out = StringBuilder(text.length)
        var start = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val clauseBreak = when {
                (c == '–' || c == '—') && i > 0 && (text[i - 1].isWhitespace() || text[i - 1] in ")]}」』）】") -> true
                c == '-' && i > 0 && i + 1 < text.length &&
                    (text[i - 1].isWhitespace() || text[i - 1] in ")]}」』）】") &&
                    text[i + 1].isWhitespace() -> true
                else -> false
            }
            if (clauseBreak) {
                out.append(normalizeClause(text.substring(start, i), lang))
                out.append(c)
                start = i + 1
            }
            i++
        }
        out.append(normalizeClause(text.substring(start), lang))
        return out.toString()
    }

    private fun normalizeClause(clause: String, lang: String): String {
        if (clause.none(Char::isUpperCase) || clause.any(Char::isLowerCase)) return clause
        if (containsUncasedWordScript(clause)) return clause
        // Count words on a composed copy, so a decomposed accent ("HE\u0301LLO") doesn't hide a word.
        val composed = Normalizer.normalize(clause, Normalizer.Form.NFC)
        var proseWords = 0
        var casedLetters = 0
        var maxProseLen = 0
        var idx = 0
        while (idx < composed.length) {
            while (idx < composed.length && composed[idx].isWhitespace()) idx++
            if (idx >= composed.length) break
            var end = idx
            while (end < composed.length && !composed[end].isWhitespace()) end++
            val raw = composed.substring(idx, end)
            idx = end
            val core = stripOuterPunctuation(raw)
            if (core.isEmpty() || isCodeOrIdentifier(core) || isCommandOption(raw) || isProtectedWholeToken(core, raw, lang)) continue
            var anyProsePart = false
            for (part in core.split('-', '\'', '’')) {
                if (part.isEmpty() || !part.all(Char::isLetter)) continue
                if (isProtectedAcronym(part, lang)) continue
                anyProsePart = true
                casedLetters += part.length
                if (part.length > maxProseLen) maxProseLen = part.length
            }
            if (anyProsePart) proseWords++
        }
        // Require at least two ordinary prose words so single words, acronyms, codes and initials stay untouched.
        if (proseWords < 2 || casedLetters < 4 || maxProseLen < 3) return clause

        val locale = Locale.forLanguageTag(lang)
        val out = StringBuilder(clause.length)
        var capitalizeNext = true
        idx = 0
        while (idx < clause.length) {
            if (clause[idx].isWhitespace()) {
                out.append(clause[idx++])
                continue
            }
            var end = idx
            while (end < clause.length && !clause[end].isWhitespace()) end++
            val original = clause.substring(idx, end)
            idx = end
            // Classify and case the composed word, as counted above, so a decomposed Turkish "I\u0307" lowercases
            // to "i", not "ı\u0307". A protected token keeps its exact original form.
            val raw = Normalizer.normalize(original, Normalizer.Form.NFC)
            val core = stripOuterPunctuation(raw)
            if (core.isEmpty() || isCodeOrIdentifier(core) || isCommandOption(raw) || isProtectedCompoundToken(core, lang)) {
                out.append(original)
                capitalizeNext = original.lastOrNull()?.let { it in ".!?" } == true
                continue
            }
            var j = 0
            while (j < raw.length) {
                if (!raw[j].isLetter()) {
                    val ch = raw[j++]
                    out.append(ch)
                    if (ch in ".!?") capitalizeNext = true
                    continue
                }
                var k = j
                while (k < raw.length && raw[k].isLetter()) k++
                val sub = raw.substring(j, k)
                val keepEnglishI = lang == "en" && sub == "I" &&
                    (j == 0 || !raw[j - 1].isLetter()) &&
                    (k == raw.length || raw[k] == '\'' || raw[k] == '’' || !raw[k].isLetter())
                j = k
                if (keepEnglishI || isProtectedAcronym(sub, lang)) {
                    out.append(sub)
                    capitalizeNext = false
                } else {
                    val lowered = sub.lowercase(locale)
                    if (capitalizeNext) {
                        val firstLen = Character.charCount(lowered.codePointAt(0))
                        out.append(lowered.substring(0, firstLen).uppercase(locale)).append(lowered.substring(firstLen))
                        capitalizeNext = false
                    } else {
                        out.append(lowered)
                    }
                }
            }
        }
        return out.toString()
    }

    private fun containsUncasedWordScript(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            when (Character.UnicodeScript.of(cp)) {
                Character.UnicodeScript.HAN,
                Character.UnicodeScript.HIRAGANA,
                Character.UnicodeScript.KATAKANA,
                Character.UnicodeScript.HANGUL,
                Character.UnicodeScript.ARABIC,
                Character.UnicodeScript.HEBREW,
                Character.UnicodeScript.THAI,
                Character.UnicodeScript.DEVANAGARI,
                -> return true
                else -> Unit
            }
            i += Character.charCount(cp)
        }
        return false
    }

    private fun stripOuterPunctuation(token: String): String {
        var a = 0
        var b = token.length
        while (a < b && !token[a].isLetterOrDigit()) a++
        while (b > a && !token[b - 1].isLetterOrDigit()) b--
        return token.substring(a, b)
    }

    private fun isCodeOrIdentifier(token: String): Boolean {
        if ("://" in token || '@' in token || '/' in token || '\\' in token || '_' in token || '=' in token || '#' in token) {
            return true
        }
        var hasLetter = false
        var hasDigit = false
        for (c in token) {
            if (c.isLetter()) hasLetter = true else if (c.isDigit()) hasDigit = true
        }
        if (hasLetter && hasDigit) return true
        val dot = token.indexOf('.')
        return dot in 1 until token.lastIndex && token[dot - 1].isLetterOrDigit() && token[dot + 1].isLetterOrDigit()
    }

    /** A command-line option such as "-X" or "--VERBOSE", or a variable such as "$PATH" or "${HOME}", keeps its case. */
    private fun isCommandOption(raw: String): Boolean {
        if (raw.any { it in "$`{}" }) return true
        val token = raw.trimStart('"', '\'', '“', '‘', '„', '‚', '«', '»', '‹', '›', '(', '[', '`')
        return token.length >= 2 && token[0] == '-' &&
            (token[1].isLetter() || token[1] == '-' && token.length >= 3 && token[2].isLetter())
    }

    private fun isProtectedWholeToken(core: String, raw: String, lang: String): Boolean {
        if (isProtectedCompoundToken(core, lang)) return true
        // Exclude abbreviated titles ("DR.") and single-letter initials ("J.") from the prose word count.
        if (raw.endsWith('.') && (core.length == 1 || core in TITLE_ABBREVIATIONS)) return true
        return false
    }

    private fun isProtectedCompoundToken(core: String, lang: String): Boolean {
        if (core in COMMON_ACRONYMS) return true
        if ('-' !in core) return false
        val parts = core.split('-')
        return parts.size == 2 && isProtectedAcronym(parts[0], lang) && parts[1].length == 1 && parts[1][0].isLetter()
    }

    private fun isProtectedAcronym(token: String, lang: String): Boolean {
        if (token.length < 2) return false
        if (token in COMMON_ACRONYMS) return true
        if (token == "IA" && lang in setOf("es", "fr", "it", "pt", "ca")) return true
        if (token == "KI" && lang == "de") return true
        if (token == "ИИ" && lang in setOf("ru", "uk", "bg")) return true
        if (token == "AI" && lang != "it") return true
        // Consonant-only 2..5 letter tokens (such as DNS, VPN, HTTP, PDF, USB, CPU, РФ, СМС), except in languages
        // with vowelless words such as Czech "VLK" or Croatian "TRG".
        if (lang in SYLLABIC_CONSONANT_LANGUAGES) return false
        return token.length in 2..5 && token.all(Char::isLetter) && token.none { it in VOWELS }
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
            "not", "it", "be", "as", "at", "by", "from", "or", "have", "was", "will", "can", "a", "no", "i", "do",
            // Common interface labels around a comment in another language.
            "reply", "replies", "comments", "share", "settings", "search", "follow", "following", "posted",
            "see", "go", "so", "men", "man", "tie", "hi", "am", "an", "per", "plus", "pro", "her", "war",
            // Apostrophes split contractions and possessives into words, as in "I’d" and "What’s".
            "s", "d"),
        "de" to setOf("der", "die", "das", "und", "ist", "nicht", "mit", "sie", "ein", "eine", "zu", "auf", "für", "den",
            "ich", "sich", "von", "des", "dem", "im", "es", "auch", "wird", "oder", "sind", "als", "an", "aber",
            "wie", "bei", "nach", "aus", "nur", "noch", "einen", "wenn", "man", "hat", "dass", "über", "kann", "war"),
        "fr" to setOf("le", "la", "les", "et", "est", "des", "une", "pour", "dans", "vous", "pas", "que", "du", "sur", "avec",
            "de", "en", "un", "au", "il", "ce", "qui", "par", "plus", "sont", "à", "a", "ou", "ne", "se", "mais",
            "ont", "été", "être", "cette", "aux", "l", "d", "qu", "n", "si", "son", "ces", "comme", "tout"),
        "es" to setOf("el", "la", "los", "las", "y", "es", "una", "para", "que", "por", "con", "del", "su", "como", "está",
            "de", "en", "un", "lo", "no", "se", "al", "más", "pero", "hay", "muy", "a", "o", "son", "este", "esta",
            "sus", "fue", "también", "ser", "cuando", "sin", "sobre", "hasta", "ya", "si", "puede"),
        "it" to setOf("il", "la", "che", "di", "e", "è", "per", "una", "non", "con", "del", "della", "sono", "gli", "le",
            "un", "in", "si", "da", "al", "lo", "ha", "anche", "più", "a", "i", "o", "l", "ma", "come", "dei",
            "nel", "alla", "questo", "delle", "se", "ci", "quando", "essere", "hanno", "era", "molto", "su"),
        "pt" to setOf("o", "a", "os", "as", "e", "é", "um", "uma", "para", "que", "com", "não", "do", "da", "em", "de", "no",
            "na", "se", "por", "mais", "dos", "das", "ao", "são", "ou", "como", "foi", "você", "sua", "seu", "mas",
            "também", "quando", "isso", "tem", "ele", "pode", "está", "muito"),
        "nl" to setOf("de", "het", "een", "en", "is", "van", "niet", "met", "voor", "op", "dat", "je", "zijn", "te", "in",
            "die", "er", "ook", "aan", "maar", "om", "als", "bij", "wordt", "naar", "deze", "door", "dit", "hij",
            "kan", "nog", "uit", "tot", "geen", "dan", "zich", "heeft", "veel"),
        "pl" to setOf("i", "w", "nie", "się", "na", "jest", "to", "z", "do", "że", "co", "jak", "ale", "dla", "od", "po",
            "tak", "przez", "oraz", "a", "o", "są", "za", "ma", "lub", "może", "tego", "być", "który", "które",
            "tylko", "już", "jeśli", "go"),
        "cs" to setOf("a", "je", "se", "na", "v", "to", "že", "s", "z", "do", "pro", "jak", "ale", "není", "k", "by", "jsou",
            "jako", "tak", "o", "i", "ve", "za", "si", "po", "od", "které", "nebo", "může", "být", "také", "byl",
            "až", "když", "už", "jeho", "která"),
        "sv" to setOf("och", "är", "att", "det", "som", "en", "på", "för", "med", "inte", "av", "till", "jag", "den", "i",
            "har", "om", "ett", "kan", "de", "sig", "var", "från", "du", "men", "så", "han", "eller", "när", "ska",
            "vid", "även", "över", "också", "mycket", "finns", "mer", "man"),
        "tr" to setOf("ve", "bir", "bu", "için", "de", "da", "ile", "çok", "ne", "mi", "değil", "olarak", "daha", "gibi",
            "en", "var", "ama", "ya", "olan", "her", "sonra", "kadar", "mı", "şu", "ancak", "veya", "o"),
        "ca" to setOf("el", "la", "els", "les", "de", "del", "dels", "i", "a", "amb", "que", "per", "una", "un", "és", "no",
            "es", "són", "com", "més", "al", "però", "també", "hi", "seva", "aquest", "aquesta", "va", "ser", "ha",
            "pot", "quan", "si", "molt", "d", "l", "s", "o", "se", "seu", "entre", "fins", "això", "estat", "fer",
            "cap", "perquè", "només"),
        "da" to setOf("og", "er", "en", "et", "af", "på", "til", "de", "det", "den", "som", "der", "med", "kan", "har",
            "blev", "ikke", "om", "sig", "men", "være", "jeg", "han", "hun", "også", "du", "eller", "fra", "var",
            "skal", "vi", "hvad", "når", "i", "at", "for", "så", "dette", "efter", "vil", "hvor", "hvis", "meget",
            "havde", "ved", "nogle", "deres", "man", "bliver"),
        "et" to setOf("ja", "on", "ei", "see", "et", "kui", "ning", "ka", "oli", "mis", "või", "oma", "seda", "ma", "sa",
            "nad", "selle", "kuid", "aga", "võib", "nii", "mida", "pole", "väga", "olla", "ta", "kes", "üle",
            "nagu", "siis", "kus", "ainult", "üks", "kõik", "rohkem", "palju", "saab", "nende"),
        "fi" to setOf("ja", "on", "ei", "se", "että", "oli", "tai", "ovat", "sen", "joka", "mutta", "kuin", "kun", "myös",
            "hän", "voi", "olla", "jos", "ne", "ole", "niin", "mikä", "minä", "tämä", "kanssa", "vain", "jotka",
            "jälkeen", "koska", "sekä", "hyvin", "ennen", "siitä", "usein", "kuten", "mukaan", "yksi", "tässä",
            "sitä", "eli", "eivät", "mitä"),
        "hu" to setOf("a", "az", "és", "hogy", "nem", "egy", "is", "van", "volt", "ez", "meg", "de", "vagy", "csak", "ha",
            "mint", "el", "ki", "még", "már", "lehet", "amely", "azt", "fel", "több", "nagyon", "olyan", "kell",
            "úgy", "ami", "minden", "után", "sok", "így", "ezt", "át", "nagy", "mert", "vannak"),
        "id" to setOf("yang", "dan", "di", "dari", "untuk", "dengan", "ini", "pada", "tidak", "itu", "adalah", "ke", "atau",
            "akan", "ada", "bisa", "karena", "bahwa", "oleh", "saya", "kamu", "anda", "sudah", "telah", "juga",
            "lebih", "mereka", "tetapi", "dalam", "orang", "dapat", "saat", "hal", "seperti", "memiliki", "hanya",
            "bagian", "saja", "jika", "lainnya", "kami", "kita"),
        "ms" to setOf("yang", "dan", "di", "dari", "untuk", "dengan", "ini", "pada", "tidak", "itu", "adalah", "ke", "atau",
            "akan", "ada", "boleh", "kerana", "bahawa", "oleh", "saya", "awak", "anda", "sudah", "telah", "juga",
            "lebih", "mereka", "tetapi", "ialah", "daripada", "mempunyai", "dalam", "orang", "dapat", "seperti",
            "hanya", "jika", "kami", "kita", "selepas", "semasa", "apabila", "walaupun", "tiada", "bahagian",
            "mana", "paling"),
        "lt" to setOf("ir", "yra", "kad", "į", "iš", "su", "tai", "kaip", "bet", "o", "ne", "nuo", "per", "apie", "buvo",
            "ar", "arba", "jis", "ji", "aš", "gali", "savo", "po", "dėl", "tik", "kai", "būti", "labai", "jie",
            "jei", "taip", "pat", "kurie", "daug", "iki", "prie", "nes", "dar", "reikia", "tačiau", "jų"),
        "lv" to setOf("un", "ir", "no", "ar", "uz", "ka", "kas", "par", "tas", "vai", "kā", "lai", "bija", "to", "pēc", "bet",
            "arī", "ja", "nav", "es", "viņš", "var", "tiek", "ļoti", "pie", "tā", "ko", "tikai", "tās", "būt",
            "gan", "vairāk", "vēl", "kad", "tam", "tie", "šo", "jūs"),
        "ro" to setOf("de", "și", "în", "a", "la", "cu", "pe", "că", "nu", "este", "o", "un", "din", "mai", "pentru", "care",
            "sunt", "au", "să", "se", "ce", "dar", "sau", "fost", "fi", "ca", "am", "foarte", "al", "ale", "după",
            "poate", "dacă", "când", "lui", "va", "acest", "iar", "mult", "vă", "cel", "sunteți"),
        "sk" to setOf("a", "je", "sa", "na", "v", "to", "že", "s", "z", "do", "nie", "pre", "ako", "ale", "som", "alebo",
            "sú", "aj", "ktoré", "keď", "bol", "by", "čo", "si", "už", "od", "veľmi", "po", "o", "ktorý", "ktorá",
            "za", "ak", "môže", "tiež", "viac", "pri", "pred", "bola", "bolo", "až", "podľa", "cez", "len", "iba",
            "vo", "k", "byť", "i"),
        "sl" to setOf("in", "je", "se", "na", "v", "da", "za", "z", "so", "ki", "ne", "ali", "kot", "pa", "bi", "tudi", "sem",
            "ni", "kako", "še", "po", "to", "lahko", "bil", "od", "do", "zelo", "si", "s", "ko", "če", "več", "iz",
            "tako", "pri", "ga", "bo", "vendar", "zato", "kjer", "le", "ter", "ta", "sta", "med"),
        "vi" to setOf("và", "của", "là", "có", "không", "cho", "một", "được", "với", "các", "này", "những", "người", "trong",
            "đã", "để", "khi", "tôi", "bạn", "như", "từ", "thì", "đến", "ở", "vào", "ra", "về", "bị", "sẽ", "đó",
            "nhiều", "nhất", "trên", "hoặc", "cũng", "phải", "khác", "tại"),
    )

    // The same for the languages written in Cyrillic, with the letters only one of them uses.
    private val CYRILLIC_WORDS = mapOf(
        "ru" to setOf("и", "в", "не", "на", "что", "это", "как", "с", "по", "из", "он", "от", "для", "или", "его", "был",
            "она", "к", "за", "но", "мы", "вы", "все", "также", "их", "у", "до", "про", "да", "при", "ли", "нет", "вас",
            "они", "когда", "чтобы", "могут", "если", "время", "было", "так", "то", "после", "во", "о"),
        "uk" to setOf("і", "в", "у", "не", "на", "що", "це", "як", "з", "та", "до", "від", "для", "або", "є", "він", "за",
            "але", "також", "й", "ми", "ви", "про", "який", "його", "вас", "при", "вони", "коли", "щоб", "час", "може", "так"),
        "bg" to setOf("и", "в", "не", "на", "е", "да", "се", "от", "за", "с", "това", "са", "като", "ще", "по", "или", "си",
            "но", "към", "при", "че", "има", "които", "беше", "ли", "вас", "до", "през", "най", "много", "може", "след", "могат", "който",
            "трябва", "време", "което", "те", "ако", "около", "когато", "така", "някои", "често", "която", "той"),
    )
    private val CYRILLIC_LETTERS = mapOf("ru" to "ыэё", "uk" to "іїєґ")

    /** Letters that point to a few languages, which is what a short label often has instead of common words. */
    private val LETTERS = mapOf(
        'ß' to listOf("de"), 'ä' to listOf("de", "sv", "fi", "et"), 'ö' to listOf("de", "sv", "fi", "et", "hu", "tr"),
        'ü' to listOf("de", "tr", "hu", "et"), 'ñ' to listOf("es"), '¿' to listOf("es"), '¡' to listOf("es"),
        'ç' to listOf("fr", "pt", "tr", "ca"), 'è' to listOf("fr", "it", "ca"), 'ê' to listOf("fr", "pt"),
        'à' to listOf("fr", "it", "pt", "ca"), 'ã' to listOf("pt"), 'õ' to listOf("pt", "et"), 'å' to listOf("sv", "da"),
        'ø' to listOf("da"), 'æ' to listOf("da"), 'ł' to listOf("pl"), 'ą' to listOf("pl", "lt"), 'ę' to listOf("pl", "lt"),
        'ś' to listOf("pl"), 'ż' to listOf("pl"), 'ź' to listOf("pl"), 'ř' to listOf("cs"), 'ů' to listOf("cs"),
        'ě' to listOf("cs"), 'ğ' to listOf("tr"), 'ı' to listOf("tr"), 'ş' to listOf("tr", "ro"), 'ș' to listOf("ro"),
        'ț' to listOf("ro"), 'ă' to listOf("ro", "vi"), 'ő' to listOf("hu"), 'ű' to listOf("hu"), 'ā' to listOf("lv"),
        'ē' to listOf("lv"), 'ī' to listOf("lv"), 'ū' to listOf("lv", "lt"), 'ė' to listOf("lt"), 'ų' to listOf("lt"),
        'đ' to listOf("vi"), 'ơ' to listOf("vi"), 'ư' to listOf("vi"),
        'č' to listOf("cs", "sk", "sl", "lt", "lv"), 'š' to listOf("cs", "sk", "sl", "lt", "lv"), 'ž' to listOf("cs", "sk", "sl", "lt", "lv"),
        'ý' to listOf("cs", "sk"), 'ť' to listOf("cs", "sk"), 'ň' to listOf("cs", "sk"), 'ľ' to listOf("sk"), 'ô' to listOf("sk", "fr", "pt", "vi"),
        'į' to listOf("lt"), 'ļ' to listOf("lv"), 'ķ' to listOf("lv"), 'ņ' to listOf("lv"), 'ģ' to listOf("lv"),
        'ò' to listOf("it", "ca"), 'î' to listOf("ro", "fr"), 'â' to listOf("ro", "fr", "pt", "vi"),
        // Acute vowels set Spanish, Portuguese and others apart from English, German and Dutch.
        'á' to listOf("es", "pt", "cs", "sk", "hu", "vi", "ga"), 'é' to listOf("fr", "es", "pt", "it", "cs", "sk", "hu", "ca", "vi", "ga"),
        'í' to listOf("es", "pt", "cs", "sk", "hu", "ca", "vi", "ga"), 'ó' to listOf("es", "pt", "pl", "sk", "hu", "ca", "vi", "ga"),
        'ú' to listOf("es", "pt", "cs", "sk", "hu", "ca", "vi", "ga"),
    )

    private class Scripts(
        var latin: Int = 0, var cyrillic: Int = 0, var greek: Int = 0, var kana: Int = 0, var han: Int = 0, var hangul: Int = 0,
        var arabic: Int = 0, var hebrew: Int = 0, var devanagari: Int = 0, var thai: Int = 0,
    )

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
                Character.UnicodeScript.ARABIC -> s.arabic++
                Character.UnicodeScript.HEBREW -> s.hebrew++
                Character.UnicodeScript.DEVANAGARI -> s.devanagari++
                Character.UnicodeScript.THAI -> s.thai++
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
     * null when it has no letters. Han without kana counts as Japanese when another block has kana. Where the
     * evidence is close, languages in [installed] win over ones that would need a download first.
     */
    fun guessEach(texts: List<String>, candidates: Collection<String>, installed: Set<String> = emptySet()): List<String?> {
        if (candidates.isEmpty()) return texts.map { null }
        val scripts = texts.map(::scripts)
        val japanese = scripts.any { it.kana > 0 }
        val latinCandidates = candidates.filter { it in FUNCTION_WORDS || it !in NON_LATIN }
        val words = texts.map { wordEvidence(it, latinCandidates) }
        val evidence = texts.indices.map { blockEvidence(texts[it], words[it], latinCandidates) }
        // Limit a paragraph's votes for the surrounding UI. A single long foreign comment
        // should not change the language of unrelated labels with no evidence of their own.
        val screen = HashMap<String, Int>().apply {
            for (block in words) for ((code, count) in block) merge(code, count.coerceAtMost(2), Int::plus)
        }
        val screenBest = screen.values.maxOrNull()
        val screenLeaders = screen.filterValues { it == screenBest }.keys
        // Ties go to an installed language, then to the one the whole screen has the most evidence of.
        val total = HashMap<String, Int>().apply { for (block in evidence) for ((code, count) in block) merge(code, count, Int::plus) }
        val closest = compareBy<String>({ it !in installed }, { -(total[it] ?: 0) }, { LATIN_ORDER.getValue(it) })
        val screenLatin = screenLeaders.firstOrNull { it == "en" } ?: screenLeaders.minWithOrNull(closest)
            ?: latinCandidates.firstOrNull { it == "en" } ?: latinCandidates.firstOrNull()
        val cyrillic = texts.map(::cyrillicEvidence)
        val cyrillicScreen = CYRILLIC.associateWith { language -> cyrillic.sumOf { it.getValue(language) } }
        val persianScreen = texts.sumOf(::persianSigns) > texts.sumOf(::arabicSigns)
        val traditionalScreen = texts.sumOf(::traditionalForms) > texts.sumOf(::simplifiedForms)
        return texts.indices.map { i ->
            val s = scripts[i]
            val (languages, count) = listOf(
                CYRILLIC.sortedWith(
                    compareByDescending<String> { language ->
                        val score = cyrillic[i].getValue(language)
                        if (score > 0 && language in installed) score + 1 else score
                    }.thenByDescending(cyrillicScreen::getValue).thenBy { it !in installed },
                ) to s.cyrillic,
                listOf("el") to s.greek,
                listOf("ja") to s.kana + if (s.kana > 0 || japanese) s.han else 0,
                chinese(texts[i], traditionalScreen) to if (s.kana == 0 && !japanese) s.han else 0,
                listOf("ko") to s.hangul,
                arabicOrPersian(texts[i], persianScreen) to s.arabic,
                listOf("he") to s.hebrew,
                listOf("hi") to s.devanagari,
                listOf("th") to s.thai,
            ).maxBy { it.second }
            when {
                // A kana, Han or Hangul character weighs about two Latin letters, a letter of the other scripts one.
                (if (languages.first() in DENSE) 2 * count else count) > s.latin -> languages.firstOrNull { it in candidates } ?: UNKNOWN
                s.latin == 0 -> null
                else -> {
                    // The screen's language gets a point, so one shared letter doesn't move a block away from it,
                    // and wins ties: "de" alone could be Spanish, French or Dutch. An installed language the block
                    // has evidence of gets one too, so a close call doesn't ask for a download.
                    val scores = HashMap(evidence[i]).apply {
                        screenLatin?.let { merge(it, 1, Int::plus) }
                        for (language in installed) computeIfPresent(language) { _, score -> score + 1 }
                    }
                    val best = scores.values.maxOrNull()
                    val leaders = scores.filterValues { it == best }.keys
                    if (leaders.isEmpty() || screenLatin in leaders) screenLatin else leaders.minWith(closest)
                }
            }
        }
    }

    /** Each common word counts twice, and so does having a letter the others lack. */
    private fun cyrillicEvidence(text: String): Map<String, Int> {
        val lower = text.lowercase(Locale.ROOT)
        val words = lower.split(Regex("[^\\p{L}]+"))
        return CYRILLIC.associateWith { language ->
            val letters = CYRILLIC_LETTERS[language].orEmpty()
            2 * words.count { it in CYRILLIC_WORDS.getValue(language) } + if (lower.any { it in letters }) 2 else 0
        }
    }

    private val CYRILLIC = listOf("ru", "uk", "bg")

    /** Breaks the ties that are left between Latin languages, starting with the ones more people read. */
    private val LATIN_ORDER = FUNCTION_WORDS.keys.withIndex().associate { (index, language) -> language to index }.withDefault { Int.MAX_VALUE }

    private val DENSE = setOf("ja", "zh", "zh_hant", "ko")

    private val NON_LATIN = setOf("ru", "uk", "bg", "ja", "zh", "zh_hant", "ko", "ar", "fa", "he", "el", "hi", "th")

    // Common characters written differently in Simplified and Traditional Chinese, in the same order. Only
    // Traditional forms the OCR dictionary has: it reads the others as their Simplified forms.
    const val SIMPLIFIED = "们这时国会来对过发问开间无为个与还进动学长见门东车书电话语实现经气关点给难员头买卖观网设视载务业级后于辑当样种应机图号历条际热万写乐标题类双线处据压带欢运达录钟传"
    const val TRADITIONAL = "們這時國會來對過發問開間無為個與還進動學長見門東車書電話語實現經氣關點給難員頭買賣觀網設視載務業級後於輯當樣種應機圖號歷條際熱萬寫樂標題類雙線處據壓帶歡運達錄鐘傳"

    // Persian has letters Arabic lacks, and its own yeh and kaf. Arabic has teh marbuta, hamza carriers and "al-".
    private fun persianSigns(text: String) = text.count { it in "پچژگیک" }

    private fun arabicSigns(text: String) =
        text.count { it in "ةأإؤيك" } + text.split(' ').count { it.length > 3 && it.startsWith("ال") }

    /** The language a block's own letters suggest, or without any such letter the screen's. */
    private fun arabicOrPersian(text: String, persianScreen: Boolean): List<String> {
        val persian = persianSigns(text)
        val arabic = arabicSigns(text)
        return listOf(if (persian > arabic || persian == arabic && persianScreen) "fa" else "ar")
    }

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
