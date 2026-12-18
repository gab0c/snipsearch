package com.snipsearch.translation.ondevice

import ai.onnxruntime.OrtEnvironment
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.AssetManager
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.snipsearch.R
import com.snipsearch.search.ScreenTranslator
import com.snipsearch.search.TRANSLATION_LANGUAGES
import com.snipsearch.search.TranslationProvider
import com.snipsearch.search.TranslationRequest
import com.snipsearch.search.TranslationResult
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Translation on the phone with Firefox Translations models, offered when language packs are installed.
 * Packs live in assets under `translation/<from>-<to>/`; only debug and dogfood builds package them for
 * now (see `scripts/fetch-translation-packs.py`). Screen text never leaves the process and nothing is
 * written to storage.
 */
internal object OnDeviceTranslation {
    @Volatile
    private var shared: Pair<OnDeviceModels, TranslationProvider?>? = null

    /** The on-device provider, offering the languages its packs cover, or null when none is installed. */
    fun provider(context: Context): TranslationProvider? = setup(context).second

    private fun setup(context: Context) = shared ?: synchronized(this) {
        shared ?: run {
            val app = context.applicationContext
            val models = OnDeviceModels(AssetPacks(app.assets))
            app.registerComponentCallbacks(object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    // UI_HIDDEN arrives whenever the overlay closes; only real pressure releases the models.
                    @Suppress("DEPRECATION")
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
                        models.release()
                    }
                }
                override fun onConfigurationChanged(newConfig: Configuration) = Unit
                @Deprecated("Deprecated in Java")
                override fun onLowMemory() = models.release()
            })
            (models to provider(models)).also { shared = it }
        }
    }

    internal fun provider(models: OnDeviceModels): TranslationProvider? {
        val pairs = models.packs.pairs
        if (pairs.isEmpty()) return null
        val targets = pairs.map { it.substringAfter('-') }.toSet()
        val sources = pairs.map { it.substringBefore('-') }.toSet() + if (targets.any { it != "en" }) setOf("en") else emptySet()
        fun offered(codes: Set<String>) = TRANSLATION_LANGUAGES.filter { OnDeviceScreenTranslator.language(it) in codes }
        return TranslationProvider(
            "on-device", R.string.translate_on_device, remote = false,
            sources = offered(sources), targets = offered(targets),
        ) { _, _ -> OnDeviceScreenTranslator(models) }
    }
}

/** Where language packs come from. */
internal interface LanguagePacks {
    /** Installed directions, such as `de-en`. */
    val pairs: Set<String>

    fun open(pair: String): PackFiles
}

internal class AssetPacks(private val assets: AssetManager) : LanguagePacks {
    override val pairs: Set<String>
        get() = installed ?: synchronized(AssetPacks) {
            installed ?: scan().also { installed = it }
        }

    private fun scan(): Set<String> {
        val graphs = assets.list("$ROOT/graphs").orEmpty().toSet()
        if ("base-memory" !in graphs && "tiny" !in graphs) return emptySet()
        return assets.list(ROOT).orEmpty().filter { name ->
            PAIR.matches(name) && assets.list("$ROOT/$name").orEmpty().toSet().containsAll(FILES)
        }.toSet()
    }

    override fun open(pair: String): PackFiles {
        require(pair in pairs) { "no pack for $pair" }
        return PackFiles(
            model = map("$ROOT/$pair/model.bin"),
            vocabulary = map("$ROOT/$pair/vocab.spm"),
            shortlist = map("$ROOT/$pair/lex.bin"),
            graph = { name -> assets.open("$ROOT/graphs/$name").use { it.readBytes() } },
        )
    }

    /** Maps an uncompressed asset read-only; the mapping outlives the descriptor. */
    private fun map(path: String): ByteBuffer = assets.openFd(path).use { afd ->
        afd.createInputStream().use { stream -> stream.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.length) }
    }

    private companion object {
        const val ROOT = "translation"
        val PAIR = Regex("[a-z]{2,3}-[a-z]{2,3}")
        val FILES = setOf("model.bin", "vocab.spm", "lex.bin")

        @Volatile
        var installed: Set<String>? = null
    }
}

/** One loaded direction. */
internal interface Engine : AutoCloseable {
    fun translate(sentences: List<String>, checkCancelled: () -> Unit): List<String>
}

/**
 * Loaded directions shared by every overlay in the process, so reopening the assistant or changing a
 * language doesn't load a model again. Requests run one at a time on one background thread, the only
 * thread that touches the engines. Up to two directions stay loaded, enough for a pivot through English,
 * until no request has run for [idleMs] or [release] is called under memory pressure. Models hold no
 * screen text.
 */
internal class OnDeviceModels(
    val packs: LanguagePacks,
    private val engineFactory: (PackFiles) -> Engine = { files -> MarianEngine(MarianTranslator(OrtEnvironment.getEnvironment(), files, THREADS)) },
    private val executor: Executor = worker,
    private val schedule: (Runnable, Long) -> Future<*> = { task, ms -> worker.schedule(task, ms, TimeUnit.MILLISECONDS) },
    private val idleMs: Long = IDLE_MS,
) {
    private class MarianEngine(private val translator: MarianTranslator) : Engine {
        override fun translate(sentences: List<String>, checkCancelled: () -> Unit) = translator.translate(sentences, checkCancelled)
        override fun close() = translator.close()
    }

    private val engines = LinkedHashMap<String, Engine>(4, 0.75f, true)
    private var idleRelease: Future<*>? = null

    /** Runs [task] on the model thread, then restarts the idle countdown. */
    fun post(task: () -> Unit) = executor.execute {
        idleRelease?.cancel(false)
        try {
            task()
        } finally {
            idleRelease = if (engines.isEmpty()) null else schedule(Runnable(::releaseNow), idleMs)
        }
    }

    /** The loaded engine for [pair], loading it and releasing the least recently used one if needed. Model thread only. */
    fun engine(pair: String): Engine {
        engines[pair]?.let { return it }
        while (engines.size >= MAX_LOADED) engines.remove(engines.keys.first())?.close()
        return engineFactory(packs.open(pair)).also { engines[pair] = it }
    }

    /** Model thread only. */
    fun releaseNow() {
        if (engines.isEmpty()) return
        engines.values.forEach(Engine::close)
        engines.clear()
        Log.i(TAG, "released translation models")
    }

    /** Releases every loaded model once the running request, if any, finishes. Any thread. */
    fun release() = executor.execute(::releaseNow)

    private companion object {
        const val TAG = "SnipTranslate"
        const val MAX_LOADED = 2
        const val THREADS = 2
        const val IDLE_MS = 120_000L

        val worker: ScheduledExecutorService by lazy {
            Executors.newSingleThreadScheduledExecutor { task ->
                Thread({
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
                    task.run()
                }, "snip-translate").apply { isDaemon = true }
            }
        }
    }
}

/**
 * One overlay's translations on the shared [models]. A newer submission or [close] stops the running one at
 * its next decoding step, and its result is dropped. Closing leaves the models loaded for the next overlay.
 */
internal class OnDeviceScreenTranslator(
    private val models: OnDeviceModels,
    private val deliver: (Runnable) -> Unit = Handler(Looper.getMainLooper())::post,
) : ScreenTranslator {
    private val packs get() = models.packs
    private val generation = AtomicInteger()

    @Volatile
    private var closed = false

    override fun submit(request: TranslationRequest, callback: (TranslationResult) -> Unit) {
        if (closed) return
        val ticket = generation.incrementAndGet()
        models.post {
            val check = { if (closed || generation.get() != ticket) MarianTranslator.cancelled() }
            val result = try {
                check()
                translate(request, check)
            } catch (_: CancellationException) {
                return@post
            } catch (failure: Exception) {
                Log.w(TAG, "translation failed: ${failure.javaClass.simpleName}")
                TranslationResult.Failed
            } catch (_: OutOfMemoryError) {
                models.releaseNow()
                TranslationResult.Failed
            }
            deliver(Runnable { if (!closed && generation.get() == ticket) callback(result) })
        }
    }

    /**
     * Translates each block from its own language. With an explicit source every block uses it. With Detect,
     * each block is guessed separately, so blocks already in the target language, or in a language no pack
     * covers, stay as they are while the rest of the screen translates.
     */
    private fun translate(request: TranslationRequest, check: () -> Unit): TranslationResult {
        val target = language(request.target)
        val texts = request.texts
        val detect = request.source == "auto"
        val sources: List<String?> = if (detect) {
            // The target is a candidate too, so its blocks are recognized and left alone even with only packs into it.
            SourceLanguageGuess.guessEach(texts, packs.pairs.map { it.substringBefore('-') }.toSet() + "en" + target)
        } else {
            List(texts.size) { language(request.source) }
        }
        val foreign = texts.indices.groupBy { sources[it] }.filterKeys { it != null && it != target }
        val routes = foreign.mapValues { (source, _) -> route(source!!, target) }
        if (foreign.isNotEmpty() && routes.values.all { it == null }) return TranslationResult.Failed
        val started = SystemClock.elapsedRealtime()
        val joiner = if (target in NO_SPACES) "" else " "
        val out = texts.toMutableList()
        var loadMs = 0L
        var sentenceCount = 0
        for ((source, indices) in foreign) {
            val route = routes.getValue(source) ?: continue
            val blocks = indices.map { SentenceSplitter.split(texts[it]) }
            var sentences = blocks.flatten()
            sentenceCount += sentences.size
            for (pair in route) {
                val loadStart = SystemClock.elapsedRealtime()
                val engine = models.engine(pair)
                loadMs += SystemClock.elapsedRealtime() - loadStart
                check()
                sentences = engine.translate(sentences, check)
            }
            var next = 0
            indices.forEachIndexed { k, index ->
                val translated = blocks[k].indices.map { sentences[next++] }
                out[index] = translated.joinToString(joiner).trim().ifEmpty { texts[index] }
            }
        }
        val translated = foreign.filterKeys { routes[it] != null }
        Log.i(TAG, "${translated.keys.joinToString { routes.getValue(it)!!.joinToString("+") }.ifEmpty { "nothing to translate" }}: " +
            "$sentenceCount sentences in ${translated.values.sumOf { it.size }} of ${texts.size} blocks, " +
            "${SystemClock.elapsedRealtime() - started} ms (loading $loadMs ms)")
        val detected = translated.maxByOrNull { it.value.size }?.key
            ?: sources.filter { it != null && it != SourceLanguageGuess.UNKNOWN }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        // Reported as the app's language tag, such as zh-CN for the zh pack, for the language bar to name.
        return TranslationResult.Success(out, detected?.let { code -> TRANSLATION_LANGUAGES.firstOrNull { language(it) == code } })
    }

    /** The packs that translate [source] to [target]: directly, or through English. */
    private fun route(source: String, target: String): List<String>? {
        val installed = packs.pairs
        if ("$source-$target" in installed) return listOf("$source-$target")
        if (source != "en" && target != "en" && "$source-en" in installed && "en-$target" in installed) {
            return listOf("$source-en", "en-$target")
        }
        return null
    }

    /** Stops this overlay's work; the models stay loaded. */
    override fun close() {
        closed = true
        generation.incrementAndGet()
    }

    companion object {
        private const val TAG = "SnipTranslate"
        private val NO_SPACES = setOf("ja", "zh", "th", "lo", "km", "my")

        /** A pack's language code for a request's language, such as `zh` for `zh-CN`. */
        fun language(code: String) = code.substringBefore('-').lowercase(Locale.ROOT)
    }
}
