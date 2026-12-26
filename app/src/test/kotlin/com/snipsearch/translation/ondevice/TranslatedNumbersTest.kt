package com.snipsearch.translation.ondevice

import org.junit.Assert.assertEquals
import org.junit.Test

class TranslatedNumbersTest {
    private fun restore(source: String, translated: String, from: String = "ja", to: String = "en") =
        TranslatedNumbers.restore(source, translated, from, to)

    @Test
    fun repairsADigitTheModelAddedDroppedOrChanged() {
        // Real output of Mozilla's Japanese model.
        assertEquals(
            "The altitude is 3775.56 m, and the highest point is 3776.12 m[Note 4]",
            restore("標高は3775.56 m、最高地点は3776.12 m[注釈 4]", "The altitude is 3775.56 m, and the highest point is 37766.12 m[Note 4]"),
        )
        assertEquals("between \$11,000 and \$22,500", restore("11,000～22,500米ドル", "between \$11,000 and \$2,500"))
        assertEquals("Europe is 23,764 km2", restore("ヨーロッパが23,764 km2", "Europe is 23,7664 km2"))
        assertEquals("in 1707", restore("1707年に噴火", "in 1706"))
    }

    @Test
    fun writesARestoredNumberTheTargetsWay() {
        assertEquals("2,962.06 m", restore("2.962,06 m", "2,962.6 m", "de", "en"))
        assertEquals("3.776,12 m", restore("3,776.12 m", "3776,2 m", "en", "de"))
        assertEquals("1,299.95 €", restore("1.299,95 €", "1,299,95 €", "de", "en"))
        assertEquals("in 1990", restore("عام ١٩٩٠", "in 1980", "ar", "en"))
    }

    @Test
    fun leavesNumbersThatChangeForAGoodReason() {
        for ((source, translated) in listOf(
            "200万人" to "2 million people",
            "13:30に開始" to "starts at 1:30 pm",
            "午後11時35分" to "at 1135 pm",
            "10万4500バレル" to "10,4500 barrels",
            "1万2345人" to "12,345 people",
            "1億2345万円" to "123.45 million yen",
            "1234万人" to "12.4 million people",
            "1 lakh 2345" to "12,345",
            "2345と1" to "12345",
            "13.30 Uhr" to "1.30 pm",
            "am 07.10.2026" to "on 7.10.2026",
            "Version 13.1.42" to "version 13.1.4",
            "2,000人" to "200 people or more",
            "12月25日" to "December 25",
            "1990と1998" to "1996",  // one digit from both
            "3人" to "in 2026",
        )) assertEquals(translated, restore(source, translated))
    }
}
