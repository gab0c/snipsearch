package com.snipsearch.ui.overlay

import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.snipsearch.ui.theme.appear
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** A short message on the overlay. Showing the same text again starts its time over. */
internal class OverlayMessages {
    class Message(val text: String)

    var current by mutableStateOf<Message?>(null)
        private set

    fun show(text: String) { current = Message(text) }
    fun clear() { current = null }
}

/**
 * Shows the current message for a few seconds near the bottom of the screen, or near the top while
 * [toolbar] is in the way. It takes no touches. The caller announces it, so it has no semantics.
 */
@Composable
internal fun OverlayMessage(messages: OverlayMessages, toolbar: () -> Rect?, modifier: Modifier = Modifier) {
    val message = messages.current ?: return
    val context = LocalContext.current
    LaunchedEffect(message) {
        // Longer when the user asked Android for more time to read.
        val millis = context.getSystemService(AccessibilityManager::class.java)
            ?.getRecommendedTimeoutMillis(MESSAGE_MILLIS, FLAG_CONTENT_TEXT) ?: MESSAGE_MILLIS
        delay(millis.toLong())
        messages.clear()
    }
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier.layout { measurable, constraints ->
            val pill = measurable.measure(Constraints(maxWidth = constraints.maxWidth))
            layout(constraints.maxWidth, constraints.maxHeight) {
                val x = (constraints.maxWidth - pill.width) / 2
                val low = constraints.maxHeight - pill.height - 48.dp.roundToPx()
                val origin = coordinates?.let { it.localToRootOffset() } ?: 0
                val covered = toolbar()?.let { it.bottom > low + origin - 8.dp.toPx() && it.top < low + origin + pill.height + 8.dp.toPx() } == true
                // Below the corner controls: their 12 dp margin, 48 dp height and a gap.
                pill.place(x, if (covered) 72.dp.roundToPx() else low)
            }
        },
    ) {
        Text(
            message.text,
            Modifier
                .appear()
                .padding(horizontal = 24.dp)
                .widthIn(max = 420.dp)
                .shadow(6.dp, shape)
                .background(MaterialTheme.colorScheme.inverseSurface, shape)
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .clearAndSetSemantics {},
            color = MaterialTheme.colorScheme.inverseOnSurface,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
    }
}

private fun androidx.compose.ui.layout.LayoutCoordinates.localToRootOffset(): Int =
    localToRoot(androidx.compose.ui.geometry.Offset.Zero).y.roundToInt()

private const val MESSAGE_MILLIS = 4_000
