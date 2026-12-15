package com.snipsearch.ui.overlay

import android.content.Context
import com.snipsearch.R
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.search.ScreenTranslator
import com.snipsearch.search.TranslationProvider
import com.snipsearch.search.TranslationRequest
import com.snipsearch.search.TranslationResult
import com.snipsearch.storage.TranslationStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ScreenTranslationTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val blocks = listOf(TranslationBlock("Travel notes", PixelRegion(20, 40, 180, 70)))

    private class Fake : ScreenTranslator {
        val requests = mutableListOf<TranslationRequest>()
        var callback: ((TranslationResult) -> Unit)? = null
        var closed = false
        override fun submit(request: TranslationRequest, callback: (TranslationResult) -> Unit) {
            requests += request
            this.callback = callback
        }
        override fun close() { closed = true }
    }

    private fun provider(remote: Boolean, fakes: MutableList<Fake>) =
        TranslationProvider("fake", R.string.translate_screen, remote) { _, _ -> Fake().also { fakes += it } }

    @After fun tearDown() = scope.cancel()

    @Test fun remoteProviderNeedsConsentOnceAndEditsBeforeItNeverSendOrPersistText() {
        val fakes = mutableListOf<Fake>()
        val store = TranslationStore(context)
        val controller = ScreenTranslation(context, scope, provider(remote = true, fakes)) { true }
        controller.open(blocks)
        assertTrue(controller.isOpen)
        assertFalse(controller.loading)
        assertTrue(fakes.isEmpty())
        controller.languages("en", "fr")
        controller.languages("en", "en")
        controller.submit()
        assertEquals(R.string.translate_same, controller.message)
        assertTrue(fakes.isEmpty())
        assertFalse(store.confirmed("fake"))
        assertEquals("en", store.target)

        controller.languages("en", "fr")
        controller.submit()
        assertTrue(store.confirmed("fake"))
        assertEquals("fr", store.target)
        assertEquals(listOf(TranslationRequest(listOf("Travel notes"), "en", "fr")), fakes.single().requests)
        assertTrue(controller.loading)

        // Changing the target mid-request cancels it and translates again without a new prompt.
        controller.languages("en", "de")
        assertTrue(fakes[0].closed)
        assertEquals("de", fakes[1].requests.single().target)
        assertTrue(controller.loading)
        fakes[1].callback!!(TranslationResult.Success(listOf("Reisenotizen"), null))
        fakes[0].callback!!(TranslationResult.Success(listOf("Notes de voyage"), null))
        assertFalse(controller.loading)
        assertEquals(listOf("Reisenotizen"), controller.success?.texts)
        assertEquals("de", store.target)

        controller.close()
        assertTrue(fakes[1].closed)
        assertNull(controller.blocks)
        assertNull(controller.result)
        assertFalse(context.getSharedPreferences("translation", Context.MODE_PRIVATE).all.values.any {
            it.toString().contains("Travel") || it.toString().contains("Reise")
        })

        // After consent, opening the same provider submits at once.
        val next = ScreenTranslation(context, scope, provider(remote = true, fakes)) { true }
        next.open(blocks)
        assertEquals(3, fakes.size)
        assertEquals("de", fakes.last().requests.single().target)
    }

    @Test fun localProviderTranslatesAtOnceWithoutConsentOrNetwork() {
        val fakes = mutableListOf<Fake>()
        val controller = ScreenTranslation(context, scope, provider(remote = false, fakes)) { false }
        controller.open(blocks)
        assertEquals(1, fakes.single().requests.size)
        assertFalse(TranslationStore(context).confirmed("fake"))
        fakes.single().callback!!(TranslationResult.Failed)
        assertEquals(R.string.translate_failed, controller.message)
        assertNull(controller.success)
        // A language edit drops the old translator and translates again.
        controller.languages("en", "de")
        assertTrue(fakes[0].closed)
        assertNull(controller.message)
        assertEquals("de", fakes[1].requests.single().target)
    }

    @Test fun goingOfflineBeforeARetryClosesTheTranslatorAndShowsWhy() {
        val fakes = mutableListOf<Fake>()
        TranslationStore(context).confirm("fake")
        var online = true
        val controller = ScreenTranslation(context, scope, provider(remote = true, fakes)) { online }
        controller.open(blocks)
        fakes.single().callback!!(TranslationResult.Failed)
        online = false
        controller.submit()
        assertTrue(fakes.single().closed)
        assertNull(controller.result)
        assertEquals(R.string.translate_offline, controller.message)
    }

    @Test fun offlineRemoteProviderAndEmptyScreensNeverCreateATranslator() {
        val fakes = mutableListOf<Fake>()
        TranslationStore(context).confirm("fake")
        val controller = ScreenTranslation(context, scope, provider(remote = true, fakes)) { false }
        controller.open(blocks)
        assertEquals(R.string.translate_offline, controller.message)
        controller.close()
        controller.open(emptyList())
        assertEquals(R.string.translate_empty, controller.message)
        assertTrue(fakes.isEmpty())
    }
}
