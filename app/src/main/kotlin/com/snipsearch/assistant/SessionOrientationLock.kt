package com.snipsearch.assistant

import android.content.pm.ActivityInfo
import android.view.Window

/**
 * Keeps the display at the rotation the session opened in.
 *
 * The session window is not an activity, so it asks through its window attributes.
 * While a visible window above the apps requests [ActivityInfo.SCREEN_ORIENTATION_LOCKED],
 * window manager keeps the display at its current rotation, ahead of the sensor, the
 * user's rotation setting and the app underneath. `DisplayArea` exempts `LOCKED`
 * from the large-screen rule that ignores app orientation requests.
 *
 * A hidden window stops counting toward the display orientation, so the lock cannot
 * outlive the window. [release] still clears the request on hide and destroy, and the
 * next show locks to the rotation at that moment. The lock keeps its own reference to
 * the window because `VoiceInteractionSession.getWindow()` throws while the session's
 * UI is disabled.
 */
internal class SessionOrientationLock {
    private var window: Window? = null

    fun lock(window: Window) {
        this.window = window
        request(window, ActivityInfo.SCREEN_ORIENTATION_LOCKED)
    }

    fun release() {
        val held = window ?: return
        window = null
        request(held, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
    }

    private fun request(window: Window, orientation: Int) {
        val params = window.attributes
        if (params.screenOrientation == orientation) return
        params.screenOrientation = orientation
        window.attributes = params
    }
}
