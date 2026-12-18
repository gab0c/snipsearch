package com.snipsearch.translation.packs

import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor

/** What Settings shows for one language. */
internal sealed interface PackState {
    data object Available : PackState
    data class Downloading(val received: Long, val total: Long) : PackState
    data object Installed : PackState
    data class Failed(val reason: Reason) : PackState

    enum class Reason { Offline, NoSpace, Network, Mismatch }
}

/**
 * Downloads and deletes languages, one download at a time, for every screen in the process. Downloads start
 * only when the user taps Download in Settings and keep running while the app process lives; a download
 * that stops partway leaves nothing installed. [changed] runs on the thread [deliver] posts to whenever a
 * state changes, and [installedChanged] after a language is installed or deleted.
 */
internal class PackDownloads(
    private val store: PackStore,
    private val downloader: PackDownloader,
    private val executor: Executor,
    private val deliver: (Runnable) -> Unit,
    private val installedChanged: () -> Unit = {},
    private val languages: Map<String, List<CatalogDirection>> = PackCatalog.languages,
    private val freeSpace: () -> Long = { store.usableSpace },
) {
    private val active = HashMap<String, PackState>()
    private val generations = HashMap<String, Int>()
    private val listeners = LinkedHashSet<() -> Unit>()

    /** Calls [listener] after any state changes. Main thread. */
    fun observe(listener: () -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    /** One language's state. */
    fun state(language: String): PackState = synchronized(this) { active[language] } ?: installedState(language)

    private fun installedState(language: String): PackState {
        val directions = languages[language].orEmpty()
        return if (directions.isNotEmpty() && directions.all { it.pair in store.pairs }) PackState.Installed else PackState.Available
    }

    /** Bytes a language takes once downloaded. */
    fun size(language: String): Long = languages[language].orEmpty().sumOf { it.size }

    fun download(language: String) {
        val directions = languages[language] ?: return
        val generation = synchronized(this) {
            if (active[language] is PackState.Downloading) return
            active[language] = PackState.Downloading(0, size(language))
            next(language)
        }
        notifyChanged()
        executor.execute { run(language, generation, directions) }
    }

    /** Stops a download; files already received are discarded. */
    fun cancel(language: String) {
        synchronized(this) {
            if (active[language] !is PackState.Downloading) return
            next(language)
            active.remove(language)
        }
        notifyChanged()
    }

    fun delete(language: String) {
        cancel(language)
        executor.execute {
            languages[language].orEmpty().forEach { store.delete(it.pair) }
            synchronized(this) { active.remove(language) }
            installedChanged()
            notifyChanged()
        }
    }

    /** Starts a new generation for [language]; work from an older one stops and is dropped. Holds the lock. */
    private fun next(language: String): Int = (generations[language] ?: 0).plus(1).also { generations[language] = it }

    private fun run(language: String, generation: Int, directions: List<CatalogDirection>) {
        val isCancelled = { synchronized(this) { generations[language] != generation } }
        if (isCancelled()) return
        val missing = directions.filter { it.pair !in store.pairs }
        val total = missing.sumOf { it.size }
        val staged = ArrayList<Pair<CatalogDirection, File>>()
        val outcome: PackState = try {
            if (freeSpace() < total + SPARE_BYTES) throw NoSpace()
            var done = 0L
            var lastReport = 0L
            for (direction in missing) {
                val staging = store.stage(direction).also { staged += direction to it }
                for (file in direction.files) {
                    downloader.fetch(file, File(staging, file.name), isCancelled) { received ->
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastReport >= PROGRESS_MS) {
                            lastReport = now
                            report(language, generation, PackState.Downloading(done + received, total))
                        }
                    }
                    done += file.size
                }
            }
            // Only once every direction of the language is in: a download that stops partway installs nothing.
            val committed = ArrayList<String>()
            try {
                for ((direction, staging) in staged) {
                    store.commit(direction, staging)
                    committed += direction.pair
                }
            } catch (e: IOException) {
                committed.forEach(store::delete)
                throw e
            }
            Log.i(TAG, "installed ${missing.joinToString { it.pair }}")
            PackState.Installed
        } catch (_: CancellationException) {
            return
        } catch (_: NoSpace) {
            PackState.Failed(PackState.Reason.NoSpace)
        } catch (e: IOException) {
            Log.w(TAG, "download failed: ${e.javaClass.simpleName}")
            PackState.Failed(reason(e))
        } finally {
            staged.forEach { (_, staging) -> staging.deleteRecursively() }
        }
        synchronized(this) {
            if (generations[language] != generation) return
            if (outcome is PackState.Installed) active.remove(language) else active[language] = outcome
        }
        if (outcome is PackState.Installed && missing.isNotEmpty()) installedChanged()
        notifyChanged()
    }

    private fun reason(e: IOException) = when (e) {
        is PackDownloader.MismatchException -> PackState.Reason.Mismatch
        // With GrapheneOS's Network permission revoked, lookups fail and sockets are refused.
        is UnknownHostException, is SocketException -> PackState.Reason.Offline
        else -> PackState.Reason.Network
    }

    private fun report(language: String, generation: Int, state: PackState) {
        synchronized(this) {
            if (generations[language] != generation) return
            active[language] = state
        }
        notifyChanged()
    }

    private fun notifyChanged() = deliver(Runnable { listeners.toList().forEach { it() } })

    private class NoSpace : IOException()

    private companion object {
        const val TAG = "SnipPacks"
        const val PROGRESS_MS = 250L
        const val SPARE_BYTES = 50L * 1024 * 1024
    }
}
