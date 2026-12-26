package com.snipsearch.ui.overlay

import com.snipsearch.search.TRANSLATION_LANGUAGES
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class LanguageChoicesTest {
    private fun menu(
        from: Boolean, source: String = "auto", target: String = "en", options: List<String> = TRANSLATION_LANGUAGES,
        onScreen: Map<String, Int> = emptyMap(), picked: List<String> = emptyList(), system: List<String> = listOf("en"),
        installed: List<String> = listOf("en"),
    ) = languageMenu(from, source, target, options, onScreen, picked, system, installed)

    @Test fun aHeldSourceOffersTheScreensLanguagesThenEarlierPicksThenDownloads() {
        val found = mapOf("es" to 1, "fr" to 4)
        assertEquals(listOf("fr", "es", "de"), menu(true, onScreen = found, picked = listOf("de", "ja"), installed = listOf("en", "ru")).held)
        // Detect comes first once a source is set by hand. The set source and the target are never offered.
        assertEquals(
            listOf("auto", "es", "ja"),
            menu(true, source = "fr", target = "de", onScreen = found, picked = listOf("fr", "de", "ja")).held,
        )
        // Detect only names a language it found little of. Picking it offers its download.
        assertEquals(listOf("fr", "ru"), menu(true, onScreen = mapOf("fr" to 4), installed = listOf("en", "ru")).held)
        // Nothing likely: only the list is left.
        assertEquals(emptyList<String>(), menu(true).held)
    }

    @Test fun aHeldTargetOffersEarlierPicksThenThePhonesLanguagesThenEnglish() {
        assertEquals(listOf("de", "fr", "en"), menu(false, target = "ja", picked = listOf("ja", "de"), system = listOf("fr")).held)
        // Never the language being translated from, set by hand or the only one found.
        assertEquals(listOf("en"), menu(false, source = "fr", target = "ja", system = listOf("fr")).held)
        assertEquals(listOf("en"), menu(false, target = "ja", system = listOf("fr"), onScreen = mapOf("fr" to 2)).held)
        assertEquals(listOf("fr"), menu(false, system = listOf("fr", "en")).held)
    }

    @Test fun choicesFollowTheProvidersOwnLanguages() {
        val regional = listOf("en-US", "en-GB", "pt-BR", "es-419", "zh-CN")
        assertEquals(listOf("pt-BR", "en-US"), menu(false, target = "zh-CN", options = regional, picked = listOf("pt", "ko"), system = listOf("en")).held)
        // Another region of the same language is still another choice; Traditional Chinese is not Simplified.
        assertEquals(listOf("en-GB"), menu(false, target = "en-US", options = regional, picked = listOf("en-GB", "zh-TW")).held)
        assertEquals(emptyList<String>(), menu(true, target = "en-US", options = listOf("en", "zh-CN"), picked = listOf("zh-TW")).held)
        // A service that reads any Chinese under one name covers both.
        assertEquals(listOf("zh"), menu(true, target = "en-US", options = listOf("en", "zh"), picked = listOf("zh-TW")).held)
    }

    @Test fun theListPutsLikelyLanguagesFirstWithoutRepeatingThem() {
        val source = menu(true, onScreen = mapOf("es" to 1, "fr" to 4), picked = listOf("fr", "de"), installed = listOf("en", "es", "ru"))
        assertEquals(listOf("fr", "es"), source.onScreen)
        assertEquals(listOf("de", "en", "ru"), source.suggested)
        // A target's list includes the current one, and what the screen holds is no reason to translate into it.
        val target = menu(false, target = "de", picked = listOf("de"), onScreen = mapOf("fr" to 4))
        assertEquals(emptyList<String>(), target.onScreen)
        assertEquals(listOf("de", "en"), target.suggested)
    }

    @Test fun aQualifiedNameSplitsIntoTwoLines() {
        assertEquals("Chinese" to "Simplified", languageNameParts("Chinese (Simplified)"))
        assertEquals("中文" to "繁體", languageNameParts("中文（繁體）"))
        assertEquals("French" to null, languageNameParts("French"))
    }

    @Test fun searchMatchesLocalNativeAndTagNamesIgnoringCaseAndAccents() {
        val options = listOf("cs", "en", "fr", "de", "ja", "es", "zh-CN", "zh-TW")
        fun find(query: String, locale: Locale = Locale.ENGLISH) = findLanguages(query, options, locale)
        assertEquals(listOf("fr"), find(" FRANCAIS "))
        assertEquals(listOf("de"), find("deut"))
        assertEquals(listOf("ja"), find("日本"))
        assertEquals(listOf("zh-CN", "zh-TW"), find("zh"))
        assertEquals(listOf("zh-TW"), find("traditional"))
        assertEquals(listOf("cs"), find("cestina"))
        assertEquals("a name that starts with it comes first", "en", find("en").first())
        assertEquals(listOf("es"), find("espagnol", Locale.FRENCH))
        assertEquals(emptyList<String>(), find("klingon"))
    }
}
