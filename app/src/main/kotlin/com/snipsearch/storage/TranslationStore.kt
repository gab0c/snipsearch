package com.snipsearch.storage

import android.content.Context
import com.snipsearch.search.systemTranslationTarget

/** Configuration only. No translation requests, replies or detected languages. */
internal class TranslationStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("translation", Context.MODE_PRIVATE)

    /** Whether the user agreed to send screen text to the remote provider [id]. */
    fun confirmed(id: String): Boolean = prefs.getBoolean("confirmed_$id", false)

    fun confirm(id: String) = prefs.edit().putBoolean("confirmed_$id", true).apply()

    var target: String
        get() = prefs.getString("target", null) ?: systemTranslationTarget()
        set(value) {
            if (value != "auto" && value.matches(Regex("[a-z]{2,3}(-[A-Z]{2})?"))) {
                prefs.edit().putString("target", value).apply()
            }
        }
}
