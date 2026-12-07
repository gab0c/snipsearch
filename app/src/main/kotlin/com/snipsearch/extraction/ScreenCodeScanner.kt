package com.snipsearch.extraction

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.Result
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** A decoded code and its approximate bounds in screenshot pixels. */
data class ScreenCode(val entity: DetectedEntity, val bounds: PixelRegion) {
    val centerX: Int get() = (bounds.left + bounds.right) / 2
    val centerY: Int get() = (bounds.top + bounds.bottom) / 2

    fun isInside(region: PixelRegion): Boolean =
        centerX in region.left until region.right && centerY in region.top until region.bottom

    /**
     * The link a QR code opens, or null for any other payload. The scheme is lowercased, since
     * QR alphanumeric mode often encodes `HTTPS://` and Android matches schemes case-sensitively.
     */
    val webUrl: String?
        get() {
            val value = entity.value
            if (entity.kind != EntityKind.QR_CODE || !EntityAndQrDetector.isWebUrl(value)) return null
            val colon = value.indexOf(':')
            return value.substring(0, colon).lowercase(java.util.Locale.ROOT) + value.substring(colon)
        }
}

/**
 * Finds every QR code in a luminance plane, light or dark, plus the first other barcode (Data
 * Matrix, Aztec, EAN-13, Code 128) per polarity. Call off the UI thread. The plane is inverted in
 * place for the dark passes and restored, so the caller owns it and must zero it afterwards.
 */
object ScreenCodeScanner {
    private val qrHints = mapOf(DecodeHintType.TRY_HARDER to true)
    private val otherHints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(
            BarcodeFormat.DATA_MATRIX, BarcodeFormat.AZTEC, BarcodeFormat.EAN_13, BarcodeFormat.CODE_128,
        ),
        DecodeHintType.TRY_HARDER to true,
    )

    /**
     * Runs the QR passes before the passes for other formats and reports the merged results
     * after each pass through [onProgress]. [offsetX] and [offsetY] place the plane in screenshot
     * coordinates. [invertedOtherFormats] false skips dark non-QR codes, which saves about a
     * second on a full Pixel screen. Returns the codes found before [isCancelled] became true.
     */
    fun scan(
        luminance: ByteArray,
        width: Int,
        height: Int,
        offsetX: Int = 0,
        offsetY: Int = 0,
        isCancelled: () -> Boolean = { false },
        invertedOtherFormats: Boolean = true,
        onProgress: (List<ScreenCode>) -> Unit = {},
    ): List<ScreenCode> {
        require(width > 0 && height > 0 && width.toLong() * height == luminance.size.toLong())
        val found = mutableListOf<ScreenCode>()
        var inverted = false
        fun polarity(wanted: Boolean) {
            if (inverted != wanted) {
                for (index in luminance.indices) luminance[index] = luminance[index].toInt().inv().toByte()
                inverted = wanted
            }
        }
        // (inverted, QR) pairs, ordered to invert the plane as few times as possible.
        val passes = buildList {
            add(false to true)
            add(true to true)
            if (invertedOtherFormats) add(true to false)
            add(false to false)
        }
        try {
            for ((invert, qr) in passes) {
                if (isCancelled()) break
                polarity(invert)
                val results = decodeAll(luminance, width, height, qr)
                val before = found.size
                for (result in results) {
                    val code = result.toScreenCode(offsetX, offsetY, width, height) ?: continue
                    if (found.none { it.sameCodeAs(code) }) found += code
                }
                if (found.size != before && !isCancelled()) onProgress(found.toList())
            }
        } finally {
            polarity(false)
        }
        return found.toList()
    }

    private fun decodeAll(luminance: ByteArray, width: Int, height: Int, qr: Boolean): Array<Result> {
        val source = PlanarYUVLuminanceSource(luminance, width, height, 0, 0, width, height, false)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        return try {
            if (qr) {
                QRCodeMultiReader().decodeMultiple(bitmap, qrHints)
            } else {
                // GenericMultipleBarcodeReader re-scans every split of the screen and took
                // seconds on a Pixel, so other formats report the first code per polarity.
                arrayOf(MultiFormatReader().decode(bitmap, otherHints))
            }
        } catch (_: ReaderException) {
            emptyArray()
        } catch (_: IllegalArgumentException) {
            // A tiny region can be smaller than a reader's sampling grid.
            emptyArray()
        } catch (_: ArrayIndexOutOfBoundsException) {
            // ZXing reports some corrupt symbols this way instead of as a ReaderException.
            emptyArray()
        }
    }

    private fun Result.toScreenCode(offsetX: Int, offsetY: Int, width: Int, height: Int): ScreenCode? {
        val value = text?.takeIf { it.isNotEmpty() } ?: return null
        val points = resultPoints?.filterNotNull().orEmpty()
        if (points.isEmpty()) return null
        val kind = if (barcodeFormat == BarcodeFormat.QR_CODE) EntityKind.QR_CODE else EntityKind.BARCODE
        return ScreenCode(DetectedEntity(kind, value), codeBounds(points.map { it.x to it.y }, width, height)
            .translated(offsetX, offsetY))
    }

    /**
     * Result points mark finder-pattern centers (2D) or the ends of a scan row (1D), so pad the
     * box to approximate the printed symbol. Only the center is used for placement and filtering.
     */
    internal fun codeBounds(points: List<Pair<Float, Float>>, width: Int, height: Int): PixelRegion {
        val minX = points.minOf { it.first }
        val maxX = points.maxOf { it.first }
        val minY = points.minOf { it.second }
        val maxY = points.maxOf { it.second }
        val side = max(maxX - minX, maxY - minY)
        val padX = max(side * 0.15f, 2f)
        val padY = if (maxY - minY < side * 0.2f) max(side * 0.15f, 8f) else padX
        val left = floor(minX - padX).toInt().coerceIn(0, width - 1)
        val top = floor(minY - padY).toInt().coerceIn(0, height - 1)
        val right = ceil(maxX + padX).toInt().coerceIn(left + 1, width)
        val bottom = ceil(maxY + padY).toInt().coerceIn(top + 1, height)
        return PixelRegion(left, top, right, bottom)
    }
}

/** True when both describe one printed symbol, such as a region scan and a full-screen scan. */
fun ScreenCode.sameCodeAs(other: ScreenCode): Boolean {
    if (entity != other.entity) return false
    val reach = max(max(bounds.width, bounds.height), max(other.bounds.width, other.bounds.height)) / 2
    return abs(centerX - other.centerX) <= reach && abs(centerY - other.centerY) <= reach
}

/** Adds [incoming] codes that [this] does not already contain. */
fun List<ScreenCode>.mergedWith(incoming: List<ScreenCode>): List<ScreenCode> {
    if (incoming.isEmpty()) return this
    val merged = toMutableList()
    for (code in incoming) if (merged.none { it.sameCodeAs(code) }) merged += code
    return merged
}
