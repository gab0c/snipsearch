package com.snipsearch.translation.ondevice

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        fun guess(text: String, candidates: Set<String> = packs) = SourceLanguageGuess.guessEach(listOf(text), candidates).single()
        assertEquals("ru", guess("Настройки приватности"))
        assertEquals("ja", guess("設定を開いてください"))
        assertEquals("de", guess("Die Einstellungen sind nicht verfügbar und das ist gut"))
        assertEquals("en", guess("The settings are not available for this account"))
        assertEquals("de", guess("Einstellungen", setOf("de")))
        assertEquals("el", guess("Ρυθμίσεις απορρήτου", setOf("el", "en")))
        assertEquals(SourceLanguageGuess.UNKNOWN, guess("Настройки", setOf("de", "en")))
        assertNull(guess("text", emptySet()))
    }

    @Test
    fun guessesEachBlockOfAMixedScreenOnItsOwn() {
        val packs = setOf("zh", "de", "en")
        // Mostly English UI around Chinese song titles, as on a music app.
        assertEquals(
            listOf("en", "zh", "en", "zh", null),
            SourceLanguageGuess.guessEach(listOf("Top songs", "认真你就输了", "Play all", "你怎么知道", "2026 · 255"), packs),
        )
        // Short labels follow the screen's language, or their own telling letters.
        assertEquals(
            listOf("de", "de", "de"),
            SourceLanguageGuess.guessEach(listOf("Die Einstellungen sind nicht verfügbar", "Konto", "Größe"), packs),
        )
        assertEquals("de", SourceLanguageGuess.guessEach(listOf("Play all", "Straße"), packs)[1])
        // A Spanish phrasebook for Chinese, in capitals: pinyin and Chinese mixed into Spanish lines.
        val phrasebook = listOf(
            "FRASES EN “CHINO BASICO”", "CHINO — (PRONUNCIACIÓN) — ESPAÑOL", "你好 (NǏ HǍO) –HOLA",
            "谢谢 (XIÈ XIE) – GRACIAS", "不客气 (BÚ KÈ QI) – DE NADA", "对不起 (DUÌ BU QǏ) – LO SIENTO",
            "没关系 (MÉI GUĀN XI) – NO HAY PROBLEMA", "晚上好 (WǍN SHÀNG HǍO) BUENAS NOCHES",
        )
        for (installed in listOf(setOf("es", "en"), setOf("es", "zh", "de", "fr", "it", "pt", "nl", "tr", "en"))) {
            assertEquals("$installed", List(phrasebook.size) { "es" }, SourceLanguageGuess.guessEach(phrasebook, installed))
        }
        // Kanji without kana are Japanese when the screen has kana elsewhere.
        assertEquals(listOf("ja", "ja"), SourceLanguageGuess.guessEach(listOf("設定", "開いてください"), setOf("ja", "zh", "en")))
    }

    @Test
    fun tellsTraditionalFromSimplifiedChineseByTheirDifferentForms() {
        val both = setOf("zh", "zh_hant", "en")
        assertEquals(
            listOf("zh_hant", "zh", "zh"),
            SourceLanguageGuess.guessEach(listOf("這個應用程式需要存取你的相機", "这个应用程序需要访问你的相机", "你好"), both),
        )
        // A Latin user name doesn't outweigh the Chinese around it.
        assertEquals("zh_hant", SourceLanguageGuess.guessEach(listOf("Nostalgiacn 最後編輯於 8天前"), both).single())
        assertEquals("en", SourceLanguageGuess.guessEach(listOf("Download the 设置 file"), both).single())
        // A block with no telling characters follows the screen.
        assertEquals(listOf("zh_hant", "zh_hant"), SourceLanguageGuess.guessEach(listOf("這個應用程式", "你好"), both))
        // With one Chinese pack installed, every Chinese block goes to it.
        assertEquals("zh", SourceLanguageGuess.guessEach(listOf("這個應用程式"), setOf("zh", "en")).single())
        assertEquals("zh_hant", SourceLanguageGuess.guessEach(listOf("这个应用程序"), setOf("zh_hant", "en")).single())
    }

    @Test
    fun countsOnlyTraditionalFormsTheOcrCanRead() {
        // The OCR reads a Traditional character missing from its dictionary as the Simplified one, which would
        // count against Traditional.
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
        val dictionary = assets.resolve("ocr/ppocrv6_tiny_keys.txt").readLines().toSet()
        val traditional = SourceLanguageGuess.TRADITIONAL
        val simplified = SourceLanguageGuess.SIMPLIFIED
        assertEquals(simplified.length, traditional.length)
        for (c in traditional + simplified) assertTrue("$c", c.toString() in dictionary)
        assertTrue(traditional.toSet().intersect(simplified.toSet()).isEmpty())
    }
}
