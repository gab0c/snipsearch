package com.snipsearch.ui.overlay

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import com.snipsearch.search.BuiltInProviders
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/**
 * Lens binds results to the client that submitted the form. On an explicit browser tap, give
 * the default browser its own form. Vanadium probes and reopens the document before reading
 * it, so the grant covers one short-lived document and each open has its own seek position.
 */
internal object LensBrowserHandoff {
    const val MIME = "text/html"
    const val LIFETIME_MS = 10_000L

    private class Entry(val uri: Uri, val browser: String, val webp: ByteArray, val deadline: Long)
    private var current: Entry? = null

    /** Takes ownership of [webp], including on launch failure. */
    fun launch(context: Context, webp: ByteArray): Boolean {
        var launched = false
        try {
            val browser = BrowserLinkLauncher.defaultBrowserPackage(context) ?: return false
            val uri = Uri.Builder().scheme("content").authority("${context.packageName}.lens")
                .appendPath(UUID.randomUUID().toString()).appendPath("search.html").build()
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, MIME).setPackage(browser)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            synchronized(this) {
                clear()
                current = Entry(uri, browser, webp, SystemClock.elapsedRealtime() + LIFETIME_MS)
            }
            val app = context.applicationContext
            val expire = Runnable {
                clear(uri)
                try {
                    app.revokeUriPermission(browser, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: RuntimeException) {
                    // Android may already have released the grant. The token is dead either way.
                }
            }
            if (!Handler(Looper.getMainLooper()).postDelayed(expire, LIFETIME_MS)) return false
            context.startActivity(intent)
            launched = true
            return true
        } catch (_: RuntimeException) {
            return false
        } finally {
            if (!launched) synchronized(this) {
                if (current?.webp === webp) clear() else webp.fill(0)
            }
        }
    }

    @Synchronized
    internal fun clear(uri: Uri? = null) {
        val entry = current ?: return
        if (uri != null && uri != entry.uri) return
        entry.webp.fill(0)
        current = null
    }

    private fun image(uri: Uri, caller: String?): ByteArray? {
        val entry = current ?: return null
        if (SystemClock.elapsedRealtime() >= entry.deadline) {
            clear()
            return null
        }
        return entry.webp.takeIf { uri == entry.uri && caller == entry.browser }
    }

    @Synchronized
    fun size(uri: Uri, caller: String?): Long? =
        image(uri, caller)?.let { prefix.size + 4L * ((it.size + 2) / 3) + suffix.size }

    @Synchronized
    fun open(uri: Uri, caller: String?): ParcelFileDescriptor {
        val bytes = image(uri, caller) ?: throw FileNotFoundException()
        try {
            val fd = Os.memfd_create("lens", OsConstants.MFD_CLOEXEC)
            try {
                fun write(data: ByteArray) {
                    var offset = 0
                    while (offset < data.size) {
                        val count = Os.write(fd, data, offset, data.size - offset)
                        if (count <= 0) throw FileNotFoundException()
                        offset += count
                    }
                }
                write(prefix)
                val encoded = Base64.getEncoder().encode(bytes)
                try { write(encoded) } finally { encoded.fill(0) }
                write(suffix)
                Os.lseek(fd, 0L, OsConstants.SEEK_SET)
                if (image(uri, caller) == null) throw FileNotFoundException()
                return ParcelFileDescriptor.dup(fd)
            } finally { Os.close(fd) }
        } catch (_: Exception) {
            throw FileNotFoundException()
        } catch (_: OutOfMemoryError) {
            throw FileNotFoundException()
        }
    }

    // Only Base64 appears between these two constants. No URL, cookie or script from the
    // WebView enters this document. Keep the image out of immutable Kotlin strings.
    private val lens = BuiltInProviders.GOOGLE_LENS
    private val script = """
        const data = document.getElementById('crop');
        const pixels = Uint8Array.from(atob(data.textContent), c => c.charCodeAt(0));
        data.remove();
        const transfer = new DataTransfer();
        transfer.items.add(new File([pixels], 'crop.webp', {type:'image/webp'}));
        pixels.fill(0);
        document.querySelector('input').files = transfer.files;
        document.forms[0].submit();
    """.trimIndent()
    private val scriptHash = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(script.toByteArray()),
    )
    private val prefix = """
        <!doctype html><meta charset="utf-8"><meta name="referrer" content="no-referrer">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'sha256-$scriptHash';
            base-uri 'none'; form-action https://lens.google.com https://www.google.com https://consent.google.com https://sorry.google.com">
        <form hidden method="POST" enctype="multipart/form-data" action="${lens.uploadEndpointUrl}">
        <input type="file" name="${lens.fileFormFieldName}"></form>
        <div hidden id="crop">""".trimIndent().toByteArray()
    private val suffix = "</div><script>$script</script>".toByteArray()
}

/** Non-exported. Android checks the URI grant and we also check the receiving package. */
class LensBrowserProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = LensBrowserHandoff.MIME

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? {
        val size = LensBrowserHandoff.size(uri, callingPackage) ?: return null
        val columns = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
            ?.toTypedArray() ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            addRow(columns.map { if (it == OpenableColumns.SIZE) size else "search.html" })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        return LensBrowserHandoff.open(uri, callingPackage)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
