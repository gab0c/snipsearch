package com.snipsearch.search

import android.app.Activity
import android.app.Instrumentation
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import com.snipsearch.security.KeystoreSecretCipher
import com.snipsearch.security.SecretBytes
import com.snipsearch.security.SecretCipherException
import java.net.Socket
import java.net.URL
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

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
        /** Passes only on [expected]; reports a coarse result class, never URLs, bodies or messages. */
        fun verifyOutcome(name: String, expected: RestVisionResult, call: () -> RestVisionResult) {
            val result = try { call() } catch (_: Exception) { null }
            val ok = result == expected
            passed = passed && ok
            sendStatus(0, Bundle().apply {
                putString("check", name)
                putBoolean("passed", ok)
                putString("outcome", coarseOutcome(result))
            })
        }
        if (offline) {
            // GrapheneOS Internet compatibility can intentionally spoof self-permission checks.
            // Creating an unconnected socket checks actual enforcement without DNS or traffic.
            verify("kernel_network_permission_denied") {
                inetSocketDenied(OsConstants.AF_INET) && inetSocketDenied(OsConstants.AF_INET6)
            }
            verifyOutcome("network_revocation", RestVisionResult.Failure(RestVisionError.NETWORK_UNAVAILABLE)) {
                RestVisionApiClient().use { client -> client.newCall(provider(ECHO), syntheticImage()).execute() }
            }
        } else {
            verify("kernel_network_permission_allowed") {
                createAndCloseInetSocket(OsConstants.AF_INET)
                createAndCloseInetSocket(OsConstants.AF_INET6)
                true
            }
            verify("hardware_keystore_aad") { keystoreRoundTrip() }
            verify("real_https_layering_and_cleanup") { realHttps() }
            verify("real_cancel_at_tls_layering") { realCancellation() }
            verify("real_cross_thread_cancel_during_response") { realBlockedCancellation() }
            for ((name, endpoint) in listOf(
                "reject_self_signed" to "https://self-signed.badssl.com/",
                "reject_wrong_hostname" to "https://wrong.host.badssl.com/",
            )) {
                verifyOutcome(name, RestVisionResult.Failure(RestVisionError.TLS)) {
                    RestVisionApiClient().use { client -> client.newCall(provider(endpoint), syntheticImage()).execute() }
                }
            }
            verifyOutcome("reject_http_redirect", RestVisionResult.Failure(RestVisionError.HTTP_REDIRECT)) {
                RestVisionApiClient().use { client ->
                    client.newCall(provider("https://httpbin.org/status/302"), syntheticImage()).execute()
                }
            }
        }
        finish(if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putBoolean("passed", passed) })
    }

    private fun coarseOutcome(result: RestVisionResult?): String = when (result) {
        null -> "unexpected_exception"
        is RestVisionResult.Failure -> result.error.name
        is RestVisionResult.Redirect -> "unexpected_redirect"
        is RestVisionResult.Text -> "unexpected_text"
    }

    private fun createAndCloseInetSocket(domain: Int) {
        val socket = Os.socket(domain, OsConstants.SOCK_STREAM, 0)
        try { /* Never bind, connect, resolve a host or send data. */ }
        finally { Os.close(socket) }
    }

    private fun inetSocketDenied(domain: Int): Boolean {
        val socket = try {
            Os.socket(domain, OsConstants.SOCK_STREAM, 0)
        } catch (failure: ErrnoException) {
            return failure.errno == OsConstants.EACCES || failure.errno == OsConstants.EPERM
        }
        // Successful creation must fail the denial check; close errors cannot count as denial.
        Os.close(socket)
        return false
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
        var originalVerifier = true
        var opened: HttpsURLConnection? = null
        var recorder: RecordingSocketFactory? = null
        // Passive: the recorder only notes what the platform creates. Production wraps it with its
        // own protocol restriction, so the checks below observe production behavior.
        val client = RestVisionApiClient(connections = { url: URL ->
            (url.openConnection() as HttpsURLConnection).also { connection ->
                opened = connection
                originalVerifier = connection.hostnameVerifier === HttpsURLConnection.getDefaultHostnameVerifier()
                connection.sslSocketFactory = RecordingSocketFactory(connection.sslSocketFactory).also { recorder = it }
            }
        })
        return client.use {
            val result = it.newCall(provider(ECHO), syntheticImage()).execute()
            val observed = recorder?.snapshot().orEmpty()
            val closeRequested = observed.isNotEmpty() && observed.all { socket -> socket.isClosed }
            // Probe again after the call: the client must not have replaced hostname verification.
            val verifierKept = opened?.hostnameVerifier === HttpsURLConnection.getDefaultHostnameVerifier()
            result == RestVisionResult.Redirect(ECHO) && originalVerifier && verifierKept && closeRequested &&
                observed.any { socket -> socket !is SSLSocket } &&
                observed.filterIsInstance<SSLSocket>().let { tls ->
                    tls.isNotEmpty() && tls.all { socket ->
                        socket.enabledProtocols.isNotEmpty() &&
                            socket.enabledProtocols.all { protocol -> protocol == "TLSv1.2" || protocol == "TLSv1.3" }
                    }
                }
        }
    }

    /** Records every socket the platform factory creates or layers over; changes nothing. */
    private class RecordingSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
        private val sockets = mutableListOf<Socket>()
        fun snapshot(): List<Socket> = synchronized(sockets) { sockets.toList() }
        private fun <T : Socket> record(socket: T): T = socket.also { synchronized(sockets) { sockets.add(it) } }
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
        override fun createSocket(): Socket = record(delegate.createSocket())
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket {
            record(s)
            return record(delegate.createSocket(s, host, port, autoClose))
        }
        override fun createSocket(host: String, port: Int): Socket = record(delegate.createSocket(host, port))
        override fun createSocket(host: String, port: Int, local: java.net.InetAddress, localPort: Int): Socket =
            record(delegate.createSocket(host, port, local, localPort))
        override fun createSocket(host: java.net.InetAddress, port: Int): Socket = record(delegate.createSocket(host, port))
        override fun createSocket(host: java.net.InetAddress, port: Int, local: java.net.InetAddress, localPort: Int): Socket =
            record(delegate.createSocket(host, port, local, localPort))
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

    private fun realBlockedCancellation(): Boolean {
        val handshake = CountDownLatch(1)
        val sockets = mutableListOf<Socket>()
        val observer = object : TlsSocketTracker {
            override fun checkNotCancelled() {}
            override fun track(socket: Socket) {
                synchronized(sockets) { sockets.add(socket) }
                if (socket is SSLSocket) socket.addHandshakeCompletedListener { handshake.countDown() }
            }
            override fun untrack(socket: Socket) {}
        }
        return RestVisionApiClient(connections = { url ->
            (url.openConnection() as HttpsURLConnection).also { connection ->
                connection.sslSocketFactory = VisionTlsSocketFactory(connection.sslSocketFactory, observer)
            }
        }).use { client ->
            val call = client.newCall(provider("https://httpbin.org/delay/10"), syntheticImage())
            val result = AtomicReference<RestVisionResult>()
            val worker = Thread { result.set(call.execute()) }.apply { isDaemon = true }
            worker.start()
            try {
                if (!handshake.await(10, TimeUnit.SECONDS)) return@use false
                SystemClock.sleep(1000L)
                val wasBlocked = worker.isAlive
                val start = SystemClock.elapsedRealtime()
                call.close() // This thread differs from the executing worker and TLS callback.
                val closeMillis = SystemClock.elapsedRealtime() - start
                sendStatus(0, Bundle().apply {
                    putString("check", "cross_thread_close_latency")
                    putLong("close_millis", closeMillis)
                })
                worker.join(2000L)
                val observed = synchronized(sockets) { sockets.toList() }
                wasBlocked && closeMillis < 2000L && !worker.isAlive &&
                    result.get() == RestVisionResult.Failure(RestVisionError.CANCELLED) &&
                    observed.any { it !is SSLSocket } && observed.all { it.isClosed }
            } finally { call.close(); worker.join(11_000L) }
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
        val strongBoxAvailable = targetContext.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        val strongBoxUsed = info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
        sendStatus(0, Bundle().apply {
            putString("check", "keystore_backing_observation")
            putBoolean("strongbox_available", strongBoxAvailable)
            putBoolean("strongbox_used", strongBoxUsed)
        })
        return (!strongBoxAvailable || strongBoxUsed) && roundTrip && mismatchRejected && bytes.all { it == 0.toByte() } &&
            info.isUnlockedDeviceRequired && info.keySize == 256 &&
            info.securityLevel in setOf(KeyProperties.SECURITY_LEVEL_STRONGBOX, KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT)
    }

    private companion object { const val ECHO = "https://httpbin.org/anything" }
}
