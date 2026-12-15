package com.snipsearch.search

import java.net.InetSocketAddress
import java.net.Proxy
import javax.net.ssl.HttpsURLConnection

internal fun validLibreEndpoint(endpoint: String): Boolean =
    endpoint.endsWith("/translate") &&
        ProviderEndpointPolicy.check(endpoint, "endpoint", allowQuery = false, allowCustomPort = true) == null

// Batch detection gives short labels the context of the whole screen.
internal suspend fun libreTranslate(
    endpoint: String,
    request: TranslationRequest,
    loopbackProxyPort: Int? = null,
): TranslationResult {
    if (!validLibreEndpoint(endpoint) || !request.isValid()) return TranslationResult.Failed
    if (loopbackProxyPort != null && loopbackProxyPort !in 1..65535) return TranslationResult.Failed
    val json = JsonValue.JObject(
        mapOf(
            "q" to JsonValue.JArray(request.texts.map { JsonValue.JString(it) }),
            "source" to JsonValue.JString(request.source),
            "target" to JsonValue.JString(request.target),
            "format" to JsonValue.JString("text"),
        ),
    )
    val response = postTranslation(endpoint, "application/json; charset=utf-8", StrictJson.write(json).toByteArray()) { url ->
        // An optional USB-forwarded CONNECT tunnel changes only the route. Android still verifies
        // the configured server's certificate and hostname before it receives the request body.
        if (loopbackProxyPort == null) url.openConnection() as HttpsURLConnection
        else url.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", loopbackProxyPort))) as HttpsURLConnection
    }
    if (response?.status != 200) return TranslationResult.Failed
    return parseLibreResponse(response.body, request)
}

internal fun parseLibreResponse(json: String, request: TranslationRequest): TranslationResult {
    val root = try {
        StrictJson.parseResponse(json)
    } catch (_: StrictJsonException) {
        return TranslationResult.Failed
    }
    val response = (root as? JsonValue.JObject)?.members ?: return TranslationResult.Failed
    val values = (response["translatedText"] as? JsonValue.JArray)?.items ?: return TranslationResult.Failed
    if (values.size != request.texts.size) return TranslationResult.Failed
    val texts = values.map {
        val text = (it as? JsonValue.JString)?.value ?: return TranslationResult.Failed
        if (text.isBlank() || text.length > 8192) return TranslationResult.Failed
        text
    }
    val detection = when (val value = response["detectedLanguage"]) {
        is JsonValue.JArray -> value.items.firstOrNull()
        else -> value
    }
    val code = (detection as? JsonValue.JObject)?.members?.get("language") as? JsonValue.JString
    return TranslationResult.Success(texts, code?.value?.takeIf { it.matches(Regex("[a-z]{2,3}(-[A-Z]{2})?")) })
}
