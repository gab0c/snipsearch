package com.snipsearch.search

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.URL
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TranslationTransportTest {

    @Test fun challengeCookiesStayWithGoogleAndRedirectsAreNeverFollowed() = runBlocking {
        val challenge = Fake(429, "challenge")
        val body = "screen content".toByteArray()
        val result = postTranslation(GOOGLE_TRANSLATE_ENDPOINT, "text/plain", body, "a=b") { challenge }
        assertEquals(TranslationResponse(429, "challenge", cookies = listOf("clearance=ok")), result)
        assertEquals("a=b", challenge.getRequestProperty("Cookie"))
        assertEquals("POST", challenge.requestMethod)
        assertTrue(challenge.sslSocketFactory is VisionTlsSocketFactory)
        assertFalse(challenge.useCaches)
        assertTrue(body.all { it == 0.toByte() })
        val redirect = Fake(307)
        val response = postTranslation(GOOGLE_TRANSLATE_ENDPOINT, "text/plain", "x".toByteArray()) { redirect }
        assertFalse(redirect.instanceFollowRedirects)
        assertEquals(TranslationResponse(307, "", "https://elsewhere.example/", listOf("clearance=ok")), response)
        val other = "x".toByteArray()
        assertNull(postTranslation("https://example.org/translate", "text/plain", other, "a=b") { fail(); redirect })
        assertTrue(other.all { it == 0.toByte() })
    }

    @Test fun deniedNetworkAndOversizedResponseFailClosedAndScrubRequests() = runBlocking {
        val body = "private".toByteArray()
        assertNull(postTranslation(GOOGLE_TRANSLATE_ENDPOINT, "text/plain", body) { throw SecurityException() })
        assertTrue(body.all { it == 0.toByte() })
        val oversized = Fake(200, "x".repeat(MAX_RESPONSE_BYTES + 1))
        assertNull(postTranslation(GOOGLE_TRANSLATE_ENDPOINT, "text/plain", "request".toByteArray()) { oversized })
    }

    @Test fun cancellationDuringConnectPreventsLateUpload() = runBlocking {
        val connecting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val connection = object : Fake(200) {
            override fun getOutputStream(): OutputStream {
                connecting.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                return object : OutputStream() {
                    override fun write(b: Int) { sent.write(b) }
                    override fun close() { closed.countDown() }
                }
            }
        }
        val body = "cancelled".toByteArray()
        val request = async(start = CoroutineStart.UNDISPATCHED) {
            postTranslation(GOOGLE_TRANSLATE_ENDPOINT, "text/plain", body) { connection }
        }
        try {
            assertTrue(connecting.await(5, TimeUnit.SECONDS))
            request.cancelAndJoin()
            assertTrue(body.all { it == 0.toByte() })
        } finally {
            release.countDown()
        }
        assertTrue(closed.await(5, TimeUnit.SECONDS))
        assertEquals(0, connection.sent.size())
    }

    private open class Fake(private val status: Int, private val response: String = "") :
        HttpsURLConnection(URL("https://example.org")) {
        val sent = ByteArrayOutputStream()
        override fun getOutputStream(): OutputStream = sent
        override fun getResponseCode() = status
        override fun getHeaderFields() = mapOf("set-cookie" to listOf("clearance=ok"))
        override fun getHeaderField(name: String?) = if (name == "Location") "https://elsewhere.example/" else null
        override fun getInputStream() = response.byteInputStream()
        override fun getErrorStream() = response.byteInputStream()
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getCipherSuite() = "TLS_AES_128_GCM_SHA256"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }
}
