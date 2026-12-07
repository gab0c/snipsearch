package com.snipsearch.extraction

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference

/** RAM-only luminance plane for [ScreenCodeScanner]. The owner zeroes it with [close]. */
class CodeLuminance private constructor(val bytes: ByteArray, val width: Int, val height: Int) : AutoCloseable {
    override fun close() = bytes.fill(0)

    /**
     * Luminance of one region as an ALPHA_8 bitmap, owned by a scan. [take] hands it to one
     * worker; [scrub] erases and recycles it if no worker took it.
     */
    class Snapshot internal constructor(bitmap: Bitmap) {
        private val owned = AtomicReference(bitmap)
        val width = bitmap.width
        val height = bitmap.height

        /** Copies the plane out on the calling thread, then scrubs the bitmap. Null after [scrub]. */
        fun take(): CodeLuminance? {
            val bitmap = owned.getAndSet(null) ?: return null
            return try {
                readPlane(bitmap)
            } finally {
                bitmap.scrub()
            }
        }

        fun scrub() {
            owned.getAndSet(null)?.scrub()
        }
    }

    companion object {
        /** Writes ZXing's (R + 2G + B) / 4 luminance into the alpha channel. */
        private val toLuminance = ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    0f, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 0f, 0f,
                    0.25f, 0.5f, 0.25f, 0f, 0f,
                ),
            ),
        )

        /**
         * Draws [region] of [bitmap] into a luminance bitmap in one native pass, so the caller
         * can recycle its bitmap as soon as this returns. Returns null for a recycled bitmap or a
         * region outside it.
         */
        fun snapshot(bitmap: Bitmap, region: PixelRegion): Snapshot? {
            if (bitmap.isRecycled || region.width <= 0 || region.height <= 0) return null
            if (region.intersection(PixelRegion(0, 0, bitmap.width, bitmap.height)) != region) return null
            // A software canvas cannot draw a hardware bitmap.
            val software = if (bitmap.config == Bitmap.Config.HARDWARE) {
                bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: return null
            } else {
                bitmap
            }
            try {
                val plane = Bitmap.createBitmap(region.width, region.height, Bitmap.Config.ALPHA_8)
                try {
                    Canvas(plane).drawBitmap(
                        software,
                        Rect(region.left, region.top, region.right, region.bottom),
                        Rect(0, 0, region.width, region.height),
                        Paint().apply { colorFilter = toLuminance },
                    )
                } catch (failure: Throwable) {
                    plane.scrub()
                    throw failure
                }
                return Snapshot(plane)
            } finally {
                if (software !== bitmap) software.scrub()
            }
        }

        private fun readPlane(bitmap: Bitmap): CodeLuminance {
            val width = bitmap.width
            val height = bitmap.height
            val rowBytes = bitmap.rowBytes
            val raw = ByteArray(rowBytes * height)
            try {
                bitmap.copyPixelsToBuffer(ByteBuffer.wrap(raw))
                if (rowBytes == width) return CodeLuminance(raw, width, height)
                val plane = CodeLuminance(ByteArray(width * height), width, height)
                for (y in 0 until height) System.arraycopy(raw, y * rowBytes, plane.bytes, y * width, width)
                raw.fill(0)
                return plane
            } catch (failure: Throwable) {
                raw.fill(0)
                throw failure
            }
        }

        private fun Bitmap.scrub() {
            if (isRecycled) return
            if (isMutable) eraseColor(0)
            recycle()
        }
    }
}
