package com.snipsearch.search

import android.os.Looper
import android.system.ErrnoException
import android.system.OsConstants
import com.snipsearch.security.KeystoreSecretCipher
import com.snipsearch.security.SecretBytes
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.net.SocketException
import java.net.URL
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

internal enum class RestVisionError {
    INVALID_INPUT, CREDENTIAL_UNAVAILABLE, NETWORK_UNAVAILABLE, TRANSPORT, TLS, TIMEOUT, HTTP_STATUS, AUTH, RATE_LIMITED, SERVER,
    HTTP_REDIRECT, INVALID_RESPONSE, RESPONSE_TOO_LARGE, CANCELLED, MAIN_THREAD,
}

/** Data only. The consumer owns native text rendering and any explicit navigation decision. */
internal sealed interface RestVisionResult {
    data class Text(val text: String) : RestVisionResult
    /**
     * Inert result URL from the provider's JSON. It passed the public-HTTPS endpoint policy but may
     * be on another origin than the endpoint. The client never fetches it; open it only on an
     * explicit user action.
     */
    data class Redirect(val url: String) : RestVisionResult
    data class Failure(val error: RestVisionError) : RestVisionResult
}

internal fun interface VisionSecretResolver {
    /** Returns a newly owned secret, closed by the transport. */
    fun resolve(provider: SearchProviderConfig.RestVisionProvider): SecretBytes
}

/** No persistence. The resolver supplies encrypted envelopes only, never plaintext settings. */
internal class KeystoreVisionSecretResolver(
    private val cipher: KeystoreSecretCipher,
    private val envelope: (String) -> String?,
) : VisionSecretResolver {
    /** Returns an envelope only; the caller owns storage and the supplied secret's lifetime. */
    fun seal(provider: SearchProviderConfig.RestVisionProvider, secret: SecretBytes): String {
        // Bind only configurations a call would accept, so the AAD covers the canonical endpoint.
        require(provider.credential != null && ProviderValidator.validate(provider, allowReservedIds = true).isEmpty()) {
            "Cannot seal a credential for an invalid provider"
        }
        val aad = associatedData(provider)
        return try { cipher.encrypt(secret, aad) } finally { aad.fill(0) }
    }

    override fun resolve(provider: SearchProviderConfig.RestVisionProvider): SecretBytes {
        val binding = requireNotNull(provider.credential)
        val aad = associatedData(provider)
        return try {
            cipher.decrypt(requireNotNull(envelope(binding.ref)), aad)
        } finally {
            aad.fill(0)
        }
    }

    companion object {
        private const val AAD_DOMAIN = "snipsearch-rest-v2"

        /**
         * Use this exact AAD when encrypting: returns a versioned 32-byte SHA-256 digest over
         * length-prefixed UTF-8 fields (domain, credential ref, exact endpoint URL,
         * lowercased header name, and scheme).
         */
        fun associatedData(provider: SearchProviderConfig.RestVisionProvider): ByteArray {
            val binding = requireNotNull(provider.credential)
            val digest = MessageDigest.getInstance("SHA-256")
            val lenBuf = ByteArray(4)
            val fields = arrayOf(
                AAD_DOMAIN,
                binding.ref,
                provider.endpointUrl,
                binding.headerName.lowercase(Locale.ROOT),
                binding.scheme.name,
            )
            try {
                for (field in fields) {
                    val bytes = field.toByteArray(Charsets.UTF_8)
                    try {
                        val len = bytes.size
                        lenBuf[0] = (len ushr 24).toByte()
                        lenBuf[1] = (len ushr 16).toByte()
                        lenBuf[2] = (len ushr 8).toByte()
                        lenBuf[3] = len.toByte()
                        digest.update(lenBuf)
                        digest.update(bytes)
                    } finally {
                        bytes.fill(0)
                    }
                }
                return digest.digest()
            } finally {
                lenBuf.fill(0)
            }
        }
    }
}

/** Holds no Call, provider, prompt, or client reference when retained by a platform TLS pool. */
private class VisionCallSockets : TlsSocketTracker {
    val lock = Any()
    @Volatile var cancelled = false
    // Preserve insertion order: the raw socket must close before its TLS wrapper,
    // preventing a TLS close-alert write from blocking on a stalled peer.
    val sockets = LinkedHashSet<Socket>()

    override fun checkNotCancelled() {
        if (cancelled) throw IOException("Cancelled")
    }

    override fun track(socket: Socket) {
        val shouldClose = synchronized(lock) {
            if (cancelled) true else { sockets.add(socket); false }
        }
        if (shouldClose) {
            runCatching { socket.close() }
            throw IOException("Cancelled")
        }
    }

    override fun untrack(socket: Socket) {
        synchronized(lock) { sockets.remove(socket) }
    }
}

internal fun interface VisionDeadlineScheduler {
    fun schedule(delayMillis: Long, expire: () -> Unit): AutoCloseable
}

internal class SystemVisionDeadlineScheduler(
    private val executor: java.util.concurrent.ScheduledThreadPoolExecutor =
        java.util.concurrent.ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "snipsearch-vision-deadlines").apply { isDaemon = true }
        },
) : VisionDeadlineScheduler {
    init { executor.apply {
        removeOnCancelPolicy = true
        setKeepAliveTime(150, java.util.concurrent.TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    } }
    override fun schedule(delayMillis: Long, expire: () -> Unit): AutoCloseable {
        val future = executor.schedule(Runnable { expire() }, delayMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
        return AutoCloseable { future.cancel(false) }
    }
}

private val SystemVisionDeadlines = SystemVisionDeadlineScheduler()

/** Bounded cleanup workers: platform disconnect must never block session teardown or the timer. */
private object VisionDisconnects {
    private val executor = java.util.concurrent.ThreadPoolExecutor(
        0, 2, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue<Runnable>(),
        java.util.concurrent.ThreadFactory { task ->
            Thread(task, "snipsearch-vision-disconnect").apply { isDaemon = true }
        },
    )
    fun submit(connection: HttpsURLConnection) {
        try {
            executor.execute { runCatching { connection.disconnect() } }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // All tracked sockets are already closed. execute() still owns the connection
            // and disconnects it in its finally block; never queue unbounded cleanup work.
        }
    }
}

/**
 * Explicit-submit, blocking worker API. No automatic uploads, navigation, logging, or disk I/O.
 * newCall takes ownership of an already freshly re-encoded image (UploadImageEncoder).
 * Starting another call cancels the previous generation. Close on hide/destroy or crop changes.
 * execute must run on a background worker; its result must still be checked with isCurrent
 * on the consumer's dispatch thread before rendering. Cancellation/deadline revokes the call and
 * closes tracked sockets. A total budget prevents slow responses or stalled uploads from retaining
 * authority. Platform DNS/address connection attempts may finish later; their result is discarded.
 * A deadline is an authority boundary, not a guarantee that execute returns while DNS is blocked.
 * Callers own the UI timeout/cancellation indicator independently of this blocking worker result.
 * Owned byte arrays are scrubbed. JVM strings and platform TLS/header buffers cannot be zeroed.
 */
internal class RestVisionApiClient(
    private val connections: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
    private val secrets: VisionSecretResolver = VisionSecretResolver { throw IllegalStateException() },
    private val isMainThread: () -> Boolean = { Looper.myLooper() == Looper.getMainLooper() },
    private val deadlines: VisionDeadlineScheduler = SystemVisionDeadlines,
    private val disconnectAsync: (HttpsURLConnection) -> Unit = VisionDisconnects::submit,
) : AutoCloseable {
    private val lock = Any()
    private var active: Call? = null
    private var closed = false

    fun newCall(
        provider: SearchProviderConfig.RestVisionProvider,
        image: UploadEncodedImage,
        prompt: String? = null,
    ): Call {
        val next = Call(provider, image, prompt)
        var rejected = false
        val previous = synchronized(lock) {
            if (closed) { rejected = true; null } else active.also { active = next }
        }
        previous?.close()
        if (rejected) next.close()
        return next
    }

    override fun close() {
        val previous = synchronized(lock) {
            closed = true
            active.also { active = null }
        }
        previous?.close()
    }

    inner class Call internal constructor(
        private val provider: SearchProviderConfig.RestVisionProvider,
        private val image: UploadEncodedImage,
        private val prompt: String?,
    ) : AutoCloseable {
        private val socketTracker = VisionCallSockets()
        private val resourceLock get() = socketTracker.lock
        private var cancelled: Boolean
            get() = socketTracker.cancelled
            set(value) { socketTracker.cancelled = value }
        private val sockets get() = socketTracker.sockets
        private var executed = false
        private var finished = false
        private var stopError: RestVisionError? = null
        private var connection: HttpsURLConnection? = null
        private var disconnectScheduled = false

        val isCurrent: Boolean get() = synchronized(lock) { active === this && !cancelled }

        override fun close() = stop(RestVisionError.CANCELLED)

        private fun stop(reason: RestVisionError) {
            val (conn, trackedSockets) = synchronized(resourceLock) {
                if (reason == RestVisionError.TIMEOUT && (finished || cancelled)) return
                if (reason == RestVisionError.CANCELLED && stopError == reason) return
                stopError = reason
                cancelled = true
                val disconnect = if (disconnectScheduled) null else connection?.also { disconnectScheduled = true }
                val pair = disconnect to sockets.toList()
                // Keep ownership until execute finishes, including during DNS/TCP setup.
                sockets.clear()
                pair
            }
            // Close tracked sockets and disconnect outside locks to avoid lock-held blocking.
            for (socket in trackedSockets) {
                runCatching { socket.close() }
            }
            // Only the connection is captured by a bounded cleanup worker, never this Call.
            if (conn != null) disconnectAsync(conn)
            image.close()
        }

        private fun checkCancelled() { if (cancelled) throw Cancelled() }

        private fun attach(value: HttpsURLConnection) {
            val rejected = synchronized(resourceLock) {
                if (cancelled) true else { connection = value; false }
            }
            if (rejected) {
                runCatching { value.disconnect() }
                throw Cancelled()
            }
        }

        fun execute(): RestVisionResult {
            synchronized(resourceLock) {
                if (executed) return RestVisionResult.Failure(RestVisionError.INVALID_INPUT)
                executed = true
            }
            var deadline: AutoCloseable? = null
            var pixels: ByteArray? = null
            var request: ByteArray? = null
            var response: ByteArray? = null
            var conn: HttpsURLConnection? = null
            try {
                checkCancelled()
                if (isMainThread()) return failure(RestVisionError.MAIN_THREAD)
                deadline = deadlines.schedule(
                    if (provider.requestFormat == VisionRequestFormat.OPENAI_CHAT_COMPLETIONS) 120_000L else 30_000L,
                ) { stop(RestVisionError.TIMEOUT) }
                checkCancelled()
                if (ProviderValidator.validate(provider, allowReservedIds = true).isNotEmpty() ||
                    image.width !in 1..8192 || image.height !in 1..8192 || image.size !in 1..MAX_IMAGE_BYTES
                ) return failure(RestVisionError.INVALID_INPUT)
                val normalizedPrompt = if (prompt == null) {
                    null
                } else {
                    if (prompt.length > MAX_PROMPT_CHARS || !ProviderEndpointPolicy.isWellFormedUtf16(prompt)) {
                        return failure(RestVisionError.INVALID_INPUT)
                    }
                    val lfPrompt = prompt.replace("\r\n", "\n").replace("\r", "\n")
                    if (lfPrompt.isBlank()) {
                        null
                    } else {
                        if (lfPrompt.any { Character.isISOControl(it) && it != '\n' && it != '\t' } ||
                            provider.requestFormat != VisionRequestFormat.OPENAI_CHAT_COMPLETIONS
                        ) {
                            return failure(RestVisionError.INVALID_INPUT)
                        }
                        lfPrompt
                    }
                }
                pixels = image.detachBytes() ?: return failure(RestVisionError.INVALID_INPUT)
                val boundary = "snipsearch-${UUID.randomUUID()}"
                request = requestBody(provider, pixels, image.format, normalizedPrompt, boundary)
                pixels.fill(0)
                checkCancelled()
                conn = connections(URL(provider.endpointUrl))
                attach(conn)
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 10_000
                // Non-streaming vision models may remain silent during inference; still bounded/cancellable.
                conn.readTimeout = if (provider.requestFormat == VisionRequestFormat.OPENAI_CHAT_COMPLETIONS) 90_000 else 15_000
                conn.useCaches = false
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.sslSocketFactory = VisionTlsSocketFactory(conn.sslSocketFactory, socketTracker)
                // Suppress the platform default agent, which contains Android model/build metadata.
                conn.setRequestProperty("User-Agent", "SnipSearch")
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("Connection", "close")
                conn.setRequestProperty("Content-Type", if (provider.requestFormat == VisionRequestFormat.OPENAI_CHAT_COMPLETIONS)
                    "application/json; charset=utf-8" else "multipart/form-data; boundary=$boundary")
                conn.setFixedLengthStreamingMode(request.size)
                val binding = provider.credential
                if (binding != null) {
                    try {
                        checkCancelled()
                        secrets.resolve(provider).use { secret ->
                            secret.read { bytes ->
                                if (bytes.size !in 1..4096 || bytes.any { it.toInt() !in 0x20..0x7e } || bytes.all { it == 0x20.toByte() } ||
                                    bytes.first() == 0x20.toByte() || bytes.last() == 0x20.toByte() ||
                                    (binding.scheme == CredentialScheme.BEARER && bytes.any { it == 0x20.toByte() })
                                ) {
                                    throw IllegalArgumentException()
                                }
                                checkCancelled()
                                // HttpsURLConnection requires an immutable String; never retained by this client.
                                conn.setRequestProperty(binding.headerName,
                                    (if (binding.scheme == CredentialScheme.BEARER) "Bearer " else "") +
                                        String(bytes, Charsets.US_ASCII))
                            }
                        }
                    } catch (_: Exception) {
                        return failure(RestVisionError.CREDENTIAL_UNAVAILABLE)
                    }
                }
                checkCancelled()
                conn.outputStream.use { out ->
                    var offset = 0
                    while (offset < request.size) {
                        checkCancelled()
                        val count = minOf(8192, request.size - offset)
                        out.write(request, offset, count)
                        offset += count
                    }
                }
                request.fill(0)
                checkCancelled()
                val status = conn.responseCode
                if (status in 300..399) return failure(RestVisionError.HTTP_REDIRECT)
                if (status !in 200..299) return failure(when (status) {
                    401, 403 -> RestVisionError.AUTH
                    429 -> RestVisionError.RATE_LIMITED
                    in 500..599 -> RestVisionError.SERVER
                    else -> RestVisionError.HTTP_STATUS
                })
                if (conn.contentLengthLong > MAX_RESPONSE_BYTES) return failure(RestVisionError.RESPONSE_TOO_LARGE)
                response = conn.inputStream.use { readResponse(it) }
                checkCancelled()
                val decoded = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(response)).toString()
                val result = parseResult(provider, StrictJson.parseResponse(decoded))
                // Commit atomically: a watchdog that fires first wins; once committed, a late
                // TIMEOUT is ignored and only an explicit cancel can still revoke isCurrent.
                val committed = synchronized(resourceLock) { if (cancelled) false else { finished = true; true } }
                if (!committed) throw Cancelled()
                return result
            } catch (_: Cancelled) {
                return failure(RestVisionError.CANCELLED)
            } catch (_: TooLarge) {
                return failure(RestVisionError.RESPONSE_TOO_LARGE)
            } catch (_: StrictJsonException) {
                return failure(RestVisionError.INVALID_RESPONSE)
            } catch (_: java.nio.charset.CharacterCodingException) {
                return failure(RestVisionError.INVALID_RESPONSE)
            } catch (_: SecurityException) {
                return failure(RestVisionError.NETWORK_UNAVAILABLE)
            } catch (error: javax.net.ssl.SSLException) {
                return failure(when {
                    hasUnavailableNetworkCause(error) -> RestVisionError.NETWORK_UNAVAILABLE
                    error is javax.net.ssl.SSLHandshakeException ||
                        error is javax.net.ssl.SSLPeerUnverifiedException ||
                        error is javax.net.ssl.SSLProtocolException -> RestVisionError.TLS
                    else -> RestVisionError.TRANSPORT
                })
            } catch (_: java.net.SocketTimeoutException) {
                return failure(RestVisionError.TIMEOUT)
            } catch (error: SocketException) {
                return failure(if (hasUnavailableNetworkCause(error)) RestVisionError.NETWORK_UNAVAILABLE else RestVisionError.TRANSPORT)
            } catch (_: UnknownHostException) {
                return failure(RestVisionError.NETWORK_UNAVAILABLE)
            } catch (error: Exception) {
                // Platform stacks may wrap a typed denial in a plain IOException.
                return failure(if (hasUnavailableNetworkCause(error)) RestVisionError.NETWORK_UNAVAILABLE else RestVisionError.TRANSPORT)
            } finally {
                pixels?.fill(0)
                request?.fill(0)
                response?.fill(0)
                image.close()
                val remaining = synchronized(resourceLock) {
                    finished = true
                    connection = null
                    sockets.toList().also { sockets.clear() }
                }
                runCatching { deadline?.close() }
                remaining.forEach { socket -> runCatching { socket.close() } }
                runCatching { conn?.disconnect() }
            }
        }

        /** Typed causes only: reset/refusal text must never be mistaken for revoked permission. */
        private fun hasUnavailableNetworkCause(error: Throwable): Boolean {
            var current: Throwable? = error
            repeat(8) {
                val cause = current ?: return false
                if (cause is SecurityException) return true
                if (cause is ErrnoException && when (cause.errno) {
                    OsConstants.EACCES, OsConstants.EPERM, OsConstants.ENETDOWN, OsConstants.ENETUNREACH -> true
                    else -> false
                }) return true
                current = cause.cause
            }
            return false
        }

        /** Commits a terminal failure like a success: a later watchdog TIMEOUT cannot revoke it. */
        private fun failure(error: RestVisionError) = RestVisionResult.Failure(
            synchronized(resourceLock) { finished = true; stopError ?: error },
        )

        private fun readResponse(input: InputStream): ByteArray {
            val chunk = ByteArray(8192)
            try {
                return ScrubbableRamOutputStream(maxBytes = MAX_RESPONSE_BYTES).use { out ->
                    while (true) {
                        checkCancelled()
                        val count = input.read(chunk)
                        checkCancelled()
                        if (count < 0) break
                        if (out.byteCount() + count > MAX_RESPONSE_BYTES) throw TooLarge()
                        out.write(chunk, 0, count)
                    }
                    out.takeBytesAndScrub()
                }
            } finally { chunk.fill(0) }
        }
    }

    private class Cancelled : Exception()
    private class TooLarge : Exception()

    companion object {
        const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
        const val MAX_RESPONSE_BYTES = StrictJson.MAX_INPUT_CHARS
        const val MAX_PROMPT_CHARS = 4000
        private const val MAX_REQUEST_BYTES = 12 * 1024 * 1024
        private val PATH_TOKEN_REGEX = Regex("[A-Za-z_][A-Za-z0-9_]*|\\[[0-9]+\\]")

        private fun requestBody(
            config: SearchProviderConfig.RestVisionProvider,
            image: ByteArray,
            format: UploadImageFormat,
            prompt: String?,
            boundary: String,
        ): ByteArray = ScrubbableRamOutputStream(maxBytes = MAX_REQUEST_BYTES).use { out ->
            fun text(value: String) {
                val bytes = value.toByteArray(Charsets.UTF_8)
                try { out.write(bytes) } finally { bytes.fill(0) }
            }
            fun quoted(value: String) = text(StrictJson.write(JsonValue.JString(value)))
            if (config.requestFormat == VisionRequestFormat.OPENAI_CHAT_COMPLETIONS) {
                text("{\"model\":")
                quoted(requireNotNull(config.modelName))
                text(",\"messages\":[")
                config.systemPrompt?.let {
                    text("{\"role\":\"system\",\"content\":")
                    quoted(it)
                    text("},")
                }
                text("{\"role\":\"user\",\"content\":[")
                prompt?.let {
                    text("{\"type\":\"text\",\"text\":")
                    quoted(it)
                    text("},")
                }
                text("{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:${format.mimeType};base64,")
                // Encoding chunks to bytes avoids creating an immutable image data URI String.
                var offset = 0
                while (offset < image.size) {
                    val count = minOf(3 * 2048, image.size - offset)
                    val slice = image.copyOfRange(offset, offset + count)
                    val encoded = try { Base64.getEncoder().encode(slice) } finally { slice.fill(0) }
                    try { out.write(encoded) } finally { encoded.fill(0) }
                    offset += count
                }
                text("\"}}]}]}")
            } else {
                text("--$boundary\r\nContent-Disposition: form-data; name=\"${config.fileFormFieldName}\"; filename=\"${format.uploadFilename}\"\r\nContent-Type: ${format.mimeType}\r\n\r\n")
                out.write(image)
                text("\r\n--$boundary--\r\n")
            }
            out.takeBytesAndScrub()
        }

        private fun parseResult(config: SearchProviderConfig.RestVisionProvider, root: JsonValue): RestVisionResult {
            val path = if (config.requestFormat == VisionRequestFormat.OPENAI_CHAT_COMPLETIONS)
                "choices[0].message.content" else requireNotNull(config.jsonRedirectPath)
            var value: JsonValue? = root
            for (token in PATH_TOKEN_REGEX.findAll(path)) {
                val part = token.value
                value = if (part.startsWith('[')) {
                    (value as? JsonValue.JArray)?.items?.getOrNull(part.drop(1).dropLast(1).toInt())
                } else (value as? JsonValue.JObject)?.members?.get(part)
            }
            val result = (value as? JsonValue.JString)?.value
            if (result.isNullOrBlank() || !ProviderEndpointPolicy.isWellFormedUtf16(result)) {
                return RestVisionResult.Failure(RestVisionError.INVALID_RESPONSE)
            }
            return if (config.requestFormat == VisionRequestFormat.OPENAI_CHAT_COMPLETIONS) {
                RestVisionResult.Text(result)
            } else if (ProviderEndpointPolicy.check(result, "redirect", allowQuery = true) == null) {
                RestVisionResult.Redirect(result)
            } else RestVisionResult.Failure(RestVisionError.INVALID_RESPONSE)
        }
    }
}
