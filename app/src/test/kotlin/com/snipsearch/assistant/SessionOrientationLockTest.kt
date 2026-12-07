package com.snipsearch.assistant

import android.app.Activity
import android.app.Dialog
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
import android.view.Window
import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SessionOrientationLockTest {
    @Test fun lockHoldsUntilHideAndRelocksOnTheNextShow() {
        // A dialog window like the session's, counting the updates sent to window manager.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val window = Dialog(activity).window!!
        val dialog = window.callback
        var updates = 0
        window.callback = object : Window.Callback by dialog {
            override fun onWindowAttributesChanged(attrs: WindowManager.LayoutParams) {
                updates++
                dialog.onWindowAttributesChanged(attrs)
            }
        }
        val lock = SessionOrientationLock()

        lock.lock(window)
        lock.lock(window) // A capture request shows the session again.
        assertEquals(SCREEN_ORIENTATION_LOCKED, window.attributes.screenOrientation)
        assertEquals(1, updates)

        lock.release()
        lock.release() // Destroy after hide.
        assertEquals(SCREEN_ORIENTATION_UNSPECIFIED, window.attributes.screenOrientation)
        assertEquals(2, updates)

        lock.lock(window)
        assertEquals(SCREEN_ORIENTATION_LOCKED, window.attributes.screenOrientation)
        assertEquals(3, updates)
    }

    @Test fun hideAndDestroyWithUiDisabledLeaveTheWindowAlone() {
        // Triggers that do not open the overlay disable the UI, and getWindow() then throws.
        // A throw at the start of onHide would also skip the buffer scrub.
        val session = SnipVoiceInteractionSession(RuntimeEnvironment.getApplication())
        session.setUiEnabled(false)
        session.onHide()
        session.onDestroy()
    }
}
