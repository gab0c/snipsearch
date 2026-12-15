package com.snipsearch.ui.overlay

import android.content.Context
import com.snipsearch.R
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.storage.TranslationStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ScreenTranslationTest {
    @Test fun openingAndEditingBeforeConsentCannotSendOrPersistTextAndCloseReleasesBlocks() {
        val context: Context = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = ScreenTranslation(context, scope)
        val store = TranslationStore(context)
        controller.open(listOf(TranslationBlock("Travel notes", PixelRegion(20, 40, 180, 70))))
        assertTrue(controller.isOpen)
        assertFalse(controller.loading)
        assertNull(controller.result)
        assertNull(controller.message)
        controller.languages("en", "fr")
        assertNull(controller.result)
        assertFalse(store.confirmed)
        assertEquals("es", store.target)
        controller.languages("en", "en")
        controller.submit()
        assertEquals(R.string.translate_same, controller.message)
        assertFalse(store.confirmed)
        controller.close()
        assertNull(controller.blocks)
        assertNull(controller.result)
        assertFalse(context.getSharedPreferences("translation", Context.MODE_PRIVATE).all.containsValue("Travel notes"))
        scope.cancel()
    }
}
