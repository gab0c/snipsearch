package com.snipsearch.assistant

/**
 * Decides when [TileCaptureActivity] may ask for the session.
 *
 * The tile runs from the expanded Quick Settings shade. `startActivityAndCollapse`
 * starts the collapse, but the activity resumes while the shade is still on screen.
 * The assist screenshot is a capture of the whole display, so asking at resume
 * captures the shade instead of the app underneath.
 *
 * The expanded shade owns input focus. This activity's window only gains focus
 * once the shade has gone, so the request waits for focus and then for
 * [SETTLE_MS], which covers the last frames of the collapse. [FOCUS_TIMEOUT_MS]
 * still opens the overlay when focus never arrives, such as on a device whose
 * shade does not take focus.
 *
 * The gate fires once. A pause before it fires cancels it, because the activity
 * is no longer the foreground UID that Android 17 requires for a screenshot.
 */
internal class TileCaptureGate {
    enum class Step {
        /** Nothing to do. */
        NONE,

        /** Start waiting for focus, with the [FOCUS_TIMEOUT_MS] fallback. */
        AWAIT_FOCUS,

        /** Focus arrived. Ask after [SETTLE_MS]. */
        SETTLE,

        /** Ask for the session now. */
        SHOW,

        /** Stop without asking, and finish the activity. */
        ABANDON,
    }

    private var waiting = false
    private var settling = false
    private var done = false

    fun onResume(): Step {
        if (done) return Step.ABANDON
        if (waiting) return Step.NONE
        waiting = true
        return Step.AWAIT_FOCUS
    }

    fun onWindowFocusChanged(hasFocus: Boolean): Step {
        if (!hasFocus || !waiting || settling || done) return Step.NONE
        settling = true
        return Step.SETTLE
    }

    /** The settle delay or the focus timeout elapsed. */
    fun onDeadline(): Step {
        if (!waiting || done) return Step.NONE
        done = true
        return Step.SHOW
    }

    fun onPause(): Step {
        if (done) return Step.NONE
        done = true
        return if (waiting) Step.ABANDON else Step.NONE
    }

    companion object {
        const val SETTLE_MS = 120L
        const val FOCUS_TIMEOUT_MS = 1_500L
    }
}
