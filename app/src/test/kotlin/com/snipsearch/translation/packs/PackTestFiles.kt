package com.snipsearch.translation.packs

import java.security.MessageDigest

/** Small stand-ins for Mozilla's files: each test direction's three files and their bytes. */
internal object PackTestFiles {
    fun bytes(pair: String, name: String) = "$pair/$name contents".encodeToByteArray()

    fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun file(pair: String, name: String): CatalogFile {
        val bytes = bytes(pair, name)
        return CatalogFile(name, bytes.size.toLong(), sha256(bytes), "main-workspace/translations-models/$pair-$name", "$pair.$name")
    }

    fun direction(from: String, to: String, split: Boolean = false) = CatalogDirection(
        from, to, "base-memory", "3.0",
        (if (split) listOf("model.bin", "srcvocab.spm", "trgvocab.spm", "lex.bin") else listOf("model.bin", "vocab.spm", "lex.bin"))
            .map { file("$from-$to", it) },
    )

    val germanToEnglish = direction("de", "en")
    val englishToGerman = direction("en", "de")
    val englishToJapanese = direction("en", "ja", split = true)
    val catalog = listOf(germanToEnglish, englishToGerman, direction("uk", "en"), englishToJapanese)

    fun lookup(pair: String) = catalog.firstOrNull { it.pair == pair }

    /** The catalogued bytes for a URL from either host: `…/de-en-model.bin` on Mozilla's, `…/de-en.model.bin` on the mirror. */
    fun bytesFor(url: String): ByteArray {
        val last = url.substringAfterLast('/')
        val pair = catalog.first { last.startsWith(it.pair) }.pair
        return bytes(pair, last.substring(pair.length + 1))
    }
}
