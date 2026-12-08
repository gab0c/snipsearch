package com.snipsearch.assistant

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.FrameLayout

/**
 * Observe interaction without intercepting touches destined for Compose, WebView, or system UI.
 * While the overlay fades out, touches are swallowed so nothing under them acts.
 */
internal class SessionRootLayout(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    var onUserInteraction: (() -> Unit)? = null
    var acceptsTouches = true
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!acceptsTouches) return true
        if (event.actionMasked == MotionEvent.ACTION_DOWN) onUserInteraction?.invoke()
        return super.dispatchTouchEvent(event)
    }
}
