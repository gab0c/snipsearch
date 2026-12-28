package com.snipsearch.translation.ondevice

/**
 * Puts a measurement back when a model changes one of its digits: Mozilla's Japanese model turns "3776.12 m" into
 * "37766.12 m" in one sentence and not in another. A wrong repair is worse than none, so the sentence and its
 * translation have to differ in exactly one number, and the same unit has to follow it in both: "1,200.0億円" may well
 * be "120.0 billion yen", but the same unit means the same number.
 */
internal object TranslatedNumbers {
    /** Digits with separators between them. A space separates only groups of three. */
    private val NUMBER = Regex("""\p{Nd}+(?:[.,:٫٬\u00A0\u202F]\p{Nd}+| \p{Nd}{3}(?!\p{Nd}))*""")

    /** Units every language writes the same. */
    private val UNITS = listOf("km/h", "kWh", "kW", "km", "kg", "mm", "cm", "mg", "ml", "MB", "GB", "°C", "°F", "m", "g", "l", "%")

    /** Joins the number after it: 1万2345 km is 12,345 km. */
    private const val MULTIPLIERS = "十百千万萬億亿兆십백천만억조"

    /** Languages that write 3.776,12 for 3,776.12. */
    private val DECIMAL_COMMA =
        "de fr es it pt nl pl cs sv tr ca da et fi hu id lt lv ro sk sl vi ru uk bg el".split(' ').toSet()

    private class Number(val range: IntRange, val text: String, val unit: String?) {
        val digits = text.filter(Char::isDigit)
    }

    fun restore(source: String, translated: String, from: String, to: String): String {
        val written = numbers(translated).toMutableList()
        val missing = numbers(source).filterNot { number ->
            val match = written.indexOfFirst { it.digits == number.digits }
            if (match >= 0) written.removeAt(match)
            match >= 0
        }
        val right = missing.singleOrNull() ?: return translated
        val wrong = written.singleOrNull() ?: return translated
        if (right.unit == null || right.unit != wrong.unit || !oneDigitOff(right.digits, wrong.digits)) return translated
        if (source.substring(0, right.range.first).trimEnd().lastOrNull()?.let(MULTIPLIERS::contains) == true) return translated
        val text = if ((from in DECIMAL_COMMA) == (to in DECIMAL_COMMA)) right.text else right.text.map { SWAPPED[it] ?: it }.joinToString("")
        return translated.replaceRange(wrong.range, text)
    }

    private val SWAPPED = mapOf('.' to ',', ',' to '.')

    private fun numbers(text: String) = NUMBER.findAll(text).map { match ->
        val plain = match.value.map { c ->
            when {
                c.isDigit() -> '0' + Character.digit(c, 10)
                c == '٫' -> '.'
                c == '٬' -> ','
                else -> c
            }
        }
        Number(match.range, plain.joinToString(""), unitAt(text, match.range.last + 1))
    }.toList()

    /** The unit right after a number, with at most one space between. Not the start of "million", "games", "m²" or "km/s". */
    private fun unitAt(text: String, end: Int): String? {
        val start = if (text.getOrNull(end)?.let { it == ' ' || it == '\u00A0' || it == '\u202F' } == true) end + 1 else end
        val unit = UNITS.firstOrNull { text.startsWith(it, start) } ?: return null
        val next = text.getOrNull(start + unit.length) ?: return unit
        // Japanese, Chinese, Korean and Thai go on without a space: "3776.12mで".
        val goesOn = next in "/^·" || Character.getType(next) == Character.OTHER_NUMBER.toInt() ||
            next.isLetterOrDigit() && Character.UnicodeScript.of(next.code) !in UNSPACED
        return unit.takeUnless { goesOn }
    }

    private val UNSPACED = setOf(
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.HANGUL, Character.UnicodeScript.THAI,
    )

    private fun oneDigitOff(a: String, b: String): Boolean {
        val (long, short) = if (a.length >= b.length) a to b else b to a
        val start = long.zip(short).takeWhile { (x, y) -> x == y }.size
        return when (long.length - short.length) {
            0 -> long.substring(start + 1) == short.substring(start + 1)
            1 -> long.substring(start + 1) == short.substring(start)
            else -> false
        }
    }
}
