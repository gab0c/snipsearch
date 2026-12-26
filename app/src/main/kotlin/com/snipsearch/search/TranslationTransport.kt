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

internal const val MAX_RESPONSE_BYTES = 512 * 1024

/** Takes ownership of [body]. Posts only to Google Translate and never follows redirects. */
internal suspend fun postTranslation(
    endpoint: String,
    contentType: String,
    body: ByteArray,
    cookie: String? = null,
    open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
): TranslationResponse? {
    if (endpoint != GOOGLE_TRANSLATE_ENDPOINT) {
        body.fill(0)
        return null
    }
    val headers = if (cookie != null) listOf("Cookie" to cookie) else emptyList()
    return postRequest(endpoint, contentType, body, headers, open) { status, context ->
        if (status !in 200..399 && status != 403 && status != 429) return@postRequest null
        val cookies = headerFields.entries.filter { "Set-Cookie".equals(it.key, ignoreCase = true) }.flatMap { it.value }
        if (status in 300..399) return@postRequest TranslationResponse(status, "", getHeaderField("Location"), cookies)
        readBody(status, cookies, throwOnInvalidSequence = status < 400, context = context)
    }
}

/** Takes ownership of [body]. Posts only to DeepL's API, on the host [key] belongs to, without cookies or redirects. */
internal suspend fun postDeepL(
    key: String,
    body: ByteArray,
    open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
): TranslationResponse? {
    if (!isValidDeepLKey(key)) {
        body.fill(0)
        return null
    }
    val endpoint = if (key.endsWith(":fx")) DEEPL_FREE_ENDPOINT else DEEPL_PRO_ENDPOINT
    return postRequest(
        endpoint,
        "application/json",
        body,
        listOf("Authorization" to "DeepL-Auth-Key $key"),
        open,
    ) { status, context ->
        when (status) {
            200 -> readBody(status, emptyList(), throwOnInvalidSequence = true, context = context)
            in 100..599 -> TranslationResponse(status, "")
            else -> null
        }
    }
}

private suspend fun postRequest(
    endpoint: String,
    contentType: String,
    body: ByteArray,
    headers: List<Pair<String, String>>,
    open: (URL) -> HttpsURLConnection,
    receive: HttpsURLConnection.(status: Int, context: CoroutineContext) -> TranslationResponse?,
): TranslationResponse? {
    val unsent = AtomicReference<ByteArray?>(body)
    try {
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
                            connection.send(contentType, headers, size, unsent, pending.context, receive)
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

private fun HttpsURLConnection.send(
    contentType: String,
    headers: List<Pair<String, String>>,
    size: Int,
    unsent: AtomicReference<ByteArray?>,
    context: CoroutineContext,
    receive: HttpsURLConnection.(status: Int, context: CoroutineContext) -> TranslationResponse?,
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
    for ((name, value) in headers) setRequestProperty(name, value)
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
    return receive(responseCode, context)
}

private fun HttpsURLConnection.readBody(
    status: Int,
    cookies: List<String>,
    throwOnInvalidSequence: Boolean,
    context: CoroutineContext,
): TranslationResponse? {
    val limit = MAX_RESPONSE_BYTES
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
        val text = buffer.decodeToString(0, minOf(count, limit), throwOnInvalidSequence = throwOnInvalidSequence)
        return TranslationResponse(status, text, cookies = cookies)
    } finally {
        buffer.fill(0)
    }
}
