package com.snipsearch.extraction.ocr

import java.nio.FloatBuffer
import java.nio.IntBuffer

/** Exact identity-resize path. Call only when source and detector dimensions match. */
internal object AlignedDetectorInput {
    fun fill(
        argb: IntBuffer,
        width: Int,
        height: Int,
        stride: Int,
        input: FloatBuffer,
        scratch: DirectFloatScratch,
        scales: FloatArray,
        biases: FloatArray,
        isRgba: Boolean = false,
    ) {
        val row = IntArray(width)
        val blue = scratch.rowBlue(width)
        val green = scratch.rowGreen(width)
        val red = scratch.rowRed(width)
        val source = argb.duplicate()
        val plane = width * height
        val s0 = scales[0]
        val s1 = scales[1]
        val s2 = scales[2]
        val b0 = biases[0]
        val b1 = biases[1]
        val b2 = biases[2]
        try {
            var y = 0
            while (y < height) {
                source.position(y * stride)
                source.get(row)
                if (isRgba) {
                    fillRowRgba(row, width, blue, green, red, s0, s1, s2, b0, b1, b2)
                } else {
                    fillRowArgb(row, width, blue, green, red, s0, s1, s2, b0, b1, b2)
                }
                val offset = y * width
                input.position(offset)
                input.put(blue, 0, width)
                input.position(plane + offset)
                input.put(green, 0, width)
                input.position(2 * plane + offset)
                input.put(red, 0, width)
                y++
            }
        } finally {
            row.fill(0)
        }
    }

    private fun fillRowArgb(
        row: IntArray,
        width: Int,
        blue: FloatArray,
        green: FloatArray,
        red: FloatArray,
        s0: Float,
        s1: Float,
        s2: Float,
        b0: Float,
        b1: Float,
        b2: Float,
    ) {
        var x = 0
        while (x < width) {
            val pixel = row[x]
            blue[x] = (pixel and 0xff) * s0 + b0
            green[x] = ((pixel ushr 8) and 0xff) * s1 + b1
            red[x] = ((pixel ushr 16) and 0xff) * s2 + b2
            x++
        }
    }

    private fun fillRowRgba(
        row: IntArray,
        width: Int,
        blue: FloatArray,
        green: FloatArray,
        red: FloatArray,
        s0: Float,
        s1: Float,
        s2: Float,
        b0: Float,
        b1: Float,
        b2: Float,
    ) {
        var x = 0
        while (x < width) {
            val pixel = row[x]
            blue[x] = ((pixel ushr 16) and 0xff) * s0 + b0
            green[x] = ((pixel ushr 8) and 0xff) * s1 + b1
            red[x] = (pixel and 0xff) * s2 + b2
            x++
        }
    }
}
