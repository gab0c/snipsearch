package com.snipsearch.search

import android.net.Uri
import android.webkit.WebResourceRequest

internal fun request(
    url: String,
    method: String,
    mainFrame: Boolean,
    gesture: Boolean = false,
    headers: Map<String, String> = emptyMap(),
    redirect: Boolean = false,
): WebResourceRequest = object : WebResourceRequest {
    override fun getUrl(): Uri = Uri.parse(url)
    override fun isForMainFrame(): Boolean = mainFrame
    override fun isRedirect(): Boolean = redirect
    override fun hasGesture(): Boolean = gesture
    override fun getMethod(): String = method
    override fun getRequestHeaders(): Map<String, String> = headers
}
