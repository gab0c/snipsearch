package com.snipsearch.ui.overlay

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class ResultsSheetTest {
    private class Page(activity: Activity) : WebView(activity) {
        val touches = mutableListOf<Pair<Int, Float>>()
        var above = false
        var loads = 0
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // ShadowWebView does not measure its native page; this touch-recording page does.
            setMeasuredDimension(View.MeasureSpec.getSize(widthMeasureSpec), View.MeasureSpec.getSize(heightMeasureSpec))
        }
        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            // The JVM WebView provider has no native frame; supply it for real ViewGroup hit tests.
            org.robolectric.util.ReflectionHelpers.setField(this, "mLeft", left)
            org.robolectric.util.ReflectionHelpers.setField(this, "mTop", top)
            org.robolectric.util.ReflectionHelpers.setField(this, "mRight", right)
            org.robolectric.util.ReflectionHelpers.setField(this, "mBottom", bottom)
        }
        override fun canScrollVertically(direction: Int) = direction < 0 && above
        override fun loadUrl(url: String) { loads++; super.loadUrl(url) }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            touches += event.actionMasked to event.y
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
    }
    private class Fixture(webAvailable: Boolean = true) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val page = Page(activity)
        val session = TextSearchSession(activity, cookies = immediateCookies(), online = { true }, createWebView = { if (webAvailable) page else error("Unavailable") })
        var dismissals = 0
        val sheet: ResultsSheet
        private var time = 1000L
        init {
            session.submit("hello")
            sheet = ResultsSheet(activity, session) { dismissals++ }
            activity.setContentView(sheet, android.view.ViewGroup.LayoutParams(1000, 1000))
            shadowOf(Looper.getMainLooper()).idle()
            size(1000, 1000)

        }
        fun size(w: Int, h: Int) {
            sheet.layoutParams = sheet.layoutParams.apply { width = w; height = h }
            sheet.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            sheet.layout(0, 0, w, h)
        }
        fun touch(action: Int, y: Float, x: Float = 500f) {
            val event = MotionEvent.obtain(1000L, time, action, x, y, 0)
            time += 120
            sheet.dispatchTouchEvent(event)
            event.recycle()
        }
        fun idle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300)) }
    }

    @Test fun clearButtonReceivesHeaderTapAndRevokesPageWithoutReload() {
        val f = Fixture()
        val column = f.sheet.getChildAt(0) as android.view.ViewGroup
        val header = column.getChildAt(0) as android.view.ViewGroup
        val clear = header.getChildAt(1)
        assertTrue(clear.isEnabled)
        assertEquals(View.VISIBLE, clear.visibility)
        val backViews = arrayListOf<View>()
        f.sheet.findViewsWithText(backViews, "Back to selection", View.FIND_VIEWS_WITH_TEXT)
        assertTrue(backViews.none { it.visibility == View.VISIBLE })
        val x = (clear.left + clear.right) / 2f
        val y = f.sheet.sheetOffset + header.height / 2f
        f.touch(MotionEvent.ACTION_DOWN, y, x)
        f.touch(MotionEvent.ACTION_UP, y, x)
        f.idle() // View posts touch-triggered performClick on the main looper.
        assertTrue(f.page.settings.blockNetworkLoads)
        assertEquals(1, f.page.loads)
        assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
        f.session.close()
    }

    @Test fun clearIsAThemeTintedIconWithItsLabelAndFullTouchTarget() {
        val f = Fixture()
        val column = f.sheet.getChildAt(0) as android.view.ViewGroup
        val header = column.getChildAt(0) as android.view.ViewGroup
        val clear = header.getChildAt(1) as android.widget.ImageButton
        assertEquals(f.activity.getString(com.snipsearch.R.string.privacy_clear_session), clear.contentDescription)
        assertEquals(com.snipsearch.R.drawable.ic_clear_session, shadowOf(clear.drawable).createdFromResId)
        val density = f.activity.resources.displayMetrics.density
        assertTrue(clear.width >= (48 * density).toInt() - 1 && clear.height >= (48 * density).toInt() - 1)
        f.sheet.updateContent(0xff101010.toInt(), 0xffeeeeee.toInt(), 0xff336699.toInt())
        assertEquals(0xff336699.toInt(), clear.imageTintList?.defaultColor)
        f.sheet.updateContent(0xffffffff.toInt(), 0xff000000.toInt(), 0xffaa3300.toInt())
        assertEquals(0xffaa3300.toInt(), clear.imageTintList?.defaultColor)
        f.session.close()
    }

    @Test fun reducedSheetSlidesInOnceAndDoesNotLetAnEarlyTapActivateThePage() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val f = Fixture()
        try {
            assertEquals(1000f, f.sheet.sheetOffset, .01f)
            repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            val midway = f.sheet.sheetOffset
            assertTrue("offset = $midway", midway > 400f && midway < 1000f)
            f.touch(MotionEvent.ACTION_DOWN, 950f)
            f.touch(MotionEvent.ACTION_UP, 950f)
            f.idle()
            assertTrue(f.page.touches.isEmpty())
            assertEquals(400f, f.sheet.sheetOffset, .01f)
            f.sheet.updateContent(0xff101010.toInt(), 0xffeeeeee.toInt(), 0xff336699.toInt())
            f.size(1000, 600)
            assertEquals(240f, f.sheet.sheetOffset, .01f)
            assertEquals(1, f.page.loads)
        } finally { f.session.close() }
    }

    @Test fun reducedTapReachesPageBeforeExpansionAndDoesNotReload() {
        val f = Fixture()
        assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
        assertEquals(400f, f.sheet.sheetOffset, .01f)
        f.touch(MotionEvent.ACTION_DOWN, 800f)
        f.touch(MotionEvent.ACTION_UP, 800f)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), f.page.touches.map { it.first })
        assertEquals(f.page.touches.first().second, f.page.touches.last().second, .01f)
        assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
        f.idle()
        assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
        assertEquals(0f, f.sheet.sheetOffset, .01f)
        assertEquals(1, f.page.loads)
    }

    @Test fun reducedSwipeInterceptsEvenIfWebViewDisallowsAndDoesNotTapExpand() {
        val f = Fixture()
        f.touch(MotionEvent.ACTION_DOWN, 800f)
        f.touch(MotionEvent.ACTION_MOVE, 650f)
        assertEquals(250f, f.sheet.sheetOffset, .01f)
        f.touch(MotionEvent.ACTION_UP, 600f)
        f.idle()
        assertTrue(f.page.touches.any { it.first == MotionEvent.ACTION_CANCEL })
        assertFalse(f.page.touches.any { it.first == MotionEvent.ACTION_MOVE || it.first == MotionEvent.ACTION_UP })
        assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
        assertEquals(0, f.dismissals)
    }

    @Test fun reducedDownwardSwipeDismissesWholeSessionAndDestroysPage() {
        val f = Fixture()
        f.touch(MotionEvent.ACTION_DOWN, 750f)
        f.touch(MotionEvent.ACTION_MOVE, 850f)
        f.touch(MotionEvent.ACTION_UP, 900f)
        f.idle()
        assertEquals(1, f.dismissals)
        assertFalse(f.session.isOpen)
        assertNull(f.session.target)
        assertNull(f.session.webView)
        assertTrue(shadowOf(f.page).wasDestroyCalled())
        assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
    }

    @Test fun fullDownAtPageTopReducesButScrolledPageKeepsGesture() {
        val top = Fixture()
        top.sheet.settle(ResultsPaneMode.FULL, animate = false)
        top.touch(MotionEvent.ACTION_DOWN, 500f)
        top.touch(MotionEvent.ACTION_MOVE, 650f)
        top.touch(MotionEvent.ACTION_UP, 700f)
        top.idle()
        assertEquals(ResultsPaneMode.REDUCED, top.sheet.mode)
        assertEquals(0, top.dismissals)
        assertTrue(top.page.touches.any { it.first == MotionEvent.ACTION_CANCEL })

        val scrolled = Fixture()
        scrolled.sheet.settle(ResultsPaneMode.FULL, animate = false)
        scrolled.page.above = true
        scrolled.touch(MotionEvent.ACTION_DOWN, 500f)
        scrolled.touch(MotionEvent.ACTION_MOVE, 650f)
        scrolled.touch(MotionEvent.ACTION_UP, 700f)
        scrolled.idle()
        assertEquals(ResultsPaneMode.FULL, scrolled.sheet.mode)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), scrolled.page.touches.map { it.first })
    }

    @Test fun fullUpwardSwipeScrollsPageAndTabCanReduceRegardlessOfPageScroll() {
        val f = Fixture()
        f.sheet.settle(ResultsPaneMode.FULL, animate = false)
        f.touch(MotionEvent.ACTION_DOWN, 700f)
        f.touch(MotionEvent.ACTION_MOVE, 500f)
        f.touch(MotionEvent.ACTION_UP, 450f)
        assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
        assertFalse(f.page.touches.any { it.first == MotionEvent.ACTION_CANCEL })
        f.page.above = true
        f.page.touches.clear()
        f.touch(MotionEvent.ACTION_DOWN, 10f)
        f.touch(MotionEvent.ACTION_MOVE, 160f)
        f.touch(MotionEvent.ACTION_UP, 210f)
        f.idle()
        assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
        assertTrue(f.page.touches.isEmpty())
    }

    @Test fun cancelledReducedDragSnapsBackAndResizePreservesFraction() {
        val f = Fixture()
        f.touch(MotionEvent.ACTION_DOWN, 800f)
        f.touch(MotionEvent.ACTION_MOVE, 600f)
        f.touch(MotionEvent.ACTION_CANCEL, 600f)
        f.idle()
        assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
        assertEquals(400f, f.sheet.sheetOffset, .01f)
        assertEquals(0, f.dismissals)
        f.size(600, 1200)
        assertEquals(480f, f.sheet.sheetOffset, .01f)
        f.sheet.settle(ResultsPaneMode.FULL, animate = false)
        f.size(600, 1000)
        assertEquals(0f, f.sheet.sheetOffset, .01f)
    }

    @Test fun resizeDuringDragCancelsItAndLateUpCannotDismiss() {
        val f = Fixture()
        f.touch(MotionEvent.ACTION_DOWN, 750f)
        f.touch(MotionEvent.ACTION_MOVE, 850f)
        f.size(600, 1200)
        f.touch(MotionEvent.ACTION_UP, 950f)
        f.idle()
        assertEquals(0, f.dismissals)
        assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
        assertEquals(480f, f.sheet.sheetOffset, .01f)
    }

    @Test fun fallbackBroomEndsTheSearchWithoutDismissingAndLeavesNothingToLaunch() {
        val f = Fixture(webAvailable = false)
        val column = f.sheet.getChildAt(0) as android.view.ViewGroup
        val header = column.getChildAt(0) as android.view.ViewGroup
        val clear = header.getChildAt(1)
        assertTrue(f.session.isOpen)
        assertTrue(clear.isEnabled)
        assertTrue(clear.performClick())
        f.idle()
        assertFalse(f.session.isOpen)
        assertNull(f.session.target)
        // Selection is kept: Clear ends the search but does not dismiss the overlay.
        assertEquals(0, f.dismissals)
        val views = arrayListOf<View>()
        f.sheet.findViewsWithText(views, "Open in browser", View.FIND_VIEWS_WITH_TEXT)
        views.forEach { it.performClick() }
        assertNull(shadowOf(f.activity).nextStartedActivity)
    }

    @Test fun onlineFailureOffersBrowserButtonWithTheSelectedProvidersUri() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = com.snipsearch.storage.ProviderSelectionStore(activity)
        store.textProvider = com.snipsearch.search.BuiltInProviders.DUCKDUCKGO
        try {
            val session = TextSearchSession(activity, online = { true }, cookies = immediateCookies(), createWebView = { error("Unavailable") })
            session.submit("synthetic query")
            val target = session.target
            var dismissed = false
            val sheet = ResultsSheet(activity, session) { dismissed = true }
            val views = arrayListOf<View>()
            sheet.findViewsWithText(views, "Open in browser", View.FIND_VIEWS_WITH_TEXT)
            val button = views.filterIsInstance<android.widget.Button>().single()
            assertTrue(button.isFocusable)
            val clearViews = arrayListOf<View>()
            sheet.findViewsWithText(clearViews, activity.getString(com.snipsearch.R.string.privacy_clear_session), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            assertTrue(clearViews.any { it.visibility == View.VISIBLE })
            assertNull(shadowOf(activity).nextStartedActivity)
            button.performClick()
            val intent = shadowOf(activity).nextStartedActivity
            assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
            assertEquals(target, intent.dataString)
            assertTrue(dismissed)
            assertFalse(session.isOpen)
        } finally { store.textProvider = com.snipsearch.search.BuiltInProviders.GOOGLE }
    }

    @Test fun refusedBrowserLaunchKeepsThePaneAndALaterLaunchStillWorks() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = com.snipsearch.storage.ProviderSelectionStore(activity)
        store.textProvider = com.snipsearch.search.BuiltInProviders.DUCKDUCKGO
        try {
            for (refusal in listOf<() -> Nothing>({ throw android.content.ActivityNotFoundException() }, { throw SecurityException() })) {
                var refusals = 1
                val launches = mutableListOf<android.content.Intent>()
                val context = object : android.content.ContextWrapper(activity) {
                    override fun startActivity(intent: android.content.Intent) {
                        if (refusals-- > 0) refusal()
                        launches += intent
                    }
                }
                val session = TextSearchSession(activity, online = { true }, cookies = immediateCookies(), createWebView = { error("Unavailable") })
                session.submit("synthetic query")
                val target = session.target
                var dismissals = 0
                val sheet = ResultsSheet(context, session) { dismissals++ }
                val views = arrayListOf<View>()
                sheet.findViewsWithText(views, "Open in browser", View.FIND_VIEWS_WITH_TEXT)
                val button = views.filterIsInstance<android.widget.Button>().single()
                org.robolectric.shadows.ShadowToast.reset()
                button.performClick()
                // Refused: a failure toast, and the pane, its target and the explicit search all stay.
                assertEquals(activity.getString(com.snipsearch.R.string.overlay_no_action_app),
                    org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
                assertEquals(0, dismissals)
                assertTrue(session.isOpen)
                assertEquals(target, session.target)
                assertTrue(launches.isEmpty())
                button.performClick()
                assertEquals(target, launches.single().dataString)
                assertEquals(1, dismissals)
                assertFalse(session.isOpen)
            }
        } finally { store.textProvider = com.snipsearch.search.BuiltInProviders.GOOGLE }
    }

    @Test fun browserBackPreservesAssistantAndAllowsAnotherExplicitSearch() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = com.snipsearch.storage.ProviderSelectionStore(activity)
        store.textProvider = com.snipsearch.search.BuiltInProviders.DUCKDUCKGO
        try {
            val session = TextSearchSession(activity, online = { true }, cookies = immediateCookies(), createWebView = { error("Unavailable") })
            session.submit("synthetic query")
            var dismissals = 0
            val sheet = ResultsSheet(activity, session) { dismissals++ }
            val views = arrayListOf<View>()
            sheet.findViewsWithText(views, "Back to selection", View.FIND_VIEWS_WITH_TEXT)
            val back = views.filterIsInstance<android.widget.Button>().single()
            assertEquals(View.VISIBLE, back.visibility)
            back.performClick()
            assertEquals(0, dismissals)
            assertFalse(session.isOpen)
            assertNull(session.target)
            assertNull(shadowOf(activity).nextStartedActivity)
            session.submit("adjusted selection")
            assertTrue(session.isOpen)
            assertTrue(session.target!!.contains("adjusted"))
            assertNull(session.webView)
            session.close()
        } finally { store.textProvider = com.snipsearch.search.BuiltInProviders.GOOGLE }
    }

    @Test fun failurePaneCanDismissWithoutAWebView() {
        val f = Fixture(webAvailable = false)
        assertNull(f.session.webView)
        f.touch(MotionEvent.ACTION_DOWN, 750f)
        f.touch(MotionEvent.ACTION_MOVE, 900f)
        f.touch(MotionEvent.ACTION_UP, 950f)
        assertEquals(1, f.dismissals)
    }
}
