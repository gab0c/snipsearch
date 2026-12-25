package com.snipsearch.textsuite

import android.graphics.Color
import android.graphics.Typeface

/** Screens in the writing systems that have their own bundled recognizer, and an English one quoting each of them. */
internal object ScriptFixtures {
    private class Line(val region: String, val text: String, val y: Float, val size: Float, val role: RegionRole = RegionRole.ARTICLE_BODY, val bold: Boolean = false)

    private fun screen(
        id: String,
        title: String,
        category: FixtureCategory,
        darkMode: Boolean,
        lines: List<Line>,
        gestures: (TextFixtureSpec) -> List<GestureCase>,
    ): RenderedFixture {
        val r = TextLayoutRecorder(1080, 2340, id, title, category, darkMode = darkMode)
        r.fillSolid(if (darkMode) Color.rgb(18, 18, 22) else Color.WHITE)
        val ink = if (darkMode) Color.rgb(232, 234, 237) else Color.rgb(32, 33, 34)
        val quiet = if (darkMode) Color.rgb(154, 160, 166) else Color.rgb(84, 89, 93)
        for (line in lines) {
            r.drawTextBlock(
                line.text, 64f, line.y, 952, line.size,
                if (line.role == RegionRole.UI_CHROME || line.role == RegionRole.FOOTER) quiet else ink,
                line.region, line.role,
                typeface = Typeface.create(Typeface.SANS_SERIF, if (line.bold) Typeface.BOLD else Typeface.NORMAL),
            )
        }
        return r.build { it.copy(gestureCases = gestures(it)) }
    }

    fun buildJapaneseArticle() = screen(
        "japanese_article", "Japanese Encyclopedia Article", FixtureCategory.JAPANESE_SCRIPT, darkMode = false,
        listOf(
            Line("nav_en", "Main page   Search   Log in", 96f, 30f, RegionRole.UI_CHROME),
            Line("headline", "ひらがな", 190f, 58f, RegionRole.HEADLINE, bold = true),
            Line("subhead", "出典: フリー百科事典", 296f, 30f, RegionRole.HEADLINE),
            Line("para_1", "ひらがなは、日本語の表記に用いられる", 392f, 38f),
            Line("para_1", "音節文字のことである。漢字をもとにして", 460f, 38f),
            Line("para_1", "作られ、9世紀ごろから使われている。", 528f, 38f),
            Line("section", "駅への案内図", 650f, 42f, RegionRole.HEADLINE, bold = true),
            Line("para_2", "カタカナとローマ字の表も見てください。", 744f, 36f),
            Line("mixed_line", "スマートフォンのWi-Fiをオンにする", 810f, 36f),
            Line("footer_en", "Privacy policy • About Wikipedia", 2140f, 28f, RegionRole.FOOTER),
        ),
    ) { spec ->
        listOf(
            FixtureCatalog.tapWord("ja_headline_tap", spec, "headline", "ひらがな"),
            FixtureCatalog.dragLineLtr("ja_body_ltr", spec, "para_1", "ひらがなは、日本語の表記に用いられる"),
            FixtureCatalog.tapWord("ja_nav_tap", spec, "nav_en", "Search"),
        )
    }

    fun buildKoreanFeed() = screen(
        "korean_feed", "Korean News Feed", FixtureCategory.KOREAN_SCRIPT, darkMode = true,
        listOf(
            Line("headline", "오늘의 주요 뉴스", 110f, 54f, RegionRole.HEADLINE, bold = true),
            Line("para_1", "서울은 대한민국의 수도이자 최대 도시이다.", 230f, 38f),
            Line("para_1", "한강을 끼고 있으며 많은 사람이 살고 있다.", 298f, 38f),
            Line("time", "3시간 전 • 댓글 128개", 380f, 30f),
            Line("para_2", "새로운 지하철 노선이 내년에 개통됩니다.", 480f, 38f),
            Line("mixed_line", "Android 앱을 업데이트하세요", 560f, 36f),
            Line("button", "더 보기", 660f, 40f, RegionRole.UI_CHROME, bold = true),
        ),
    ) { spec ->
        listOf(
            FixtureCatalog.tapWord("ko_headline_tap", spec, "headline", "뉴스"),
            FixtureCatalog.dragLineLtr("ko_body_ltr", spec, "para_1", "수도이자"),
        )
    }

    fun buildArabicArticle() = screen(
        "arabic_article", "Arabic Encyclopedia Article", FixtureCategory.ARABIC_SCRIPT, darkMode = false,
        listOf(
            Line("headline", "القاهرة", 110f, 58f, RegionRole.HEADLINE, bold = true),
            Line("para_1", "القاهرة هي عاصمة مصر وأكبر مدنها.", 240f, 42f),
            Line("para_1", "تقع المدينة على ضفاف نهر النيل.", 318f, 42f),
            Line("number_line", "تأسست المدينة سنة 969 على يد الفاطميين.", 420f, 42f),
            Line("mixed_line", "حمل تطبيق WhatsApp مجانا", 520f, 42f),
            Line("section", "التاريخ والثقافة", 640f, 48f, RegionRole.HEADLINE, bold = true),
            Line("footer_en", "Privacy policy • About Wikipedia", 2140f, 28f, RegionRole.FOOTER),
        ),
    ) { spec ->
        listOf(
            FixtureCatalog.tapWord("ar_word_tap", spec, "para_1", "عاصمة"),
            FixtureCatalog.dragLineRtl("ar_body_rtl", spec, "para_1", "المدينة"),
            FixtureCatalog.dragLineLtr("ar_number_ltr", spec, "number_line", "969"),
        )
    }

    fun buildHebrewChat() = screen(
        "hebrew_chat", "Hebrew Chat", FixtureCategory.HEBREW_SCRIPT, darkMode = true,
        listOf(
            Line("headline", "הודעות חדשות", 110f, 54f, RegionRole.HEADLINE, bold = true),
            Line("para_1", "שלום, מה שלומך היום?", 240f, 42f),
            Line("para_1", "אנחנו נפגשים בתחנת הרכבת", 318f, 42f),
            Line("number_line", "בשעה 18:30 ליד הכניסה", 420f, 42f),
            Line("mixed_line", "שלחתי לך קישור ב WhatsApp אתמול", 520f, 42f),
            Line("button", "הצג עוד הודעות", 640f, 44f, RegionRole.UI_CHROME, bold = true),
        ),
    ) { spec ->
        listOf(
            FixtureCatalog.tapWord("he_word_tap", spec, "para_1", "נפגשים"),
            FixtureCatalog.dragLineRtl("he_body_rtl", spec, "para_1", "הרכבת"),
            FixtureCatalog.dragLineLtr("he_number_ltr", spec, "number_line", "18:30"),
        )
    }

    fun buildHindiNews() = screen(
        "hindi_news", "Hindi News Article", FixtureCategory.DEVANAGARI_SCRIPT, darkMode = false,
        listOf(
            Line("headline", "भारत की राजधानी", 110f, 54f, RegionRole.HEADLINE, bold = true),
            Line("para_1", "नई दिल्ली भारत की राजधानी है और यहाँ", 240f, 40f),
            Line("para_1", "संसद भवन तथा सर्वोच्च न्यायालय स्थित हैं।", 318f, 40f),
            Line("number_line", "यह शहर 1931 में बनकर तैयार हुआ था।", 420f, 40f),
            Line("mixed_line", "अपना WhatsApp नंबर दर्ज करें", 510f, 40f),
            Line("button", "और पढ़ें", 620f, 44f, RegionRole.UI_CHROME, bold = true),
        ),
    ) { spec ->
        listOf(
            FixtureCatalog.tapWord("hi_word_tap", spec, "para_1", "दिल्ली"),
            FixtureCatalog.dragLineLtr("hi_body_ltr", spec, "para_1", "राजधानी"),
        )
    }

    fun buildThaiSettings() = screen(
        "thai_settings", "Thai Settings Screen", FixtureCategory.THAI_SCRIPT, darkMode = false,
        listOf(
            Line("headline", "การตั้งค่า", 110f, 56f, RegionRole.HEADLINE, bold = true),
            Line("item_1", "เครือข่ายและอินเทอร์เน็ต", 250f, 42f),
            Line("item_1_sub", "มือถือ Wi-Fi และฮอตสปอต", 316f, 34f),
            Line("item_2", "การแจ้งเตือน", 420f, 42f),
            Line("item_2_sub", "ประวัติและการสนทนา", 486f, 34f),
            Line("item_3", "แบตเตอรี่ 85%", 590f, 42f),
            Line("item_3_sub", "ชาร์จเต็มในอีก 40 นาที", 656f, 34f),
        ),
    ) { spec ->
        listOf(
            FixtureCatalog.tapWord("th_item_tap", spec, "item_2", "การแจ้งเตือน"),
            FixtureCatalog.dragLineLtr("th_sub_ltr", spec, "item_3_sub", "40"),
        )
    }

    fun buildMixedScripts() = screen(
        "mixed_scripts", "English Comments With Foreign Replies", FixtureCategory.MIXED_SCRIPT, darkMode = true,
        listOf(
            Line("headline", "Comments", 110f, 50f, RegionRole.HEADLINE, bold = true),
            Line("sort_en", "Sort by newest first", 190f, 32f, RegionRole.UI_CHROME),
            Line("c1", "This lake looks wonderful in winter", 290f, 38f),
            Line("c2", "とてもきれいな写真ですね", 390f, 38f),
            Line("c3", "정말 멋진 사진이네요", 490f, 38f),
            Line("c4", "صورة جميلة جدا", 590f, 42f),
            Line("c5", "תמונה יפה מאוד", 690f, 42f),
            Line("c6", "बहुत सुंदर तस्वीर है", 790f, 38f),
            Line("c7", "ภาพสวยมากเลย", 890f, 38f),
            Line("c8", "Очень красивая фотография", 990f, 38f),
            Line("c9", "Thanks everyone for the kind words", 1090f, 38f),
            Line("reply_en", "Reply   Share   Report", 1190f, 32f, RegionRole.UI_CHROME),
        ),
    ) { spec ->
        listOf(
            FixtureCatalog.dragLineLtr("mix_english_ltr", spec, "c1", "wonderful"),
            FixtureCatalog.tapWord("mix_japanese_tap", spec, "c2", "とてもきれいな写真ですね"),
            FixtureCatalog.dragLineRtl("mix_arabic_rtl", spec, "c4", "جميلة"),
            FixtureCatalog.dragLineRtl("mix_hebrew_rtl", spec, "c5", "יפה"),
        )
    }
}
