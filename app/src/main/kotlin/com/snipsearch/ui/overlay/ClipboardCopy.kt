package com.snipsearch.ui.overlay

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.os.SystemClock
import com.snipsearch.R

/** Copies [text] exactly. False when Android has no clipboard or refused the write. */
internal fun Context.copyText(text: String, sensitive: Boolean = false): Boolean =
    copyClip(ClipData.newPlainText(getString(R.string.overlay_clip_label), text), sensitive = sensitive)

/**
 * Puts [clip] on the clipboard and returns whether it got there. Android drops a write it doesn't
 * allow without an error, so the clip carries a number that has to come back with the clipboard's
 * description. Reading the description shows no "pasted" notice. It needs window focus, which an
 * overlay that closed during a slow copy has lost: pass [focused] false to accept a write that
 * can't be checked.
 */
internal fun Context.copyClip(clip: ClipData, focused: Boolean = true, sensitive: Boolean = false): Boolean = try {
    val clipboard = getSystemService(ClipboardManager::class.java)
    if (clipboard == null) false else {
        val mark = SystemClock.elapsedRealtimeNanos()
        clip.description.extras = PersistableBundle().apply {
            putLong(COPY_MARK, mark)
            if (sensitive) putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
        clipboard.setPrimaryClip(clip)
        clipWasWritten(mark, clipboard.primaryClipDescription, focused)
    }
} catch (_: RuntimeException) {
    false
}

/** Whether [found], the clipboard's description after a write, belongs to the clip marked [mark]. */
internal fun clipWasWritten(mark: Long, found: ClipDescription?, focused: Boolean): Boolean =
    if (found == null) !focused else found.extras?.getLong(COPY_MARK) == mark

private const val COPY_MARK = "com.snipsearch.COPY"
