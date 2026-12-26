package com.snipsearch.search

import android.os.Looper
import com.snipsearch.R
import com.snipsearch.security.SecretBytes
import com.snipsearch.security.SecretCipherException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DeepLTranslateTest {
    private val request = TranslationRequest(listOf("Hello", "World"), "auto", "de")

    @Test fun batches50InOrderAndReadsKeyOnceOffMainThread() {
        val texts = (1..105).map { "word $it" }
        val bigRequest = TranslationRequest(texts, "en", "de")
        val batches = mutableListOf<List<String>>()
        var keyReads = 0
        var readOnMain = true
        lateinit var secret: SecretBytes
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val latch = CountDownLatch(1)
        var result: TranslationResult? = null
        val client = DeepLTranslate(
            scope = scope,
            online = { true },
            key = {
                keyReads++
                readOnMain = Looper.myLooper() == Looper.getMainLooper()
                SecretBytes.adopt("test-key:fx".toByteArray()).also { secret = it }
            },
            send = { free, key, body ->
                assertTrue(free)
                assertEquals("test-key:fx", key)
                val reqTexts = JSONObject(String(body)).getJSONArray("text")
                val list = (0 until reqTexts.length()).map { reqTexts.getString(it) }
                batches += list
                val reply = JSONObject().put(
                    "translations",
                    JSONArray().apply {
                        list.forEach { put(JSONObject().put("text", "tr:$it")) }
                    },
                )
                TranslationResponse(200, reply.toString())
            },
        )
        client.submit(bigRequest) {
            result = it
            latch.countDown()
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(50, 50, 5), batches.map { it.size })
        assertEquals(1, keyReads)
        assertFalse(readOnMain)
        assertTrue(secret.isClosed)
        assertEquals(TranslationResult.Success(texts.map { "tr:$it" }), result)
        client.close()
        scope.cancel()
    }

    @Test fun statusCodesMapToRefusedMessagesAndFailed() {
        val expected = listOf(
            403 to TranslationResult.Refused(R.string.deepl_rejected),
            456 to TranslationResult.Refused(R.string.deepl_quota),
            429 to TranslationResult.Refused(R.string.deepl_busy),
            529 to TranslationResult.Refused(R.string.deepl_busy),
            null to TranslationResult.Refused(R.string.deepl_unreachable),
            500 to TranslationResult.Failed,
        )
        val scope = CoroutineScope(Dispatchers.Unconfined)
        for ((status, outcome) in expected) {
            val latch = CountDownLatch(1)
            var result: TranslationResult? = null
            val client = DeepLTranslate(
                scope = scope,
                online = { true },
                key = { SecretBytes.adopt("pro-key".toByteArray()) },
                send = { free, _, _ ->
                    assertFalse(free)
                    status?.let { TranslationResponse(it, "") }
                },
            )
            client.submit(request) {
                result = it
                latch.countDown()
            }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals("status=$status", outcome, result)
            client.close()
        }
        scope.cancel()
    }

    @Test fun unreadableKeySendsNothingAndReturnsRefused() {
        var sends = 0
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val latch = CountDownLatch(1)
        var result: TranslationResult? = null
        val client = DeepLTranslate(
            scope = scope,
            online = { true },
            key = { throw SecretCipherException.DeviceLocked() },
            send = { _, _, _ -> sends++; null },
        )
        client.submit(request) {
            result = it
            latch.countDown()
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(0, sends)
        assertEquals(TranslationResult.Refused(R.string.deepl_key_unreadable), result)
        client.close()
        scope.cancel()
    }

    @Test fun closeCancelsActiveSubmissionDropsReplyAndStopsLaterBatches() {
        val texts = (1..60).map { "item $it" }
        val bigRequest = TranslationRequest(texts, "en", "de")
        val firstBatchEntered = CountDownLatch(1)
        val gate = CompletableDeferred<TranslationResponse?>()
        var sends = 0
        var delivered: TranslationResult? = null
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val client = DeepLTranslate(
            scope = scope,
            online = { true },
            key = { SecretBytes.adopt("k:fx".toByteArray()) },
            send = { _, _, _ ->
                sends++
                firstBatchEntered.countDown()
                gate.await()
            },
        )
        client.submit(bigRequest) { delivered = it }
        assertTrue(firstBatchEntered.await(5, TimeUnit.SECONDS))
        client.close()
        gate.complete(TranslationResponse(200, """{"translations":[{"text":"x"}]}"""))
        assertEquals(1, sends)
        assertNull(delivered)
        scope.cancel()
    }

    @Test fun checkDeepLKeyMapsAllResponses() = runBlocking {
        suspend fun check(response: TranslationResponse?): DeepLKeyCheck =
            checkDeepLKey("my-key:fx") { free, key, body ->
                assertTrue(free)
                assertEquals("my-key:fx", key)
                val json = JSONObject(String(body))
                assertEquals("Hello", json.getJSONArray("text").getString(0))
                assertEquals("DE", json.getString("target_lang"))
                response
            }

        assertEquals(DeepLKeyCheck.Accepted, check(TranslationResponse(200, """{"translations":[{"text":"Hallo"}]}""")))
        assertEquals(DeepLKeyCheck.Failed, check(TranslationResponse(200, "<html>login</html>")))
        assertEquals(DeepLKeyCheck.QuotaUsed, check(TranslationResponse(456, "")))
        assertEquals(DeepLKeyCheck.Rejected, check(TranslationResponse(403, "")))
        assertEquals(DeepLKeyCheck.Busy, check(TranslationResponse(429, "")))
        assertEquals(DeepLKeyCheck.Busy, check(TranslationResponse(529, "")))
        assertEquals(DeepLKeyCheck.Unreachable, check(null))
        assertEquals(DeepLKeyCheck.Failed, check(TranslationResponse(500, "")))
    }
}
