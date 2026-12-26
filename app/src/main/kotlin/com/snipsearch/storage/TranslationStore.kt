package com.snipsearch.storage

import android.content.Context
import com.snipsearch.search.systemTranslationTarget

/** Configuration and the languages the user picked. No translation requests, replies or detected languages. */
internal class TranslationStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("translation", Context.MODE_PRIVATE)

    /** Whether the user agreed to send screen text to the remote provider [id]. */
    fun confirmed(id: String): Boolean = prefs.getBoolean("confirmed_$id", false)

    fun confirm(id: String) = prefs.edit().putBoolean("confirmed_$id", true).apply()

    /** Takes that agreement back, so the next use asks again. */
    fun withdraw(id: String) = prefs.edit().remove("confirmed_$id").apply()

    /** The provider of the last submission, or null before the first one. */
    var provider: String?
        get() = prefs.getString("provider", null)
        set(value) {
            if (value != null && value.matches(Regex("[a-z0-9-]{1,32}"))) prefs.edit().putString("provider", value).apply()
        }

    var target: String
        get() = prefs.getString("target", null) ?: systemTranslationTarget()
        set(value) {
            if (value != "auto" && value.matches(Regex("[a-z]{2,3}(-([A-Z]{2}|[0-9]{3}))?"))) {
                prefs.edit().putString("target", value).apply()
            }
        }

    /** The languages the user last picked by hand to translate from ([source]) or to, the latest first. */
    fun picked(source: Boolean): List<String> =
        prefs.getString(pickedKey(source), null).orEmpty().split(',').filter(TAG::matches).take(MAX_PICKED)

    fun addPicked(tag: String, source: Boolean) {
        if (!tag.matches(TAG)) return
        val tags = (listOf(tag) + picked(source)).distinct().take(MAX_PICKED)
        prefs.edit().putString(pickedKey(source), tags.joinToString(",")).apply()
    }

    private fun pickedKey(source: Boolean) = if (source) "picked_sources" else "picked_targets"

    private companion object {
        val TAG = Regex("[a-z]{2,3}(-([A-Z]{2}|[0-9]{3}))?")
        const val MAX_PICKED = 5
    }
}
