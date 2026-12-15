package com.snipsearch.search

import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal data class TranslationResponse(
    val status: Int,
    val body: String,
    val location: String? = null,
    val cookies: List<String> = emptyList(),
) {
    override fun toString() = "TranslationResponse(status=$status)"
}

private val translationIo = Dispatchers.IO.asExecutor()

/** Takes ownership of [body]. Never follows redirects or shares Google cookies with another host. */
internal suspend fun postTranslation(
    endpoint: String,
    contentType: String,
    body: ByteArray,
    cookie: String? = null,
    open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
): TranslationResponse? {
    val unsent = AtomicReference<ByteArray?>(body)
    try {
        val google = endpoint == GOOGLE_TRANSLATE_ENDPOINT
        if (!google && (cookie != null || !validLibreEndpoint(endpoint))) return null
        val size = body.size
        if (size !in 1..128 * 1024) return null
        // Neither a blocked platform resolver nor disconnect() should hold up dismissal.
        return withTimeoutOrNull(45_000L) {
            suspendCancellableCoroutine<TranslationResponse?> { pending ->
                translationIo.execute {
                    if (!pending.isActive) return@execute
                    val result = try {
                        val connection = open(URL(endpoint))
                        try {
                            pending.invokeOnCancellation {
                                translationIo.execute { runCatching { connection.disconnect() } }
                            }
                            connection.post(google, contentType, cookie, size, unsent, pending.context)
                        } finally {
                            connection.disconnect()
                        }
                    } catch (_: Exception) {
                        // Includes revoked Network permission. Never surface exceptions containing screen text.
                        null
                    }
                    pending.resume(result)
                }
            }
        }
    } finally {
        // If DNS/handshake stalls, cancellation still revokes and scrubs the unsent body.
        unsent.getAndSet(null)?.fill(0)
    }
}

private fun HttpsURLConnection.post(
    google: Boolean,
    contentType: String,
    cookie: String?,
    size: Int,
    unsent: AtomicReference<ByteArray?>,
    context: CoroutineContext,
): TranslationResponse? {
    context.ensureActive()
    instanceFollowRedirects = false
    useCaches = false
    connectTimeout = 10_000
    readTimeout = 30_000
    sslSocketFactory = VisionTlsSocketFactory(sslSocketFactory)
    requestMethod = "POST"
    doOutput = true
    setRequestProperty("User-Agent", "SnipSearch")
    setRequestProperty("Connection", "close")
    setRequestProperty("Cache-Control", "no-store")
    setRequestProperty("Content-Type", contentType)
    if (cookie != null) setRequestProperty("Cookie", cookie)
    setFixedLengthStreamingMode(size)
    context.ensureActive()
    outputStream.use { stream ->
        val payload = unsent.getAndSet(null) ?: return null
        try {
            context.ensureActive()
            stream.write(payload)
        } finally {
            payload.fill(0)
        }
    }
    context.ensureActive()
    val status = responseCode
    if (status !in 200..399 && status != 403 && status != 429) return null
    val cookies = if (google) {
        headerFields.entries.filter { "Set-Cookie".equals(it.key, ignoreCase = true) }.flatMap { it.value }
    } else {
        emptyList()
    }
    if (status in 300..399) return TranslationResponse(status, "", getHeaderField("Location"), cookies)
    val limit = if (google) 512 * 1024 else StrictJson.MAX_INPUT_CHARS
    if (contentLengthLong > limit) return if (status >= 400) TranslationResponse(status, "", cookies = cookies) else null
    val buffer = ByteArray(limit + 1)
    try {
        val input = if (status >= 400) errorStream else inputStream
        var count = 0
        input?.use {
            while (count < buffer.size) {
                context.ensureActive()
                val read = it.read(buffer, count, buffer.size - count)
                if (read < 0) break
                count += read
            }
        }
        context.ensureActive()
        if (count > limit && status < 400) return null
        val text = buffer.decodeToString(0, minOf(count, limit), throwOnInvalidSequence = status < 400)
        return TranslationResponse(status, text, cookies = cookies)
    } finally {
        buffer.fill(0)
    }
}
