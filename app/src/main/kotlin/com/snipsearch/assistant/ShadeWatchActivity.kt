package com.snipsearch.assistant

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * An empty, transparent activity that waits below the notification shade while the user has it
 * pulled down over the overlay. The session starts it in the assistant layer and hides its own
 * window, which Android stacks above the shade. When the shade closes, this window gets input
 * focus back and the overlay returns with its selection. Leaving for an app or the home screen
 * from the shade takes the top resumed spot from this activity, or stops it, which closes the
 * overlay; it stays [LINGER_MS] after the overlay returns to catch an app that is still
 * starting. It shows no screen content.
 */
class ShadeWatchActivity : Activity() {
    private val gate = ShadeWatchGate(SystemClock::uptimeMillis)
    private val handler = Handler(Looper.getMainLooper())
    private val settled = Runnable { apply(gate.onSettled()) }
    private val linger = Runnable { finishQuietly() }
    private var quiet = false
    private var restored = false
    private var left = false
    private var watch = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        watch = intent.getIntExtra(EXTRA_WATCH, -1)
        if (ShadeWatch.listener == null || watch != ShadeWatch.watch) {
            // The session ended, or a later pull replaced this one, before this started.
            finishQuietly()
            return
        }
        ShadeWatch.activity?.finishQuietly()
        ShadeWatch.activity = this
    }

    override fun onResume() {
        super.onResume()
        gate.onResume()
        if (hasWindowFocus()) apply(gate.onWindowFocusChanged(true))
    }

    // Opening an app from the shade, even a translucent one, takes the top resumed spot. The
    // shade itself does not.
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (!isTopResumedActivity) leave()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        apply(gate.onWindowFocusChanged(hasFocus))
    }

    override fun onStop() {
        super.onStop()
        leave()
    }

    private fun leave() {
        if (quiet || isChangingConfigurations) return
        left = true
        val listener = currentListener()
        finishQuietly()
        listener?.onShadeLeft()
    }

    private fun currentListener() = ShadeWatch.listener.takeIf { ShadeWatch.watch == watch }

    override fun onDestroy() {
        handler.removeCallbacks(settled)
        handler.removeCallbacks(linger)
        val listener = currentListener().takeIf { restored && !left }
        if (ShadeWatch.activity === this) ShadeWatch.activity = null
        super.onDestroy()
        listener?.onWatchEnded()
    }

    private fun apply(step: ShadeWatchGate.Step) {
        when (step) {
            ShadeWatchGate.Step.NONE -> Unit
            ShadeWatchGate.Step.SETTLE -> {
                handler.removeCallbacks(settled)
                handler.postDelayed(settled, ShadeWatchGate.SETTLE_MS)
            }
            ShadeWatchGate.Step.CLOSED -> {
                // The shade can let go of focus while an app opened from it is still starting.
                // Staying a moment longer lets that app's arrival close the overlay again.
                restored = true
                currentListener()?.onShadeClosed()
                handler.postDelayed(linger, LINGER_MS)
            }
        }
    }

    companion object {
        /** The pull this watcher belongs to; see [ShadeWatch.watch]. */
        internal const val EXTRA_WATCH = "com.snipsearch.extra.SHADE_WATCH"
        private const val LINGER_MS = 600L
    }

    internal fun finishQuietly() {
        quiet = true
        handler.removeCallbacks(settled)
        handler.removeCallbacks(linger)
        if (ShadeWatch.activity === this) ShadeWatch.activity = null
        if (!isFinishing) finish()
    }
}
