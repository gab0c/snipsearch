package com.snipsearch.translation.ondevice

import java.io.File
import com.snipsearch.translation.packs.PackCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSegmentationTest {
    @Test
    fun splitsSentencesAtTerminatorsFollowedByASentenceStart() {
        assertEquals(
            listOf("Open settings.", "Choose a language!", "Done?", "Yes."),
            SentenceSplitter.split("Open settings.  Choose a language! Done? Yes."),
        )
        assertEquals(listOf("„Fertig.“", "Weiter geht's."), SentenceSplitter.split("„Fertig.“ Weiter geht's."))
        assertEquals(listOf("Version 2.", "3 changes ahead…", "Really."), SentenceSplitter.split("Version 2. 3 changes ahead… Really."))
    }

    @Test
    fun keepsAbbreviationsInitialsDecimalsAndLowercaseContinuations() {
        assertEquals(listOf("Dr. Smith met J. R. Doe, e.g. at 3.14 p.m. today."), SentenceSplitter.split("Dr. Smith met J. R. Doe, e.g. at 3.14 p.m. today."))
        assertEquals(listOf("Das ist z.B. gut."), SentenceSplitter.split("Das ist z.B. gut."))
        assertEquals(listOf("Wait... and then"), SentenceSplitter.split("Wait... and then"))
    }

    @Test
    fun preservesOrdinalsDatesNumberedItemsAndEuropeanAbbreviations() {
        assertEquals(listOf("Am 12. Mai 1897 wurde die Brücke eröffnet."), SentenceSplitter.split("Am 12. Mai 1897 wurde die Brücke eröffnet.", "de"))
        assertEquals(listOf("Im 19. Jahrhundert wuchs die Stadt schnell."), SentenceSplitter.split("Im 19. Jahrhundert wuchs die Stadt schnell.", "de"))
        assertEquals(listOf("Der 1. Platz geht an Berlin."), SentenceSplitter.split("Der 1. Platz geht an Berlin.", "de"))
        assertEquals(listOf("1. Öffnen Sie die Einstellungen."), SentenceSplitter.split("1. Öffnen Sie die Einstellungen.", "de"))
        assertEquals(listOf("12. Mai 1897: Eröffnung der Brücke."), SentenceSplitter.split("12. Mai 1897: Eröffnung der Brücke.", "de"))
        assertEquals(listOf("Rund 2,5 Mio. Euro wurden investiert."), SentenceSplitter.split("Rund 2,5 Mio. Euro wurden investiert.", "de"))
        assertEquals(listOf("Art. 5 Abs. 2 regelt die Ausnahme."), SentenceSplitter.split("Art. 5 Abs. 2 regelt die Ausnahme.", "de"))
        // Real sentence ends after a 4-digit year or non-ordinal number still split.
        assertEquals(
            listOf("Das Gebäude entstand 1897.", "Danach wurde es erweitert."),
            SentenceSplitter.split("Das Gebäude entstand 1897. Danach wurde es erweitert.", "de"),
        )
        assertEquals(
            listOf("Sie erreichte Platz 2.", "Danach feierte sie."),
            SentenceSplitter.split("Sie erreichte Platz 2. Danach feierte sie.", "de"),
        )
    }

    @Test
    fun appliesAbbreviationsAndOrdinalsOnlyInTheirLanguage() {
        // English words that are German abbreviations still end English sentences.
        assertEquals(listOf("Never mind.", "Let's go."), SentenceSplitter.split("Never mind. Let's go.", "en"))
        assertEquals(listOf("Open a new tab.", "Then tap OK."), SentenceSplitter.split("Open a new tab. Then tap OK.", "en"))
        assertEquals(listOf("That is art.", "It sells."), SentenceSplitter.split("That is art. It sells."))
        assertEquals(listOf("Il est à l'est.", "Puis à droite."), SentenceSplitter.split("Il est à l'est. Puis à droite.", "fr"))
        assertEquals(listOf("The release is due Jan. 5 next year."), SentenceSplitter.split("The release is due Jan. 5 next year.", "en"))
        assertEquals(listOf("Das kostet mind. 5 Euro."), SentenceSplitter.split("Das kostet mind. 5 Euro.", "de"))
        // A time is not an ordinal, and a three-digit ordinal still is.
        assertEquals(
            listOf("Die Sitzung beginnt um 8.", "Danach gehen wir."),
            SentenceSplitter.split("Die Sitzung beginnt um 8. Danach gehen wir.", "de"),
        )
        assertEquals(listOf("Am 100. Jahrestag wurde gefeiert."), SentenceSplitter.split("Am 100. Jahrestag wurde gefeiert.", "de"))
        assertEquals(listOf("Ab 2. Quartal gelten neue Preise."), SentenceSplitter.split("Ab 2. Quartal gelten neue Preise.", "de"))
        // German ordinal rules don't apply to other languages; list numbers apply to all.
        assertEquals(listOf("We met in the den 5.", "Then we left."), SentenceSplitter.split("We met in the den 5. Then we left.", "en"))
        assertEquals(listOf("2. Download the pack."), SentenceSplitter.split("2. Download the pack.", "en"))
    }

    @Test
    fun splitsCjkWithoutSpaces() {
        assertEquals(listOf("今日は晴れ。", "「行こう！」", "はい"), SentenceSplitter.split("今日は晴れ。「行こう！」はい"))
        assertEquals(listOf("Hello.", "你好。", "Done."), SentenceSplitter.split("Hello. 你好。Done."))
        assertEquals(
            listOf("• 没关系 (MÉI GUĀN XI) – NO HAY PROBLEMA"),
            SentenceSplitter.split("• 没关系 (MÉI GUĀN XI) – NO HAY PROBLEMA"),
        )
    }

    @Test
    fun normalizesMultiWordAllCapsPhrasesWithLocaleAwareness() {
        assertEquals("Hasta luego", UppercaseNormalizer.normalize("HASTA LUEGO", "es"))
        assertEquals("No hay problema", UppercaseNormalizer.normalize("NO HAY PROBLEMA", "es"))
        assertEquals("¡Buena suerte!", UppercaseNormalizer.normalize("¡BUENA SUERTE!", "es"))
        assertEquals("¿Cuánto cuesta?", UppercaseNormalizer.normalize("¿CUÁNTO CUESTA?", "es"))
        assertEquals("Du fehlst mir.", UppercaseNormalizer.normalize("DU FEHLST MIR.", "de"))
        assertEquals("Bis später", UppercaseNormalizer.normalize("BIS SPÄTER", "de"))
        assertEquals("Ajouter un marque-page", UppercaseNormalizer.normalize("AJOUTER UN MARQUE-PAGE", "fr"))
        assertEquals("À plus tard", UppercaseNormalizer.normalize("À PLUS TARD", "fr"))
        assertEquals("Aggiungi segnalibro", UppercaseNormalizer.normalize("AGGIUNGI SEGNALIBRO", "it"))
        assertEquals("A dopo", UppercaseNormalizer.normalize("A DOPO", "it"))
        assertEquals("Ai bambini", UppercaseNormalizer.normalize("AI BAMBINI", "it"))
        assertEquals("До встречи", UppercaseNormalizer.normalize("ДО ВСТРЕЧИ", "ru"))
        assertEquals("Без проблем", UppercaseNormalizer.normalize("БЕЗ ПРОБЛЕМ", "ru"))
        // Locale-specific casing: Turkish dotted/dotless I, Greek final sigma, English pronoun I.
        assertEquals("İstanbul çok güzel", UppercaseNormalizer.normalize("İSTANBUL ÇOK GÜZEL", "tr"))
        assertEquals("Işık ve su", UppercaseNormalizer.normalize("IŞIK VE SU", "tr"))
        assertEquals("Καλημερα σας", UppercaseNormalizer.normalize("ΚΑΛΗΜΕΡΑ ΣΑΣ", "el"))
        assertEquals("Do I need this?", UppercaseNormalizer.normalize("DO I NEED THIS?", "en"))
        assertEquals("I'm sorry", UppercaseNormalizer.normalize("I'M SORRY", "en"))
        // Mixed-script phrasebook lines keep CJK and parenthesized pinyin intact while normalizing the Spanish phrase.
        assertEquals(
            "• 没关系 (MÉI GUĀN XI) – No hay problema",
            UppercaseNormalizer.normalize("• 没关系 (MÉI GUĀN XI) – NO HAY PROBLEMA", "es"),
        )
        assertEquals(
            "• 没关系 (MÉI GUĀN XI) - No hay problema",
            UppercaseNormalizer.normalize("• 没关系 (MÉI GUĀN XI) - NO HAY PROBLEMA", "es"),
        )
        assertEquals(
            "• 再见 (ZÀI JIÀN) – Hasta luego",
            UppercaseNormalizer.normalize("• 再见 (ZÀI JIÀN) – HASTA LUEGO", "es"),
        )
        assertEquals(
            "•再见(ZÀI JIÀN)- Hasta luego",
            UppercaseNormalizer.normalize("•再见(ZÀI JIÀN)- HASTA LUEGO", "es"),
        )
        assertEquals(
            "• 谢谢 (XIÈ XIE) – GRACIAS",
            UppercaseNormalizer.normalize("• 谢谢 (XIÈ XIE) – GRACIAS", "es"),
        )
    }

    @Test
    fun keepsOptionsAndVowellessWordsAndComposesBeforeCasing() {
        assertEquals("Run curl -X post now", UppercaseNormalizer.normalize("RUN CURL -X POST NOW", "en"))
        assertEquals("Use --VERBOSE for details", UppercaseNormalizer.normalize("USE --VERBOSE FOR DETAILS", "en"))
        assertEquals("Run curl \"-X\" post now", UppercaseNormalizer.normalize("RUN CURL \"-X\" POST NOW", "en"))
        assertEquals("Jetzt curl „-X“ ausführen", UppercaseNormalizer.normalize("JETZT CURL „-X“ AUSFÜHREN", "de"))
        assertEquals("Check \$PATH before installing", UppercaseNormalizer.normalize("CHECK \$PATH BEFORE INSTALLING", "en"))
        // A decomposed accent still counts as a word; a protected token keeps its exact original form.
        assertEquals("Say h\u00e9llo now", UppercaseNormalizer.normalize("SAY HE\u0301LLO NOW", "en"))
        assertEquals("Open /TMP/CAFE\u0301.TXT now please", UppercaseNormalizer.normalize("OPEN /TMP/CAFE\u0301.TXT NOW PLEASE", "en"))
        assertEquals("Vérifiez CAFE\u0301.TXT demain", UppercaseNormalizer.normalize("VE\u0301RIFIEZ CAFE\u0301.TXT DEMAIN", "fr"))
        // Czech and Croatian words without vowels are words, not acronyms.
        assertEquals("Velký vlk", UppercaseNormalizer.normalize("VELKÝ VLK", "cs"))
        assertEquals("Na trgu je PDF", UppercaseNormalizer.normalize("NA TRGU JE PDF", "hr"))
        // A decomposed dotted capital I lowercases to Turkish "i".
        assertEquals("Bu iş çok önemli", UppercaseNormalizer.normalize("BU I\u0307Ş ÇOK ÖNEMLİ", "tr"))
        // Nothing to normalize: the input comes back unchanged, even decomposed.
        assertEquals("I\u0307Ş", UppercaseNormalizer.normalize("I\u0307Ş", "tr"))
    }

    @Test
    fun protectsAcronymsIdentifiersUrlsInitialsMixedCaseAndUncasedScripts() {
        // Standalone acronyms, names, single words, codes, initials and URLs stay unchanged.
        for ((text, lang) in listOf(
            "NASA" to "en", "NATO" to "de", "DNS" to "es", "HTTP" to "fr", "API" to "it",
            "USB-C" to "es", "KI-EINSTELLUNGEN" to "de", "COVID-19" to "en",
            "BERLIN" to "de", "MARIA" to "es", "WIRTSCHAFT" to "de",
            "J. R. DOE" to "en", "DR. SMITH" to "en", "PROF. WEBER" to "de",
            "ERROR_CODE_404" to "en", "SNIP_SEARCH_V2" to "en", "ABC-1234" to "es",
            "HTTPS://EXAMPLE.COM/PATH" to "en", "USER@EXAMPLE.COM" to "en",
            "HTTP 404" to "en", "ID 42" to "es", "УПРАВЛЕНИЕ ИИ" to "ru",
            "De nada" to "es", "Sincronización: ACTIVADA" to "es", "Controles de IA" to "es",
            "GitHub" to "en", "iOS" to "en",
            "你好" to "zh", "設定を開いてください" to "ja", "مرحبا" to "ar",
        )) {
            assertEquals("$lang: $text", text, UppercaseNormalizer.normalize(text, lang))
        }
        // Acronyms, URLs, identifiers and codes inside multi-word all-caps phrases stay uppercase.
        assertEquals("Controles de IA", UppercaseNormalizer.normalize("CONTROLES DE IA", "es"))
        assertEquals("Contrôles de l’IA", UppercaseNormalizer.normalize("CONTRÔLES DE L’IA", "fr"))
        assertEquals("Configuración de DNS y VPN", UppercaseNormalizer.normalize("CONFIGURACIÓN DE DNS Y VPN", "es"))
        assertEquals(
            "Utiliser le serveur de résolution DNS par défaut",
            UppercaseNormalizer.normalize("UTILISER LE SERVEUR DE RÉSOLUTION DNS PAR DÉFAUT", "fr"),
        )
        assertEquals("DNS-einstellungen öffnen", UppercaseNormalizer.normalize("DNS-EINSTELLUNGEN ÖFFNEN", "de"))
        assertEquals("Conectar cable USB-C", UppercaseNormalizer.normalize("CONECTAR CABLE USB-C", "es"))
        assertEquals("Conectar a WI-FI", UppercaseNormalizer.normalize("CONECTAR A WI-FI", "es"))
        assertEquals(
            "Ver HTTPS://EXAMPLE.COM/FOO ahora",
            UppercaseNormalizer.normalize("VER HTTPS://EXAMPLE.COM/FOO AHORA", "es"),
        )
        assertEquals(
            "Código ERROR_CODE_404 detectado",
            UppercaseNormalizer.normalize("CÓDIGO ERROR_CODE_404 DETECTADO", "es"),
        )
        assertEquals("Actualizar a UTF-8 hoy", UppercaseNormalizer.normalize("ACTUALIZAR A UTF-8 HOY", "es"))
    }

    @Test
    fun dropsBlankPieces() {
        assertEquals(emptyList<String>(), SentenceSplitter.split("   "))
        assertEquals(listOf("One."), SentenceSplitter.split("  One.  "))
    }

    @Test
    fun guessesTheSourceByScriptThenByFunctionWords() {
        val packs = setOf("de", "ru", "ja", "en")
        fun guess(text: String, candidates: Set<String> = packs) = SourceLanguageGuess.guessEach(listOf(text), candidates).single()
        assertEquals("ru", guess("Настройки приватности"))
        assertEquals("ja", guess("設定を開いてください"))
        assertEquals("de", guess("Die Einstellungen sind nicht verfügbar und das ist gut"))
        assertEquals("en", guess("The settings are not available for this account"))
        assertEquals("one word is not enough", "en", guess("Einstellungen", setOf("de")))
        assertEquals("el", guess("Ρυθμίσεις απορρήτου", setOf("el", "en")))
        assertEquals(SourceLanguageGuess.UNKNOWN, guess("Настройки", setOf("de", "en")))
        assertNull(guess("text", emptySet()))
    }

    @Test
    fun namesEveryLatinLanguageTheCatalogHas() {
        val catalog = PackCatalog.languages.keys + "en"
        val screens = mapOf(
            "ca" to "Aquesta aplicació no pot fer això, però també hi ha altres opcions",
            "cs" to "Tato aplikace může být použita také bez připojení, které není nutné",
            "da" to "Det er ikke muligt at åbne siden, men du kan prøve igen",
            "de" to "Die Einstellungen sind nicht verfügbar und das ist gut",
            "es" to "La aplicación no está disponible, pero puede probar con otra cuenta",
            "et" to "See leht ei ole saadaval, kuid seda võib uuesti avada",
            "fi" to "Tämä sivu ei ole käytettävissä, mutta voit yrittää myös myöhemmin",
            "fr" to "La page est disponible pour vous dans les paramètres",
            "hu" to "Ez az oldal nem érhető el, de később még meg lehet nyitni",
            "id" to "Halaman ini tidak bisa dibuka karena akun kamu sudah dihapus",
            "it" to "La pagina non è disponibile, ma può essere aperta con un altro account",
            "lt" to "Šis puslapis yra nepasiekiamas, bet jis gali būti atidarytas vėliau",
            "lv" to "Šī lapa nav pieejama, bet to var atvērt arī vēlāk",
            "ms" to "Halaman ini tidak boleh dibuka kerana akaun awak telah dipadam",
            "nl" to "Deze pagina is niet beschikbaar, maar je kan het later nog een keer proberen",
            "pl" to "Ta strona nie jest dostępna, ale może być otwarta przez inne konto",
            "pt" to "A página não está disponível, mas você pode tentar com uma outra conta",
            "ro" to "Pagina nu este disponibilă, dar poate fi deschisă mai târziu",
            "sk" to "Táto stránka nie je dostupná, ale môže byť otvorená aj neskôr, keď sa vrátite",
            "sl" to "Ta stran ni na voljo, vendar jo lahko odprete tudi pozneje",
            "sv" to "Sidan är inte tillgänglig, men du kan försöka igen från ett annat konto",
            "tr" to "Bu sayfa için bir hesap gerekli, ancak daha sonra da açılabilir",
            "vi" to "Trang này không có sẵn, nhưng bạn có thể mở lại khi đã đăng nhập",
        )
        for ((language, text) in screens) assertEquals(text, language, SourceLanguageGuess.guessEach(listOf(text), catalog).single())
    }

    @Test
    fun tellsRussianUkrainianAndBulgarianApart() {
        val all = setOf("ru", "uk", "bg", "en")
        val texts = listOf("Это новые настройки", "Налаштування приватності", "Това са новите настройки", "Акаунт")
        assertEquals(listOf("ru", "uk", "bg", "ru"), SourceLanguageGuess.guessEach(texts, all))
        val labels = listOf("У вас нет доступа", "Скидки до 50%", "Да", "При входе", "До завтра", "Настройки")
        assertEquals(labels.map { "ru" }, SourceLanguageGuess.guessEach(labels, all, installed = setOf("ru")))
        val sparse = listOf("1 час назад", "Новости для вас")
        assertEquals(listOf("ru", "ru"), SourceLanguageGuess.guessEach(sparse, all, installed = setOf("ru")))
        for ((language, label) in listOf("uk" to "Новини для вас", "bg" to "Избрано за вас")) {
            assertEquals(label, language, SourceLanguageGuess.guessEach(listOf(label), all, installed = setOf(language)).single())
        }
        // A label that could be any of them follows the screen, then an installed language.
        val ukrainian = listOf("Акаунт", "Що це і як його видалити", "Новини для вас", "Не зараз")
        assertEquals(ukrainian.map { "uk" }, SourceLanguageGuess.guessEach(ukrainian, all, installed = setOf("ru")))
        assertEquals(listOf("bg", "bg"), SourceLanguageGuess.guessEach(listOf("Акаунт", "Телефон"), all, installed = setOf("bg")))
    }

    @Test
    fun prefersAnInstalledLanguageOnlyWhenTheEvidenceIsClose() {
        val catalog = PackCatalog.languages.keys + "en"
        val labels = listOf("See all", "Go back", "Men", "So far so good", "What’s new", "9:41 AM", "An hour ago", "Upgrade Pro")
        assertEquals(labels.map { "en" }, SourceLanguageGuess.guessEach(labels, catalog))
        // "La casa del sol" is Spanish and Catalan alike.
        assertEquals("es", SourceLanguageGuess.guessEach(listOf("La casa del sol"), catalog, installed = setOf("es")).single())
        assertEquals("ca", SourceLanguageGuess.guessEach(listOf("La casa del sol"), catalog, installed = setOf("ca")).single())
        assertEquals("ca", SourceLanguageGuess.guessEach(listOf("Aquesta casa és molt gran però també hi ha més"), catalog, installed = setOf("es")).single())
        // Being installed is no evidence by itself.
        assertEquals("en", SourceLanguageGuess.guessEach(listOf("Play all"), catalog, installed = setOf("es")).single())
    }

    @Test
    fun guessesEachBlockOfAMixedScreenOnItsOwn() {
        val packs = setOf("zh", "de", "en")
        // Mostly English UI around Chinese song titles, as on a music app.
        assertEquals(
            listOf("en", "zh", "en", "zh", null),
            SourceLanguageGuess.guessEach(listOf("Top songs", "认真你就输了", "Play all", "你怎么知道", "2026 · 255"), packs),
        )
        // Short labels follow the screen's language, or their own telling letters.
        assertEquals(
            listOf("de", "de", "de"),
            SourceLanguageGuess.guessEach(listOf("Die Einstellungen sind nicht verfügbar", "Konto", "Größe"), packs),
        )
        // One short label doesn't make a second language.
        assertEquals("en", SourceLanguageGuess.guessEach(listOf("Play all", "Straße"), packs)[1])
        // A Spanish phrasebook for Chinese, in capitals: pinyin and Chinese mixed into Spanish lines.
        val phrasebook = listOf(
            "FRASES EN “CHINO BASICO”", "CHINO — (PRONUNCIACIÓN) — ESPAÑOL", "你好 (NǏ HǍO) –HOLA",
            "谢谢 (XIÈ XIE) – GRACIAS", "不客气 (BÚ KÈ QI) – DE NADA", "对不起 (DUÌ BU QǏ) – LO SIENTO",
            "没关系 (MÉI GUĀN XI) – NO HAY PROBLEMA", "晚上好 (WǍN SHÀNG HǍO) BUENAS NOCHES",
        )
        for (installed in listOf(setOf("es", "en"), setOf("es", "zh", "de", "fr", "it", "pt", "nl", "tr", "en"))) {
            assertEquals("$installed", List(phrasebook.size) { "es" }, SourceLanguageGuess.guessEach(phrasebook, installed))
        }
        // Kanji without kana are Japanese when the screen has kana elsewhere.
        assertEquals(listOf("ja", "ja"), SourceLanguageGuess.guessEach(listOf("設定", "開いてください"), setOf("ja", "zh", "en")))
    }

    @Test
    fun tellsTraditionalFromSimplifiedChineseByTheirDifferentForms() {
        val both = setOf("zh", "zh_hant", "en")
        assertEquals(
            listOf("zh_hant", "zh", "zh"),
            SourceLanguageGuess.guessEach(listOf("這個應用程式需要存取你的相機", "这个应用程序需要访问你的相机", "你好"), both),
        )
        // A Latin user name doesn't outweigh the Chinese around it.
        assertEquals("zh_hant", SourceLanguageGuess.guessEach(listOf("Nostalgiacn 最後編輯於 8天前"), both).single())
        assertEquals("en", SourceLanguageGuess.guessEach(listOf("Download the 设置 file"), both).single())
        // A block with no telling characters follows the screen.
        assertEquals(listOf("zh_hant", "zh_hant"), SourceLanguageGuess.guessEach(listOf("這個應用程式", "你好"), both))
        // With one Chinese pack installed, every Chinese block goes to it.
        assertEquals("zh", SourceLanguageGuess.guessEach(listOf("這個應用程式"), setOf("zh", "en")).single())
        assertEquals("zh_hant", SourceLanguageGuess.guessEach(listOf("这个应用程序"), setOf("zh_hant", "en")).single())
    }

    @Test
    fun countsOnlyTraditionalFormsTheOcrCanRead() {
        // The OCR reads a Traditional character missing from its dictionary as the Simplified one, which would
        // count against Traditional.
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
        val dictionary = assets.resolve("ocr/ppocrv6_tiny_keys.txt").readLines().toSet()
        val traditional = SourceLanguageGuess.TRADITIONAL
        val simplified = SourceLanguageGuess.SIMPLIFIED
        assertEquals(simplified.length, traditional.length)
        for (c in traditional + simplified) assertTrue("$c", c.toString() in dictionary)
        assertTrue(traditional.toSet().intersect(simplified.toSet()).isEmpty())
    }

    @Test
    fun recognizesScriptsWithOneLanguageAndTellsPersianFromArabic() {
        val packs = setOf("en", "ar", "fa", "he", "hi", "th", "ko", "ja")
        val texts = listOf("شهر بزرگ تهران پایتخت ایران است", "القاهرة عاصمة مصر", "שלום עולם", "नई दिल्ली भारत की राजधानी है", "การตั้งค่า", "설정을 열어 주세요", "Play all")
        assertEquals(listOf("fa", "ar", "he", "hi", "th", "ko", "en"), SourceLanguageGuess.guessEach(texts, packs))
        // A block with no telling letter goes with the screen.
        assertEquals("fa", SourceLanguageGuess.guessEach(listOf("شهر بزرگ تهران", "سلام"), packs)[1])
        assertEquals("ar", SourceLanguageGuess.guessEach(listOf("القاهرة الكبرى", "سلام"), packs)[1])
        assertEquals(SourceLanguageGuess.UNKNOWN, SourceLanguageGuess.guessEach(listOf("שלום עולם טוב"), setOf("en", "ar")).single())
    }

    /** Texts the OCR really returned for icons in title bars, status bars and address bars. */
    private val icons = listOf("日", "8o", "个", "口", "慧票》", "W", "文A", "üles", "¿le", "ally i1g.", "é", "了1又語", "卷》■0", "k", "y")

    @Test
    fun staysQuietOnEnglishScreensWithMisreadIconsNamesAndCode() {
        val chat = listOf(
            "10:39 M", "Weekend plans v2...", "notes · laptop", "10:22 PM", "Agents",
            "right. I checked it on the phone in light and dark mode.", "#127, everything combined: it now has the new video.",
            "The page was detected as Japanese and translated, and it no longer offers Estonian.",
        )
        val shortChat = listOf(
            "9:47 PM", "Quick Settings tile", "go ahead, finish the check and update #127", "Also pasted-image.png · 18 KB",
            "say \"Already in...\"", "9:55 PM", "Worked for 6m 48s >",
        )
        val shop = listOf(
            "Add to cart", "La Roche-Posay Effaclar Duo", "Crème brûlée torch", "Lancôme La Vie Est Belle", "Tortilla de maíz 500 g",
            "De'Longhi Magnifica Evo", "Jalapeño Doritos", "\$24.99", "São Paulo", "Free delivery by Monday", "Customers also viewed",
            "Save 15% today", "See all 48 reviews",
        )
        val code = listOf("val target = language(request.target)", "report_final_v2.pdf · 1.2 MB", "@maria_del_sol", "import kotlin.math.max", "2.4K views")
        val pickers = listOf("Choose a language", "Deutsch", "Español", "Français", "日本語", "Português", "Русский")
        val catalog = PackCatalog.languages.keys + "en"
        for (screen in listOf(chat, shortChat, shop, code, pickers, listOf("Zoë has them", "we met José at the café", "mi casa es su casa", "see you there at eight", "bring the tickets please"))) {
            for (icon in icons) for (installed in listOf(emptySet(), setOf("ja", "zh", "es", "fr"))) {
                val found = SourceLanguageGuess.detect(screen + icon, catalog, installed)
                assertEquals("$icon after ${screen.first()}", setOf("en"), found.languages.filterNotNull().toSet())
                assertTrue(found.offers.isEmpty())
            }
        }
    }

    @Test
    fun staysQuietOnScreensAlreadyInAnotherTarget() {
        val catalog = PackCatalog.languages.keys + "en"
        val screens = mapOf(
            "ja" to listOf("設定を開いてください", "通知とサウンド", "検索"),
            "fr" to listOf("Ouvrir les paramètres de la page", "Notifications", "Rechercher"),
            "ru" to listOf("Откройте настройки телефона", "Уведомления", "Поиск"),
        )
        for ((target, screen) in screens) for (icon in listOf("W", "8o", "ally i1g.", "E")) {
            val found = SourceLanguageGuess.detect(screen + icon, catalog, target = target)
            assertEquals(icon, setOf(target), found.languages.filterNotNull().toSet())
            assertTrue(found.offers.isEmpty())
        }
        val english = SourceLanguageGuess.detect(listOf("Open the settings for this page", "Notifications", "Search"), catalog, target = "ja")
        assertEquals(setOf("en"), english.languages.toSet())
        assertEquals(setOf("en"), english.offers)
    }

    @Test
    fun offersADownloadOnlyForASentenceOrAGoodPartOfTheScreen() {
        val catalog = PackCatalog.languages.keys + "en"
        val page = listOf("Community", "The weekend walking club", "Which trail should we take?", "We have two hours before the rain.", "Reply")
        fun offers(vararg blocks: String) = SourceLanguageGuess.detect(page + blocks, catalog).offers
        assertEquals(setOf("de"), offers("Der Weg am See ist kurz und sehr schön."))
        assertEquals(setOf("fi"), offers("Tämä polku on erittäin kaunis, mutta se on myös pitkä."))
        assertEquals(setOf("ja"), offers("この道はとても美しいです"))
        assertEquals(emptySet<String>(), offers("au revoir!", "Weg", "富士山"))
        // A screen of short labels adds up.
        val labels = listOf("Pantalla y brillo", "Sonido", "Red e internet", "Aplicaciones", "Batería", "Acerca del teléfono", "Cuentas", "日")
        val spanish = SourceLanguageGuess.detect(labels, catalog)
        assertEquals(setOf("es"), spanish.offers)
        assertEquals(setOf("es"), spanish.languages.take(7).toSet())
    }

    @Test
    fun repeatedIconsFileNamesAndScatteredTitlesAreNoEvidence() {
        val catalog = PackCatalog.languages.keys + "en"
        val icons = SourceLanguageGuess.detect(listOf("Settings") + List(10) { "日" }, catalog)
        assertEquals(setOf("en"), icons.languages.toSet())
        assertTrue(icons.offers.isEmpty())
        for (file in listOf("report_final_v2.pdf", "Screenshot.PNG")) {
            assertEquals(listOf("ja", "ja"), SourceLanguageGuess.guessEach(listOf("設定を開いてください", file), catalog, target = "ja"))
        }
        assertEquals("ja", SourceLanguageGuess.guessEach(listOf("Screenshot.PNG"), catalog, target = "ja").single())
        for (chat in listOf(listOf("在吗", "在", "好", "收到", "行", "嗯", "谢谢"), listOf("你好", "你在吗", "在的", "好的"))) {
            assertEquals(setOf("zh"), SourceLanguageGuess.guessEach(chat, catalog).toSet())
        }
        // Song titles in a long English page: named and translated with a pack, but no reason for a download.
        val page = List(8) { "We walked along the river for two hours before the rain came down on us again" }
        val titles = SourceLanguageGuess.detect(page + listOf("你怎么知道", "认真你就输了", "晚上好朋友们", "今天天气好"), catalog)
        assertEquals(setOf("en", "zh"), titles.languages.toSet())
        assertTrue(titles.offers.isEmpty())
        assertEquals(setOf("zh"), SourceLanguageGuess.detect(listOf("设置", "通知", "搜索", "声音和振动", "显示"), catalog).offers)
    }

    @Test
    fun tellsMalayFromIndonesianByTheWholeScreen() {
        val catalog = PackCatalog.languages.keys + "en"
        val malay = listOf("Tetapan telefon", "Benarkan apl ini untuk mengakses lokasi peranti anda", "Kata laluan", "Rangkaian dan internet")
        val indonesian = listOf("Setelan ponsel", "Izinkan aplikasi ini mengakses lokasi perangkat Anda", "Sandi", "Jaringan dan internet")
        assertEquals(setOf("ms"), SourceLanguageGuess.guessEach(malay, catalog).toSet())
        assertEquals(setOf("id"), SourceLanguageGuess.guessEach(indonesian, catalog).toSet())
    }

    @Test
    fun splitsSentencesAtArabicAndHindiMarks() {
        assertEquals(listOf("كيف حالك؟", "أنا بخير."), SentenceSplitter.split("كيف حالك؟ أنا بخير.", "ar"))
        assertEquals(listOf("यह दिल्ली है।", "यह बड़ा शहर है।"), SentenceSplitter.split("यह दिल्ली है। यह बड़ा शहर है।", "hi"))
    }
}
