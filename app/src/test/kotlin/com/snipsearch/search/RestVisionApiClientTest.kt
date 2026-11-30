package com.snipsearch.search

import com.snipsearch.security.SecretBytes
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketException
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import org.junit.Assert.*
import org.junit.Test

class RestVisionApiClientTest {
    private fun config() = SearchProviderConfig.RestVisionProvider(
        "vision", "Vision", "https://api.example.com/v1/chat/completions",
        VisionRequestFormat.OPENAI_CHAT_COMPLETIONS, modelName = "vision-1",
    )
    private fun multipart() = config().copy(
        requestFormat = VisionRequestFormat.MULTIPART_REDIRECT_JSON, modelName = null,
        fileFormFieldName = "image", jsonRedirectPath = "data.items[0].url",
    )
    private fun image(bytes: ByteArray = byteArrayOf(1, 2, 3, 4)) =
        UploadEncodedImage(bytes, UploadImageFormat.PNG, 1, 1)
    private fun client(conn: Fake, resolver: VisionSecretResolver = VisionSecretResolver { error("unused") }) =
        RestVisionApiClient({ conn }, resolver, { false })
    private val chat = """{"created":1799999999,"usage":{"score":-1.2e-3},"choices":[{"message":{"content":"A result"}}]}"""

    @Test fun chatWireEscapingBase64AndScrubbing() {
        val conn = Fake(chat)
        val pixels = byteArrayOf(1, 2, 3, 4)
        val secretBytes = "abc-123".toByteArray()
        val secret = SecretBytes.adopt(secretBytes)
        val provider = config().copy(systemPrompt = "describe\nthis", credential = CredentialBinding("key"))
        val call = client(conn, VisionSecretResolver { secret }).newCall(provider, image(pixels), "say \"hi\"\\\n")
        assertEquals(RestVisionResult.Text("A result"), call.execute())
        val body = conn.sent.toString("UTF-8")
        assertTrue(body.contains("data:image/png;base64,AQIDBA=="))
        assertTrue(body.contains("say \\\"hi\\\"\\\\\\n"))
        assertTrue(body.contains("describe\\nthis"))
        assertEquals("Bearer abc-123", conn.getRequestProperty("Authorization"))
        assertEquals("POST", conn.requestMethod)
        assertFalse(conn.instanceFollowRedirects)
        assertFalse(conn.useCaches)
        assertEquals(10_000, conn.connectTimeout)
        assertEquals(15_000, conn.readTimeout)
        assertTrue(conn.sslSocketFactory is VisionTlsSocketFactory)
        assertTrue(conn.disconnected && conn.inputClosed && conn.outputClosed)
        assertTrue(secret.isClosed)
        assertTrue(secretBytes.all { it == 0.toByte() })
        assertTrue(pixels.all { it == 0.toByte() })
        assertTrue(conn.writtenArrays.all { bytes -> bytes.all { it == 0.toByte() } })
        assertTrue(conn.readArrays.all { bytes -> bytes.all { it == 0.toByte() } })
    }

    @Test fun multipartWireAndRawCredential() {
        val conn = Fake("""{"data":{"items":[{"url":"https://results.example.com/view?q=cat"}]}}""")
        val provider = multipart().copy(credential = CredentialBinding("key", "X-Api-Key", CredentialScheme.RAW))
        val result = client(conn, VisionSecretResolver { SecretBytes.adopt("Custom value".toByteArray()) })
            .newCall(provider, image()).execute()
        assertEquals(RestVisionResult.Redirect("https://results.example.com/view?q=cat"), result)
        assertEquals("Custom value", conn.getRequestProperty("X-Api-Key"))
        val boundary = conn.getRequestProperty("Content-Type").substringAfter("boundary=")
        val body = conn.sent.toByteArray().toString(Charsets.ISO_8859_1)
        assertTrue(body.startsWith("--$boundary\r\n"))
        assertTrue(body.contains("name=\"image\"; filename=\"crop.png\"\r\nContent-Type: image/png\r\n\r\n"))
        assertTrue(body.endsWith("\r\n--$boundary--\r\n"))
    }

    @Test fun rejectsBeforeOpeningNetworkAndScrubsImage() {
        val configs = listOf(config().copy(endpointUrl = "http://api.example.com"),
            config().copy(endpointUrl = "https://localhost/x"),
            config().copy(endpointUrl = "https://127.0.0.1/x"),
            config().copy(endpointUrl = "https://api.example.com:444/x"),
            config().copy(fileFormFieldName = "image"),
            config().copy(credential = CredentialBinding("key", "X-Key\r\nEvil")))
        for (provider in configs) {
            val pixels = byteArrayOf(7)
            val client = RestVisionApiClient({ error("must not open") }, isMainThread = { false })
            assertFailure(RestVisionError.INVALID_INPUT, client.newCall(provider, image(pixels)).execute())
            assertEquals(0.toByte(), pixels[0])
        }
        val client = RestVisionApiClient({ error("must not open") }, isMainThread = { false })
        assertFailure(RestVisionError.INVALID_INPUT, client.newCall(multipart(), image(), "unsupported").execute())
        assertFailure(RestVisionError.INVALID_INPUT, client.newCall(config(), image(), "x".repeat(4001)).execute())
        assertFailure(RestVisionError.INVALID_INPUT, client.newCall(config(), image(), "\uD800").execute())
        assertFailure(RestVisionError.INVALID_INPUT, client.newCall(config(), image(ByteArray(RestVisionApiClient.MAX_IMAGE_BYTES + 1))).execute())
    }

    @Test fun invalidCredentialAndResolverFailureNeverWrite() {
        for (bytes in listOf("key\r\nInjected: value".toByteArray(), byteArrayOf(0), byteArrayOf(-1), ByteArray(0))) {
            val conn = Fake(chat)
            val secret = SecretBytes.adopt(bytes)
            assertFailure(RestVisionError.CREDENTIAL_UNAVAILABLE,
                client(conn, VisionSecretResolver { secret }).newCall(config().copy(credential = CredentialBinding("key")), image()).execute())
            assertEquals(0, conn.sent.size())
            assertTrue(bytes.all { it == 0.toByte() })
        }
        val conn = Fake(chat)
        assertFailure(RestVisionError.CREDENTIAL_UNAVAILABLE,
            client(conn, VisionSecretResolver { throw IllegalStateException("private detail") })
                .newCall(config().copy(credential = CredentialBinding("key")), image()).execute())
    }

    @Test fun redirectsAndHttpErrorsAreNotReadOrFollowed() {
        for (status in listOf(301, 302, 303, 307, 308, 401, 500)) {
            val conn = Fake("secret server body", status)
            assertFailure(if (status < 400) RestVisionError.HTTP_REDIRECT else RestVisionError.HTTP_STATUS,
                client(conn).newCall(config(), image()).execute())
            assertFalse(conn.instanceFollowRedirects)
            assertEquals(0, conn.inputOpens)
        }
    }

    @Test fun malformedOversizedAndUnsafeResponses() {
        for (body in listOf("not JSON", "{\"choices\":[]}", "{\"a\":1,\"a\":2}",
            "[".repeat(7) + "0" + "]".repeat(7),
            """{"choices":[{"message":{"content":42}}]}""",
            """{"choices":[{"message":{"content":""}}]}""")) {
            assertFailure(RestVisionError.INVALID_RESPONSE, client(Fake(body)).newCall(config(), image()).execute())
        }
        for (url in listOf("http://results.example.com", "https://localhost/x", "javascript:alert(1)", "https://u:p@results.example.com")) {
            assertFailure(RestVisionError.INVALID_RESPONSE,
                client(Fake("""{"data":{"items":[{"url":"$url"}]}}""")).newCall(multipart(), image()).execute())
        }
        val conn = Fake("x".repeat(RestVisionApiClient.MAX_RESPONSE_BYTES + 1))
        assertFailure(RestVisionError.RESPONSE_TOO_LARGE, client(conn).newCall(config(), image()).execute())
        assertTrue(conn.readArrays.all { a -> a.all { it == 0.toByte() } })
        val advertised = Fake(chat).apply { advertisedSize = RestVisionApiClient.MAX_RESPONSE_BYTES + 1L }
        assertFailure(RestVisionError.RESPONSE_TOO_LARGE, client(advertised).newCall(config(), image()).execute())
        assertEquals(0, advertised.inputOpens)
        val invalidUtf8 = Fake("").apply { rawResponse = byteArrayOf(-1) }
        assertFailure(RestVisionError.INVALID_RESPONSE, client(invalidUtf8).newCall(config(), image()).execute())
    }

    @Test fun permissionAndSocketFailuresAreSafe() {
        for (exception in listOf(SecurityException("denied private"), SocketException("EPERM"), java.io.IOException("private"))) {
            val pixels = byteArrayOf(7)
            val client = RestVisionApiClient({ throw exception }, isMainThread = { false })
            assertFailure(if (exception is java.io.IOException && exception !is SocketException) RestVisionError.TRANSPORT
                else RestVisionError.NETWORK_UNAVAILABLE, client.newCall(config(), image(pixels)).execute())
            assertEquals(0.toByte(), pixels[0])
        }
    }

    @Test fun ioExceptionsScrubOwnedBuffers() {
        for (duringRead in listOf(false, true)) {
            val conn = Fake(chat)
            val client = client(conn)
            if (duringRead) conn.onRead = { throw java.io.IOException("server private detail") }
            else conn.onWrite = { throw java.io.IOException("private detail") }
            val pixels = byteArrayOf(7)
            assertFailure(RestVisionError.TRANSPORT, client.newCall(config(), image(pixels)).execute())
            assertTrue(conn.disconnected && conn.outputClosed)
            assertTrue(pixels.all { it == 0.toByte() })
            assertTrue(conn.writtenArrays.all { a -> a.all { it == 0.toByte() } })
            assertTrue(conn.readArrays.all { a -> a.all { it == 0.toByte() } })
        }
    }

    @Test fun cancellationAndGeneration() {
        val conn = Fake(chat)
        val client = client(conn)
        val pixels = byteArrayOf(7)
        val first = client.newCall(config(), image(pixels))
        val next = client.newCall(config(), image())
        assertFalse(first.isCurrent)
        assertEquals(0.toByte(), pixels[0])
        assertFailure(RestVisionError.CANCELLED, first.execute())
        assertTrue(next.isCurrent)
        client.close()
        assertFalse(next.isCurrent)
        assertFailure(RestVisionError.CANCELLED, next.execute())
    }

    @Test fun cancellationDuringReadAndWriteClosesAndScrubs() {
        for (duringRead in listOf(false, true)) {
            val conn = Fake(chat)
            val client = client(conn)
            val pixels = byteArrayOf(7)
            val call = client.newCall(config(), image(pixels))
            if (duringRead) conn.onRead = { call.close() } else conn.onWrite = { call.close() }
            assertFailure(RestVisionError.CANCELLED, call.execute())
            assertTrue(conn.disconnected && conn.outputClosed)
            if (duringRead) assertTrue(conn.inputClosed)
            assertTrue(pixels.all { it == 0.toByte() })
            assertTrue(conn.writtenArrays.all { a -> a.all { it == 0.toByte() } })
            assertTrue(conn.readArrays.all { a -> a.all { it == 0.toByte() } })
        }
    }

    @Test fun callerCancellationUnblocksActiveIo() {
        for (duringRead in listOf(false, true)) {
            val conn = Fake(chat)
            val client = client(conn)
            val call = client.newCall(config(), image())
            val entered = java.util.concurrent.CountDownLatch(1)
            val released = java.util.concurrent.CountDownLatch(1)
            val block = {
                entered.countDown()
                check(released.await(5, java.util.concurrent.TimeUnit.SECONDS))
            }
            if (duringRead) conn.onRead = block else conn.onWrite = block
            conn.onDisconnect = { released.countDown() }
            val result = java.util.concurrent.atomic.AtomicReference<RestVisionResult>()
            val worker = Thread { result.set(call.execute()) }
            worker.start()
            try {
                assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
                call.close()
                worker.join(5000)
                assertFalse(worker.isAlive)
                assertFailure(RestVisionError.CANCELLED, result.get())
                assertTrue(conn.disconnected && conn.outputClosed)
            } finally {
                released.countDown()
                client.close()
                worker.join(5000)
            }
        }
    }

    @Test fun aadBindsCredentialToDestinationAndPlacement() {
        val base = config().copy(credential = CredentialBinding("key"))
        val aad = KeystoreVisionSecretResolver.associatedData(base)
        assertTrue(String(aad).startsWith("snipsearch-rest-v1\nkey\nhttps://"))
        for (changed in listOf(base.copy(endpointUrl = "https://other.example.com/v1"),
            base.copy(credential = CredentialBinding("other")),
            base.copy(credential = CredentialBinding("key", "X-Key")),
            base.copy(credential = CredentialBinding("key", scheme = CredentialScheme.RAW)))) {
            assertFalse(aad.contentEquals(KeystoreVisionSecretResolver.associatedData(changed)))
        }
    }

    @Test fun mainThreadNeverNetworks() {
        val pixels = byteArrayOf(7)
        val client = RestVisionApiClient({ error("must not open") }, isMainThread = { true })
        assertFailure(RestVisionError.MAIN_THREAD, client.newCall(config(), image(pixels)).execute())
        assertEquals(0.toByte(), pixels[0])
    }

    @Test fun tlsProtocolsAndPlatformTrustFactory() {
        val factory = VisionTlsSocketFactory(SSLContext.getDefault().socketFactory)
        (factory.createSocket() as SSLSocket).use { socket ->
            assertTrue(socket.enabledProtocols.isNotEmpty())
            assertTrue(socket.enabledProtocols.all { it == "TLSv1.2" || it == "TLSv1.3" })
        }
    }

    @Test fun responseNumbersDoNotRelaxConfigurationJson() {
        for (number in listOf("1799999999", "-1", "1.25", "1e9")) {
            assertEquals(JsonValue.JNull, StrictJson.parseResponse(number))
            try { StrictJson.parse(number); fail("configuration accepted number") } catch (_: StrictJsonException) { }
        }
        for (number in listOf("01", "1.", "1e", "--1", "+1", "NaN")) {
            try { StrictJson.parseResponse(number); fail("invalid number accepted") } catch (_: StrictJsonException) { }
        }
    }

    private fun assertFailure(error: RestVisionError, result: RestVisionResult) =
        assertEquals(RestVisionResult.Failure(error), result)

    private class Fake(response: String, private val status: Int = 200) : HttpsURLConnection(URL("https://api.example.com")) {
        val sent = ByteArrayOutputStream()
        val writtenArrays = mutableListOf<ByteArray>()
        val readArrays = mutableListOf<ByteArray>()
        var rawResponse = response.toByteArray()
        var advertisedSize = -1L
        var disconnected = false
        var outputClosed = false
        var inputClosed = false
        var inputOpens = 0
        var onWrite: () -> Unit = {}
        var onRead: () -> Unit = {}
        var onDisconnect: () -> Unit = {}
        override fun getOutputStream(): OutputStream = object : OutputStream() {
            override fun write(b: Int) { sent.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) {
                writtenArrays += b
                sent.write(b, off, len)
                onWrite()
            }
            override fun close() { outputClosed = true }
        }
        override fun getInputStream(): InputStream {
            inputOpens++
            return object : ByteArrayInputStream(rawResponse) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    readArrays += b
                    val count = super.read(b, off, len)
                    onRead()
                    return count
                }
                override fun close() { inputClosed = true }
            }
        }
        override fun getResponseCode() = status
        override fun getContentLengthLong() = advertisedSize
        override fun connect() {}
        override fun disconnect() { disconnected = true; onDisconnect() }
        override fun usingProxy() = false
        override fun getCipherSuite() = "TLS_AES_128_GCM_SHA256"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }
}
