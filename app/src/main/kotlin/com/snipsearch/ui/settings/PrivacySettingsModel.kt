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
    var draft by mutableStateOf(initialDraft ?: savedMinutes.toString()); private set
    /** The mode was switched on this screen, which also cleared cookies and site data. */
    var modeSwitched by mutableStateOf(false); private set

    /** The draft as a valid timeout, or null while it is empty, out of range or not a number. */
    val draftMinutes: Int? get() = parseMinutes(draft)
    /** The draft equals the timeout in effect. */
    val isSaved: Boolean get() = draftMinutes == savedMinutes
    val canApply: Boolean get() = !strict && draftMinutes.let { it != null && it != savedMinutes }

    /** Keeps what was typed or pasted, so an invalid value reads as invalid and never as another number. */
    fun edit(text: String) { draft = if (text.length <= MAX_DRAFT) text else text.take(MAX_DRAFT) + "…" }

    fun changeStrict(value: Boolean) {
        if (value == strict) return
        prefs.strict = value
        strict = value
        draft = savedMinutes.toString()
        modeSwitched = true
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

    companion object {
        const val MIN_MINUTES = 1
        const val MAX_MINUTES = 1440
        private const val MAX_DRAFT = 32

        /** Reads digits of any script. Anything but digits, apart from spaces and marks around them, is invalid. */
        internal fun parseMinutes(text: String): Int? {
            val digits = text.trim { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }
            if (digits.isEmpty()) return null
            var value = 0
            for (codePoint in digits.codePoints().toArray()) {
                val digit = Character.digit(codePoint, 10)
                if (digit < 0) return null
                value = value * 10 + digit
                if (value > MAX_MINUTES) return null
            }
            return value.takeIf { it >= MIN_MINUTES }
        }
    }
}
