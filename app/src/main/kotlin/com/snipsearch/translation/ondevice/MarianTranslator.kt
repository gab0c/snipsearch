package com.snipsearch.translation.ondevice

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxTensorLike
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CancellationException
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONObject

/** The files of one translation direction: Mozilla's model, vocabularies and shortlist, and the app's graphs. */
internal class PackFiles(
    val model: ByteBuffer,
    /** The source language's SentencePiece model, which is the target's too unless [targetVocabulary] is given. */
    val vocabulary: ByteBuffer,
    val shortlist: ByteBuffer,
    /** The target language's own SentencePiece model, for a direction with separate vocabularies, such as en-ja. */
    val targetVocabulary: ByteBuffer = vocabulary,
    /** Reads one of the bundled graph files for an architecture, such as `base-memory/encoder.onnx`. */
    val graph: (String) -> ByteArray,
)

/**
 * One translation direction on ONNX Runtime: Mozilla's weights, read in place from their file, run through
 * the weightless graphs built by `scripts/build-marian-graphs.py`. Greedy decoding with Firefox's settings:
 * sentences of at most [MAX_SEGMENT] pieces, output capped at twice the input, and one vocabulary shortlist
 * per call.
 *
 * Most models share one vocabulary and one embedding, `Wemb`, between the languages. Models whose languages
 * use separate vocabularies (en-ja, en-ko, en-zh, zh-Hant-en) have `encoder_Wemb` for the source and
 * `decoder_Wemb` for the target, which is also the output layer. Not thread-safe; [close] only when no call
 * is running.
 */
internal class MarianTranslator(
    private val environment: OrtEnvironment,
    files: PackFiles,
    threads: Int,
) : AutoCloseable {
    private val model = MarianModel.parse(files.model)
    private val sourceVocabulary = SentencePiece.parse(files.vocabulary)
    private val targetVocabulary =
        if (files.targetVocabulary === files.vocabulary) sourceVocabulary else SentencePiece.parse(files.targetVocabulary)
    private val shortlist = Shortlist(files.shortlist)
    private val shared = model.has(SHARED_EMBEDDING)
    private val targetEmbeddingName = if (shared) SHARED_EMBEDDING else "decoder_Wemb"
    private val dim: Int
    private val layers: Int
    private val sourceEmbedding: Embedding
    private val targetEmbedding: Embedding
    private val logitBias: FloatArray
    private val initializers = ArrayList<OnnxTensor>()
    private val encoder: OrtSession
    private val decoder: OrtSession

    init {
        val architecture = architectureOf(model.config)
        val manifest = JSONObject(files.graph("$architecture/initializers.json").decodeToString())
        dim = manifest.getInt("dim")
        layers = manifest.getInt("dec_depth")
        sourceEmbedding = Embedding(model[if (shared) SHARED_EMBEDDING else "encoder_Wemb"], dim, sourceVocabulary.size)
        targetEmbedding = Embedding(model[targetEmbeddingName], dim, targetVocabulary.size)
        logitBias = model["decoder_ff_logit_out_b"].floats()
            .also { require(it.size == targetEmbedding.size) { "bad output bias" } }
        val positions by lazy { positions(manifest.getInt("max_positions"), dim) }
        val built = HashMap<String, OnnxTensor>()
        fun session(name: String): OrtSession {
            val entries = manifest.getJSONObject("graphs").getJSONArray(name)
            val supplied = LinkedHashMap<String, OnnxTensorLike>()
            for (i in 0 until entries.length()) {
                val entry = entries.getJSONObject(i)
                val key = entry.getString("name")
                supplied[key] = built.getOrPut(key) { initializer(entry, positions).also(initializers::add) }
            }
            return OrtSession.SessionOptions().use { options ->
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                options.setIntraOpNumThreads(threads)
                options.setInterOpNumThreads(1)
                options.addExternalInitializers(supplied)
                environment.createSession(files.graph("$architecture/$name.onnx"), options)
            }
        }
        var opened: OrtSession? = null
        try {
            opened = session("encoder")
            encoder = opened
            decoder = session("decoder")
        } catch (failure: Throwable) {
            opened?.close()
            initializers.forEach(OnnxTensor::close)
            throw failure
        }
    }

    /**
     * Translates [sentences], each one sentence of plain text, as one screen. [checkCancelled] runs between
     * decoding steps and should throw to stop.
     */
    fun translate(sentences: List<String>, checkCancelled: () -> Unit = {}): List<String> {
        // Firefox breaks sentences longer than 128 pieces into separately translated segments.
        val segments = ArrayList<IntArray>()
        val owner = ArrayList<Int>()
        sentences.forEachIndexed { index, sentence ->
            val ids = sourceVocabulary.encode(sentence)
            var start = 0
            while (start < ids.size) {
                val end = minOf(ids.size, start + MAX_SEGMENT)
                segments += ids.copyOfRange(start, end) + EOS
                owner += index
                start = end
            }
        }
        val outputs = arrayOfNulls<IntArray>(segments.size)
        if (segments.isNotEmpty()) {
            val selected = shortlist.candidates(segments, targetEmbedding.size, copySource = targetVocabulary === sourceVocabulary)
            ShortlistTensors(selected).use { candidates ->
                val order = segments.indices.sortedBy { segments[it].size }
                for (chunk in order.chunked(BATCH)) {
                    val results = decodeBatch(chunk.map { segments[it] }, candidates, checkCancelled)
                    chunk.forEachIndexed { row, index -> outputs[index] = results[row] }
                }
            }
        }
        val pieces = Array(sentences.size) { ArrayList<String>() }
        outputs.forEachIndexed { i, ids -> pieces[owner[i]] += targetVocabulary.decode(ids!!) }
        return pieces.map { it.joinToString(" ") }
    }

    private inner class ShortlistTensors(selected: LongArray) : AutoCloseable {
        val sel: OnnxTensor
        val wsel: OnnxTensor
        val bsel: OnnxTensor

        init {
            val k = selected.size
            val columns = ByteBuffer.allocateDirect(dim * k).order(ByteOrder.nativeOrder())
            val biases = direct(k)
            for (j in 0 until k) {
                val row = selected[j].toInt() * dim
                for (d in 0 until dim) columns.put(d * k + j, targetEmbedding.values.get(row + d))
                biases.put(j, logitBias[selected[j].toInt()])
            }
            sel = OnnxTensor.createTensor(environment, java.nio.LongBuffer.wrap(selected), longArrayOf(k.toLong()))
            wsel = OnnxTensor.createTensor(environment, columns, longArrayOf(dim.toLong(), k.toLong()), OnnxJavaType.INT8)
            bsel = OnnxTensor.createTensor(environment, biases, longArrayOf(k.toLong()))
        }

        override fun close() {
            sel.close()
            wsel.close()
            bsel.close()
        }
    }

    private fun decodeBatch(batch: List<IntArray>, candidates: ShortlistTensors, checkCancelled: () -> Unit): List<IntArray> {
        val rows = batch.size
        val length = batch.maxOf { it.size }
        val mask = direct(rows * length)
        val emb = direct(rows * length * dim)
        batch.forEachIndexed { r, ids ->
            ids.forEachIndexed { t, id ->
                mask.put(r * length + t, 1f)
                sourceEmbedding.lookup(id, emb, (r * length + t) * dim)
            }
        }
        val hypotheses = List(rows) { ArrayList<Int>() }
        val limits = IntArray(rows) { 2 * batch[it].size }
        val done = BooleanArray(rows)
        OnnxTensor.createTensor(environment, mask, longArrayOf(rows.toLong(), length.toLong())).use { maskTensor ->
            val encoded = OnnxTensor.createTensor(environment, emb, longArrayOf(rows.toLong(), length.toLong(), dim.toLong())).use { embTensor ->
                encoder.run(mapOf("emb" to embTensor, "mask" to maskTensor))
            }
            encoded.use {
                val inputs = HashMap<String, OnnxTensorLike>()
                for (layer in 1..layers) {
                    for (kv in listOf("k", "v")) inputs["enc_$kv$layer"] = encoded.get("enc_$kv$layer").get() as OnnxTensor
                }
                inputs["mask"] = maskTensor
                inputs["sel"] = candidates.sel
                inputs["wsel"] = candidates.wsel
                inputs["bsel"] = candidates.bsel
                val stepEmb = direct(rows * dim)  // zeros: the first step has no previous token
                val position = java.nio.LongBuffer.allocate(1)
                var state: OnnxTensor = OnnxTensor.createTensor(environment, direct(layers * rows * dim), longArrayOf(layers.toLong(), rows.toLong(), dim.toLong()))
                var previous: OrtSession.Result? = null
                try {
                    for (t in 0 until limits.max()) {
                        checkCancelled()
                        position.put(0, t.toLong())
                        val result = OnnxTensor.createTensor(environment, stepEmb, longArrayOf(rows.toLong(), 1, dim.toLong())).use { e ->
                            OnnxTensor.createTensor(environment, position, longArrayOf(1)).use { p ->
                                inputs["emb"] = e
                                inputs["pos"] = p
                                inputs["state"] = state
                                decoder.run(inputs)
                            }
                        }
                        if (previous == null) state.close() else previous.close()
                        previous = result
                        state = result.get("state_out").get() as OnnxTensor
                        val next = (result.get("next").get() as OnnxTensor).longBuffer
                        for (r in 0 until rows) {
                            val id = next.get(r).toInt()
                            if (!done[r]) {
                                if (id == EOS || t + 1 >= limits[r]) done[r] = true
                                if (id != EOS) hypotheses[r] += id
                            }
                            targetEmbedding.lookup(id, stepEmb, r * dim)
                        }
                        if (done.all { it }) break
                    }
                } finally {
                    if (previous == null) state.close() else previous.close()
                }
            }
        }
        return hypotheses.map { it.toIntArray() }
    }

    /** An int8 embedding table, row-major (vocabulary, dim), read in place. */
    private class Embedding(tensor: MarianModel.Tensor, private val dim: Int, vocabularySize: Int) {
        val size = tensor.shape[0]
        val values: ByteBuffer
        private val scale: Float

        init {
            require(tensor.shape.contentEquals(intArrayOf(size, dim))) { "${tensor.name} shape doesn't match the graphs" }
            require(size == vocabularySize) { "vocabulary doesn't match ${tensor.name}" }
            values = tensor.int8()
            scale = (sqrt(dim.toDouble()) / tensor.scale()).toFloat()
        }

        /** Writes piece [id]'s scaled embedding into [into] at [offset]. */
        fun lookup(id: Int, into: FloatBuffer, offset: Int) {
            val row = id * dim
            for (d in 0 until dim) into.put(offset + d, values.get(row + d) * scale)
        }
    }

    private fun initializer(entry: JSONObject, positions: FloatArray): OnnxTensor {
        // The graphs name the output layer's scales after the shared embedding, which is decoder_Wemb when split.
        val source = entry.getString("source").let { if (it == SHARED_EMBEDDING) targetEmbeddingName else it }
        val shapeJson = entry.getJSONArray("shape")
        val shape = LongArray(shapeJson.length()) { shapeJson.getLong(it) }
        val elements = shape.fold(1L) { a, b -> a * b }.toInt()
        fun floats(values: FloatArray): OnnxTensor {
            require(values.size == elements) { "${entry.getString("name")} has ${values.size} values, the graph needs $elements" }
            return OnnxTensor.createTensor(environment, direct(values.size).put(values).also { it.rewind() }, shape)
        }
        return when (entry.getString("kind")) {
            "positions" -> floats(positions)
            "float" -> floats(model[source].floats())
            "activation_scale" -> floats(floatArrayOf((1.0 / model[source + "_QuantMultA"].scalar()).toFloat()))
            "weight_scale" -> floats(floatArrayOf((1.0 / model[source].scale()).toFloat()))
            "int8_weight" -> {
                val tensor = model[source]
                val (rows, cols) = tensor.shape.let { it[0] to it[1] }
                require(shape.contentEquals(longArrayOf(rows.toLong(), cols.toLong()))) { "$source shape doesn't match the graphs" }
                // Stored transposed (cols x rows); ONNX Runtime wants x @ W with W row-major (rows x cols).
                val stored = tensor.int8()
                val matrix = ByteBuffer.allocateDirect(rows * cols).order(ByteOrder.nativeOrder())
                for (c in 0 until cols) {
                    val base = c * rows
                    for (r in 0 until rows) matrix.put(r * cols + c, stored.get(base + r))
                }
                OnnxTensor.createTensor(environment, matrix, shape, OnnxJavaType.INT8)
            }
            else -> throw IllegalArgumentException("unknown initializer kind")
        }
    }

    override fun close() {
        decoder.close()
        encoder.close()
        initializers.forEach(OnnxTensor::close)
        initializers.clear()
    }

    companion object {
        private const val EOS = 0
        private const val SHARED_EMBEDDING = "Wemb"
        private const val BATCH = 16
        const val MAX_SEGMENT = 128

        /**
         * The bundled graph architecture for a model, or an exception when its settings aren't supported. A
         * setting an older Marian left out of model.yml counts as Marian's default.
         */
        fun architectureOf(config: Map<String, String>): String {
            val expected = mapOf(
                "type" to "transformer",
                "transformer-decoder-autoreg" to "rnn",
                "dec-cell" to "ssru",
                "transformer-postprocess" to "dan",
                "transformer-postprocess-emb" to "d",
                "transformer-preprocess" to "",
                "transformer-ffn-activation" to "relu",
                "transformer-ffn-depth" to "2",
                "transformer-decoder-ffn-depth" to "0",
                "transformer-train-position-embeddings" to "false",
                "transformer-no-projection" to "false",
                "transformer-tied-layers" to "[]",
            )
            for ((key, value) in expected) {
                require((config[key] ?: DEFAULTS[key]) == value) { "unsupported model setting $key" }
            }
            // One embedding for everything, or one per language with the target's also used as the output layer.
            require(config["tied-embeddings-all"] == "true" || config["tied-embeddings"] == "true") {
                "unsupported model setting tied-embeddings"
            }
            val shape = listOf("dim-emb", "transformer-heads", "enc-depth", "dec-depth", "transformer-dim-ffn").map { config[it] }
            return ARCHITECTURES[shape] ?: throw IllegalArgumentException("unsupported model architecture")
        }

        private val DEFAULTS = mapOf("transformer-decoder-ffn-depth" to "0")

        private val ARCHITECTURES = mapOf(
            listOf("384", "8", "6", "4", "1536") to "base-memory",
            listOf("256", "8", "6", "2", "1536") to "tiny",
        )

        /** Marian's sinusoidal positions: sines in the first half of each row, cosines in the second. */
        fun positions(count: Int, dim: Int): FloatArray {
            val half = dim / 2
            val increment = ln(10000.0) / (half - 1)
            val out = FloatArray(count * dim)
            for (p in 0 until count) {
                for (i in 0 until half) {
                    val angle = p * exp(-increment * i)
                    out[p * dim + i] = sin(angle).toFloat()
                    out[p * dim + half + i] = cos(angle).toFloat()
                }
            }
            return out
        }

        private fun direct(floats: Int): FloatBuffer =
            ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        /** Thrown by a cancellation check to stop a translation. */
        fun cancelled(): Nothing = throw CancellationException("translation cancelled")
    }
}
