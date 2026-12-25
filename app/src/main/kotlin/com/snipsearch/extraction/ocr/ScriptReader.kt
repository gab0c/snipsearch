package com.snipsearch.extraction.ocr

import kotlin.math.ceil

/**
 * The bundled recognizers for writing systems PP-OCRv6 Tiny has no characters for, opened the first time a
 * screen needs them. [probe] is the script's place in the probe output of the Tiny recognizer (see
 * scripts/train-ocr-script-probe.py), or -1 for Cyrillic, which [CyrillicReading] finds from Tiny's text.
 */
internal enum class ScriptReader(
    val model: String,
    val keys: String,
    val probe: Int = -1,
    /** Arabic and Hebrew: only the parts of a line in this script are read, and put in reading order. */
    val rightToLeft: Boolean = false,
    /** Trained on flipped lines, so that a right-to-left script arrives in reading order. */
    val mirrored: Boolean = false,
) {
    CYRILLIC("cyrillic_PP-OCRv5_mobile_rec_infer.onnx", "ppocrv5_cyrillic_keys.txt"),
    JAPANESE("PP-OCRv6_small_rec_infer.onnx", "ppocrv6_small_keys.txt", probe = 5),
    KOREAN("korean_PP-OCRv5_mobile_rec_infer.onnx", "ppocrv5_korean_keys.txt", probe = 6),
    ARABIC("arabic_PP-OCRv5_mobile_rec_infer.onnx", "ppocrv5_arabic_keys.txt", probe = 7, rightToLeft = true),
    HEBREW("hebrew_PP-OCRv6_small_rec_infer.onnx", "ppocrv6_hebrew_keys.txt", probe = 8, rightToLeft = true, mirrored = true),
    DEVANAGARI("devanagari_PP-OCRv5_mobile_rec_infer.onnx", "ppocrv5_devanagari_keys.txt", probe = 9),
    THAI("th_PP-OCRv5_mobile_rec_infer.onnx", "ppocrv5_thai_keys.txt", probe = 10),
    ;

    /** Whether [char] is a letter or vowel sign only this recognizer reads. Japanese also reads Han, which Tiny knows. */
    fun owns(char: Char): Boolean = when (this) {
        CYRILLIC -> char in 'Ѐ'..'ӿ'
        JAPANESE -> char in '\u3041'..'\u30fa' || char == 'ー'
        KOREAN -> char in '가'..'힣' || char in '\u3131'..'\u318e'
        ARABIC -> char in '\u0620'..'\u064a' || char in '\u0671'..'\u06d3' || char in '\u0750'..'\u077f'
        HEBREW -> char in 'א'..'ת'
        DEVANAGARI -> char in '\u0900'..'\u0963' || char in '\u0970'..'\u097f'
        THAI -> char in '\u0e01'..'\u0e4e'
    }
}

/** One character of a reading, with the steps it spans. [spaced] when a space came before it. */
internal class LineGlyph(val text: String, val firstStep: Int, val endStep: Int, val confidence: Float, val spaced: Boolean)

/** A stretch of a line, from [start] to [end]: read again with the line's script recognizer, or with Tiny. */
internal data class LineSegment(val start: Double, val end: Double, val foreign: Boolean)

/** What Tiny's script probe says about one line: how far to trust Tiny's reading of it. */
internal class LineScript(
    val reader: ScriptReader?,
    /** Steps whose likeliest script is the reader's, and the reader's share of the line's lettered probability. */
    private val hits: Int,
    private val share: Float,
    private val steps: Int,
    val han: Boolean,
    /** For a right-to-left script, the parts to read separately, left to right. */
    val segments: List<LineSegment>,
) {
    /**
     * How clearly the line is in its script: 2 for a line, or a stretch of a mixed one, that is enough to open the
     * recognizer. 1 for a short label, which could also be an icon, so it takes two of them. 0 for less.
     */
    val evidence: Int
        get() = when {
            reader == null -> 0
            hits >= CLEAR_HITS && share >= CLEAR_SHARE -> if (steps >= LABEL_STEPS) 2 else 1
            hits >= 2 * CLEAR_HITS && share >= MIXED_SHARE -> 2
            else -> 0
        }

    /** The segments as fractions of a line [steps] long, instead of steps. */
    fun inFractionsOf(steps: Double) = LineScript(
        reader, hits, share, this.steps, han,
        segments.map { it.copy(start = (it.start / steps).coerceIn(0.0, 1.0), end = (it.end / steps).coerceIn(0.0, 1.0)) },
    )

    companion object {
        const val SCRIPTS = 12

        /**
         * The lines to read again with each script's recognizer: every line with signs of the script, once the
         * screen has enough [evidence] of it. A Japanese screen's lines of Han alone go along, as Tiny lacks a
         * quarter of the common kanji.
         */
        fun plan(lines: List<LineScript?>): Map<ScriptReader, List<Int>> = READERS.mapNotNull { reader ->
            val signs = lines.indices.filter { lines[it]?.reader == reader }
            val clear = signs.count { lines[it]!!.evidence > 0 }
            if (signs.sumOf { lines[it]!!.evidence } < 2) return@mapNotNull null
            val han = lines.indices.filter { reader == ScriptReader.JAPANESE && lines[it]?.reader == null && lines[it]?.han == true }
            reader to if (clear >= 2 && 3 * clear >= han.size) (signs + han).sorted() else signs
        }.toMap()

        /** Whether [text], read with [reader], is in its script, rather than a line the probe got wrong. */
        fun accept(reader: ScriptReader, text: String, hanLine: Boolean = false): Boolean {
            val own = text.count(reader::owns)
            // Two letters may be all there is of the script in a line of English.
            return own >= 2 || own == 1 && text.count(Char::isLetter) <= 2 || hanLine && text.any { it in '\u4e00'..'\u9fff' }
        }

        private const val COMMON = 0
        private const val LATIN = 1
        private const val HAN = 4
        private const val OTHER = 11
        private const val CLEAR_HITS = 5
        private const val CLEAR_SHARE = 0.30f
        private const val MIXED_SHARE = 0.20f
        private const val LABEL_STEPS = 16  // about 2.5 times as wide as high
        private const val WEAK_HITS = 2
        private const val WEAK_SHARE = 0.12f
        private val READERS = ScriptReader.entries.filter { it.probe >= 0 }

        /** Reads [probabilities], [SCRIPTS] values per step. [glyphs] is called only for a right-to-left line. */
        fun of(probabilities: FloatArray, steps: Int, glyphs: () -> List<LineGlyph>): LineScript {
            val mass = FloatArray(SCRIPTS)
            val best = IntArray(SCRIPTS)
            for (step in 0 until steps) {
                var top = 0
                for (script in 0 until SCRIPTS) {
                    val p = probabilities[step * SCRIPTS + script]
                    mass[script] += p
                    if (p > probabilities[step * SCRIPTS + top]) top = script
                }
                best[top]++
            }
            val lettered = mass.sum() - mass[COMMON]
            val likeliest = READERS.maxBy { mass[it.probe] }
            val share = if (lettered > 0f) mass[likeliest.probe] / lettered else 0f
            val hits = best[likeliest.probe]
            val reader = likeliest.takeIf { hits >= WEAK_HITS && share >= WEAK_SHARE }
            return LineScript(
                reader = reader,
                hits = hits,
                share = share,
                steps = steps,
                han = best[HAN] >= 1 && best[HAN] >= best[LATIN],
                segments = if (reader?.rightToLeft == true) segments(probabilities, steps, reader, glyphs()) else emptyList(),
            )
        }

        /**
         * Splits a right-to-left line into the parts its recognizer reads and the parts Tiny reads. Arabic
         * and Hebrew recognizers skip or garble Latin words and digits inside a line, and Tiny reads those well.
         */
        internal fun segments(probabilities: FloatArray, steps: Int, reader: ScriptReader, glyphs: List<LineGlyph>): List<LineSegment> {
            fun foreign(from: Int, to: Int): Float {
                var sum = 0f
                for (step in from until to) sum += probabilities[step * SCRIPTS + reader.probe] + probabilities[step * SCRIPTS + OTHER]
                return if (to > from) sum / (to - from) else 0f
            }
            // A character spans the step it is emitted on and its neighbours.
            val foreignness = FloatArray(glyphs.size) { i ->
                foreign((glyphs[i].firstStep - 1).coerceAtLeast(0), (glyphs[i].endStep + 1).coerceAtMost(steps))
            }
            val kept = BooleanArray(glyphs.size) { i ->
                val glyph = glyphs[i]
                // Arabic letters rarely pass for a digit Tiny is sure of, but a short number between words does
                // score like them. Hebrew letters look like digits all the time.
                val sureDigit = reader == ScriptReader.ARABIC && glyph.text[0] in '0'..'9' && glyph.confidence >= 0.9f
                isLatinOrDigit(glyph.text) && glyph.confidence >= 0.7f && foreignness[i] < if (sureDigit) 0.8f else 0.45f
            }
            val segments = ArrayList<LineSegment>()
            var position = 0.0
            fun addForeign(until: Double) {
                if (until - position < MIN_SEGMENT_STEPS) return
                val from = position.toInt()
                val to = ceil(until).toInt().coerceAtMost(steps)
                if ((from until to).any { probabilities[it * SCRIPTS + reader.probe] + probabilities[it * SCRIPTS + OTHER] >= 0.3f }) {
                    segments += LineSegment(position, until, foreign = true)
                }
            }
            var i = 0
            while (i < glyphs.size) {
                if (!kept[i]) {
                    i++
                    continue
                }
                var last = i
                var next = i + 1
                while (next < glyphs.size && (kept[next] || glyphs[next].text in JOINERS && foreignness[next] < 0.6f)) {
                    if (kept[next]) last = next
                    next++
                }
                var from = i
                var to = last
                while (from > 0 && glyphs[from - 1].text in OPENERS && foreignness[from - 1] < 0.4f && !glyphs[from].spaced) from--
                while (to + 1 < glyphs.size && glyphs[to + 1].text in CLOSERS && foreignness[to + 1] < 0.4f && !glyphs[to + 1].spaced) to++
                val count = (from..to).count { kept[it] }
                // One stray "l" or "1" is usually a letter such as alef. One digit counts when it stands clear.
                val loneDigit = count == 1 && glyphs[i].text[0].isDigit() && foreignness[i] < 0.25f
                if (count >= 2 || loneDigit) {
                    // Past the outermost characters Tiny read, the rest belongs to the script's recognizer.
                    val start = if (from == 0) glyphs[from].firstStep - 1.0 else boundary(glyphs[from - 1], glyphs[from])
                    val end = if (to == glyphs.lastIndex) glyphs[to].endStep + 1.0 else boundary(glyphs[to], glyphs[to + 1])
                    addForeign(start)
                    segments += LineSegment(maxOf(position, start), minOf(end, steps.toDouble()), foreign = false)
                    position = segments.last().end
                }
                i = last + 1
            }
            addForeign(steps.toDouble())
            return segments
        }

        /** The middle of the gap between two characters. CTC emits a character slightly after its left edge. */
        private fun boundary(left: LineGlyph, right: LineGlyph) = (left.endStep + right.firstStep - 0.6) / 2

        private const val MIN_SEGMENT_STEPS = 1.2
        private const val JOINERS = ".,:/-–+()%'\"_&@#$"
        private const val OPENERS = "([$€£₪+-–%"
        private const val CLOSERS = ")]%$€£₪"

        private fun isLatinOrDigit(text: String): Boolean {
            val char = text[0]
            return char in '0'..'9' || char.isLetter() && Character.UnicodeScript.of(char.code) == Character.UnicodeScript.LATIN
        }
    }
}
