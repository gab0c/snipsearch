package com.snipsearch.extraction.ocr

import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.PixelRegion
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class RightToLeftLineTest {
    /** Assembles words given as they appear, left to right, each 100 px wide. */
    private fun assemble(vararg visual: String): OcrLine = RightToLeftLine.assemble(
        visual.mapIndexed { i, text -> RightToLeftLine.VisualWord(text, PixelRegion(100 * i, 0, 100 * i + 80, 40)) },
    )!!

    private fun OcrLine.positions() = words.associate { text.substring(it.characters) to it.bounds.left / 100 }

    @Test
    fun ordersArabicWordsFromTheRightAndKeepsTheirBoxes() {
        val line = assemble("مصر".flip(), "عاصمة".flip(), "القاهرة".flip())
        assertEquals("القاهرة عاصمة مصر", line.text)
        assertEquals(mapOf("القاهرة" to 2, "عاصمة" to 1, "مصر" to 0), line.positions())
    }

    @Test
    fun keepsNumbersAndLatinRunsReadableInsideRightToLeftText() {
        assertEquals("سنة 969 على", assemble("على".flip(), "969", "سنة".flip()).text)
        val line = assemble("בזמיין".flip(), "Google", "Play", "בחנות".flip())
        assertEquals("בחנות Google Play בזמיין", line.text)
        assertEquals(mapOf("בחנות" to 3, "Google" to 1, "Play" to 2, "בזמיין" to 0), line.positions())
    }

    @Test
    fun mirrorsBracketsAndMovesPunctuationToTheEnd() {
        // Arabic shows a percent sign to the left of its number, Hebrew to the right.
        assertEquals("(خصم 20%)", assemble("(%20", "خصم".flip() + ")").text)
        assertEquals("(הנחה 20%)", assemble("(20%", "הנחה".flip() + ")").text)
        assertEquals("مصر.", assemble("." + "مصر".flip()).text)
        assertEquals("שלום, עולם!", assemble("!" + "עולם".flip(), "," + "שלום".flip()).text)
    }

    @Test
    fun anArabicNameInAnEnglishLineStaysInPlace() {
        assertEquals("Cairo (القاهرة) is large", assemble("Cairo", "(" + "القاهرة".flip() + ")", "is", "large").text)
    }

    @Test
    fun persianScreensGetPersianLettersAndArabicOnesStayArabic() {
        fun normalize(vararg text: String) = RightToLeftLine.normalizePersian(text.map { OcrLine(it, emptyList()) }).map { it.text }
        assertEquals(listOf("یکی از بزرگترین شهرها", "کتاب من"), normalize("يكى از بزرگترين شهرها", "كتاب من"))
        assertEquals(listOf("تهران و پارس ۱۴۰۱"), normalize("تهران و پارس ١٤٠١"))
        assertEquals(listOf("كتاب في المدينة"), normalize("كتاب في المدينة"))
        assertEquals(listOf("Plain English"), normalize("Plain English"))
    }

    /** The characters of a right-to-left word as they appear, left to right. */
    private fun String.flip() = reversed()
}
