package com.snipsearch.assistant

import com.snipsearch.extraction.ocr.OcrCoordinator

/**
 * Whether the top [rows] of a capture are light on average. The live status bar draws its icons
 * over the captured ones in the overlay, so they should take the same dark-on-light or
 * light-on-dark look as the app that was captured.
 */
internal fun capturedStatusBarIsLight(pixels: OcrCoordinator.CropPixels, rows: Int): Boolean {
    val height = minOf(rows, pixels.height)
    if (height <= 0 || pixels.width <= 0) return false
    var sum = 0L
    var count = 0L
    for (y in 0 until height step 2) {
        for (x in 0 until pixels.width step 4) {
            val argb = pixels.argbAt(y * pixels.width + x)
            sum += (((argb shr 16) and 0xff) * 299 + ((argb shr 8) and 0xff) * 587 + (argb and 0xff) * 114) / 1000
            count++
        }
    }
    return sum > count * 128
}
