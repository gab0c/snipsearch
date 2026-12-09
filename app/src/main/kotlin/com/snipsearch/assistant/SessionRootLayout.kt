package com.snipsearch.assistant

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowInsets
import android.widget.FrameLayout

/**
 * Observe interaction without intercepting touches destined for Compose, WebView, or system UI.
 * While the overlay fades out, touches and keys other than Back are swallowed so nothing acts.
 * Touches that start in the status bar are kept from the overlay; one that Android cancels is a
 * pull on the notification shade, see [ShadePullDetector].
 */
internal class SessionRootLayout(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    var onUserInteraction: (() -> Unit)? = null
    /** A swipe down from the status bar is opening the notification shade below this window. */
    var onShadePull: (() -> Unit)? = null
    var acceptsInput = true
    private val shadePull = ShadePullDetector()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!acceptsInput) return true
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            onUserInteraction?.invoke()
            shadePull.onDown(event.y, statusBarBottom())
        }
        // A touch that starts on the status bar belongs to the shade. The overlay never sees it,
        // so pulling the shade down leaves the selection as it was.
        if (shadePull.tracking) {
            when (event.actionMasked) {
                MotionEvent.ACTION_CANCEL -> if (shadePull.onCancel()) onShadePull?.invoke()
                MotionEvent.ACTION_UP -> shadePull.onUp()
            }
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    /**
     * Where the status bar ends. The assistant window may get no status bar insets, so the
     * cutout and the top gesture area count too, and at least [MIN_STATUS_BAR_DP].
     */
    private fun statusBarBottom(): Float {
        val types = WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout() or
            WindowInsets.Type.mandatorySystemGestures()
        val top = rootWindowInsets?.getInsets(types)?.top ?: 0
        return maxOf(top.toFloat(), MIN_STATUS_BAR_DP * resources.displayMetrics.density)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!acceptsInput && event.keyCode != KeyEvent.KEYCODE_BACK) return true
        return super.dispatchKeyEvent(event)
    }

    private companion object {
        const val MIN_STATUS_BAR_DP = 24f
    }
}
