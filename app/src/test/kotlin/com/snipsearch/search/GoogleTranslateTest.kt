package com.snipsearch.search

import android.webkit.WebSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import java.net.URLDecoder

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class GoogleTranslateTest {
    private val request = TranslationRequest(listOf("Hello. How are you?", "English"), "auto", "es")

    @Test fun preservesBlockIdentityAcrossSentencesVariantsAndReorderedReplies() {
        val body = String(googleTranslationBody(request))
        val calls = JSONArray(URLDecoder.decode(body.removePrefix("f.req="), "UTF-8")).getJSONArray(0)
        assertEquals("1", calls.getJSONArray(0).getString(3))
        assertEquals("Hello. How are you?", JSONArray(calls.getJSONArray(0).getString(1)).getJSONArray(0).getString(0))
        // Model-specific all-caps normalization stays on-device; Google receives the original block text unchanged.
        val capsBody = String(googleTranslationBody(TranslationRequest(listOf("HASTA LUEGO", "NO HAY PROBLEMA"), "es", "en")))
        val capsCalls = JSONArray(URLDecoder.decode(capsBody.removePrefix("f.req="), "UTF-8")).getJSONArray(0)
        assertEquals("HASTA LUEGO", JSONArray(capsCalls.getJSONArray(0).getString(1)).getJSONArray(0).getString(0))
        assertEquals("NO HAY PROBLEMA", JSONArray(capsCalls.getJSONArray(1).getString(1)).getJSONArray(0).getString(0))
        fun reply(index: Int, variant: String) = JSONArray()
            .put("wrb.fr").put("MkEWBc").put("""[null,[[$variant],"es",1,"en"]]""")
            .put(org.json.JSONObject.NULL).put(org.json.JSONObject.NULL).put(org.json.JSONObject.NULL).put(index.toString())
        val a = reply(1, """[null,null,null,null,null,[["Hola."],["¿Cómo estás?"]]]""")
        val b = reply(2, """["Inglés",null,"(masculine)"]""")
        assertEquals(
            TranslationResult.Success(listOf("Hola. ¿Cómo estás?", "Inglés"), mapOf("en" to 2)),
            parseGoogleTranslation(")]}'\n\n[$b,$a]", request),
        )
        val mixed = parseGoogleTranslation(")]}'\n[$b,$a]", request.copy(target = "en"))
        assertEquals(TranslationResult.Success(request.texts), mixed)
        val foreign = reply(2, """["English"]""").also {
            it.put(2, it.getString(2).replace("\"en\"", "\"fr\""))
        }
        assertEquals(
            TranslationResult.Success(request.texts, mapOf("fr" to 1)),
            parseGoogleTranslation(")]}'\n[$foreign,$a]", request.copy(target = "en")),
        )
        for (rows in listOf("[$a]", "[$b,$a,$a]", "[$b,null]", "[]", "junk")) {
            assertEquals(TranslationResult.Failed, parseGoogleTranslation(")]}'\n$rows", request))
        }
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private fun translator(
        online: Boolean = true,
        send: suspend () -> TranslationResponse?,
    ) = GoogleTranslate(
        RuntimeEnvironment.getApplication(), scope,
        CookieSessionManager(object : CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) = done()
            override fun seed(origin: String, done: (Boolean) -> Unit) {
                assertEquals(GOOGLE_TRANSLATE_ORIGIN, origin)
                done(true)
            }
            override fun clearStorage() = Unit
        }, { false }, { 60000 }, { 0 }, {}),
        online = { online }, send = { _, _ -> send() },
    )

    @Test fun challengeIsScopedHardenedAndNeedsAnExplicitRetry() {
        var calls = 0
        val url = "https://www.google.com/sorry/index"
        val client = translator {
            calls++
            TranslationResponse(302, "", if (calls == 1) url else "https://www.google.com.evil.test/")
        }
        var result: TranslationResult? = null
        assertEquals(0, calls)
        client.submit(request) { result = it }
        assertEquals(TranslationResult.Challenge, result)
        val web = requireNotNull(client.challenge)
        assertEquals(url, shadowOf(web).lastLoadedUrl)
        assertFalse(web.settings.allowFileAccess)
        assertFalse(web.settings.allowContentAccess)
        assertFalse(web.settings.domStorageEnabled)
        assertEquals(WebSettings.LOAD_NO_CACHE, web.settings.cacheMode)
        assertEquals(1, calls)
        client.submit(request) { result = it }
        assertTrue(shadowOf(web).wasDestroyCalled())
        assertEquals(TranslationResult.Failed, result)
        assertNull(client.challenge)
        client.close()
        scope.cancel()
    }

    @Test fun clearingTheSessionEndsVerificationButNeverACompletedTranslation() {
        var status = 429
        val client = translator { TranslationResponse(status, if (status == 429) "<html>check</html>" else "") }
        val results = mutableListOf<TranslationResult>()
        client.submit(request) { results += it }
        assertEquals(listOf(TranslationResult.Challenge), results)
        val web = requireNotNull(client.challenge)
        client.clearSession()
        assertEquals(listOf(TranslationResult.Challenge, TranslationResult.Clearing, TranslationResult.Cleared), results)
        assertNull(client.challenge)
        assertTrue(shadowOf(web).wasDestroyCalled())

        status = 500
        results.clear()
        client.submit(request) { results += it }
        assertEquals(listOf(TranslationResult.Failed), results)
        client.clearSession()
        assertEquals(listOf(TranslationResult.Failed), results)
        client.close()
        scope.cancel()
    }

    @Test fun doubleClearWhileClearingIsIgnored() {
        var holdRemove = false
        var finishRemove: (() -> Unit)? = null
        var removals = 0
        val client = GoogleTranslate(
            RuntimeEnvironment.getApplication(), scope,
            CookieSessionManager(object : CookieSessionManager.Backend {
                override fun remove(done: () -> Unit) {
                    if (holdRemove) {
                        removals++
                        finishRemove = done
                    } else done()
                }
                override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
                override fun clearStorage() = Unit
            }, { false }, { 60000 }, { 0 }, {}),
            online = { true },
            send = { _, _ -> TranslationResponse(429, "<html>check</html>", null) },
        )
        val results = mutableListOf<TranslationResult>()
        client.submit(request) { results += it }
        holdRemove = true
        client.clearSession()
        client.clearSession()
        assertEquals(1, removals)
        assertEquals(listOf(TranslationResult.Challenge, TranslationResult.Clearing), results)
        finishRemove?.invoke()
        assertEquals(listOf(TranslationResult.Challenge, TranslationResult.Clearing, TranslationResult.Cleared), results)
        client.close()
        scope.cancel()
    }

    @Test fun offlineAndDismissedSubmissionsCannotLoadOrPublish() {
        var calls = 0
        val offline = translator(online = false) { calls++; null }
        var result: TranslationResult? = null
        offline.submit(request) { result = it }
        assertEquals(TranslationResult.Failed, result)
        assertEquals(0, calls)
        offline.close()
        var cancelled = false
        val active = translator {
            try { awaitCancellation() } finally { cancelled = true }
        }
        result = null
        active.submit(request) { result = it }
        active.close()
        assertTrue(cancelled)
        assertNull(result)
        scope.cancel()
    }
}
