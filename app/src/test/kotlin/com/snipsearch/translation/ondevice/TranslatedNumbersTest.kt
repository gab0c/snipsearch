package com.snipsearch.translation.ondevice

import org.junit.Assert.assertEquals
import org.junit.Test

class TranslatedNumbersTest {
    private fun restore(source: String, translated: String, from: String = "ja", to: String = "en") =
        TranslatedNumbers.restore(source, translated, from, to)

    @Test
    fun repairsTheOneMeasurementWhoseDigitChanged() {
        // Real output of Mozilla's Japanese model.
        assertEquals(
            "The altitude is 3775.56 m[Note 3], and the highest point is 3776.12 m[Note 4]",
            restore(
                "標高は3775.56 m[注釈 3]、最高地点は3776.12 m[注釈 4]",
                "The altitude is 3775.56 m[Note 3], and the highest point is 37766.12 m[Note 4]",
            ),
        )
        assertEquals("3.776,12 m", restore("3,776.12 m", "3.766,12 m", "en", "de"))
        assertEquals("1776.5 m", restore("١٧٧٦٫٥ م", "1775.5 m", "ar", "en"))
    }

    @Test
    fun leavesEveryOtherNumberToTheModel() {
        for ((source, translated) in listOf(
            "2024年に224人" to "224 people in 2023",
            "1707年に噴火" to "in 1706",
            "11,000～22,500米ドル" to "between \$11,000 and \$2,500",
            "1万2345人" to "12,345 people",
            "一万2345.6円" to "12,345.6 yen",
            "1万2345.6円" to "12,345.6 yen",
            "1億2345.6万円" to "123.456 million yen",
            "高さ3776.12 mと3767.12 m" to "3777.12 m and 3768.12 m high",  // two missing
            "3776.12 mで37人" to "37766.12 m, 38 people",  // two missing
            "3776.12 m" to "37766.1 m",  // other decimals
            "13.30 Uhr" to "1.30 pm",
            "am 07.10.2026" to "on 7.10.2026",
            "Version 113.1.4" to "version 13.1.4",
            "200万人" to "2 million people",
        )) assertEquals(translated, restore(source, translated))
    }
}
