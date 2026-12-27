package com.snipsearch.textsuite

import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.ui.overlay.CropViewport
import com.snipsearch.ui.overlay.resolveOverlayTextOptions
import com.snipsearch.ui.overlay.selectableWordCanvasRects
import com.snipsearch.ui.overlay.selectedText
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FixtureCatalogPipelineTest {
    @Test
    fun allFixturesRenderDeterministicallyAndPassOraclePipeline() {
        val expectedIds = listOf(
            "light_article_reader",
            "dark_mode_feed",
            "article_with_ads",
            "two_column_layout",
            "app_ui_settings_and_files",
            "chat_messaging_dark",
            "commerce_receipt_entities",
            "code_terminal_dense",
            "social_photo_overlay",
            "multilingual_typography",
            "nontext_icons_negative",
            "landscape_two_pane",
            "occluded_cropped_scaled",
            "cyrillic_article",
            "japanese_article",
            "korean_feed",
            "arabic_article",
            "hebrew_chat",
            "hindi_news",
            "thai_settings",
            "mixed_scripts",
        )
        assertEquals(expectedIds, FixtureCatalog.allIds())

        for (id in expectedIds) {
            FixtureCatalog.render(id).use { first ->
                FixtureCatalog.render(id).use { second ->
                    assertEquals("$id: non-deterministic inputBitmapSha256", first.inputBitmapSha256, second.inputBitmapSha256)
                }

                val spec = first.spec
                val full = PixelRegion(0, 0, spec.width, spec.height)
                if (id == "nontext_icons_negative") {
                    assertTrue("$id must be negative control", spec.isNegativeControl)
                    assertEquals(0, spec.words.size)
                } else {
                    assertFalse("$id must not be negative control", spec.isNegativeControl)
                    assertTrue("$id must have GT words", spec.words.isNotEmpty())
                }

                for (gtWord in spec.words) {
                    assertTrue("$id/$gtWord out of canvas $full", gtWord.inkBounds.left >= 0 && gtWord.inkBounds.top >= 0 && gtWord.inkBounds.right <= spec.width && gtWord.inkBounds.bottom <= spec.height)
                    assertTrue("$id/$gtWord empty box", gtWord.inkBounds.width > 0 && gtWord.inkBounds.height > 0)
                }

                val perfectOcrLines = buildOracleOcrLines(spec)
                val report = TextSuiteScorer.scoreFixture(spec, perfectOcrLines, first.bitmap)

                assertEquals("$id outOfBounds", 0, report.outOfBoundsWordCount)
                assertEquals("$id crossColumnMerges", 0, report.crossColumnMergeCount)
                assertEquals("$id forbiddenEntities", 0, report.forbiddenEntityViolations)
                assertEquals("$id gatedGestures ${report.gestureResults}", report.gatedGesturesTotal, report.gatedGesturesPassed)
                assertEquals("$id qrChecks ${report.qrCheckResults}", report.qrChecksTotal, report.qrChecksPassed)
                assertEquals("$id assistCases ${report.assistCaseResults}", report.assistCorrectionCasesTotal, report.assistCorrectionCasesPassed)
                assertTrue("$id cropChecks ${report.cropCheckResults}", report.cropCheckResults.all { it.passed })

                if (spec.isNegativeControl) {
                    assertEquals(true, report.negativeControlPassed)
                    assertEquals(0, report.falsePositiveWordCount)
                } else {
                    assertEquals("$id exactWord F1", 1.0, report.exactWordMatch.f1 ?: 0.0, 1e-9)
                    assertEquals("$id normalizedCharAccuracy", 1.0, report.normalizedCharAccuracy ?: 0.0, 1e-9)
                    assertEquals("$id recognizedLineRecall", 1.0, report.recognizedLineRecall ?: 0.0, 1e-9)
                    assertEquals("$id readingOrderConcordance", 1.0, report.readingOrderConcordance ?: 0.0, 1e-9)
                    if (spec.expectedEntities.isNotEmpty()) {
                        assertEquals("$id entityF1", 1.0, report.entityF1 ?: 0.0, 1e-9)
                    }
                }
            }
        }
    }

    @Test
    fun rtlAssistFallbackResolvesValidSelectableCanvasRectsWhenOcrEmpty() {
        val full = PixelRegion(0, 0, 1080, 2340)
        val assist = listOf(AssistTextBlock("שלום עולם", PixelRegion(420, 300, 920, 380)))
        val resolved = resolveOverlayTextOptions(
            ocrLines = emptyList(),
            assist = assist,
            region = full,
            imageBounds = full,
            screen = full,
        )
        assertNotNull(resolved)
        val viewport = CropViewport(IntSize(1080, 2340), IntSize(1080, 2340))
        val rects = selectableWordCanvasRects(resolved!!.words, full, viewport)
        assertEquals(2, rects.size)
        rects.forEach { rect ->
            assertTrue(rect.width > 0f && rect.height > 0f)
            assertTrue(rect.left >= 0f && rect.right <= 1080f)
        }
        // Physical visual order is right-to-left: left visual half corresponds to second logical word
        assertTrue(rects[1].left < rects[0].left)
        assertEquals("שלום עולם", selectedText(resolved.blocks, resolved.words, 0..1))
    }

    private fun buildOracleOcrLines(spec: TextFixtureSpec): List<OcrLine> {
        val wordsById = spec.words.associateBy { it.id }
        return spec.lines.map { line ->
            val lineWords = line.wordIds.map { wordsById.getValue(it) }
            val ocrWords = ArrayList<OcrWord>(lineWords.size)
            val text = buildString {
                lineWords.forEachIndexed { idx, w ->
                    if (idx > 0) append(' ')
                    val start = length
                    append(w.text)
                    ocrWords += OcrWord(start until length, w.inkBounds)
                }
            }
            OcrLine(text, ocrWords)
        }
    }
}
