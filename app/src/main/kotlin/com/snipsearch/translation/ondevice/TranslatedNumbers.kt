package com.snipsearch.translation.ondevice

/**
 * Puts a measurement back when a model changes one of its digits: Mozilla's Japanese model turns "3776.12 m" into
 * "37766.12 m" in one sentence and not in another. A wrong repair is worse than none, so this one is narrow: exactly
 * one number of the sentence is missing from its translation, exactly one there is new, both have the same decimals,
 * and the whole parts, of three digits or more, are one digit apart.
 */
internal object TranslatedNumbers {
    /** Digits with separators between them. A space separates only groups of three. */
    private val NUMBER = Regex("""\p{Nd}+(?:[.,:٫٬\u00A0\u202F]\p{Nd}+| \p{Nd}{3}(?!\p{Nd}))*""")

    /** One or two decimals: three could be a group of thousands. */
    private val DECIMAL = Regex("""(\d{3,}|\d{1,3}(?:[.,\u00A0\u202F ]\d{3})+)[.,](\d{1,2})""")

    /** 1万2345.6 is 12,345.6. */
    private val MULTIPLIED = Regex("""[一二三四五六七八九十百千万萬億亿兆십백천만억조]\s?$|(?:thousand|million|billion|lakh|crore|हज़ार|हजार|लाख|करोड़|करोड़)\s$""")

    /** Languages that write 3.776,12 for 3,776.12. */
    private val DECIMAL_COMMA =
        "de fr es it pt nl pl cs sv tr ca da et fi hu id lt lv ro sk sl vi ru uk bg el".split(' ').toSet()

    private class Number(val range: IntRange, val text: String) {
        val digits = text.filter(Char::isDigit)
        val decimals = DECIMAL.matchEntire(text)?.groupValues?.get(2)
        val whole = digits.dropLast(decimals?.length ?: 0)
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
        if (right.decimals == null || right.decimals != wrong.decimals || !oneDigitOff(right.whole, wrong.whole)) return translated
        if (MULTIPLIED.containsMatchIn(source.substring(0, right.range.first))) return translated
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
        Number(match.range, plain.joinToString(""))
    }.toList()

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
