package com.snipsearch.ui.overlay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import com.snipsearch.search.CookieSessionManager
import com.snipsearch.search.UploadBridgeState
import com.snipsearch.search.UploadFailureReason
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

    private class Fixture(provider: String = "google-lens", private val cookies: CookieSessionManager = immediateCookies()) {
        val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val jobs = ArrayDeque<Runnable>()
        lateinit var page: Page
        var online = true
        val session = VisualSearchSession(activity, cookies = cookies, online = { online },
            encodeExecutor = Executor { jobs.addLast(it) }, bridgeFactory = { callback ->
                WebViewFormUploadBridge(activity, isNetworkAvailable = { true }, cookieSessionManager = { cookies },
                    createWebView = { Page(activity).also { page = it } }, onStateChanged = callback.also { deliver = it })
            })
        private lateinit var deliver: (UploadBridgeState) -> Unit

        fun fail(reason: UploadFailureReason) {
            deliver(UploadBridgeState.Failed(reason))
            refresh()
        }

        fun refresh() {
            sheet.updateContent(SheetThemeColors.DefaultDark)
            sheet.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY))
            sheet.layout(0, 0, 1000, 1000)
        }

        fun button(text: Int): Button? = arrayListOf<View>().also {
            sheet.findViewsWithText(it, activity.getString(text), View.FIND_VIEWS_WITH_TEXT)
        }.filterIsInstance<Button>().singleOrNull { it.isShown }

        fun shows(message: String) = arrayListOf<View>().also {
            sheet.findViewsWithText(it, message, View.FIND_VIEWS_WITH_TEXT)
        }.any { it.isShown }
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
            sheet.updateContent(SheetThemeColors.DefaultDark)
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
            assertFalse(f.session.pageCommitted)
            // Even a consent page with no browser target must be revealed and scrollable.
            f.session.showResultsPage(null)
            assertTrue(f.session.pageCommitted)
            assertNull(f.session.resultsPage)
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

            // A Back press takes the same way, at full size too.
            f.search()
            f.encode()
            f.session.showResultsPage(null)
            assertTrue(f.sheet.goBack())
            f.idle()
            assertFalse(f.session.isOpen)
            assertEquals(3, f.backs)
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
            .single()
        // Lens results belong to this session, so the browser has to upload the crop again.
        val label = if (f.session.isLens) R.string.overlay_search_again_browser else R.string.overlay_open_browser
        assertEquals(f.activity.getString(label), browser.contentDescription)
        assertEquals(browser.contentDescription, browser.tooltipText)
        assertEquals(
            if (f.session.isLens) R.drawable.ic_search else R.drawable.ic_north_east,
            shadowOf(browser.compoundDrawablesRelative[2]).createdFromResId,
        )
        // Nothing to hand off until the upload's results page has loaded.
        assertEquals(View.GONE, browser.visibility)
        f.session.showResultsPage(page)
        f.sheet.updateContent(SheetThemeColors.DefaultDark)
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

    @Test fun anUnreachableOrSlowEngineIsNamedAndNotReportedAsOffline() {
        val f = Fixture()
        try {
            val lens = "Google Lens"
            for ((reason, expected) in mapOf(
                UploadFailureReason.UNREACHABLE to (f.activity.getString(R.string.overlay_search_unreachable, lens) to f.activity.getString(R.string.overlay_search_retry_hint)),
                UploadFailureReason.TIMEOUT to (f.activity.getString(R.string.overlay_search_timeout, lens) to f.activity.getString(R.string.overlay_search_retry_hint)),
                UploadFailureReason.OFFLINE to (f.activity.getString(R.string.overlay_search_offline) to f.activity.getString(R.string.overlay_search_offline_hint)),
            )) {
                val (title, hint) = expected
                f.search()
                f.encode()
                f.fail(reason)
                assertTrue(title, f.shows(title))
                assertTrue(hint, f.shows(hint))
                assertNull("back stays in the header", f.button(R.string.visual_cancel))
                assertTrue("only a tap uploads again", f.jobs.isEmpty())
                assertTrue(requireNotNull(f.button(R.string.overlay_retry)).performClick())
                assertEquals(1, f.jobs.size)
                f.jobs.clear()
                f.session.cancel()
            }
        } finally { f.close() }
    }

    @Test fun clearingAgainAfterAFailedClearNeverUploadsTheImageAgain() {
        var broken = false
        var removals = 0
        var last = 1_000L
        val f = Fixture(cookies = CookieSessionManager(object : CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) {
                removals++
                if (broken) error("synthetic") else done()
            }
            override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
            override fun clearStorage() = Unit
        }, { false }, { 60_000L }, { last }, { last = it }, { 1_500L }))
        try {
            f.search()
            f.encode()
            val uploads = f.page.uploads
            broken = true
            f.session.clearSession()
            f.refresh()
            assertTrue(f.shows(f.activity.getString(R.string.overlay_image_clear_failed_title)))
            assertTrue(f.shows(f.activity.getString(R.string.overlay_image_clear_failed_hint)))
            val before = removals
            assertTrue(requireNotNull(f.button(R.string.overlay_clear_again)).performClick())
            f.refresh()
            assertEquals("cleared again", before + 1, removals)
            broken = false
            assertTrue(requireNotNull(f.button(R.string.overlay_clear_again)).performClick())
            f.idle()
            f.refresh()
            // Cleared at last. Only the separate search button may send the image.
            assertNull(f.button(R.string.overlay_clear_again))
            assertTrue(f.shows(f.activity.getString(R.string.visual_session_ended_title)))
            assertTrue(f.shows(f.activity.getString(R.string.visual_session_ended_hint)))
            assertEquals(VisualSearchSession.Phase.CLEARED, f.session.phase)
            assertTrue(f.jobs.isEmpty())
            assertEquals(uploads, f.page.uploads)
            assertTrue(requireNotNull(f.button(R.string.overlay_search_again)).performClick())
            assertEquals(1, f.jobs.size)
        } finally { f.close() }
    }

    @Test fun lensTapGivesOnlyTheDefaultBrowserATemporaryFormInsteadOfTheSessionUrl() {
        val f = Fixture()
        try {
            resolveLensBrowser(f.activity)
            val page = Uri.parse("https://www.google.com/search?vsrid=synthetic&gsessionid=private")
            val browser = browserAfterResults(f, page)
            assertEquals(View.VISIBLE, browser.visibility)
            assertTrue(f.jobs.isEmpty())
            assertNull(shadowOf(f.activity).nextStartedActivity)
            browser.performClick()
            browser.performClick()
            assertEquals(1, f.jobs.size)
            assertTrue(f.session.isOpen)
            f.jobs.removeFirst().run()
            f.idle()
            val intent = shadowOf(f.activity).nextStartedActivity
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("example.browser", intent.`package`)
            assertEquals("text/html", intent.type)
            assertEquals("content", intent.scheme)
            assertEquals("${f.activity.packageName}.lens", intent.data!!.authority)
            assertFalse(intent.dataString!!.contains("private"))
            assertNull(intent.extras)
            assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
            assertNotNull(LensBrowserHandoff.size(intent.data!!, "example.browser"))
            assertEquals(1, f.handoffs)
            assertFalse(f.session.isOpen)
            assertEquals(1, f.page.uploads)
        } finally { LensBrowserHandoff.clear(); f.close() }
    }

    @Test fun lensHidesBrowserForNonResultsAndCancelsAnOutstandingHandoffOnBack() {
        val f = Fixture()
        try {
            resolveLensBrowser(f.activity)
            val browser = browserAfterResults(f, Uri.parse("https://consent.google.com/m"))
            for (url in listOf(
                "https://sorry.google.com/search?vsrid=x", "https://lens.google.com/v3/upload",
                "https://www.google.com/search?q=x", "https://www.google.com/search?vsrid=",
                "https://www.google.com/url?vsrid=x", "https://www.google.com.evil.test/search?vsrid=x",
            )) {
                f.session.showResultsPage(Uri.parse(url))
                assertNull(url, f.session.resultsPage)
            }
            assertEquals(View.GONE, browser.visibility)
            f.session.showResultsPage(Uri.parse("https://www.google.com/search?vsrid=synthetic"))
            f.session.openLensInBrowser { fail() }
            f.session.cancel()
            f.jobs.removeFirst().run()
            f.idle()
            assertNull(shadowOf(f.activity).nextStartedActivity)
        } finally { f.close() }
    }

    @Test fun losingNetworkOrChangingPagesDuringLensEncodingDoesNotLaunchTheBrowser() {
        val f = Fixture()
        try {
            resolveLensBrowser(f.activity)
            val browser = browserAfterResults(f, Uri.parse("https://www.google.com/search?vsrid=synthetic"))
            browser.performClick()
            f.online = false
            f.jobs.removeFirst().run()
            f.idle()
            browser.performClick()
            assertTrue(f.jobs.isEmpty())
            f.online = true
            browser.performClick()
            f.session.showResultsPage(null)
            f.jobs.removeFirst().run()
            f.idle()
            assertTrue(f.session.isOpen)
            assertEquals(0, f.handoffs)
            assertNull(shadowOf(f.activity).nextStartedActivity)
        } finally { f.close() }
    }

    @Test fun noDefaultBrowserLeavesLensResultsAvailableWithoutLaunchingAChooser() {
        val f = Fixture()
        try {
            val browser = browserAfterResults(f, Uri.parse("https://www.google.com/search?vsrid=synthetic"))
            browser.performClick()
            f.jobs.removeFirst().run()
            f.idle()
            assertTrue(f.session.isOpen)
            assertEquals(0, f.handoffs)
            assertNull(shadowOf(f.activity).nextStartedActivity)
        } finally { f.close() }
    }
}
