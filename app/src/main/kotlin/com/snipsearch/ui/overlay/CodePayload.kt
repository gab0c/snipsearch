package com.snipsearch.ui.overlay

import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityAndQrDetector
import com.snipsearch.extraction.EntityKind
import java.net.URI

/** Host (including any non-default port) and optional path (never lone `/`, query, or fragment). */
internal data class LinkDisplay(
    val host: String,
    val path: String?,
)

/** Splits a validated web URL into its display host and path, with no scheme or HTTP mark. */
internal fun linkDisplay(value: String): LinkDisplay {
    val normalized = requireNotNull(EntityAndQrDetector.webUrl(value))
    val uri = URI(normalized)
    val scheme = uri.scheme
    val defaultPort = if (scheme == "http") 80 else 443
    val portSuffix = if (uri.port != -1 && uri.port != defaultPort) ":${uri.port}" else ""
    val host = requireNotNull(uri.host) + portSuffix
    val cleanedPath = uri.path?.let(::cleanSingleLine)?.takeIf { path ->
        path.any { it != '/' } && path.split('/').none { isTokenPayload(it) || loginSecretField.containsMatchIn(it) }
    }
    return LinkDisplay(host = host, path = cleanedPath)
}

internal enum class CodePayloadKind {
    WIFI,
    LOGIN,
    PAYMENT,
    PRIVATE_KEY,
    TOKEN,
    BARCODE_DIGITS,
    TEXT,
}

internal data class CodePayloadInfo(
    val kind: CodePayloadKind,
    val detail: String? = null,
) {
    val sensitive get() = kind != CodePayloadKind.TEXT && kind != CodePayloadKind.BARCODE_DIGITS
}

private val privateKeyPrefix = Regex("^(?:[xyz]|t)prv[1-9A-HJ-NP-Za-km-z]{60,}$")
private val embeddedCredentials = Regex("""(?i)^[a-z][a-z0-9+.-]*://[^/?#\s]*@""")
private val loginSecretField = Regex(
    """(?i)(?:^|[?&#;\s,"'{])(?:password|passwd|pwd|passcode|secret|totp|hotp|recovery[_-]?code|backup[_-]?code|session[_-]?id|client[_-]?secret|private[_-]?key)["']?\s*[:=]\s*["']?[^\s;,&"'}]+""",
)
private val tokenSecretField = Regex(
    """(?i)(?:^|[?&#;\s,"'{])(?:api[_-]?key|access[_-]?token|refresh[_-]?token|auth[_-]?token|id[_-]?token|bearer[_-]?token|token)["']?\s*[:=]\s*["']?[^\s;,&"'}]+""",
)
private val jwtPattern = Regex("^[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}$")
private val uuidPattern = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private val alphanumericRun = Regex("[A-Za-z0-9]+")
private val lightningInvoice = Regex("^(?:lnurl|lnbc|lntb|lnbcrt)[a-z0-9]{20,}$", RegexOption.IGNORE_CASE)
private val loginPrefixes = listOf(
    "otpauth:", "otpauth-migration:", "fido:", "openid:", "openid4vp:",
    "openid-credential-offer:", "siopv2:", "tsdevice:", "sgnl://linkdevice", "tg://login",
    "webauthn:",
)
private val paymentPrefixes = listOf(
    "upi://", "payto://", "bitcoin:", "bitcoincash:", "ethereum:",
    "lightning:", "monero:", "litecoin:", "dogecoin:", "solana:",
    "stellar:", "venmo://", "cashapp://", "paypal://",
)
private val tokenPrefixes = listOf(
    "ghp_", "gho_", "ghu_", "ghs_", "ghr_",
    "github_pat_", "glpat-", "sk-", "sk_live_", "sk_test_",
    "rk_live_", "AIza", "xoxb-", "xoxp-", "AKIA",
)
private val ordinarySchemes = listOf("mailto:", "tel:", "smsto:", "sms:", "geo:")

private fun cleanSingleLine(text: String): String = buildString(text.length) {
    var pendingSpace = false
    for (c in text) {
        when {
            c.isWhitespace() -> if (isNotEmpty()) pendingSpace = true
            c.isISOControl() || Character.getType(c) == Character.FORMAT.toInt() -> Unit
            else -> {
                if (pendingSpace) {
                    append(' ')
                    pendingSpace = false
                }
                append(c)
            }
        }
    }
}

/**
 * Classifies non-link code contents so ordinary text is shown directly on one line while secrets,
 * credentials, payment payloads, private keys, and long opaque tokens stay masked and copy as sensitive.
 */
internal fun classifyCodePayload(entity: DetectedEntity): CodePayloadInfo {
    val raw = entity.value
    val trimmed = raw.trim()
    if (trimmed.startsWith("WIFI:", ignoreCase = true)) {
        return CodePayloadInfo(CodePayloadKind.WIFI, wifiName(trimmed)?.let(::cleanSingleLine)?.ifBlank { null })
    }
    if (isPrivateKeyPayload(trimmed)) {
        return CodePayloadInfo(CodePayloadKind.PRIVATE_KEY)
    }
    if (loginPrefixes.any { trimmed.startsWith(it, ignoreCase = true) } ||
        embeddedCredentials.containsMatchIn(trimmed) || loginSecretField.containsMatchIn(trimmed)
    ) {
        return CodePayloadInfo(CodePayloadKind.LOGIN)
    }
    if (isPaymentPayload(trimmed)) {
        return CodePayloadInfo(CodePayloadKind.PAYMENT)
    }
    if (entity.kind == EntityKind.BARCODE && trimmed.isNotEmpty() && trimmed.all(Char::isDigit)) {
        return CodePayloadInfo(CodePayloadKind.BARCODE_DIGITS, detail = trimmed)
    }
    if (isTokenPayload(trimmed)) {
        return CodePayloadInfo(CodePayloadKind.TOKEN)
    }
    val readable = cleanSingleLine(raw).ifBlank { null }
    return CodePayloadInfo(CodePayloadKind.TEXT, detail = readable)
}

internal fun isSensitiveCodePayload(entity: DetectedEntity): Boolean =
    EntityAndQrDetector.webUrl(entity.value) == null && classifyCodePayload(entity).sensitive

private fun isPrivateKeyPayload(trimmed: String): Boolean {
    if (trimmed.contains("-----BEGIN", ignoreCase = true) && trimmed.contains("PRIVATE KEY", ignoreCase = true)) return true
    if (trimmed.startsWith("AGE-SECRET-KEY-", ignoreCase = true)) return true
    if (trimmed.startsWith("nsec1", ignoreCase = true) && trimmed.length >= 32 && !trimmed.any(Char::isWhitespace)) return true
    if (privateKeyPrefix.matches(trimmed)) return true
    if (trimmed.contains("[Interface]", ignoreCase = true) && trimmed.contains("PrivateKey", ignoreCase = true)) return true
    return false
}

private fun isPaymentPayload(trimmed: String): Boolean {
    if (trimmed.startsWith("000201") && trimmed.length >= 20 && trimmed.contains("6304")) return true
    if ((trimmed.startsWith("BCD\n") || trimmed.startsWith("BCD\r\n")) &&
        (trimmed.contains("001") || trimmed.contains("002"))
    ) return true
    if (trimmed.startsWith("SPC\n") || trimmed.startsWith("SPC\r\n")) return true
    if (paymentPrefixes.any { trimmed.startsWith(it, ignoreCase = true) }) return true
    if (lightningInvoice.matches(trimmed)) return true
    return false
}

private fun isTokenPayload(trimmed: String): Boolean {
    if (jwtPattern.matches(trimmed)) return true
    if (trimmed.startsWith("Bearer ", ignoreCase = true) && trimmed.length >= 16) return true
    if (!trimmed.any(Char::isWhitespace) && trimmed.length >= 16 && tokenPrefixes.any { trimmed.startsWith(it) }) return true
    if (tokenSecretField.containsMatchIn(trimmed)) return true
    if (trimmed.length < 24 || trimmed.any(Char::isWhitespace)) return false
    if (ordinarySchemes.any { trimmed.startsWith(it, ignoreCase = true) }) return false
    if (!trimmed.all { it in '!'..'~' }) return false
    if (uuidPattern.matches(trimmed) || (trimmed.length >= 32 && trimmed.all(Char::isLetterOrDigit))) return true
    val isHex = trimmed.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    if (isHex && trimmed.length >= 32) return true
    val hasUpper = trimmed.any(Char::isUpperCase)
    val hasLower = trimmed.any(Char::isLowerCase)
    val hasDigit = trimmed.any(Char::isDigit)
    val classes = listOf(hasUpper, hasLower, hasDigit).count { it }
    if (classes < 2) return false
    // Product and recovery keys come in groups of one length.
    val groups = trimmed.split('-')
    if (hasDigit && groups.size >= 4 &&
        groups.all { it.length == groups[0].length && it.all(Char::isLetterOrDigit) }
    ) return true
    // Slugs join whole words and numbers. Tokens mix letters and digits inside their runs.
    val mixedLength = alphanumericRun.findAll(trimmed).map { it.value }
        .filter { run -> run.any(Char::isDigit) && run.any(Char::isLetter) }.sumOf { it.length }
    if (mixedLength >= 16) return true
    // Distinguish random base64-like tokens from Title-Case words.
    var midWordSwitches = 0
    for (i in 1 until trimmed.length) {
        val prev = trimmed[i - 1]
        val curr = trimmed[i]
        if (prev.isLowerCase() && curr.isUpperCase()) midWordSwitches++
    }
    return midWordSwitches >= 3
}

/** Only the SSID field is public. Escaped delimiters in other fields must not start an SSID. */
internal fun wifiName(payload: String): String? {
    if (!payload.startsWith("WIFI:", ignoreCase = true)) return null
    val field = StringBuilder()
    var escaped = false
    for (c in payload.drop(5)) {
        when {
            escaped -> { field.append(c); escaped = false }
            c == '\\' -> escaped = true
            c == ';' -> {
                if (field.startsWith("S:", ignoreCase = true)) return field.substring(2).ifBlank { null }
                field.clear()
            }
            else -> field.append(c)
        }
    }
    return null
}
