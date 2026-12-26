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

    @Test fun theLastPicksPersistPerSideAsTagsOnly() {
        val store = TranslationStore(context)
        assertEquals(emptyList<String>(), store.picked(source = true))
        for (tag in listOf("fr", "de", "zh-CN", "auto", "some screen text", "es-419", "fr", "ja", "ko")) store.addPicked(tag, source = true)
        store.addPicked("it", source = false)
        assertEquals(listOf("ko", "ja", "fr", "es-419", "zh-CN"), TranslationStore(context).picked(source = true))
        assertEquals(listOf("it"), TranslationStore(context).picked(source = false))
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
