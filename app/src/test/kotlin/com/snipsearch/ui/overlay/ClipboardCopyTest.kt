package com.snipsearch.ui.overlay

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContextWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ClipboardCopyTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test fun copiesExactlyAndReportsAMissingClipboard() {
        assertTrue(context.copyText("My  folder\n"))
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        assertEquals("My  folder\n", clip?.getItemAt(0)?.text?.toString())
        val without = object : ContextWrapper(context) {
            override fun getSystemService(name: String): Any? = if (name == CLIPBOARD_SERVICE) null else super.getSystemService(name)
        }
        assertFalse(without.copyClip(ClipData.newPlainText("label", "text")))
    }

    @Test fun aRefusedWriteIsReported() {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        assertTrue(context.copyText("first"))
        val earlier = clipboard.primaryClipDescription
        // Android ignored the write, so the earlier copy, someone else's clip or nothing is there.
        assertFalse(clipWasWritten(1L, earlier, focused = true))
        assertFalse(clipWasWritten(1L, ClipDescription("label", arrayOf("text/plain")), focused = true))
        assertFalse(clipWasWritten(1L, null, focused = true))
        // Without focus the clipboard can't be read back.
        assertTrue(clipWasWritten(1L, null, focused = false))
    }

    @Test fun sensitiveCopySetsExtraWhilePreservingCopyMark() {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        assertTrue(context.copyText("WIFI:S:Cafe;P:secret;;", sensitive = true))
        val sensitiveExtras = clipboard.primaryClipDescription?.extras
        assertTrue(sensitiveExtras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true)
        assertTrue((sensitiveExtras?.getLong("com.snipsearch.COPY", 0L) ?: 0L) != 0L)

        assertTrue(context.copyText("Meeting Room B", sensitive = false))
        val plainExtras = clipboard.primaryClipDescription?.extras
        assertFalse(plainExtras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true)
        assertTrue((plainExtras?.getLong("com.snipsearch.COPY", 0L) ?: 0L) != 0L)
    }
}
