package com.snipsearch.extraction.ocr

/**
 * PP-OCRv6 Tiny has no Cyrillic keys. It reads Cyrillic as confident Latin look-alikes mixed with digits
 * and symbols: "Настройки" becomes "HacTpoÑkn", "Добавить" becomes "Ao6aBITb". These checks choose the
 * lines worth reading again with the Cyrillic recognizer, and keep its reading only when it is Cyrillic.
 * Ordinary Latin text rarely looks like that, so Latin screens never pay for the second recognizer.
 */
internal object CyrillicReading {
    /** Share of a screen's lines with letters that must look garbled before every such line is read again. */
    private const val SCREEN_SHARE = 0.3

    /**
     * Lines to read again: each garbled line, or every line with letters once enough of the screen is garbled.
     * Nothing is read again unless some line has at least two garbled words: one camel-case brand such as
     * "YouTube" is not enough to pay for the second recognizer.
     */
    fun candidates(lines: List<String?>): List<Int> {
        val lettered = lines.indices.filter { index -> lines[index]?.any(Char::isLetter) == true }
        val garbled = lettered.filter { index -> looksMisread(lines[index]!!) }
        if (garbled.none { index -> lines[index]!!.split(' ').count(::garbledWord) >= 2 }) return emptyList()
        return if (garbled.size >= SCREEN_SHARE * lettered.size) lettered else garbled
    }

    /** Whether Tiny's reading of a line looks like Cyrillic read as Latin. */
    fun looksMisread(text: String): Boolean = text.split(' ').any(::garbledWord)

    /** Whether the Cyrillic recognizer's reading is mostly Cyrillic letters, rather than a Latin line it also reads. */
    fun accept(text: String): Boolean {
        var letters = 0
        var cyrillic = 0
        for (char in text) {
            if (!char.isLetter()) continue
            letters++
            if (char in 'Ѐ'..'ӿ') cyrillic++
        }
        return letters > 0 && 2 * cyrillic >= letters
    }

    /**
     * The Cyrillic recognizer also knows Latin and sometimes mixes scripts inside a word: "Мoсkва", "Tест",
     * "іPhоnе". Each word that mixes them takes the script of its letters that have no look-alike in the other
     * ("в", "т" or "h", "n"), or else the script of most of its letters. Characters map one to one, so word
     * ranges stay valid.
     */
    fun unmixScripts(text: String): String {
        val out = lookAlikeWordsToCyrillic(text).toCharArray()
        var start = 0
        while (start < out.size) {
            if (!out[start].isLetter()) { start++; continue }
            var end = start
            while (end < out.size && out[end].isLetter()) end++
            unmixWord(out, start, end)
            start = end
        }
        return String(out)
    }

    /**
     * Large serif headings can come back as Latin look-alikes from both recognizers: "MocKBa" for "Москва".
     * A word that looks misread and is made only of letters with Cyrillic look-alikes becomes Cyrillic. A capital
     * after a lowercase letter is a lowercase к, в, н, т or м, which look like small capitals.
     */
    private fun lookAlikeWordsToCyrillic(text: String): String = text.split(' ').joinToString(" ") { word ->
        val letters = word.filter(Char::isLetter)
        if (letters.isEmpty() || !garbledWord(word) || letters.any { it !in LATIN_TO_CYRILLIC && it !in 'Ѐ'..'ӿ' }) {
            word
        } else {
            var seenLower = false
            word.map { char ->
                val cyrillic = LATIN_TO_CYRILLIC[char] ?: char
                val mapped = if (char.isUpperCase() && seenLower) cyrillic.lowercaseChar() else cyrillic
                if (!char.isLetter()) seenLower = false else if (char.isLowerCase()) seenLower = true
                mapped
            }.joinToString("")
        }
    }

    private fun unmixWord(chars: CharArray, start: Int, end: Int) {
        var latin = 0
        var cyrillic = 0
        var distinctLatin = false
        var distinctCyrillic = false
        for (i in start until end) {
            val char = chars[i]
            if (char in 'Ѐ'..'ӿ') {
                cyrillic++
                if (char !in CYRILLIC_TO_LATIN) distinctCyrillic = true
            } else if (char in 'A'..'Z' || char in 'a'..'z') {
                latin++
                if (char !in LATIN_TO_CYRILLIC) distinctLatin = true
            }
        }
        if (latin == 0 || cyrillic == 0) return
        val toCyrillic = when {
            distinctCyrillic != distinctLatin -> distinctCyrillic
            else -> cyrillic >= latin
        }
        val map = if (toCyrillic) LATIN_TO_CYRILLIC else CYRILLIC_TO_LATIN
        for (i in start until end) map[chars[i]]?.let { chars[i] = it }
    }

    private val CYRILLIC_TO_LATIN = "АAВBСCЕEНHКKМMОOРPТTХXУYаaсcеeоoрpхxуyкkІIіiЈJјjЅSѕs"
        .chunked(2).associate { it[0] to it[1] }
    // Latin i, j and s stay Latin: Russian has no і, ј or ѕ.
    private val LATIN_TO_CYRILLIC = CYRILLIC_TO_LATIN.entries
        .filter { it.value !in "IiJjSs" }.associate { (cyrillic, latin) -> latin to cyrillic }

    private const val LOOK_ALIKE_SYMBOLS = "∏∃∈「」∩∪"
    private const val LOOK_ALIKE_DIGITS = "034568"
    private const val LATIN_ONLY = "dfgjqszDFGJLQSZ"
    private val UNIT_SUFFIX = Regex("\\d+(st|nd|rd|th|s|px|em|pt|dp|mm|cm|km|m|kg|g|ml|am|pm|k|K|G|D|x|p|MB|GB|KB|kB|ms|h|min)")

    private fun garbledWord(raw: String): Boolean {
        val word = raw.trim { !it.isLetterOrDigit() && it !in LOOK_ALIKE_SYMBOLS }
        if (word.length < 2) return false
        if (word.any { it in LOOK_ALIKE_SYMBOLS }) return true
        // A capital after a lowercase letter of the same part: "HacTpoÑkn", "MockBa", but not "Add-on-Updates".
        // Letters Tiny never uses for Cyrillic mark camel-case code and names instead: "runInference", "StrongBox".
        var seenLower = false
        var camel = false
        for (char in word) {
            when {
                !char.isLetter() -> seenLower = false
                char.isUpperCase() && seenLower -> camel = true
                char.isLowerCase() -> seenLower = true
            }
        }
        if (camel && word.none { it in LATIN_ONLY }) return true
        // A digit standing in for a letter: "Ao6aBITb", "B060AHaa", or a short "3a" (за), but not "1980er".
        if (word.count(Char::isLetter) < 2 || UNIT_SUFFIX.matches(word)) return false
        return word.indices.any { i ->
            val before = word.getOrNull(i - 1)?.isLetter() == true
            val after = word.getOrNull(i + 1)?.isLetter() == true
            word[i] in LOOK_ALIKE_DIGITS && (
                (before && after) || (i == 0 && after && word.length <= 4 && word.drop(1).none(Char::isDigit))
            )
        }
    }
}
