package com.snipsearch.ui.overlay

import android.webkit.WebView

/** Robolectric inspection only: production UI cannot obtain a raw session WebView. */
internal val TextSearchSession.webView: WebView?
    get() {
        var result: WebView? = null
        inspectWebView { result = it }
        return result
    }

/** Existing page/gesture tests use a completed cookie barrier; races have separate delayed tests. */
internal fun immediateCookies(strict: () -> Boolean = { false }) = com.snipsearch.search.CookieSessionManager(
    object : com.snipsearch.search.CookieSessionManager.Backend {
        override fun remove(done: () -> Unit) = done()
        override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
        override fun clearStorage() = Unit
    }, strict, { 60_000L }, { 1_000L }, {}, { 1_500L },
)
