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
    private val visualWrapperHosts = searchHosts + "lens.google.com"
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
        val rawPath: String,
    ) {
        val isDefaultHttps: Boolean get() = scheme == "https" && (port == -1 || port == 443)
    }

    private enum class GoogleRoute { OPAQUE, RESULT, AD, BROWSER, UNSUPPORTED }

    data class VisualWrapper(val browserTarget: Uri?)

    fun isEmbeddedPage(uri: Uri): Boolean = classify(uri) is Destination.Embedded

    fun externalLinkTarget(uri: Uri): Uri? = (classify(uri) as? Destination.External)?.uri

    fun isSafeBrowserLink(uri: Uri): Boolean = parseOrigin(uri) != null

    /** A recognized wrapper is consumed even when it has no safe browser target. */
    fun visualGoogleWrapper(uri: Uri): VisualWrapper? {
        val origin = parseOrigin(uri) ?: return null
        if (!origin.isDefaultHttps || origin.host !in visualWrapperHosts) return null
        val route = googleRoute(normalizePath(origin.rawPath) ?: return null) ?: return null
        val target = when (val destination = classifyWrapper(uri, route, 0, visualWrapperHosts)) {
            Destination.Redirector -> uri
            is Destination.External -> destination.uri
            else -> null
        }
        return VisualWrapper(target)
    }

    /**
     * True for Google result redirects whose destination is opaque (`/goto?url=<token>`, or `/url`
     * carrying a token instead of a URL). The destination is only known once Google redirects.
     */
    fun isGoogleRedirector(uri: Uri): Boolean = classify(uri) is Destination.Redirector

    fun googleUrl(query: String): String? = query.trim().takeIf(String::isNotEmpty)?.let {
        "https://www.google.com/search?q=${Uri.encode(it)}"
    }

    private fun classify(uri: Uri, depth: Int = 0, wrapperHosts: Set<String> = searchHosts): Destination {
        if (depth > MAX_REDIRECT_UNWRAP_DEPTH) return Destination.Blocked
        val origin = parseOrigin(uri) ?: return Destination.Blocked
        if (!origin.isDefaultHttps || (origin.host !in embeddedHosts && origin.host !in wrapperHosts)) {
            return Destination.External(uri)
        }
        val normalizedPath = normalizePath(origin.rawPath) ?: return Destination.Blocked
        val route = if (origin.host in wrapperHosts) googleRoute(normalizedPath) else null
        return when {
            route != null -> classifyWrapper(uri, route, depth, wrapperHosts)
            origin.host in embeddedHosts -> Destination.Embedded
            else -> Destination.External(uri)
        }
    }

    private fun googleRoute(path: String): GoogleRoute? = when {
        path == "/goto" -> GoogleRoute.OPAQUE
        path == "/url" -> GoogleRoute.RESULT
        path == "/aclk" -> GoogleRoute.AD
        path == "/amp" || path.startsWith("/amp/") ||
            path == "/maps" || path.startsWith("/maps/") -> GoogleRoute.BROWSER
        path.startsWith("/url/") || path.startsWith("/aclk/") -> GoogleRoute.UNSUPPORTED
        else -> null
    }

    private fun classifyWrapper(uri: Uri, route: GoogleRoute, depth: Int, wrapperHosts: Set<String>): Destination {
        return when (route) {
            GoogleRoute.OPAQUE -> Destination.Redirector
            GoogleRoute.RESULT -> {
                val rawTarget = queryParam(uri, "url") ?: queryParam(uri, "q") ?: return Destination.Blocked
                // Google may carry an opaque base64url token instead of a URL; it resolves server-side.
                if (OPAQUE_TOKEN.matches(rawTarget)) Destination.Redirector
                else classify(Uri.parse(rawTarget), depth + 1, wrapperHosts)
            }
            GoogleRoute.AD -> {
                val rawAdUrl = queryParam(uri, "adurl") ?: return Destination.External(uri)
                classify(Uri.parse(rawAdUrl), depth + 1, wrapperHosts)
            }
            GoogleRoute.BROWSER -> Destination.External(uri)
            GoogleRoute.UNSUPPORTED -> Destination.Blocked
        }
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
        if (parsed.rawUserInfo != null || uri.userInfo != null) return null
        val host = parsed.host?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty) ?: return null
        val rawPath = afterScheme.substring(authorityEnd).substringBefore('#').substringBefore('?')
        return ParsedOrigin(scheme, host, parsed.port, rawPath)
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
