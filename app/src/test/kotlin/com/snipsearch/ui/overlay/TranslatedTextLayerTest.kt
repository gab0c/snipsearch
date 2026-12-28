package com.snipsearch.ui.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TranslatedTextLayerTest {
    @Test
    fun joinsWrappedSentencesWithoutMixingColumnsOrSeparateControls() {
        val first = PixelRegion(10, 20, 190, 40)
        val second = PixelRegion(12, 50, 110, 70)
        val right = PixelRegion(260, 20, 450, 40)
        val lower = PixelRegion(10, 120, 190, 140)
        val blocks = translationBlocks(
            listOf(
                OcrLine("A journey West", listOf(OcrWord(0..8, first), OcrWord(10..13, right))),
                OcrLine("begins", listOf(OcrWord(0..5, second))),
                OcrLine("Read more", listOf(OcrWord(0..8, lower))),
                OcrLine("10:45", listOf(OcrWord(0..4, PixelRegion(10, 0, 60, 12)))),
            ),
        )
        assertEquals(listOf("A journey begins", "West", "Read more"), blocks.map { it.text })
        assertEquals(PixelRegion(10, 20, 190, 70), blocks.first().bounds)
        assertEquals(listOf(first, second), blocks.first().lines)
    }

    @Test
    fun smallerDetailsUnderATitleStayApart() {
        // The boxes recognized on a Pixel 7 Pro: a 16 sp medium title over 12 sp details in nearly the same color.
        val blocks = translationBlocks(
            listOf(row("Chinese (China)", 64, 1356, 368, 1404), row("Downloaded, 106 MB", 64, 1414, 372, 1450)),
        )
        assertEquals(listOf("Chinese (China)", "Downloaded, 106 MB"), blocks.map { it.text })
    }

    @Test
    fun aLineWithRoomLeftEndsItsParagraph() {
        val blocks = translationBlocks(
            listOf(
                row("Este tema está infravalorado. Comento para que", 118, 850, 960, 890),
                row("tenga más alcance", 118, 896, 445, 936),
                row("Translate to English", 118, 964, 458, 1000),
                // An indented first line still wraps into the lines below it.
                row("Lisboa é a capital e a maior cidade de", 160, 1100, 900, 1140),
                row("Portugal, situada na foz do rio Tejo, com", 100, 1146, 900, 1186),
                row("cerca de meio milhão de habitantes.", 100, 1192, 640, 1232),
            ),
        )
        assertEquals(
            listOf(
                "Este tema está infravalorado. Comento para que tenga más alcance", "Translate to English",
                "Lisboa é a capital e a maior cidade de Portugal, situada na foz do rio Tejo, com cerca de meio milhão de habitantes.",
            ),
            blocks.map { it.text },
        )
    }

    @Test
    fun keepsABylineOfAnotherColorOutOfTheCommentBelowIt() {
        val lines = listOf(row("@viewer • 5mo ago", 118, 700, 520, 732), row("Uff tema", 118, 750, 266, 782))
        assertEquals(listOf("@viewer • 5mo ago Uff tema"), translationBlocks(lines).map { it.text })
        val grey = Color.rgb(170, 170, 170)
        assertEquals(
            listOf("@viewer • 5mo ago", "Uff tema"),
            translationBlocks(lines, ink = { RowInk(if (it.top == 700) grey else Color.WHITE) }).map { it.text },
        )
    }

    @Test
    fun aShortLastLineEndsItsParagraphEvenWhenTheButtonBelowHasALongFirstWord() {
        // Ink unknown (as over a photo): only geometry keeps the button out of the comment.
        val button = OcrLine(
            "Translate to English",
            listOf(
                OcrWord(0..8, PixelRegion(100, 160, 188, 180)),
                OcrWord(10..11, PixelRegion(196, 160, 214, 180)),
                OcrWord(13..19, PixelRegion(222, 160, 270, 180)),
            ),
        )
        val blocks = translationBlocks(listOf(row("Este es un comentario", 100, 100, 264, 120), row("genial", 100, 128, 175, 148), button))
        assertEquals(listOf("Este es un comentario genial", "Translate to English"), blocks.map { it.text })
    }

    @Test
    fun keepsANegationTogetherAndToleratesOcrHeightAndGapVariation() {
        val blocks = translationBlocks(
            listOf(
                // Casing or a lone word alone doesn't end a wrapped sentence, so negations stay with their verb.
                row("DO NOT", 100, 100, 340, 140),
                row("take with food", 100, 148, 420, 188),
                row("NICHT MIT", 100, 1000, 360, 1040),
                row("Alkohol einnehmen.", 100, 1048, 460, 1088),
                row("Willkommen", 100, 1200, 330, 1240),
                row("Frau Müller", 100, 1248, 340, 1288),
                // One font, but OCR boxes 32 and 23 px tall, and gaps of 3 then 12 px.
                row("This paragraph keeps going across several lines", 100, 300, 900, 332),
                row("because the column is narrow and the text long", 100, 335, 900, 358),
                row("so it wraps again here.", 100, 370, 520, 394),
            ),
        )
        assertEquals(
            listOf(
                "DO NOT take with food",
                "This paragraph keeps going across several lines because the column is narrow and the text long " +
                    "so it wraps again here.",
                "NICHT MIT Alkohol einnehmen.",
                "Willkommen Frau Müller",
            ),
            blocks.map { it.text },
        )
    }

    @Test
    fun aWrappedWarningKeepsItsNegationWithinTheMarginSlack() {
        // The second line's first word plus a line height of slack reaches the margin.
        val second = OcrLine(
            "take with alcohol.",
            listOf(
                OcrWord(0..3, PixelRegion(100, 148, 165, 188)),
                OcrWord(5..8, PixelRegion(178, 148, 250, 188)),
                OcrWord(10..17, PixelRegion(263, 148, 385, 188)),
            ),
        )
        val blocks = translationBlocks(listOf(row("Do not ever", 100, 100, 290, 140), second))
        assertEquals(listOf("Do not ever take with alcohol."), blocks.map { it.text })
    }

    @Test
    fun keepsWarningsTogetherAcrossUnevenGapsAndRightAlignedWrapsButNotButtonsOrBylines() {
        val blocks = translationBlocks(
            listOf(
                // Gaps of 4 and 26 px: OCR spacing varies, and the negation must stay with its verb.
                row("If you take this medication,", 100, 100, 560, 140),
                row("do not ever", 100, 144, 470, 184),
                row("take it with alcohol.", 100, 210, 520, 250),
                // A right-aligned wrap.
                row("Do not mix this medicine", 100, 400, 420, 440),
                row("with alcohol or sedatives.", 130, 448, 420, 488),
                // A list item's hanging second line joins it, but a further-indented button doesn't.
                row("• Read the instructions", 100, 600, 500, 640),
                row("before installing the package", 135, 648, 500, 688),
                row("Translate to English", 190, 696, 400, 736),
                // A line with room left ends its paragraph even when a symbol starts the next row.
                row("Read our story.", 100, 900, 285, 940),
                row("© 2026 Example Press", 100, 948, 370, 988),
            ),
        )
        assertEquals(
            listOf(
                "If you take this medication, do not ever take it with alcohol.",
                "Do not mix this medicine with alcohol or sedatives.",
                "• Read the instructions before installing the package",
                "Translate to English",
                "Read our story.",
                "© 2026 Example Press",
            ),
            blocks.map { it.text },
        )
    }

    @Test
    fun dashesAndNumbersAtALineStartContinueTheSentence() {
        val blocks = translationBlocks(
            listOf(
                // A wrapped parenthetical dash and a wrapped date stay in their sentences, as does a dash item's.
                row("Nehmen Sie das Medikament", 100, 100, 600, 140),
                row("– falls es abgelaufen ist – nicht ein.", 100, 148, 620, 188),
                row("– Nehmen Sie das Medikament", 100, 250, 600, 290),
                row("– falls es abgelaufen ist – nicht ein.", 100, 298, 620, 338),
                row("Die Frist läuft bis einschließlich", 100, 400, 620, 440),
                row("1. Mai.", 100, 448, 220, 488),
                // An indented button below a numbered line stays apart.
                row("1. Keep away from children", 100, 600, 500, 640),
                row("Dismiss", 160, 648, 275, 688),
            ),
        )
        assertEquals(
            listOf(
                "Nehmen Sie das Medikament – falls es abgelaufen ist – nicht ein.",
                "– Nehmen Sie das Medikament – falls es abgelaufen ist – nicht ein.",
                "Die Frist läuft bis einschließlich 1. Mai.",
                "1. Keep away from children",
                "Dismiss",
            ),
            blocks.map { it.text },
        )
    }

    @Test
    fun separateLabelsOnOneOcrLineStayApartUnlessJoinedByPunctuation() {
        val info = OcrLine(
            "Info Subscribe",
            listOf(OcrWord(0..3, PixelRegion(100, 118, 140, 128)), OcrWord(5..13, PixelRegion(175, 100, 330, 128))),
        )
        assertEquals(listOf("Info", "Subscribe"), translationBlocks(listOf(info)).map { it.text })
        // A thin bullet joins the words beside it at word spacing, but not a button a column away.
        val bullet = OcrLine(
            "Do not proceed • Restart",
            listOf(
                OcrWord(0..1, PixelRegion(100, 100, 150, 140)),
                OcrWord(3..5, PixelRegion(160, 100, 220, 140)),
                OcrWord(7..13, PixelRegion(230, 100, 380, 140)),
                OcrWord(15..15, PixelRegion(392, 117, 398, 123)),
                OcrWord(17..23, PixelRegion(448, 100, 568, 140)),
            ),
        )
        assertEquals(listOf("Do not proceed •", "Restart"), translationBlocks(listOf(bullet)).map { it.text })
        val trailing = OcrLine(
            "Ne pas redémarrer • Redémarrer",
            listOf(
                OcrWord(0..1, PixelRegion(100, 100, 140, 140)),
                OcrWord(3..5, PixelRegion(150, 100, 210, 140)),
                OcrWord(7..16, PixelRegion(220, 100, 400, 140)),
                OcrWord(18..18, PixelRegion(412, 117, 418, 123)),
                OcrWord(20..29, PixelRegion(436, 100, 616, 140)),
            ),
        )
        assertEquals(listOf("Ne pas redémarrer •", "Redémarrer"), translationBlocks(listOf(trailing)).map { it.text })
    }

    @Test
    fun aNumberBadgeBetweenTwoLinesStaysOutOfTheWarning() {
        val blocks = translationBlocks(
            listOf(
                row("Ne réinitialisez surtout pas", 100, 100, 480, 140),
                row("2.", 440, 140, 480, 168),
                row("le téléphone avant la sauvegarde.", 100, 168, 500, 208),
            ),
        )
        assertEquals(listOf("Ne réinitialisez surtout pas le téléphone avant la sauvegarde."), blocks.map { it.text })
    }

    @Test
    fun aTrailingCounterOrTimeStaysOutButAFinishedWrappedTimeJoins() {
        val blocks = translationBlocks(
            listOf(
                row("Neueste Kommentare", 100, 100, 520, 140),
                row("42", 100, 148, 140, 188),
                // Its first word would fit after "42", so only the number rule keeps the counter out.
                row("Datenschutzeinstellungen", 100, 196, 500, 236),
                row("Il n’en reste que", 100, 700, 500, 740),
                row("2.", 100, 748, 130, 788),
                row("La réunion commence à", 100, 300, 560, 340),
                row("10:45", 100, 348, 210, 388),
                row("La séance se termine à", 100, 500, 560, 540),
                row("18:30.", 100, 548, 230, 588),
            ),
        )
        assertEquals(
            listOf(
                "Neueste Kommentare",
                "Datenschutzeinstellungen",
                "La réunion commence à",
                "La séance se termine à 18:30.",
                "Il n’en reste que 2.",
            ),
            blocks.map { it.text },
        )
    }


    @Test
    fun listItemsStartBlocksAndTheirHangingLinesContinueThem() {
        val blocks = translationBlocks(
            listOf(
                row("• Erstens kommt das Frühstück am Morgen", 130, 100, 930, 150),
                row("• Zweitens kommt das Mittagessen danach", 130, 160, 930, 210),
                row("• 没关系 (MEI GUAN XI) – NO HAY", 130, 300, 780, 350),
                row("PROBLEMA, DE VERDAD, NO PASA NADA", 182, 380, 900, 430),
                row("NUNCA", 182, 440, 330, 490),
                // Two people's chat bubbles: offset like a hanging indent, but not a list.
                row("Hola, ¿vienes a la fiesta esta noche?", 80, 600, 940, 640),
                row("Sí, llego a las nueve con mi hermana", 150, 668, 980, 708),
            ),
        )
        assertEquals(
            listOf(
                "• Erstens kommt das Frühstück am Morgen", "• Zweitens kommt das Mittagessen danach",
                "• 没关系 (MEI GUAN XI) – NO HAY PROBLEMA, DE VERDAD, NO PASA NADA NUNCA",
                "Hola, ¿vienes a la fiesta esta noche?", "Sí, llego a las nueve con mi hermana",
            ),
            blocks.map { it.text },
        )
    }

    @Test
    fun keepsWrappedNumbersDatesAndUnitsWhileIsolatingCountersTimestampsAndHeaders() {
        val blocks = translationBlocks(
            listOf(
                // German article: wrapped year at end of sentence stays with its paragraph.
                row("Das historische Gebäude wurde im Jahr", 100, 100, 860, 140),
                row("1897.", 100, 152, 200, 192),
                // Wrapped year in the middle of a narrow column stays inside the sentence.
                row("Die Brücke wurde zwischen 1894 und", 100, 260, 640, 300),
                row("1897", 100, 312, 220, 352),
                row("Eisenbahnverkehrsverbindungen erbaut.", 100, 364, 640, 404),
                // Wrapped percentage and currency unit without letters stay attached.
                row("Der Anteil stieg im Vorjahr auf genau", 100, 470, 860, 510),
                row("45 %.", 100, 522, 210, 562),
                row("Der neue Eintrittspreis beträgt rund", 100, 620, 860, 660),
                row("19,99 €.", 100, 672, 250, 712),
                // Standalone date above a headline must not merge with the headline.
                row("12.05.2026", 100, 780, 320, 820),
                row("Neue Bahnstrecke öffnet im Herbst", 100, 832, 820, 872),
                // Unrelated counter after a finished sentence, left/right timestamps, and column value stay out.
                row("Hola, ¿vienes a la fiesta esta noche?", 100, 940, 920, 980),
                row("10:45", 820, 990, 920, 1028),
                row("Nos vemos mañana", 100, 1080, 460, 1120),
                row("10:45", 100, 1130, 210, 1168),
                row("Este tema está infravalorado.", 100, 1230, 720, 1270),
                row("42", 100, 1282, 150, 1320),
                row("Einwohnerzahl", 100, 1380, 340, 1420),
                row("1897", 100, 1432, 200, 1472),
            ),
        )
        assertEquals(
            listOf(
                "Das historische Gebäude wurde im Jahr 1897.",
                // A bare number mid-sentence stays in place: only a number that ends the sentence joins it.
                "Die Brücke wurde zwischen 1894 und",
                "Eisenbahnverkehrsverbindungen erbaut.",
                "Der Anteil stieg im Vorjahr auf genau 45 %.",
                "Der neue Eintrittspreis beträgt rund 19,99 €.",
                "Neue Bahnstrecke öffnet im Herbst",
                "Hola, ¿vienes a la fiesta esta noche?",
                "Nos vemos mañana",
                "Este tema está infravalorado.",
                "Einwohnerzahl",
            ),
            blocks.map { it.text },
        )
        assertEquals(PixelRegion(100, 100, 860, 192), blocks.first().bounds)
        assertEquals(2, blocks.first().lines.size)
    }

    @Test
    fun keepsHeadingsKickersAndControlsApartFromParagraphs() {
        val blocks = translationBlocks(
            listOf(
                // A smaller all-caps kicker directly above a mixed-case headline.
                row("LOCAL NEWS", 100, 100, 380, 126),
                row("Bridge reopens today", 100, 152, 460, 192),
                // A smaller one-word label directly above a capitalized headline.
                row("Wirtschaft", 100, 260, 300, 286),
                row("Brücke öffnet bald", 100, 312, 380, 352),
                // Smaller label above larger headline, and larger headline above smaller body.
                row("Kultur & Gesellschaft", 100, 420, 460, 450),
                row("Neue Ausstellung im Museum", 100, 462, 620, 506),
                row("Das alte Gebäude am Fluss wurde umfassend saniert", 100, 520, 920, 554),
                row("und öffnet im kommenden Monat seine Türen.", 100, 562, 820, 596),
                // A grey button below a full-width two-line paragraph.
                row("Este tema está infravalorado y merece mucha más", 100, 660, 920, 700),
                row("atención por parte de toda la comunidad entera", 100, 706, 920, 746),
                row("Translate to English", 100, 774, 460, 814),
                // A right-aligned link-coloured control under an LTR paragraph stays separate.
                row("Der Zug fährt pünktlich um acht Uhr am Morgen", 100, 880, 920, 920),
                row("Details", 780, 928, 920, 968),
            ),
            ink = { region ->
                RowInk(
                    when (region.top) {
                        774 -> Color.rgb(170, 170, 170)
                        928 -> Color.rgb(26, 115, 232)
                        else -> Color.BLACK
                    },
                )
            },
        )
        assertEquals(
            listOf(
                "LOCAL NEWS",
                "Bridge reopens today",
                "Wirtschaft",
                "Brücke öffnet bald",
                "Kultur & Gesellschaft",
                "Neue Ausstellung im Museum",
                "Das alte Gebäude am Fluss wurde umfassend saniert und öffnet im kommenden Monat seine Türen.",
                "Este tema está infravalorado y merece mucha más atención por parte de toda la comunidad entera",
                "Translate to English",
                "Der Zug fährt pünktlich um acht Uhr am Morgen",
                "Details",
            ),
            blocks.map { it.text },
        )
    }

    @Test
    fun preservesPhrasebookNegationAcrossThinDashAndRaggedHangingIndent() {
        // A thin en-dash box (6 px tall on a 50 px line) must not split the line before "NO",
        // and a hanging continuation wider than line 1 must still join so negation stays intact.
        val phraseLine = OcrLine(
            "• 没关系 (MÉI GUĀN XI) – NO",
            listOf(
                OcrWord(0..0, PixelRegion(130, 320, 146, 336)),
                OcrWord(2..4, PixelRegion(160, 300, 310, 350)),
                OcrWord(6..9, PixelRegion(325, 300, 430, 350)),
                OcrWord(11..14, PixelRegion(445, 300, 560, 350)),
                OcrWord(16..18, PixelRegion(575, 300, 645, 350)),
                OcrWord(20..20, PixelRegion(660, 322, 686, 328)),
                OcrWord(22..23, PixelRegion(704, 300, 810, 350)),
            ),
        )
        val continuation = row("HAY PROBLEMA, DE VERDAD", 182, 366, 880, 416)
        // Real OCR boxes on a CJK + tone-mark line are ~30% taller than plain Latin caps on its hanging wrap.
        val tallMixedLine = row("·没关系(MÉI GUĀN XI) - NO HAY", 130, 1020, 930, 1090)
        val plainHangingWrap = row("PROBLEMA", 190, 1104, 460, 1152)
        // A wrapped German date stays inside its sentence.
        val blocks = translationBlocks(
            listOf(
                phraseLine,
                continuation,
                row("Die Eröffnung fand feierlich am", 100, 880, 820, 920),
                row("12. Mai 1897 statt.", 100, 932, 460, 972),
                tallMixedLine,
                plainHangingWrap,
            ),
        )
        assertEquals(
            listOf(
                "• 没关系 (MÉI GUĀN XI) – NO HAY PROBLEMA, DE VERDAD",
                "Die Eröffnung fand feierlich am 12. Mai 1897 statt.",
                "·没关系(MÉI GUĀN XI) - NO HAY PROBLEMA",
            ),
            blocks.map { it.text },
        )
    }

    @Test
    fun joinsRightAlignedRtlParagraphs() {
        val blocks = translationBlocks(
            listOf(
                row("مرحبا بكم في هذا المكان الجميل جدا", 180, 100, 920, 140),
                row("اليوم في المدينة", 520, 152, 920, 192),
            ),
        )
        assertEquals(listOf("مرحبا بكم في هذا المكان الجميل جدا اليوم في المدينة"), blocks.map { it.text })
    }

    @Test
    fun aRightToLeftLineThatEndsShortEndsItsParagraph() {
        val blocks = translationBlocks(
            listOf(
                row("هذه الجملة الأولى طويلة وتصل إلى الهامش", 100, 100, 920, 140),
                row("وهنا تنتهي الفقرة الأولى مبكرا", 400, 152, 920, 192),
                row("هذه فقرة ثانية طويلة وتصل إلى الهامش", 100, 204, 920, 244),
            ),
        )
        assertEquals(
            listOf("هذه الجملة الأولى طويلة وتصل إلى الهامش وهنا تنتهي الفقرة الأولى مبكرا", "هذه فقرة ثانية طويلة وتصل إلى الهامش"),
            blocks.map { it.text },
        )
    }

    @Test
    fun aLatinNameInsideARightToLeftLineDoesNotSplitIt() {
        // As it appears: בזמיין, Google, Play, בחנות. "Play" stands between "בחנות" and "Google".
        fun line(vararg lefts: Int): OcrLine {
            val text = "בחנות Google Play בזמיין"
            val words = Regex("\\S+").findAll(text).toList()
            return OcrLine(text, words.mapIndexed { i, word -> OcrWord(word.range, PixelRegion(lefts[i], 100, lefts[i] + 130, 140)) })
        }
        assertEquals(listOf("בחנות Google Play בזמיין"), translationBlocks(listOf(line(550, 250, 400, 100))).map { it.text })
        // A label far to the left is still its own.
        assertEquals(listOf("בחנות Google Play", "בזמיין"), translationBlocks(listOf(line(850, 550, 700, 100))).map { it.text })
    }

    @Test
    fun wrappedJapaneseAndThaiLinesJoinWithoutASpace() {
        fun joined(first: String, second: String) =
            translationBlocks(listOf(row(first, 100, 100, 920, 140), row(second, 100, 152, 860, 192))).single().text
        assertEquals("音節文字のことである。漢字をもとにして作られた。", joined("音節文字のことである。漢字をもと", "にして作られた。"))
        // An encyclopedia's line spacing, and a line that opens with a bracket.
        val spaced = listOf(row("心に居住するアイヌ民族の言語である。", 57, 1680, 1200, 1728), row("「孤立した言語」であるが、方言差がある", 87, 1773, 1220, 1821))
        assertEquals("心に居住するアイヌ民族の言語である。「孤立した言語」であるが、方言差がある", translationBlocks(spaced).single().text)
        assertEquals("เมืองหลวงของประเทศไทย", joined("เมืองหลวงของ", "ประเทศไทย"))
        assertEquals("새로운 지하철 노선이 개통됩니다", joined("새로운 지하철 노선이", "개통됩니다"))
    }

    @Test
    fun samplesRowInkOnlyWhenItIsClear() {
        val white = Color.rgb(241, 241, 241)
        val grey = Color.rgb(170, 170, 170)
        val darkBg = Color.rgb(33, 33, 33)
        val bitmap = Bitmap.createBitmap(320, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(darkBg) }
        for (x in 0 until 320 step 4) for (y in 8..32) {
            bitmap.setPixel(x, y, white)
            bitmap.setPixel(x, y + 40, grey)
        }
        // A caption over a photo: the background behind the row isn't even.
        for (x in 0 until 320) for (y in 80 until 120) {
            val v = x * 255 / 320
            bitmap.setPixel(x, y, if (y in 88..112 && x % 4 == 0) white else Color.rgb(v, v, v))
        }
        assertEquals(white, rowInk(bitmap, PixelRegion(0, 0, 320, 40))?.main)
        assertEquals(grey, rowInk(bitmap, PixelRegion(0, 40, 320, 80))?.main)
        assertNull(rowInk(bitmap, PixelRegion(0, 80, 320, 120)))
    }

    @Test
    fun linksDoNotSplitASentenceButALinkColoredButtonStaysApart() {
        val link = Color.rgb(51, 102, 204)
        val lines = listOf(
            row("The mountain is a symbol of the country and spans", 40, 0, 1000, 40),
            row("Fujiyoshida, Narusawa and Fujinomiya, Gotemba and", 40, 60, 1000, 100),
            row("See all the places around the mountain", 40, 120, 800, 160),
        )
        val bitmap = Bitmap.createBitmap(1080, 160, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        // Mostly links, then mostly text, then only a link.
        val linkFrom = listOf(200, 700, 0)
        for ((i, from) in linkFrom.withIndex()) for (x in 40 until 1000) for (y in 8..32) {
            if (x % 5 < 2) bitmap.setPixel(x, i * 60 + y, if (x < from) Color.BLACK else link)
        }
        assertEquals(
            listOf("${lines[0].text} ${lines[1].text}", lines[2].text),
            translationBlocks(lines) { rowInk(bitmap, it) }.map { it.text },
        )
    }

    @Test
    fun misreadCharactersDoNotMakeADenseLabelHeavier() {
        val bitmap = Bitmap.createBitmap(1080, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val canvas = Canvas(bitmap)
        val caption = canvas.drawParagraph(listOf("富士市役所屋上のミエルラから"), 40f, 80f, 40f)
        val header = canvas.drawParagraph(listOf("所在地"), 40f, 220f, 60f, weight = 700)
        val misread = "富士市役所屋上三工方办"
        val labels = translatedLabels(
            bitmap, listOf(caption.copy(text = misread, lineTexts = listOf(misread)), header), listOf("City Hall Rooftop", "Location"),
        )
        assertEquals(listOf(400, 700), labels.map { it.layout.paint.typeface?.weight ?: 400 })
    }

    /** One OCR line whose words share its width by length, a character's width apart. */
    private fun row(text: String, left: Int, top: Int, right: Int, bottom: Int): OcrLine {
        val width = right - left
        val words = Regex("\\S+").findAll(text).map { match ->
            OcrWord(
                match.range,
                PixelRegion(
                    left + match.range.first * width / text.length,
                    top,
                    left + (match.range.last + 1) * width / text.length,
                    bottom,
                ),
            )
        }.toList()
        return OcrLine(text, words)
    }

    @Test
    fun lowContrastInkFallsBackToBlackOrWhite() {
        val bitmap = Bitmap.createBitmap(120, 40, Bitmap.Config.ARGB_8888)
        for ((paper, ink, expected) in listOf(
            Triple(Color.WHITE, Color.rgb(140, 140, 140), Color.BLACK),
            Triple(Color.BLACK, Color.rgb(95, 95, 95), Color.WHITE),
        )) {
            bitmap.eraseColor(paper)
            bitmap.setPixel(0, 20, ink)
            assertEquals(paper to expected, sampleColors(bitmap, PixelRegion(0, 0, 120, 40)))
        }
        bitmap.recycle()
    }

    @Test
    fun samplesInkAndBackdropFromLightAndDarkCapturesAtTheScreenEdge() {
        val bitmap = Bitmap.createBitmap(120, 40, Bitmap.Config.ARGB_8888)
        for ((paper, ink) in listOf(Color.WHITE to Color.BLUE, Color.BLACK to Color.LTGRAY)) {
            bitmap.eraseColor(paper)
            for (x in 0 until bitmap.width step 3) bitmap.setPixel(x, 20, ink)
            assertEquals(paper to ink, sampleColors(bitmap, PixelRegion(0, 0, 120, 40)))
        }
    }

    /** From the top of the first line's ink to the bottom of the last line's. */
    private fun inkHeight(layout: StaticLayout): Int {
        val glyphs = Rect()
        val last = layout.lineCount - 1
        layout.paint.getTextBounds(layout.text, 0, layout.getLineEnd(0), glyphs)
        val top = layout.getLineBaseline(0) + glyphs.top
        layout.paint.getTextBounds(layout.text, layout.getLineStart(last), layout.getLineEnd(last), glyphs)
        return layout.getLineBaseline(last) + glyphs.bottom - top
    }

    private fun fit(block: TranslationBlock, text: String): StaticLayout {
        val line = block.lines.first()
        val style = SourceStyle(line.height * 0.9f, line.top + line.height * 0.75f, Color.WHITE, Color.BLACK)
        return fitTranslation(block, text, style).layout
    }

    @Test
    fun reflowsLongerTranslationInPlaceAndUsesTargetDirection() {
        val block = TranslationBlock("Hello", PixelRegion(30, 90, 200, 140))
        val text = "مرحبا بكم في هذا المكان الجميل"
        val layout = fit(block, text)
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, layout.getParagraphDirection(0))
        assertTrue(layout.lineCount > 1)
        assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1))
        assertTrue(inkHeight(layout) <= block.bounds.height)
        for (i in 0 until layout.lineCount) assertTrue(layout.getLineMax(i) <= block.bounds.width)
    }

    @Test
    fun longerTitleUsesClearSpaceAtTheOriginalScaleAndRemainsSelectable() {
        val bitmap = Bitmap.createBitmap(1080, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        val title = PixelRegion(160, 40, 360, 80)
        val plays = PixelRegion(160, 110, 450, 150)
        val text = "Chrysanthemums are full of injuries."
        val blocks = listOf(TranslationBlock("菊花残满地伤", title), TranslationBlock("3.8K plays", plays))
        val label = translatedLabels(bitmap, blocks, listOf(text, "3.8K plays")).single()
        assertEquals(1, label.layout.lineCount)
        assertTrue(label.layout.paint.textSize >= title.height)
        assertEquals(title.left, label.block.bounds.left)
        assertEquals(listOf(title), label.block.lines)
        assertTrue(label.block.bounds.bottom < plays.top)
        val last = label.words().last()
        assertEquals("injuries.", text.substring(last.first))
        assertTrue(last.second.left > title.right)
        assertTrue(last.second.right <= bitmap.width)
    }

    /** Draws [lines] like an app would and returns the block recognition finds, with its margin around the ink. */
    private fun Canvas.drawParagraph(
        lines: List<String>, x: Float, baseline: Float, size: Float, pitch: Float = 0f, weight: Int = 400, ink: Int = Color.BLACK,
    ): TranslationBlock {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            typeface = Typeface.create(Typeface.DEFAULT, weight, false)
            color = ink
        }
        val glyphs = Rect()
        val boxes = lines.mapIndexed { i, line ->
            val y = baseline + i * pitch
            drawText(line, x, y, paint)
            paint.getTextBounds(line, 0, line.length, glyphs)
            val margin = glyphs.height() / 10 + 1
            PixelRegion(
                x.toInt() + glyphs.left - 1, y.toInt() + glyphs.top - margin,
                x.toInt() + glyphs.right + 1, y.toInt() + glyphs.bottom + margin,
            )
        }
        val bounds = PixelRegion(boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right }, boxes.maxOf { it.bottom })
        return TranslationBlock(lines.joinToString(" "), bounds, boxes, lines)
    }

    @Test
    fun latinTranslationsKeepTheOriginalSizeWeightAndBaseline() = assertKeepsStyle(paper = Color.WHITE, ink = Color.BLACK)

    @Test
    fun lightTextOnDarkKeepsItsStyleToo() = assertKeepsStyle(paper = Color.rgb(16, 20, 24), ink = Color.rgb(224, 226, 232))

    private fun assertKeepsStyle(paper: Int, ink: Int) {
        val bitmap = Bitmap.createBitmap(1080, 700, Bitmap.Config.ARGB_8888).apply { eraseColor(paper) }
        val canvas = Canvas(bitmap)
        // Letters of different heights: the size must not follow each label's own box.
        val names = listOf("Google", "Startpage", "a new screen", "Bing Visual Search")
        val rows = names.mapIndexed { i, name -> canvas.drawParagraph(listOf(name), 160f, 80f + i * 110, 44f, ink = ink) }
        val heading = canvas.drawParagraph(listOf("Default text search"), 60f, 520f, 60f, weight = 700, ink = ink)
        val button = canvas.drawParagraph(listOf("Choose digital assistant"), 60f, 640f, 38f, weight = 500, ink = ink)
        val labels = translatedLabels(
            bitmap, rows + heading + button,
            listOf(
                "Gúgol", "Página de inicio", "una pantalla nueva", "Búsqueda visual de Bing",
                "Búsqueda de texto predeterminada", "Elegir el asistente digital",
            ),
        )
        val sizes = labels.map { it.layout.paint.textSize }
        for (size in sizes.take(4)) assertEquals(44f, size, 1.5f)
        assertEquals(1, sizes.take(4).distinct().size)
        assertEquals(60f, sizes[4], 2f)
        assertEquals(38f, sizes[5], 1.5f)
        assertEquals(listOf(400, 400, 400, 400, 700, 500), labels.map { it.layout.paint.typeface?.weight ?: 400 })
        val baselines = labels.map { (it.top + it.layout.getLineBaseline(0)).toFloat() }
        listOf(80f, 190f, 300f, 410f, 520f, 640f).zip(baselines).forEach { (expected, actual) -> assertEquals(expected, actual, 1.5f) }
    }

    @Test
    fun labelsOfOneSizeShareTheirSizeAndHeavierWeight() {
        fun style(size: Float, weight: Int) = SourceStyle(size, 0f, Color.BLACK, Color.WHITE, weight = weight)
        val even = evenStyles(
            listOf(style(42f, 500), style(43f, 700), style(41.5f, 500), style(42.5f, 400), style(60f, 700)),
        )
        assertEquals(listOf(500, 500, 500, 400, 700), even.map { it.weight })
        assertEquals(1, even.take(4).map { it.size }.distinct().size)
        assertEquals(60f, even.last().size, 0f)
    }

    @Test
    fun paragraphsKeepTheirLineSpacingUntilTheTranslationNeedsTheRoom() {
        val bitmap = Bitmap.createBitmap(1080, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val lines = listOf("Results open here when the app has", "network access and in your browser", "when it does not.")
        val block = Canvas(bitmap).drawParagraph(lines, 60f, 100f, 40f, pitch = 64f)
        fun label(text: String) = translatedLabels(bitmap, listOf(block), listOf(text)).single()

        val same = label("Los resultados se abren aquí cuando hay red y en el navegador cuando no la hay.").layout
        assertEquals(40f, same.paint.textSize, 1.5f)
        assertTrue(same.lineCount in 2..3)
        assertEquals(64f, (same.getLineBaseline(1) - same.getLineBaseline(0)).toFloat(), 2f)

        // One more line than the original fits by closing up the lines, at the same size.
        val longer = label(
            "Los resultados se abren aquí cuando la aplicación tiene acceso a la red y en su navegador preferido " +
                "cuando no lo tiene por algún motivo.",
        )
        assertEquals(4, longer.layout.lineCount)
        assertEquals(same.paint.textSize, longer.layout.paint.textSize, 2f)
        assertTrue(longer.layout.getLineBaseline(1) - longer.layout.getLineBaseline(0) < 60)
        assertTrue(inkHeight(longer.layout) <= longer.block.bounds.height)
    }

    @Test
    fun aButtonLabelStaysCenteredInsideItsOutline() {
        val bitmap = Bitmap.createBitmap(1080, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val canvas = Canvas(bitmap)
        val block = canvas.drawParagraph(listOf("Cookies and site data"), 110f, 114f, 40f)
        val outline = Paint().apply { style = Paint.Style.STROKE }
        val left = block.bounds.left - 50
        val right = block.bounds.right + 50
        canvas.drawRect(left.toFloat(), 50f, right.toFloat(), 150f, outline)
        for (text in listOf("Cookies", "Cookies y datos del sitio", "Cookies y otros datos guardados del sitio web")) {
            val label = translatedLabels(bitmap, listOf(block), listOf(text)).single()
            val words = label.words()
            val start = words.first().second.left - left
            val end = right - words.last().second.right
            assertTrue("$text: $start $end", start >= 10 && end >= 10 && kotlin.math.abs(start - end) <= 4)
        }
    }

    @Test
    fun onlyDenseScriptsGrowWhenTranslatedIntoLatin() {
        val bitmap = Bitmap.createBitmap(1080, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val title = PixelRegion(160, 40, 400, 84)
        fun size(from: String, to: String) =
            translatedLabels(bitmap, listOf(TranslationBlock(from, title)), listOf(to)).single().layout.paint.textSize
        assertEquals(size("菊花残满地伤", "菊の花が散る") * 1.25f, size("菊花残满地伤", "Chrysanthemums"), 0.5f)
        assertEquals(size("Default search", "默认搜索"), size("Default search", "Búsqueda predeterminada"), 0.5f)
    }

    @Test
    fun translatedHeadingStaysCenteredAndDoesNotCoverAnUnrecognizedIcon() {
        val bitmap = Bitmap.createBitmap(800, 160, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            setPixel(620, 70, Color.BLACK)
        }
        val heading = PixelRegion(320, 50, 480, 110)
        val label = translatedLabels(bitmap, listOf(TranslationBlock("专辑", heading)), listOf("Album title")).single()
        val box = label.block.bounds
        assertTrue(box.right in 481..619)
        assertEquals(bitmap.width, box.left + box.right)
        val layout = label.layout
        assertEquals(layout.width.toFloat(), layout.getLineLeft(0) + layout.getLineRight(0), 1f)
    }

    @Test
    fun neighbouringTranslationsShareTheGapWithoutOverlapping() {
        val bitmap = Bitmap.createBitmap(600, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val first = TranslationBlock("一", PixelRegion(10, 30, 70, 70))
        val second = TranslationBlock("二", PixelRegion(530, 30, 590, 70))
        val (left, right) = translatedLabels(bitmap, listOf(first, second), listOf("First option", "الخيار الثاني"))
        assertTrue(left.block.bounds.right > first.bounds.right)
        assertTrue(right.block.bounds.left < second.bounds.left)
        assertNull(left.block.bounds.intersection(right.block.bounds))
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, right.layout.getParagraphDirection(0))
        assertEquals(590, right.block.bounds.right)
    }

    @Test
    fun backgroundChangesAndAdjacentRowsLimitExpansionAtScreenEdge() {
        val bitmap = Bitmap.createBitmap(320, 160, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
            for (y in 0 until height) setPixel(125, y, Color.DKGRAY)
        }
        val title = TranslationBlock("A", PixelRegion(0, 0, 80, 40))
        val subtitle = TranslationBlock("B", PixelRegion(0, 41, 80, 81))
        val labels = translatedLabels(bitmap, listOf(title, subtitle), listOf("Very long title", "Another long label"))
        for (label in labels) {
            assertTrue(label.block.bounds.right in 81..124)
            assertTrue(inkHeight(label.layout) <= label.block.bounds.height)
        }
        assertNull(labels.first().block.bounds.intersection(labels.last().block.bounds))
    }

    @Test
    fun translatedWordsReplaceTheCoveredOriginalsInReadingOrder() {
        val bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val greeting = PixelRegion(20, 20, 220, 50)
        val price = PixelRegion(20, 80, 120, 110)
        val name = PixelRegion(20, 140, 220, 170)
        val blocks = listOf(TranslationBlock("Good morning", greeting), TranslationBlock("Lisbon", name))
        val labels = translatedLabels(bitmap, blocks, listOf("Buenos días", "Lisbon"))
        // An unchanged reply draws nothing, so its original words stay selectable where they are.
        assertEquals(listOf("Buenos días"), labels.map { it.text })
        val drawn = labels.single().words()
        assertEquals(listOf(0..5, 7..10), drawn.map { it.first })
        // The font's ascent and descent can extend into the clear background.
        val expanded = labels.single().block.bounds
        assertTrue(expanded.top <= greeting.top && expanded.bottom >= greeting.bottom)
        for ((_, bounds, rtl) in drawn) {
            assertTrue(bounds.left >= greeting.left && bounds.right <= greeting.right)
            assertTrue(bounds.top >= expanded.top && bounds.bottom <= expanded.bottom)
            assertFalse(rtl)
        }
        assertTrue(drawn[0].second.right <= drawn[1].second.left)

        val lines = listOf("Good morning" to greeting, "12.50" to price, "Lisbon" to name)
        val base = ResolvedTextOptions(
            lines.map { (text, bounds) -> AssistTextBlock(text, bounds) },
            listOf(
                SelectableWord(0, 0..3, PixelRegion(20, 22, 100, 48), false),
                SelectableWord(0, 5..11, PixelRegion(110, 22, 220, 48), false),
                SelectableWord(1, 0..4, PixelRegion(20, 82, 120, 108), false),
                SelectableWord(2, 0..5, PixelRegion(20, 142, 140, 168), false),
            ),
        )
        // Screen coordinates are twice the image pixels here.
        fun scale(r: PixelRegion) = PixelRegion(r.left * 2, r.top * 2, r.right * 2, r.bottom * 2)
        val merged = withTranslatedText(base.copy(words = base.words.map { it.copy(bounds = scale(it.bounds)) }), labels, ::scale)
        assertEquals(listOf("Buenos", "días", "12.50", "Lisbon"), merged.words.map { merged.blocks[it.block].text.substring(it.characters) })
        assertEquals(scale(drawn[1].second), merged.words[1].bounds)
        assertEquals("Buenos días\n12.50", selectedText(merged.blocks, merged.words, 0..2))
    }

    @Test
    fun textWithoutSpacesStaysSelectableByWordAcrossWrappedLines() {
        val lines = listOf(PixelRegion(0, 0, 120, 30), PixelRegion(0, 30, 120, 60))
        val block = TranslationBlock("Lisbon is the capital and largest city of Portugal", PixelRegion(0, 0, 120, 60), lines)
        val text = "里斯本是葡萄牙的首都和最大城市"
        val layout = fit(block, text)
        assertTrue(layout.lineCount > 1)
        val ranges = selectableRanges(text, layout)
        assertTrue(ranges.size >= 4)
        assertEquals(text, ranges.joinToString("") { text.substring(it) })
        for (range in ranges) assertEquals(layout.getLineForOffset(range.first), layout.getLineForOffset(range.last))
        // Punctuation stays with its word, as it does after OCR.
        val latin = fit(TranslationBlock("x", PixelRegion(0, 0, 400, 30)), "capital, (Lisbon)")
        assertEquals(listOf("capital,", "(Lisbon)"), selectableRanges("capital, (Lisbon)", latin).map { "capital, (Lisbon)".substring(it) })
        val list = "東京、大阪、京都。well-known"
        val oneLine = fit(TranslationBlock("x", PixelRegion(0, 0, 900, 30)), list)
        assertEquals(1, oneLine.lineCount)
        assertEquals(listOf("東京、", "大阪、", "京都。", "well-known"), selectableRanges(list, oneLine).map { list.substring(it) })
    }

    @Test
    fun aPartlyTranslatedLineNeverCopiesTheReplacedWords() {
        val bitmap = Bitmap.createBitmap(400, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val labels = translatedLabels(
            bitmap, listOf(TranslationBlock("Morning meeting", PixelRegion(100, 20, 300, 50))), listOf("Reunión matutina"),
        )
        val base = ResolvedTextOptions(
            listOf(AssistTextBlock("09:00 Morning meeting 15", PixelRegion(10, 20, 360, 50))),
            listOf(
                SelectableWord(0, 0..4, PixelRegion(10, 22, 80, 48), false),
                SelectableWord(0, 6..12, PixelRegion(100, 22, 190, 48), false),
                SelectableWord(0, 14..20, PixelRegion(200, 22, 300, 48), false),
                SelectableWord(0, 22..23, PixelRegion(330, 22, 360, 48), false),
            ),
        )
        val merged = withTranslatedText(base, labels) { it }
        assertEquals(listOf("09:00", "Reunión", "matutina", "15"), merged.words.map { merged.blocks[it.block].text.substring(it.characters) })
        assertEquals("09:00\nReunión matutina\n15", selectedText(merged.blocks, merged.words, merged.words.indices))
    }

    @Test
    fun wrappedYearBlockTranslationReplacesBothLinesAndPreservesSurroundingText() {
        val bitmap = Bitmap.createBitmap(960, 260, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val line1 = row("Das historische Gebäude wurde im Jahr", 100, 40, 860, 80)
        val line2 = row("1897.", 100, 92, 200, 132)
        val outside = row("10:45", 100, 190, 210, 228)
        val blocks = translationBlocks(listOf(line1, line2, outside))
        assertEquals(listOf("Das historische Gebäude wurde im Jahr 1897."), blocks.map { it.text })

        val labels = translatedLabels(bitmap, blocks, listOf("The historic building was built in 1897."))
        assertEquals(1, labels.size)
        val base = ResolvedTextOptions(
            listOf(
                AssistTextBlock(line1.text, line1.bounds),
                AssistTextBlock(line2.text, line2.bounds),
                AssistTextBlock(outside.text, outside.bounds),
            ),
            line1.words.map { SelectableWord(0, it.characters, it.bounds, false) } +
                line2.words.map { SelectableWord(1, it.characters, it.bounds, false) } +
                outside.words.map { SelectableWord(2, it.characters, it.bounds, false) },
        )
        val merged = withTranslatedText(base, labels) { it }
        assertEquals(
            "The historic building was built in 1897.\n10:45",
            selectedText(merged.blocks, merged.words, merged.words.indices),
        )
    }
}
