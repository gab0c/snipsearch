package com.snipsearch.ui.overlay

import android.content.Context
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/**
 * Image results in the same sheet as text results: it opens fully expanded, the header or a
 * reduced sheet drags between sizes, and swiping the reduced sheet down returns to the crop.
 */
@Composable
internal fun VisualSearchPane(session: VisualSearchSession, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val shapes = MaterialTheme.shapes
    val typography = MaterialTheme.typography
    val back = remember(session, context) { backToCrop(context, session) }
    val host = remember(session, context) {
        val body = ComposeView(context).apply {
            setContent { MaterialTheme(colors, shapes, typography) { VisualSearchBody(session) } }
        }
        visualResultsSheet(context, session, body, back)
    }
    AndroidView(factory = { host }, modifier = modifier.fillMaxSize().safeDrawingPadding(), update = {
        back.setTextColor(colors.primary.toArgb())
        it.updateContent(colors.surface.toArgb(), colors.onSurface.toArgb(), colors.primary.toArgb())
    })
}

/** The shared results sheet for an image search, fully expanded from the start. */
internal fun visualResultsSheet(
    context: Context,
    session: VisualSearchSession,
    body: View,
    back: Button = backToCrop(context, session),
) = ResultsSheet(context, VisualSheetSession(session, body), onDismiss = {},
    initialMode = ResultsPaneMode.FULL, headerStart = back)

private fun backToCrop(context: Context, session: VisualSearchSession) =
    Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        isAllCaps = false
        setText(R.string.visual_cancel)
        minWidth = (48 * resources.displayMetrics.density).toInt()
        minHeight = (48 * resources.displayMetrics.density).toInt()
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setOnClickListener { session.cancel() }
    }

/** Adapts the image search to the shared results sheet. */
private class VisualSheetSession(
    private val visual: VisualSearchSession,
    private val content: View,
) : ResultsSheetSession {
    override val isOpen get() = visual.isOpen
    /** A status page with Retry, not results; a tap there must not expand the sheet. */
    override val failed get() = visual.phase != VisualSearchSession.Phase.PREPARING &&
        visual.phase != VisualSearchSession.Phase.RESULTS
    override val loading get() = visual.phase == VisualSearchSession.Phase.PREPARING || visual.isBridgeSubmitting
    override val target: String? get() = null
    override val canClearSession get() = visual.canClearSession
    override fun clearSession(onComplete: (Boolean) -> Unit) = visual.clearSession(onComplete)
    // The upload bridge's page records its own touches for Smart retention.
    override fun noteInteraction() = Unit
    override fun canScrollPageUp() = visual.canScrollPageUp()
    override fun renderInto(parent: ViewGroup, fallback: View) {
        if (content.parent === parent) return
        parent.removeAllViews()
        (content.parent as? ViewGroup)?.removeView(content)
        parent.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
    /** Swiping the reduced sheet away returns to the crop, as Back to crop does. */
    override fun close() = visual.cancel()
}

@Composable
private fun VisualSearchBody(session: VisualSearchSession) {
    Column(Modifier.fillMaxSize()) {
        if (session.phase == VisualSearchSession.Phase.PREPARING || session.isBridgeSubmitting) {
            val loadingLabel = stringResource(R.string.visual_loading)
            LinearProgressIndicator(
                Modifier
                    .fillMaxWidth()
                    .semantics {
                        contentDescription = loadingLabel
                        liveRegion = LiveRegionMode.Polite
                    },
            )
        }

        when (session.phase) {
            VisualSearchSession.Phase.PREPARING -> {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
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
            AndroidView(
                factory = { FrameLayout(it) },
                update = session::attachTo,
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        }
    }
}

@Composable
internal fun VisualSearchStatus(message: String, onRetry: () -> Unit, enabled: Boolean = true) {
    Column(
        Modifier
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
