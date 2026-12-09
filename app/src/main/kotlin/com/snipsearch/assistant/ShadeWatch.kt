package com.snipsearch.assistant

/**
 * Recognizes a pull on the notification shade from the overlay's own touches.
 *
 * The assistant window sits above the notification shade, so a downward swipe from the status
 * bar reaches the overlay first. Android then transfers that touch to the status bar, which opens
 * the shade underneath the overlay, and the overlay receives a cancel. A cancelled touch that
 * started in the status bar is that transfer.
 */
internal class ShadePullDetector {
    /** The current touch started in the status bar. */
    var tracking = false
        private set

    fun onDown(y: Float, statusBarBottom: Float) {
        tracking = y <= statusBarBottom
    }

    fun onUp() {
        tracking = false
    }

    /** Returns true when the cancelled touch was a pull on the shade. */
    fun onCancel(): Boolean = tracking.also { tracking = false }
}

/**
 * Tells [ShadeWatchActivity] when the notification shade has closed again.
 *
 * While the shade is open it holds input focus, because the overlay's window is hidden. The
 * watcher activity, the top window below the shade, gets focus back only when the shade closes.
 * Focus that first arrives [SETTLE_MS] or more after the watcher resumed means the shade held it
 * all that time. Earlier focus may come before the shade takes it, so it must last [SETTLE_MS]:
 * a pull that never opened the shade far enough to take focus leaves the watcher focused.
 */
internal class ShadeWatchGate(private val clock: () -> Long) {
    enum class Step {
        NONE,

        /** Focus arrived before the shade took it. Check again after [SETTLE_MS]. */
        SETTLE,

        /** The shade is closed: bring the overlay back. */
        CLOSED,
    }

    private var resumedAt = -1L
    private var focused = false
    private var settling = false
    private var shadeHadFocus = false
    private var done = false

    fun onResume() {
        if (resumedAt < 0) resumedAt = clock()
    }

    fun onWindowFocusChanged(hasFocus: Boolean): Step {
        if (done || hasFocus == focused) return Step.NONE
        focused = hasFocus
        if (!hasFocus) {
            shadeHadFocus = true
            return Step.NONE
        }
        if (shadeHadFocus || (resumedAt >= 0 && clock() - resumedAt >= SETTLE_MS)) {
            done = true
            return Step.CLOSED
        }
        if (settling) return Step.NONE
        settling = true
        return Step.SETTLE
    }

    fun onSettled(): Step {
        if (done || !focused || shadeHadFocus) return Step.NONE
        done = true
        return Step.CLOSED
    }

    companion object {
        const val SETTLE_MS = 300L
    }
}

/** Links the session with the [ShadeWatchActivity] it starts; both run on the main thread. */
internal object ShadeWatch {
    interface Listener {
        /** The shade closed; show the overlay again. */
        fun onShadeClosed()

        /** The user left for something else from the shade, such as an app or the home screen. */
        fun onShadeLeft()

        /** The watcher is leaving after the overlay came back; watch the visible activities again. */
        fun onWatchEnded()
    }

    var listener: Listener? = null
    var activity: ShadeWatchActivity? = null
    /** Counts shade pulls, so a watcher from an earlier pull cannot act on a later one. */
    var watch = 0

    /** Ends the watch without reporting anything. */
    fun stop() {
        activity?.let {
            activity = null
            it.finishQuietly()
        }
    }
}
