package com.snipsearch.translation.packs

import com.snipsearch.translation.packs.PackStore.Companion.toHex
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import javax.net.ssl.HttpsURLConnection

/**
 * Downloads one catalogued file over HTTPS, trying each of its URLs in turn, and keeps it only when its
 * size and SHA-256 match. Requests carry no cookies and a generic User-Agent; the server learns the phone's
 * IP address and which file it asked for, nothing else.
 */
internal class PackDownloader(private val open: (String) -> Response = ::https) {
    /** An open response body and its declared length, or -1 when the server didn't say. */
    class Response(val body: InputStream, val length: Long)

    /** Thrown when no URL gave the right bytes. */
    class MismatchException(message: String) : IOException(message)

    /**
     * Writes [file] to [target], reporting bytes received through [progress] (which may restart from zero
     * when a URL fails). Throws [CancellationException] once [cancelled] returns true, and the last
     * failure when every URL fails.
     */
    fun fetch(file: CatalogFile, target: File, cancelled: () -> Boolean, progress: (Long) -> Unit) {
        var failure: IOException? = null
        for (url in file.urls) {
            if (cancelled()) throw CancellationException()
            try {
                if (download(url, file, target, cancelled, progress)) return
                failure = MismatchException("${file.name} from ${URL(url).host} doesn't match the catalog")
            } catch (e: IOException) {
                failure = e
            } catch (e: CancellationException) {
                target.delete()
                throw e
            }
            target.delete()
        }
        throw failure ?: IOException("no URL for ${file.name}")
    }

    private fun download(url: String, file: CatalogFile, target: File, cancelled: () -> Boolean, progress: (Long) -> Unit): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        var received = 0L
        progress(0)
        val response = open(url)
        response.body.use { body ->
            if (response.length >= 0 && response.length != file.size) return false
            FileOutputStream(target).use { out ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    if (cancelled()) throw CancellationException()
                    val read = body.read(buffer)
                    if (read < 0) break
                    received += read
                    if (received > file.size) return false
                    digest.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                    progress(received)
                }
                out.fd.sync()
            }
        }
        return received == file.size && digest.digest().toHex() == file.sha256
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000

        /** Opens [url] with HTTPS only, following redirects only to other HTTPS URLs. */
        fun https(url: String): Response {
            val connection = URL(url).openConnection() as? HttpsURLConnection ?: throw IOException("not an HTTPS URL")
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.useCaches = false
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "SnipSearch")
            connection.setRequestProperty("Accept-Encoding", "identity")
            val status = connection.responseCode
            if (status != HttpsURLConnection.HTTP_OK) {
                connection.disconnect()
                throw IOException("HTTP $status")
            }
            if (connection.url.protocol != "https") {
                connection.disconnect()
                throw IOException("redirected away from HTTPS")
            }
            return Response(connection.inputStream, connection.contentLengthLong)
        }
    }
}
