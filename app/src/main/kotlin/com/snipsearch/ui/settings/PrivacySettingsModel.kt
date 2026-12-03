package com.snipsearch.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.snipsearch.search.PrivacyPreferences

/**
 * Privacy screen state. The Strict switch is saved and applied as soon as it changes. The Smart
 * idle timeout is a draft until the user applies it, so partial keystrokes never change the
 * cookie policy. Switching modes discards the draft, valid or not, and keeps the last applied
 * timeout for when Smart retention is chosen again.
 */
internal class PrivacySettingsModel(
    private val prefs: PrivacyPreferences,
    private val applyPolicy: () -> Unit,
    initialDraft: String? = null,
) {
    var strict by mutableStateOf(prefs.strict); private set
    var savedMinutes by mutableStateOf(prefs.idleMinutes); private set
    var draft by mutableStateOf(initialDraft?.let(::sanitize) ?: savedMinutes.toString()); private set

    /** The draft as a valid timeout, or null while it is empty or out of range. */
    val draftMinutes: Int? get() = draft.toIntOrNull()?.takeIf { it in MIN_MINUTES..MAX_MINUTES }
    /** The draft equals the timeout in effect. */
    val isSaved: Boolean get() = draftMinutes == savedMinutes
    val canApply: Boolean get() = !strict && draftMinutes.let { it != null && it != savedMinutes }

    fun edit(text: String) { draft = sanitize(text) }

    fun changeStrict(value: Boolean) {
        if (value == strict) return
        prefs.strict = value
        strict = value
        draft = savedMinutes.toString()
        applyPolicy()
    }

    /** Applies a valid, changed draft once. Returns whether the policy changed. */
    fun applyTimeout(): Boolean {
        if (!canApply) return false
        val minutes = draftMinutes ?: return false
        prefs.idleMinutes = minutes
        savedMinutes = minutes
        draft = minutes.toString()
        applyPolicy()
        return true
    }

    private fun sanitize(text: String) = text.filter { it in '0'..'9' }.take(MAX_DIGITS)

    companion object {
        const val MIN_MINUTES = 1
        const val MAX_MINUTES = 1440
        private const val MAX_DIGITS = 4
    }
}
