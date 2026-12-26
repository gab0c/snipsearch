package com.snipsearch.ui.overlay

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.snipsearch.R
import com.snipsearch.ui.theme.appear
import com.snipsearch.ui.theme.rememberEntrance

/**
 * Image results in the same sheet as text results: it opens fully expanded and the header or a
 * reduced sheet drags between sizes. Whenever the sheet ends the search (any way back to the crop,
 * or the browser button just before [onHandoff] ends the overlay), it calls [onBack], which must
 * end [session].
 */
@Composable
internal fun VisualSearchPane(
    session: VisualSearchSession,
    onBack: () -> Unit,
    onHandoff: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val shapes = MaterialTheme.shapes
    val typography = MaterialTheme.typography
    val host = remember(session, context) {
        val body = ComposeView(context).apply {
            setContent { MaterialTheme(colors, shapes, typography) { VisualSearchBody(session) } }
        }
        visualResultsSheet(context, session, body, onBack, onHandoff)
    }
    val sheetColors = colors.sheetColors()
    ResultsSheetPane(host, colors.surface, modifier) {
        it.updateContent(sheetColors)
    }
}

/** The shared results sheet for an image search, fully expanded from the start. */
internal fun visualResultsSheet(
    context: Context,
    session: VisualSearchSession,
    body: View,
    onBack: () -> Unit,
    onHandoff: () -> Unit,
) = ResultsSheet(context, VisualSheetSession(session, body, onBack),
    initialMode = ResultsPaneMode.FULL, backLabel = R.string.visual_cancel, onHandoff = onHandoff)

/** Adapts the image search to the shared results sheet. */
private class VisualSheetSession(
    private val visual: VisualSearchSession,
    private val content: View,
    private val onBack: () -> Unit,
) : ResultsSheetSession {
    override val isOpen get() = visual.isOpen
    /** A status page with Retry, not results; a tap there must not expand the sheet. */
    override val failed get() = visual.failed
    override fun problem(context: Context): SheetProblem {
        val retry = SheetAction(R.string.overlay_retry, run = visual::retry)
        val searchAgain = SheetAction(R.string.overlay_search_again, enabled = !visual.clearingSession, run = visual::retry)
        fun problem(@StringRes title: Int, @StringRes hint: Int? = null, vararg actions: SheetAction) = SheetProblem(
            title = context.getString(title, visual.engineName),
            hint = hint?.let(context::getString),
            actions = actions.toList(),
        )
        return when (visual.phase) {
            VisualSearchSession.Phase.OFFLINE -> problem(
                R.string.overlay_search_offline,
                R.string.overlay_search_offline_hint,
                retry,
            )
            VisualSearchSession.Phase.UNREACHABLE -> problem(
                R.string.overlay_search_unreachable,
                R.string.overlay_search_retry_hint,
                retry,
            )
            VisualSearchSession.Phase.TIMED_OUT -> problem(
                R.string.overlay_search_timeout,
                R.string.overlay_search_retry_hint,
                retry,
            )
            VisualSearchSession.Phase.CLEARED -> when {
                visual.clearingSession -> problem(R.string.privacy_clearing, null, searchAgain)
                // Clearing and searching are separate: another try at clearing never uploads the image.
                visual.clearFailed -> problem(
                    R.string.overlay_image_clear_failed_title,
                    R.string.overlay_image_clear_failed_hint,
                    SheetAction(R.string.overlay_clear_again, filled = true) { visual.clearSession() },
                    SheetAction(R.string.overlay_search_again, enabled = !visual.clearingSession, filled = false, run = visual::retry),
                )
                else -> problem(R.string.visual_session_ended_title, R.string.visual_session_ended_hint, searchAgain)
            }
            else -> problem(R.string.overlay_search_unavailable, null, retry)
        }
    }
    override val loading get() = visual.phase == VisualSearchSession.Phase.PREPARING ||
        visual.phase == VisualSearchSession.Phase.RESULTS && !visual.pageCommitted
    override val waitingForPage get() = loading
    override val target: String? get() = visual.resultsPage?.toString()
    override val browserSearchesAgain get() = visual.isLens
    override val browserLabel get() = if (visual.isLens) R.string.overlay_search_again_browser else R.string.overlay_open_browser
    override fun openInBrowser(context: Context, onOpened: () -> Unit) {
        if (visual.isLens) visual.openLensInBrowser(onOpened) else super.openInBrowser(context, onOpened)
    }
    override val canClearSession get() = visual.canClearSession
    override fun clearSession(onComplete: (Boolean) -> Unit) = visual.clearSession(onComplete)
    // The upload bridge's page records its own touches for Smart retention.
    override fun noteInteraction() = Unit
    override fun canGoBack() = visual.canGoBack()
    override fun goBack() = visual.goBack()
    override fun canScrollPageUp() = visual.canScrollPageUp()
    override fun renderInto(parent: ViewGroup, fallback: View) {
        val shown = if (failed) fallback else content
        if (shown.parent === parent) return
        parent.removeAllViews()
        (shown.parent as? ViewGroup)?.removeView(shown)
        parent.addView(shown, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
    override fun close() = onBack()
}

/** The page under the sheet's header. The sheet itself draws the progress line and any problem. */
@Composable
private fun VisualSearchBody(session: VisualSearchSession) {
    Box(Modifier.fillMaxSize()) {
        if (session.phase == VisualSearchSession.Phase.PREPARING) {
            Box(Modifier.fillMaxWidth().padding(24.dp).appear(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.clearAndSetSemantics {})
            }
        }
        if (session.phase == VisualSearchSession.Phase.RESULTS) {
            // Only the fade restarts on navigation. Re-keying AndroidView would detach the page.
            val ready = session.pageCommitted
            val page = key(session.resultsPage) { rememberEntrance() }
            val reveal = if (ready) rememberEntrance() else null
            AndroidView(
                factory = { FrameLayout(it) },
                update = session::attachTo,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    alpha = (reveal?.value ?: 0f) * (PAGE_START_ALPHA + (1f - PAGE_START_ALPHA) * page.value)
                },
            )
        }
    }
}
