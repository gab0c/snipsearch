package com.snipsearch.translation.ondevice

/**
 * Puts a sentence's own numbers back when a model changes a digit: Mozilla's Japanese model turns "3776.12 m" into
 * "37766.12 m" in one sentence and not in another. Only a long number one digit away from one that went missing is
 * replaced, as numbers also change for good reasons: 1万2345 is 12,345, and 13.30 is 1.30 pm. Whenever there is such a
 * reason, or the number could be a date, a time or a version, the model's stays.
 */
internal object TranslatedNumbers {
    private const val MIN_DIGITS = 4

    /** Digits with separators between them. A space separates only groups of three. */
    private val NUMBER = Regex("""\p{Nd}+(?:[.,:٫٬\u00A0\u202F]\p{Nd}+| \p{Nd}{3}(?!\p{Nd}))*""")

    /** A whole number, a grouped one or a decimal: not a date, a version or a time such as 13.30. */
    private val PLAIN = Regex("""\d+|\d+[.,]\d+|\d{1,3}(?:([.,\u00A0\u202F ])\d{3})(?:\1\d{3})*(?:[.,]\d+)?""")
    private val CLOCK = Regex("""[0-2]?\d\.[0-5]\d""")

    /** Words that multiply the number beside them, so its digits may move into another number. */
    private const val MAGNITUDE = "[十百千万萬億亿兆십백천만억조]|(?:thousand|million|billion|trillion|lakh|crore|tausend|mio|mrd|million\\p{L}*|" +
        "milliard\\p{L}*|mil|mille|mila|mill\\p{L}*|mld|mln|tys|tis|тыс\\p{L}*|млн|млрд|миллион\\p{L}*|миллиард\\p{L}*|тис|bin|milyon|milyar|" +
        "ribu|juta|ribuan|miliar|nghìn|ngàn|triệu|tỷ|हज़ार|हजार|लाख|करोड़|करोड़|พัน|หมื่น|แสน|ล้าน|ألف|آلاف|مليون|مليار|هزار|میلیون|میلیارد|אלף|מיליון|χιλ\\p{L}*|εκατ\\p{L}*)(?![\\p{L}\\p{M}])"
    private val MAGNITUDE_AFTER = Regex("^[\\s\\u00A0]?(?:$MAGNITUDE)", RegexOption.IGNORE_CASE)
    private val MAGNITUDE_BEFORE = Regex("(?<!\\p{L})(?:$MAGNITUDE)\\.?[\\s\\u00A0]?$|[十百千万萬億亿兆십백천만억조][\\s\\u00A0]?$", RegexOption.IGNORE_CASE)

    /** Languages that write 3.776,12 for 3,776.12. */
    private val DECIMAL_COMMA =
        "de fr es it pt nl pl cs sv tr ca da et fi hu id lt lv ro sk sl vi ru uk bg el".split(' ').toSet()

    private class Number(val range: IntRange, val text: String) {
        val digits = text.filter(Char::isDigit)
        val separators = text.filterNot(Char::isDigit)
    }

    fun restore(source: String, translated: String, from: String, to: String): String {
        val all = numbers(source)
        val original = all.filter { it.digits.length >= MIN_DIGITS && it.text.matches(PLAIN) && !it.text.matches(CLOCK) && !scaled(source, it) }
        if (original.isEmpty()) return translated
        val written = numbers(translated)
        val lost = original.filter { number -> written.none { it.digits == number.digits } }
        // Two numbers of the source may have become one.
        val joined = all.zipWithNext { a, b -> listOf(a.digits + b.digits, b.digits + a.digits) }.flatten()
        val out = StringBuilder(translated)
        for (number in written.asReversed()) {
            val same = original.firstOrNull { it.digits == number.digits }
            val right = when {
                !number.text.matches(PLAIN) && same == null || scaled(translated, number) || number.digits in joined -> null
                // 1.299,95 as 1,299,95
                same != null -> same.takeIf { it.separators.toSet().size > 1 && number.separators.length > 1 && number.separators.toSet().size == 1 }
                else -> lost.filter { oneDigitOff(it.digits, number.digits) }.distinctBy { it.digits }.singleOrNull()
            } ?: continue
            out.replace(number.range.first, number.range.last + 1, right.write(from, to))
        }
        return out.toString()
    }

    private fun scaled(text: String, number: Number) =
        MAGNITUDE_AFTER.containsMatchIn(text.substring(number.range.last + 1)) || MAGNITUDE_BEFORE.containsMatchIn(text.substring(0, number.range.first))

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

    /** One digit added, dropped or changed, but not a zero at either end, which a unit or a style explains. */
    private fun oneDigitOff(a: String, b: String): Boolean {
        if (a.trim('0') == b.trim('0')) return false
        val (long, short) = if (a.length >= b.length) a to b else b to a
        val start = long.zip(short).takeWhile { (x, y) -> x == y }.size
        return when (long.length - short.length) {
            0 -> long.substring(start + 1) == short.substring(start + 1)
            1 -> long.substring(start + 1) == short.substring(start)
            else -> false
        }
    }
}
