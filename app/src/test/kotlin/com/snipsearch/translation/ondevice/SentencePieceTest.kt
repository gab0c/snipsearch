package com.snipsearch.translation.ondevice

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Goldens from the reference `sentencepiece` (scripts/make-sentencepiece-fixture.py) on a vocabulary with
 * the settings Firefox Translations uses: nmt_nfkc normalization, byte fallback and a user-defined symbol.
 */
class SentencePieceTest {
    private val vocabulary = SentencePiece.parse(ByteBuffer.wrap(resource("test-vocab.spm")))

    @Test
    fun encodesAndDecodesLikeTheReferenceImplementation() {
        val cases = resource("test-vocab-goldens.tsv").decodeToString().lines().filter { it.isNotEmpty() && !it.startsWith("#") }
        assertEquals(16, cases.size)
        for (line in cases) {
            val (input, ids, decoded) = line.split('\t')
            val text = hex(input)
            val expected = ids.split(' ').filter { it.isNotEmpty() }.map(String::toInt).toIntArray()
            assertArrayEquals("ids for \"$text\"", expected, vocabulary.encode(text))
            assertEquals("decoded \"$text\"", hex(decoded), vocabulary.decode(expected))
        }
    }

    @Test
    fun decodingSkipsControlPiecesAndIgnoresUnknownIds() {
        val ids = vocabulary.encode("x")
        assertEquals("x", vocabulary.decode(intArrayOf(0) + ids + intArrayOf(0, -1, 100_000)))
    }

    @Test
    fun rejectsMalformedModels() {
        assertThrows(IllegalArgumentException::class.java) { SentencePiece.parse(ByteBuffer.wrap(byteArrayOf(0x0A, 0x7F))) }
        assertThrows(IllegalArgumentException::class.java) { SentencePiece.parse(ByteBuffer.allocate(0)) }
    }

    private fun resource(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/translation/$name")) { name }.use { it.readBytes() }

    private fun hex(value: String) = ByteArray(value.length / 2) { value.substring(2 * it, 2 * it + 2).toInt(16).toByte() }.decodeToString()
}
