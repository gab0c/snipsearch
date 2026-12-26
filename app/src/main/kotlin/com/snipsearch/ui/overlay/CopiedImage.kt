package com.snipsearch.ui.overlay

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.snipsearch.search.DefaultUploadImageEncoder
import com.snipsearch.search.UploadImageFormat
import com.snipsearch.security.MemoryScrubber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * The one image the user copied from the overlay, as PNG bytes in RAM. Android's clipboard holds
 * only a `content://` link to it, so the bytes must outlive the overlay for a paste in another app
 * to work. They are zeroed when the next image is copied or [clear] is called. After
 * [LIFETIME_MS], the time after which Android clears the clipboard itself, reads are refused, and
 * an inexact alarm on the elapsed-time clock zeroes them; Android can defer its delivery, so the
 * next overlay also clears an expired image. Nothing is written to disk; a process restart loses
 * the image.
 */
internal object CopiedImageStore {
    const val LIFETIME_MS = 60 * 60 * 1000L

    private class Entry(val token: String, val bytes: ByteArray, val expiresAt: Long)

    /**
     * Counts clipboard writes from any overlay, so an image still encoding never replaces
     * something copied after it.
     */
    val copies = AtomicInteger()

    private val lock = Any()
    private var entry: Entry? = null
    /** An image whose link is just being put on the clipboard. */
    private var staged: Entry? = null
    private val random = SecureRandom()

    /**
     * Takes ownership of [png] and hands [publish] the token that reads it. Once published, any
     * earlier image is dropped and an inexact alarm on the elapsed-time clock runs
     * [CopiedImageExpiry]. If [publish] returns false, [png] is dropped instead, and the earlier
     * image stays, because the clipboard still links to it. Returns the token, or null.
     */
    fun put(
        context: Context,
        png: ByteArray,
        now: Long = SystemClock.elapsedRealtime(),
        publish: (String) -> Boolean = { true },
    ): String? {
        val token = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val next = Entry(token, png, now + LIFETIME_MS)
        // Android can load its preview of the link before the clipboard call returns.
        synchronized(lock) { staged = next }
        val published = publish(token)
        synchronized(lock) {
            staged = null
            if (!published) {
                MemoryScrubber.zero(png)
                return null
            }
            entry?.let { MemoryScrubber.zero(it.bytes) }
            entry = next
        }
        // One alarm, replaced by each copy; a late one only clears an image past its own hour.
        context.getSystemService(AlarmManager::class.java)?.setWindow(
            AlarmManager.ELAPSED_REALTIME, now + LIFETIME_MS, EXPIRY_WINDOW_MS, CopiedImageExpiry.pendingIntent(context),
        )
        return token
    }

    /** A copy of the image for [token], or null once it was replaced, cleared, or expired. */
    fun read(token: String, now: Long = SystemClock.elapsedRealtime()): ByteArray? = synchronized(lock) {
        current(token, now)?.bytes?.copyOf()
    }

    fun size(token: String, now: Long = SystemClock.elapsedRealtime()): Int? = synchronized(lock) {
        current(token, now)?.bytes?.size
    }

    /**
     * Zeroes an image past its hour. Alarm delivery can be deferred, for example by battery
     * restrictions, so opening the overlay checks too.
     */
    fun expireIfDue(now: Long = SystemClock.elapsedRealtime()) {
        synchronized(lock) {
            val held = entry ?: return
            if (now < held.expiresAt) return
            MemoryScrubber.zero(held.bytes)
            entry = null
        }
    }

    fun clear() {
        synchronized(lock) {
            entry?.let { MemoryScrubber.zero(it.bytes) }
            entry = null
        }
    }

    private fun current(token: String, now: Long): Entry? {
        staged?.let { if (it.token == token) return it }
        val held = entry ?: return null
        if (now >= held.expiresAt) {
            MemoryScrubber.zero(held.bytes)
            entry = null
            return null
        }
        return held.takeIf { it.token == token }
    }

    private const val EXPIRY_WINDOW_MS = 10 * 60 * 1000L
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
        val token = tokenOf(uri) ?: throw FileNotFoundException("No copied image")
        val bytes = CopiedImageStore.read(token) ?: throw FileNotFoundException("No copied image")
        try {
            // The helper closes the write end after the writer returns.
            return openPipeHelper(uri, MIME_TYPE, null, bytes) { output, _, _, _, data ->
                if (data != null) writeCopiedImage(output, token, data)
            }
        } catch (e: FileNotFoundException) {
            MemoryScrubber.zero(bytes)
            throw e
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

/** Clears an expired copied image when its alarm fires. Not exported; only its own alarm runs it. */
class CopiedImageExpiry : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = CopiedImageStore.expireIfDue()

    internal companion object {
        fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, CopiedImageExpiry::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

internal const val COPIED_IMAGE_WRITE_TIMEOUT_MS = 30_000L
private const val PIPE_BUF_BYTES = 4096
private const val PIPE_RETRY_MS = 20L

/**
 * Writes [data] to a paste target's pipe, then zeroes it. A reader that stops reading cannot
 * keep this copy alive: the pipe is non-blocking, and the write gives up after
 * [COPIED_IMAGE_WRITE_TIMEOUT_MS] or once the image is replaced or expires.
 */
internal fun writeCopiedImage(output: ParcelFileDescriptor, token: String, data: ByteArray) {
    val fd = output.fileDescriptor
    try {
        // Without a non-blocking pipe a stalled reader could hold this copy, so send nothing.
        Os.fcntlInt(fd, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
        // Never closed here: the pipe helper closes the write end after this returns.
        val stream = ParcelFileDescriptor.AutoCloseOutputStream(output)
        val deadline = SystemClock.elapsedRealtime() + COPIED_IMAGE_WRITE_TIMEOUT_MS
        var offset = 0
        while (offset < data.size) {
            if (SystemClock.elapsedRealtime() > deadline || CopiedImageStore.size(token) == null) return
            // A pipe takes up to PIPE_BUF bytes whole or not at all, so a refused chunk is retried.
            val count = minOf(PIPE_BUF_BYTES, data.size - offset)
            try {
                stream.write(data, offset, count)
                offset += count
            } catch (e: IOException) {
                if ((e.cause as? ErrnoException)?.errno != OsConstants.EAGAIN) return
                SystemClock.sleep(PIPE_RETRY_MS)
            }
        }
    } catch (_: ErrnoException) {
        // The pipe could not be made non-blocking.
    } catch (_: IOException) {
        // The reader closed its end.
    } finally {
        MemoryScrubber.zero(data)
    }
}

internal enum class ImageCopy { COPIED, FAILED, SUPERSEDED }

/**
 * Re-encodes [pixels] as a fresh PNG without metadata, keeps it in [CopiedImageStore], and puts
 * a link to it on the clipboard. Takes ownership of [pixels] and scrubs them. When [isLatest]
 * turns false while encoding, a later copy has replaced this one, and the PNG is dropped.
 */
internal suspend fun copyImageToClipboard(
    context: Context,
    pixels: Bitmap,
    label: String,
    isFocused: () -> Boolean = { true },
    isLatest: () -> Boolean,
): ImageCopy = withContext(NonCancellable) {
    val png = try {
        withContext(Dispatchers.Default) {
            DefaultUploadImageEncoder().encode(pixels, null, UploadImageFormat.PNG, 100)?.let { encoded ->
                encoded.detachBytes().also { encoded.close() }
            }
        }
    } finally {
        if (pixels.isMutable && !pixels.isRecycled) pixels.eraseColor(android.graphics.Color.TRANSPARENT)
        MemoryScrubber.recycle(pixels)
    } ?: return@withContext ImageCopy.FAILED
    if (!isLatest()) {
        MemoryScrubber.zero(png)
        return@withContext ImageCopy.SUPERSEDED
    }
    val token = CopiedImageStore.put(context, png) { token ->
        val link = ClipData.Item(CopiedImageProvider.uriFor(context, token))
        // Without focus, such as after the overlay closed during the encoding, the write can't be checked.
        context.copyClip(ClipData(label, arrayOf(CopiedImageProvider.MIME_TYPE), link), isFocused())
    }
    if (token != null) ImageCopy.COPIED else ImageCopy.FAILED
}
