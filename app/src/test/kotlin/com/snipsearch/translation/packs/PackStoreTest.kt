package com.snipsearch.translation.packs

import com.snipsearch.translation.packs.PackTestFiles.bytes
import com.snipsearch.translation.packs.PackTestFiles.englishToJapanese
import com.snipsearch.translation.packs.PackTestFiles.germanToEnglish
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val root get() = File(folder.root, "translation-packs")

    private fun store(catalog: (String) -> CatalogDirection? = PackTestFiles::lookup) = PackStore(root, { ByteArray(0) }, catalog)

    private fun PackStore.install(direction: CatalogDirection, corrupt: String? = null) {
        val staging = stage(direction)
        direction.files.forEach { File(staging, it.name).writeBytes(bytes(direction.pair, it.name)) }
        corrupt?.let { File(staging, it).writeBytes(bytes("xx-yy", it)) }
        prepare(direction, staging).invoke()
    }

    private fun bytesOf(buffer: java.nio.ByteBuffer) = ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) }

    @Test
    fun installsADirectionOnlyWhenEveryFileMatches() {
        val store = store()
        assertEquals(emptySet<String>(), store.pairs)
        assertThrows(IOException::class.java) { store.install(germanToEnglish, corrupt = "lex.bin") }
        assertEquals(emptySet<String>(), store.pairs)
        store.install(germanToEnglish)
        assertEquals(setOf("de-en"), store.pairs)
        val files = store.open("de-en")
        assertEquals("de-en/model.bin contents", bytesOf(files.model).decodeToString())
        assertEquals("de-en/vocab.spm contents", bytesOf(files.vocabulary).decodeToString())
        assertSame(files.vocabulary, files.targetVocabulary)
        assertEquals("de-en/lex.bin contents", bytesOf(files.shortlist).decodeToString())
        assertEquals(setOf("de-en"), store().pairs)
    }

    @Test
    fun opensADirectionWithAVocabularyPerLanguage() {
        val store = store()
        store.install(englishToJapanese)
        val files = store.open("en-ja")
        assertEquals("en-ja/srcvocab.spm contents", bytesOf(files.vocabulary).decodeToString())
        assertEquals("en-ja/trgvocab.spm contents", bytesOf(files.targetVocabulary).decodeToString())
    }

    @Test
    fun discardsStagingLeftFromAnInterruptedDownload() {
        store().stage(germanToEnglish).also { File(it, "model.bin").writeText("partial") }
        assertEquals(1, root.listFiles()!!.size)
        val store = store()
        assertEquals(0, root.listFiles()!!.size)
        assertEquals(emptySet<String>(), store.pairs)
    }

    @Test
    fun aPackTamperedWithAfterInstallIsDeletedBeforeUse() {
        store().install(germanToEnglish)
        File(root, "de-en/model.bin").writeBytes(bytes("xx-yy", "model.bin"))
        val store = store()
        assertEquals(setOf("de-en"), store.pairs)
        assertThrows(IOException::class.java) { store.open("de-en") }
        assertEquals(emptySet<String>(), store.pairs)
        assertFalse(File(root, "de-en").exists())
    }

    @Test
    fun aPackTheCatalogNoLongerListsIsNotOffered() {
        store().install(germanToEnglish)
        val updated = PackTestFiles.direction("de", "en").let { old ->
            CatalogDirection("de", "en", "base-memory", "3.1", old.files.map { CatalogFile(it.name, it.size, "0".repeat(64), "x", "y") })
        }
        assertEquals(emptySet<String>(), store { if (it == "de-en") updated else null }.pairs)
        assertEquals(emptySet<String>(), store { null }.pairs)
    }

    @Test
    fun deleteRemovesTheDirection() {
        val store = store()
        store.install(germanToEnglish)
        store.delete("de-en")
        assertEquals(emptySet<String>(), store.pairs)
        assertTrue(root.listFiles()!!.isEmpty())
    }
}
