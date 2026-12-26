package com.snipsearch.search

import com.snipsearch.R
import com.snipsearch.security.SecretBytes
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class DeepLKeyCheck {
    Accepted,
    QuotaUsed,
    Rejected,
    Busy,
    Unreachable,
    Failed,
}

/** Verifies [key] by translating one fixed word to German, since restricted keys reject /v2/usage. */
internal suspend fun checkDeepLKey(
    key: String,
    send: suspend (key: String, body: ByteArray) -> TranslationResponse? = { secret, body -> postDeepL(secret, body) },
): DeepLKeyCheck {
    if (!isValidDeepLKey(key)) return DeepLKeyCheck.Rejected
    val response = send(key, deepLTranslationBody(listOf("Hello"), "auto", "de"))
    return when (response?.status) {
        null -> DeepLKeyCheck.Unreachable
        200 -> if (parseDeepLBatch(response.body, listOf("Hello"), "auto", "de") != null) {
            DeepLKeyCheck.Accepted
        } else {
            DeepLKeyCheck.Failed
        }
        403 -> DeepLKeyCheck.Rejected
        456 -> DeepLKeyCheck.QuotaUsed
        429, 529 -> DeepLKeyCheck.Busy
        else -> DeepLKeyCheck.Failed
    }
}

/** Main-thread owner of explicit DeepL submissions, batching at most 50 blocks per request. */
internal class DeepLTranslate(
    private val scope: CoroutineScope,
    private val online: () -> Boolean,
    private val key: () -> SecretBytes,
    private val send: suspend (key: String, body: ByteArray) -> TranslationResponse? = { secret, body -> postDeepL(secret, body) },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ScreenTranslator {
    private var job: Job? = null
    private var closed = false

    override fun submit(request: TranslationRequest, callback: (TranslationResult) -> Unit) {
        if (closed) return
        job?.cancel()
        if (!request.isValid() || !online()) {
            callback(TranslationResult.Failed)
            return
        }
        job = scope.launch {
            val result = try {
                translate(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                TranslationResult.Failed
            }
            ensureActive()
            callback(result)
        }
    }

    private suspend fun translate(request: TranslationRequest): TranslationResult {
        val apiKey = try {
            withContext(io) {
                key().use { secret ->
                    secret.read { String(it, Charsets.US_ASCII) }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return TranslationResult.Refused(R.string.deepl_key_unreadable)
        }

        val combinedTexts = ArrayList<String>(request.texts.size)
        val combinedSources = mutableMapOf<String, Int>()
        var unidentified = false

        for (batch in request.texts.chunked(DEEPL_MAX_BATCH_TEXTS)) {
            val response = send(apiKey, deepLTranslationBody(batch, request.source, request.target))
            coroutineContext.ensureActive()
            val parsed = when (response?.status) {
                null -> return TranslationResult.Refused(R.string.deepl_unreachable)
                200 -> withContext(Dispatchers.Default) {
                    parseDeepLBatch(response.body, batch, request.source, request.target)
                } ?: return TranslationResult.Failed
                403 -> return TranslationResult.Refused(R.string.deepl_rejected)
                456 -> return TranslationResult.Refused(R.string.deepl_quota)
                429, 529 -> return TranslationResult.Refused(R.string.deepl_busy)
                else -> return TranslationResult.Failed
            }
            combinedTexts.addAll(parsed.texts)
            for ((lang, count) in parsed.languages) combinedSources.merge(lang, count, Int::plus)
            unidentified = unidentified || parsed.unidentified
        }

        return TranslationResult.Success(combinedTexts, combinedSources, unidentified = unidentified)
    }

    override fun close() {
        closed = true
        job?.cancel()
    }
}
