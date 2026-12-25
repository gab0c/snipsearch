package com.snipsearch.ui.overlay

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import com.snipsearch.R

/** Copies [text] exactly. False when Android has no clipboard or refused the write. */
internal fun Context.copyText(text: String): Boolean =
    copyClip(ClipData.newPlainText(getString(R.string.overlay_clip_label), text))

/**
 * Puts [clip] on the clipboard and returns whether it got there. Android drops a write it doesn't
 * allow without an error, so the clip's timestamp, which the system sets, has to change. Reading
 * the description shows no "pasted" notice. It needs window focus, which an overlay that closed
 * during a slow copy has lost: pass [focused] false to accept a write that can't be checked.
 */
internal fun Context.copyClip(clip: ClipData, focused: Boolean = true): Boolean = try {
    val clipboard = getSystemService(ClipboardManager::class.java)
    if (clipboard == null) false else {
        val before = clipboard.primaryClipDescription
        clipboard.setPrimaryClip(clip)
        clipWasWritten(before, clipboard.primaryClipDescription, focused)
    }
} catch (_: RuntimeException) {
    false
}

internal fun clipWasWritten(before: ClipDescription?, after: ClipDescription?, focused: Boolean): Boolean = when {
    after == null -> !focused
    // 0 means the system didn't stamp the clip, so there is nothing to compare.
    before == null || after.timestamp == 0L -> true
    else -> after.timestamp != before.timestamp
}
