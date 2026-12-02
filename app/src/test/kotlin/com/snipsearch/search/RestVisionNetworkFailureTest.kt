package com.snipsearch.search

import android.system.ErrnoException
import android.system.OsConstants
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import java.io.IOException
import java.net.SocketException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

/** Android ErrnoException/OsConstants require the Android-aware test runner. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class RestVisionNetworkFailureTest {
    @Test fun kernelCausesDetermineAvailabilityWithoutLosingCancellationOrScrubbing() {
        val provider = SearchProviderConfig.RestVisionProvider(
            "vision", "Vision", "https://api.example.com/v1/chat/completions",
            VisionRequestFormat.OPENAI_CHAT_COMPLETIONS, modelName = "vision-1",
        )
        for ((errno, expected) in listOf(
            OsConstants.EACCES to RestVisionError.NETWORK_UNAVAILABLE,
            OsConstants.EPERM to RestVisionError.NETWORK_UNAVAILABLE,
            OsConstants.ENETUNREACH to RestVisionError.NETWORK_UNAVAILABLE,
            OsConstants.ECONNREFUSED to RestVisionError.TRANSPORT,
        )) {
            val error = SocketException("opaque").apply { initCause(ErrnoException("socket", errno)) }
            val pixels = byteArrayOf(7)
            val image = UploadEncodedImage(pixels, UploadImageFormat.PNG, 1, 1)
            val client = RestVisionApiClient(connections = { throw error }, isMainThread = { false })
            assertEquals(RestVisionResult.Failure(expected), client.newCall(provider, image).execute())
            assertEquals(0.toByte(), pixels[0])
            lateinit var call: RestVisionApiClient.Call
            val cancelling = RestVisionApiClient(connections = { call.close(); throw error }, isMainThread = { false })
            call = cancelling.newCall(provider, UploadEncodedImage(byteArrayOf(7), UploadImageFormat.PNG, 1, 1))
            assertEquals(RestVisionResult.Failure(RestVisionError.CANCELLED), call.execute())
        }
    }

    @Test fun genericAndTlsWrappersKeepTypedDenialButNotOtherFailures() {
        val provider = SearchProviderConfig.RestVisionProvider(
            "vision", "Vision", "https://api.example.com/v1/chat/completions",
            VisionRequestFormat.OPENAI_CHAT_COMPLETIONS, modelName = "vision-1",
        )
        for ((error, expected) in listOf(
            IOException("opaque").apply { initCause(SecurityException("denied")) } to RestVisionError.NETWORK_UNAVAILABLE,
            IOException("opaque").apply { initCause(ErrnoException("connect", OsConstants.EACCES)) } to RestVisionError.NETWORK_UNAVAILABLE,
            IOException("opaque", IOException("nested", ErrnoException("connect", OsConstants.EPERM))) to RestVisionError.NETWORK_UNAVAILABLE,
            // Controls: unrelated errno or no typed cause stay transport failures, even with denial-like text.
            IOException("opaque").apply { initCause(ErrnoException("connect", OsConstants.ECONNRESET)) } to RestVisionError.TRANSPORT,
            IOException("Permission denied (missing INTERNET permission?)") to RestVisionError.TRANSPORT,
            SocketException("opaque").apply { initCause(ErrnoException("connect", OsConstants.ENETDOWN)) } to RestVisionError.NETWORK_UNAVAILABLE,
            IOException("opaque").apply { initCause(ErrnoException("connect", OsConstants.ENETDOWN)) } to RestVisionError.NETWORK_UNAVAILABLE,
            // TLS wrappers: a typed denial cause wins; otherwise the TLS or transport class stands.
            SSLException("opaque", ErrnoException("connect", OsConstants.EACCES)) to RestVisionError.NETWORK_UNAVAILABLE,
            SSLHandshakeException("opaque").apply { initCause(SecurityException("denied")) } to RestVisionError.NETWORK_UNAVAILABLE,
            SSLHandshakeException("opaque") to RestVisionError.TLS,
            SSLException("opaque", ErrnoException("read", OsConstants.ECONNRESET)) to RestVisionError.TRANSPORT,
            SSLException("opaque") to RestVisionError.TRANSPORT,
        )) {
            val pixels = byteArrayOf(7)
            val image = UploadEncodedImage(pixels, UploadImageFormat.PNG, 1, 1)
            val client = RestVisionApiClient(connections = { throw error }, isMainThread = { false })
            assertEquals(error.toString(), RestVisionResult.Failure(expected), client.newCall(provider, image).execute())
            assertEquals(0.toByte(), pixels[0])
        }
    }
}
