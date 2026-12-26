package com.snipsearch.ui.overlay

import android.app.Activity
import android.graphics.Insets
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.WebView
import android.widget.Button
import com.snipsearch.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class ResultsSheetTest {
    private class Page(activity: Activity) : WebView(activity) {
        val touches = mutableListOf<Pair<Int, Float>>()
        var above = false
        var loads = 0
        var historyDepth = 0
        override fun canGoBack() = historyDepth > 0
        override fun goBack() { historyDepth-- }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // ShadowWebView does not measure its native page; this touch-recording page does.
            setMeasuredDimension(View.MeasureSpec.getSize(widthMeasureSpec), View.MeasureSpec.getSize(heightMeasureSpec))
        }
        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            // The JVM WebView provider has no native frame; supply it for real ViewGroup hit tests.
            ReflectionHelpers.setField(this, "mLeft", left)
            ReflectionHelpers.setField(this, "mTop", top)
            ReflectionHelpers.setField(this, "mRight", right)
            ReflectionHelpers.setField(this, "mBottom", bottom)
        }
        override fun canScrollVertically(direction: Int) = direction < 0 && above
        override fun loadUrl(url: String) { loads++; super.loadUrl(url) }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            touches += event.actionMasked to event.y
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
    }
    private class Fixture(webAvailable: Boolean = true, committed: Boolean = true, fontScale: Float = 1f) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val page = Page(activity)
        val session = TextSearchSession(activity, cookies = immediateCookies(), online = { online }, createWebView = { created++; if (webAvailable) page else error("Unavailable") })
        var online = true
        var created = 0
        var dismissals = 0
        val sheet: ResultsSheet
        private var time = 1000L
        init {
            session.submit("hello")
            if (webAvailable && committed) shadowOf(page).webViewClient.onPageCommitVisible(page, session.target)
            val config = android.content.res.Configuration(activity.resources.configuration).apply { this.fontScale = fontScale }
            sheet = ResultsSheet(activity.createConfigurationContext(config), session) { dismissals++ }
            activity.setContentView(sheet, android.view.ViewGroup.LayoutParams(1000, 1000))
            shadowOf(Looper.getMainLooper()).idle()
            size(1000, 1000)

        }
        fun size(w: Int, h: Int) {
            sheet.layoutParams = sheet.layoutParams.apply { width = w; height = h }
            sheet.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            sheet.layout(0, 0, w, h)
        }
        val header get() = (sheet.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup
        fun texts(text: Int) = arrayListOf<View>().also {
            sheet.findViewsWithText(it, activity.getString(text), View.FIND_VIEWS_WITH_TEXT)
        }.filter { it.isShown }
        fun refresh() {
            sheet.updateContent(SheetThemeColors.DefaultDark)
            size(sheet.width, sheet.height)
        }
        fun fail(code: Int) {
            shadowOf(page).webViewClient.onReceivedError(page, mainFrame, android.webkit.SyntheticWebError(code))
            refresh()
        }
        fun touch(action: Int, y: Float, x: Float = 500f) {
            val event = MotionEvent.obtain(1000L, time, action, x, y, 0)
            time += 120
            sheet.dispatchTouchEvent(event)
            event.recycle()
        }
        fun idle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300)) }
    }

    private fun browserButton(sheet: ResultsSheet): Button {
        val views = arrayListOf<View>()
        sheet.findViewsWithText(views, sheet.context.getString(R.string.overlay_open_browser), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return views.single() as Button
    }

    @Test fun roundedSheetHasInsetButtonsAndKeepsBrowserArtworkSeparateFromTheArrow() {
        val f = Fixture()
        val column = f.sheet.getChildAt(0) as ViewGroup
        val header = column.getChildAt(0) as ViewGroup
        val clear = header.getChildAt(1)
        val back = header.getChildAt(2) as android.widget.ImageButton
        val browser = browserButton(f.sheet)
        val density = f.activity.resources.displayMetrics.density
        val radii = requireNotNull((column.background as GradientDrawable).cornerRadii)
        assertTrue(radii.take(4).all { it > 0f })
        assertTrue(radii.drop(4).all { it == 0f })
        assertTrue(browser.left > 0 && clear.right < header.width)
        assertEquals(browser.top, clear.top)
        assertTrue(browser.top >= header.getChildAt(0).bottom)
        assertTrue(browser.right < clear.left)
        // Text and image results share one header: back arrow, Open in browser, Clear.
        assertEquals(f.activity.getString(R.string.overlay_back_to_selection), back.contentDescription)
        assertEquals(R.drawable.ic_arrow_back, shadowOf(back.drawable).createdFromResId)
        assertEquals(browser.top, back.top)
        assertTrue(back.left > 0 && back.right < browser.left)
        assertTrue(browser.text.isEmpty())
        assertTrue(browser.height >= (48 * density).toInt())
        val icons = browser.compoundDrawablesRelative
        assertEquals(R.drawable.ic_browser, shadowOf(icons[0]).createdFromResId)
        assertEquals(R.drawable.ic_north_east, shadowOf(icons[2]).createdFromResId)
        assertTrue(icons[0].bounds.width() + icons[2].bounds.width() < browser.width - browser.paddingLeft - browser.paddingRight)
        val artwork = ColorDrawable(0xffdd0011.toInt())
        f.sheet.setBrowserIcon(artwork)
        for (surface in listOf(0xff101010.toInt(), 0xffffffff.toInt())) {
            val colors = SheetThemeColors(surface, 0xffeeeeee.toInt(), 0xff888888.toInt(), 0xff336699.toInt(), 0xffffffff.toInt())
            f.sheet.updateContent(colors)
            for (button in listOf(back, browser, clear)) {
                val ripple = button.background as RippleDrawable
                // Standard borderless icon buttons carry only a ripple mask and no filled circle/pill background.
                assertEquals(1, ripple.numberOfLayers)
                assertEquals(android.R.id.mask, ripple.getId(0))
            }
            assertSame(artwork, browser.compoundDrawablesRelative[0])
            assertSame(icons[2], browser.compoundDrawablesRelative[2])
            assertEquals(icons[0].bounds, artwork.bounds)
        }
        f.session.close()
    }

    @Test fun browserDragMovesTheSheetAndOnlyATapOpensTheSearch() {
        val f = Fixture()
        val browser = browserButton(f.sheet)
        val x = (browser.left + browser.right) / 2f
        val y = (browser.top + browser.bottom) / 2f
        val target = f.session.target
        f.touch(MotionEvent.ACTION_DOWN, f.sheet.sheetOffset + y, x)
        f.touch(MotionEvent.ACTION_MOVE, 300f, x)
        f.touch(MotionEvent.ACTION_UP, 200f, x)
        f.idle()
        assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
        assertNull(shadowOf(f.activity).nextStartedActivity)
        f.touch(MotionEvent.ACTION_DOWN, y, x)
        f.touch(MotionEvent.ACTION_UP, y, x)
        f.idle()
        val intent = shadowOf(f.activity).nextStartedActivity
        assertEquals(target, intent.dataString)
        assertNull(intent.`package`)
        assertFalse(intent.hasExtra(BrowserLinkLauncher.SESSION))
        assertEquals(1, f.dismissals)
    }

    @Test fun backGoesThroughThePageThenTheResultsThenTheOverlayAtEitherSize() {
        for (mode in ResultsPaneMode.entries) {
            val f = Fixture()
            val motion = OverlayMotion().apply { resultsSheet = f.sheet }
            val back = OverlayBackGesture({ motion }) { f.dismissals++ }
            f.sheet.settle(mode, animate = false)
            val rest = f.sheet.sheetOffset
            f.page.historyDepth = 2
            back.onStarted()
            back.onProgressed(.7f)
            back.onCancelled()
            assertEquals("an abandoned swipe goes nowhere", 2, f.page.historyDepth)
            back.onStarted()
            back.onProgressed(.7f)
            // Only the page changes, so neither the overlay ducks nor the sheet moves.
            assertEquals(1f, motion.emphasisTarget, 0f)
            assertEquals(rest, f.sheet.sheetOffset, .01f)
            back.onInvoked()
            assertEquals(1, f.page.historyDepth)
            back.onInvoked() // Three-button Back
            assertEquals(0, f.page.historyDepth)
            assertEquals(mode, f.sheet.mode)
            assertTrue(f.session.isOpen)

            back.onStarted()
            back.onProgressed(1f)
            assertEquals("the overlay stays, so it does not duck", 1f, motion.emphasisTarget, 0f)
            assertTrue("the sheet sinks", f.sheet.sheetOffset > rest)
            back.onCancelled()
            f.idle()
            assertEquals(rest, f.sheet.sheetOffset, .01f)
            assertTrue(f.session.isOpen)

            back.onStarted()
            back.onProgressed(1f)
            back.onInvoked()
            f.idle()
            assertFalse("the results closed", f.session.isOpen)
            assertEquals("SnipSearch stays open", 0, f.dismissals)

            motion.resultsSheet = null
            back.onStarted()
            back.onProgressed(1f)
            assertEquals(OverlayMotion.MIN_EMPHASIS, motion.emphasisTarget, 1e-6f)
            back.onInvoked()
            assertEquals(1, f.dismissals)
        }
    }

    @Test fun aBackSwipeNeverDoesMoreThanItsFeedbackShowed() {
        val f = Fixture()
        val motion = OverlayMotion().apply { resultsSheet = f.sheet }
        val back = OverlayBackGesture({ motion }) { f.dismissals++ }
        // The results close under the swipe, as when a cookie clear ends them.
        back.onStarted()
        f.session.close()
        motion.resultsSheet = null
        back.onInvoked()
        assertEquals(0, f.dismissals)

        // The page gains history under a swipe that already showed the sheet closing.
        val moved = Fixture()
        motion.resultsSheet = moved.sheet
        back.onStarted()
        moved.page.historyDepth = 1
        back.onInvoked()
        moved.idle()
        assertFalse(moved.session.isOpen)
        assertEquals(1, moved.page.historyDepth)
    }

    @Test fun aSecondBackWhileTheSheetLeavesClosesTheOverlay() {
        val f = Fixture()
        val motion = OverlayMotion().apply { resultsSheet = f.sheet }
        val back = OverlayBackGesture({ motion }) { f.dismissals++ }
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        back.onInvoked()
        // The page leaves with its sheet, and nothing on it reacts meanwhile.
        assertTrue(f.session.isOpen)
        f.touch(MotionEvent.ACTION_DOWN, 800f)
        f.touch(MotionEvent.ACTION_UP, 800f)
        assertTrue(f.page.touches.isEmpty())
        assertEquals(0, f.dismissals)
        back.onInvoked()
        assertEquals(1, f.dismissals)
        f.session.close()
    }

    @Test fun goingBackStopsASearchThatHasShownNothingAtOnce() {
        val f = Fixture(committed = false)
        assertTrue(f.sheet.goBack())
        assertFalse(f.session.isOpen)
        assertTrue(shadowOf(f.page).wasDestroyCalled())
    }

    @Test fun backArrowReturnsToTheSelectionWithoutDismissingTheAssistant() {
        val f = Fixture()
        val header = (f.sheet.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup
        val back = header.getChildAt(2)
        val x = (back.left + back.right) / 2f
        val y = f.sheet.sheetOffset + (back.top + back.bottom) / 2f
        f.touch(MotionEvent.ACTION_DOWN, y, x)
        f.touch(MotionEvent.ACTION_UP, y, x)
        f.idle()
        assertFalse(f.session.isOpen)
        assertEquals(0, f.dismissals)
        assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
        assertNull(shadowOf(f.activity).nextStartedActivity)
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
        f.sheet.updateContent(SheetThemeColors(0xff101010.toInt(), 0xffeeeeee.toInt(), 0xff445566.toInt(), 0xff336699.toInt(), 0xffffffff.toInt()))
        assertEquals(0xff445566.toInt(), clear.imageTintList?.defaultColor)
        f.sheet.updateContent(SheetThemeColors(0xffffffff.toInt(), 0xff000000.toInt(), 0xff774422.toInt(), 0xffaa3300.toInt(), 0xffffffff.toInt()))
        assertEquals(0xff774422.toInt(), clear.imageTintList?.defaultColor)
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
            f.sheet.updateContent(SheetThemeColors(0xff101010.toInt(), 0xffeeeeee.toInt(), 0xffaaaaaa.toInt(), 0xff336699.toInt(), 0xffffffff.toInt()))
            f.size(1000, 600)
            assertEquals(240f, f.sheet.sheetOffset, .01f)
            assertEquals(1, f.page.loads)
        } finally { f.session.close() }
    }

    @Test fun resizingDuringEntrancePreservesProgressAndTheSamePage() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val f = Fixture()
        try {
            repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            val midway = f.sheet.sheetOffset
            assertTrue(midway > 400f && midway < 1000f)
            f.size(1000, 600)
            assertEquals(midway * .6f, f.sheet.sheetOffset, .01f)
            f.idle()
            assertEquals(240f, f.sheet.sheetOffset, .01f)
            assertSame(f.page, f.session.webView)
            assertEquals(1, f.page.loads)
        } finally { f.session.close() }
    }

    @Test fun theBlankPageDoesNotFlashOrReceiveTapsWhileWaitingForContent() {
        val f = Fixture(committed = false)
        try {
            f.idle()
            assertEquals(0f, f.page.alpha, .01f)
            f.touch(MotionEvent.ACTION_DOWN, 800f)
            f.touch(MotionEvent.ACTION_UP, 800f)
            assertTrue(f.page.touches.isEmpty())
            // A finish without a separate commit callback must also reveal the page.
            shadowOf(f.page).webViewClient.onPageFinished(f.page, f.session.target)
            f.idle()
            assertEquals(1f, f.page.alpha, .01f)
        } finally { f.session.close() }
    }

    @Test fun navigationFadesOnlyTheLivePageAndNeverReloadsIt() {
        val f = Fixture()
        val client = shadowOf(f.page).webViewClient
        try {
            client.onPageCommitVisible(f.page, f.session.target)
            assertTrue(f.page.alpha > 0f && f.page.alpha < 1f)
            f.idle()
            assertEquals(1f, f.page.alpha, .01f)
            assertEquals(1, f.page.loads)
            f.session.close()
            client.onPageCommitVisible(f.page, "https://www.google.com/")
            assertEquals(1f, f.page.alpha, .01f)
        } finally { f.session.close() }
    }

    @Test fun disabledMotionShowsTheSheetAndPageImmediately() {
        val setScale = android.animation.ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
        setScale.isAccessible = true
        val scale = android.animation.ValueAnimator.getDurationScale()
        try {
            setScale.invoke(null, 0f)
            val f = Fixture()
            try {
                assertEquals(400f, f.sheet.sheetOffset, .01f)
                f.sheet.settle(ResultsPaneMode.FULL)
                assertEquals(0f, f.sheet.sheetOffset, .01f)
                shadowOf(f.page).webViewClient.onPageCommitVisible(f.page, f.session.target)
                assertEquals(1f, f.page.alpha, .01f)
            } finally { f.session.close() }
        } finally { setScale.invoke(null, scale) }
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

    @Test fun reducedDownwardSwipeReturnsToTheSelectionAndDestroysPage() {
        val f = Fixture()
        f.touch(MotionEvent.ACTION_DOWN, 750f)
        f.touch(MotionEvent.ACTION_MOVE, 850f)
        f.touch(MotionEvent.ACTION_UP, 900f)
        f.idle()
        assertEquals(0, f.dismissals)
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

    @Test
    @Config(qualifiers = "w1000dp-h1000dp-mdpi")
    fun swipesFromTheNavigationHandleMoveNeitherTheSheetNorThePage() {
        val f = Fixture()
        val strip = 100
        // The window's own insets, which the view reads through getRootWindowInsets().
        ReflectionHelpers.setField(
            ReflectionHelpers.callInstanceMethod<Any>(f.sheet, "getViewRootImpl"), "mLastWindowInsets",
            WindowInsets.Builder().setInsets(WindowInsets.Type.mandatorySystemGestures(), Insets.of(0, 0, 0, strip)).build(),
        )
        val stripTop = f.sheet.rootView.height - strip - IntArray(2).also(f.sheet::getLocationInWindow)[1]
        for (mode in listOf(ResultsPaneMode.REDUCED, ResultsPaneMode.FULL)) {
            f.sheet.settle(mode, animate = false)
            val offset = f.sheet.sheetOffset
            // A scrolled page keeps every swipe of its own at full size.
            f.page.above = mode == ResultsPaneMode.FULL
            for (end in listOf(MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP)) {
                f.page.touches.clear()
                f.touch(MotionEvent.ACTION_DOWN, stripTop + 50f)
                f.touch(MotionEvent.ACTION_MOVE, stripTop - 100f)
                f.touch(MotionEvent.ACTION_MOVE, stripTop - 200f)
                assertEquals(offset, f.sheet.sheetOffset, .01f)
                f.touch(end, stripTop - 200f)
                f.idle()
                assertEquals(offset, f.sheet.sheetOffset, .01f)
                assertEquals(mode, f.sheet.mode)
                assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), f.page.touches.map { it.first })
            }
        }
        // Just above the strip the reduced sheet still follows the finger, and a tap on it still lands.
        f.sheet.settle(ResultsPaneMode.REDUCED, animate = false)
        f.touch(MotionEvent.ACTION_DOWN, stripTop - 10f)
        f.touch(MotionEvent.ACTION_MOVE, stripTop - 110f)
        assertEquals(300f, f.sheet.sheetOffset, .01f)
        f.touch(MotionEvent.ACTION_CANCEL, stripTop - 110f)
        f.idle()
        f.page.touches.clear()
        f.touch(MotionEvent.ACTION_DOWN, stripTop + 50f)
        f.touch(MotionEvent.ACTION_UP, stripTop + 50f)
        f.idle()
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), f.page.touches.map { it.first })
        assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
        assertEquals(0, f.dismissals)
        f.session.close()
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
        browserButton(f.sheet).performClick()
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
            val button = browserButton(sheet)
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
                val button = browserButton(sheet)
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
            sheet.findViewsWithText(views, activity.getString(R.string.overlay_back_to_selection), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            val back = views.filterIsInstance<android.widget.ImageButton>().single()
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
        f.idle()
        assertFalse(f.session.isOpen)
        assertEquals(0, f.dismissals)
    }

    @Test fun sidewaysSwipesInTheReducedSheetBelongToThePage() {
        val f = Fixture()
        f.touch(MotionEvent.ACTION_DOWN, 800f, x = 800f)
        f.touch(MotionEvent.ACTION_MOVE, 830f, x = 700f)
        // Once the page has the gesture it keeps it, even if the finger then drifts down.
        f.touch(MotionEvent.ACTION_MOVE, 980f, x = 500f)
        f.touch(MotionEvent.ACTION_UP, 980f, x = 300f)
        f.idle()
        assertEquals(400f, f.sheet.sheetOffset, .01f)
        assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
        assertTrue(f.session.isOpen)
        assertEquals(
            listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP),
            f.page.touches.map { it.first },
        )
        // The grip still moves the sheet, however slanted the drag.
        f.touch(MotionEvent.ACTION_DOWN, 405f, x = 500f)
        f.touch(MotionEvent.ACTION_MOVE, 205f, x = 200f)
        f.touch(MotionEvent.ACTION_UP, 205f, x = 200f)
        f.idle()
        assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
        f.session.close()
    }

    @Test fun aLoadingLineShowsUntilTheTextResultsHaveLoaded() {
        val f = Fixture(committed = false)
        fun lines() = views(f.sheet).filterIsInstance<android.widget.ProgressBar>().filter { it.isShown }
        assertEquals(1, lines().size)
        shadowOf(f.page).webViewClient.onPageFinished(f.page, f.session.target)
        f.refresh()
        assertTrue(lines().isEmpty())
        f.session.close()
    }

    @Test fun aFailureNamesItsCauseAndOnlyOneMeansOffline() {
        val messages = mapOf(
            android.webkit.WebViewClient.ERROR_TIMEOUT to (R.string.overlay_search_timeout to R.string.overlay_search_retry_hint),
            android.webkit.WebViewClient.ERROR_HOST_LOOKUP to (R.string.overlay_search_unreachable to R.string.overlay_search_retry_hint),
            android.webkit.WebViewClient.ERROR_CONNECT to (R.string.overlay_search_unreachable to R.string.overlay_search_retry_hint),
            android.webkit.WebViewClient.ERROR_UNKNOWN to (R.string.overlay_search_unavailable to null),
        )
        for ((code, expected) in messages) {
            val (titleRes, hintRes) = expected
            val f = Fixture()
            f.fail(code)
            val title = f.activity.getString(titleRes, "Google")
            assertTrue(title, views(f.sheet).filterIsInstance<android.widget.TextView>().any { it.isShown && it.text.toString() == title })
            if (hintRes != null) {
                val hint = f.activity.getString(hintRes)
                assertTrue(hint, views(f.sheet).filterIsInstance<android.widget.TextView>().any { it.isShown && it.text.toString() == hint })
            }
            f.session.close()
        }
        val offline = Fixture()
        offline.online = false
        offline.fail(android.webkit.WebViewClient.ERROR_TIMEOUT)
        assertEquals(1, offline.texts(R.string.overlay_search_offline).size)
        assertEquals(1, offline.texts(R.string.overlay_search_offline_hint).size)
        offline.session.close()
    }

    @Test fun retryRepeatsTheSameSearchOnlyOnATapAndNeverOpensTheBrowser() {
        val f = Fixture()
        val target = f.session.target
        f.fail(android.webkit.WebViewClient.ERROR_CONNECT)
        f.idle()
        assertEquals("nothing is sent again by itself", 1, f.page.loads)
        // Body has Retry alone; back and browser stay in the header.
        val bodyButtons = views(f.sheet).filterIsInstance<Button>().filter { it.isShown && it.parent !== f.header }
        assertEquals(listOf(f.activity.getString(R.string.overlay_retry)), bodyButtons.map { it.text.toString() })
        assertTrue("the background keeps the label's side padding", bodyButtons.single().run { paddingLeft > paddingTop })
        assertEquals(View.VISIBLE, browserButton(f.sheet).visibility)

        f.online = false
        f.texts(R.string.overlay_retry).single().performClick()
        f.refresh()
        assertEquals(1, f.texts(R.string.overlay_search_offline).size)
        assertEquals(1, f.page.loads)
        assertNull(shadowOf(f.activity).nextStartedActivity)

        f.online = true
        f.texts(R.string.overlay_retry).single().performClick()
        assertEquals(target, f.session.target)
        assertEquals(2, f.page.loads)
        assertEquals("a fresh page has no failed one in its history", 2, f.created)
        assertTrue(f.session.loading)
        assertFalse(f.session.failed)
        assertNull(shadowOf(f.activity).nextStartedActivity)
        f.session.close()
    }

    @Test fun openInBrowserHandsOffTheCurrentNavigatedPage() {
        val f = Fixture()
        val navigated = "https://www.google.com/search?q=refined&tbm=nws"
        f.page.loadUrl(navigated)
        f.page.alpha = 1f
        f.refresh()
        browserButton(f.sheet).performClick()
        val intent = shadowOf(f.activity).nextStartedActivity
        assertEquals(navigated, intent.dataString)
        assertEquals(1, f.dismissals)
    }

    @Test fun dispatchApplyWindowInsetsStripsImeForEmbeddedWebView() {
        val f = Fixture()
        var receivedImeBottom = -1
        f.page.setOnApplyWindowInsetsListener { _, insets ->
            receivedImeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
            insets
        }
        f.sheet.dispatchApplyWindowInsets(
            WindowInsets.Builder()
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, 900))
                .build(),
        )
        assertEquals(0, receivedImeBottom)
        f.session.close()
    }

    @Test fun everyWayOutOfAFailureIsReachableInAShortReducedSheetAtDoubleTextSize() {
        val f = Fixture(fontScale = 2f)
        f.fail(android.webkit.WebViewClient.ERROR_CONNECT)
        f.size(400, 320)
        f.sheet.settle(ResultsPaneMode.REDUCED, animate = false)
        f.refresh()
        val retry = f.texts(R.string.overlay_retry).single()
        fun bottom() = IntArray(2).also(retry::getLocationInWindow)[1] + retry.height
        val screen = IntArray(2).also(f.sheet::getLocationInWindow)[1] + f.sheet.height
        assertTrue("retry starts below the short reduced sheet: ${bottom()} > $screen", bottom() > screen)
        // Dragging up scrolls the failure content instead of moving the sheet, until Retry shows.
        var drags = 0
        while (bottom() > screen && drags++ < 20) {
            f.touch(MotionEvent.ACTION_DOWN, 300f, x = 390f)
            f.touch(MotionEvent.ACTION_MOVE, 270f, x = 390f)
            f.touch(MotionEvent.ACTION_MOVE, 200f, x = 390f)
            f.touch(MotionEvent.ACTION_UP, 200f, x = 390f)
            f.idle()
        }
        assertTrue("${bottom()} <= $screen", bottom() <= screen)
        assertEquals(ResultsPaneMode.REDUCED, f.sheet.mode)
        assertTrue(retry.performClick())
        f.idle()
        assertFalse(f.session.failed)
        f.session.close()
    }

    @Test fun aSheetTooShortToReadOpensExpandedAndResizingKeepsTheSamePage() {
        val f = Fixture()
        // Folding to a short window, or losing height to the keyboard, expands a reduced sheet once.
        f.size(1000, 400)
        f.idle()
        assertEquals(ResultsPaneMode.FULL, f.sheet.mode)
        assertEquals(0f, f.sheet.sheetOffset, .01f)
        f.sheet.settle(ResultsPaneMode.REDUCED, animate = false)
        f.size(1000, 390)
        assertEquals("the user's own choice stays", ResultsPaneMode.REDUCED, f.sheet.mode)
        f.size(800, 1100)
        assertEquals(440f, f.sheet.sheetOffset, .01f)
        assertEquals(1, f.page.loads)
        assertSame(f.page, f.session.webView)

        val short = ResultsSheet(f.activity, f.session) {}
        f.activity.setContentView(short, ViewGroup.LayoutParams(1000, 400))
        short.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        short.layout(0, 0, 1000, 400)
        assertEquals("opens expanded", ResultsPaneMode.FULL, short.mode)
        f.session.close()
    }

    @Test fun theDismissActionNamesAndTakesTheWayBack() {
        val f = Fixture()
        val info = android.view.accessibility.AccessibilityNodeInfo()
        f.header.onInitializeAccessibilityNodeInfo(info)
        val dismiss = info.actionList.single { it.id == android.view.accessibility.AccessibilityNodeInfo.ACTION_DISMISS }
        assertEquals(f.activity.getString(R.string.overlay_back_to_selection), dismiss.label)
        assertTrue(f.header.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_DISMISS, null))
        f.idle()
        assertFalse(f.session.isOpen)
        assertEquals(0, f.dismissals)
    }

    private fun views(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()

    private companion object {
        val mainFrame = object : android.webkit.WebResourceRequest {
            override fun getUrl() = android.net.Uri.parse("https://www.google.com/search?q=hello")
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = false
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }
    }
}
