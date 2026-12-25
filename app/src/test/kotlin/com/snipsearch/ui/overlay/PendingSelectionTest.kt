package com.snipsearch.ui.overlay

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PendingSelectionTest {
    @Test
    fun pendingSelectionReplacesReplaysOnceAndClearsOnInterruption() {
        val queue = PendingSelection()
        val drag = listOf(Offset.Zero, Offset(80f, 2f))
        queue.queue(drag, 1f, GestureIntent.Ambiguous)
        val tap = listOf(Offset(30f, 50f), Offset(30.5f, 50f))
        queue.clear()
        queue.queue(tap, 1f, GestureIntent.ClearSelection)
        assertEquals(listOf(tap.first()), queue.take()?.points)
        assertEquals(null, queue.take())
        queue.queue(drag, 1f, GestureIntent.Ambiguous)
        queue.clear()
        assertEquals(null, queue.take())
        queue.queue(tap, 1f, GestureIntent.ClearSelection, clears = true)
        assertEquals(PendingStroke(listOf(tap.first()), 1f, clears = true), queue.take())
    }
}
