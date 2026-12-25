package com.snipsearch.textsuite

import android.graphics.Bitmap
import android.graphics.Color
import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityKind
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.PixelRegion
import java.io.Closeable

internal object TextSuiteVersions {
    const val SCHEMA_VERSION = "1.0.0"
    const val PROTOCOL_VERSION = "snipsearch.textsuite.v1"
    const val FIXTURE_CATALOG_VERSION = "1.0.0"
    const val SCORER_VERSION = "1.0.0"
    const val NORMALIZATION_VERSION = "1.0.0"
    const val PINNED_DENSITY = 2.625f
    const val PINNED_DPI = 420
}

internal enum class FixtureCategory {
    LIGHT_MODE,
    DARK_MODE,
    ADS_MIXED,
    MULTI_COLUMN,
    APP_UI,
    CHAT,
    COMMERCE_ENTITIES,
    CODE_TABLE,
    PHOTO_OVERLAY,
    MULTILINGUAL_TYPOGRAPHY,
    NEGATIVE_CONTROL,
    LANDSCAPE_LARGE_SCREEN,
    OCCLUDED_CROPPED,
    CYRILLIC_SCRIPT,
    JAPANESE_SCRIPT,
    KOREAN_SCRIPT,
    ARABIC_SCRIPT,
    HEBREW_SCRIPT,
    DEVANAGARI_SCRIPT,
    THAI_SCRIPT,
    MIXED_SCRIPT,
}

internal enum class RegionRole {
    ARTICLE_BODY,
    HEADLINE,
    UI_CHROME,
    AD_BANNER,
    AD_CARD,
    COLUMN_LEFT,
    COLUMN_RIGHT,
    CHAT_BUBBLE,
    CODE_BLOCK,
    TABLE_CELL,
    CAPTION_OVERLAY,
    FOOTER,
}

internal enum class GestureCaseKind {
    TAP_WORD,
    DRAG_LTR,
    DRAG_RTL,
    DRAG_MULTILINE,
    LASSO_IMAGE,
}

internal enum class GestureExpectation {
    GATED_PASS,
    KNOWN_LIMITATION,
}

internal data class GroundTruthWord(
    val id: String,
    val text: String,
    val inkBounds: PixelRegion,
    val targetBounds: PixelRegion,
    val lineId: String,
    val regionId: String,
    val role: RegionRole,
    val columnIndex: Int,
    val sourceUtf16Range: IntRange,
    val gtOrder: Int,
    val lineOrder: Int,
    val wordOrderInLine: Int,
)

internal data class GroundTruthLine(
    val id: String,
    val text: String,
    val bounds: PixelRegion,
    val regionId: String,
    val columnIndex: Int,
    val lineOrder: Int,
    val wordIds: List<String>,
)

internal data class NonTextZone(
    val id: String,
    val label: String,
    val bounds: PixelRegion,
)

internal data class ColumnGutter(
    val id: String,
    val leftColRightX: Int,
    val rightColLeftX: Int,
    val topY: Int,
    val bottomY: Int,
)

internal data class ViewportConfig(
    val cropRegion: PixelRegion,
    val imageBounds: PixelRegion,
    val screenBounds: PixelRegion,
    val canvasWidth: Int,
    val canvasHeight: Int,
    val density: Float,
)

internal data class GestureCase(
    val id: String,
    val kind: GestureCaseKind,
    val expectation: GestureExpectation,
    val screenPoints: List<Pair<Float, Float>>,
    val expectedText: String? = null,
    val expectImageCrop: Boolean = false,
    val viewportOverride: ViewportConfig? = null,
    val forbiddenLeakTerms: List<String> = emptyList(),
)

internal data class CropCheck(
    val id: String,
    val region: PixelRegion,
    val expectedWords: List<String>,
    val expectEmpty: Boolean = false,
)

internal data class QrRegionCheck(
    val id: String,
    val region: PixelRegion,
    val expectedKind: EntityKind,
    val expectedValue: String,
)

internal data class AssistCorrectionCase(
    val id: String,
    val ocrLines: List<OcrLine>,
    val assistBlocks: List<AssistTextBlock>,
    val expectedTexts: List<String>,
    val verifyBoundsUnchanged: Boolean = true,
)

internal data class TextFixtureSpec(
    val id: String,
    val title: String,
    val category: FixtureCategory,
    val width: Int,
    val height: Int,
    val density: Float,
    val fontScale: Float,
    val darkMode: Boolean,
    val words: List<GroundTruthWord>,
    val lines: List<GroundTruthLine>,
    val regionOrder: List<String>,
    val nonTextZones: List<NonTextZone> = emptyList(),
    val columnGutters: List<ColumnGutter> = emptyList(),
    val assistBlocks: List<AssistTextBlock> = emptyList(),
    val assistCorrectionCases: List<AssistCorrectionCase> = emptyList(),
    val expectedEntities: List<DetectedEntity> = emptyList(),
    val forbiddenEntities: List<DetectedEntity> = emptyList(),
    val qrChecks: List<QrRegionCheck> = emptyList(),
    val gestureCases: List<GestureCase> = emptyList(),
    val cropChecks: List<CropCheck> = emptyList(),
    val isNegativeControl: Boolean = false,
    val isCritical: Boolean = false,
)

internal class RenderedFixture(
    val spec: TextFixtureSpec,
    val bitmap: Bitmap,
    val inputBitmapSha256: String,
) : Closeable {
    override fun close() {
        if (!bitmap.isRecycled) {
            if (bitmap.isMutable) {
                runCatching { bitmap.eraseColor(Color.TRANSPARENT) }
            }
            bitmap.recycle()
        }
    }
}
