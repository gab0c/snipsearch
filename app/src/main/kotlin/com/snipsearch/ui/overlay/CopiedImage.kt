package com.snipsearch.ui.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import com.snipsearch.search.DefaultUploadImageEncoder
import com.snipsearch.search.UploadImageFormat
import com.snipsearch.security.MemoryScrubber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom

/**
 * The one image the user copied from the overlay, as PNG bytes in RAM. Android's clipboard holds
 * only a `content://` link to it, so the bytes must outlive the overlay for a paste in another app
 * to work. They are zeroed when the next image is copied, when [clear] is called, and after
 * [LIFETIME_MS], the time after which Android clears the clipboard itself. Nothing is written to
 * disk; a process restart loses the image.
 */
internal object CopiedImageStore {
    const val LIFETIME_MS = 60 * 60 * 1000L

    private class Entry(val token: String, val bytes: ByteArray, val expiresAt: Long)

    private val lock = Any()
    private var entry: Entry? = null
    private val random = SecureRandom()
    private val expiry = Handler(Looper.getMainLooper())
    private val expire = Runnable { clear() }

    /** Takes ownership of [png], drops any earlier image, and returns the token that reads it. */
    fun put(png: ByteArray, now: Long = SystemClock.elapsedRealtime()): String {
        val token = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        synchronized(lock) {
            entry?.let { MemoryScrubber.zero(it.bytes) }
            entry = Entry(token, png, now + LIFETIME_MS)
        }
        expiry.removeCallbacks(expire)
        expiry.postDelayed(expire, LIFETIME_MS)
        return token
    }

    /** A copy of the image for [token], or null once it was replaced, cleared, or expired. */
    fun read(token: String, now: Long = SystemClock.elapsedRealtime()): ByteArray? = synchronized(lock) {
        current(token, now)?.bytes?.copyOf()
    }

    fun size(token: String, now: Long = SystemClock.elapsedRealtime()): Int? = synchronized(lock) {
        current(token, now)?.bytes?.size
    }

    fun clear() {
        synchronized(lock) {
            entry?.let { MemoryScrubber.zero(it.bytes) }
            entry = null
        }
        expiry.removeCallbacks(expire)
    }

    private fun current(token: String, now: Long): Entry? {
        val held = entry ?: return null
        if (now >= held.expiresAt) {
            MemoryScrubber.zero(held.bytes)
            entry = null
            return null
        }
        return held.takeIf { it.token == token }
    }
}

/**
 * Serves [CopiedImageStore] to apps that paste it. It is not exported: Android's clipboard grants
 * a reader temporary access to the one link it holds. Data streams through a pipe from RAM.
 */
class CopiedImageProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri): String? = tokenOf(uri)?.let { MIME_TYPE }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val size = tokenOf(uri)?.let(CopiedImageStore::size) ?: return null
        val columns = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
            ?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            addRow(columns.map { if (it == OpenableColumns.SIZE) size.toLong() else DISPLAY_NAME })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Copied images are read-only")
        val bytes = tokenOf(uri)?.let(CopiedImageStore::read) ?: throw FileNotFoundException("No copied image")
        // The helper closes the write end after this returns; the stream does not own it.
        return openPipeHelper(uri, MIME_TYPE, null, bytes) { output, _, _, _, data ->
            try {
                if (data != null) FileOutputStream(output.fileDescriptor).write(data)
            } catch (_: IOException) {
                // The reader closed its end early.
            } finally {
                MemoryScrubber.zero(data)
            }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        const val MIME_TYPE = "image/png"
        private const val DISPLAY_NAME = "SnipSearch image.png"
        private const val PATH = "image"

        internal fun authority(context: Context) = "${context.packageName}.copiedimage"

        internal fun uriFor(context: Context, token: String): Uri =
            Uri.Builder().scheme("content").authority(authority(context)).appendPath(PATH).appendPath(token).build()

        private fun tokenOf(uri: Uri): String? {
            val segments = uri.pathSegments
            return segments.getOrNull(1)?.takeIf { segments.size == 2 && segments[0] == PATH && it.matches(TOKEN) }
        }

        private val TOKEN = Regex("[0-9a-f]{32}")
    }
}

/**
 * Re-encodes [pixels] as a fresh PNG without metadata, keeps it in [CopiedImageStore], and puts
 * a link to it on the clipboard. Takes ownership of [pixels] and scrubs them. Returns whether the
 * image was copied.
 */
internal suspend fun copyImageToClipboard(context: Context, pixels: Bitmap, label: String): Boolean = withContext(NonCancellable) {
    val png = try {
        withContext(Dispatchers.Default) {
            DefaultUploadImageEncoder().encode(pixels, null, UploadImageFormat.PNG, 100)?.let { encoded ->
                encoded.detachBytes().also { encoded.close() }
            }
        }
    } finally {
        if (pixels.isMutable && !pixels.isRecycled) pixels.eraseColor(android.graphics.Color.TRANSPARENT)
        MemoryScrubber.recycle(pixels)
    } ?: return@withContext false
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@withContext false
    val uri = CopiedImageProvider.uriFor(context, CopiedImageStore.put(png))
    clipboard.setPrimaryClip(ClipData(label, arrayOf(CopiedImageProvider.MIME_TYPE), ClipData.Item(uri)))
    true
}
