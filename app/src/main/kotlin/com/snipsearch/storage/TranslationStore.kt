package com.snipsearch.storage

import android.content.Context
import com.snipsearch.search.validLibreEndpoint

/** Configuration only. No translation requests, replies, detected languages or credentials. */
internal class TranslationStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("translation", Context.MODE_PRIVATE)

    val libre: Boolean get() = prefs.getBoolean("libre", false)
    val endpoint: String get() = prefs.getString("endpoint", null).orEmpty()
    val loopbackProxyPort: Int? get() = prefs.getInt("proxy_port", 0).takeUnless { it == 0 }

    var confirmed: Boolean
        get() = prefs.getBoolean("confirmed", false)
        set(value) = prefs.edit().putBoolean("confirmed", value).apply()

    var target: String
        get() = prefs.getString("target", null) ?: "es"
        set(value) {
            if (value != "auto" && value.matches(Regex("[a-z]{2,3}(-[A-Z]{2})?"))) {
                prefs.edit().putString("target", value).apply()
            }
        }

    /** Persist a complete, validated route atomically. Keep the last server when switching to Google. */
    fun save(useLibre: Boolean, url: String, port: Int?): Boolean {
        if (useLibre && (!validLibreEndpoint(url) || (port != null && port !in 1..65535))) return false
        val edit = prefs.edit().putBoolean("libre", useLibre)
        if (useLibre) edit.putString("endpoint", url).putInt("proxy_port", port ?: 0)
        if (useLibre != libre || (useLibre && (url != endpoint || port != loopbackProxyPort))) {
            edit.putBoolean("confirmed", false)
        }
        edit.apply()
        return true
    }
}
