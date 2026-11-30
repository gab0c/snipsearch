package com.snipsearch.search

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PrivacyPreferencesTest {
    @Test fun defaultsBoundsAndRestartPersistOnlyNonsecretSettings() {
        val context = RuntimeEnvironment.getApplication()
        val raw = context.getSharedPreferences("snipsearch_settings", Context.MODE_PRIVATE)
        raw.edit().clear().commit()
        val prefs = PrivacyPreferences(context)
        assertFalse(prefs.strict)
        assertTrue(prefs.confirmBeforeUpload)
        assertEquals(30, prefs.idleMinutes)
        prefs.idleMinutes = 0
        assertEquals(1, prefs.idleMinutes)
        prefs.idleMinutes = 2000
        assertEquals(1440, prefs.idleMinutes)
        prefs.strict = true
        prefs.confirmBeforeUpload = false
        prefs.lastUse = 123L
        val restarted = PrivacyPreferences(context)
        assertTrue(restarted.strict)
        assertFalse(restarted.confirmBeforeUpload)
        assertEquals(123L, restarted.lastUse)
        assertEquals(setOf("privacy_strict", "privacy_idle_minutes", "privacy_last_use", "confirm_before_upload"), raw.all.keys)
    }
}
