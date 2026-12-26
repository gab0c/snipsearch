package com.snipsearch.search

import java.util.Locale
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DeepLProtocolTest {
    @Test fun everyDeepLLanguageHasADisplayNameAndValidTag() {
        val noName = mutableListOf<String>()
        for (tag in (DEEPL_SOURCES + DEEPL_TARGETS).distinct()) {
            assertTrue("invalid tag $tag", TranslationRequest(listOf("hi"), "auto", tag).isValid())
            if (languageName(tag) == tag) noName += tag
        }
        assertEquals("ICU missing names for: $noName", emptyList<String>(), noName)

        val regional = setOf("de-CH", "en-US", "en-GB", "es-419", "fr-CA", "pt-BR", "pt-PT", "zh-CN", "zh-TW")
        val unreadable = setOf("as", "bn", "gu", "hy", "ka", "ml", "my", "pa", "ta", "te")
        val expectedSources = (DEEPL_TARGETS - regional - unreadable + listOf("en", "pt", "zh")).sorted()
        assertEquals(expectedSources, DEEPL_SOURCES)
    }

    @Test fun requestJsonMapsCodesAndOmitsAutoSource() {
        val autoJson = JSONObject(String(deepLTranslationBody(listOf("Hello", "World"), "auto", "zh-CN")))
        assertFalse(autoJson.has("source_lang"))
        assertEquals("ZH-HANS", autoJson.getString("target_lang"))
        assertTrue(autoJson.getBoolean("preserve_formatting"))
        assertEquals(listOf("Hello", "World"), (0 until autoJson.getJSONArray("text").length()).map {
            autoJson.getJSONArray("text").getString(it)
        })

        val explicitJson = JSONObject(String(deepLTranslationBody(listOf("Hola"), "es", "zh-TW")))
        assertEquals("ES", explicitJson.getString("source_lang"))
        assertEquals("ZH-HANT", explicitJson.getString("target_lang"))

        val latamJson = JSONObject(String(deepLTranslationBody(listOf("Hello"), "en", "es-419")))
        assertEquals("EN", latamJson.getString("source_lang"))
        assertEquals("ES-419", latamJson.getString("target_lang"))
    }

    @Test fun targetFallbackMatchesLanguageVariantsWithoutSwappingChinese() {
        val deepL = TranslationProvider("deepl", 1, remote = true, targets = DEEPL_TARGETS) { _, _ -> error("unused") }
        val google = TranslationProvider("google", 1, remote = true, targets = TRANSLATION_LANGUAGES) { _, _ -> error("unused") }
        val chineseOnlyTw = TranslationProvider("tw", 1, remote = true, targets = listOf("ar", "zh-TW")) { _, _ -> error("unused") }
        val noEn = TranslationProvider("ar", 1, remote = true, targets = listOf("ar", "en-GB")) { _, _ -> error("unused") }

        assertEquals("en-US", deepL.target("en", Locale.US))
        assertEquals("en-GB", deepL.target("en", Locale.UK))
        assertEquals("en-US", deepL.target("en", Locale.GERMANY))
        assertEquals("en", google.target("en-US", Locale.US))
        assertEquals("pt-BR", deepL.target("pt", Locale.US))
        assertEquals("pt-PT", deepL.target("pt", Locale.forLanguageTag("pt-PT")))
        assertEquals("zh-CN", deepL.target("zh-CN", Locale.US))
        assertEquals("zh-TW", deepL.target("zh-TW", Locale.US))
        // Simplified Chinese must never fall back to Traditional Chinese.
        assertNotEquals("zh-TW", chineseOnlyTw.target("zh-CN", Locale.US))
        assertEquals("ar", chineseOnlyTw.target("zh-CN", Locale.US))
        assertEquals("en-GB", noEn.target("ja", Locale.US))
    }

    @Test fun parsingHandlesDetectionChineseAndMalformedReplies() {
        val reply = """{"translations":[
            {"detected_source_language":"EN","text":"ignored"},
            {"detected_source_language":"FR","text":"123"},
            {"detected_source_language":"DE","text":"Hallo"},
            {"detected_source_language":"UND","text":"?"}
        ]}"""
        assertEquals(
            DeepLBatchResult(
                texts = listOf("Hello", "123", "Hallo", "?"),
                languages = mapOf("de" to 1),
                unidentified = true,
            ),
            parseDeepLBatch(reply, listOf("Hello", "123", "Hello", "abc"), "auto", "en-US"),
        )

        val chineseChanged = """{"translations":[
            {"detected_source_language":"ZH","text":"你好世界"},
            {"detected_source_language":"ZH","text":"你好"}
        ]}"""
        assertEquals(
            DeepLBatchResult(listOf("你好世界", "你好"), mapOf("zh" to 1), false),
            parseDeepLBatch(chineseChanged, listOf("你好世界-old", "你好"), "auto", "zh-TW"),
        )

        for (bad in listOf(
            "not json",
            """{}""",
            """{"translations":[]}""",
            """{"translations":[{"text":""}]}""",
            """{"translations":[{"text":"${"a".repeat(8193)}"}]}""",
            """{"translations":[{"text":123}]}""",
        )) {
            assertNull(parseDeepLBatch(bad, listOf("a"), "en", "de"))
        }
    }
}
