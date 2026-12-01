package com.snipsearch.search

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import com.snipsearch.security.KeystoreSecretCipher
import com.snipsearch.security.SecretBytes
import com.snipsearch.security.SecretCipherException
import java.net.Socket
import java.net.URL
import java.security.KeyStore
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket

/** Explicitly invoked, androidTest-only smoke checks. Uploads only generated 8x8 pixels. */
class RestVisionDeviceInstrumentation : Instrumentation() {
    private var offline = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        offline = arguments?.getString("mode") == "offline"
        start()
    }

    override fun onStart() {
        super.onStart()
        var passed = true
        fun verify(name: String, test: () -> Boolean) {
            val ok = try { test() } catch (_: Exception) { false }
            passed = passed && ok
            // Never emit bodies, credentials, endpoints, exceptions or device identifiers.
            sendStatus(0, Bundle().apply { putString("check", name); putBoolean("passed", ok) })
        }
        if (offline) {
            verify("network_revocation") {
                RestVisionApiClient().use { client ->
                    client.newCall(provider(ECHO), syntheticImage()).execute() ==
                        RestVisionResult.Failure(RestVisionError.NETWORK_UNAVAILABLE)
                }
            }
        } else {
            verify("hardware_keystore_aad") { keystoreRoundTrip() }
            verify("real_https_layering_and_cleanup") { realHttps() }
            verify("real_cancel_at_tls_layering") { realCancellation() }
            for ((name, endpoint) in listOf(
                "reject_self_signed" to "https://self-signed.badssl.com/",
                "reject_wrong_hostname" to "https://wrong.host.badssl.com/",
            )) {
                verify(name) {
                    RestVisionApiClient().use { client ->
                        client.newCall(provider(endpoint), syntheticImage()).execute() ==
                            RestVisionResult.Failure(RestVisionError.TLS)
                    }
                }
            }
            verify("reject_http_redirect") {
                RestVisionApiClient().use { client ->
                    client.newCall(provider("https://httpbin.org/status/302"), syntheticImage()).execute() ==
                        RestVisionResult.Failure(RestVisionError.HTTP_REDIRECT)
                }
            }
        }
        finish(if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putBoolean("passed", passed) })
    }

    private fun provider(endpoint: String) = SearchProviderConfig.RestVisionProvider(
        id = "device-probe", displayName = "Synthetic device probe", endpointUrl = endpoint,
        requestFormat = VisionRequestFormat.MULTIPART_REDIRECT_JSON,
        fileFormFieldName = "image", jsonRedirectPath = "url",
    )

    private fun syntheticImage(): UploadEncodedImage {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(Color.BLUE)
            requireNotNull(DefaultUploadImageEncoder().encode(bitmap, null, UploadImageFormat.PNG, 100))
        } finally { bitmap.eraseColor(Color.TRANSPARENT); bitmap.recycle() }
    }

    private fun realHttps(): Boolean {
        val sockets = mutableListOf<Socket>()
        val observer = object : TlsSocketTracker {
            override fun checkNotCancelled() {}
            override fun track(socket: Socket) { synchronized(sockets) { sockets.add(socket) } }
            override fun untrack(socket: Socket) {}
        }
        var originalVerifier = true
        val client = RestVisionApiClient(connections = { url: URL ->
            (url.openConnection() as HttpsURLConnection).also { connection ->
                originalVerifier = connection.hostnameVerifier === HttpsURLConnection.getDefaultHostnameVerifier()
                connection.sslSocketFactory = VisionTlsSocketFactory(connection.sslSocketFactory, observer)
            }
        })
        return client.use {
            val result = it.newCall(provider(ECHO), syntheticImage()).execute()
            // The connection factory observes the actual Android socket-layering callback.
            val observed = synchronized(sockets) { sockets.toList() }
            val closeRequested = observed.isNotEmpty() && observed.all { socket -> socket.isClosed }
            result == RestVisionResult.Redirect(ECHO) && originalVerifier && closeRequested &&
                observed.any { socket -> socket !is SSLSocket } &&
                observed.filterIsInstance<SSLSocket>().let { tls ->
                    tls.isNotEmpty() && tls.all { socket ->
                        socket.enabledProtocols.isNotEmpty() &&
                            socket.enabledProtocols.all { protocol -> protocol == "TLSv1.2" || protocol == "TLSv1.3" }
                    }
                }
        }
    }

    private fun realCancellation(): Boolean {
        lateinit var call: RestVisionApiClient.Call
        var rawObserved = false
        val observer = object : TlsSocketTracker {
            override fun checkNotCancelled() {}
            override fun track(socket: Socket) {
                if (socket !is SSLSocket) {
                    rawObserved = true
                    call.close()
                }
            }
            override fun untrack(socket: Socket) {}
        }
        return RestVisionApiClient(connections = { url ->
            (url.openConnection() as HttpsURLConnection).also { connection ->
                connection.sslSocketFactory = VisionTlsSocketFactory(connection.sslSocketFactory, observer)
            }
        }).use { client ->
            call = client.newCall(provider(ECHO), syntheticImage())
            val result = call.execute()
            rawObserved && !call.isCurrent && result == RestVisionResult.Failure(RestVisionError.CANCELLED)
        }
    }

    private fun keystoreRoundTrip(): Boolean {
        val cipher = KeystoreSecretCipher.create(targetContext)
        val bound = provider(ECHO).copy(credential = CredentialBinding("synthetic-device-probe"))
        var sealed: String? = null
        val resolver = KeystoreVisionSecretResolver(cipher) { sealed }
        val bytes = "synthetic-not-a-real-credential".toByteArray(Charsets.US_ASCII)
        val roundTrip = SecretBytes.adopt(bytes).use { secret ->
            sealed = resolver.seal(bound, secret)
            resolver.resolve(bound).use { opened -> opened.read { it.contentEquals(bytes) } }
        }
        val mismatchRejected = try {
            resolver.resolve(bound.copy(endpointUrl = "https://httpbin.org/other")).close()
            false
        } catch (_: SecretCipherException.AuthenticationFailed) { true }
        val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            .getKey(KeystoreSecretCipher.KEY_ALIAS, null) as SecretKey
        val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
            .getKeySpec(key, KeyInfo::class.java) as KeyInfo
        return roundTrip && mismatchRejected && bytes.all { it == 0.toByte() } &&
            info.isUnlockedDeviceRequired && info.keySize == 256 &&
            info.securityLevel in setOf(KeyProperties.SECURITY_LEVEL_STRONGBOX, KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT)
    }

    private companion object { const val ECHO = "https://httpbin.org/anything" }
}
