package com.snipsearch.search

import com.snipsearch.security.KeystoreSecretCipher
import com.snipsearch.security.SecretBytes
import com.snipsearch.security.SecretTestKeyBackend
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketException
import java.net.URL
import java.net.UnknownHostException
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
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
        assertEquals("SnipSearch", conn.getRequestProperty("User-Agent"))
        assertFalse(conn.instanceFollowRedirects)
        assertFalse(conn.useCaches)
        assertEquals(10_000, conn.connectTimeout)
        assertEquals(90_000, conn.readTimeout)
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
        for (status in listOf(301, 302, 303, 307, 308, 400, 401, 403, 429, 500)) {
            val conn = Fake("secret server body", status)
            assertFailure(when (status) {
                in 300..399 -> RestVisionError.HTTP_REDIRECT
                401, 403 -> RestVisionError.AUTH
                429 -> RestVisionError.RATE_LIMITED
                in 500..599 -> RestVisionError.SERVER
                else -> RestVisionError.HTTP_STATUS
            },
                client(conn).newCall(config(), image()).execute())
            assertFalse(conn.instanceFollowRedirects)
            assertEquals(0, conn.inputOpens)
        }
    }

    @Test fun credentialedMultipartRedirectIsRefusedWithoutReadingLocation() {
        // The provider contract returns results in JSON; a server redirect is never followed or surfaced.
        for (status in listOf(302, 303, 307)) {
            val secret = "secret-token".toByteArray()
            val conn = Fake("""{"data":{"items":[{"url":"https://results.example/x"}]}}""", status)
            val provider = multipart().copy(credential = CredentialBinding("key"))
            assertFailure(RestVisionError.HTTP_REDIRECT,
                client(conn, VisionSecretResolver { SecretBytes.adopt(secret) }).newCall(provider, image()).execute())
            assertFalse(conn.instanceFollowRedirects)
            assertEquals(0, conn.headerReads)
            assertEquals(0, conn.inputOpens)
            assertTrue(secret.all { it == 0.toByte() })
        }
    }

    @Test fun sealRefusesProvidersACallWouldReject() {
        val cipher = KeystoreSecretCipher(SecretTestKeyBackend(), strongBoxAvailable = { false })
        val resolver = KeystoreVisionSecretResolver(cipher) { null }
        val bound = config().copy(credential = CredentialBinding("ref-1", "Authorization", CredentialScheme.BEARER))
        for (invalid in listOf(
            bound.copy(endpointUrl = "https://API.example.com/v1/chat/completions"),
            bound.copy(endpointUrl = "http://api.example.com/v1/chat/completions"),
            bound.copy(modelName = null),
            bound.copy(credential = null),
        )) {
            SecretBytes.adopt("secret-token".toByteArray()).use { secret ->
                try {
                    resolver.seal(invalid, secret)
                    fail("sealed for $invalid")
                } catch (_: IllegalArgumentException) { }
            }
        }
        SecretBytes.adopt("secret-token".toByteArray()).use { secret -> assertTrue(resolver.seal(bound, secret).isNotEmpty()) }
    }

    @Test fun malformedOversizedAndUnsafeResponses() {
        for (body in listOf("not JSON", "{\"choices\":[]}", "{\"a\":1,\"a\":2}",
            "[".repeat(17) + "0" + "]".repeat(17),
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

    @Test fun typedFailureCategoriesDoNotGuessPermissionFromExceptionMessages() {
        val failures = listOf(
            SecurityException("denied private") to RestVisionError.NETWORK_UNAVAILABLE,
            SocketException("EPERM") to RestVisionError.TRANSPORT,
            java.net.ConnectException("refused private") to RestVisionError.TRANSPORT,
            javax.net.ssl.SSLException("reset private") to RestVisionError.TRANSPORT,
            javax.net.ssl.SSLHandshakeException("private") to RestVisionError.TLS,
            javax.net.ssl.SSLPeerUnverifiedException("private") to RestVisionError.TLS,
            javax.net.ssl.SSLProtocolException("private") to RestVisionError.TLS,
            java.io.IOException("private") to RestVisionError.TRANSPORT,
        )
        for ((exception, expected) in failures) {
            val pixels = byteArrayOf(7)
            val client = RestVisionApiClient({ throw exception }, isMainThread = { false })
            assertFailure(expected, client.newCall(config(), image(pixels)).execute())
            assertEquals(0.toByte(), pixels[0])
            lateinit var call: RestVisionApiClient.Call
            val cancelling = RestVisionApiClient({ call.close(); throw exception }, isMainThread = { false })
            call = cancelling.newCall(config(), image())
            assertFailure(RestVisionError.CANCELLED, call.execute())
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
        assertEquals(32, aad.size)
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
        for (number in listOf("01", "1.", "1e", "--1", "+1", "NaN", "1e+", "-", "0.")) {
            try { StrictJson.parseResponse(number); fail("invalid number accepted") } catch (_: StrictJsonException) { }
        }
    }

    @Test fun responseJsonAllowsLongStringsAndDepthUpTo16WhileConfigStaysStrict() {
        val longText = "a".repeat(5000)
        val responseJson = """{"choices":[{"message":{"content":"$longText"}}]}"""
        val parsed = StrictJson.parseResponse(responseJson) as JsonValue.JObject
        assertNotNull(parsed.members["choices"])
        try { StrictJson.parse(responseJson); fail("config should reject >4096") } catch (_: StrictJsonException) { }

        // Depth 7 (e.g. nested annotations/logprobs)
        val depth7 = """{"a":{"b":{"c":{"d":{"e":{"f":{"g":"ok"}}}}}}}"""
        assertNotNull(StrictJson.parseResponse(depth7))
        try { StrictJson.parse(depth7); fail("config should reject depth 7") } catch (_: StrictJsonException) { }

        // Depth 17 rejected in response
        val depth17 = "{".repeat(17) + "}" .repeat(17)
        try { StrictJson.parseResponse(depth17); fail("response should reject depth 17") } catch (_: StrictJsonException) { }
    }

    @Test fun unknownHostMapsToNetworkUnavailableAndRespectsCancellation() {
        val conn = Fake(chat).apply { onConnectThrow = UnknownHostException("offline") }
        assertFailure(RestVisionError.NETWORK_UNAVAILABLE, client(conn).newCall(config(), image()).execute())

        lateinit var call: RestVisionApiClient.Call
        val cancelConn = Fake(chat).apply {
            onGetOutputStream = { call.close() }
        }
        call = client(cancelConn).newCall(config(), image())
        assertFailure(RestVisionError.CANCELLED, call.execute())
    }

    @Test fun promptNormalizationBearerWhitespaceAndAcceptHeader() {
        // Blank prompt normalized to absent (works on multipart too)
        val mpConn = Fake("""{"data":{"items":[{"url":"https://results.example.com/ok"}]}}""")
        assertEquals(
            RestVisionResult.Redirect("https://results.example.com/ok"),
            client(mpConn).newCall(multipart(), image(), "   \r\n\t  ").execute(),
        )

        // CRLF -> LF in chat prompt
        val chatConn = Fake(chat)
        assertEquals(
            RestVisionResult.Text("A result"),
            client(chatConn).newCall(config(), image(), "line1\r\nline2").execute(),
        )
        assertTrue(chatConn.sent.toString("UTF-8").contains("line1\\nline2"))

        // Bearer whitespace rejected
        val bearerProvider = config().copy(credential = CredentialBinding("key", "Authorization", CredentialScheme.BEARER))
        val bearerConn = Fake(chat)
        assertFailure(
            RestVisionError.CREDENTIAL_UNAVAILABLE,
            client(bearerConn, VisionSecretResolver { SecretBytes.adopt("tok en".toByteArray()) })
                .newCall(bearerProvider, image()).execute(),
        )

        val rawProvider = config().copy(credential = CredentialBinding("key", "X-Api-Key", CredentialScheme.RAW))
        for (value in listOf(" leading", "trailing ")) {
            val rawConn = Fake(chat)
            assertFailure(RestVisionError.CREDENTIAL_UNAVAILABLE,
                client(rawConn, VisionSecretResolver { SecretBytes.adopt(value.toByteArray()) })
                    .newCall(rawProvider, image()).execute())
            assertEquals(0, rawConn.sent.size())
        }

        // Accept header forbidden
        val acceptProvider = config().copy(credential = CredentialBinding("key", "Accept", CredentialScheme.RAW))
        assertTrue(ProviderValidator.validate(acceptProvider, allowReservedIds = true).isNotEmpty())
        assertFailure(RestVisionError.INVALID_INPUT, client(Fake(chat)).newCall(acceptProvider, image()).execute())
    }

    @Test fun keystoreAssociatedDataDigestAndRoundTrip() {
        val longUrl = "https://api.example.com/v1/vision/" + "a".repeat(1500)
        val provider = config().copy(
            endpointUrl = longUrl,
            credential = CredentialBinding("ref-1", "Authorization", CredentialScheme.BEARER),
        )
        val aad = KeystoreVisionSecretResolver.associatedData(provider)
        assertEquals(32, aad.size)

        val cipher = KeystoreSecretCipher(SecretTestKeyBackend(), strongBoxAvailable = { false })
        val envelope = SecretBytes.adopt("secret-token".toByteArray()).use { secret ->
            KeystoreVisionSecretResolver(cipher) { null }.seal(provider, secret)
        }
        val resolver = KeystoreVisionSecretResolver(cipher) { if (it == "ref-1") envelope else null }
        resolver.resolve(provider).use { resolved ->
            resolved.read { bytes -> assertEquals("secret-token", String(bytes, Charsets.US_ASCII)) }
        }

        // Wrong AAD (changed endpoint) fails
        val wrongProvider = provider.copy(endpointUrl = longUrl + "b")
        try {
            resolver.resolve(wrongProvider)
            fail("expected AAD mismatch")
        } catch (_: Exception) {
        }
    }

    @Test fun tlsSocketTrackerCancelsDuringLayeringAndRejectsAfterCancel() {
        val cancelledFlags = booleanArrayOf(false)
        val tracked = mutableListOf<Socket>()
        val tracker = object : TlsSocketTracker {
            override fun checkNotCancelled() { if (cancelledFlags[0]) throw IOException("Cancelled") }
            override fun track(socket: Socket) {
                if (cancelledFlags[0]) {
                    socket.close()
                    throw IOException("Cancelled")
                }
                tracked += socket
            }
            override fun untrack(socket: Socket) { tracked.remove(socket) }
        }
        val underlying = Socket()
        val delegate = object : SSLSocketFactory() {
            override fun getDefaultCipherSuites() = emptyArray<String>()
            override fun getSupportedCipherSuites() = emptyArray<String>()
            override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket {
                assertTrue(tracked.contains(s))
                cancelledFlags[0] = true
                return SSLContext.getDefault().socketFactory.createSocket()
            }
            override fun createSocket() = throw UnsupportedOperationException()
            override fun createSocket(host: String, port: Int) = throw UnsupportedOperationException()
            override fun createSocket(host: String, port: Int, local: java.net.InetAddress, localPort: Int) = throw UnsupportedOperationException()
            override fun createSocket(host: java.net.InetAddress, port: Int) = throw UnsupportedOperationException()
            override fun createSocket(host: java.net.InetAddress, port: Int, local: java.net.InetAddress, localPort: Int) = throw UnsupportedOperationException()
        }
        val factory = VisionTlsSocketFactory(delegate, tracker)
        try {
            factory.createSocket(underlying, "api.example.com", 443, true)
            fail("expected cancellation")
        } catch (_: IOException) {
            assertTrue(underlying.isClosed)
        }
    }

    @Test fun alreadyCancelledLayeringClosesUnderlyingSocketBeforeDelegateRuns() {
        val raw = Socket()
        val tracker = object : TlsSocketTracker {
            override fun checkNotCancelled() { throw IOException("cancelled") }
            override fun track(socket: Socket) { fail("must not track after cancellation") }
            override fun untrack(socket: Socket) {}
        }
        try {
            VisionTlsSocketFactory(SSLContext.getDefault().socketFactory, tracker)
                .createSocket(raw, "api.example.com", 443, true)
            fail("expected cancellation")
        } catch (_: IOException) {
            assertTrue(raw.isClosed)
        }
    }

    @Test fun destroyedClientRejectsNewUploadsAndScrubsTheirImages() {
        var connections = 0
        val c = RestVisionApiClient(connections = { connections++; Fake(chat) }, isMainThread = { false })
        c.close()
        val payload = image()
        val call = c.newCall(config(), payload)
        assertFalse(call.isCurrent)
        assertFailure(RestVisionError.CANCELLED, call.execute())
        assertEquals(0, connections)
        assertNull(payload.detachBytes())
    }

    @Test fun silentModelTimeoutHasSpecificSafeErrorAndCancellationWins() {
        val conn = Fake(chat)
        conn.onGetOutputStream = { throw java.net.SocketTimeoutException() }
        assertFailure(RestVisionError.TIMEOUT, client(conn).newCall(config(), image()).execute())
        val cancelled = Fake(chat)
        val call = client(cancelled).newCall(config(), image())
        cancelled.onGetOutputStream = { call.close(); throw java.net.SocketTimeoutException() }
        assertFailure(RestVisionError.CANCELLED, call.execute())
    }

    private class ManualDeadline : VisionDeadlineScheduler {
        lateinit var expire: () -> Unit
        var duration = 0L
        var removed = false
        override fun schedule(delayMillis: Long, expire: () -> Unit): AutoCloseable {
            duration = delayMillis
            this.expire = expire
            return AutoCloseable { removed = true }
        }
    }

    @Test fun totalDeadlineStopsTrickledResponsesAndLateExpiryCannotInvalidateSuccess() {
        for (provider in listOf(config(), multipart())) {
            val clock = ManualDeadline()
            val conn = Fake(chat)
            conn.onRead = { clock.expire() }
            val c = RestVisionApiClient({ conn }, isMainThread = { false }, deadlines = clock)
            val call = c.newCall(provider, image())
            assertFailure(RestVisionError.TIMEOUT, call.execute())
            assertEquals(if (provider.requestFormat == VisionRequestFormat.OPENAI_CHAT_COMPLETIONS) 120_000L else 30_000L, clock.duration)
            assertTrue(clock.removed)
            assertFalse(call.isCurrent)
            assertTrue(conn.readArrays.all { bytes -> bytes.all { it == 0.toByte() } })
            c.close()
        }
        val clock = ManualDeadline()
        val c = RestVisionApiClient({ Fake(chat) }, isMainThread = { false }, deadlines = clock)
        val call = c.newCall(config(), image())
        assertEquals(RestVisionResult.Text("A result"), call.execute())
        assertTrue(clock.removed)
        clock.expire() // A racing timer after completion must not revoke the completed result.
        assertTrue(call.isCurrent)
        c.close()
    }

    @Test fun successCommitsAtomicallyAgainstTheWatchdogWhileExplicitCancelStillRevokes() {
        for (provider in listOf(config(), multipart())) {
            val body = if (provider.requestFormat == VisionRequestFormat.OPENAI_CHAT_COMPLETIONS) chat
                else """{"data":{"items":[{"url":"https://results.example.com/ok"}]}}"""
            // Last injectable point before the commit: the whole body is read, nothing is returned yet.
            val late = ManualDeadline()
            val racing = Fake(body).apply { onInputClose = { late.expire() } }
            val lost = RestVisionApiClient({ racing }, isMainThread = { false }, deadlines = late)
            val lostCall = lost.newCall(provider, image())
            assertFailure(RestVisionError.TIMEOUT, lostCall.execute())
            assertFalse(lostCall.isCurrent)
            lost.close()

            val clock = ManualDeadline()
            val conn = Fake(body)
            val c = RestVisionApiClient({ conn }, isMainThread = { false }, deadlines = clock)
            val call = c.newCall(provider, image())
            assertFalse(call.execute() is RestVisionResult.Failure)
            clock.expire() // After commit, the watchdog cannot revoke the delivered result.
            assertTrue(call.isCurrent)
            // The client never replaces platform hostname verification, before or after the call.
            assertSame(HttpsURLConnection.getDefaultHostnameVerifier(), conn.hostnameVerifier)
            call.close() // An explicit cancel still revokes it for the consumer's isCurrent check.
            assertFalse(call.isCurrent)
            c.close()
        }
    }

    @Test fun resultUrlsArePublicHttpsInertDataAndNeverFetched() {
        fun run(url: String): Pair<RestVisionResult, Int> {
            var opened = 0
            val conn = Fake("""{"data":{"items":[{"url":"$url"}]}}""")
            val result = RestVisionApiClient({ opened++; conn }, isMainThread = { false }).use {
                it.newCall(multipart(), image()).execute()
            }
            return result to opened
        }
        // Cross-origin public HTTPS is allowed, returned only as data; the client opens no second connection.
        for (url in listOf(
            "https://cdn.other-origin.example/view?q=cat&page=2",
            "https://results.example.com/ok",
            // Vendor-prefixed signature names are not recognized by the exact-name credential rules.
            "https://cdn.other-origin.example/img?X-Amz-Signature=abc",
        )) assertEquals(url, RestVisionResult.Redirect(url) to 1, run(url))
        for (url in listOf(
            "http://results.example.com/x",
            "HTTPS://results.example.com/x",
            "https://user@results.example.com/x",
            "https://203.0.113.5/x",
            "https://[2001:db8::1]/x",
            "https://localhost/x",
            "https://printer.local/x",
            "https://results.example.com:8443/x",
            "https://Results.example.com/x",
            "https://results.example.com/a/../b",
            "https://results.example.com/x#fragment",
            "https://results.example.com/x?sig=abc",
            "https://results.example.com/x?signature=abc",
            "https://results.example.com/x?access_token=abc",
            "https://results.example.com/x?api-key=abc",
            "https://results.example.com/x?",
            "javascript:alert(1)",
            "intent://scan/#Intent;end",
            "content://com.example/x",
        )) assertEquals(url, RestVisionResult.Failure(RestVisionError.INVALID_RESPONSE) to 1, run(url))
    }

    @Test fun totalDeadlineClosesLayeredSocketToUnblockStalledUploadWithoutBlockingWatchdog() {
        val clock = ManualDeadline()
        val conn = Fake(chat)
        val entered = java.util.concurrent.CountDownLatch(1)
        val released = java.util.concurrent.CountDownLatch(1)
        val raw = object : Socket() {
            override fun close() { released.countDown(); super.close() }
        }
        val platform = SSLContext.getDefault().socketFactory
        conn.sslSocketFactory = object : SSLSocketFactory() {
            override fun getDefaultCipherSuites() = platform.defaultCipherSuites
            override fun getSupportedCipherSuites() = platform.supportedCipherSuites
            override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket = platform.createSocket()
            override fun createSocket() = throw UnsupportedOperationException()
            override fun createSocket(host: String, port: Int) = throw UnsupportedOperationException()
            override fun createSocket(host: String, port: Int, local: java.net.InetAddress, localPort: Int) = throw UnsupportedOperationException()
            override fun createSocket(host: java.net.InetAddress, port: Int) = throw UnsupportedOperationException()
            override fun createSocket(host: java.net.InetAddress, port: Int, local: java.net.InetAddress, localPort: Int) = throw UnsupportedOperationException()
        }
        conn.onGetOutputStream = { conn.sslSocketFactory.createSocket(raw, "api.example.com", 443, true) }
        conn.onWrite = { entered.countDown(); check(released.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
        val watchdogThread = Thread.currentThread()
        val blockedWatchdog = java.util.concurrent.atomic.AtomicBoolean(false)
        conn.onDisconnect = { if (Thread.currentThread() === watchdogThread) blockedWatchdog.set(true) }
        val c = RestVisionApiClient({ conn }, isMainThread = { false }, deadlines = clock)
        val call = c.newCall(config(), image())
        val result = java.util.concurrent.atomic.AtomicReference<RestVisionResult>()
        val worker = Thread { result.set(call.execute()) }
        worker.start()
        try {
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            clock.expire()
            worker.join(5000)
            assertFalse(worker.isAlive)
            assertFailure(RestVisionError.TIMEOUT, result.get())
            assertTrue(raw.isClosed)
            assertFalse(blockedWatchdog.get())
            assertTrue(conn.writtenArrays.all { bytes -> bytes.all { it == 0.toByte() } })
        } finally {
            released.countDown()
            c.close()
            worker.join(5000)
        }
    }

    @Test fun totalDeadlineClosesRawSocketBeforeTlsAndUnblocksStalledRead() {
        val clock = ManualDeadline()
        val conn = Fake(chat)
        val entered = java.util.concurrent.CountDownLatch(1)
        val released = java.util.concurrent.CountDownLatch(1)
        val platform = SSLContext.getDefault().socketFactory
        lateinit var tls: Socket
        val rawFirst = java.util.concurrent.atomic.AtomicBoolean(false)
        val raw = object : Socket() {
            override fun close() {
                rawFirst.set(!tls.isClosed)
                super.close()
                released.countDown()
            }
        }
        conn.sslSocketFactory = object : SSLSocketFactory() {
            override fun getDefaultCipherSuites() = platform.defaultCipherSuites
            override fun getSupportedCipherSuites() = platform.supportedCipherSuites
            override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
                platform.createSocket().also { tls = it }
            override fun createSocket() = throw UnsupportedOperationException()
            override fun createSocket(host: String, port: Int) = throw UnsupportedOperationException()
            override fun createSocket(host: String, port: Int, local: java.net.InetAddress, localPort: Int) = throw UnsupportedOperationException()
            override fun createSocket(host: java.net.InetAddress, port: Int) = throw UnsupportedOperationException()
            override fun createSocket(host: java.net.InetAddress, port: Int, local: java.net.InetAddress, localPort: Int) = throw UnsupportedOperationException()
        }
        conn.onGetOutputStream = { conn.sslSocketFactory.createSocket(raw, "api.example.com", 443, true) }
        conn.onRead = { entered.countDown(); check(released.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
        val c = RestVisionApiClient({ conn }, isMainThread = { false }, deadlines = clock)
        val result = java.util.concurrent.atomic.AtomicReference<RestVisionResult>()
        val worker = Thread { result.set(c.newCall(config(), image()).execute()) }
        worker.start()
        try {
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            clock.expire()
            worker.join(5000)
            assertFalse(worker.isAlive)
            assertFailure(RestVisionError.TIMEOUT, result.get())
            assertTrue(rawFirst.get())
            assertTrue(raw.isClosed && tls.isClosed)
            assertTrue(conn.readArrays.all { bytes -> bytes.all { it == 0.toByte() } })
        } finally {
            released.countDown()
            c.close()
            worker.join(5000)
        }
    }

    @Test fun sessionCloseDoesNotBlockOnPlatformDisconnect() {
        val clock = ManualDeadline()
        val conn = Fake(chat)
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val disconnectEntered = java.util.concurrent.CountDownLatch(1)
        conn.onWrite = { entered.countDown(); check(release.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
        conn.onDisconnect = { disconnectEntered.countDown(); check(release.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
        val c = RestVisionApiClient({ conn }, isMainThread = { false }, deadlines = clock)
        val call = c.newCall(config(), image())
        val worker = Thread { call.execute() }
        worker.start()
        try {
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            clock.expire()
            // A timeout must leave the connection available for explicit session cancellation.
            val closed = java.util.concurrent.CountDownLatch(1)
            val closer = Thread { call.close(); closed.countDown() }
            closer.start()
            assertTrue(closed.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(disconnectEntered.await(2, java.util.concurrent.TimeUnit.SECONDS))
            closer.join(2000)
        } finally {
            release.countDown()
            c.close()
            worker.join(5000)
        }
    }

    @Test fun timeoutThenCancelHandsOffConnectionOnlyOnce() {
        val clock = ManualDeadline()
        val conn = Fake(chat)
        var disconnects = 0
        val client = RestVisionApiClient({ conn }, isMainThread = { false }, deadlines = clock,
            disconnectAsync = { assertSame(conn, it); disconnects++ })
        val call = client.newCall(config(), image())
        conn.onWrite = { clock.expire(); call.close(); call.close() }
        assertFailure(RestVisionError.CANCELLED, call.execute())
        assertEquals(1, disconnects)
        assertTrue(conn.disconnected)
        client.close()
        assertEquals(1, disconnects)
    }

    @Test fun realDeadlineSchedulerFiresAndRemovesCancelledTasks() {
        val executor = java.util.concurrent.ScheduledThreadPoolExecutor(1)
        try {
            val scheduler = SystemVisionDeadlineScheduler(executor)
            val fired = java.util.concurrent.CountDownLatch(1)
            scheduler.schedule(10L) { fired.countDown() }.use {
                assertTrue(fired.await(5, java.util.concurrent.TimeUnit.SECONDS))
            }
            val cancelled = scheduler.schedule(120_000L) { fail("cancelled timer fired") }
            assertEquals(1, executor.queue.size)
            cancelled.close()
            assertEquals(0, executor.queue.size)
            assertEquals(150L, executor.getKeepAliveTime(java.util.concurrent.TimeUnit.SECONDS))
        } finally { executor.shutdownNow() }
    }

    @Test fun builtInVisionFactoryExecutesItsChatSchema() {
        val result = BuiltInProviders.openAiCompatibleVision("https://api.example.com/v1/chat/completions", "synthetic-model")
        val provider = (result as ProviderResult.Valid).value
        val conn = Fake(chat)
        assertEquals(RestVisionResult.Text("A result"), client(conn).newCall(provider, image(), "synthetic prompt").execute())
        val body = conn.sent.toString("UTF-8")
        assertTrue(body.contains("synthetic-model"))
        assertTrue(body.contains("synthetic prompt"))
        assertTrue(body.contains("data:image/png;base64,"))
    }

    @Test fun explicitCancellationWinsOverTotalDeadline() {
        val clock = ManualDeadline()
        val conn = Fake(chat)
        val c = RestVisionApiClient({ conn }, isMainThread = { false }, deadlines = clock)
        val call = c.newCall(config(), image())
        conn.onWrite = { clock.expire(); call.close() }
        assertFailure(RestVisionError.CANCELLED, call.execute())
        assertTrue(clock.removed)
        c.close()
    }

    @Test fun tlsFailuresHaveSafeCategoryWithoutExceptionDetails() {
        val conn = Fake(chat)
        conn.onGetOutputStream = { throw javax.net.ssl.SSLHandshakeException("private certificate detail") }
        assertFailure(RestVisionError.TLS, client(conn).newCall(config(), image()).execute())
    }

    @Test fun requestsRetainPlatformHostnameVerification() {
        val conn = Fake(chat)
        val platformVerifier = javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier()
        assertSame(platformVerifier, conn.hostnameVerifier)
        assertEquals(RestVisionResult.Text("A result"), client(conn).newCall(config(), image()).execute())
        assertSame(platformVerifier, conn.hostnameVerifier)
    }

    @Test fun completedCallClosesTrackedTlsSocketAndDisablesKeepAlive() {
        val conn = Fake(chat)
        lateinit var socket: Socket
        conn.onGetOutputStream = { socket = conn.sslSocketFactory.createSocket() }
        assertEquals(RestVisionResult.Text("A result"), client(conn).newCall(config(), image()).execute())
        assertEquals("close", conn.getRequestProperty("Connection"))
        assertTrue(socket.isClosed)
    }

    @Test fun cancellationBeforeTlsCreationSendsNoBody() {
        val conn = Fake(chat)
        val call = client(conn).newCall(config(), image())
        conn.onGetOutputStream = {
            call.close()
            conn.sslSocketFactory.createSocket()
        }
        assertFailure(RestVisionError.CANCELLED, call.execute())
        assertEquals(0, conn.sent.size())
    }

    @Test fun responseAllowsBoundedTokenArraysAndBase64SpansMultipleChunks() {
        val tokens = List(100) { "1" }.joinToString(",")
        val conn = Fake("{\"tokens\":[$tokens],\"choices\":[{\"message\":{\"content\":\"ok\"}}]}")
        val pixels = ByteArray(7001) { (it % 251).toByte() }
        val expected = pixels.copyOf()
        assertEquals(RestVisionResult.Text("ok"), client(conn).newCall(config(), image(pixels)).execute())
        val payload = conn.sent.toString("UTF-8").substringAfter(";base64,").substringBefore('"')
        assertArrayEquals(expected, java.util.Base64.getDecoder().decode(payload))
        assertTrue(pixels.all { it == 0.toByte() })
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
        var headerReads = 0
        var onWrite: () -> Unit = {}
        var onRead: () -> Unit = {}
        var onInputClose: () -> Unit = {}
        var onDisconnect: () -> Unit = {}
        var onGetOutputStream: () -> Unit = {}
        var onConnectThrow: Exception? = null
        override fun getOutputStream(): OutputStream {
            onConnectThrow?.let { throw it }
            onGetOutputStream()
            return object : OutputStream() {
                override fun write(b: Int) { sent.write(b) }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    writtenArrays += b
                    sent.write(b, off, len)
                    onWrite()
                }
                override fun close() { outputClosed = true }
            }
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
                override fun close() { inputClosed = true; onInputClose() }
            }
        }
        override fun getResponseCode() = status
        override fun getHeaderField(name: String?): String? {
            headerReads++
            return if (name.equals("Location", ignoreCase = true)) "https://elsewhere.example/landing" else null
        }
        override fun getContentLengthLong() = advertisedSize
        override fun connect() {}
        override fun disconnect() { disconnected = true; onDisconnect() }
        override fun usingProxy() = false
        override fun getCipherSuite() = "TLS_AES_128_GCM_SHA256"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }
}
