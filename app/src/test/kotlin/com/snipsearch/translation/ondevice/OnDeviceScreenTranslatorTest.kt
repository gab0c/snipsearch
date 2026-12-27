package com.snipsearch.translation.ondevice

import com.snipsearch.search.TRANSLATION_LANGUAGES
import com.snipsearch.search.TranslationRequest
import com.snipsearch.search.TranslationResult
import com.snipsearch.translation.packs.PackCatalog
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class OnDeviceScreenTranslatorTest {
    /** Runs queued tasks only when asked, so tests control the order of submissions and work. */
    private class ManualExecutor : AbstractExecutorService() {
        val queue = ArrayDeque<Runnable>()
        var shut = false
        override fun execute(command: Runnable) { queue += command }
        fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
        override fun shutdown() { shut = true }
        override fun shutdownNow(): MutableList<Runnable> = queue.toMutableList().also { shut = true; queue.clear() }
        override fun isShutdown() = shut
        override fun isTerminated() = shut && queue.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    private class Packs(override val pairs: Set<String>) : LanguagePacks {
        val opened = mutableListOf<String>()
        override fun open(pair: String): PackFiles {
            opened += pair
            return PackFiles(ByteBuffer.allocate(0), ByteBuffer.allocate(0), ByteBuffer.allocate(0)) { ByteArray(0) }
        }
    }

    private inner class FakeEngine(val pair: String) : Engine {
        var closed = false
        override fun translate(sentences: List<String>, checkCancelled: () -> Unit): List<String> {
            calls += pair to sentences
            beforeTranslate(checkCancelled)
            return sentences.map { "$pair[$it]" }
        }
        override fun close() { closed = true }
    }

    private val calls = mutableListOf<Pair<String, List<String>>>()
    private val engines = mutableListOf<FakeEngine>()
    private var beforeTranslate: (() -> Unit) -> Unit = {}
    private val executor = ManualExecutor()
    private val results = mutableListOf<TranslationResult>()

    /** Idle releases scheduled by the models, run only when a test asks. */
    private val idle = mutableListOf<FutureTask<Unit>>()

    private fun models(vararg pairs: String, failing: Boolean = false, factory: ((Packs) -> Engine)? = null): OnDeviceModels {
        val packs = Packs(pairs.toSet())
        return OnDeviceModels(
            packs = packs,
            engineFactory = {
                when {
                    failing -> throw IllegalArgumentException("bad pack")
                    factory != null -> factory(packs)
                    else -> FakeEngine(packs.opened.last()).also(engines::add)
                }
            },
            executor = executor,
            schedule = { task, _ -> FutureTask(task, Unit).also(idle::add) },
        )
    }

    private fun translator(vararg pairs: String, failing: Boolean = false): Pair<OnDeviceScreenTranslator, Packs> {
        val models = models(*pairs, failing = failing)
        return OnDeviceScreenTranslator(models, deliver = Runnable::run) to models.packs as Packs
    }

    private fun OnDeviceScreenTranslator.translate(source: String, target: String, vararg texts: String) {
        submit(TranslationRequest(texts.toList(), source, target)) { results += it }
        executor.runAll()
    }

    @Test
    fun translatesEverySentenceOfTheScreenInOneCallAndRejoinsBlocks() {
        val (translator, _) = translator("de-en")
        translator.translate("de", "en", "Hallo. Wie geht's?", "Einstellungen")
        assertEquals(listOf("de-en" to listOf("Hallo.", "Wie geht's?", "Einstellungen")), calls)
        assertEquals(TranslationResult.Success(listOf("de-en[Hallo.] de-en[Wie geht's?]", "de-en[Einstellungen]"), mapOf("de" to 2)), results.single())
    }

    @Test
    fun normalizesEligibleAllCapsPhrasesOnlyOnModelInputAndPreservesBlockMapping() {
        val (translator, _) = translator("es-en")
        translator.translate(
            "auto",
            "en",
            "• 没关系 (MÉI GUĀN XI) – NO HAY PROBLEMA",
            "HASTA LUEGO",
            "CONTROLES DE IA",
            "NASA",
            "ERROR_CODE_404",
        )
        assertEquals(
            listOf(
                "es-en" to listOf(
                    "• 没关系 (MÉI GUĀN XI) – No hay problema",
                    "Hasta luego",
                    "Controles de IA",
                    "NASA",
                    "ERROR_CODE_404",
                ),
            ),
            calls,
        )
        val success = results.single() as TranslationResult.Success
        assertEquals("es", success.detectedSource)
        assertEquals(5, success.texts.size)
        assertEquals("es-en[Hasta luego]", success.texts[1])
        assertEquals("es-en[NASA]", success.texts[3])
    }

    @Test
    fun namesALanguageWithTooLittleTextWithoutOfferingItsDownload() {
        val page = listOf("The weekend walking club", "Which trail should we take?", "认真你就输了")
        translator().first.translate("auto", "en", *page.toTypedArray())
        assertEquals(TranslationResult.Success(page, mapOf("zh-CN" to 1)), results.removeLast())
        // Choosing the language is a clear request.
        translator().first.translate("zh-CN", "en", *page.toTypedArray())
        assertEquals(setOf("zh-CN"), (results.removeLast() as TranslationResult.Success).missing)
    }

    @Test
    fun putsTheSourcesNumbersBackAfterTheModelChangesADigit() {
        val models = models("ja-en") {
            object : Engine {
                override fun translate(sentences: List<String>, checkCancelled: () -> Unit) = sentences.map { "The highest point is 37766.12 m." }
                override fun close() = Unit
            }
        }
        OnDeviceScreenTranslator(models, Runnable::run).translate("ja", "en", "最高地点は3776.12 mです。")
        assertEquals(listOf("The highest point is 3776.12 m."), (results.single() as TranslationResult.Success).texts)
    }

    @Test
    fun keepsOriginalTextWhenAnAllCapsBlockTranslatesToNothing() {
        val models = models("es-en") {
            object : Engine {
                override fun translate(sentences: List<String>, checkCancelled: () -> Unit) = sentences.map { "" }
                override fun close() = Unit
            }
        }
        OnDeviceScreenTranslator(models, Runnable::run).translate("es", "en", "HASTA LUEGO")
        assertEquals(listOf("HASTA LUEGO"), (results.single() as TranslationResult.Success).texts)
    }

    @Test
    fun pivotsThroughEnglishAndJoinsWithoutSpacesForJapanese() {
        val (translator, packs) = translator("ru-en", "en-ja")
        translator.translate("ru", "ja", "Привет. Пока.")
        assertEquals(listOf("ru-en", "en-ja"), packs.opened)
        assertEquals(listOf("en-ja[ru-en[Привет.]]en-ja[ru-en[Пока.]]"), (results.single() as TranslationResult.Success).texts)
    }

    @Test
    fun detectsTheSourceForAutoAndReportsIt() {
        val (translator, _) = translator("de-en", "ru-en")
        translator.translate("auto", "en", "Настройки приватности")
        assertEquals("ru", (results.single() as TranslationResult.Success).detectedSource)
    }

    @Test
    fun detectTranslatesOnlyTheBlocksInAnotherLanguage() {
        val (translator, packs) = translator("zh-en", "de-en")
        translator.translate("auto", "en", "Top songs", "认真你就输了", "Play all", "你怎么知道", "Das ist nicht die richtige Größe")
        assertEquals(
            TranslationResult.Success(listOf("Top songs", "zh-en[认真你就输了]", "Play all", "zh-en[你怎么知道]", "de-en[Das ist nicht die richtige Größe]"), mapOf("zh-CN" to 2, "de" to 1)),
            results.single(),
        )
        assertEquals(listOf("zh-en" to listOf("认真你就输了", "你怎么知道"), "de-en" to listOf("Das ist nicht die richtige Größe")), calls)
        assertEquals(listOf("zh-en", "de-en"), packs.opened)
    }

    @Test
    fun detectLeavesTargetLanguageBlocksAloneWithOnlyAPackIntoIt() {
        val (translator, _) = translator("en-tr")
        translator.translate("auto", "tr", "Bu ayar için bir hesap gerekli", "Settings and privacy")
        assertEquals(TranslationResult.Success(listOf("Bu ayar için bir hesap gerekli", "en-tr[Settings and privacy]"), mapOf("en" to 1)), results.single())
    }

    @Test
    fun detectNamesMissingLanguagesEvenWhenOtherBlocksTranslate() {
        translator("zh-en").first.translate("auto", "en", "Настройки приватности и безопасности", "认真你就输了")
        val partial = results.removeLast() as TranslationResult.Success
        assertEquals(listOf("Настройки приватности и безопасности", "zh-en[认真你就输了]"), partial.texts)
        assertEquals(setOf("ru"), partial.missing)
        translator("de-en").first.translate("auto", "en", "认真你就输了你怎么会不知道")
        assertEquals(setOf("zh-CN"), (results.removeLast() as TranslationResult.Success).missing)
    }

    @Test
    fun browserAddressesDoNotOfferPacksOrInfluenceNearbyLabels() {
        val (translator, _) = translator()
        val blocks = listOf("ja.wikipedia.org/wiki/富士山", "https://ja.wikipedia.org", "Menu", "富士山は日本の山です")
        translator.translate("auto", "en", *blocks.toTypedArray())
        assertEquals(TranslationResult.Success(blocks, mapOf("ja" to 1), setOf("ja")), results.removeLast())

        translator.translate("auto", "en", "www.books.com.tw", "Menu", "這個網頁無法開啟，請稍後再試")
        assertEquals(setOf("zh-TW"), (results.removeLast() as TranslationResult.Success).missing)
        translator.translate("auto", "en", "www.aftonbladet.se", "Sidan är inte tillgänglig, men du kan försöka igen")
        assertEquals(setOf("sv"), (results.removeLast() as TranslationResult.Success).missing)
        translator.translate("auto", "en", "ja.wikipedia.org", "See on väga ilus ja hea koht, kuid see on kaugel")
        assertEquals(setOf("et"), (results.removeLast() as TranslationResult.Success).missing)
    }

    @Test
    fun missingOnlyReportsCataloguedDownloadableLanguages() {
        assertFalse("ga" in PackCatalog.languages)
        translator("de-en").first.translate("auto", "en", "Tá sé go maith")
        val reply = results.removeLast() as TranslationResult.Success
        assertFalse("ga" in reply.missing)
        assertTrue(reply.missing.all { OnDeviceScreenTranslator.language(it) in PackCatalog.languages })
    }

    @Test
    fun shortForeignCommentsTakePriorityOverEnglishControlsAndMissingPacksStayLocal() {
        val (translator, _) = translator("fr-en", "es-en")
        translator.translate("auto", "en", "Community", "The weekend walking club", "Which trail should we take?",
            "We have two hours before the rain.", "Comments", "La vue sur le lac est magnifique.", "Reply",
            "El camino es muy bonito.", "Reply", "Der Weg ist kurz und schön.")
        val reply = results.single() as TranslationResult.Success
        assertEquals(mapOf("fr" to 1, "es" to 1, "de" to 1), reply.sources)
        assertEquals(setOf("de"), reply.missing)
        assertEquals("Comments", reply.texts[4])
        assertTrue(reply.texts[5].startsWith("fr-en["))
        assertTrue(reply.texts[7].startsWith("es-en["))
    }

    @Test
    fun returnsTheTextUnchangedWhenSourceAndTargetMatch() {
        val (translator, packs) = translator("de-en")
        translator.translate("auto", "en", "The settings are not available for this account")
        assertEquals(TranslationResult.Success(listOf("The settings are not available for this account")), results.removeLast())
        assertTrue(packs.opened.isEmpty())
        translator.translate("auto", "en", "No results", "I agree")
        assertEquals(TranslationResult.Success(listOf("No results", "I agree")), results.removeLast())
        assertTrue(packs.opened.isEmpty())
    }

    @Test
    fun failsWhenNoPackCoversTheDirectionOrAPackIsBroken() {
        translator("de-en").first.translate("de", "fr", "Hallo")
        assertEquals(setOf("fr"), (results.removeLast() as TranslationResult.Success).missing)
        translator("de-en", failing = true).first.translate("de", "en", "Hallo")
        assertEquals(TranslationResult.Failed, results.removeLast())
    }

    @Test
    fun keepsTheOriginalForABlockThatTranslatesToNothing() {
        val models = models("de-en") { object : Engine {
            override fun translate(sentences: List<String>, checkCancelled: () -> Unit) = sentences.map { "" }
            override fun close() = Unit
        } }
        OnDeviceScreenTranslator(models, Runnable::run).translate("de", "en", "Hallo")
        assertEquals(listOf("Hallo"), (results.single() as TranslationResult.Success).texts)
    }

    @Test
    fun aNewerSubmissionStopsTheRunningOneAndOnlyTheNewestIsDelivered() {
        val (translator, _) = translator("de-en")
        var resubmitted = false
        beforeTranslate = { check ->
            if (!resubmitted) {
                resubmitted = true
                translator.submit(TranslationRequest(listOf("Neu"), "de", "en")) { results += it }
                check()  // the first request is now stale
            }
        }
        translator.translate("de", "en", "Alt")
        assertEquals(listOf("de-en[Neu]"), results.map { (it as TranslationResult.Success).texts.single() })
    }

    @Test
    fun overlaysShareLoadedDirectionsUntilIdleAndClosingOnlyDropsLateResults() {
        val models = models("de-en", "ru-en", "en-de")
        val packs = models.packs as Packs
        val first = OnDeviceScreenTranslator(models, Runnable::run)
        first.translate("de", "en", "Eins")
        first.translate("de", "en", "Zwei")
        assertEquals(listOf("de-en"), packs.opened)
        first.translate("ru", "de", "Три")  // needs two more: the oldest is released
        assertEquals(listOf("de-en", "ru-en", "en-de"), packs.opened)
        assertTrue(engines[0].closed)
        first.submit(TranslationRequest(listOf("Vier"), "de", "en")) { results += it }
        first.close()
        executor.runAll()
        assertEquals(3, results.size)
        first.translate("de", "en", "Fünf")
        assertEquals(3, results.size)

        // The next overlay reuses what is loaded, and each request restarts the idle countdown.
        assertFalse(engines[1].closed || engines[2].closed)
        val second = OnDeviceScreenTranslator(models, Runnable::run)
        second.translate("ru", "de", "Шесть")
        assertEquals(3, packs.opened.size)
        assertEquals(4, results.size)
        idle.dropLast(1).forEach(FutureTask<Unit>::run)
        assertTrue(idle.dropLast(1).all { it.isCancelled })
        assertFalse(engines[1].closed)
        idle.last().run()
        executor.runAll()
        assertTrue(engines.all { it.closed })
        second.translate("ru", "en", "Семь")
        assertEquals(listOf("de-en", "ru-en", "en-de", "ru-en"), packs.opened)
    }

    @Test
    fun releaseUnderMemoryPressureClosesEveryModel() {
        val models = models("de-en")
        OnDeviceScreenTranslator(models, Runnable::run).translate("de", "en", "Eins")
        models.release()
        executor.runAll()
        assertTrue(engines.single().closed)
    }

    @Test
    fun providerKeepsAllDownloadableLanguagesAndTheSavedTargetAfterTheFirstInstall() {
        val downloadable = TRANSLATION_LANGUAGES.filter { it != "ga" }
        for (packs in listOf(models(), models("ja-en", "en-ja"))) {
            val provider = OnDeviceTranslation.provider(packs)
            assertEquals(downloadable, provider.sources)
            assertEquals(downloadable, provider.targets)
            assertEquals("fr", provider.target("fr"))
            assertFalse(provider.remote)
        }
    }

    @Test
    fun namesEveryLanguageAScreenNeedsMostUsedFirst() {
        translator().first.translate("auto", "fr", "Настройки приватности и безопасности", "設定を開いてください", "もう一度お試しください")
        val reply = results.removeLast() as TranslationResult.Success
        assertEquals(listOf("ja", "fr", "ru"), reply.missing.toList())
        assertEquals(listOf("Настройки приватности и безопасности", "設定を開いてください", "もう一度お試しください"), reply.texts)
        translator("ja-en", "en-ja").first.translate("auto", "fr", "設定を開いてください")
        assertEquals(setOf("fr"), (results.removeLast() as TranslationResult.Success).missing)
    }

    @Test
    fun namesALanguageCloseToAnInstalledOneInsteadOfMistranslatingIt() {
        translator("ru-en", "en-ru").first.translate("auto", "en", "Налаштування приватності")
        assertEquals(setOf("uk"), (results.removeLast() as TranslationResult.Success).missing)
        translator("ru-en", "en-ru").first.translate("auto", "en", "Акаунт")
        assertTrue((results.removeLast() as TranslationResult.Success).missing.isEmpty())
    }

    @Test
    fun packageStaysOffTheNetworkAndOutOfStorage() {
        val root = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.isDirectory }
        val sources = root.resolve("com/snipsearch/translation/ondevice").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(sources.size >= 5)
        val forbidden = listOf(
            "HttpsURLConnection", "HttpURLConnection", "openConnection", "java.net", "Socket", "WebView",
            "FileOutputStream", "RandomAccessFile", "filesDir", "cacheDir", "SharedPreferences", "openFileOutput",
        )
        for (source in sources) {
            val text = source.readText()
            for (token in forbidden) assertFalse("${source.name} uses $token", text.contains(token))
        }
    }
}
