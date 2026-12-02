package com.snipsearch.ui.overlay

import android.net.Uri
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** Keeps extracted text local until the user invokes the Search action. */
internal object TextSearchPolicy {
    private const val MAX_REDIRECT_UNWRAP_DEPTH = 3
    private val OPAQUE_TOKEN = Regex("[A-Za-z0-9_-]{16,}")
    private val searchHosts = setOf("www.google.com", "google.com")
    private val embeddedHosts = searchHosts + setOf(
        "consent.google.com",
        "accounts.google.com",
        "sorry.google.com",
    )

    private sealed interface Destination {
        data object Embedded : Destination
        data class External(val uri: Uri) : Destination
        data object Blocked : Destination
        /** A Google page that only redirects a clicked result to a destination it does not reveal. */
        data object Redirector : Destination
    }

    private data class ParsedOrigin(
        val scheme: String,
        val host: String,
        val port: Int,
        val rawUserInfo: String?,
        val rawPath: String,
    )

    fun isEmbeddedPage(uri: Uri): Boolean = classify(uri) is Destination.Embedded

    fun externalLinkTarget(uri: Uri): Uri? = (classify(uri) as? Destination.External)?.uri

    /**
     * True for Google result redirects whose destination is opaque (`/goto?url=<token>`, or `/url`
     * carrying a token instead of a URL). The destination is only known once Google redirects.
     */
    fun isGoogleRedirector(uri: Uri): Boolean = classify(uri) is Destination.Redirector

    fun googleUrl(query: String): String? = query.trim().takeIf(String::isNotEmpty)?.let {
        "https://www.google.com/search?q=${Uri.encode(it)}"
    }

    private fun classify(uri: Uri, depth: Int = 0): Destination {
        if (depth > MAX_REDIRECT_UNWRAP_DEPTH) return Destination.Blocked
        val origin = parseOrigin(uri) ?: return Destination.Blocked
        val approvedOrigin = origin.scheme == "https" &&
            origin.rawUserInfo == null &&
            (origin.port == -1 || origin.port == 443) &&
            origin.host in embeddedHosts
        if (!approvedOrigin) {
            return if (origin.rawUserInfo == null) Destination.External(uri) else Destination.Blocked
        }
        val normalizedPath = normalizePath(origin.rawPath) ?: return Destination.Blocked
        if (origin.host in searchHosts) {
            when {
                normalizedPath == "/goto" -> return Destination.Redirector
                normalizedPath == "/url" -> {
                    val rawTarget = queryParam(uri, "url") ?: queryParam(uri, "q") ?: return Destination.Blocked
                    // Google may carry an opaque base64url token instead of a URL; it resolves server-side.
                    if (OPAQUE_TOKEN.matches(rawTarget)) return Destination.Redirector
                    return classify(Uri.parse(rawTarget), depth + 1)
                }
                normalizedPath == "/aclk" -> {
                    val rawAdUrl = queryParam(uri, "adurl") ?: return Destination.External(uri)
                    return classify(Uri.parse(rawAdUrl), depth + 1)
                }
                normalizedPath == "/amp" ||
                    normalizedPath.startsWith("/amp/") ||
                    normalizedPath == "/maps" ||
                    normalizedPath.startsWith("/maps/") -> return Destination.External(uri)
            }
        }
        return Destination.Embedded
    }

    private fun parseOrigin(uri: Uri): ParsedOrigin? {
        val raw = uri.toString()
        if (raw.isEmpty() || raw.any { it < ' ' || it == '\u007f' }) return null
        val schemeEnd = raw.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = raw.substring(0, schemeEnd)
        if (scheme != "https" && scheme != "http") return null
        val afterScheme = raw.substring(schemeEnd + 3)
        val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let {
            if (it == -1) afterScheme.length else it
        }
        val authority = afterScheme.substring(0, authorityEnd)
        if (authority.isEmpty() || authority.any { it <= ' ' || it == '\\' }) return null
        // Validate authority separately so unencoded query/fragment characters (e.g. | or []) do not reject valid search URLs.
        val parsed = try {
            URI("$scheme://$authority")
        } catch (_: URISyntaxException) {
            return null
        }
        val host = parsed.host?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty) ?: return null
        val rawPath = afterScheme.substring(authorityEnd).substringBefore('#').substringBefore('?')
        return ParsedOrigin(scheme, host, parsed.port, parsed.rawUserInfo, rawPath)
    }

    private fun normalizePath(rawPath: String): String? {
        if (rawPath.isEmpty()) return "/"
        if (rawPath.any { it <= ' ' || it == '\\' }) return null
        val parsed = try {
            URI("https://example.invalid$rawPath").normalize()
        } catch (_: URISyntaxException) {
            return null
        }
        return "/" + (parsed.path ?: "").trimStart('/').lowercase(Locale.ROOT)
    }

    private fun queryParam(uri: Uri, name: String): String? {
        val query = uri.encodedQuery ?: return null
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            if (Uri.decode(pair.substring(0, eq)) != name) continue
            // Use Uri.decode instead of Uri.getQueryParameter so literal '+' in target URLs is preserved.
            val value = Uri.decode(pair.substring(eq + 1)).trim()
            if (value.isNotEmpty()) return value
        }
        return null
    }
}
