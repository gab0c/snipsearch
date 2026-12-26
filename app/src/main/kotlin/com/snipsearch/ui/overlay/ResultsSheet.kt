package com.snipsearch.ui.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Insets as AndroidInsets
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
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
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.ImageButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import com.snipsearch.R
import com.snipsearch.search.UploadFailureReason
import com.snipsearch.ui.theme.FADE_MILLIS
import com.snipsearch.ui.theme.SLIDE_MILLIS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max

internal enum class ResultsPaneMode { FULL, REDUCED }

/** What the next Back press does: one level at a time. */
internal enum class BackLevel { PAGE, RESULTS, OVERLAY }

/** Theme roles passed from the active Compose theme into the native [ResultsSheet] views. */
internal data class SheetThemeColors(
    val surface: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val primary: Int,
    val onPrimary: Int,
) {
    companion object {
        val DefaultDark = SheetThemeColors(
            surface = 0xff202124.toInt(),
            onSurface = 0xffffffff.toInt(),
            onSurfaceVariant = 0xffcac4d0.toInt(),
            primary = 0xff9ccbff.toInt(),
            onPrimary = 0xff003258.toInt(),
        )
    }
}

internal fun ColorScheme.sheetColors() = SheetThemeColors(
    surface.toArgb(), onSurface.toArgb(), onSurfaceVariant.toArgb(), primary.toArgb(), onPrimary.toArgb(),
)

/** Why the sheet shows no results, and what the user can do about it besides header actions. */
internal class SheetProblem(
    val title: String,
    val hint: String? = null,
    val actions: List<SheetAction>,
)

internal class SheetAction(
    @param:StringRes val label: Int,
    val enabled: Boolean = true,
    val filled: Boolean = true,
    val run: () -> Unit,
)

/** What a [ResultsSheet] needs from the text or image search it shows. */
internal interface ResultsSheetSession {
    val isOpen: Boolean
    /** True when the sheet shows [problem] instead of results. */
    val failed: Boolean
    fun problem(context: Context): SheetProblem
    val loading: Boolean get() = false
    /**
     * Nothing has been drawn yet. A still-blank WebView must not receive taps intended for the
     * loading surface, and going back stops the search at once.
     */
    val waitingForPage: Boolean get() = false
    /** The search or results page the browser button hands off, if any. */
    val target: String?
    /** Says what the browser button opens or sends. */
    @get:StringRes val browserLabel: Int
    /** The browser button starts a new search instead of opening a page. */
    val browserSearchesAgain: Boolean get() = false
    fun openInBrowser(context: Context, onOpened: () -> Unit) {
        val url = target ?: return
        if (BrowserLinkLauncher.openSearch(context, Uri.parse(url))) onOpened()
    }
    val canClearSession: Boolean
    fun clearSession(onComplete: (Boolean) -> Unit)
    fun noteInteraction()
    fun canScrollPageUp(): Boolean
    fun canGoBack(): Boolean = false
    fun goBack(): Boolean = false
    /** Shows the session's content in [parent], or [fallback] when it has none. */
    fun renderInto(parent: ViewGroup, fallback: View)
    /** Ends the search and returns to the selection or crop. */
    fun close()
}

/** The host stays still; translating its child keeps touch coordinates and page layout stable. */
internal class ResultsSheet(
    context: Context,
    private val session: ResultsSheetSession,
    /** The size to open at. A window too short for a useful reduced sheet always opens expanded. */
    initialMode: ResultsPaneMode = ResultsPaneMode.REDUCED,
    /** Names every way back from the results: the arrow and the dismiss action. */
    @param:StringRes private val backLabel: Int = R.string.overlay_back_to_selection,
    /** Ends the overlay once the browser has taken the search. */
    private val onHandoff: () -> Unit,
) : FrameLayout(context) {
    constructor(context: Context, session: TextSearchSession, onHandoff: () -> Unit) :
        this(context, session.asSheetSession(), onHandoff = onHandoff)

    /** What Back does now, at either size: the page's own history first, then the results. */
    fun backLevel(): BackLevel = when {
        closing || !session.isOpen -> BackLevel.OVERLAY
        !session.failed && session.canGoBack() -> BackLevel.PAGE
        else -> BackLevel.RESULTS
    }

    /** Goes back one level. False when the sheet is already gone, so Back belongs to the overlay. */
    fun goBack(): Boolean {
        if (closing || !session.isOpen) return false
        if (session.failed || !session.goBack()) closeResults()
        return true
    }

    /** Sinks the sheet a little with a back swipe that will close it. */
    fun previewClose(progress: Float) {
        if (closing || animation?.isRunning == true) return
        sheet.translationY = offsetFor(mode) + dp(BACK_PREVIEW_DP) * progress.coerceIn(0f, 1f)
    }

    fun cancelClosePreview() = settle(mode)

    /**
     * Ends the search and uncovers the selection or crop. The page leaves with the sheet; a search
     * that has drawn nothing yet stops at once instead.
     */
    fun closeResults() {
        if (closing) return
        closing = true
        animation?.cancel()
        if (height == 0 || !isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled() || session.waitingForPage) {
            session.close()
            return
        }
        slideTo(height.toFloat(), AccelerateInterpolator()) { session.close() }
    }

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
            val result = when {
                success -> R.string.privacy_cleared
                // The results that could offer another try are gone.
                !session.isOpen -> R.string.overlay_clear_failed
                else -> R.string.privacy_clear_failed
            }
            Toast.makeText(context, result, if (success) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
        }
    }
    private val back = headerIcon(R.drawable.ic_arrow_back, backLabel) { closeResults() }
    private val body = FrameLayout(context)
    /** Over the page, so results never shift when it goes. The status announcement speaks for it. */
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        isIndeterminate = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }
    private val problemTitle = TextView(context).apply {
        textSize = 22f
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val problemHint = TextView(context).apply {
        textSize = 14f
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }
    private val problemText = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        isScreenReaderFocusable = true
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(problemTitle, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(problemHint, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
    }
    private val actionsContainer = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.START
    }
    private val failure = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.START
        setPadding(dp(16), dp(16), dp(16), dp(24))
        addView(problemText, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(actionsContainer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })
    }
    private val failureScroll = ScrollView(context).apply {
        isFillViewport = true
        addView(failure, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val globe = requireNotNull(context.getDrawable(R.drawable.ic_browser)).mutate()
    private val arrow = requireNotNull(context.getDrawable(R.drawable.ic_north_east)).mutate().apply {
        setBounds(0, 0, dp(20), dp(20))
    }
    private val searchAgain = requireNotNull(context.getDrawable(R.drawable.ic_search)).mutate().apply {
        setBounds(0, 0, dp(20), dp(20))
    }
    private var browserIcon: Drawable = globe
    private val browser = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        isFocusable = true
        setPadding(dp(12), 0, dp(12), 0)
        setOnClickListener { openBrowser() }
    }

    fun setBrowserIcon(icon: Drawable) {
        icon.setBounds(0, 0, dp(24), dp(24))
        browserIcon = icon
        showBrowserIcons()
    }

    /** An arrow leaves for a page; a magnifier searches again there. */
    private fun showBrowserIcons() =
        browser.setCompoundDrawablesRelative(browserIcon, null, if (session.browserSearchesAgain) searchAgain else arrow, null)

    private var shownActions = emptyList<Pair<Int, Boolean>>()

    /** Fills the failure pane with only the session's own actions; back and browser stay in the header. */
    private fun showProblem(colors: SheetThemeColors) {
        val problem = session.problem(context)
        if (problemTitle.text.toString() != problem.title) problemTitle.text = problem.title
        val hintText = problem.hint?.takeIf(String::isNotBlank)
        problemHint.visibility = if (hintText == null) View.GONE else View.VISIBLE
        if (problemHint.text.toString() != hintText.orEmpty()) problemHint.text = hintText.orEmpty()
        val combined = listOfNotNull(problem.title, hintText).joinToString(". ")
        if (problemText.contentDescription?.toString() != combined) {
            problemText.contentDescription = combined
        }
        val specs = problem.actions.map { it.label to it.filled }
        // Kept when nothing changed, so a screen reader or keyboard focus stays in place.
        if (specs != shownActions) {
            shownActions = specs
            actionsContainer.removeAllViews()
            specs.forEachIndexed { index, (label) ->
                actionsContainer.addView(
                    actionButton(label),
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        if (index > 0) topMargin = dp(4)
                    },
                )
            }
        }
        problem.actions.forEachIndexed { index, action ->
            val button = actionsContainer.getChildAt(index) as Button
            button.setTextColor(if (action.filled) colors.onPrimary else colors.primary)
            button.background = if (action.filled) filledActionBackground(colors) else textActionBackground(colors)
            // An inset background replaces the view's padding, so set it afterwards.
            val side = dp(if (action.filled) 24 else 12)
            button.setPadding(side, dp(10), side, dp(10))
            button.isEnabled = action.enabled
            button.alpha = if (action.enabled) 1f else .38f
            button.setOnClickListener { if (!closing) action.run() }
        }
    }

    private fun actionButton(@StringRes label: Int) = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        isAllCaps = false
        setText(label)
        textSize = 14f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        minWidth = dp(48)
        minHeight = dp(48)
        minimumWidth = dp(48)
        minimumHeight = dp(48)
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
    /** The results are on their way out: nothing on the sheet reacts any more. */
    private var closing = false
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
                        context.getString(backLabel),
                    ),
                )
            }

            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                if (action == AccessibilityNodeInfo.ACTION_DISMISS) {
                    closeResults()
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
        val content = FrameLayout(context)
        content.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        content.addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, dp(PROGRESS_DP), Gravity.TOP))
        sheet.addView(content, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        updateContent(SheetThemeColors.DefaultDark)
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

    private fun borderlessHeaderBackground(rippleColor: Int): RippleDrawable {
        val mask = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(android.graphics.Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(Color(rippleColor).copy(alpha = .12f).toArgb()), null, mask)
    }

    private fun filledActionBackground(colors: SheetThemeColors): Drawable {
        val fill = GradientDrawable().apply {
            cornerRadius = dp(100).toFloat()
            setColor(colors.primary)
        }
        val ripple = RippleDrawable(ColorStateList.valueOf(Color(colors.onPrimary).copy(alpha = .12f).toArgb()), fill, null)
        return InsetDrawable(ripple, 0, dp(4), 0, dp(4))
    }

    private fun textActionBackground(colors: SheetThemeColors): Drawable {
        val mask = GradientDrawable().apply {
            cornerRadius = dp(100).toFloat()
            setColor(android.graphics.Color.WHITE)
        }
        val ripple = RippleDrawable(ColorStateList.valueOf(Color(colors.primary).copy(alpha = .12f).toArgb()), null, mask)
        return InsetDrawable(ripple, 0, dp(4), 0, dp(4))
    }

    fun updateContent(colors: SheetThemeColors) {
        surface.setColor(colors.surface)
        grip.background = GradientDrawable().apply {
            setColor(Color(colors.onSurfaceVariant).copy(alpha = .4f).toArgb())
            cornerRadius = dp(2).toFloat()
        }
        val showBrowser = session.target != null
        if (showBrowser && browser.visibility != View.VISIBLE) browser.fadeIn()
        browser.visibility = if (showBrowser) View.VISIBLE else View.GONE
        val browserLabel = context.getString(session.browserLabel)
        if (browser.contentDescription != browserLabel) {
            browser.contentDescription = browserLabel
            browser.tooltipText = browserLabel
        }
        showBrowserIcons()
        problemTitle.setTextColor(colors.onSurface)
        problemHint.setTextColor(colors.onSurfaceVariant)
        globe.setTint(colors.onSurfaceVariant)
        arrow.setTint(colors.onSurfaceVariant)
        searchAgain.setTint(colors.onSurfaceVariant)
        browser.background = borderlessHeaderBackground(colors.onSurfaceVariant)
        clear.background = borderlessHeaderBackground(colors.onSurfaceVariant)
        progress.indeterminateTintList = ColorStateList.valueOf(colors.primary)
        if (session.isOpen && session.failed) showProblem(colors)
        clear.imageTintList = ColorStateList.valueOf(colors.onSurfaceVariant)
        back.background = borderlessHeaderBackground(colors.onSurfaceVariant)
        back.imageTintList = ColorStateList.valueOf(colors.onSurfaceVariant)
        clear.isEnabled = session.canClearSession
        clear.alpha = if (clear.isEnabled) 1f else .38f
        val previous = body.getChildAt(0)
        session.renderInto(body, failureScroll)
        if (previous !== failureScroll && failureScroll.parent === body) failureScroll.fadeIn()
        fitFailureToVisibleSheet()
        val loading = session.loading
        val showProgress = loading && session.isOpen && !session.failed
        if (showProgress && progress.visibility != View.VISIBLE) progress.fadeIn()
        progress.visibility = if (showProgress) View.VISIBLE else View.GONE
        val nextStatus = when {
            !session.isOpen || session.failed -> ""
            loading -> context.getString(R.string.overlay_results_loading)
            wasLoading -> context.getString(R.string.overlay_results_loaded)
            else -> statusAnnouncement.text.toString()
        }
        wasLoading = showProgress
        if (statusAnnouncement.text.toString() != nextStatus) {
            statusAnnouncement.text = nextStatus
        }
    }

    override fun dispatchApplyWindowInsets(insets: ViewInsets): ViewInsets {
        // ResultsSheetPane reserves WindowInsets.imeAnimationTarget below this sheet in a single
        // layout pass; strip IME insets here so the embedded WebView does not subtract the
        // keyboard height a second time and bounce its visualViewport during IME animations.
        val withoutIme = ViewInsets.Builder(insets)
            .setInsets(ViewInsets.Type.ime(), AndroidInsets.NONE)
            .build()
        return super.dispatchApplyWindowInsets(withoutIme)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        gestureActive = false
        // A window that folds, unfolds or loses height to the keyboard keeps the same page.
        val tooShort = !reducedIsUseful(h) && (oldh == 0 || reducedIsUseful(oldh))
        // Translate the already measured page once. IME resizes and loading updates must
        // never replay the entrance or recreate the WebView.
        if (!entered && w > 0 && h > 0) {
            entered = true
            sheet.translationY = h.toFloat()
            settle(if (tooShort) ResultsPaneMode.FULL else mode)
        } else if (closing) {
            if (oldh > 0) sheet.translationY *= h.toFloat() / oldh
        } else if (tooShort && mode == ResultsPaneMode.REDUCED) {
            if (oldh > 0) sheet.translationY *= h.toFloat() / oldh
            settle(ResultsPaneMode.FULL)
        } else if (animation?.isRunning == true && oldh > 0) {
            // Insets can settle during the very first frames. Keep travelling from the
            // same fraction of the viewport instead of snapping to the destination.
            sheet.translationY *= h.toFloat() / oldh
        } else {
            animation?.cancel()
            sheet.translationY = offsetFor(mode)
        }
        fitFailureToVisibleSheet()
    }

    /** Whether the part of the page a reduced sheet shows in [height] is tall enough to read. */
    private fun reducedIsUseful(height: Int): Boolean {
        val readable = dp(USEFUL_PAGE_DP) * resources.configuration.fontScale.coerceIn(1f, 1.5f)
        return height * REDUCED_FRACTION - header.measuredHeight >= readable
    }

    /** The rest of a reduced sheet is below the screen, so a problem's buttons must scroll above it. */
    private fun fitFailureToVisibleSheet() {
        val hidden = if (failureScroll.parent === body) offsetFor(mode).toInt() else 0
        if (body.paddingBottom != hidden) body.setPadding(0, 0, 0, hidden)
    }

    private fun offsetFor(target: ResultsPaneMode) = if (target == ResultsPaneMode.FULL) 0f else height * (1f - REDUCED_FRACTION)

    internal fun settle(target: ResultsPaneMode, animate: Boolean = true) {
        if (closing) return
        animation?.cancel()
        mode = target
        fitFailureToVisibleSheet()
        header.stateDescription = modeStateDescription()
        val destination = offsetFor(target)
        if (!animate || height == 0 || !ValueAnimator.areAnimatorsEnabled() || sheet.translationY == destination) {
            sheet.translationY = destination
            return
        }
        slideTo(destination, DecelerateInterpolator())
    }

    private fun slideTo(destination: Float, easing: TimeInterpolator, onArrived: () -> Unit = {}) {
        animation = ValueAnimator.ofFloat(sheet.translationY / height, destination / height).apply {
            duration = SLIDE_MILLIS.toLong()
            interpolator = easing
            addUpdateListener { sheet.translationY = height * (it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) { if (!cancelled) onArrived() }
            })
            start()
        }
    }

    /** Whether the page, or a problem too long for the sheet, has more above. */
    private fun canScrollUp() = if (session.failed) failureScroll.canScrollVertically(-1) else session.canScrollPageUp()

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
                    return event.y >= if (closing) sheet.translationY else minOf(sheet.translationY, offsetFor(mode))
                }
                if (event.y < sheet.translationY || closing) return false
                session.noteInteraction()
                generation++
                tracker?.recycle()
                tracker = VelocityTracker.obtain()
                startX = event.x; startY = event.y; startOffset = sheet.translationY; startMode = mode
                fromTab = event.y - sheet.translationY < header.height
                startedAtTop = !canScrollUp()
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
            post { if (!closing && session.isOpen && generation == tapGeneration && mode != ResultsPaneMode.FULL) settle(ResultsPaneMode.FULL) }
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
        val canDrag = when {
            fromTab -> true
            // Carousels, maps and other sideways gestures belong to the page at either size.
            abs(dx) >= abs(dy) -> false
            startMode == ResultsPaneMode.FULL -> startedAtTop && dy > 0 && !canScrollUp()
            // A problem taller than the reduced sheet scrolls to its buttons before the sheet moves.
            else -> !session.failed || !failureScroll.canScrollVertically(if (dy < 0) 1 else -1)
        }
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
            startMode == ResultsPaneMode.REDUCED && down -> closeResults()
            startMode == ResultsPaneMode.REDUCED && up -> settle(ResultsPaneMode.FULL)
            startMode == ResultsPaneMode.FULL && down -> settle(ResultsPaneMode.REDUCED)
            else -> settle(startMode)
        }
    }

    private fun openBrowser() {
        if (closing) return
        session.openInBrowser(context) {
            closing = true
            session.close()
            onHandoff()
        }
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        browser.animate().cancel()
        progress.animate().cancel()
        failureScroll.animate().cancel()
        tracker?.recycle(); tracker = null
        gestureActive = false
        generation++
        super.onDetachedFromWindow()
    }
}

/** How much of the window a reduced sheet covers. */
private const val REDUCED_FRACTION = .6f

/** A reduced sheet that shows less of the page than this, at normal text size, opens expanded. */
private const val USEFUL_PAGE_DP = 240

/** How far a full back swipe sinks a sheet it will close. */
private const val BACK_PREVIEW_DP = 72

/** Android's thin indeterminate line, with its own 3 dp of space above and below. */
private const val PROGRESS_DP = 10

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
        override val target get() = text.browserTarget
        override val browserLabel get() = R.string.overlay_open_browser
        override fun problem(context: Context): SheetProblem {
            val (title, hint) = when (text.failure) {
                UploadFailureReason.OFFLINE -> context.getString(R.string.overlay_search_offline) to
                    context.getString(R.string.overlay_search_offline_hint)
                UploadFailureReason.UNREACHABLE -> context.getString(R.string.overlay_search_unreachable, text.engineName) to
                    context.getString(R.string.overlay_search_retry_hint)
                UploadFailureReason.TIMEOUT -> context.getString(R.string.overlay_search_timeout, text.engineName) to
                    context.getString(R.string.overlay_search_retry_hint)
                else -> context.getString(R.string.overlay_search_unavailable) to null
            }
            return SheetProblem(title, hint, listOf(SheetAction(R.string.overlay_retry) { text.retry() }))
        }
        override val canClearSession get() = text.canClearSession
        override fun clearSession(onComplete: (Boolean) -> Unit) = text.clearSession(onComplete)
        override fun noteInteraction() = text.noteInteraction()
        override fun canScrollPageUp() = text.canScrollPageUp()
        override fun canGoBack() = text.canGoBack()
        override fun goBack() = text.goBack()
        override fun renderInto(parent: ViewGroup, fallback: View) = text.renderInto(parent, fallback)
        override fun close() = text.close()
    }
}

/**
 * Draw the page behind the transparent gesture handle. Reserve an opaque surface strip at the
 * bottom for the target IME height, system navigation buttons, and cutouts in one step (never
 * resizing the embedded WebView per animation frame).
 */
@OptIn(ExperimentalLayoutApi::class)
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
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
    ) {
        AndroidView(factory = { sheet }, modifier = Modifier.fillMaxWidth().weight(1f), update = update)
        Box(
            Modifier
                .fillMaxWidth()
                .windowInsetsBottomHeight(
                    WindowInsets.imeAnimationTarget
                        .union(WindowInsets.tappableElement)
                        .union(WindowInsets.displayCutout),
                )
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
