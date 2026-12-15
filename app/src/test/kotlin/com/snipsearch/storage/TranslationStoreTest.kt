package com.snipsearch.storage

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class TranslationStoreTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val url = "https://language.example.org/translate"

    @Test fun changingRecipientRequiresFreshConfirmationAndKeepsTheChosenTarget() {
        val store = TranslationStore(context)
        assertFalse(store.libre)
        assertFalse(store.confirmed)
        assertEquals("es", store.target)
        store.target = "fr"
        store.confirmed = true
        assertTrue(store.save(true, url, 9000))
        val restored = TranslationStore(context)
        assertTrue(restored.libre)
        assertFalse(restored.confirmed)
        assertEquals("fr", restored.target)
        assertEquals(url, restored.endpoint)
        assertEquals(9000, restored.loopbackProxyPort)
        restored.confirmed = true
        assertTrue(restored.save(true, "https://second.example.org/translate", null))
        assertFalse(restored.confirmed)
        assertNull(restored.loopbackProxyPort)
        restored.confirmed = true
        assertTrue(restored.save(false, "", null))
        assertFalse(restored.confirmed)
        assertFalse(restored.libre)
    }

    @Test fun invalidDraftCannotReplaceOrPartiallyUpdateTheTrustedDestination() {
        val store = TranslationStore(context)
        assertTrue(store.save(true, url, null))
        store.confirmed = true
        assertFalse(store.save(true, "https://user:secret@other.example.org/translate", 9000))
        assertFalse(store.save(true, "https://other.example.org/translate", 65536))
        assertEquals(url, store.endpoint)
        assertNull(store.loopbackProxyPort)
        assertTrue(store.confirmed)
    }
}
