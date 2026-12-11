package com.snipsearch.ui.overlay

import android.content.ClipboardManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SelectionSearchQueryTest {
    private fun query(selected: String) = SelectionSearchQuery.normalize(selected)

    private fun assertQuery(expected: String, selected: String) = assertEquals(selected, expected, query(selected))

    @Test fun dropsTrailingSentencePunctuation() {
        assertQuery("Thirty-six Views of Mount Fuji", "Thirty-six Views of Mount Fuji.")
        assertQuery("Hokusai", "Hokusai,")
        assertQuery("woodblock print", "woodblock print;")
        assertQuery("known as", "known as:")
        assertQuery("and so on", "and so on...")
        assertQuery("and so on", "and so on…")
        assertQuery("Kanagawa", "  Kanagawa.\n")
        assertQuery("Edo period", "Edo period —")
        assertQuery("Mount Fuji", "...Mount Fuji")
        assertQuery(".NET", "... .NET")
    }

    @Test fun dropsUnmatchedBracketsAndQuotes() {
        assertQuery("Hokusai", "Hokusai),")
        assertQuery("Hokusai", "(Hokusai")
        assertQuery("Great Wave", "Great Wave\".")
        assertQuery("Great Wave", "“Great Wave")
        assertQuery("Great Wave", "Great Wave”.")
        assertQuery("ukiyo-e", "ukiyo-e]")
        assertQuery("Kanagawa-oki nami ura", "«Kanagawa-oki nami ura")
        assertQuery("Hokusai", "Hokusai(")
        assertQuery("print", ")print")
    }

    @Test fun keepsBalancedBracketsAndQuotes() {
        assertQuery("Katsushika Hokusai (1760–1849)", "Katsushika Hokusai (1760–1849).")
        assertQuery("\"The Great Wave\"", "\"The Great Wave\",")
        assertQuery("“The Great Wave”", "“The Great Wave”.")
        assertQuery("(Hokusai)", "(Hokusai)")
        assertQuery("„Die große Welle“", "„Die große Welle“.")
        assertQuery("f(g(x))", "f(g(x)).")
        assertQuery("1) Mount Fuji (Japan)", "1) Mount Fuji (Japan).")
        assertQuery("Mount Fuji (Japan)", ") Mount Fuji (Japan)")
        assertQuery("(1760–1849) and (Hokusai)", "(1760–1849) and (Hokusai)")
        assertQuery("U.S.", "(U.S.")
    }

    @Test fun keepsMeaningfulPunctuation() {
        assertQuery("What is ukiyo-e?", "What is ukiyo-e?")
        assertQuery("Wow!", "Wow!")
        assertQuery("Really?!", "Really?!")
        assertQuery("C++", "C++.")
        assertQuery("C#", "C#,")
        assertQuery("Node.js", "Node.js.")
        assertQuery(".NET", ".NET")
        assertQuery("e.g. prints", "e.g. prints.")
        assertQuery("the U.S.", "the U.S.")
        assertQuery("Ph.D.", "Ph.D.")
        assertQuery("version 1.2", "version 1.2.")
        assertQuery("students’", "students’.")
        assertQuery("¿Qué es?", "¿Qué es?")
    }

    @Test fun keepsUrlsWhole() {
        assertQuery("https://en.wikipedia.org/wiki/The_Great_Wave_off_Kanagawa", "https://en.wikipedia.org/wiki/The_Great_Wave_off_Kanagawa.")
        assertQuery("https://en.wikipedia.org/wiki/Fuji_(disambiguation)", "https://en.wikipedia.org/wiki/Fuji_(disambiguation).")
        assertQuery("https://example.com/a?b=c&d=e", "https://example.com/a?b=c&d=e),")
    }

    @Test fun handlesNonLatinSentencePunctuation() {
        assertQuery("神奈川沖浪裏", "神奈川沖浪裏。")
        assertQuery("富嶽三十六景", "「富嶽三十六景、")
        assertQuery("『富嶽三十六景』", "『富嶽三十六景』。")
        assertQuery("葛饰北斋", "葛饰北斋，")
        assertQuery("कानागावा", "कानागावा।")
        assertQuery("神奈川", "（神奈川")
    }

    @Test fun handlesRightToLeftText() {
        assertQuery("الموجة العظيمة", "الموجة العظيمة.")
        assertQuery("هوكوساي", "هوكوساي،")
        assertQuery("ما هذا؟", "ما هذا؟")
        assertQuery("«الموجة العظيمة»", "«الموجة العظيمة»؛")
        assertQuery("הגל הגדול", "הגל הגדול.")
        assertQuery("הגל הגדול", "‏הגל הגדול.‏")
        assertQuery("کاناگاوا", "کاناگاوا۔")
    }

    @Test fun punctuationOnlySelectionIsNeverEmpty() {
        assertQuery(".", ".")
        assertQuery("…", " … ")
        assertQuery("),", "),")
        assertQuery("。", "。")
        assertNull(query(""))
        assertNull(query(" \n\t"))
        assertNull(query("‏"))
    }

    @Test fun searchGetsNormalizedTextWhileCopyKeepsTheSelection() {
        val selected = "Thirty-six Views of Mount Fuji."
        val submitted = mutableListOf<String>()
        searchSelection(selected, submitted::add)
        assertEquals(listOf("Thirty-six Views of Mount Fuji"), submitted)

        val context = RuntimeEnvironment.getApplication()
        copySelection(context, "label", selected)
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        assertEquals(selected, clip?.getItemAt(0)?.text?.toString())
    }

    @Test fun blankSelectionSubmitsNothing() {
        val submitted = mutableListOf<String>()
        searchSelection("  ", submitted::add)
        assertTrue(submitted.isEmpty())
    }
}
