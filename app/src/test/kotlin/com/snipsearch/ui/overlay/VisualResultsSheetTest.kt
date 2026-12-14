package com.snipsearch.ui.overlay

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import com.snipsearch.R
import com.snipsearch.search.WebViewFormUploadBridge
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import java.time.Duration
import java.util.concurrent.Executor

/**
 * The image results tray uses the text results sheet. The Compose pane builds it with
 * [visualResultsSheet]; this drives that sheet and the real session without Compose frames,
 * which never settle while the tray's indeterminate progress indicators animate.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class VisualResultsSheetTest {
    private class Page(context: Context) : WebView(context) {
        var uploads = 0
        var above = false
        override fun loadDataWithBaseURL(baseUrl: String?, data: String, mimeType: String?, encoding: String?, historyUrl: String?) {
            uploads++
            super.loadDataWithBaseURL(baseUrl, data, mimeType, encoding, historyUrl)
        }
        override fun canScrollVertically(direction: Int) = direction < 0 && above
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // ShadowWebView does not measure its native page; this touch-consuming page does.
            setMeasuredDimension(View.MeasureSpec.getSize(widthMeasureSpec), View.MeasureSpec.getSize(heightMeasureSpec))
        }
        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            // The JVM WebView provider has no native frame; supply it for real ViewGroup hit tests.
            org.robolectric.util.ReflectionHelpers.setField(this, "mLeft", left)
            org.robolectric.util.ReflectionHelpers.setField(this, "mTop", top)
            org.robolectric.util.ReflectionHelpers.setField(this, "mRight", right)
            org.robolectric.util.ReflectionHelpers.setField(this, "mBottom", bottom)
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            // Like a real page: it scrolls, so it asks ancestors not to intercept.
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
    }

    private class Fixture(provider: String = "google-lens") {
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val jobs = ArrayDeque<Runnable>()
        lateinit var page: Page
        private val cookies = immediateCookies()
        val session = VisualSearchSession(activity, cookies = cookies, online = { true },
            encodeExecutor = Executor { jobs.addLast(it) }, bridgeFactory = { callback ->
                WebViewFormUploadBridge(activity, isNetworkAvailable = { true }, cookieSessionManager = { cookies },
                    createWebView = { Page(activity).also { page = it } }, onStateChanged = callback)
            })
        val crop: Bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        val header = 24 * activity.resources.displayMetrics.density
        private var time = 1_000L
        lateinit var body: FrameLayout
        lateinit var sheet: ResultsSheet
        var backs = 0
        var handoffs = 0

        init {
            activity.getSharedPreferences("snipsearch_settings", Context.MODE_PRIVATE).edit().clear()
                .putString("default_visual_provider_id", provider).commit()
        }

        /** What the crop's Search tap does: start the search and show its tray. */
        fun search() {
            session.begin(crop)
            body = FrameLayout(activity)
            sheet = visualResultsSheet(activity, session, body, onBack = { backs++; session.cancel() }) { handoffs++ }
            activity.setContentView(sheet, ViewGroup.LayoutParams(1000, 1000))
            sheet.updateContent(0xff202124.toInt(), 0xffffffff.toInt(), 0xff9ccbff.toInt())
            shadowOf(Looper.getMainLooper()).idle()
            sheet.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY))
            sheet.layout(0, 0, 1000, 1000)
        }

        /** Finishes encoding; the pane then attaches the results page, as its AndroidView does. */
        fun encode() {
            jobs.removeFirst().run()
            idle()
            session.attachTo(body)
            sheet.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY))
            sheet.layout(0, 0, 1000, 1000)
        }

        fun touch(action: Int, y: Float, x: Float = 500f) {
            val event = MotionEvent.obtain(1_000L, time, action, x, y, 0)
            time += 120
            sheet.dispatchTouchEvent(event)
            event.recycle()
        }

        fun tapHeader() {
            val y = sheet.sheetOffset + header
            touch(MotionEvent.ACTION_DOWN, y)
            touch(MotionEvent.ACTION_UP, y)
            idle()
        }

        fun drag(fromY: Float, toY: Float) {
            touch(MotionEvent.ACTION_DOWN, fromY)
            touch(MotionEvent.ACTION_MOVE, (fromY + toY) / 2)
            touch(MotionEvent.ACTION_MOVE, toY)
            touch(MotionEvent.ACTION_UP, toY)
            idle()
        }

        fun idle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300)) }

        fun close() { session.close(); crop.recycle() }
    }

    @Test fun theTrayOpensFullyExpandedWhileTheCropIsStillLoading() {
        val f = Fixture()
        try {
            org.robolectric.shadows.ShadowChoreographer.setPaused(true)
            f.search()
            assertEquals(VisualSearchSession.Phase.PREPARING, f.session.phase)
            assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
            assertEquals(1000f, f.sheet.sheetOffset, .01f)
            repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            val midway = f.sheet.sheetOffset
            assertTrue("offset = $midway", midway > 0f && midway < 1000f)
            f.idle()
            assertEquals(0f, f.sheet.sheetOffset, .01f)
            f.encode()
            assertEquals(VisualSearchSession.Phase.RESULTS, f.session.phase)
            assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
            assertEquals(1, f.page.uploads)
            assertSame(f.body, f.page.parent)
        } finally { f.close() }
    }

    @Test fun collapsingAndExpandingByHeaderTapOrDragNeverUploadsAgain() {
        val f = Fixture()
        try {
            f.search()
            f.encode()
            f.tapHeader()
            assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
            assertEquals(400f, f.sheet.sheetOffset, .01f)
            f.tapHeader()
            assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
            f.drag(f.header, f.header + 300f)
            assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
            f.drag(400f + f.header, 100f)
            assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
            // Dragging up on a reduced page also expands it, as for text results.
            f.tapHeader()
            f.drag(800f, 500f)
            assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
            // A scrolled page keeps a downward drag; at its top the same drag reduces the sheet.
            f.page.above = true
            f.drag(500f, 800f)
            assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
            f.page.above = false
            f.drag(500f, 800f)
            assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
            assertTrue(f.jobs.isEmpty())
            assertEquals(1, f.page.uploads)
            assertEquals(VisualSearchSession.Phase.RESULTS, f.session.phase)
        } finally { f.close() }
    }

    @Test fun backToCropAndSwipingTheReducedTrayAwayReturnToTheSelection() {
        val f = Fixture()
        try {
            f.search()
            f.encode()
            val header = (f.sheet.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup
            val icons = (0 until header.childCount).map(header::getChildAt).filterIsInstance<ImageButton>()
            val clear = icons.single { it.contentDescription == f.activity.getString(R.string.privacy_clear_session) }
            assertEquals(R.drawable.ic_clear_session, shadowOf(clear.drawable).createdFromResId)
            // Back to crop is a back arrow named for TalkBack, not a text button.
            assertTrue((0 until header.childCount).map(header::getChildAt).filterIsInstance<Button>().all { it.text.isEmpty() })
            val back = icons.single { it.contentDescription == f.activity.getString(R.string.visual_cancel) }
            assertEquals(R.drawable.ic_arrow_back, shadowOf(back.drawable).createdFromResId)
            assertEquals(back.contentDescription, back.tooltipText)
            assertTrue(back.right <= clear.left)
            // A press on Back to crop is the button's, not a header toggle.
            val x = (back.left + back.right) / 2f
            f.touch(MotionEvent.ACTION_DOWN, f.header, x)
            f.touch(MotionEvent.ACTION_UP, f.header, x)
            f.idle()
            assertFalse(f.session.isOpen)
            assertEquals(1, f.backs)
            assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
            assertFalse(f.crop.isRecycled)

            f.search()
            f.encode()
            f.tapHeader()
            assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
            f.drag(400f + f.header, 700f)
            assertFalse(f.session.isOpen)
            assertEquals(2, f.backs)
            assertEquals(0, f.handoffs)
            assertTrue(f.jobs.isEmpty())
            assertFalse(f.crop.isRecycled)
        } finally { f.close() }
    }

    /** The header's Open in browser button, after the results page reported [page]. */
    private fun browserAfterResults(f: Fixture, page: android.net.Uri): Button {
        f.search()
        f.encode()
        val header = (f.sheet.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup
        val browser = (0 until header.childCount).map(header::getChildAt).filterIsInstance<Button>()
            .single { it.contentDescription == f.activity.getString(R.string.overlay_open_browser) }
        // Nothing to hand off until the upload's results page has loaded.
        assertEquals(View.GONE, browser.visibility)
        f.session.showResultsPage(page)
        f.sheet.updateContent(0xff202124.toInt(), 0xffffffff.toInt(), 0xff9ccbff.toInt())
        f.sheet.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY))
        f.sheet.layout(0, 0, 1000, 1000)
        return browser
    }

    @Test fun openInBrowserAppearsWithTheResultsPageAndHandsItOff() {
        val f = Fixture("yandex-images")
        try {
            val page = android.net.Uri.parse("https://yandex.com/images/search?rpt=imageview&cbir_id=synthetic")
            val browser = browserAfterResults(f, page)
            assertEquals(View.VISIBLE, browser.visibility)
            val header = browser.parent as ViewGroup
            val back = header.getChildAt(2)
            val clear = header.getChildAt(1)
            assertTrue(back.right <= browser.left && browser.right <= clear.left)
            val x = (browser.left + browser.right) / 2f
            f.touch(MotionEvent.ACTION_DOWN, f.header, x)
            f.touch(MotionEvent.ACTION_UP, f.header, x)
            f.idle()
            val intent = shadowOf(f.activity).nextStartedActivity
            assertEquals(page.toString(), intent.dataString)
            assertEquals(1, f.handoffs)
            assertFalse(f.session.isOpen)
            assertNull(f.session.resultsPage)
            assertEquals(1, f.page.uploads)
        } finally { f.close() }
    }

    /** The browser lacks the upload's WebView session, so Lens pages open without results (#89). */
    @Test fun googleLensResultsOfferNoOpenInBrowser() {
        val f = Fixture("google-lens")
        try {
            val browser = browserAfterResults(f, android.net.Uri.parse("https://www.google.com/search?vsrid=synthetic"))
            assertEquals(View.GONE, browser.visibility)
            assertNull(f.session.resultsPage)
            assertTrue(f.session.isOpen)
            assertNull(shadowOf(f.activity).nextStartedActivity)
        } finally { f.close() }
    }
}
