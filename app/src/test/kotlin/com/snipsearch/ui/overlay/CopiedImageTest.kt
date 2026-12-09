package com.snipsearch.ui.overlay

import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CopiedImageTest {
    private val context: android.app.Application get() = RuntimeEnvironment.getApplication()

    @After fun clear() = CopiedImageStore.clear()

    @Test fun theStoreKeepsOneImageAndZeroesWhatItDrops() {
        val first = byteArrayOf(1, 2, 3)
        val token = CopiedImageStore.put(first, now = 0L)
        assertArrayEquals(byteArrayOf(1, 2, 3), CopiedImageStore.read(token, now = 1L))
        assertNull("a guessed token reads nothing", CopiedImageStore.read("0".repeat(32), now = 1L))

        val second = byteArrayOf(4, 5)
        val next = CopiedImageStore.put(second, now = 2L)
        assertArrayEquals("the replaced image is zeroed", byteArrayOf(0, 0, 0), first)
        assertNull(CopiedImageStore.read(token, now = 3L))
        assertEquals(2, CopiedImageStore.size(next, now = 3L))

        assertNull("expired with the clipboard", CopiedImageStore.read(next, now = 2L + CopiedImageStore.LIFETIME_MS))
        assertArrayEquals(byteArrayOf(0, 0), second)

        val third = byteArrayOf(7)
        CopiedImageStore.put(third)
        CopiedImageStore.clear()
        assertArrayEquals(byteArrayOf(0), third)
    }

    @Test fun copyingPutsAFreshPngOnTheClipboardWithoutWritingFiles() {
        val before = filesUnder(context.dataDir)
        val pixels = Bitmap.createBitmap(30, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        assertTrue(runBlocking { copyImageToClipboard(context, pixels, "label") })
        assertTrue("the caller's pixels are scrubbed", pixels.isRecycled)

        val clip = requireNotNull(context.getSystemService(ClipboardManager::class.java).primaryClip)
        assertEquals(CopiedImageProvider.MIME_TYPE, clip.description.getMimeType(0))
        val uri = requireNotNull(clip.getItemAt(0).uri)
        assertEquals(CopiedImageProvider.authority(context), uri.authority)

        val provider = Robolectric.setupContentProvider(CopiedImageProvider::class.java, CopiedImageProvider.authority(context))
        assertEquals(CopiedImageProvider.MIME_TYPE, provider.getType(uri))
        val png = ParcelFileDescriptor.AutoCloseInputStream(provider.openFile(uri, "r")).use { it.readBytes() }
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
        assertEquals(30, decoded.width)
        assertEquals(20, decoded.height)
        assertEquals(Color.RED, decoded.getPixel(10, 10))
        provider.query(uri, null, null, null, null).use { cursor ->
            requireNotNull(cursor).moveToFirst()
            assertEquals(png.size.toLong(), cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)))
        }
        assertEquals("nothing was written to app storage", before, filesUnder(context.dataDir))

        // Other paths, write access and a replaced image are refused.
        val other = uri.buildUpon().path("/image/" + "0".repeat(32)).build()
        assertNull(provider.getType(Uri.parse("content://${uri.authority}/other")))
        assertThrows<FileNotFoundException> { provider.openFile(other, "r") }
        assertThrows<SecurityException> { provider.openFile(uri, "w") }
        CopiedImageStore.clear()
        assertThrows<FileNotFoundException> { provider.openFile(uri, "r") }
    }

    private fun filesUnder(dir: File): Set<String> = dir.walkTopDown().filter { it.isFile }.map { it.path }.toSet()

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (expected: Throwable) {
            if (expected is T) return
            throw expected
        }
        throw AssertionError("Expected ${T::class.java.simpleName}")
    }
}
