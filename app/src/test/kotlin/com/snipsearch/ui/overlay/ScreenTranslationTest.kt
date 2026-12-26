package com.snipsearch.ui.overlay

import android.content.Context
import com.snipsearch.R
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.search.ScreenTranslator
import com.snipsearch.search.TRANSLATION_LANGUAGES
import com.snipsearch.search.TranslationProvider
import com.snipsearch.search.TranslationRequest
import com.snipsearch.search.TranslationResult
import com.snipsearch.storage.TranslationStore
import com.snipsearch.translation.packs.PackState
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

    private fun provider(
        remote: Boolean, fakes: MutableList<Fake>, id: String = "fake",
        sources: List<String> = TRANSLATION_LANGUAGES, targets: List<String> = TRANSLATION_LANGUAGES,
    ) = TranslationProvider(id, R.string.translate_screen, remote, sources, targets) { _, _ -> Fake().also { fakes += it } }

    @After fun tearDown() = scope.cancel()

    @Test fun remoteProviderNeedsConsentOnceAndEditsBeforeItNeverSendOrPersistText() {
        val fakes = mutableListOf<Fake>()
        val store = TranslationStore(context)
        val controller = ScreenTranslation(context, scope, listOf(provider(remote = true, fakes))) { true }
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
        fakes[1].callback!!(TranslationResult.Success(listOf("Reisenotizen")))
        fakes[0].callback!!(TranslationResult.Success(listOf("Notes de voyage")))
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
        val next = ScreenTranslation(context, scope, listOf(provider(remote = true, fakes))) { true }
        next.open(blocks)
        assertEquals(3, fakes.size)
        assertEquals("de", fakes.last().requests.single().target)
    }

    @Test fun localProviderTranslatesAtOnceWithoutConsentOrNetwork() {
        val fakes = mutableListOf<Fake>()
        val controller = ScreenTranslation(context, scope, listOf(provider(remote = false, fakes))) { false }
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

    @Test fun aFinishedDownloadTriggersTranslationOnceNothingElseIsPending() {
        val downloading = PackState.Downloading(1, 2)
        assertFalse(readyToTranslate(listOf(PackState.Available)))
        assertFalse(readyToTranslate(listOf(downloading)))
        assertFalse(readyToTranslate(listOf(PackState.Installed, downloading)))
        assertFalse(readyToTranslate(listOf(PackState.Installed, PackState.Queued)))
        assertFalse(readyToTranslate(listOf(PackState.Failed(PackState.Reason.Network))))
        assertTrue(readyToTranslate(listOf(PackState.Installed)))
        assertTrue(readyToTranslate(listOf(PackState.Installed, PackState.Available)))
    }

    @Test fun theBarStaysWhereItIsDraggedUntilTheTranslationCloses() {
        val fakes = mutableListOf<Fake>()
        val controller = ScreenTranslation(context, scope, listOf(provider(remote = false, fakes))) { false }
        controller.open(blocks)
        assertEquals(1f, controller.controlsPosition)
        controller.dragControls(-0.25f)
        controller.languages("en", "de")
        fakes.last().callback!!(TranslationResult.Success(listOf("Reisenotizen")))
        assertEquals(0.75f, controller.controlsPosition)
        // A tap away sends it to the farther end, wherever it was left.
        controller.moveControls()
        assertEquals(0f, controller.controlsPosition)
        controller.dragControls(0.25f)
        controller.moveControls()
        assertEquals(1f, controller.controlsPosition)
        // Dragging past an end stops there.
        controller.dragControls(3f)
        assertEquals(1f, controller.controlsPosition)
        controller.dragControls(-3f)
        assertEquals(0f, controller.controlsPosition)
        controller.close()
        assertEquals(1f, controller.controlsPosition)
    }

    @Test fun picksAreRememberedAndDetectedLanguagesStayInMemory() {
        val fakes = mutableListOf<Fake>()
        val controller = ScreenTranslation(context, scope, listOf(provider(remote = false, fakes))) { false }
        controller.open(blocks)
        fakes.last().callback!!(TranslationResult.Success(listOf("Travel notes"), mapOf("nl" to 2, "da" to 1)))
        assertEquals(mapOf("nl" to 2, "da" to 1), controller.onScreen)
        // They stay on offer while a source is set by hand.
        controller.languages("da", "en")
        fakes.last().callback!!(TranslationResult.Success(listOf("Travel notes"), mapOf("da" to 1)))
        assertEquals(mapOf("nl" to 2, "da" to 1), controller.onScreen)
        controller.languages("da", "fr")
        controller.languages("auto", "fr")
        assertEquals(listOf("da"), controller.picked(source = true))
        assertEquals(listOf("fr"), controller.picked(source = false))

        controller.close()
        assertTrue(controller.onScreen.isEmpty())
        assertEquals(listOf("da"), ScreenTranslation(context, scope, listOf(provider(remote = false, fakes))) { false }.picked(source = true))
        assertFalse(context.getSharedPreferences("translation", Context.MODE_PRIVATE).all.values.any { "nl" in it.toString() })
    }

    @Test fun goingOfflineBeforeARetryClosesTheTranslatorAndShowsWhy() {
        val fakes = mutableListOf<Fake>()
        TranslationStore(context).confirm("fake")
        var online = true
        val controller = ScreenTranslation(context, scope, listOf(provider(remote = true, fakes))) { online }
        controller.open(blocks)
        fakes.single().callback!!(TranslationResult.Failed)
        online = false
        controller.submit()
        assertTrue(fakes.single().closed)
        assertNull(controller.result)
        assertEquals(R.string.translate_offline, controller.message)
    }

    @Test fun anOfflineFirstAttemptKeepsTheConsentPromptAndDoesNotSubmitOnReconnect() {
        val fakes = mutableListOf<Fake>()
        var online = false
        val state = ScreenTranslation(context, scope, listOf(provider(true, fakes))) { online }
        state.open(blocks)
        state.submit()
        assertTrue(state.needsConsent)
        assertEquals(R.string.translate_offline, state.message)
        online = true
        state.languages("auto", "fr")
        assertTrue(state.needsConsent)
        assertTrue(fakes.isEmpty())
        state.submit()
        assertFalse(state.needsConsent)
        assertEquals(1, fakes.single().requests.size)
    }

    @Test fun offlineRemoteProviderAndEmptyScreensNeverCreateATranslator() {
        val fakes = mutableListOf<Fake>()
        TranslationStore(context).confirm("fake")
        val controller = ScreenTranslation(context, scope, listOf(provider(remote = true, fakes))) { false }
        controller.open(blocks)
        assertEquals(R.string.translate_offline, controller.message)
        controller.close()
        controller.open(emptyList())
        assertEquals(R.string.translate_empty, controller.message)
        assertTrue(fakes.isEmpty())
    }

    @Test fun switchingProvidersCancelsTheRequestKeepsOfferedLanguagesAndNeverAuthorizesARemoteOne() {
        val localFakes = mutableListOf<Fake>()
        val remoteFakes = mutableListOf<Fake>()
        val store = TranslationStore(context)
        store.target = "de"
        val local = provider(remote = false, localFakes, id = "local", sources = listOf("de", "en", "ru"), targets = listOf("de", "en"))
        val remote = provider(remote = true, remoteFakes, id = "remote")
        val controller = ScreenTranslation(context, scope, listOf(local, remote)) { true }
        // Nothing submitted yet, so the first provider that offers the saved target starts.
        assertSame(local, controller.provider)
        controller.open(blocks)
        controller.languages("ru", "de")
        assertTrue(localFakes[0].closed)
        assertEquals(TranslationRequest(listOf("Travel notes"), "ru", "de"), localFakes[1].requests.single())

        // An unconfirmed remote provider cancels the local request but sends nothing until Translate.
        controller.choose(remote)
        assertTrue(localFakes[1].closed)
        assertFalse(controller.loading)
        assertTrue(remoteFakes.isEmpty())
        assertEquals("local", store.provider)
        controller.languages("ru", "fr")
        assertTrue(remoteFakes.isEmpty())
        controller.submit()
        assertEquals("fr", remoteFakes.single().requests.single().target)
        assertEquals("remote", store.provider)

        // Back to the local provider: French isn't offered, so the target falls back and it translates at once.
        controller.choose(local)
        assertTrue(remoteFakes.single().closed)
        assertEquals("en", controller.target)
        assertEquals(TranslationRequest(listOf("Travel notes"), "ru", "en"), localFakes[2].requests.single())
        localFakes[2].callback!!(TranslationResult.Success(listOf("Travel notes")))
        assertEquals("local", store.provider)

        // A source the next provider lacks becomes Detect.
        controller.close()
        val narrow = provider(remote = false, localFakes, id = "narrow", sources = listOf("en"), targets = listOf("de"))
        val other = ScreenTranslation(context, scope, listOf(narrow, remote)) { true }
        // The last provider isn't offered, and only the remote one offers the saved English target.
        assertSame(remote, other.provider)
        other.open(blocks)
        assertEquals("en", remoteFakes.last().requests.single().target)
        other.languages("fr", "de")
        other.choose(narrow)
        assertEquals("auto", other.source)
        assertEquals("de", other.target)
        assertEquals(TranslationRequest(listOf("Travel notes"), "auto", "de"), localFakes.last().requests.single())
        // Choosing the current provider again changes nothing.
        val before = localFakes.size
        other.choose(narrow)
        assertEquals(before, localFakes.size)
    }

    @Test fun aDownloadThatFinishesAfterSwitchingServicesSendsNothing() {
        val localFakes = mutableListOf<Fake>()
        val remoteFakes = mutableListOf<Fake>()
        val local = provider(remote = false, localFakes, id = "local")
        val remote = provider(remote = true, remoteFakes, id = "remote")
        val controller = ScreenTranslation(context, scope, listOf(local, remote)) { true }
        controller.open(blocks)
        val stopped = TranslationResult.Success(listOf("Travel notes"), missing = setOf("fr"))
        localFakes.single().callback!!(stopped)
        controller.choose(remote)
        controller.resume(stopped)
        assertTrue(remoteFakes.isEmpty())
        assertFalse(TranslationStore(context).confirmed("remote"))
        // Still on the same service, it translates by itself.
        controller.choose(local)
        localFakes.last().callback!!(stopped)
        controller.resume(stopped)
        assertEquals(3, localFakes.sumOf { it.requests.size })
    }

    @Test fun switchingServicesKeepsAPickedRegionAndChineseSource() {
        val fakes = mutableListOf<Fake>()
        val regional = provider(false, fakes, id = "regional", sources = listOf("en", "zh"), targets = listOf("en-US", "en-GB", "fr", "fr-CA", "zh-CN", "zh-TW"))
        val plain = provider(false, fakes, id = "plain", sources = listOf("en", "zh-CN", "zh-TW"), targets = listOf("en", "fr", "zh-CN"))
        val controller = ScreenTranslation(context, scope, listOf(regional, plain)) { true }
        controller.choose(regional)
        controller.languages("auto", "en-GB")
        controller.choose(plain)
        assertEquals("en", controller.target)
        controller.languages("zh-TW", "en")
        controller.choose(regional)
        assertEquals("zh" to "en-GB", controller.source to controller.target)
        controller.choose(plain)
        assertEquals("zh-TW" to "en", controller.source to controller.target)
        // Also when the region's service knows the plain form too.
        controller.choose(regional)
        controller.languages("en", "fr-CA")
        controller.choose(plain)
        assertEquals("fr", controller.target)
        controller.choose(regional)
        assertEquals("fr-CA", controller.target)
        // The other Chinese is another language, not a region.
        controller.languages("en", "zh-TW")
        controller.languages("en", "zh-CN")
        controller.languages("en", "zh-TW")
        controller.choose(plain)
        assertFalse(controller.target.startsWith("zh"))
    }

    @Test fun choosingDeepLWithoutConsentSendsNothingAndAgreeingSendsOnce() {
        val localFakes = mutableListOf<Fake>()
        val deeplFakes = mutableListOf<Fake>()
        val store = TranslationStore(context)
        val local = provider(remote = false, localFakes, id = "on-device")
        val deepl = provider(remote = true, deeplFakes, id = "deepl")
        val controller = ScreenTranslation(context, scope, listOf(local, deepl)) { true }
        controller.open(blocks)
        assertEquals(1, localFakes.size)

        controller.choose(deepl)
        assertTrue(controller.needsConsent)
        assertFalse(store.confirmed("deepl"))
        assertTrue(deeplFakes.isEmpty())

        controller.submit()
        assertFalse(controller.needsConsent)
        assertTrue(store.confirmed("deepl"))
        assertEquals(1, deeplFakes.size)
        assertEquals(1, deeplFakes.single().requests.size)

        deeplFakes.single().callback!!(TranslationResult.Refused(R.string.deepl_quota))
        assertEquals(R.string.deepl_quota, controller.message)
        assertFalse(controller.loading)
    }
}
