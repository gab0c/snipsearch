package com.snipsearch.storage

import com.snipsearch.search.systemTranslationTarget
import java.util.Locale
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

    @Test fun consentIsPerProviderAndOnlyValidTargetsPersist() {
        val store = TranslationStore(context)
        assertFalse(store.confirmed("a"))
        assertEquals("en", store.target)
        store.confirm("a")
        store.target = "zh-CN"
        store.target = "auto"
        store.target = "not a language"
        val restored = TranslationStore(context)
        assertTrue(restored.confirmed("a"))
        assertFalse(restored.confirmed("b"))
        assertEquals("zh-CN", restored.target)

        restored.confirm("b")
        restored.withdraw("a")
        assertFalse(TranslationStore(context).confirmed("a"))
        assertTrue(TranslationStore(context).confirmed("b"))
        assertEquals("zh-CN", TranslationStore(context).target)

        restored.target = "es-419"
        assertEquals("es-419", TranslationStore(context).target)
    }

    @Test fun defaultTargetFollowsTheSystemLanguage() {
        fun target(tag: String) = systemTranslationTarget(Locale.forLanguageTag(tag))
        assertEquals("fr", target("fr-CA"))
        assertEquals("pt", target("pt-BR"))
        assertEquals("zh-TW", target("zh-Hant-TW"))
        assertEquals("zh-TW", target("zh-HK"))
        assertEquals("zh-CN", target("zh-Hans-HK"))
        assertEquals("zh-CN", target("zh"))
        assertEquals("he", systemTranslationTarget(Locale("iw")))
        assertEquals("en", target("sw-KE"))
    }
}
