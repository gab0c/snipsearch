package com.snipsearch.assistant

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.FrameLayout

/**
 * Observe interaction without intercepting touches destined for Compose, WebView, or system UI.
 * While the overlay fades out, touches and keys other than Back are swallowed so nothing acts.
 */
internal class SessionRootLayout(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    var onUserInteraction: (() -> Unit)? = null
    var acceptsInput = true
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!acceptsInput) return true
        if (event.actionMasked == MotionEvent.ACTION_DOWN) onUserInteraction?.invoke()
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!acceptsInput && event.keyCode != KeyEvent.KEYCODE_BACK) return true
        return super.dispatchKeyEvent(event)
    }
}
