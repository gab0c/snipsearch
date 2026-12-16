package com.snipsearch.translation.ondevice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextSegmentationTest {
    @Test
    fun splitsSentencesAtTerminatorsFollowedByASentenceStart() {
        assertEquals(
            listOf("Open settings.", "Choose a language!", "Done?", "Yes."),
            SentenceSplitter.split("Open settings.  Choose a language! Done? Yes."),
        )
        assertEquals(listOf("„Fertig.“", "Weiter geht's."), SentenceSplitter.split("„Fertig.“ Weiter geht's."))
        assertEquals(listOf("Version 2.", "3 changes ahead…", "Really."), SentenceSplitter.split("Version 2. 3 changes ahead… Really."))
    }

    @Test
    fun keepsAbbreviationsInitialsDecimalsAndLowercaseContinuations() {
        assertEquals(listOf("Dr. Smith met J. R. Doe, e.g. at 3.14 p.m. today."), SentenceSplitter.split("Dr. Smith met J. R. Doe, e.g. at 3.14 p.m. today."))
        assertEquals(listOf("Das ist z.B. gut."), SentenceSplitter.split("Das ist z.B. gut."))
        assertEquals(listOf("Wait... and then"), SentenceSplitter.split("Wait... and then"))
    }

    @Test
    fun splitsCjkWithoutSpaces() {
        assertEquals(listOf("今日は晴れ。", "「行こう！」", "はい"), SentenceSplitter.split("今日は晴れ。「行こう！」はい"))
    }

    @Test
    fun dropsBlankPieces() {
        assertEquals(emptyList<String>(), SentenceSplitter.split("   "))
        assertEquals(listOf("One."), SentenceSplitter.split("  One.  "))
    }

    @Test
    fun guessesTheSourceByScriptThenByFunctionWords() {
        val packs = setOf("de", "ru", "ja", "en")
        assertEquals("ru", SourceLanguageGuess.guess(listOf("Настройки приватности"), packs))
        assertEquals("ja", SourceLanguageGuess.guess(listOf("設定を開いてください"), packs))
        assertEquals("de", SourceLanguageGuess.guess(listOf("Die Einstellungen sind nicht verfügbar und das ist gut"), packs))
        assertEquals("en", SourceLanguageGuess.guess(listOf("The settings are not available for this account"), packs))
        assertEquals("de", SourceLanguageGuess.guess(listOf("Einstellungen"), setOf("de")))
        assertNull(SourceLanguageGuess.guess(listOf("Настройки"), setOf("de", "en")))
        assertNull(SourceLanguageGuess.guess(listOf("text"), emptySet()))
    }
}
