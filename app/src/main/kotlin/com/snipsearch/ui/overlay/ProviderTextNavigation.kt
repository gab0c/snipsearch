package com.snipsearch.ui.overlay

import android.net.Uri
import com.snipsearch.search.UploadOriginPolicy
import java.net.URI
import java.net.URISyntaxException

/** One immutable main-frame policy per built-in provider and owned WebView. */
internal enum class ProviderTextNavigation(
    private val providerId: String,
    private val origins: Set<String> = emptySet(),
    private val redirectPath: String? = null,
    private val destinationParameter: String? = null,
    /** Path prefix of an owned page that only resolves a clicked result by script, like Google's /goto. */
    private val opaqueRedirectPrefix: String? = null,
    /** Query parameter that carries a search string with !bang shortcuts on this provider. */
    private val bangQueryParameter: String? = null,
    /** Whether a leading backslash triggers a direct redirect on this provider (DuckDuckGo). */
    private val supportsBackslashShortcut: Boolean = false,
    /** Whether a bang attached to a word (`example!g`) still redirects on this provider (DuckDuckGo). */
    private val supportsAttachedBangs: Boolean = false,
) {
    GOOGLE("google"),
    DUCKDUCKGO(
        providerId = "duckduckgo",
        origins = setOf("https://duckduckgo.com", "https://www.duckduckgo.com", "https://links.duckduckgo.com"),
        redirectPath = "/l",
        destinationParameter = "uddg",
        bangQueryParameter = "q",
        supportsBackslashShortcut = true,
        supportsAttachedBangs = true,
    ),
    // Brave rewrites a tapped result to /go/v1/<token>, whose page decodes it and navigates by script.
    BRAVE(
        providerId = "brave",
        origins = setOf("https://search.brave.com"),
        redirectPath = "/redirect",
        destinationParameter = "url",
        opaqueRedirectPrefix = "/go/",
        bangQueryParameter = "q",
    ),
    STARTPAGE("startpage", setOf("https://www.startpage.com", "https://startpage.com"));

    fun isEmbedded(uri: Uri): Boolean = if (this == GOOGLE) {
        TextSearchPolicy.isEmbeddedPage(uri)
    } else {
        ownsOrigin(uri) && !isResultRedirect(uri) && !isOpaqueRedirect(uri)
    }

    /**
     * An owned page that hides a clicked result's destination and resolves it by script. It may load
     * only after a user click, and only the navigation it resolves to may then open, once.
     */
    fun isOpaqueRedirect(uri: Uri): Boolean = if (this == GOOGLE) {
        TextSearchPolicy.isGoogleRedirector(uri)
    } else {
        val prefix = opaqueRedirectPrefix
        prefix != null && ownsOrigin(uri) && split(uri.toString())?.let { (canonicalPath(it.rawPath) + "/").startsWith(prefix) } == true
    }

    /**
     * True when [query] invokes a provider-side bang (or DuckDuckGo backslash) shortcut that may
     * redirect the main frame off-origin without a user gesture.
     */
    fun isBangQuery(query: String): Boolean {
        if (bangQueryParameter == null) return false
        if (bangTokenPattern.containsMatchIn(query)) return true
        if (supportsAttachedBangs && attachedBangPattern.containsMatchIn(query)) return true
        if (supportsBackslashShortcut) {
            val trimmed = query.trim()
            if (trimmed.startsWith('\\') && trimmed.length > 1) return true
        }
        return false
    }

    /** True when [uri] is an embedded search page on this provider whose query contains a bang. */
    fun isBangSearchUrl(uri: Uri): Boolean {
        val parameter = bangQueryParameter ?: return false
        if (!isEmbedded(uri)) return false
        val query = formQueryParameter(uri.toString(), parameter) ?: return false
        return isBangQuery(query)
    }

    fun externalTarget(uri: Uri): Uri? {
        if (this == GOOGLE) return TextSearchPolicy.externalLinkTarget(uri)
        if (isEmbedded(uri) || isOpaqueRedirect(uri)) return null
        val raw = uri.toString()
        val target = if (ownsOrigin(uri) && isResultRedirect(uri)) {
            val parameter = destinationParameter ?: return null
            destination(raw, parameter) ?: return null
        } else raw
        val parsed = Uri.parse(target)
        // A destination that is itself this provider's wrapper is never unwrapped twice.
        if (ownsOrigin(parsed) && isResultRedirect(parsed)) return null
        return parsed.takeIf { isSafeWebLink(target, it) }
    }

    private fun ownsOrigin(uri: Uri): Boolean = UploadOriginPolicy.extractCanonicalOrigin(uri) in origins

    /** Equivalent spellings of the wrapper path count, but only on origins this provider owns. */
    private fun isResultRedirect(uri: Uri): Boolean {
        val path = redirectPath ?: return false
        val parts = split(uri.toString()) ?: return false
        return canonicalPath(parts.rawPath) == path
    }

    private fun isSafeWebLink(raw: String, uri: Uri): Boolean {
        val parts = split(raw) ?: return false
        if (parts.scheme != "https" && parts.scheme != "http") return false
        val host = hostOf(parts.authority) ?: return false
        // Two independent parsers must agree on the host the browser will open.
        val javaHost = try { URI(raw).host } catch (_: URISyntaxException) { null } ?: return false
        return javaHost.equals(host, ignoreCase = true) && uri.host.equals(host, ignoreCase = true) && uri.userInfo == null
    }

    private data class Parts(val scheme: String, val authority: String, val rawPath: String, val rawQuery: String?)

    companion object {
        private val hostPattern = Regex("^[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?$")
        /** A whitespace-delimited `!` token: a named bang (`!g`, `!c++`) or DuckDuckGo's bare `!` first-result shortcut. */
        private val bangTokenPattern = Regex("(?:^|\\s)!\\S*(?=\\s|$)")
        /** A `!` followed by a non-space anywhere, as DuckDuckGo also redirects `example!g`. */
        private val attachedBangPattern = Regex("!\\S")

        /** Splits at the first `/`, `?` or `#` after `scheme://`, so a query or fragment never shapes the authority. */
        private fun split(raw: String): Parts? {
            if (raw.any { it <= ' ' || it == '\\' || it.code == 0x7f }) return null
            val schemeEnd = raw.indexOf("://")
            if (schemeEnd <= 0) return null
            val scheme = raw.substring(0, schemeEnd).lowercase(java.util.Locale.ROOT)
            val rest = raw.substring(schemeEnd + 3)
            val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
            val afterAuthority = rest.substring(authorityEnd).substringBefore('#')
            val rawPath = afterAuthority.substringBefore('?')
            val rawQuery = if ('?' in afterAuthority) afterAuthority.substringAfter('?') else null
            return Parts(scheme, rest.substring(0, authorityEnd), rawPath, rawQuery)
        }

        /** Host of an authority without user info; an optional numeric port is allowed. */
        private fun hostOf(authority: String): String? {
            if (authority.isEmpty() || '@' in authority || '%' in authority) return null
            val host = authority.substringBeforeLast(':').takeIf { ':' in authority } ?: authority
            val port = authority.substringAfterLast(':', "").takeIf { ':' in authority }
            if (port != null && (port.isEmpty() || port.length > 5 || !port.all(Char::isDigit) || port.toInt() !in 1..65535)) return null
            return host.takeIf { hostPattern.matches(it) }
        }

        /** Percent-decoded path with repeated slashes collapsed, dot segments resolved and no trailing slash. */
        private fun canonicalPath(rawPath: String): String {
            val segments = ArrayDeque<String>()
            for (segment in Uri.decode(rawPath).split('/')) {
                when (segment) {
                    "", "." -> Unit
                    ".." -> segments.removeLastOrNull()
                    else -> segments.addLast(segment)
                }
            }
            return "/" + segments.joinToString("/")
        }

        /** The single raw-query value of [name], percent-decoded without turning `+` into a space. */
        private fun destination(raw: String, name: String): String? {
            val query = split(raw)?.rawQuery ?: return null
            val values = query.split('&').filter { Uri.decode(it.substringBefore('=')) == name }
            val value = values.singleOrNull()?.substringAfter('=', "") ?: return null
            return Uri.decode(value).takeIf(String::isNotEmpty)
        }

        /** The single form-encoded query value of [name], decoding `+` as a space. */
        private fun formQueryParameter(raw: String, name: String): String? {
            val query = split(raw)?.rawQuery ?: return null
            val values = query.split('&').filter { Uri.decode(it.substringBefore('=')) == name }
            val value = values.singleOrNull()?.substringAfter('=', "") ?: return null
            return Uri.decode(value.replace('+', ' ')).takeIf(String::isNotEmpty)
        }

        fun forProvider(id: String): ProviderTextNavigation? = entries.firstOrNull { it.providerId == id }
    }
}
