package com.snipsearch.translation.ondevice

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads Marian's binary model format, the `model.*.intgemm.alphas.bin` file Firefox Translations ships.
 *
 * The file is a header listing every tensor (name, type, shape, padded byte length), followed by the
 * tensors' bytes. int8 tensors carry one float scale after their values and are stored transposed, except
 * the embedding `Wemb`, which is row-major. Activation scales (`*_QuantMultA`) are float32, or int8 with a
 * scale. The reader keeps views into [buffer]; nothing is copied until a tensor is used.
 */
internal class MarianModel private constructor(private val tensors: Map<String, Tensor>) {

    class Tensor(val name: String, val type: Long, val shape: IntArray, private val data: ByteBuffer) {
        val elements: Int get() = shape.fold(1) { a, b -> a * b }

        /** A float32 tensor's values, flattened. */
        fun floats(): FloatArray {
            require(type == FLOAT32) { "$name is not float32" }
            val view = data.duplicate().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return FloatArray(elements).also { view.get(it) }
        }

        /** An int8 tensor's values, as stored, without the trailing scale. */
        fun int8(): ByteBuffer {
            require(type == INT8 && shape.size == 2) { "$name is not an int8 matrix" }
            return data.duplicate().also { it.limit(elements) }.slice()
        }

        /** The scale an int8 tensor's values are multiplied by when quantized. */
        fun scale(): Float {
            require(type == INT8) { "$name is not int8" }
            return data.duplicate().order(ByteOrder.LITTLE_ENDIAN).getFloat(elements)
        }

        /** A scalar such as an activation scale, whichever way it is stored. */
        fun scalar(): Float = when (type) {
            FLOAT32 -> data.duplicate().order(ByteOrder.LITTLE_ENDIAN).getFloat(0)
            INT8 -> data.get(0) / scale()
            else -> throw IllegalArgumentException("$name is not numeric")
        }

        fun text(): String {
            require(type == STRING) { "$name is not text" }
            val bytes = ByteArray(data.remaining()).also { data.duplicate().get(it) }
            val end = bytes.indexOf(0).let { if (it < 0) bytes.size else it }
            return bytes.decodeToString(0, end)
        }
    }

    operator fun get(name: String): Tensor = requireNotNull(tensors[name]) { "model has no tensor $name" }

    fun has(name: String) = name in tensors

    /** The top-level `key: value` settings of the embedded model.yml. */
    val config: Map<String, String> by lazy {
        this["special:model.yml"].text().lineSequence()
            .filter { it.isNotEmpty() && !it.startsWith(" ") && ':' in it }
            .associate { it.substringBefore(':').trim() to it.substringAfter(':').trim().trim('"') }
    }

    companion object {
        const val FLOAT32 = 0x404L
        const val INT8 = 0x4101L
        const val STRING = 0x101L

        fun parse(buffer: ByteBuffer): MarianModel {
            val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val version = b.long
            require(version == 1L) { "unsupported model format $version" }
            val count = b.long
            require(count in 1..100_000) { "bad tensor count" }
            val headers = List(count.toInt()) { LongArray(4) { b.long } }  // name length, type, shape length, data length
            val names = headers.map { h ->
                val bytes = ByteArray(checkedInt(h[0])).also { b.get(it) }
                bytes.decodeToString(0, bytes.indexOf(0).let { if (it < 0) bytes.size else it })
            }
            val shapes = headers.map { h -> IntArray(checkedInt(h[2])) { b.int.also { d -> require(d >= 0) { "bad shape" } } } }
            val padding = b.long
            b.position(b.position() + checkedInt(padding))
            val tensors = LinkedHashMap<String, Tensor>()
            for (i in headers.indices) {
                val type = headers[i][1]
                require(type == FLOAT32 || type == INT8 || type == STRING) { "unsupported tensor type in ${names[i]}" }
                val length = checkedInt(headers[i][3])
                require(length <= b.remaining()) { "truncated model" }
                val data = b.slice().also { it.limit(length) }
                b.position(b.position() + length)
                val tensor = Tensor(names[i], type, shapes[i], data)
                val needed = when (type) {
                    FLOAT32 -> tensor.elements * 4L
                    INT8 -> tensor.elements + 4L
                    else -> 0L
                }
                require(needed <= length) { "${names[i]} is shorter than its shape" }
                tensors[names[i]] = tensor
            }
            return MarianModel(tensors)
        }

        private fun checkedInt(value: Long): Int {
            require(value in 0..Int.MAX_VALUE) { "bad length" }
            return value.toInt()
        }
    }
}
