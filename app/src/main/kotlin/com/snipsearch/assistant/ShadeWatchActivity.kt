package com.snipsearch.assistant

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * An empty, transparent activity that waits below the notification shade while the user has it
 * pulled down over the overlay. The session starts it in the assistant layer and hides its own
 * window, which Android stacks above the shade. When the shade closes, this window gets input
 * focus back and the overlay returns with its selection. Leaving for an app or the home screen
 * from the shade stops this activity, which closes the overlay. It shows no screen content.
 */
class ShadeWatchActivity : Activity() {
    private val gate = ShadeWatchGate()
    private val handler = Handler(Looper.getMainLooper())
    private val settled = Runnable { apply(gate.onSettled()) }
    private var quiet = false
    private var watch = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        if (ShadeWatch.listener == null) {
            // The session ended before this started.
            finishQuietly()
            return
        }
        watch = ShadeWatch.watch
        ShadeWatch.activity?.finishQuietly()
        ShadeWatch.activity = this
    }

    override fun onResume() {
        super.onResume()
        apply(gate.onWindowFocusChanged(hasWindowFocus()))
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
        val listener = currentListener()
        finishQuietly()
        listener?.onShadeLeft()
    }

    private fun currentListener() = ShadeWatch.listener.takeIf { ShadeWatch.watch == watch }

    override fun onDestroy() {
        handler.removeCallbacks(settled)
        if (ShadeWatch.activity === this) ShadeWatch.activity = null
        super.onDestroy()
    }

    private fun apply(step: ShadeWatchGate.Step) {
        when (step) {
            ShadeWatchGate.Step.NONE -> Unit
            ShadeWatchGate.Step.SETTLE -> {
                handler.removeCallbacks(settled)
                handler.postDelayed(settled, ShadeWatchGate.SETTLE_MS)
            }
            ShadeWatchGate.Step.CLOSED -> {
                val listener = currentListener()
                finishQuietly()
                listener?.onShadeClosed()
            }
        }
    }

    internal fun finishQuietly() {
        quiet = true
        handler.removeCallbacks(settled)
        if (ShadeWatch.activity === this) ShadeWatch.activity = null
        if (!isFinishing) finish()
    }
}
