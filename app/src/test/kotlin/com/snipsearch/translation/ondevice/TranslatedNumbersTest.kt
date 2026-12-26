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
        assertEquals("1776.5 km", restore("١٧٧٦٫٥ km", "1775.5 km", "ar", "en"))
    }

    @Test
    fun leavesEveryOtherNumberToTheModel() {
        for ((source, translated) in listOf(
            "2024年に224人" to "224 people in 2023",
            "1707年に噴火" to "in 1706",
            "1万2345人" to "12,345 people",
            "1万2345 km" to "12,345 km",
            "一万2345 kmを走る" to "runs 12,345 km",
            "1.2万km" to "12,000 km",
            "売上高は1,200.0億円" to "Revenue was 120.0 billion yen",
            "3776.12 mと3767.12 m" to "3777.12 m and 3768.12 m",  // two missing
            "3776.12 mで37人" to "37766.12 m, 38 people",  // two missing
            // Not the unit, though it starts like one.
            "3776.12 m" to "37766.12 million",
            "3776.12 m" to "37766.12 m²",
            "120.0 km" to "1120.0 km/s",
            "12 g" to "13 games",
            "120.0 m" to "1120.0 mil",
            "am 07.10.2026" to "on 7.10.2026",
            "13.30 Uhr" to "1.30 pm",
        )) assertEquals(translated, restore(source, translated))
    }
}
