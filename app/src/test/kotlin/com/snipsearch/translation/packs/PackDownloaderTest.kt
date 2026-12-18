package com.snipsearch.translation.packs

import com.snipsearch.translation.packs.PackTestFiles.bytesFor
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackDownloaderTest {
    @get:Rule val folder = TemporaryFolder()

    private val file = PackTestFiles.file("de-en", "model.bin")
    private val expected = PackTestFiles.bytes("de-en", "model.bin")
    private val requested = ArrayList<String>()

    private fun downloader(respond: (String) -> PackDownloader.Response) = PackDownloader { url -> requested += url; respond(url) }

    private fun ok(bytes: ByteArray, length: Long = bytes.size.toLong()) = PackDownloader.Response(ByteArrayInputStream(bytes), length)

    @Test
    fun keepsTheFileFromMozillaWhenItMatchesTheCatalog() {
        val target = folder.newFile()
        downloader { ok(bytesFor(it)) }.fetch(file, target, { false }) {}
        assertArrayEquals(expected, target.readBytes())
        assertEquals(1, requested.size)
        assertTrue(requested.single().startsWith("https://firefox-settings-attachments.cdn.mozilla.net/"))
    }

    @Test
    fun fallsBackToTheMirrorWhenMozillaFailsOrServesOtherBytes() {
        for (mozilla in listOf<(String) -> PackDownloader.Response>(
            { throw UnknownHostException() },
            { ok("tampered".encodeToByteArray(), -1) },
            { ok(expected + 1) },
            { ok(expected, expected.size + 1L) },
        )) {
            requested.clear()
            val target = folder.newFile()
            downloader { url -> if ("github.com" in url) ok(bytesFor(url)) else mozilla(url) }.fetch(file, target, { false }) {}
            assertArrayEquals(expected, target.readBytes())
            assertEquals(2, requested.size)
            assertTrue(requested.last().startsWith("https://github.com/gab0c/snipsearch/releases/download/"))
        }
    }

    @Test
    fun failsAndLeavesNothingWhenNoUrlGivesTheRightBytes() {
        val target = File(folder.root, "model.bin")
        assertThrows(PackDownloader.MismatchException::class.java) {
            downloader { ok("wrong".encodeToByteArray(), -1) }.fetch(file, target, { false }) {}
        }
        assertFalse(target.exists())
        assertThrows(UnknownHostException::class.java) {
            downloader { throw UnknownHostException() }.fetch(file, target, { false }) {}
        }
        assertFalse(target.exists())
    }

    @Test
    fun stopsWhenCancelledAndDeletesThePartialFile() {
        val target = File(folder.root, "model.bin")
        var reads = 0
        val slow = object : InputStream() {
            override fun read() = throw IOException("unused")
            override fun read(b: ByteArray, off: Int, len: Int): Int { reads++; b[off] = 1; return 1 }
        }
        assertThrows(CancellationException::class.java) {
            downloader { PackDownloader.Response(slow, -1) }.fetch(file, target, { reads >= 3 }) {}
        }
        assertFalse(target.exists())
        assertEquals(1, requested.size)
    }

    @Test
    fun onlyHttpsUrlsAreOpened() {
        assertThrows(IOException::class.java) { PackDownloader.https("http://example.com/model.bin") }
        PackTestFiles.catalog.flatMap { it.files }.flatMap { it.urls }.forEach { assertTrue(it, it.startsWith("https://")) }
    }
}
