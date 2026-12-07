package com.snipsearch.ui.overlay

/**
 * Everything the overlay reads to decide whether full-screen OCR yields to an image selection.
 * The overlay keys its effect on the whole value, so any change here is evaluated again.
 */
internal data class OcrInterruptState(
    /** Image mode is showing, either the lasso or a crop box. */
    val imageMode: Boolean,
    /** An image selection exists, drawn or suggested. */
    val hasSelection: Boolean,
    /** Full-screen OCR has completed or failed, and was not interrupted. */
    val fullOcrDone: Boolean,
    /** The full-screen code scan has not started. */
    val fullCodeScanIdle: Boolean,
    /** The screenshot is still held, so OCR can run on it again. */
    val screenshotUsable: Boolean,
    /** OCR was cancelled for a selection and has not restarted yet. */
    val interrupted: Boolean,
)

internal enum class OcrInterruptAction {
    NONE,

    /** Cancel full-screen OCR so the selection's code scan gets the CPU. */
    INTERRUPT,

    /** Start full-screen OCR again; the user went back to text mode. */
    RESUME,
}

internal fun ocrInterruptAction(state: OcrInterruptState): OcrInterruptAction = with(state) {
    when {
        // Interrupt only while OCR still runs and the full code scan, which follows OCR,
        // has not started; otherwise the selection reads that scan's results instead.
        imageMode && hasSelection && !fullOcrDone && !interrupted && fullCodeScanIdle ->
            OcrInterruptAction.INTERRUPT
        // Leaving image mode resumes OCR whatever happened to the selection, including
        // "Start over" clearing it first.
        !imageMode && interrupted && screenshotUsable -> OcrInterruptAction.RESUME
        else -> OcrInterruptAction.NONE
    }
}

/**
 * Whether an image selection must be scanned for codes on its own: its codes are not known yet,
 * the full code scan has not started, and OCR is no longer competing for the CPU.
 */
internal fun selectionNeedsCodeScan(
    codesKnown: Boolean,
    fullCodeScanIdle: Boolean,
    ocrInterrupted: Boolean,
    fullOcrDone: Boolean,
): Boolean = !codesKnown && fullCodeScanIdle && (ocrInterrupted || fullOcrDone)
