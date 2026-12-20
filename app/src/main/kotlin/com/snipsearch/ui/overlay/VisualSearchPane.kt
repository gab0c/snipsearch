package com.snipsearch.ui.overlay

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.snipsearch.R
import com.snipsearch.ui.theme.FADE_MILLIS
import com.snipsearch.ui.theme.appear
import com.snipsearch.ui.theme.rememberEntrance

/**
 * Image results in the same sheet as text results: it opens fully expanded and the header or a
 * reduced sheet drags between sizes. Whenever the sheet ends the search (Back to crop, swiping the
 * reduced sheet away, or Open in browser just before [onHandoff] ends the overlay), it calls
 * [onBack], which must end [session].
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
    ResultsSheetPane(host, colors.surface, modifier) {
        it.updateContent(colors.surface.toArgb(), colors.onSurface.toArgb(), colors.primary.toArgb())
    }
}

/** The shared results sheet for an image search, fully expanded from the start. */
internal fun visualResultsSheet(
    context: Context,
    session: VisualSearchSession,
    body: View,
    onBack: () -> Unit,
    onHandoff: () -> Unit,
) = ResultsSheet(context, VisualSheetSession(session, body, onBack), onDismiss = {},
    initialMode = ResultsPaneMode.FULL, backLabel = R.string.visual_cancel, onHandoff = onHandoff)

/** Adapts the image search to the shared results sheet. */
private class VisualSheetSession(
    private val visual: VisualSearchSession,
    private val content: View,
    private val onBack: () -> Unit,
) : ResultsSheetSession {
    override val isOpen get() = visual.isOpen
    /** A status page with Retry, not results; a tap there must not expand the sheet. */
    override val failed get() = visual.phase != VisualSearchSession.Phase.PREPARING &&
        visual.phase != VisualSearchSession.Phase.RESULTS
    override val waitingForPage get() = visual.phase == VisualSearchSession.Phase.RESULTS && !visual.pageCommitted
    override val loading get() = visual.phase == VisualSearchSession.Phase.PREPARING || waitingForPage
    override val target: String? get() = visual.resultsPage?.toString()
    override fun openInBrowser(context: Context, onOpened: () -> Unit) {
        if (visual.isLens) visual.openLensInBrowser(onOpened) else super.openInBrowser(context, onOpened)
    }
    override val canClearSession get() = visual.canClearSession
    override fun clearSession(onComplete: (Boolean) -> Unit) = visual.clearSession(onComplete)
    // The upload bridge's page records its own touches for Smart retention.
    override fun noteInteraction() = Unit
    override fun goBack() = visual.goBack()
    override fun canScrollPageUp() = visual.canScrollPageUp()
    override fun renderInto(parent: ViewGroup, fallback: View) {
        if (content.parent === parent) return
        parent.removeAllViews()
        (content.parent as? ViewGroup)?.removeView(content)
        parent.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
    /** Back to crop and swiping the reduced sheet away both return to the selection. */
    override fun close() = onBack()
}

@Composable
private fun VisualSearchBody(session: VisualSearchSession) {
    Box(Modifier.fillMaxSize()) {
        when (session.phase) {
            VisualSearchSession.Phase.PREPARING -> {
                Box(Modifier.fillMaxWidth().padding(24.dp).appear(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.clearAndSetSemantics {})
                }
            }
            VisualSearchSession.Phase.OFFLINE -> VisualSearchStatus(stringResource(R.string.visual_offline), session::retry)
            VisualSearchSession.Phase.CLEARED -> VisualSearchStatus(
                stringResource(if (session.clearingSession) R.string.privacy_clearing else if (session.clearFailed) R.string.privacy_clear_failed else R.string.visual_session_ended),
                session::retry, enabled = !session.clearingSession,
            )
            VisualSearchSession.Phase.ERROR -> VisualSearchStatus(stringResource(R.string.visual_error), session::retry)
            else -> Unit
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
        // Overlay progress so the page never shifts or relayouts when the upload finishes.
        AnimatedVisibility(
            visible = session.phase == VisualSearchSession.Phase.PREPARING ||
                (session.phase == VisualSearchSession.Phase.RESULTS && !session.pageCommitted),
            enter = fadeIn(tween(FADE_MILLIS)), exit = fadeOut(tween(FADE_MILLIS)),
        ) {
            val loadingLabel = stringResource(R.string.visual_loading)
            LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = loadingLabel })
        }
    }
}

@Composable
internal fun VisualSearchStatus(message: String, onRetry: () -> Unit, enabled: Boolean = true) {
    Column(
        Modifier
            .appear()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Button(
            onClick = onRetry,
            enabled = enabled,
            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
        ) {
            Text(stringResource(R.string.visual_retry))
        }
    }
}
