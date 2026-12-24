package com.snipsearch.ui.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.WindowInsets as ViewInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.ImageButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import com.snipsearch.R
import com.snipsearch.ui.theme.FADE_MILLIS
import com.snipsearch.ui.theme.SLIDE_MILLIS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max

internal enum class ResultsPaneMode { FULL, REDUCED }

/** What a [ResultsSheet] needs from the text or image search it shows. */
internal interface ResultsSheetSession {
    val isOpen: Boolean
    val failed: Boolean
    val loading: Boolean get() = false
    /** A still-blank WebView must not receive taps intended for the loading surface. */
    val waitingForPage: Boolean get() = false
    /** The search or results page that Open in browser hands off, if any. */
    val target: String?
    fun openInBrowser(context: Context, onOpened: () -> Unit) {
        val url = target ?: return
        if (BrowserLinkLauncher.openSearch(context, Uri.parse(url))) onOpened()
    }
    val canClearSession: Boolean
    fun clearSession(onComplete: (Boolean) -> Unit)
    fun noteInteraction()
    fun canScrollPageUp(): Boolean
    fun goBack(): Boolean = false
    /** Shows the session's content in [parent], or [fallback] when it has none. */
    fun renderInto(parent: ViewGroup, fallback: View)
    /** Ends the search, as swiping the reduced sheet down does. */
    fun close()
}

/** The host stays still; translating its child keeps touch coordinates and page layout stable. */
internal class ResultsSheet(
    context: Context,
    private val session: ResultsSheetSession,
    private val onDismiss: () -> Unit,
    initialMode: ResultsPaneMode = ResultsPaneMode.REDUCED,
    /** Names the back arrow, which ends the search and returns to the selection or crop. */
    @StringRes backLabel: Int = R.string.overlay_back_to_selection,
    /** Ends the overlay once Open in browser has handed the search off. */
    private val onHandoff: () -> Unit = onDismiss,
) : FrameLayout(context) {
    constructor(context: Context, session: TextSearchSession, onDismiss: () -> Unit) :
        this(context, session.asSheetSession(), onDismiss)

    /** System Back navigates the expanded page. The header arrow always ends the search. */
    fun goBack(): Boolean = mode == ResultsPaneMode.FULL && !dismissed && session.isOpen &&
        !session.failed && session.goBack()

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val flingSpeed = max(ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat(), 500f * density)
    private val surface = GradientDrawable().apply {
        val radius = dp(24).toFloat()
        cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
    }
    private val sheet = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = surface
    }
    private val header = FrameLayout(context)
    private val grip = View(context)
    private val clear = headerIcon(R.drawable.ic_clear_session, R.string.privacy_clear_session) {
        session.clearSession { success ->
            Toast.makeText(context, if (success) R.string.privacy_cleared else R.string.privacy_clear_failed, Toast.LENGTH_SHORT).show()
        }
    }
    private val back = headerIcon(R.drawable.ic_arrow_back, backLabel) { session.close() }
    private val body = FrameLayout(context)
    private val failure = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val failureScroll = ScrollView(context).apply {
        isFillViewport = true
        addView(failure, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val message = TextView(context).apply {
        setText(R.string.overlay_search_unavailable)
        setPadding(dp(16), dp(16), dp(16), dp(8))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val globe = requireNotNull(context.getDrawable(R.drawable.ic_browser)).mutate()
    private val arrow = requireNotNull(context.getDrawable(R.drawable.ic_north_east)).mutate().apply {
        setBounds(0, 0, dp(20), dp(20))
    }
    private val browser = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        contentDescription = context.getString(R.string.overlay_open_browser)
        tooltipText = contentDescription
        isFocusable = true
        setPadding(dp(12), 0, dp(12), 0)
        setOnClickListener { openBrowser() }
    }

    fun setBrowserIcon(icon: Drawable) {
        icon.setBounds(0, 0, dp(24), dp(24))
        browser.setCompoundDrawablesRelative(icon, null, arrow, null)
    }

    private val backToSelection = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        isAllCaps = false
        setText(R.string.overlay_back_to_selection)
        minWidth = dp(48)
        minHeight = dp(48)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnClickListener { session.close() }
    }
    /** The visible sheet owns this live region even while the WebView is loading. */
    private val statusAnnouncement = TextView(context).apply {
        setTextColor(android.graphics.Color.TRANSPARENT)
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var wasLoading = false
    private var animation: ValueAnimator? = null
    private var entered = false
    internal var mode = initialMode
        private set
    internal val sheetOffset: Float get() = sheet.translationY
    private var tracker: VelocityTracker? = null
    private var startX = 0f
    private var startY = 0f
    private var startOffset = 0f
    private var startMode = mode
    private var fromTab = false
    private var startedAtTop = false
    private var dragging = false
    private var moved = false
    private var pageOwnsGesture = false
    /** The finger landed on the navigation handle's strip, where swipes belong to the system. */
    private var fromHandle = false
    private var gestureActive = false
    private var dismissed = false
    private var generation = 0

    init {
        clipChildren = true
        clipToPadding = true
        sheet.accessibilityPaneTitle = context.getString(R.string.overlay_results_pane_title)
        addView(sheet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        header.contentDescription = context.getString(R.string.overlay_results_drag_tab)
        header.isFocusable = true
        header.minimumHeight = dp(48)
        header.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        header.accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
                info.stateDescription = modeStateDescription()
                val toggleLabel = context.getString(
                    if (mode == ResultsPaneMode.FULL) R.string.overlay_results_action_reduce
                    else R.string.overlay_results_action_expand,
                )
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, toggleLabel))
                info.addAction(
                    AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_DISMISS,
                        context.getString(R.string.overlay_results_action_close),
                    ),
                )
            }

            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                if (action == AccessibilityNodeInfo.ACTION_DISMISS) {
                    dismissed = true
                    session.close()
                    onDismiss()
                    return true
                }
                return super.performAccessibilityAction(host, action, args)
            }
        }
        // Keyboard/accessibility activation expands the pane without introducing visible controls.
        header.setOnClickListener { settle(if (mode == ResultsPaneMode.REDUCED) ResultsPaneMode.FULL else ResultsPaneMode.REDUCED) }
        header.stateDescription = modeStateDescription()
        grip.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        header.setPadding(dp(16), 0, dp(16), dp(8))
        header.addView(grip, LayoutParams(dp(40), dp(4), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(6)
        })
        header.addView(clear, LayoutParams(dp(48), dp(48), Gravity.END or Gravity.TOP).apply {
            topMargin = dp(12)
        })
        setBrowserIcon(globe)
        header.addView(back, LayoutParams(dp(48), dp(48), Gravity.START or Gravity.TOP).apply {
            topMargin = dp(12)
        })
        header.addView(browser, LayoutParams(dp(72), dp(48), Gravity.START or Gravity.TOP).apply {
            topMargin = dp(12)
            marginStart = dp(56)
        })
        sheet.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        sheet.addView(statusAnnouncement, LinearLayout.LayoutParams(1, 1))
        sheet.addView(body, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        failure.addView(message)
        failure.addView(backToSelection)
        updateContent(0xff202124.toInt(), 0xffffffff.toInt(), 0xff9ccbff.toInt())
    }

    private fun modeStateDescription(): String = context.getString(
        if (mode == ResultsPaneMode.FULL) R.string.overlay_results_state_full
        else R.string.overlay_results_state_reduced,
    )

    private fun dp(value: Int) = (value * density).toInt()

    /** A round monochrome header icon tinted to the theme; [label] is its accessible name and tooltip. */
    private fun headerIcon(@DrawableRes icon: Int, @StringRes label: Int, onClick: () -> Unit) =
        ImageButton(context, null, android.R.attr.borderlessButtonStyle).apply {
            setImageResource(icon)
            scaleType = android.widget.ImageView.ScaleType.CENTER
            contentDescription = context.getString(label)
            tooltipText = contentDescription
            setPadding(0, 0, 0, 0)
            setOnClickListener { onClick() }
        }

    private fun buttonBackground(background: Int, link: Int): RippleDrawable {
        val fill = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(Color(link).copy(alpha = .14f).compositeOver(Color(background)).toArgb())
        }
        return RippleDrawable(ColorStateList.valueOf(Color(link).copy(alpha = .24f).toArgb()), fill, null)
    }

    fun updateContent(background: Int, foreground: Int, link: Int) {
        surface.setColor(background)
        grip.background = GradientDrawable().apply { setColor(foreground); cornerRadius = dp(2).toFloat() }
        val showBrowser = session.target != null
        if (showBrowser && browser.visibility != View.VISIBLE) browser.fadeIn()
        browser.visibility = if (showBrowser) View.VISIBLE else View.GONE
        message.setTextColor(foreground)
        globe.setTint(link)
        arrow.setTint(link)
        browser.background = buttonBackground(background, link)
        clear.background = buttonBackground(background, link)
        backToSelection.setTextColor(link)
        clear.imageTintList = ColorStateList.valueOf(link)
        back.background = buttonBackground(background, link)
        back.imageTintList = ColorStateList.valueOf(link)
        clear.isEnabled = session.canClearSession
        clear.alpha = if (clear.isEnabled) 1f else .4f
        val previous = body.getChildAt(0)
        session.renderInto(body, failureScroll)
        if (previous !== failureScroll && failureScroll.parent === body) failureScroll.fadeIn()
        val loading = session.loading
        val nextStatus = when {
            !session.isOpen || session.failed -> ""
            loading -> context.getString(R.string.overlay_results_loading)
            wasLoading -> context.getString(R.string.overlay_results_loaded)
            else -> statusAnnouncement.text.toString()
        }
        wasLoading = loading && session.isOpen && !session.failed
        if (statusAnnouncement.text.toString() != nextStatus) {
            statusAnnouncement.text = nextStatus
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        gestureActive = false
        // Translate the already measured page once. IME resizes and loading updates must
        // never replay the entrance or recreate the WebView.
        if (!entered && w > 0 && h > 0) {
            entered = true
            sheet.translationY = h.toFloat()
            settle(mode)
        } else if (animation?.isRunning == true && oldh > 0) {
            // Insets can settle during the very first frames. Keep travelling from the
            // same fraction of the viewport instead of snapping to the destination.
            sheet.translationY *= h.toFloat() / oldh
        } else {
            animation?.cancel()
            sheet.translationY = offsetFor(mode)
        }
    }

    private fun offsetFor(target: ResultsPaneMode) = if (target == ResultsPaneMode.FULL) 0f else height * .4f

    internal fun settle(target: ResultsPaneMode, animate: Boolean = true) {
        animation?.cancel()
        mode = target
        header.stateDescription = modeStateDescription()
        val destination = offsetFor(target)
        if (!animate || height == 0 || !ValueAnimator.areAnimatorsEnabled() || sheet.translationY == destination) {
            sheet.translationY = destination
            return
        }
        animation = ValueAnimator.ofFloat(sheet.translationY / height, destination / height).apply {
            duration = SLIDE_MILLIS.toLong()
            interpolator = DecelerateInterpolator()
            addUpdateListener { sheet.translationY = height * (it.animatedValue as Float) }
            start()
        }
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        // WebView must not claim swipes that belong to the reduced sheet or top-of-page pull.
        if (gestureActive && (fromHandle || fromTab || startMode == ResultsPaneMode.REDUCED || startedAtTop) && !pageOwnsGesture) return
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A tap on a moving sheet must neither strand it halfway nor activate a
                // link or the frozen screen as the page slides under the finger.
                if (animation?.isRunning == true) {
                    return event.y >= minOf(sheet.translationY, offsetFor(mode))
                }
                if (event.y < sheet.translationY || dismissed) return false
                session.noteInteraction()
                generation++
                tracker?.recycle()
                tracker = VelocityTracker.obtain()
                startX = event.x; startY = event.y; startOffset = sheet.translationY; startMode = mode
                fromTab = event.y - sheet.translationY < header.height
                startedAtTop = !session.canScrollPageUp()
                fromHandle = isOnNavigationHandle(event.y)
                dragging = false; moved = false; pageOwnsGesture = false; gestureActive = true
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (abs(event.x - startX) > slop || abs(event.y - startY) > slop) moved = true
        }
        tracker?.addMovement(event)
        val tap = !session.failed && event.actionMasked == MotionEvent.ACTION_UP && gestureActive && !moved && !dragging && !fromTab && startMode == ResultsPaneMode.REDUCED
        val result = super.dispatchTouchEvent(event)
        if (tap) {
            val tapGeneration = generation
            // UP reaches the page at its original coordinates before translation changes.
            post { if (!dismissed && session.isOpen && generation == tapGeneration) settle(ResultsPaneMode.FULL) }
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            gestureActive = false
            tracker?.recycle(); tracker = null
        }
        return result
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val onButton = listOf(back, browser, clear).any {
                it.visibility == View.VISIBLE && event.x >= it.left && event.x <= it.right
            }
            return if (fromTab) !onButton else session.waitingForPage
        }
        if (event.actionMasked != MotionEvent.ACTION_MOVE || !gestureActive || pageOwnsGesture) return dragging
        val dx = event.x - startX
        val dy = event.y - startY
        if (abs(dx) <= slop && abs(dy) <= slop) return false
        // The system takes a Home or Recents swipe only after its first moves arrive here.
        // Hold both the sheet and the page still until then; taps still reach the page.
        if (fromHandle) return true
        val canDrag = fromTab || startMode == ResultsPaneMode.REDUCED ||
            (startedAtTop && dy > slop && abs(dy) > abs(dx) && !session.canScrollPageUp())
        if (!canDrag) { pageOwnsGesture = true; return false }
        dragging = true
        moveTo(event.y)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!gestureActive) return false
        if (fromHandle && moved) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.y - startY) > slop || abs(event.x - startX) > slop) { dragging = true; moved = true }
                if (dragging) moveTo(event.y)
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    tracker?.computeCurrentVelocity(1000)
                    finishDrag(event.y - startY, tracker?.yVelocity ?: 0f)
                } else if (fromTab) performTabClick()
            }
            MotionEvent.ACTION_CANCEL -> if (gestureActive) settle(startMode)
        }
        return true
    }

    private fun isOnNavigationHandle(y: Float): Boolean {
        val strip = rootWindowInsets?.getInsets(ViewInsets.Type.mandatorySystemGestures())?.bottom ?: 0
        val location = IntArray(2).also(::getLocationInWindow)
        return strip > 0 && location[1] + y >= rootView.height - strip
    }

    private fun performTabClick() { header.performClick() }
    private fun moveTo(y: Float) { sheet.translationY = (startOffset + y - startY).coerceIn(0f, height.toFloat()) }

    private fun finishDrag(distance: Float, velocity: Float) {
        val threshold = max(slop * 2f, height * .05f)
        val down = distance > threshold || (distance > slop && velocity > flingSpeed)
        val up = distance < -threshold || (distance < -slop && velocity < -flingSpeed)
        when {
            startMode == ResultsPaneMode.REDUCED && down -> {
                dismissed = true
                session.close()
                onDismiss()
            }
            startMode == ResultsPaneMode.REDUCED && up -> settle(ResultsPaneMode.FULL)
            startMode == ResultsPaneMode.FULL && down -> settle(ResultsPaneMode.REDUCED)
            else -> settle(startMode)
        }
    }

    private fun openBrowser() {
        session.openInBrowser(context) {
            dismissed = true
            session.close()
            onHandoff()
        }
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        browser.animate().cancel()
        failureScroll.animate().cancel()
        tracker?.recycle(); tracker = null
        gestureActive = false
        generation++
        super.onDetachedFromWindow()
    }
}

/** A committed page can already be interactive. Keep it visible throughout navigation. */
internal const val PAGE_START_ALPHA = .65f

internal fun View.fadeIn(from: Float = 0f) {
    animate().cancel()
    if (!ValueAnimator.areAnimatorsEnabled() || !isAttachedToWindow) {
        alpha = 1f
        return
    }
    alpha = from
    animate().alpha(1f).setDuration(FADE_MILLIS.toLong()).setInterpolator(DecelerateInterpolator()).start()
}

private fun TextSearchSession.asSheetSession(): ResultsSheetSession {
    val text = this
    return object : ResultsSheetSession {
        override val isOpen get() = text.isOpen
        override val failed get() = text.failed
        override val loading get() = text.loading
        override val waitingForPage get() = text.waitingForPage
        override val target get() = text.target
        override val canClearSession get() = text.canClearSession
        override fun clearSession(onComplete: (Boolean) -> Unit) = text.clearSession(onComplete)
        override fun noteInteraction() = text.noteInteraction()
        override fun canScrollPageUp() = text.canScrollPageUp()
        override fun goBack() = text.goBack()
        override fun renderInto(parent: ViewGroup, fallback: View) = text.renderInto(parent, fallback)
        override fun close() = text.close()
    }
}

/**
 * Draw the page behind the transparent gesture handle. Only reserve a surface strip for
 * system buttons and cutouts that actually obscure content. IME padding consumes its share.
 */
@Composable
internal fun ResultsSheetPane(
    sheet: ResultsSheet,
    surface: Color,
    modifier: Modifier = Modifier,
    update: (ResultsSheet) -> Unit,
) {
    val motion = LocalOverlayMotion.current
    DisposableEffect(motion, sheet) {
        motion?.resultsSheet = sheet
        onDispose { if (motion?.resultsSheet === sheet) motion.resultsSheet = null }
    }
    LaunchedEffect(sheet) {
        val icon = withContext(Dispatchers.IO) { BrowserLinkLauncher.defaultBrowserIcon(sheet.context.applicationContext) }
        if (icon != null) sheet.setBrowserIcon(icon)
    }
    // Travel down with the overlay's existing close fade. Session teardown, browser
    // handoff and cancellation still remove the actual page immediately.
    val exit = animateFloatAsState(
        if (motion?.exiting == true) 1f else 0f,
        tween(OverlayMotion.FADE_OUT_MILLIS, easing = FastOutLinearInEasing), label = "sheetExit",
    )
    Column(
        modifier
            .graphicsLayer { translationY = size.height * exit.value }
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .windowInsetsPadding(WindowInsets.ime),
    ) {
        AndroidView(factory = { sheet }, modifier = Modifier.fillMaxWidth().weight(1f), update = update)
        Box(
            Modifier
                .fillMaxWidth()
                .windowInsetsBottomHeight(WindowInsets.tappableElement.union(WindowInsets.displayCutout))
                .background(surface)
                // Part of the sheet: a touch here must not reach the screenshot beneath.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false).consume()
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    }
                },
        )
    }
}
