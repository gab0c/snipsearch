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

    @Test fun pageReachesTheGestureEdgeButClearsButtonsAndKeyboardWithoutAddingTheirHeights() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val session = TextSearchSession(activity, online = { true }, cookies = immediateCookies())
        try {
            lateinit var root: View
            session.submit("synthetic")
            activity.setContent {
                root = androidx.compose.ui.platform.LocalView.current
                TextSearchPane(session, {})
            }
            frames()
            val sheet = descendants(root).filterIsInstance<ResultsSheet>().single()
            sheet.settle(ResultsPaneMode.FULL, animate = false)
            fun checkBottom(nav: Int, buttons: Int, ime: Int, expectedGap: Int) {
                fun bottom(px: Int) = android.graphics.Insets.of(0, 0, 0, px)
                root.dispatchApplyWindowInsets(
                    android.view.WindowInsets.Builder()
                        .setInsets(android.view.WindowInsets.Type.navigationBars(), bottom(nav))
                        .setInsets(android.view.WindowInsets.Type.tappableElement(), bottom(buttons))
                        .setInsets(android.view.WindowInsets.Type.ime(), bottom(ime))
                        .build(),
                )
                frames()
                assertTrue(root.height > 0)
                assertEquals(root.height - expectedGap, sheet.height)
                assertEquals(0f, sheet.sheetOffset, .01f)
            }
            checkBottom(nav = 24, buttons = 0, ime = 0, expectedGap = 0)
            checkBottom(nav = 48, buttons = 48, ime = 0, expectedGap = 48)
            checkBottom(nav = 48, buttons = 48, ime = 180, expectedGap = 180)
            checkBottom(nav = 24, buttons = 0, ime = 0, expectedGap = 0)
        } finally {
            session.close()
            controller.pause().stop().destroy()
        }
    }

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
            assertTrue(browser.single().isShown)
            session.inspectWebView { assertEquals(accepted, it?.isShown == true) }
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
