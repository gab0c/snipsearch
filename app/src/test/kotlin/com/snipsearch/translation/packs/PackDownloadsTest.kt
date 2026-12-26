package com.snipsearch.translation.packs

import com.snipsearch.translation.packs.PackTestFiles.bytesFor
import java.io.ByteArrayInputStream
import java.io.File
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PackDownloadsTest {
    @get:Rule val folder = TemporaryFolder()

    private val queue = ArrayDeque<Runnable>()
    private val executor = Executor { queue += it }
    private var installedChanges = 0
    private val requested = ArrayList<String>()
    private var respond: (String) -> PackDownloader.Response = { url -> PackDownloader.Response(ByteArrayInputStream(bytesFor(url)), -1) }
    private var free = Long.MAX_VALUE

    private val store by lazy { PackStore(File(folder.root, "packs"), { ByteArray(0) }, PackTestFiles::lookup) }
    private val downloads by lazy {
        PackDownloads(
            store, PackDownloader { url -> requested += url; respond(url) }, executor, Runnable::run,
            installedChanged = { installedChanges++ },
            languages = PackTestFiles.catalog.groupBy { if (it.from == "en") it.to else it.from },
            freeSpace = { free },
        )
    }

    private fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }

    @Test
    fun cancelAfterTheFinalReadAndCancelAQueuedLanguage() {
        downloads.download("de")
        downloads.download("uk")
        respond = { url ->
            assertTrue(downloads.state("de") is PackState.Downloading)
            assertEquals(PackState.Queued, downloads.state("uk"))
            PackDownloader.Response(object : ByteArrayInputStream(bytesFor(url)) {
                override fun close() {
                    if (requested.size == 6) {
                        downloads.cancel("uk")
                        downloads.cancel("de")
                    }
                }
            }, -1)
        }
        runAll()
        assertEquals(6, requested.size)
        assertEquals(PackState.Available, downloads.state("de"))
        assertEquals(PackState.Available, downloads.state("uk"))
        assertTrue(store.pairs.isEmpty())
        assertEquals(0, installedChanges)
    }

    @Test
    fun downloadsBothDirectionsOfALanguage() {
        var changes = 0
        downloads.observe { changes++ }
        assertEquals(PackState.Available, downloads.state("de"))
        downloads.download("de")
        assertEquals(PackState.Queued, downloads.state("de"))
        runAll()
        assertEquals(PackState.Installed, downloads.state("de"))
        assertEquals(setOf("de-en", "en-de"), store.pairs)
        assertEquals(6, requested.size)
        assertEquals(1, installedChanges)
        assertTrue(changes >= 2)
        downloads.delete("de")
        runAll()
        assertEquals(PackState.Available, downloads.state("de"))
        assertEquals(emptySet<String>(), store.pairs)
        assertEquals(2, installedChanges)
    }

    @Test
    fun aLanguageWithOneDirectionIsInstalledWhenThatOneIs() {
        downloads.download("uk")
        runAll()
        assertEquals(PackState.Installed, downloads.state("uk"))
        assertEquals(setOf("uk-en"), store.pairs)
    }

    @Test
    fun reportsWhyADownloadFailedAndInstallsNothing() {
        for ((failure, reason) in listOf(
            UnknownHostException() to PackState.Reason.Offline,
            SocketException("Permission denied") to PackState.Reason.Offline,
            java.io.IOException("HTTP 503") to PackState.Reason.Network,
        )) {
            respond = { throw failure }
            downloads.download("de")
            runAll()
            assertEquals(PackState.Failed(reason), downloads.state("de"))
            assertEquals(emptySet<String>(), store.pairs)
        }
        respond = { PackDownloader.Response(ByteArrayInputStream("tampered".encodeToByteArray()), -1) }
        downloads.download("de")
        runAll()
        assertEquals(PackState.Failed(PackState.Reason.Mismatch), downloads.state("de"))
        assertEquals(0, installedChanges)
        assertEquals(listOf("packs"), folder.root.list()!!.toList())
        assertEquals(0, File(folder.root, "packs").list()!!.size)
    }

    @Test
    fun aDownloadThatStopsInTheSecondDirectionInstallsNothing() {
        val ok = { url: String -> PackDownloader.Response(ByteArrayInputStream(bytesFor(url)), -1) }
        // German to English arrives whole, then English to German fails.
        respond = { url -> if ("en-de" in url) throw java.io.IOException("HTTP 503") else ok(url) }
        downloads.download("de")
        runAll()
        assertEquals(PackState.Failed(PackState.Reason.Network), downloads.state("de"))
        assertEquals(emptySet<String>(), store.pairs)
        // Cancelled while English to German downloads.
        respond = { url -> if ("en-de" in url) downloads.cancel("de"); ok(url) }
        downloads.download("de")
        runAll()
        assertEquals(PackState.Available, downloads.state("de"))
        assertEquals(emptySet<String>(), store.pairs)
        assertEquals(0, installedChanges)
        assertEquals(0, File(folder.root, "packs").list()!!.size)
    }

    @Test
    fun checksForSpaceBeforeDownloading() {
        free = 10
        downloads.download("de")
        runAll()
        assertEquals(PackState.Failed(PackState.Reason.NoSpace), downloads.state("de"))
        assertEquals(0, requested.size)
    }

    @Test
    fun cancellingDropsTheDownloadAndANewOneStartsClean() {
        downloads.download("de")
        downloads.cancel("de")
        assertEquals(PackState.Available, downloads.state("de"))
        downloads.download("de")
        runAll()
        // The cancelled job ran first and stopped at once; only the second one fetched anything.
        assertEquals(6, requested.size)
        assertEquals(PackState.Installed, downloads.state("de"))
    }
}
