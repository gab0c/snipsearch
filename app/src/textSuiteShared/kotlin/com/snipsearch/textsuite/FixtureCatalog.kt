package com.snipsearch.textsuite

import android.graphics.Color
import android.graphics.Typeface
import com.google.zxing.BarcodeFormat
import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityKind
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion

internal object FixtureCatalog {
    data class FixtureEntry(
        val id: String,
        val isNegativeControl: Boolean,
        val build: () -> RenderedFixture,
    )

    // Order must match DEFAULT_CATALOG_ORDER in scripts/run-text-suite.py.
    private val entries: List<FixtureEntry> = listOf(
        FixtureEntry("light_article_reader", isNegativeControl = false, build = ::buildLightArticleReader),
        FixtureEntry("dark_mode_feed", isNegativeControl = false, build = ::buildDarkModeFeed),
        FixtureEntry("article_with_ads", isNegativeControl = false, build = ::buildArticleWithAds),
        FixtureEntry("two_column_layout", isNegativeControl = false, build = ::buildTwoColumnLayout),
        FixtureEntry("app_ui_settings_and_files", isNegativeControl = false, build = ::buildAppUiSettingsAndFiles),
        FixtureEntry("chat_messaging_dark", isNegativeControl = false, build = ::buildChatMessagingDark),
        FixtureEntry("commerce_receipt_entities", isNegativeControl = false, build = ::buildCommerceReceiptEntities),
        FixtureEntry("code_terminal_dense", isNegativeControl = false, build = ::buildCodeTerminalDense),
        FixtureEntry("social_photo_overlay", isNegativeControl = false, build = ::buildSocialPhotoOverlay),
        FixtureEntry("multilingual_typography", isNegativeControl = false, build = ::buildMultilingualTypography),
        FixtureEntry("nontext_icons_negative", isNegativeControl = true, build = ::buildNonTextIconsNegative),
        FixtureEntry("landscape_two_pane", isNegativeControl = false, build = ::buildLandscapeTwoPane),
        FixtureEntry("occluded_cropped_scaled", isNegativeControl = false, build = ::buildOccludedCroppedScaled),
        FixtureEntry("cyrillic_article", isNegativeControl = false, build = ::buildCyrillicArticle),
        FixtureEntry("japanese_article", isNegativeControl = false, build = ScriptFixtures::buildJapaneseArticle),
        FixtureEntry("korean_feed", isNegativeControl = false, build = ScriptFixtures::buildKoreanFeed),
        FixtureEntry("arabic_article", isNegativeControl = false, build = ScriptFixtures::buildArabicArticle),
        FixtureEntry("hebrew_chat", isNegativeControl = false, build = ScriptFixtures::buildHebrewChat),
        FixtureEntry("hindi_news", isNegativeControl = false, build = ScriptFixtures::buildHindiNews),
        FixtureEntry("thai_settings", isNegativeControl = false, build = ScriptFixtures::buildThaiSettings),
        FixtureEntry("mixed_scripts", isNegativeControl = false, build = ScriptFixtures::buildMixedScripts),
    )

    fun allIds(): List<String> = entries.map { it.id }

    fun entry(id: String): FixtureEntry = entries.firstOrNull { it.id == id }
        ?: throw IllegalArgumentException("Unknown fixture id: $id")

    fun render(id: String): RenderedFixture = entry(id).build()

    private fun wordBox(spec: TextFixtureSpec, regionId: String, text: String): PixelRegion =
        spec.words.first { it.regionId == regionId && it.text == text }.inkBounds

    private fun lineSpanBox(spec: TextFixtureSpec, regionId: String, containsWord: String): PixelRegion {
        val word = spec.words.first { it.regionId == regionId && it.text == containsWord }
        return spec.lines.first { it.id == word.lineId }.bounds
    }

    internal fun dragLineLtr(
        id: String,
        spec: TextFixtureSpec,
        regionId: String,
        containsWord: String,
        expectedText: String? = null,
        forbiddenLeakTerms: List<String> = emptyList(),
        expectation: GestureExpectation = GestureExpectation.GATED_PASS,
        viewportOverride: ViewportConfig? = null,
        scaleToScreen: Float = 1f,
    ): GestureCase {
        val box = lineSpanBox(spec, regionId, containsWord)
        val line = spec.lines.first { it.id == spec.words.first { w -> w.regionId == regionId && w.text == containsWord }.lineId }
        val y = 0.5f * (box.top + box.bottom) * scaleToScreen
        return GestureCase(
            id = id,
            kind = GestureCaseKind.DRAG_LTR,
            expectation = expectation,
            screenPoints = listOf(
                ((box.left + 8f) * scaleToScreen) to y,
                ((box.right - 8f) * scaleToScreen) to y,
            ),
            expectedText = expectedText ?: line.text,
            viewportOverride = viewportOverride,
            forbiddenLeakTerms = forbiddenLeakTerms,
        )
    }

    internal fun dragLineRtl(
        id: String,
        spec: TextFixtureSpec,
        regionId: String,
        containsWord: String,
        forbiddenLeakTerms: List<String> = emptyList(),
    ): GestureCase {
        val word = spec.words.first { it.regionId == regionId && it.text == containsWord }
        val line = spec.lines.first { it.id == word.lineId }
        val box = line.bounds
        val y = 0.5f * (box.top + box.bottom)
        return GestureCase(
            id = id,
            kind = GestureCaseKind.DRAG_RTL,
            expectation = GestureExpectation.GATED_PASS,
            screenPoints = listOf(
                (box.right - 8f) to y,
                (box.left + 8f) to y,
            ),
            expectedText = line.text,
            forbiddenLeakTerms = forbiddenLeakTerms,
        )
    }

    internal fun tapWord(
        id: String,
        spec: TextFixtureSpec,
        regionId: String,
        text: String,
        viewportOverride: ViewportConfig? = null,
        scaleToScreen: Float = 1f,
    ): GestureCase {
        val box = wordBox(spec, regionId, text)
        return GestureCase(
            id = id,
            kind = GestureCaseKind.TAP_WORD,
            expectation = GestureExpectation.GATED_PASS,
            screenPoints = listOf(
                (0.5f * (box.left + box.right) * scaleToScreen) to (0.5f * (box.top + box.bottom) * scaleToScreen),
            ),
            expectedText = text,
            viewportOverride = viewportOverride,
        )
    }

    private fun dragTwoConsecutiveLines(
        id: String,
        spec: TextFixtureSpec,
        regionId: String,
        wordInFirstLine: String,
        wordInSecondLine: String,
        forbiddenLeakTerms: List<String> = emptyList(),
    ): GestureCase {
        val w1 = spec.words.first { it.regionId == regionId && it.text == wordInFirstLine }
        val l1 = spec.lines.first { it.id == w1.lineId }
        val l1Words = spec.words.filter { it.lineId == l1.id }
        val w2 = spec.words.first { it.regionId == regionId && it.text == wordInSecondLine }
        val l2 = spec.lines.first { it.id == w2.lineId }
        val l2Words = spec.words.filter { it.lineId == l2.id }
        val y1 = 0.5f * (l1.bounds.top + l1.bounds.bottom)
        val y2 = 0.5f * (l2.bounds.top + l2.bounds.bottom)
        val startX = (l1Words.first().inkBounds.left + 10f).coerceAtMost(l1Words.first().inkBounds.right - 2f)
        val endX = (l2Words.last().inkBounds.right - 10f).coerceAtLeast(l2Words.last().inkBounds.left + 2f)
        return GestureCase(
            id = id,
            kind = GestureCaseKind.DRAG_MULTILINE,
            expectation = GestureExpectation.GATED_PASS,
            screenPoints = listOf(
                startX to y1,
                endX to y2,
            ),
            expectedText = "${l1.text}\n${l2.text}",
            forbiddenLeakTerms = forbiddenLeakTerms,
        )
    }

    private fun lassoBox(id: String, box: PixelRegion): GestureCase {
        val l = (box.left + 12).toFloat()
        val t = (box.top + 12).toFloat()
        val r = (box.right - 12).toFloat()
        val b = (box.bottom - 12).toFloat()
        return GestureCase(
            id = id,
            kind = GestureCaseKind.LASSO_IMAGE,
            expectation = GestureExpectation.GATED_PASS,
            screenPoints = listOf(l to t, r to t, r to b, l to b, l to t),
            expectImageCrop = true,
        )
    }

    internal fun buildLightArticleReader(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(w, h, "light_article_reader", "Light Mode Article Reader", FixtureCategory.LIGHT_MODE, darkMode = false)
        r.fillSolid(Color.rgb(252, 252, 250))

        val ink = Color.rgb(17, 24, 39)
        val body = Color.rgb(31, 41, 55)
        val muted = Color.rgb(75, 85, 99)
        val linkBlue = Color.rgb(29, 78, 216)
        val serifBold = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

        r.drawTextBlock("Local Vision Benchmarks", 64f, 110f, 952, 54f, ink, "headline", RegionRole.HEADLINE, typeface = serifBold)
        r.drawTextBlock("Offline verification without telemetry or cloud uploads", 64f, 200f, 952, 34f, muted, "subhead", RegionRole.HEADLINE, typeface = sans)
        r.drawTextBlock("By Elena Park • November 2026 • 4 min read", 64f, 286f, 952, 28f, muted, "meta", RegionRole.UI_CHROME, typeface = sans)
        r.drawDivider(64f, 348f, 1016f, Color.rgb(226, 232, 240), 2f)

        r.drawTextBlock("Private assistants keep screen pixels inside", 64f, 400f, 952, 36f, body, "para_1", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("volatile memory during user triggered checks.", 64f, 468f, 952, 36f, body, "para_1", RegionRole.ARTICLE_BODY, typeface = sans)

        r.drawTextBlock("Accurate bounding boxes ensure tapping a label", 64f, 590f, 952, 36f, body, "para_2", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("selects only the intended phrase on screen.", 64f, 658f, 952, 36f, body, "para_2", RegionRole.ARTICLE_BODY, typeface = sans)

        r.drawTextBlock("Full architecture notes remain available offline", 64f, 780f, 952, 36f, body, "para_3", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("https://example.org/privacy/guide", 64f, 864f, 952, 34f, linkBlue, "link_row", RegionRole.ARTICLE_BODY, typeface = sans, underlineColor = linkBlue)

        r.drawTextBlock("Figure 1: Deterministic canvas verification pass.", 64f, 980f, 952, 30f, muted, "caption", RegionRole.CAPTION_OVERLAY, typeface = sans)
        r.drawTextBlock("Page 1 of 4 • Offline Archive", 64f, 2140f, 952, 28f, muted, "footer", RegionRole.FOOTER, typeface = sans)

        r.addExpectedEntities(DetectedEntity(EntityKind.URL, "https://example.org/privacy/guide"))

        return r.build { spec ->
            spec.copy(
                gestureCases = listOf(
                    tapWord("light_headline_tap", spec, "headline", "Benchmarks"),
                    dragLineLtr("light_body_ltr", spec, "para_1", "pixels", forbiddenLeakTerms = listOf("caption", "Archive")),
                    dragLineRtl("light_body_rtl", spec, "para_2", "intended"),
                    dragTwoConsecutiveLines("light_para_multiline", spec, "para_1", "Private", "checks."),
                ),
            )
        }
    }

    internal fun buildDarkModeFeed(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(w, h, "dark_mode_feed", "Dark Mode Reader Feed", FixtureCategory.DARK_MODE, darkMode = true)
        r.fillSolid(Color.rgb(15, 23, 42))

        val cardBg = Color.rgb(30, 41, 59)
        val border = Color.rgb(51, 65, 85)
        val bright = Color.rgb(248, 250, 252)
        val soft = Color.rgb(203, 213, 225)
        val accent = Color.rgb(96, 165, 250)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        val bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)

        r.drawTextBlock("Daily Security Digest", 56f, 96f, 820, 48f, bright, "app_bar", RegionRole.HEADLINE, typeface = bold)
        r.drawIcon(TextLayoutRecorder.IconKind.SEARCH_LENS, 980f, 122f, 24f, soft, "feed_search_icon")
        r.drawDivider(48f, 184f, 1032f, border, 2f)

        // Card 1
        r.drawCard(48f, 224f, 1032f, 650f, cardBg, radius = 24f, strokeColor = border)
        r.drawTextBlock("Hardware Keystore Attestation", 84f, 268f, 900, 40f, bright, "card_1", RegionRole.HEADLINE, typeface = bold)
        r.drawTextBlock("StrongBox isolates credential keys inside dedicated silicon", 84f, 344f, 900, 32f, soft, "card_1", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("while requiring unlocked device confirmation on every read.", 84f, 404f, 900, 32f, soft, "card_1", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("SECURITY • 12m ago", 84f, 540f, 600, 28f, accent, "card_1_meta", RegionRole.UI_CHROME, typeface = bold)

        // Card 2
        r.drawCard(48f, 696f, 1032f, 1122f, cardBg, radius = 24f, strokeColor = border)
        r.drawTextBlock("Zero Disk Screen Captures", 84f, 740f, 900, 40f, bright, "card_2", RegionRole.HEADLINE, typeface = bold)
        r.drawTextBlock("Frames remain exclusively inside heap memory buffers", 84f, 816f, 900, 32f, soft, "card_2", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("and zero out immediately when dismissing the overlay.", 84f, 876f, 900, 32f, soft, "card_2", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("PRIVACY • 34m ago", 84f, 1012f, 600, 28f, accent, "card_2_meta", RegionRole.UI_CHROME, typeface = bold)

        // Card 3
        r.drawCard(48f, 1168f, 1032f, 1594f, cardBg, radius = 24f, strokeColor = border)
        r.drawTextBlock("Compact Quantized Models", 84f, 1212f, 900, 40f, bright, "card_3", RegionRole.HEADLINE, typeface = bold)
        r.drawTextBlock("Int8 detection weights preserve recall while cutting mobile latency.", 84f, 1288f, 900, 32f, soft, "card_3", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("PERFORMANCE • 1h ago", 84f, 1484f, 600, 28f, accent, "card_3_meta", RegionRole.UI_CHROME, typeface = bold)

        return r.build { spec ->
            spec.copy(
                gestureCases = listOf(
                    tapWord("dark_feed_headline_tap", spec, "card_1", "Attestation"),
                    dragLineLtr("dark_feed_body_ltr", spec, "card_2", "exclusively", forbiddenLeakTerms = listOf("Compact", "StrongBox")),
                    dragTwoConsecutiveLines("dark_feed_multiline", spec, "card_1", "StrongBox", "read."),
                ),
            )
        }
    }

    internal fun buildArticleWithAds(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(w, h, "article_with_ads", "Editorial Article Mixed With Ads", FixtureCategory.ADS_MIXED, darkMode = false)
        r.fillSolid(Color.rgb(250, 250, 249))

        val ink = Color.rgb(24, 24, 27)
        val body = Color.rgb(63, 63, 70)
        val bannerBg = Color.rgb(254, 243, 199)
        val bannerStroke = Color.rgb(245, 158, 11)
        val adCardBg = Color.rgb(239, 246, 255)
        val adStroke = Color.rgb(147, 197, 253)
        val bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

        // Top editorial
        r.drawTextBlock("Editorial Privacy Report", 56f, 88f, 968, 48f, ink, "editorial_top", RegionRole.HEADLINE, typeface = bold)
        r.drawTextBlock("Independent audits confirm clean memory scrubbing behavior.", 56f, 174f, 968, 34f, body, "editorial_top", RegionRole.ARTICLE_BODY, typeface = sans)

        // Contrasting banner ad
        r.drawCard(48f, 256f, 1032f, 444f, bannerBg, radius = 16f, strokeColor = bannerStroke)
        r.drawTextBlock("Cloud Backup Promo • 40 Percent Off", 80f, 290f, 760, 34f, Color.rgb(146, 64, 14), "ad_banner", RegionRole.AD_BANNER, typeface = bold)
        r.drawTextBlock("Install Banner Utility Now", 80f, 358f, 600, 30f, Color.rgb(120, 53, 15), "ad_banner", RegionRole.AD_BANNER, typeface = sans)
        r.drawIcon(TextLayoutRecorder.IconKind.GEAR, 964f, 320f, 22f, Color.rgb(146, 64, 14), "banner_ad_info")

        // Mid editorial
        r.drawTextBlock("Selective Extraction Rules", 56f, 510f, 968, 42f, ink, "editorial_mid", RegionRole.HEADLINE, typeface = bold)
        r.drawTextBlock("Assist hierarchy hints never leak across neighboring ad banners.", 56f, 588f, 968, 34f, body, "editorial_mid", RegionRole.ARTICLE_BODY, typeface = sans)

        // Native ad card with textured promo artwork
        r.drawCard(48f, 684f, 1032f, 1280f, adCardBg, radius = 20f, strokeColor = adStroke)
        r.drawTextBlock("Sponsored", 80f, 718f, 300, 28f, Color.rgb(37, 99, 235), "ad_card", RegionRole.AD_CARD, typeface = bold)
        val adArtwork = PixelRegion(80, 774, 1000, 1094)
        r.drawTexturedPanel(adArtwork.left.toFloat(), adArtwork.top.toFloat(), adArtwork.right.toFloat(), adArtwork.bottom.toFloat(), seed = 91, darkBase = false)
        r.addNonTextZone("native_ad_artwork", "ad_photo_panel", adArtwork)
        r.drawTextBlock("Fast Express VPN Trial Today", 80f, 1134f, 900, 34f, ink, "ad_card", RegionRole.AD_CARD, typeface = bold)

        // Bottom editorial
        r.drawTextBlock("Users stay in direct control of every uploaded image crop.", 56f, 1360f, 968, 34f, body, "editorial_bottom", RegionRole.ARTICLE_BODY, typeface = sans)

        return r.build { spec ->
            spec.copy(
                gestureCases = listOf(
                    dragLineLtr("ads_editorial_ltr", spec, "editorial_mid", "hierarchy", forbiddenLeakTerms = listOf("Promo", "Banner", "Express")),
                    tapWord("ads_sponsored_tap", spec, "ad_card", "Sponsored"),
                    lassoBox("ads_artwork_lasso", adArtwork),
                ),
            )
        }
    }

    internal fun buildTwoColumnLayout(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(
            width = w,
            height = h,
            id = "two_column_layout",
            title = "Two-Column Comparison & Repeated Labels",
            category = FixtureCategory.MULTI_COLUMN,
            darkMode = false,
        )
        r.fillSolid(Color.rgb(248, 250, 252))

        val titlePaintColor = Color.rgb(15, 23, 42)
        val bodyColor = Color.rgb(30, 41, 59)
        val mutedColor = Color.rgb(71, 85, 105)
        val accentColor = Color.rgb(29, 78, 216)
        val cardBg = Color.WHITE
        val border = Color.rgb(203, 213, 225)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        val bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)

        r.drawTextBlock(
            "Two-Column Storage Overview", 48f, 96f, 984, 52f, titlePaintColor,
            regionId = "header", role = RegionRole.HEADLINE, typeface = bold,
        )
        r.drawTextBlock(
            "Compare left and right device profiles side by side.", 48f, 174f, 984, 34f, mutedColor,
            regionId = "header", role = RegionRole.ARTICLE_BODY, typeface = sans,
        )
        r.drawDivider(48f, 234f, 1032f, border, 2f)

        val leftX = 44f
        val colWidth = 440
        val rightX = 596f
        val colTopY = 264f
        val colBotY = 1410f
        r.drawCard(28f, colTopY, 516f, colBotY, cardBg, radius = 20f, strokeColor = border, strokeWidth = 2f)
        r.drawCard(564f, colTopY, 1052f, colBotY, cardBg, radius = 20f, strokeColor = border, strokeWidth = 2f)
        r.addColumnGutter("main_gutter", leftColRightX = 508, rightColLeftX = 572, topY = colTopY.toInt(), bottomY = colBotY.toInt())

        r.drawTextBlock("Local Storage", leftX, 300f, colWidth, 40f, accentColor, "col_left", RegionRole.COLUMN_LEFT, columnIndex = 0, typeface = bold)
        r.drawTextBlock("Downloads", leftX, 376f, colWidth, 36f, titlePaintColor, "col_left", RegionRole.COLUMN_LEFT, columnIndex = 0, typeface = bold)
        r.drawTextBlock("Settings", leftX, 444f, colWidth, 36f, bodyColor, "col_left", RegionRole.COLUMN_LEFT, columnIndex = 0, typeface = sans)
        r.drawTextBlock("Backup", leftX, 512f, colWidth, 36f, bodyColor, "col_left", RegionRole.COLUMN_LEFT, columnIndex = 0, typeface = sans)
        r.drawTextBlock("Left column guide line one", leftX, 608f, colWidth, 34f, bodyColor, "col_left", RegionRole.COLUMN_LEFT, columnIndex = 0, typeface = sans)
        r.drawTextBlock("Select left words cleanly", leftX, 684f, colWidth, 34f, bodyColor, "col_left", RegionRole.COLUMN_LEFT, columnIndex = 0, typeface = sans)
        r.drawTextBlock("Verify gutter isolation works", leftX, 760f, colWidth, 34f, bodyColor, "col_left", RegionRole.COLUMN_LEFT, columnIndex = 0, typeface = sans)
        r.drawTextBlock("Archive snapshots monthly", leftX, 836f, colWidth, 34f, mutedColor, "col_left", RegionRole.COLUMN_LEFT, columnIndex = 0, typeface = sans)

        r.drawTextBlock("Cloud Sync", rightX, 300f, colWidth, 40f, accentColor, "col_right", RegionRole.COLUMN_RIGHT, columnIndex = 1, typeface = bold)
        r.drawTextBlock("Downloads", rightX, 376f, colWidth, 36f, titlePaintColor, "col_right", RegionRole.COLUMN_RIGHT, columnIndex = 1, typeface = bold)
        r.drawTextBlock("Settings", rightX, 444f, colWidth, 36f, bodyColor, "col_right", RegionRole.COLUMN_RIGHT, columnIndex = 1, typeface = sans)
        r.drawTextBlock("Backup", rightX, 512f, colWidth, 36f, bodyColor, "col_right", RegionRole.COLUMN_RIGHT, columnIndex = 1, typeface = sans)
        r.drawTextBlock("Right column notes row one", rightX, 608f, colWidth, 34f, bodyColor, "col_right", RegionRole.COLUMN_RIGHT, columnIndex = 1, typeface = sans)
        r.drawTextBlock("Keep right words separate", rightX, 684f, colWidth, 34f, bodyColor, "col_right", RegionRole.COLUMN_RIGHT, columnIndex = 1, typeface = sans)
        r.drawTextBlock("Avoid cross column merges", rightX, 760f, colWidth, 34f, bodyColor, "col_right", RegionRole.COLUMN_RIGHT, columnIndex = 1, typeface = sans)
        r.drawTextBlock("Encrypt remote bundles", rightX, 836f, colWidth, 34f, mutedColor, "col_right", RegionRole.COLUMN_RIGHT, columnIndex = 1, typeface = sans)

        r.drawTexturedPanel(80f, 1480f, 520f, 1800f, seed = 42, darkBase = false)
        r.addNonTextZone("sample_graphic_panel", "photo_panel", PixelRegion(80, 1480, 520, 1800))

        return r.build { baseSpec ->
            val dlLeft = wordBox(baseSpec, "col_left", "Downloads")
            val leftGuideBox = lineSpanBox(baseSpec, "col_left", "guide")
            val leftTargetBox = lineSpanBox(baseSpec, "col_left", "cleanly")
            val rightTargetBox = lineSpanBox(baseSpec, "col_right", "separate")

            val leftY = 0.5f * (leftTargetBox.top + leftTargetBox.bottom)
            val rightY = 0.5f * (rightTargetBox.top + rightTargetBox.bottom)
            val midLeftX = 0.5f * (leftGuideBox.left + leftTargetBox.right)

            baseSpec.copy(
                gestureCases = listOf(
                    GestureCase(
                        id = "left_col_single_line_ltr",
                        kind = GestureCaseKind.DRAG_LTR,
                        expectation = GestureExpectation.GATED_PASS,
                        screenPoints = listOf((leftTargetBox.left + 8f) to leftY, (leftTargetBox.right - 8f) to leftY),
                        expectedText = "Select left words cleanly",
                        forbiddenLeakTerms = listOf("Keep", "right", "separate", "Right"),
                    ),
                    GestureCase(
                        id = "left_col_repeated_label_tap",
                        kind = GestureCaseKind.TAP_WORD,
                        expectation = GestureExpectation.GATED_PASS,
                        screenPoints = listOf((0.5f * (dlLeft.left + dlLeft.right)) to (0.5f * (dlLeft.top + dlLeft.bottom))),
                        expectedText = "Downloads",
                    ),
                    GestureCase(
                        id = "cropped_scaled_right_col_drag",
                        kind = GestureCaseKind.DRAG_LTR,
                        expectation = GestureExpectation.GATED_PASS,
                        screenPoints = listOf(((rightTargetBox.left + 8f) * 2f) to (rightY * 2f), ((rightTargetBox.right - 8f) * 2f) to (rightY * 2f)),
                        expectedText = "Keep right words separate",
                        viewportOverride = ViewportConfig(
                            cropRegion = PixelRegion(540, 260, 1080, 1100),
                            imageBounds = PixelRegion(0, 0, w, h),
                            screenBounds = PixelRegion(0, 0, w * 2, h * 2),
                            canvasWidth = w,
                            canvasHeight = h,
                            density = TextSuiteVersions.PINNED_DENSITY,
                        ),
                        forbiddenLeakTerms = listOf("Select", "left", "cleanly"),
                    ),
                    GestureCase(
                        id = "graphic_card_lasso",
                        kind = GestureCaseKind.LASSO_IMAGE,
                        expectation = GestureExpectation.GATED_PASS,
                        screenPoints = listOf(90f to 1490f, 510f to 1490f, 510f to 1790f, 90f to 1790f, 90f to 1490f),
                        expectImageCrop = true,
                    ),
                    GestureCase(
                        id = "interleaved_two_col_vertical_drag",
                        kind = GestureCaseKind.DRAG_MULTILINE,
                        expectation = GestureExpectation.KNOWN_LIMITATION,
                        screenPoints = listOf(midLeftX to (0.5f * (leftGuideBox.top + leftGuideBox.bottom)), midLeftX to leftY),
                        expectedText = "Left column guide line one\nSelect left words cleanly",
                        forbiddenLeakTerms = listOf("Right", "column", "notes", "row"),
                    ),
                ),
            )
        }
    }

    internal fun buildAppUiSettingsAndFiles(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(w, h, "app_ui_settings_and_files", "App UI Settings, Toggles, Chips & Files", FixtureCategory.APP_UI, darkMode = false)
        r.fillSolid(Color.rgb(248, 250, 252))

        val ink = Color.rgb(15, 23, 42)
        val muted = Color.rgb(71, 85, 105)
        val accent = Color.rgb(37, 99, 235)
        val cardBg = Color.WHITE
        val border = Color.rgb(203, 213, 225)
        val bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

        // Top app bar
        r.drawIcon(TextLayoutRecorder.IconKind.BACK_ARROW, 84f, 120f, 24f, ink, "ui_back")
        r.drawTextBlock("Storage Settings", 156f, 92f, 640, 44f, ink, "app_bar", RegionRole.UI_CHROME, typeface = bold)
        r.drawIcon(TextLayoutRecorder.IconKind.SEARCH_LENS, 900f, 120f, 22f, ink, "ui_search")
        r.drawIcon(TextLayoutRecorder.IconKind.GEAR, 996f, 120f, 22f, ink, "ui_gear")
        r.drawDivider(0f, 190f, w.toFloat(), border, 2f)

        // Filter chips row
        val chipLabels = listOf("All", "Documents", "Photos", "Archives")
        val chipXs = listOf(48f, 200f, 480f, 730f)
        val chipWidths = listOf(120f, 250f, 220f, 250f)
        chipLabels.forEachIndexed { idx, label ->
            val bg = if (idx == 0) Color.rgb(219, 234, 254) else cardBg
            val fg = if (idx == 0) accent else ink
            r.drawCard(chipXs[idx], 230f, chipXs[idx] + chipWidths[idx], 304f, bg, radius = 36f, strokeColor = border)
            r.drawTextBlock(label, chipXs[idx] + 28f, 248f, chipWidths[idx].toInt() - 40, 30f, fg, "chips_$label", RegionRole.UI_CHROME, typeface = bold)
        }

        // Settings toggles section
        r.drawCard(48f, 354f, 1032f, 820f, cardBg, radius = 24f, strokeColor = border)
        val settingsTitles = listOf("Network Fallback", "Strict Ephemeral Cookies", "Unlocked Keystore Guard")
        val settingsStates = listOf(true, false, true)
        settingsTitles.forEachIndexed { idx, title ->
            val rowY = 396f + idx * 144f
            r.drawTextBlock(title, 84f, rowY, 680, 34f, ink, "setting_row_$idx", RegionRole.UI_CHROME, typeface = bold)
            r.drawTextBlock(if (settingsStates[idx]) "Enabled" else "Details", 84f, rowY + 48f, 400, 28f, muted, "setting_sub_$idx", RegionRole.UI_CHROME, typeface = sans)
            r.drawToggle(
                cx = 924f,
                cy = rowY + 34f,
                checked = settingsStates[idx],
                trackColor = if (settingsStates[idx]) accent else Color.rgb(148, 163, 184),
                thumbColor = Color.WHITE,
                id = "toggle_$idx",
            )
            r.drawIcon(TextLayoutRecorder.IconKind.CHEVRON_RIGHT, 996f, rowY + 34f, 16f, muted, "chevron_$idx")
        }

        // Files list with checkboxes and truncated filenames
        r.drawCard(48f, 876f, 1032f, 1460f, cardBg, radius = 24f, strokeColor = border)
        val fileRows = listOf(
            "audit_report_2026...pdf" to "1.4 MB • Enabled",
            "hardware_backup_key..." to "84 KB • Details",
            "receipt_archive_04.png" to "3.2 MB • Details",
        )
        fileRows.forEachIndexed { idx, (name, meta) ->
            val fy = 924f + idx * 168f
            r.drawCheckbox(98f, fy + 26f, 36f, idx == 0, muted, accent, "file_cb_$idx")
            r.drawTextBlock(name, 148f, fy, 780, 32f, ink, "file_row_$idx", RegionRole.UI_CHROME, typeface = bold)
            r.drawTextBlock(meta, 148f, fy + 48f, 780, 28f, muted, "file_meta_$idx", RegionRole.UI_CHROME, typeface = sans)
        }

        return r.build { spec ->
            spec.copy(
                gestureCases = listOf(
                    tapWord("appui_chip_tap", spec, "chips_Documents", "Documents"),
                    dragLineLtr("appui_title_drag", spec, "app_bar", "Storage"),
                    tapWord("appui_file_tap", spec, "file_row_2", "receipt_archive_04.png"),
                ),
            )
        }
    }

    internal fun buildChatMessagingDark(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(w, h, "chat_messaging_dark", "Dark Chat Thread With Bubbles & Timestamps", FixtureCategory.CHAT, darkMode = true)
        r.fillSolid(Color.rgb(17, 24, 39))

        val incomingBg = Color.rgb(31, 41, 55)
        val outgoingBg = Color.rgb(15, 118, 110)
        val textWhite = Color.rgb(248, 250, 252)
        val muted = Color.rgb(156, 163, 175)
        val linkCyan = Color.rgb(103, 232, 249)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        val bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)

        r.drawIcon(TextLayoutRecorder.IconKind.BACK_ARROW, 72f, 110f, 22f, textWhite, "chat_back")
        r.drawTextBlock("Marcus Lin", 136f, 80f, 600, 40f, textWhite, "chat_header", RegionRole.HEADLINE, typeface = bold)
        r.drawTextBlock("Encrypted session active", 136f, 134f, 600, 26f, muted, "chat_header_sub", RegionRole.UI_CHROME, typeface = sans)
        r.drawDivider(0f, 192f, w.toFloat(), Color.rgb(55, 65, 81), 2f)

        // Incoming bubble 1
        r.drawCard(52f, 244f, 820f, 434f, incomingBg, radius = 26f)
        r.drawTextBlock("Can you share the checklist link?", 84f, 280f, 700, 34f, textWhite, "msg_in_1", RegionRole.CHAT_BUBBLE, typeface = sans)
        r.drawTextBlock("14:22", 710f, 368f, 90, 24f, muted, "msg_in_1_time", RegionRole.UI_CHROME, typeface = sans)

        // Outgoing bubble 1 (multi-line + URL)
        r.drawCard(216f, 480f, 1028f, 740f, outgoingBg, radius = 26f)
        r.drawTextBlock("Yes! Updated notes are posted below", 248f, 514f, 748, 34f, textWhite, "msg_out_1", RegionRole.CHAT_BUBBLE, typeface = sans)
        r.drawTextBlock("https://docs.example.org/notes", 248f, 586f, 748, 34f, linkCyan, "msg_out_1_url", RegionRole.CHAT_BUBBLE, typeface = sans)
        r.drawTextBlock("14:25", 900f, 676f, 96, 24f, Color.rgb(204, 251, 241), "msg_out_1_time", RegionRole.UI_CHROME, typeface = sans)

        // Short incoming bubble 2
        r.drawCard(52f, 788f, 520f, 940f, incomingBg, radius = 26f)
        r.drawTextBlock("Verified locally", 84f, 826f, 400, 34f, textWhite, "msg_in_2", RegionRole.CHAT_BUBBLE, typeface = bold)
        r.drawTextBlock("14:26", 408f, 886f, 90, 24f, muted, "msg_in_2_time", RegionRole.UI_CHROME, typeface = sans)

        // Outgoing bubble 2
        r.drawCard(320f, 988f, 1028f, 1178f, outgoingBg, radius = 26f)
        r.drawTextBlock("Perfect. Closing session now.", 354f, 1026f, 640, 34f, textWhite, "msg_out_2", RegionRole.CHAT_BUBBLE, typeface = sans)
        r.drawTextBlock("14:28", 900f, 1114f, 96, 24f, Color.rgb(204, 251, 241), "msg_out_2_time", RegionRole.UI_CHROME, typeface = sans)

        r.addExpectedEntities(
            DetectedEntity(EntityKind.DATE_TIME, "14:22"),
            DetectedEntity(EntityKind.URL, "https://docs.example.org/notes"),
            DetectedEntity(EntityKind.DATE_TIME, "14:25"),
            DetectedEntity(EntityKind.DATE_TIME, "14:26"),
            DetectedEntity(EntityKind.DATE_TIME, "14:28"),
        )

        return r.build { spec ->
            spec.copy(
                gestureCases = listOf(
                    dragLineLtr("chat_incoming_ltr", spec, "msg_in_1", "checklist", forbiddenLeakTerms = listOf("Marcus", "Verified")),
                    dragLineLtr("chat_outgoing_ltr", spec, "msg_out_1", "Updated"),
                    tapWord("chat_short_tap", spec, "msg_in_2", "Verified"),
                ),
            )
        }
    }

    internal fun buildCommerceReceiptEntities(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(w, h, "commerce_receipt_entities", "Commerce Receipt, Entities, QR & Barcode", FixtureCategory.COMMERCE_ENTITIES, darkMode = false)
        r.fillSolid(Color.rgb(241, 245, 249))

        val cardBg = Color.WHITE
        val border = Color.rgb(203, 213, 225)
        val ink = Color.rgb(15, 23, 42)
        val muted = Color.rgb(71, 85, 105)
        val accent = Color.rgb(29, 78, 216)
        val bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

        r.drawCard(56f, 80f, 1024f, 2080f, cardBg, radius = 28f, strokeColor = border)
        r.drawTextBlock("Northwind Electronics Receipt", 96f, 128f, 888, 44f, ink, "receipt_header", RegionRole.HEADLINE, typeface = bold)
        r.drawTextBlock("Date: 2026-11-28", 96f, 198f, 440, 32f, muted, "receipt_date", RegionRole.UI_CHROME, typeface = sans)
        r.drawTextBlock("https://shop.example.org/orders/4821", 96f, 260f, 888, 32f, accent, "receipt_url", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("Support: support@example.org", 96f, 324f, 888, 32f, ink, "receipt_email", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("Phone: +1 (415) 555-0199", 96f, 388f, 888, 32f, ink, "receipt_phone", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("Coupon code: SAVE25", 96f, 452f, 888, 34f, accent, "receipt_coupon", RegionRole.ARTICLE_BODY, typeface = bold)
        r.drawTextBlock("Tracking number: TRK-982410", 96f, 518f, 888, 34f, ink, "receipt_tracking", RegionRole.ARTICLE_BODY, typeface = bold)

        r.drawDivider(96f, 588f, 984f, border, 2f)
        r.drawTextBlock("USB-C Hardware Dock     $49.99", 96f, 624f, 888, 32f, ink, "receipt_item_1", RegionRole.TABLE_CELL, typeface = sans)
        r.drawTextBlock("Braided Shield Cable    $12.50", 96f, 688f, 888, 32f, ink, "receipt_item_2", RegionRole.TABLE_CELL, typeface = sans)
        r.drawTextBlock("Order Total             $62.49", 96f, 764f, 888, 36f, ink, "receipt_total", RegionRole.TABLE_CELL, typeface = bold)

        r.drawDivider(96f, 840f, 984f, border, 2f)
        r.drawTextBlock("Digital Pass QR Code", 96f, 880f, 888, 32f, muted, "qr_caption", RegionRole.CAPTION_OVERLAY, typeface = bold)
        r.drawBarcode(116, 944, 260, 260, "https://snipsearch.invalid/receipt/4821", BarcodeFormat.QR_CODE, TextLayoutRecorder.EntityKindForCode.QR)

        r.drawTextBlock("Shipment Parcel Barcode", 96f, 1280f, 888, 32f, muted, "barcode_caption", RegionRole.CAPTION_OVERLAY, typeface = bold)
        r.drawBarcode(116, 1344, 560, 140, "TRK98241077", BarcodeFormat.CODE_128, TextLayoutRecorder.EntityKindForCode.BARCODE)

        r.addExpectedEntities(
            DetectedEntity(EntityKind.DATE_TIME, "2026-11-28"),
            DetectedEntity(EntityKind.URL, "https://shop.example.org/orders/4821"),
            DetectedEntity(EntityKind.EMAIL, "support@example.org"),
            DetectedEntity(EntityKind.PHONE, "+14155550199"),
            DetectedEntity(EntityKind.COUPON, "SAVE25"),
            DetectedEntity(EntityKind.TRACKING, "TRK-982410"),
        )
        r.addForbiddenEntities(
            DetectedEntity(EntityKind.PHONE, "20261128"),
        )

        val emailMisreadBox = PixelRegion(96, 324, 460, 360)
        val trkMisreadBox = PixelRegion(96, 518, 490, 554)
        r.addAssistCorrectionCase(
            AssistCorrectionCase(
                id = "receipt_assist_positive_repair",
                ocrLines = listOf(
                    OcrLine("Support: supporl@example.org", listOf(OcrWord(0..7, PixelRegion(96, 324, 210, 360)), OcrWord(9..27, emailMisreadBox))),
                    OcrLine("Tracking number: TRK-9824I0", listOf(OcrWord(0..7, PixelRegion(96, 518, 220, 554)), OcrWord(9..15, PixelRegion(226, 518, 340, 554)), OcrWord(17..26, trkMisreadBox))),
                ),
                assistBlocks = listOf(
                    AssistTextBlock("Support: support@example.org", PixelRegion(84, 320, 470, 362)),
                    AssistTextBlock("Tracking number: TRK-982410", PixelRegion(84, 514, 500, 558)),
                ),
                expectedTexts = listOf("Support: support@example.org", "Tracking number: TRK-982410"),
            ),
        )
        r.addAssistCorrectionCase(
            AssistCorrectionCase(
                id = "receipt_assist_negative_distant",
                ocrLines = listOf(
                    OcrLine("Coupon code: SAVE25", listOf(OcrWord(0..5, PixelRegion(96, 452, 200, 488)), OcrWord(7..11, PixelRegion(206, 452, 286, 488)), OcrWord(13..18, PixelRegion(292, 452, 420, 488)))),
                ),
                assistBlocks = listOf(
                    AssistTextBlock("Coupon code: SAVE99", PixelRegion(96, 980, 420, 1020)),
                ),
                expectedTexts = listOf("Coupon code: SAVE25"),
            ),
        )

        return r.build { spec ->
            spec.copy(
                gestureCases = listOf(
                    dragLineLtr("receipt_tracking_ltr", spec, "receipt_tracking", "Tracking"),
                    tapWord("receipt_coupon_tap", spec, "receipt_coupon", "SAVE25"),
                ),
            )
        }
    }

    internal fun buildCodeTerminalDense(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(w, h, "code_terminal_dense", "Dense Monospace Code & Latency Table", FixtureCategory.CODE_TABLE, darkMode = true)
        r.fillSolid(Color.rgb(15, 23, 42))

        val cardBg = Color.rgb(30, 41, 59)
        val border = Color.rgb(71, 85, 105)
        val fg = Color.rgb(226, 232, 240)
        val green = Color.rgb(134, 239, 172)
        val amber = Color.rgb(252, 211, 77)
        val mono = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

        r.drawTextBlock("ocr-worker.kt — Build Verification", 48f, 88f, 984, 38f, fg, "code_header", RegionRole.HEADLINE, typeface = monoBold)
        r.drawCard(48f, 160f, 1032f, 840f, cardBg, radius = 16f, strokeColor = border)

        val codeLines = listOf(
            "fun runInference(width: Int, height: Int): Int {",
            "    val steps = maxOf(1, width / 8)",
            "    val limit = steps * 2",
            "    return detectAndRefine(steps, limit)",
            "}",
        )
        codeLines.forEachIndexed { idx, line ->
            r.drawTextBlock(line, 76f, 200f + idx * 96f, 930, 30f, green, "code_line_$idx", RegionRole.CODE_BLOCK, typeface = mono)
        }

        // Dense 3-column metrics table
        r.drawCard(48f, 900f, 1032f, 1520f, cardBg, radius = 16f, strokeColor = border)
        val colsX = listOf(80f, 440f, 780f)
        r.drawTextBlock("STAGE", colsX[0], 936f, 320, 30f, amber, "tbl_hdr_0", RegionRole.TABLE_CELL, columnIndex = 0, typeface = monoBold)
        r.drawTextBlock("MEDIAN", colsX[1], 936f, 280, 30f, amber, "tbl_hdr_1", RegionRole.TABLE_CELL, columnIndex = 1, typeface = monoBold)
        r.drawTextBlock("STATUS", colsX[2], 936f, 220, 30f, amber, "tbl_hdr_2", RegionRole.TABLE_CELL, columnIndex = 2, typeface = monoBold)
        r.drawDivider(64f, 996f, 1016f, border, 2f)

        val rows = listOf(
            Triple("CopyFrame", "12ms", "PASS"),
            Triple("DetectMap", "38ms", "PASS"),
            Triple("WordRefine", "14ms", "PASS"),
            Triple("EntityScan", "06ms", "PASS"),
        )
        rows.forEachIndexed { idx, (stage, lat, status) ->
            val ry = 1040f + idx * 108f
            r.drawTextBlock(stage, colsX[0], ry, 320, 30f, fg, "tbl_r${idx}_c0", RegionRole.TABLE_CELL, columnIndex = 0, typeface = mono)
            r.drawTextBlock(lat, colsX[1], ry, 280, 30f, fg, "tbl_r${idx}_c1", RegionRole.TABLE_CELL, columnIndex = 1, typeface = mono)
            r.drawTextBlock(status, colsX[2], ry, 220, 30f, green, "tbl_r${idx}_c2", RegionRole.TABLE_CELL, columnIndex = 2, typeface = monoBold)
        }

        return r.build { spec ->
            spec.copy(
                gestureCases = listOf(
                    dragLineLtr("code_snippet_ltr", spec, "code_line_2", "limit"),
                    tapWord("code_table_tap", spec, "tbl_r1_c0", "DetectMap"),
                ),
            )
        }
    }

    internal fun buildSocialPhotoOverlay(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(w, h, "social_photo_overlay", "Photo Overlay, Shadows, Rotation & Graphics", FixtureCategory.PHOTO_OVERLAY, darkMode = true)
        r.fillSolid(Color.rgb(17, 24, 39))

        // Full textured hero photo with dark gradient scrim at top and middle
        r.drawTexturedPanel(0f, 0f, w.toFloat(), 1320f, seed = 77, darkBase = true)
        r.fillGradient(0f, 0f, w.toFloat(), 540f, intArrayOf(Color.argb(220, 9, 9, 11), Color.argb(110, 9, 9, 11)))

        val white = Color.WHITE
        val warmGold = Color.rgb(253, 224, 71)
        val shadow = Color.argb(230, 0, 0, 0)
        val bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

        r.drawTextBlock(
            "Alpine Trail Summit", 72f, 120f, 920, 52f, white, "photo_headline", RegionRole.CAPTION_OVERLAY,
            typeface = bold, dropShadowColor = shadow, dropShadowOffset = 4f,
        )
        r.drawTextBlock(
            "Golden hour ridge above timberline", 72f, 212f, 920, 36f, Color.rgb(241, 245, 249), "photo_subtitle", RegionRole.CAPTION_OVERLAY,
            typeface = sans, dropShadowColor = shadow, dropShadowOffset = 3f,
        )

        // Rotated crisp badge text over scrim
        r.drawCard(110f, 380f, 760f, 510f, Color.argb(215, 15, 23, 42), radius = 20f, strokeColor = warmGold)
        r.drawTextBlock(
            "TRAIL NOTE 2840M", 156f, 418f, 560, 38f, warmGold, "rotated_badge", RegionRole.CAPTION_OVERLAY,
            typeface = bold, rotationDeg = -3.5f, pivotX = 435f, pivotY = 445f,
        )

        // Bottom social card + photo thumbnail for lasso
        r.drawCard(48f, 1380f, 1032f, 2040f, Color.rgb(30, 41, 59), radius = 28f, strokeColor = Color.rgb(71, 85, 105))
        r.drawTextBlock("hannah_outdoors", 88f, 1420f, 600, 36f, white, "social_author", RegionRole.HEADLINE, typeface = bold)
        r.drawTextBlock("Clear visibility all morning near North Pass.", 88f, 1488f, 900, 34f, Color.rgb(226, 232, 240), "social_caption", RegionRole.ARTICLE_BODY, typeface = sans)
        val thumb = PixelRegion(88, 1580, 568, 1960)
        r.drawTexturedPanel(thumb.left.toFloat(), thumb.top.toFloat(), thumb.right.toFloat(), thumb.bottom.toFloat(), seed = 109, darkBase = false)
        r.addNonTextZone("social_thumbnail", "photo_thumb", thumb)

        return r.build { spec ->
            spec.copy(
                gestureCases = listOf(
                    dragLineLtr("photo_subtitle_ltr", spec, "photo_subtitle", "ridge"),
                    lassoBox("photo_thumb_lasso", thumb),
                ),
            )
        }
    }

    /**
     * A Russian encyclopedia page with a Ukrainian line, an all-caps heading, a Latin brand name inside Cyrillic
     * text, and English navigation. Tiny reads Cyrillic as Latin look-alikes, so this checks that the Cyrillic
     * recognizer takes over those lines while the English ones keep Tiny's reading.
     */
    internal fun buildCyrillicArticle(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(w, h, "cyrillic_article", "Cyrillic Encyclopedia Article", FixtureCategory.CYRILLIC_SCRIPT, darkMode = false)
        r.fillSolid(Color.rgb(255, 255, 255))

        val ink = Color.rgb(32, 33, 34)
        val muted = Color.rgb(84, 89, 93)
        val linkBlue = Color.rgb(51, 102, 204)
        val serif = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        val sansBold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)

        r.drawTextBlock("Main page   Search   Log in", 64f, 96f, 952, 30f, linkBlue, "nav_en", RegionRole.UI_CHROME, typeface = sans)
        r.drawDivider(64f, 150f, 1016f, Color.rgb(200, 204, 209), 2f)
        r.drawTextBlock("Москва", 64f, 196f, 952, 58f, ink, "headline", RegionRole.HEADLINE, typeface = serif)
        r.drawTextBlock("Материал из Википедии — свободной энциклопедии", 64f, 296f, 952, 30f, muted, "subhead", RegionRole.HEADLINE, typeface = sans)

        r.drawTextBlock("Москва — столица и крупнейший город России,", 64f, 392f, 952, 36f, ink, "para_1", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("политический, экономический и культурный центр", 64f, 456f, 952, 36f, ink, "para_1", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("страны. Город расположен на реке Москве.", 64f, 520f, 952, 36f, ink, "para_1", RegionRole.ARTICLE_BODY, typeface = sans)

        r.drawTextBlock("ИСТОРИЯ", 64f, 640f, 952, 40f, ink, "section", RegionRole.HEADLINE, typeface = sansBold)
        r.drawTextBlock("Первое упоминание о городе относится к 1147 году.", 64f, 724f, 952, 34f, ink, "para_2", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("Смартфон iPhone и ноутбук продаются в центре.", 64f, 788f, 952, 34f, ink, "mixed_line", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("Київ — столиця України", 64f, 884f, 952, 36f, ink, "uk_line", RegionRole.ARTICLE_BODY, typeface = sans)

        r.drawTextBlock("Privacy policy • About Wikipedia", 64f, 2140f, 952, 28f, muted, "footer_en", RegionRole.FOOTER, typeface = sans)

        return r.build { spec ->
            spec.copy(
                gestureCases = listOf(
                    tapWord("cyr_headline_tap", spec, "headline", "Москва"),
                    dragLineLtr("cyr_body_ltr", spec, "para_1", "столица"),
                    tapWord("cyr_nav_tap", spec, "nav_en", "Search"),
                ),
            )
        }
    }

    internal fun buildMultilingualTypography(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(w, h, "multilingual_typography", "Multilingual & Mixed Typography Showcase", FixtureCategory.MULTILINGUAL_TYPOGRAPHY, darkMode = false)
        r.fillSolid(Color.rgb(255, 255, 255))

        val ink = Color.rgb(17, 24, 39)
        val slate = Color.rgb(51, 65, 85)
        val indigo = Color.rgb(55, 48, 163)
        val serif = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        val serifBold = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        val italic = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        val mono = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

        r.drawTextBlock("Typography Specimen", 64f, 96f, 952, 54f, ink, "typo_title", RegionRole.HEADLINE, typeface = serifBold)
        r.drawTextBlock("Café résumé naïve über Straße niño", 64f, 198f, 952, 40f, ink, "latin_ext", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("Italic emphasis on mixed weights", 64f, 286f, 952, 38f, indigo, "italic_line", RegionRole.ARTICLE_BODY, typeface = italic)
        r.drawTextBlock("Monospace Currency: €19.99 £12.50 ¥1200 $49.99", 64f, 376f, 952, 32f, slate, "currency_line", RegionRole.CODE_BLOCK, typeface = mono)
        r.drawTextBlock("Serif Scale 28px sample reference", 64f, 462f, 952, 28f, slate, "serif_small", RegionRole.ARTICLE_BODY, typeface = serif)
        r.drawTextBlock("東京 設定 文書 画面 保存", 64f, 548f, 952, 42f, ink, "cjk_line", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("Greek Math Symbols: αβγ Ω μ Σ Δ", 64f, 648f, 952, 36f, slate, "greek_line", RegionRole.ARTICLE_BODY, typeface = sans)

        // Diacritic Assist repair case (25 chars -> allowed=3, 2 edits <= 3)
        val cafeBox = PixelRegion(64, 198, 220, 246)
        r.addAssistCorrectionCase(
            AssistCorrectionCase(
                id = "typo_assist_diacritic_repair",
                ocrLines = listOf(
                    OcrLine(
                        "Cafe naive summary report",
                        listOf(
                            OcrWord(0..3, cafeBox),
                            OcrWord(5..9, PixelRegion(228, 198, 360, 246)),
                            OcrWord(11..17, PixelRegion(368, 198, 520, 246)),
                            OcrWord(19..24, PixelRegion(528, 198, 660, 246)),
                        ),
                    ),
                ),
                assistBlocks = listOf(
                    AssistTextBlock("Café naïve summary report", PixelRegion(60, 194, 666, 250)),
                ),
                expectedTexts = listOf("Café naïve summary report"),
            ),
        )

        return r.build { spec ->
            spec.copy(
                gestureCases = listOf(
                    dragLineLtr("typo_latin_ext_ltr", spec, "latin_ext", "Straße"),
                    tapWord("typo_serif_tap", spec, "typo_title", "Specimen"),
                ),
            )
        }
    }

    internal fun buildNonTextIconsNegative(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(w, h, "nontext_icons_negative", "Pure Non-Text Icons & Graphics Negative Control", FixtureCategory.NEGATIVE_CONTROL, darkMode = true)
        r.fillSolid(Color.rgb(15, 23, 42))

        val cardBg = Color.rgb(30, 41, 59)
        val border = Color.rgb(71, 85, 105)
        val accent = Color.rgb(59, 130, 246)
        val white = Color.rgb(241, 245, 249)

        // Top toolbar graphic strip (non-letterlike icons/chrome; avoid glyph-shaped icons like Q/X/arrows/hamburger)
        r.drawCard(48f, 80f, 1032f, 220f, cardBg, radius = 24f, strokeColor = border)
        r.drawToggle(140f, 150f, checked = true, trackColor = accent, thumbColor = Color.WHITE, id = "neg_top_toggle")
        r.drawCheckbox(280f, 150f, 44f, checked = true, strokeColor = white, fillColor = accent, id = "neg_top_cb")
        r.drawIcon(TextLayoutRecorder.IconKind.GEAR, 840f, 150f, 26f, white, "neg_gear")
        r.drawIcon(TextLayoutRecorder.IconKind.DOTS_GRID, 964f, 150f, 24f, white, "neg_dots")

        // Controls card: toggles, checkboxes, chevron, dividers, sliders
        r.drawCard(48f, 264f, 1032f, 760f, cardBg, radius = 24f, strokeColor = border)
        r.drawToggle(180f, 360f, checked = true, trackColor = accent, thumbColor = Color.WHITE, id = "neg_toggle_1")
        r.drawToggle(340f, 360f, checked = false, trackColor = Color.rgb(100, 116, 139), thumbColor = Color.WHITE, id = "neg_toggle_2")
        r.drawCheckbox(520f, 360f, 44f, checked = true, strokeColor = white, fillColor = accent, id = "neg_cb_1")
        r.drawCheckbox(620f, 360f, 44f, checked = false, strokeColor = white, fillColor = accent, id = "neg_cb_2")
        r.drawIcon(TextLayoutRecorder.IconKind.CHEVRON_RIGHT, 780f, 360f, 26f, white, "neg_chevron")
        r.drawIcon(TextLayoutRecorder.IconKind.DOTS_GRID, 900f, 360f, 24f, white, "neg_grid_2")
        r.drawDivider(96f, 460f, 984f, border, 4f)

        // Graphic gradient banner inside card
        r.fillGradient(96f, 520f, 984f, 700f, intArrayOf(Color.rgb(30, 64, 175), Color.rgb(109, 40, 217), Color.rgb(13, 148, 136)), horizontal = true)
        r.addNonTextZone("neg_gradient_bar", "gradient_bar", PixelRegion(96, 520, 984, 700))

        // Large abstract photo panel for lasso verification
        val panel = PixelRegion(80, 840, 1000, 1540)
        r.drawTexturedPanel(panel.left.toFloat(), panel.top.toFloat(), panel.right.toFloat(), panel.bottom.toFloat(), seed = 314, darkBase = true)
        r.addNonTextZone("neg_photo_panel", "photo_panel", panel)

        return r.build { spec ->
            spec.copy(
                gestureCases = listOf(
                    lassoBox("neg_photo_lasso", panel),
                ),
            )
        }
    }

    internal fun buildLandscapeTwoPane(): RenderedFixture {
        val w = 2340
        val h = 1080
        val r = TextLayoutRecorder(w, h, "landscape_two_pane", "Landscape Wide Two-Pane Split", FixtureCategory.LANDSCAPE_LARGE_SCREEN, darkMode = false)
        r.fillSolid(Color.rgb(248, 250, 252))

        val cardBg = Color.WHITE
        val border = Color.rgb(203, 213, 225)
        val ink = Color.rgb(15, 23, 42)
        val muted = Color.rgb(71, 85, 105)
        val accent = Color.rgb(29, 78, 216)
        val bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

        // Left navigation pane (40..780) and Right detail pane (860..2280) with 80px gutter
        r.drawCard(40f, 60f, 780f, 1020f, cardBg, radius = 24f, strokeColor = border)
        r.drawCard(860f, 60f, 2280f, 1020f, cardBg, radius = 24f, strokeColor = border)
        r.addColumnGutter("landscape_gutter", leftColRightX = 780, rightColLeftX = 860, topY = 60, bottomY = 1020)

        r.drawTextBlock("Navigation", 84f, 108f, 640, 44f, accent, "pane_left", RegionRole.COLUMN_LEFT, columnIndex = 0, typeface = bold)
        val navItems = listOf("Overview", "Diagnostics", "Benchmarks", "Keystore", "Permissions")
        navItems.forEachIndexed { idx, label ->
            r.drawTextBlock(label, 84f, 200f + idx * 108f, 640, 36f, if (idx == 2) accent else ink, "pane_left_nav_$idx", RegionRole.COLUMN_LEFT, columnIndex = 0, typeface = if (idx == 2) bold else sans)
        }

        r.drawTextBlock("Tablet Split Workspace Benchmark", 916f, 108f, 1280, 48f, ink, "pane_right_hdr", RegionRole.COLUMN_RIGHT, columnIndex = 1, typeface = bold)
        r.drawTextBlock("Wide viewports preserve independent pane selection boundaries", 916f, 200f, 1280, 36f, ink, "pane_right_body", RegionRole.COLUMN_RIGHT, columnIndex = 1, typeface = sans)
        r.drawTextBlock("across rotated displays without merging adjacent columns.", 916f, 286f, 1280, 36f, muted, "pane_right_body", RegionRole.COLUMN_RIGHT, columnIndex = 1, typeface = sans)
        r.drawTextBlock("Horizontal gutter isolation remains enforced under scaling.", 916f, 372f, 1280, 36f, ink, "pane_right_body2", RegionRole.COLUMN_RIGHT, columnIndex = 1, typeface = sans)

        return r.build { spec ->
            spec.copy(
                gestureCases = listOf(
                    tapWord("landscape_left_tap", spec, "pane_left_nav_2", "Benchmarks"),
                    dragLineLtr("landscape_right_ltr", spec, "pane_right_body", "preserve", forbiddenLeakTerms = listOf("Navigation", "Overview", "Keystore")),
                ),
            )
        }
    }

    internal fun buildOccludedCroppedScaled(): RenderedFixture {
        val w = 1080
        val h = 2340
        val r = TextLayoutRecorder(w, h, "occluded_cropped_scaled", "Occluded Layer, Crop Reuse & Scaled Viewport", FixtureCategory.OCCLUDED_CROPPED, darkMode = false)
        r.fillSolid(Color.rgb(248, 250, 252))

        val ink = Color.rgb(15, 23, 42)
        val muted = Color.rgb(71, 85, 105)
        val accent = Color.rgb(29, 78, 216)
        val bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val sans = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

        // Upper visible region (not occluded)
        r.drawTextBlock("Viewport Crop & Occlusion Check", 64f, 96f, 952, 46f, ink, "upper_hdr", RegionRole.HEADLINE, typeface = bold)
        val upperCropBox = r.drawTextBlock("Visible header phrase stays selectable", 64f, 190f, 952, 36f, ink, "upper_visible", RegionRole.ARTICLE_BODY, typeface = sans)

        // Background text drawn BEFORE opaque modal sheet (completely covered)
        r.drawTextBlock("Hidden background secrets stay covered", 120f, 640f, 820, 36f, ink, "hidden_bg_1", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("Ghost tokens beneath modal dialog", 120f, 740f, 820, 36f, ink, "hidden_bg_2", RegionRole.ARTICLE_BODY, typeface = sans)

        // Opaque modal dialog drawn AFTER background text
        r.drawCard(56f, 540f, 1024f, 1140f, Color.WHITE, radius = 28f, strokeColor = accent, strokeWidth = 4f, occludePriorText = true)
        r.drawTextBlock("Modal Action Confirmation", 104f, 600f, 860, 42f, accent, "modal_hdr", RegionRole.HEADLINE, typeface = bold)
        r.drawTextBlock("Foreground dialog text overrides background layers", 104f, 700f, 860, 34f, ink, "modal_body", RegionRole.ARTICLE_BODY, typeface = sans)
        r.drawTextBlock("Inspect zoomed dialog bounds cleanly", 104f, 800f, 860, 34f, muted, "modal_sub", RegionRole.ARTICLE_BODY, typeface = sans)

        // Lower visible region
        r.drawTextBlock("Footer text below modal overlay", 64f, 1280f, 952, 34f, muted, "lower_visible", RegionRole.FOOTER, typeface = sans)

        val paddedUpperCrop = PixelRegion(
            maxOf(0, upperCropBox.left - 16),
            maxOf(0, upperCropBox.top - 16),
            minOf(w, upperCropBox.right + 16),
            minOf(h, upperCropBox.bottom + 16),
        )
        r.addCropCheck(
            CropCheck(
                id = "crop_upper_visible_exact",
                region = paddedUpperCrop,
                expectedWords = listOf("Visible", "header", "phrase", "stays", "selectable"),
                expectEmpty = false,
            ),
        )
        r.addCropCheck(
            CropCheck(
                id = "crop_empty_bottom_margin",
                region = PixelRegion(100, 1750, 960, 2100),
                expectedWords = emptyList(),
                expectEmpty = true,
            ),
        )

        return r.build { spec ->
            // Nonzero crop, 2x screen scaling, and letterboxed canvasWidth=1440 (offset.x = 180f)
            val letterboxedViewport = ViewportConfig(
                cropRegion = PixelRegion(56, 540, 1024, 1140),
                imageBounds = PixelRegion(0, 0, w, h),
                screenBounds = PixelRegion(0, 0, w * 2, h * 2),
                canvasWidth = 1440,
                canvasHeight = h,
                density = TextSuiteVersions.PINNED_DENSITY,
            )
            spec.copy(
                gestureCases = listOf(
                    dragLineLtr(
                        id = "occluded_upper_visible_drag",
                        spec = spec,
                        regionId = "upper_visible",
                        containsWord = "selectable",
                        forbiddenLeakTerms = listOf("Hidden", "secrets", "Ghost", "Modal"),
                    ),
                    dragLineLtr(
                        id = "occluded_cropped_letterboxed_drag",
                        spec = spec,
                        regionId = "modal_body",
                        containsWord = "Foreground",
                        forbiddenLeakTerms = listOf("Hidden", "secrets", "Ghost", "Footer"),
                        viewportOverride = letterboxedViewport,
                        scaleToScreen = 2f,
                    ),
                    tapWord(
                        id = "occluded_cropped_tap",
                        spec = spec,
                        regionId = "modal_sub",
                        text = "zoomed",
                        viewportOverride = letterboxedViewport,
                        scaleToScreen = 2f,
                    ),
                ),
            )
        }
    }
}
