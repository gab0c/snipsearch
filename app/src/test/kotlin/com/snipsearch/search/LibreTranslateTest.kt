package com.snipsearch.search

import org.junit.Assert.*
import org.junit.Test

class LibreTranslateTest {
    private val request = TranslationRequest(listOf("Hello world", "Yes"), "auto", "es")

    @Test fun onlyTheConfiguredHttpsTranslationEndpointCanUseANonstandardPort() {
        val url = "https://my-laptop.example.net:8443/libre/translate"
        assertTrue(validLibreEndpoint(url))
        assertNotNull(ProviderEndpointPolicy.check(url, "endpoint", allowQuery = false))
        assertTrue(validLibreEndpoint("https://my-laptop.example.net/translate"))
        for (invalid in listOf(
            "http://example.com/translate", "https://user:pass@example.com/translate",
            "https://example.com/?api_key=/translate", "https://example.com/#/translate",
            "https://example.com:0/translate", "https://example.com:65536/translate",
            "https://example.com/detect", "https://example.com/../translate",
        )) assertFalse(invalid, validLibreEndpoint(invalid))
    }

    @Test fun autoDetectedBatchKeepsShortLabelsInOrder() {
        val json = """{"translatedText":["Hola mundo","Sí"],"detectedLanguage":[
            {"confidence":99.25,"language":"en"},{"confidence":99.25,"language":"en"}]}"""
        assertEquals(TranslationResult.Success(listOf("Hola mundo", "Sí"), "en"), parseLibreResponse(json, request))
        assertEquals(
            TranslationResult.Success(listOf("Hola mundo", "Sí"), null),
            parseLibreResponse("""{"translatedText":["Hola mundo","Sí"]}""", request.copy(source = "en")),
        )
    }

    @Test fun rejectsMalformedAndIncompleteTranslationsInsteadOfMisplacingBlocks() {
        for (json in listOf(
            "<html>", """{"translatedText":"Hola mundo"}""", """{"translatedText":["Hola mundo"]}""",
            """{"translatedText":["Hola mundo",42]}""", """{"translatedText":["Hola mundo"," "]}""",
        )) assertEquals(TranslationResult.Failed, parseLibreResponse(json, request))
    }
}
