package com.snipsearch.translation.ondevice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.LongBuffer

/**
 * Marian's binary lexical shortlist (`lex.50.50.*.s2t.bin`): for each source piece, the target pieces it
 * most often translates to. Decoding then scores only those candidates instead of the whole vocabulary.
 *
 * Build one candidate set per screen, from every sentence on it. Built for each small batch, short UI
 * strings got too few candidates to spell some English words (research step 2).
 */
internal class Shortlist(buffer: ByteBuffer) {
    private val frequent: Int
    private val offsets: LongBuffer
    private val lists: IntBuffer

    init {
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        require(b.remaining() >= HEADER_BYTES) { "truncated shortlist" }
        require(b.getLong(0) == MAGIC) { "not a lexical shortlist" }
        val frequentCount = b.getLong(16)
        val offsetCount = b.getLong(32)
        val listCount = b.getLong(40)
        require(frequentCount in 0..1_000_000 && offsetCount in 1..10_000_000 && listCount in 0..100_000_000) { "bad shortlist header" }
        require(HEADER_BYTES + offsetCount * 8 + listCount * 4 <= b.remaining()) { "truncated shortlist" }
        frequent = frequentCount.toInt()
        b.position(HEADER_BYTES)
        offsets = b.slice().order(ByteOrder.LITTLE_ENDIAN).asLongBuffer().also { it.limit(offsetCount.toInt()) }
        b.position(HEADER_BYTES + offsetCount.toInt() * 8)
        lists = b.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().also { it.limit(listCount.toInt()) }
        require(offsets.get(offsetCount.toInt() - 1) <= listCount) { "bad shortlist offsets" }
    }

    /**
     * Candidate target ids, ascending: the most frequent pieces, each source piece's list and, with
     * [copySource] when both languages share one vocabulary, every source piece itself, so names and
     * numbers can be copied. Padded to a multiple of eight with the next most frequent pieces, as Marian does.
     */
    fun candidates(segments: List<IntArray>, vocabSize: Int, copySource: Boolean = true): LongArray {
        val chosen = BooleanArray(vocabSize)
        var count = 0
        fun mark(id: Int) {
            if (id in 0 until vocabSize && !chosen[id]) {
                chosen[id] = true
                count++
            }
        }
        for (id in 0 until minOf(frequent, vocabSize)) mark(id)
        val seen = BooleanArray(offsets.limit())  // by source id, which may index another vocabulary
        for (segment in segments) {
            for (id in segment) {
                if (copySource) mark(id)
                if (id < 0 || id + 1 >= offsets.limit() || seen[id]) continue
                seen[id] = true
                val end = offsets.get(id + 1).toInt()
                for (j in offsets.get(id).toInt() until end) mark(lists.get(j))
            }
        }
        var next = frequent
        while (count % 8 != 0 && next < vocabSize) mark(next++)
        val out = LongArray(count)
        var k = 0
        for (id in 0 until vocabSize) if (chosen[id]) out[k++] = id.toLong()
        return out
    }

    private companion object {
        const val MAGIC = -0x0EE5B72AFECBE80BL  // 0xF11A48D5013417F5
        const val HEADER_BYTES = 48
    }
}
