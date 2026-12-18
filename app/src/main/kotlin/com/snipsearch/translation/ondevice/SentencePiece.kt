package com.snipsearch.translation.ondevice

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A SentencePiece unigram tokenizer that reads the `.spm` vocabulary Firefox Translations ships and
 * produces the same ids as the reference implementation: the precompiled normalization map, the
 * whitespace rules, Viterbi segmentation and byte fallback for characters the vocabulary lacks.
 */
internal class SentencePiece private constructor(
    private val pieces: Array<String>,
    private val scores: FloatArray,
    private val types: IntArray,
    private val normalizer: Normalizer,
    private val byteFallback: Boolean,
) {
    private val pieceIds = HashMap<String, Int>(pieces.size * 2)
    private val userDefined = ArrayList<String>()
    private val byteIds = IntArray(256) { -1 }
    private val unknownId: Int
    private val minScore: Float
    private val maxScore: Float
    private val maxPieceLength: Int

    init {
        var min = Float.MAX_VALUE
        var max = Float.MIN_VALUE
        var unknown = -1
        var longest = 1
        for (id in pieces.indices) {
            when (types[id]) {
                NORMAL, USER_DEFINED -> {
                    pieceIds[pieces[id]] = id
                    longest = maxOf(longest, pieces[id].codePointCount(0, pieces[id].length))
                    if (types[id] == USER_DEFINED) userDefined += pieces[id]
                }
                UNKNOWN -> unknown = id
                BYTE -> parseBytePiece(pieces[id])?.let { byteIds[it] = id }
            }
            if (types[id] == NORMAL) {
                min = minOf(min, scores[id])
                max = maxOf(max, scores[id])
            }
        }
        require(unknown >= 0) { "vocabulary has no unknown piece" }
        unknownId = unknown
        minScore = min
        maxScore = max
        maxPieceLength = longest
        normalizer.userDefined = userDefined.sortedByDescending { it.length }
    }

    val size: Int get() = pieces.size

    fun encode(text: String): IntArray {
        val normalized = normalizer.normalize(text)
        if (normalized.isEmpty()) return IntArray(0)
        // Code point boundaries of the normalized text, so segments never split a character.
        val bounds = IntArray(normalized.codePointCount(0, normalized.length) + 1)
        var offset = 0
        for (i in 1 until bounds.size) {
            offset = normalized.offsetByCodePoints(offset, 1)
            bounds[i] = offset
        }
        val n = bounds.size - 1
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }.also { it[0] = 0f }
        val from = IntArray(n + 1) { -1 }
        val piece = IntArray(n + 1) { -1 }
        val unknownScore = minScore - UNKNOWN_PENALTY
        for (start in 0 until n) {
            if (best[start] == Float.NEGATIVE_INFINITY) continue
            var singleChar = false
            val limit = minOf(n, start + maxPieceLength)
            for (end in start + 1..limit) {
                val text = normalized.substring(bounds[start], bounds[end])
                val id = pieceIds[text] ?: continue
                // As SentencePiece scores user-defined symbols: by their length in UTF-8 bytes.
                val score = if (types[id] == USER_DEFINED) (text.encodeToByteArray().size * maxScore - 0.1).toFloat() else scores[id]
                val candidate = best[start] + score
                if (from[end] < 0 || candidate > best[end]) {
                    best[end] = candidate
                    from[end] = start
                    piece[end] = id
                }
                if (end == start + 1) singleChar = true
            }
            if (!singleChar) {
                val candidate = best[start] + unknownScore
                if (from[start + 1] < 0 || candidate > best[start + 1]) {
                    best[start + 1] = candidate
                    from[start + 1] = start
                    piece[start + 1] = unknownId
                }
            }
        }
        val segments = ArrayList<Int>()
        var end = n
        while (end > 0) {
            segments += end
            end = from[end]
        }
        val ids = ArrayList<Int>(segments.size)
        for (i in segments.indices.reversed()) {
            val segEnd = segments[i]
            val segStart = from[segEnd]
            val id = piece[segEnd]
            if (id == unknownId && byteFallback) {
                for (b in normalized.substring(bounds[segStart], bounds[segEnd]).encodeToByteArray()) {
                    val byteId = byteIds[b.toInt() and 0xFF]
                    ids += if (byteId >= 0) byteId else unknownId
                }
            } else {
                ids += id
            }
        }
        return ids.toIntArray()
    }

    fun decode(ids: IntArray): String {
        val out = StringBuilder()
        val bytes = java.io.ByteArrayOutputStream()
        fun flushBytes() {
            if (bytes.size() == 0) return
            out.append(decodeUtf8Lenient(bytes.toByteArray()))
            bytes.reset()
        }
        for (id in ids) {
            if (id !in pieces.indices) continue
            when (types[id]) {
                CONTROL -> Unit
                BYTE -> parseBytePiece(pieces[id])?.let { bytes.write(it) }
                UNKNOWN -> {
                    flushBytes()
                    out.append(UNKNOWN_SURFACE)
                }
                else -> {
                    flushBytes()
                    out.append(pieces[id])
                }
            }
        }
        flushBytes()
        val text = out.toString().replace(SPACE_SYMBOL, ' ')
        return if (normalizer.addDummyPrefix && text.startsWith(' ')) text.substring(1) else text
    }

    /** SentencePiece's normalizer: precompiled character map, then whitespace rules. */
    private class Normalizer(
        private val trie: IntArray,
        private val normalized: ByteArray,
        val addDummyPrefix: Boolean,
        private val removeExtraWhitespaces: Boolean,
        private val escapeWhitespaces: Boolean,
    ) {
        var userDefined: List<String> = emptyList()

        fun normalize(text: String): String {
            val input = text.encodeToByteArray()
            val out = java.io.ByteArrayOutputStream(input.size + 8)
            var pos = 0
            if (removeExtraWhitespaces) {
                while (pos < input.size) {
                    val (replacement, length) = prefix(input, pos)
                    if (!(replacement.size == 1 && replacement[0] == SPACE)) break
                    pos += length
                }
            }
            if (pos >= input.size) return ""
            if (addDummyPrefix) out.writeSpace()
            var previousSpace = removeExtraWhitespaces
            while (pos < input.size) {
                val (replacement, length) = prefix(input, pos)
                var start = 0
                if (previousSpace && removeExtraWhitespaces) {
                    while (start < replacement.size && replacement[start] == SPACE) start++
                }
                if (start < replacement.size) {
                    for (i in start until replacement.size) {
                        if (escapeWhitespaces && replacement[i] == SPACE) out.writeSpace() else out.write(replacement[i].toInt())
                    }
                    previousSpace = replacement[replacement.size - 1] == SPACE
                }
                pos += length
                if (!removeExtraWhitespaces) previousSpace = false
            }
            var result = out.toByteArray()
            if (removeExtraWhitespaces) {
                val space = if (escapeWhitespaces) SPACE_SYMBOL_UTF8 else byteArrayOf(SPACE)
                var length = result.size
                while (length >= space.size && endsWith(result, length, space)) length -= space.size
                result = result.copyOf(length)
            }
            return result.decodeToString()
        }

        private fun java.io.ByteArrayOutputStream.writeSpace() {
            if (escapeWhitespaces) write(SPACE_SYMBOL_UTF8) else write(SPACE.toInt())
        }

        /** The replacement for the longest rule matching at [pos], and how many input bytes it consumes. */
        private fun prefix(input: ByteArray, pos: Int): Pair<ByteArray, Int> {
            for (symbol in userDefined) {
                val bytes = symbol.encodeToByteArray()
                if (startsWith(input, pos, bytes)) return bytes to bytes.size
            }
            var longest = 0
            var value = 0
            if (trie.isNotEmpty()) {
                var node = 0
                node = node xor offset(trie[node])
                for (i in pos until input.size) {
                    val key = input[i].toInt() and 0xFF
                    node = node xor key
                    if (node !in trie.indices) break
                    val unit = trie[node]
                    if (label(unit) != key) break
                    node = node xor offset(unit)
                    if (hasLeaf(unit)) {
                        longest = i + 1 - pos
                        value = trie[node] and 0x7FFFFFFF
                    }
                }
            }
            if (longest > 0) {
                var end = value
                while (end < normalized.size && normalized[end] != 0.toByte()) end++
                return normalized.copyOfRange(value, end) to longest
            }
            val length = utf8Length(input, pos)
            return if (length == 0) REPLACEMENT to 1 else input.copyOfRange(pos, pos + length) to length
        }

        // darts-clone double-array units
        private fun hasLeaf(unit: Int) = (unit ushr 8) and 1 == 1
        private fun label(unit: Int) = unit and (0x80000000.toInt() or 0xFF)
        private fun offset(unit: Int) = (unit ushr 10) shl ((unit and (1 shl 9)) ushr 6)
    }

    companion object {
        private const val NORMAL = 1
        private const val UNKNOWN = 2
        private const val CONTROL = 3
        private const val USER_DEFINED = 4
        private const val BYTE = 6
        private const val UNKNOWN_PENALTY = 10f
        private const val SPACE: Byte = 0x20
        private const val SPACE_SYMBOL = '▁'
        private const val UNKNOWN_SURFACE = " ⁇ "
        private val SPACE_SYMBOL_UTF8 = "▁".encodeToByteArray()
        private val REPLACEMENT = "�".encodeToByteArray()

        /** Parses a serialized `ModelProto`. */
        fun parse(data: ByteBuffer): SentencePiece {
            val pieces = ArrayList<String>()
            val scores = ArrayList<Float>()
            val types = ArrayList<Int>()
            var charsmap = ByteArray(0)
            var addDummyPrefix = true
            var removeExtraWhitespaces = true
            var escapeWhitespaces = true
            var byteFallback = false
            Proto(data).forEach { field, value ->
                when (field) {
                    1 -> {
                        var piece = ""
                        var score = 0f
                        var type = NORMAL
                        Proto(value.bytes()).forEach { f, v ->
                            when (f) {
                                1 -> piece = v.string()
                                2 -> score = v.float()
                                3 -> type = v.varint().toInt()
                            }
                        }
                        pieces += piece
                        scores += score
                        types += type
                    }
                    2 -> Proto(value.bytes()).forEach { f, v ->
                        when (f) {
                            3 -> require(v.varint() == 1L) { "only unigram vocabularies are supported" }
                            24 -> require(v.varint() == 0L) { "suffix whitespace is not supported" }
                            35 -> byteFallback = v.varint() != 0L
                        }
                    }
                    3 -> Proto(value.bytes()).forEach { f, v ->
                        when (f) {
                            2 -> charsmap = v.bytes().let { b -> ByteArray(b.remaining()).also { b.get(it) } }
                            3 -> addDummyPrefix = v.varint() != 0L
                            4 -> removeExtraWhitespaces = v.varint() != 0L
                            5 -> escapeWhitespaces = v.varint() != 0L
                        }
                    }
                }
            }
            require(pieces.isNotEmpty()) { "empty vocabulary" }
            val (trie, normalized) = splitCharsmap(charsmap)
            return SentencePiece(
                pieces.toTypedArray(),
                scores.toFloatArray(),
                types.toIntArray(),
                Normalizer(trie, normalized, addDummyPrefix, removeExtraWhitespaces, escapeWhitespaces),
                byteFallback,
            )
        }

        private fun splitCharsmap(blob: ByteArray): Pair<IntArray, ByteArray> {
            if (blob.isEmpty()) return IntArray(0) to ByteArray(0)
            val buffer = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
            val trieBytes = buffer.int
            require(trieBytes >= 0 && trieBytes % 4 == 0 && 4 + trieBytes <= blob.size) { "bad normalization map" }
            val trie = IntArray(trieBytes / 4) { buffer.int }
            return trie to blob.copyOfRange(4 + trieBytes, blob.size)
        }

        private fun parseBytePiece(piece: String): Int? =
            if (piece.length == 6 && piece.startsWith("<0x") && piece.endsWith(">")) piece.substring(3, 5).toIntOrNull(16) else null

        private fun startsWith(input: ByteArray, pos: Int, prefix: ByteArray): Boolean {
            if (prefix.isEmpty() || pos + prefix.size > input.size) return false
            for (i in prefix.indices) if (input[pos + i] != prefix[i]) return false
            return true
        }

        private fun endsWith(data: ByteArray, length: Int, suffix: ByteArray): Boolean {
            for (i in suffix.indices) if (data[length - suffix.size + i] != suffix[i]) return false
            return true
        }

        /** Length of the valid UTF-8 character at [pos], or 0 when it is malformed. */
        private fun utf8Length(b: ByteArray, pos: Int): Int {
            val c = b[pos].toInt() and 0xFF
            val (length, min) = when {
                c < 0x80 -> return 1
                c in 0xC2..0xDF -> 2 to 0x80
                c in 0xE0..0xEF -> 3 to 0x800
                c in 0xF0..0xF4 -> 4 to 0x10000
                else -> return 0
            }
            if (pos + length > b.size) return 0
            var cp = c and (0xFF shr (length + 1))
            for (i in 1 until length) {
                val cc = b[pos + i].toInt() and 0xFF
                if (cc and 0xC0 != 0x80) return 0
                cp = (cp shl 6) or (cc and 0x3F)
            }
            return if (cp < min || cp > 0x10FFFF || cp in 0xD800..0xDFFF) 0 else length
        }

        private fun decodeUtf8Lenient(bytes: ByteArray): String {
            val out = StringBuilder()
            var pos = 0
            while (pos < bytes.size) {
                val length = utf8Length(bytes, pos)
                if (length == 0) {
                    out.append('�')
                    pos++
                } else {
                    out.append(bytes.decodeToString(pos, pos + length))
                    pos += length
                }
            }
            return out.toString()
        }
    }
}

/** A minimal protocol buffer reader: enough for SentencePiece's model file. */
internal class Proto(private val buffer: ByteBuffer) {
    class Value(private val raw: Long, private val slice: ByteBuffer?) {
        fun varint() = raw
        fun float() = java.lang.Float.intBitsToFloat(raw.toInt())
        fun bytes(): ByteBuffer = requireNotNull(slice) { "not a length-delimited field" }.duplicate()
        fun string(): String = bytes().let { b -> ByteArray(b.remaining()).also { b.get(it) } }.decodeToString()
    }

    fun forEach(action: (Int, Value) -> Unit) {
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        while (b.hasRemaining()) {
            val key = varint(b)
            val field = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> action(field, Value(varint(b), null))
                1 -> action(field, Value(b.long, null))
                2 -> {
                    val length = varint(b).toInt()
                    require(length >= 0 && length <= b.remaining()) { "truncated field" }
                    val slice = b.slice().also { it.limit(length) }
                    b.position(b.position() + length)
                    action(field, Value(0, slice))
                }
                5 -> action(field, Value(b.int.toLong() and 0xFFFFFFFFL, null))
                else -> throw IllegalArgumentException("unsupported wire type")
            }
        }
    }

    private fun varint(b: ByteBuffer): Long {
        var result = 0L
        var shift = 0
        while (true) {
            require(shift < 64) { "bad varint" }
            val byte = b.get().toInt()
            result = result or ((byte and 0x7F).toLong() shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
        }
    }
}
