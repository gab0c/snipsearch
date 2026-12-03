package com.snipsearch.ui.overlay

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.snapshots.Snapshot
import com.snipsearch.R
import com.snipsearch.search.CookieSessionManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import java.time.Duration

/** Exercises the pinned AndroidView snapshot observer in a real mounted composition. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class TextSearchCompositionTest {
    private fun frames() {
        repeat(8) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
        }
    }
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    private fun delayedSeed(accepted: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val callbacks = ArrayDeque<() -> Unit>()
        val cookies = CookieSessionManager(object : CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) { callbacks.addLast(done) }
            override fun seed(origin: String, done: (Boolean) -> Unit) { callbacks.addLast { done(accepted) } }
            override fun clearStorage() {}
        }, { false }, { 60_000L }, { 1_000L }, {}, { 1_500L })
        val session = TextSearchSession(activity, online = { true }, cookies = cookies)
        try {
            session.submit("synthetic")
            activity.setContent { TextSearchPane(session, {}) }
            frames()
            val root = activity.window.decorView
            val sheet = descendants(root).filterIsInstance<ResultsSheet>().single()
            assertTrue(sheet.isAttachedToWindow)
            val clear = descendants(sheet).filterIsInstance<android.widget.ImageButton>().single {
                it.contentDescription == activity.getString(R.string.privacy_clear_session)
            }
            assertFalse(clear.isEnabled)
            callbacks.removeFirst()()
            frames()
            assertTrue(clear.isEnabled)
            assertEquals(!accepted, session.failed)
            val browser = descendants(sheet).filterIsInstance<TextView>().filter {
                it.text.toString() == activity.getString(R.string.overlay_open_browser)
            }
            if (accepted) assertTrue(browser.none { it.isShown })
            else assertTrue("Failure must replace WebView with the browser fallback", browser.any { it.isShown })
            assertTrue(clear.performClick())
            frames()
            assertFalse(clear.isEnabled)
            while (callbacks.isNotEmpty()) callbacks.removeFirst()()
            frames()
        } finally {
            session.close()
            controller.pause().stop().destroy()
        }
    }
    @Test fun delayedBusyCompletionUpdatesMountedAndroidView() = delayedSeed(true)
    @Test fun delayedFailureShowsBrowserFallbackInMountedAndroidView() = delayedSeed(false)
}
