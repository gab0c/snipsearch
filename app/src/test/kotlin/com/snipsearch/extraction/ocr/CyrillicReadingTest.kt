package com.snipsearch.extraction.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CyrillicReadingTest {
    // Tiny's readings of rendered Cyrillic lines; the source text follows each.
    private val misreadCyrillic = listOf(
        "HacTpoÑkn V KOHpnAeHuvabHOCTb", // Настройки и конфиденциальность
        "Ao6aBITb B Kop3VHy", // Добавить в корзину
        "BaW 3aka3 6bln ycneWHo OTnpaBneH", // Ваш заказ был успешно отправлен
        "MockBa — CTonVua PoccuV", // Москва — столица России
        "∏onck no caňTy", // Поиск по сайту
        "TecT", // Тест
        "HanaWTyBaHHA KOHcpiAeHuičHOCTi", // Налаштування конфіденційності
        "Cocbua e cToNVuaTa Ha 5brapuA", // София е столицата на България
        "Ka3akCTaH Pecny6nIkacbl", // Қазақстан Республикасы
    )

    // Tiny's correct readings of Latin-script lines, including hyphenated compounds, units and acronyms.
    private val latin = listOf(
        "Settings and privacy controls",
        "COCA-COLA",
        "HOME ABOUT CONTACT",
        "Website-Adressen",
        "Die Überprüfung der Sicherheit von Add-on-Updates ist deaktiviert.",
        "Picture-in-Picture",
        "In den 1980er Jahren arbeitete",
        "confusingly, 36mm in width",
        "Größe und Gewicht prüfen",
        "Où est la bibliothèque ?",
        "4K 60fps, 5G and 2nd place",
        "Paramètres de confidentialité",
        "fun runInference(width: Int, height: Int): Int {",
        "return detectAndRefine(steps, limit)",
        "CopyFrame DetectMap WordRefine EntityScan",
        "StrongBox isolates credential keys",
    )

    @Test
    fun flagsTinysReadingsOfCyrillicButNotOrdinaryLatinText() {
        for (line in misreadCyrillic) assertTrue(line, CyrillicReading.looksMisread(line))
        for (line in latin) assertFalse(line, CyrillicReading.looksMisread(line))
    }

    @Test
    fun rereadsOnlyGarbledLinesUntilMostOfTheScreenLooksCyrillic() {
        // One Russian line on an English screen: only that line.
        val english = listOf("Settings and privacy controls", "MockBa — CTonVua PoccuV", null, "Add to cart", "Sign in", "Help")
        assertEquals(listOf(1), CyrillicReading.candidates(english))
        // A Russian screen: every line with letters, including the all-caps heading Tiny reads as plain Latin.
        val russian = listOf("HacTpoÑkn V KOHpnAeHuvabHOCTb", "NCTOPNA", "Ao6aBITb B Kop3VHy", "1147", "Main page")
        assertEquals(listOf(0, 1, 2, 4), CyrillicReading.candidates(russian))
        // A Latin screen never opens the Cyrillic recognizer, even with camel-case brands on every line.
        assertEquals(emptyList<Int>(), CyrillicReading.candidates(latin))
        assertEquals(emptyList<Int>(), CyrillicReading.candidates(listOf("Watch on YouTube", "Pay with PayPal", "iPhone")))
    }

    @Test
    fun keepsTheCyrillicReadingOnlyWhenMostLettersAreCyrillic() {
        assertTrue(CyrillicReading.accept("Москва — столица России"))
        assertTrue(CyrillicReading.accept("Смартфон iPhone и ноутбук"))
        assertTrue(CyrillicReading.accept("Тест"))
        assertFalse(CyrillicReading.accept("Settings and privacy controls"))
        assertFalse(CyrillicReading.accept("Main page   Search   Log in"))
        assertFalse(CyrillicReading.accept("1147"))
    }

    @Test
    fun givesEachMixedWordOneScript() {
        // Readings the Cyrillic recognizer produced for Android's Roboto and Noto Serif.
        assertEquals("Москва", CyrillicReading.unmixScripts("Мoсkва"))
        assertEquals("Москва", CyrillicReading.unmixScripts("Москвa"))
        assertEquals("Тест", CyrillicReading.unmixScripts("Tест"))
        assertEquals("Смартфон iPhone и ноутбук", CyrillicReading.unmixScripts("Смартфон іРhоnе и ноутбук"))
        assertEquals("Москва", CyrillicReading.unmixScripts("Mockвa"))
        // Words in one script, and digits or punctuation between words, are left alone.
        assertEquals("Київ — столиця, USA 2024", CyrillicReading.unmixScripts("Київ — столиця, USA 2024"))
        assertEquals("MOCKBA", CyrillicReading.unmixScripts("MOCKBA"))
        // A heading read as Latin look-alikes in mixed case becomes Cyrillic; camel-case brands stay Latin.
        assertEquals("Москва", CyrillicReading.unmixScripts("MocKBa"))
        assertEquals("Тест", CyrillicReading.unmixScripts("TecT"))
        assertEquals("iPhone YouTube AstroNet", CyrillicReading.unmixScripts("iPhone YouTube AstroNet"))
    }
}
