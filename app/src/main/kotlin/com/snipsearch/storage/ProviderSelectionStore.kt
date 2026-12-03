package com.snipsearch.storage

import android.content.Context
import android.content.SharedPreferences
import com.snipsearch.search.BuiltInProviders
import com.snipsearch.search.SearchProviderConfig

/** Persists built-in preset IDs only. Never stores queries, pixels, or credentials. */
internal class ProviderSelectionStore(
    private val preferences: SharedPreferences,
    capabilityReader: () -> Boolean,
) {
    val supportsVisualSearch: Boolean by lazy(capabilityReader)

    constructor(preferences: SharedPreferences, supportsVisualSearch: Boolean = false) :
        this(preferences, { supportsVisualSearch })

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE),
        capabilityFor(context.applicationContext),
    )

    var textProvider: SearchProviderConfig
        get() {
            val id = readId(TEXT_PROVIDER_KEY)
            return BuiltInProviders.textPresets.firstOrNull { it.config.id == id }?.config ?: BuiltInProviders.GOOGLE
        }
        set(value) {
            val selected = BuiltInProviders.textPresets.firstOrNull { it.config == value }?.config
                ?: return
            preferences.edit().putString(TEXT_PROVIDER_KEY, selected.id).apply()
        }

    // Shared with the separately delivered crop-search flow; defaults remain valid in either build.
    var visualProvider: SearchProviderConfig
        get() {
            val id = readId(VISUAL_PROVIDER_KEY)
            return supportedVisualProviders.firstOrNull { it.id == id } ?: BuiltInProviders.GOOGLE_LENS
        }
        set(value) {
            val selected = supportedVisualProviders.firstOrNull { it == value } ?: return
            preferences.edit().putString(VISUAL_PROVIDER_KEY, selected.id).apply()
        }

    val supportedVisualProviders: List<SearchProviderConfig.BrowserFormVisualProvider>
        get() = if (supportsVisualSearch) BuiltInProviders.roadmapPresets.mapNotNull {
            it.config as? SearchProviderConfig.BrowserFormVisualProvider
        } else listOf(BuiltInProviders.GOOGLE_LENS)

    private fun readId(key: String): String? = try {
        preferences.getString(key, null)
    } catch (_: ClassCastException) {
        null
    }

    companion object {
        // Set only by the visual-flow implementation's manifest, keeping independent builds honest.
        const val VISUAL_FEATURE_METADATA = "com.snipsearch.VISUAL_SEARCH_AVAILABLE"
        private fun capabilityFor(context: Context): () -> Boolean = { visualSearchAvailable(context) }
        private fun visualSearchAvailable(context: Context): Boolean = try {
            context.packageManager.getApplicationInfo(context.packageName,
                android.content.pm.PackageManager.ApplicationInfoFlags.of(android.content.pm.PackageManager.GET_META_DATA.toLong()))
                .metaData?.getBoolean(VISUAL_FEATURE_METADATA, false) == true
        } catch (_: Exception) { false }

        const val PREFERENCES_NAME = "snipsearch_settings"
        const val TEXT_PROVIDER_KEY = "default_text_provider_id"
        const val VISUAL_PROVIDER_KEY = "default_visual_provider_id"
    }
}
