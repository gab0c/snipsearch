package com.snipsearch.ui.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.ImageButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.snipsearch.R
import kotlin.math.abs
import kotlin.math.max

internal enum class ResultsPaneMode { FULL, REDUCED }

/** What a [ResultsSheet] needs from the text or image search it shows. */
internal interface ResultsSheetSession {
    val isOpen: Boolean
    val failed: Boolean
    /** The search a browser handoff opens, if any. */
    val target: String?
    val canClearSession: Boolean
    fun clearSession(onComplete: (Boolean) -> Unit)
    fun noteInteraction()
    fun canScrollPageUp(): Boolean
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
    /** An optional header action at the start edge, such as Back to crop. */
    private val headerStart: View? = null,
) : FrameLayout(context) {
    constructor(context: Context, session: TextSearchSession, onDismiss: () -> Unit) :
        this(context, session.asSheetSession(), onDismiss)

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val flingSpeed = max(ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat(), 500f * density)
    private val sheet = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val header = FrameLayout(context)
    private val grip = View(context)
    private val clear = ImageButton(context, null, android.R.attr.borderlessButtonStyle).apply {
        // A monochrome broom tinted to the theme; the label stays the accessible name.
        setImageResource(R.drawable.ic_clear_session)
        scaleType = android.widget.ImageView.ScaleType.CENTER
        contentDescription = context.getString(R.string.privacy_clear_session)
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        setPadding(dp(12), 0, dp(12), 0)
        setOnClickListener {
            session.clearSession { success ->
                Toast.makeText(context, if (success) R.string.privacy_cleared else R.string.privacy_clear_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }
    private val body = FrameLayout(context)
    private val failure = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val message = TextView(context).apply { setText(R.string.overlay_search_unavailable); setPadding(dp(16), dp(16), dp(16), dp(8)) }
    private val browser = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        isAllCaps = false
        setText(R.string.overlay_open_browser)
        minHeight = dp(48)
        isFocusable = true
        setPadding(dp(16), dp(16), dp(16), dp(16))
        setOnClickListener { openBrowser() }
    }
    private val backToSelection = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        isAllCaps = false
        setText(R.string.overlay_back_to_selection)
        minHeight = dp(48)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnClickListener { session.close() }
    }
    private var animation: ValueAnimator? = null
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
    private var gestureActive = false
    private var dismissed = false
    private var generation = 0

    init {
        clipChildren = true
        clipToPadding = true
        addView(sheet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        header.contentDescription = context.getString(R.string.overlay_results_drag_tab)
        header.isFocusable = true
        header.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        // Keyboard/accessibility activation expands the pane without introducing visible controls.
        header.setOnClickListener { settle(if (mode == ResultsPaneMode.REDUCED) ResultsPaneMode.FULL else ResultsPaneMode.REDUCED) }
        header.addView(grip, LayoutParams(dp(40), dp(4), Gravity.CENTER))
        header.addView(clear, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48), Gravity.END))
        headerStart?.let { header.addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48), Gravity.START)) }
        sheet.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        sheet.addView(body, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        failure.addView(message)
        failure.addView(browser)
        failure.addView(backToSelection)
        updateContent(0xff202124.toInt(), 0xffffffff.toInt(), 0xff9ccbff.toInt())
    }

    private fun dp(value: Int) = (value * density).toInt()

    fun updateContent(background: Int, foreground: Int, link: Int) {
        sheet.setBackgroundColor(background)
        grip.background = GradientDrawable().apply { setColor(foreground); cornerRadius = dp(2).toFloat() }
        browser.visibility = if (session.target == null) View.GONE else View.VISIBLE
        message.setTextColor(foreground)
        browser.setTextColor(link)
        backToSelection.setTextColor(link)
        clear.imageTintList = android.content.res.ColorStateList.valueOf(link)
        clear.isEnabled = session.canClearSession
        clear.alpha = if (clear.isEnabled) 1f else .4f
        session.renderInto(body, failure)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        animation?.cancel()
        gestureActive = false
        sheet.translationY = offsetFor(mode)
    }

    private fun offsetFor(target: ResultsPaneMode) = if (target == ResultsPaneMode.FULL) 0f else height * .4f

    internal fun settle(target: ResultsPaneMode, animate: Boolean = true) {
        animation?.cancel()
        mode = target
        val destination = offsetFor(target)
        if (!animate || sheet.translationY == destination) { sheet.translationY = destination; return }
        animation = ValueAnimator.ofFloat(sheet.translationY, destination).apply {
            duration = 220
            addUpdateListener { sheet.translationY = it.animatedValue as Float }
            start()
        }
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        // WebView must not claim swipes that belong to the reduced sheet or top-of-page pull.
        if (gestureActive && (fromTab || startMode == ResultsPaneMode.REDUCED || startedAtTop) && !pageOwnsGesture) return
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.y < sheet.translationY || dismissed) return false
                session.noteInteraction()
                generation++
                animation?.cancel()
                tracker?.recycle()
                tracker = VelocityTracker.obtain()
                startX = event.x; startY = event.y; startOffset = sheet.translationY; startMode = mode
                fromTab = event.y - sheet.translationY < header.height
                startedAtTop = !session.canScrollPageUp()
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
            val onClear = fromTab && event.x >= clear.left && event.x <= clear.right
            val onStart = fromTab && headerStart?.let { it.visibility == View.VISIBLE && event.x >= it.left && event.x <= it.right } == true
            return fromTab && !onClear && !onStart
        }
        if (event.actionMasked != MotionEvent.ACTION_MOVE || !gestureActive || pageOwnsGesture) return dragging
        val dx = event.x - startX
        val dy = event.y - startY
        if (abs(dx) <= slop && abs(dy) <= slop) return false
        val canDrag = fromTab || startMode == ResultsPaneMode.REDUCED ||
            (startedAtTop && dy > slop && abs(dy) > abs(dx) && !session.canScrollPageUp())
        if (!canDrag) { pageOwnsGesture = true; return false }
        dragging = true
        moveTo(event.y)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!gestureActive) return false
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
        val target = session.target ?: return
        if (BrowserLinkLauncher.openSearch(context, Uri.parse(target))) {
            dismissed = true
            session.close()
            onDismiss()
        }
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        tracker?.recycle(); tracker = null
        gestureActive = false
        generation++
        super.onDetachedFromWindow()
    }
}

private fun TextSearchSession.asSheetSession(): ResultsSheetSession {
    val text = this
    return object : ResultsSheetSession {
        override val isOpen get() = text.isOpen
        override val failed get() = text.failed
        override val target get() = text.target
        override val canClearSession get() = text.canClearSession
        override fun clearSession(onComplete: (Boolean) -> Unit) = text.clearSession(onComplete)
        override fun noteInteraction() = text.noteInteraction()
        override fun canScrollPageUp() = text.canScrollPageUp()
        override fun renderInto(parent: ViewGroup, fallback: View) = text.renderInto(parent, fallback)
        override fun close() = text.close()
    }
}
