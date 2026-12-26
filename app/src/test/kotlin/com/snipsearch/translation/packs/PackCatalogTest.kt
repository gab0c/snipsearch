package com.snipsearch.translation.packs

import com.snipsearch.search.TRANSLATION_LANGUAGES
import com.snipsearch.translation.ondevice.OnDeviceScreenTranslator
import com.snipsearch.ui.settings.packLanguages
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PackCatalogTest {
    private val directions = PackCatalog.directions

    @Test
    fun everyDirectionPairsALanguageTheAppOffersWithEnglish() {
        assertTrue(directions.size >= 60)
        val offered = TRANSLATION_LANGUAGES.map(OnDeviceScreenTranslator::language).toSet()
        for (direction in directions) {
            assertTrue(direction.pair, (direction.from == "en") != (direction.to == "en"))
            assertTrue(direction.pair, direction.from in offered && direction.to in offered)
            assertTrue(direction.pair, '-' !in direction.from && '-' !in direction.to)
        }
        assertEquals(directions.size, directions.map { it.pair }.toSet().size)
        assertEquals(PackCatalog.languages.keys, packLanguages(Locale.ENGLISH).map { it.code }.toSet())
        assertEquals(
            listOf("Chinese (Simplified)", "Chinese (Traditional)"),
            packLanguages(Locale.ENGLISH).filter { it.code.startsWith("zh") }.map { it.name },
        )
    }

    @Test
    fun everyFileIsPinnedAndEveryArchitectureHasBundledGraphs() {
        val graphs = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }.resolve("translation/graphs")
        for (direction in directions) {
            val names = direction.files.map { it.name }.toSet()
            assertTrue(direction.pair, names == setOf("model.bin", "vocab.spm", "lex.bin") || names == setOf("model.bin", "srcvocab.spm", "trgvocab.spm", "lex.bin"))
            assertTrue(direction.pair, graphs.resolve("${direction.architecture}/encoder.onnx").isFile)
            for (file in direction.files) {
                assertTrue(file.sha256, Regex("[0-9a-f]{64}").matches(file.sha256))
                assertTrue(file.size in 100_000L..100_000_000L)
                assertEquals(2, file.urls.size)
                file.urls.forEach { assertTrue(it, it.startsWith("https://")) }
            }
        }
        // Mozilla gives en-zh-Hans and en-zh-Hant the same file names; on the mirror each name is one file.
        val mirrored = directions.flatMap { it.files }.groupBy({ it.urls.last() }, { it.sha256 })
        mirrored.forEach { (url, digests) -> assertEquals(url, 1, digests.toSet().size) }
    }

    @Test
    fun theLanguagesTheResearchMeasuredAreOffered() {
        for (pair in listOf("de-en", "en-de", "ru-en", "en-ru", "ja-en", "zh-en", "fr-en", "es-en")) {
            assertTrue(pair, PackCatalog.direction(pair) != null)
        }
        // Directions with a vocabulary per language, and tr-en, whose model.yml predates a setting.
        for (pair in listOf("en-ja", "en-ko", "en-zh", "zh_hant-en", "en-zh_hant", "tr-en")) {
            assertTrue(pair, PackCatalog.direction(pair) != null)
        }
        // German downloads both directions as one language.
        assertEquals(listOf("de-en", "en-de"), PackCatalog.languages.getValue("de").map { it.pair }.sorted())
    }
}
