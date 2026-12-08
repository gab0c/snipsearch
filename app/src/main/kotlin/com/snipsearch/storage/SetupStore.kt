package com.snipsearch.storage

import android.content.Context
import android.content.SharedPreferences

/**
 * Setup flags: whether the setup slideshow has been shown, and whether the Quick Settings tile
 * was last seen in Quick Settings. Stores booleans only.
 */
internal class SetupStore(private val preferences: SharedPreferences) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(ProviderSelectionStore.PREFERENCES_NAME, Context.MODE_PRIVATE),
    )

    var setupShown: Boolean
        get() = read(SETUP_SHOWN_KEY)
        set(value) = preferences.edit().putBoolean(SETUP_SHOWN_KEY, value).apply()

    /** Set when System UI adds or shows the tile, cleared when the user removes it. */
    var tileAdded: Boolean
        get() = read(TILE_ADDED_KEY)
        set(value) = preferences.edit().putBoolean(TILE_ADDED_KEY, value).apply()

    private fun read(key: String): Boolean = try {
        preferences.getBoolean(key, false)
    } catch (_: ClassCastException) {
        false
    }

    private companion object {
        const val SETUP_SHOWN_KEY = "setup_shown"
        const val TILE_ADDED_KEY = "quick_settings_tile_added"
    }
}
