package com.snipsearch.translation.ondevice

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MarianFilesTest {
    @Test
    fun readsTensorsOfEveryTypeInPlace() {
        val model = MarianModel.parse(
            marian(
                Item("special:model.yml", MarianModel.STRING, intArrayOf(1), "type: transformer\ndim-vocabs:\n  - 8\ndim-emb: 4\n".encodeToByteArray() + byteArrayOf(0)),
                Item("bias", MarianModel.FLOAT32, intArrayOf(1, 3), floats(0.5f, -1f, 2f)),
                Item("W", MarianModel.INT8, intArrayOf(2, 3), byteArrayOf(1, 2, 3, 4, 5, 6) + floats(8f)),
                Item("W_QuantMultA", MarianModel.FLOAT32, intArrayOf(1, 1), floats(4f)),
                Item("Wemb_QuantMultA", MarianModel.INT8, intArrayOf(1, 1), byteArrayOf(12) + floats(3f)),
            ),
        )
        assertEquals(mapOf("type" to "transformer", "dim-vocabs" to "", "dim-emb" to "4"), model.config)
        assertArrayEquals(floatArrayOf(0.5f, -1f, 2f), model["bias"].floats(), 0f)
        val w = model["W"].int8()
        assertEquals(6, w.remaining())
        assertEquals(6.toByte(), w.get(5))
        assertEquals(8f, model["W"].scale(), 0f)
        assertEquals(4f, model["W_QuantMultA"].scalar(), 0f)
        assertEquals(4f, model["Wemb_QuantMultA"].scalar(), 0f)
        assertTrue(model.has("bias"))
        assertFalse(model.has("missing"))
        assertThrows(IllegalArgumentException::class.java) { model["missing"] }
        assertThrows(IllegalArgumentException::class.java) { model["bias"].int8() }
    }

    @Test
    fun rejectsTruncatedOrUnknownFiles() {
        val good = marian(Item("bias", MarianModel.FLOAT32, intArrayOf(1, 3), floats(1f, 2f, 3f)))
        val truncated = ByteBuffer.wrap(ByteArray(good.remaining() - 8).also { good.duplicate().get(it) })
        assertThrows(Exception::class.java) { MarianModel.parse(truncated) }
        val wrongVersion = good.duplicate().order(ByteOrder.LITTLE_ENDIAN).also { it.putLong(0, 2) }
        assertThrows(IllegalArgumentException::class.java) { MarianModel.parse(wrongVersion) }
        val shortData = marian(Item("bias", MarianModel.FLOAT32, intArrayOf(1, 300), floats(1f)))
        assertThrows(IllegalArgumentException::class.java) { MarianModel.parse(shortData) }
    }

    @Test
    fun shortlistCombinesFrequentPiecesSourcePiecesAndTheirListsPaddedToEight() {
        // vocabulary of 40; 3 frequent; piece 10 -> [20, 21], piece 11 -> [], piece 12 -> [21, 39]
        val lists = mapOf(10 to listOf(20, 21), 12 to listOf(21, 39))
        val shortlist = Shortlist(lex(frequent = 3, vocab = 40, lists = lists))
        val candidates = shortlist.candidates(listOf(intArrayOf(10, 11, 0), intArrayOf(12, 0)), 40)
        // 0,1,2 (frequent) + 10,11,12 (source) + 20,21,39 (lists) = 9, padded to 16 with 3,4,5,...
        assertArrayEquals(longArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 20, 21, 39), candidates)
        assertEquals(8, shortlist.candidates(listOf(intArrayOf(0)), 40).size)
    }

    @Test
    fun shortlistWithSeparateVocabulariesDoesNotCopySourceIdsIntoTheTargets() {
        // Source piece 10 means something else in the target vocabulary, so only its list counts.
        val shortlist = Shortlist(lex(frequent = 3, vocab = 40, lists = mapOf(10 to listOf(20, 21), 12 to listOf(39))))
        val candidates = shortlist.candidates(listOf(intArrayOf(10, 11, 12, 0)), 40, copySource = false)
        assertArrayEquals(longArrayOf(0, 1, 2, 3, 4, 20, 21, 39), candidates)
        // A smaller target vocabulary ignores list entries beyond it.
        assertArrayEquals(longArrayOf(0, 1, 2, 3, 4, 5, 20, 21), shortlist.candidates(listOf(intArrayOf(10, 12)), 30, copySource = false))
    }

    @Test
    fun shortlistRejectsOtherFiles() {
        assertThrows(IllegalArgumentException::class.java) { Shortlist(ByteBuffer.allocate(48)) }
        val good = lex(frequent = 1, vocab = 4, lists = emptyMap())
        val truncated = ByteBuffer.wrap(ByteArray(good.remaining() - 4).also { good.duplicate().get(it) })
        assertThrows(IllegalArgumentException::class.java) { Shortlist(truncated) }
    }

    @Test
    fun supportsOnlyTheFirefoxArchitecturesTheGraphsWereBuiltFor() {
        assertEquals("base-memory", MarianTranslator.architectureOf(BASE))
        assertEquals("tiny", MarianTranslator.architectureOf(BASE + mapOf("dim-emb" to "256", "dec-depth" to "2")))
        assertThrows(IllegalArgumentException::class.java) { MarianTranslator.architectureOf(BASE + ("dim-emb" to "512")) }
        assertThrows(IllegalArgumentException::class.java) { MarianTranslator.architectureOf(BASE + ("transformer-decoder-autoreg" to "self-attention")) }
        assertThrows(IllegalArgumentException::class.java) { MarianTranslator.architectureOf(BASE - "dec-cell") }
    }

    @Test
    fun acceptsAVocabularyPerLanguageWhenTheOutputLayerIsTheTargetEmbedding() {
        val split = BASE + mapOf("tied-embeddings-all" to "false", "tied-embeddings" to "true")
        assertEquals("base-memory", MarianTranslator.architectureOf(split))
        val untied = BASE + mapOf("tied-embeddings-all" to "false", "tied-embeddings" to "false")
        assertThrows(IllegalArgumentException::class.java) { MarianTranslator.architectureOf(untied) }
    }

    @Test
    fun aSettingAnOlderMarianLeftOutCountsAsItsDefault() {
        // tr-en was trained with Marian 1.9, whose model.yml has no transformer-decoder-ffn-depth.
        assertEquals("base-memory", MarianTranslator.architectureOf(BASE - "transformer-decoder-ffn-depth"))
        assertThrows(IllegalArgumentException::class.java) {
            MarianTranslator.architectureOf(BASE + ("transformer-decoder-ffn-depth" to "2"))
        }
    }

    @Test
    fun positionsAreMariansSinusoids() {
        val p = MarianTranslator.positions(3, 4)
        // row = [sin(p), sin(p / 10000), cos(p), cos(p / 10000)]
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 1f), p.copyOfRange(0, 4), 0f)
        assertArrayEquals(
            floatArrayOf(Math.sin(2.0).toFloat(), Math.sin(2e-4).toFloat(), Math.cos(2.0).toFloat(), Math.cos(2e-4).toFloat()),
            p.copyOfRange(8, 12), 1e-7f,
        )
    }

    private class Item(val name: String, val type: Long, val shape: IntArray, val data: ByteArray)

    /** Writes Marian's binary format: header, names, shapes, padding, then each tensor padded to 256 bytes. */
    private fun marian(vararg items: Item): ByteBuffer {
        val out = ByteArrayOutputStream()
        fun long(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        fun int(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        val padded = items.map { it.data.copyOf((it.data.size + 255) / 256 * 256) }
        long(1)
        long(items.size.toLong())
        items.forEachIndexed { i, it ->
            long(it.name.length + 1L)
            long(it.type)
            long(it.shape.size.toLong())
            long(padded[i].size.toLong())
        }
        items.forEach { out.write(it.name.encodeToByteArray() + byteArrayOf(0)) }
        items.forEach { it.shape.forEach(::int) }
        long(3)
        out.write(ByteArray(3))
        padded.forEach(out::write)
        return ByteBuffer.wrap(out.toByteArray())
    }

    private fun lex(frequent: Int, vocab: Int, lists: Map<Int, List<Int>>): ByteBuffer {
        val offsets = LongArray(vocab + 1)
        val flat = ArrayList<Int>()
        for (id in 0 until vocab) {
            offsets[id] = flat.size.toLong()
            flat += lists[id].orEmpty()
        }
        offsets[vocab] = flat.size.toLong()
        val b = ByteBuffer.allocate(48 + offsets.size * 8 + flat.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        b.putLong(-0x0EE5B72AFECBE80BL).putLong(0).putLong(frequent.toLong()).putLong(50).putLong(offsets.size.toLong()).putLong(flat.size.toLong())
        offsets.forEach { b.putLong(it) }
        flat.forEach { b.putInt(it) }
        b.flip()
        return b
    }

    private fun floats(vararg values: Float): ByteArray =
        ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> values.forEach { b.putFloat(it) } }.array()


    private companion object {
        val BASE = mapOf(
            "type" to "transformer", "transformer-decoder-autoreg" to "rnn", "dec-cell" to "ssru",
            "transformer-postprocess" to "dan", "transformer-postprocess-emb" to "d", "transformer-preprocess" to "",
            "tied-embeddings-all" to "true", "transformer-ffn-activation" to "relu", "transformer-ffn-depth" to "2",
            "transformer-decoder-ffn-depth" to "0", "transformer-train-position-embeddings" to "false",
            "transformer-no-projection" to "false", "transformer-tied-layers" to "[]",
            "dim-emb" to "384", "transformer-heads" to "8", "enc-depth" to "6", "dec-depth" to "4", "transformer-dim-ffn" to "1536",
        )
    }
}
