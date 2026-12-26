package com.snipsearch.translation.ondevice

import ai.onnxruntime.OrtEnvironment
import android.content.ComponentCallbacks2
import android.content.Context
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
import com.snipsearch.translation.packs.PackCatalog
import com.snipsearch.translation.packs.PackDownloader
import com.snipsearch.translation.packs.PackDownloads
import com.snipsearch.translation.packs.PackStore
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Translation on the phone with Firefox Translations models. Languages download only after a tap on
 * Download, in Settings or in the language bar (see `translation.packs`). Screen text never leaves the
 * process and nothing about it is written to storage.
 */
internal object OnDeviceTranslation {
    const val PROVIDER_ID = "on-device"
    val PROVIDER_NAME = R.string.translate_on_device

    private class Shared(val models: OnDeviceModels, val downloads: PackDownloads)

    @Volatile
    private var shared: Shared? = null

    /** Keep all downloadable languages selectable while packs arrive, including the saved target. */
    fun provider(context: Context): TranslationProvider = provider(setup(context).models)

    /** Language downloads, shared by every screen in the process. */
    fun downloads(context: Context): PackDownloads = setup(context).downloads

    private fun setup(context: Context) = shared ?: synchronized(this) {
        shared ?: run {
            val app = context.applicationContext
            val store = PackStore.forApp(app)
            val models = OnDeviceModels(store)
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
            val downloads = PackDownloads(
                store, PackDownloader(),
                Executors.newSingleThreadExecutor { task -> Thread(task, "snip-packs").apply { isDaemon = true } },
                Handler(Looper.getMainLooper())::post,
                installedChanged = models::release,
            )
            Shared(models, downloads).also { shared = it }
        }
    }

    internal fun provider(models: OnDeviceModels): TranslationProvider {
        val pairs = PackCatalog.directions.map { it.pair }
        val targets = pairs.map { it.substringAfter('-') }.toSet()
        val sources = pairs.map { it.substringBefore('-') }.toSet() + if (targets.any { it != "en" }) setOf("en") else emptySet()
        fun offered(codes: Set<String>) = TRANSLATION_LANGUAGES.filter { OnDeviceScreenTranslator.language(it) in codes }
        return TranslationProvider(
            PROVIDER_ID, PROVIDER_NAME, remote = false,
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
        // A browser address like ja.wikipedia.org gives "ja" a vote for Estonian.
        // Ignore standalone links in Detect, preserving the original text and block positions.
        val detectionTexts = if (!detect) texts else texts.map { text ->
            if (WEB_ADDRESS.matches(text.trim())) "" else text
        }
        val detection = if (detect) {
            // The target is a candidate too, so its blocks are recognized and left alone even with only packs into it.
            val available = packs.pairs.map { it.substringBefore('-') }.toSet() + "en" + target
            // Include uninstalled languages so the overlay can offer their download.
            val chinese = setOf("zh", "zh_hant")
            val catalogued = PackCatalog.languages.keys + "en"
            val candidates = TRANSLATION_LANGUAGES.map(::language).filter {
                it in catalogued && when (it) {
                    in chinese -> it in available || available.none(chinese::contains)
                    else -> true
                }
            }
            SourceLanguageGuess.detect(detectionTexts, candidates, installed = available - "en" - target, target)
        } else {
            val chosen = language(request.source)
            SourceLanguageGuess.Detection(List(texts.size) { chosen }, offers = setOf(chosen))
        }
        val sources = detection.languages
        fun tag(code: String) = TRANSLATION_LANGUAGES.first { language(it) == code }
        // The language with the most blocks first, so its download is offered first.
        val foreign = texts.indices.filter { sources[it] != null && sources[it] != target && sources[it] != SourceLanguageGuess.UNKNOWN }
            .groupBy { requireNotNull(sources[it]) }.entries.sortedByDescending { it.value.size }
        val missing = linkedSetOf<String>()
        val unknown = sources.indices.any { sources[it] == SourceLanguageGuess.UNKNOWN || sources[it] == null && detectionTexts[it].any(Char::isLetter) }
        val started = SystemClock.elapsedRealtime()
        val joiner = if (target in NO_SPACES) "" else " "
        val out = texts.toMutableList()
        var loadMs = 0L
        var sentenceCount = 0
        languages@ for ((source, indices) in foreign) {
            val route = route(source, target)
            if (route == null) {
                if (source !in detection.offers) continue  // named, but too little text to ask for a download
                if (source != "en" && "$source-en" !in packs.pairs) missing += tag(source)
                if (target != "en" && "en-$target" !in packs.pairs) missing += tag(target)
                continue
            }
            val blocks = indices.map { SentenceSplitter.split(texts[it], source) }
            var sentences = blocks.flatten().map { UppercaseNormalizer.normalize(it, source) }
            sentenceCount += sentences.size
            for (pair in route) {
                val loadStart = SystemClock.elapsedRealtime()
                val engine = try {
                    models.engine(pair)
                } catch (failure: java.io.IOException) {
                    // Verification removes a damaged direction. Keep translating other languages.
                    if (pair in packs.pairs) throw failure
                    missing += tag(if (pair.startsWith("en-")) target else source)
                    continue@languages
                }
                loadMs += SystemClock.elapsedRealtime() - loadStart
                check()
                sentences = engine.translate(sentences, check)
            }
            var next = 0
            indices.forEachIndexed { k, index ->
                val translated = blocks[k].map { TranslatedNumbers.restore(it, sentences[next++], source, target) }
                out[index] = translated.joinToString(joiner).trim().ifEmpty { texts[index] }
            }
        }
        Log.i(TAG, "$sentenceCount sentences in ${texts.size} blocks, " +
            "${SystemClock.elapsedRealtime() - started} ms (loading $loadMs ms)")
        return TranslationResult.Success(out, foreign.map { (code, indices) -> tag(code) to indices.size }.toMap(), missing, unknown)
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
        // Browsers omit the scheme. Include country domains beyond the link chip's suffix list.
        private val WEB_ADDRESS = Regex(
            """(?i)(?:https?://)?(?:[a-z0-9][a-z0-9-]{0,62}\.){1,127}[a-z]{2,63}(?::[0-9]{1,5})?(?:[/?#]\S*)?""",
        )
        private val NO_SPACES = setOf("ja", "zh", "zh_hant", "th", "lo", "km", "my")

        /**
         * A pack's language code for a request's language, such as `zh` for `zh-CN`. Packs use Mozilla's codes
         * without a hyphen, so a direction always reads `from-to`: `zh` is Simplified Chinese and `zh_hant`
         * Traditional.
         */
        fun language(code: String) = when (code) {
            "zh-TW" -> "zh_hant"
            else -> code.substringBefore('-').lowercase(Locale.ROOT)
        }
    }
}
