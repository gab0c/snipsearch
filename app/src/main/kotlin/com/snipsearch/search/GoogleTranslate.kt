package com.snipsearch.search

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Main-thread owner of one explicit Google submission, including any interactive verification. */
internal class GoogleTranslate(
    private val context: Context,
    private val scope: CoroutineScope,
    private val cookies: CookieSessionManager = CookieSessionManager.get(context),
    private val online: () -> Boolean = { UploadNetworkCheck.hasInternetCapability(context) },
    private val send: suspend (TranslationRequest, String?) -> TranslationResponse? = { request, cookie ->
        postTranslation(
            GOOGLE_TRANSLATE_ENDPOINT, "application/x-www-form-urlencoded",
            googleTranslationBody(request), cookie,
        )
    },
) : ScreenTranslator {
    var challenge: WebView? = null
        private set
    private var job: Job? = null
    private var closed = false
    private var clearing = false
    private var onResult: ((TranslationResult) -> Unit)? = null
    private val session = cookies.register(
        block = {
            job?.cancel()
            challenge?.settings?.blockNetworkLoads = true
        },
        clearCache = { challenge?.clearCache(true) },
        unblock = { challenge?.settings?.blockNetworkLoads = false },
        onRevoke = ::fail,
    )

    /** Retry uses the same cookie session. Neither verification nor navigation ever resubmits text. */
    override fun submit(request: TranslationRequest, callback: (TranslationResult) -> Unit) {
        if (closed) return
        job?.cancel()
        session.revokeRequest()
        releaseChallenge()
        onResult = callback
        if (!request.isValid() || !online()) return fail()
        try {
            session.authorize(GOOGLE_TRANSLATE_ORIGIN, onDenied = ::fail) {
                job = scope.launch {
                    try {
                        val jar = CookieManager.getInstance()
                        val response = send(request, jar.getCookie(GOOGLE_TRANSLATE_ENDPOINT))
                        if (closed || !session.allowed) return@launch
                        if (response == null) return@launch fail()
                        for (cookie in response.cookies) jar.setCookie(GOOGLE_TRANSLATE_ENDPOINT, cookie)
                        val result = when {
                            response.status in 300..399 || response.status == 403 || response.status == 429 ||
                                response.body.trimStart().startsWith('<') -> presentChallenge(response)
                            response.status == 200 -> withContext(Dispatchers.Default) {
                                parseGoogleTranslation(response.body, request)
                            }
                            else -> TranslationResult.Failed
                        }
                        if (!closed && session.allowed) {
                            // Only a pending verification can still fail later, through session revocation.
                            if (result != TranslationResult.Challenge) onResult = null
                            callback(result)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        fail()
                    }
                }
            }
        } catch (_: RuntimeException) {
            fail()
        }
    }

    private fun presentChallenge(response: TranslationResponse): TranslationResult {
        val url = response.location?.let { URI(GOOGLE_TRANSLATE_ENDPOINT).resolve(it).toString() }
        if (!online() || (url != null && !allowed(Uri.parse(url)))) return TranslationResult.Failed
        val web = WebView(context)
        challenge = web
        UploadWebViewHardening.harden(web)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !session.allowed || (request.isForMainFrame && !allowed(request.url))

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val uri = request.url
                val permit = if (request.isForMainFrame) {
                    allowed(uri) || (uri.scheme == "data" && uri.schemeSpecificPart.startsWith("text/html"))
                } else UploadOriginPolicy.isAllowedHttpsSubresource(uri)
                return if (session.allowed && permit) null else WebResourceResponse("text/plain", "UTF-8", null)
            }
        }
        web.settings.blockNetworkLoads = false
        when {
            url != null -> web.loadUrl(url)
            response.body.trimStart().startsWith('<') ->
                web.loadDataWithBaseURL("$GOOGLE_TRANSLATE_ORIGIN/", response.body, "text/html", "UTF-8", null)
            else -> web.loadUrl("$GOOGLE_TRANSLATE_ORIGIN/")
        }
        return TranslationResult.Challenge
    }

    private fun fail() {
        releaseChallenge()
        val callback = onResult ?: return
        onResult = null
        if (!closed) callback(TranslationResult.Failed)
    }

    fun clearSession(callback: ((TranslationResult) -> Unit)? = onResult) {
        if (closed || clearing) return
        clearing = true
        // Revocation destroys the challenge synchronously. It must not report a translation failure.
        onResult = null
        callback?.invoke(TranslationResult.Clearing)
        cookies.clearSession { ok ->
            clearing = false
            if (!closed) callback?.invoke(if (ok) TranslationResult.Cleared else TranslationResult.ClearFailed)
        }
    }
    fun noteInteraction() = session.noteInteraction()

    private fun releaseChallenge() {
        val old = challenge ?: return
        challenge = null
        UploadWebViewHardening.release(old)
    }

    override fun close() {
        if (closed) return
        closed = true
        onResult = null
        job?.cancel()
        session.close()
        releaseChallenge()
    }

    private companion object {
        val origins = setOf(
            GOOGLE_TRANSLATE_ORIGIN, "https://www.google.com", "https://sorry.google.com",
            "https://consent.google.com",
        )
        fun allowed(uri: Uri) = UploadOriginPolicy.isAllowedMainFrameNavigation(uri, origins)
    }
}
