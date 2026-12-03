package com.snipsearch.storage

import android.content.Context
import com.snipsearch.search.BuiltInProviders
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ProviderSelectionStoreTest {
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences(ProviderSelectionStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
    @Before fun reset() { prefs.edit().clear().commit() }

    @Test fun defaultsAndSupportedSelectionsSurviveNewStore() {
        val store = ProviderSelectionStore(prefs)
        assertEquals(BuiltInProviders.GOOGLE, store.textProvider)
        assertEquals(BuiltInProviders.GOOGLE_LENS, store.visualProvider)
        for (preset in BuiltInProviders.textPresets) {
            store.textProvider = preset.config
            assertEquals(preset.config, ProviderSelectionStore(prefs).textProvider)
        }
        store.visualProvider = BuiltInProviders.GOOGLE_LENS
        assertEquals("google-lens", prefs.getString(ProviderSelectionStore.VISUAL_PROVIDER_KEY, null))
        assertEquals(setOf(ProviderSelectionStore.TEXT_PROVIDER_KEY, ProviderSelectionStore.VISUAL_PROVIDER_KEY), prefs.all.keys)
    }

    @Test fun corruptUnknownWrongCapabilityAndUnimplementedIdsFallBack() {
        val store = ProviderSelectionStore(prefs)
        for (id in listOf("", "unknown", "google-lens", "bing-visual", "yandex-images")) {
            prefs.edit().putString(ProviderSelectionStore.TEXT_PROVIDER_KEY, id).commit()
            assertEquals(BuiltInProviders.GOOGLE, store.textProvider)
        }
        for (id in listOf("unknown", "google", "bing-visual", "yandex-images")) {
            prefs.edit().putString(ProviderSelectionStore.VISUAL_PROVIDER_KEY, id).commit()
            assertEquals(BuiltInProviders.GOOGLE_LENS, store.visualProvider)
        }
        prefs.edit().putInt(ProviderSelectionStore.TEXT_PROVIDER_KEY, 7).putBoolean(ProviderSelectionStore.VISUAL_PROVIDER_KEY, true).commit()
        assertEquals(BuiltInProviders.GOOGLE, store.textProvider)
        assertEquals(BuiltInProviders.GOOGLE_LENS, store.visualProvider)
        store.textProvider = BuiltInProviders.DUCKDUCKGO
        store.textProvider = BuiltInProviders.DUCKDUCKGO.copy(textSearchUrlTemplate = "https://example.com/?q={searchTerms}")
        assertEquals(BuiltInProviders.DUCKDUCKGO, store.textProvider)
        store.visualProvider = BuiltInProviders.GOOGLE_LENS
        store.textProvider = BuiltInProviders.GOOGLE_LENS
        store.visualProvider = BuiltInProviders.GOOGLE
        assertEquals("duckduckgo", prefs.getString(ProviderSelectionStore.TEXT_PROVIDER_KEY, null))
        assertEquals("google-lens", prefs.getString(ProviderSelectionStore.VISUAL_PROVIDER_KEY, null))
    }
    @Test fun installedVisualCapabilityEnablesAllBuiltInImageDefaults() {
        val store = ProviderSelectionStore(prefs, supportsVisualSearch = true)
        assertEquals(listOf("google-lens", "yandex-images", "bing-visual"), store.supportedVisualProviders.map { it.id })
        for (provider in store.supportedVisualProviders) {
            store.visualProvider = provider
            assertEquals(provider, ProviderSelectionStore(prefs, supportsVisualSearch = true).visualProvider)
        }
        // A build without the image flow offers no inert selector and safely falls back to Lens.
        assertEquals(BuiltInProviders.GOOGLE_LENS, ProviderSelectionStore(prefs).visualProvider)
        store.visualProvider = BuiltInProviders.GOOGLE
        assertEquals(BuiltInProviders.BING_VISUAL, store.visualProvider)
    }

    @Test fun textRoutingDoesNotReadVisualPlatformCapabilities() {
        var reads = 0
        val store = ProviderSelectionStore(prefs) { reads++; true }
        assertEquals(BuiltInProviders.GOOGLE, store.textProvider)
        store.textProvider = BuiltInProviders.DUCKDUCKGO
        assertEquals(BuiltInProviders.DUCKDUCKGO, store.textProvider)
        assertEquals(0, reads)
        assertTrue(store.supportsVisualSearch)
        assertEquals(3, store.supportedVisualProviders.size)
        assertEquals(1, reads)
    }

    @Test fun contextStoreReadsTheInstalledManifestCapability() {
        val app = RuntimeEnvironment.getApplication()
        val info = org.robolectric.Shadows.shadowOf(app.packageManager)
            .getInternalMutablePackageInfo(app.packageName).applicationInfo!!
        val original = info.metaData
        try {
            info.metaData = android.os.Bundle().apply {
                putBoolean(ProviderSelectionStore.VISUAL_FEATURE_METADATA, true)
            }
            val enabled = ProviderSelectionStore(app)
            assertTrue(enabled.supportsVisualSearch)
            assertEquals(3, enabled.supportedVisualProviders.size)
            info.metaData = android.os.Bundle()
            assertFalse(ProviderSelectionStore(app).supportsVisualSearch)
            assertEquals(listOf(BuiltInProviders.GOOGLE_LENS), ProviderSelectionStore(app).supportedVisualProviders)
        } finally { info.metaData = original }
    }

}
