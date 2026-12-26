package com.snipsearch.translation.ondevice

/**
 * Puts a sentence's own numbers back when a model changes a digit: Mozilla's Japanese model turns "3776.12 m" into
 * "37766.12 m" in one sentence and not in another. Only a long number one digit away from one that went missing is
 * replaced, as numbers also change for good reasons: 200万 is 2 million, and 13:30 is 1:30 pm.
 */
internal object TranslatedNumbers {
    private const val MIN_DIGITS = 4

    /** Digits with separators between them. A space separates only groups of three. */
    private val NUMBER = Regex("""\p{Nd}+(?:[.,:٫٬\u00A0\u202F]\p{Nd}+| \p{Nd}{3}(?!\p{Nd}))*""")

    /** Languages that write 3.776,12 for 3,776.12. */
    private val DECIMAL_COMMA =
        "de fr es it pt nl pl cs sv tr ca da et fi hu id lt lv ro sk sl vi ru uk bg el".split(' ').toSet()

    private class Number(val range: IntRange, val text: String) {
        val digits = text.filter(Char::isDigit)
        val separators = text.filterNot(Char::isDigit)
        val time get() = ':' in text
    }

    fun restore(source: String, translated: String, from: String, to: String): String {
        val original = numbers(source).filter { !it.time && it.digits.length >= MIN_DIGITS }
        if (original.isEmpty()) return translated
        val written = numbers(translated)
        val lost = original.filter { number -> written.none { it.digits == number.digits } }
        val out = StringBuilder(translated)
        for (number in written.asReversed()) {
            val same = original.firstOrNull { it.digits == number.digits }
            val right = when {
                number.time -> null
                // 1.299,95 as 1,299,95
                same != null -> same.takeIf { it.separators.toSet().size > 1 && number.separators.length > 1 && number.separators.toSet().size == 1 }
                else -> lost.filter { oneDigitOff(it.digits, number.digits) }.distinctBy { it.digits }.singleOrNull()
            } ?: continue
            out.replace(number.range.first, number.range.last + 1, right.write(from, to))
        }
        return out.toString()
    }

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

    private fun Number.write(from: String, to: String): String {
        if ((from in DECIMAL_COMMA) == (to in DECIMAL_COMMA)) return text
        return text.map { if (it == '.') ',' else if (it == ',') '.' else it }.joinToString("")
    }

    /** One digit added, dropped or changed, but not a zero at the end, which a unit such as "thousand" explains. */
    private fun oneDigitOff(a: String, b: String): Boolean {
        if (a.trimEnd('0') == b.trimEnd('0')) return false
        val (long, short) = if (a.length >= b.length) a to b else b to a
        val start = long.zip(short).takeWhile { (x, y) -> x == y }.size
        return when (long.length - short.length) {
            0 -> long.substring(start + 1) == short.substring(start + 1)
            1 -> long.substring(start + 1) == short.substring(start)
            else -> false
        }
    }
}
