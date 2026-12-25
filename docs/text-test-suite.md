# SnipSearch Text Regression & Benchmark Suite

The SnipSearch Text Test Suite validates on-device OCR accuracy, bounding-box tightness, reading order, column isolation, entity/QR extraction, `AssistStructure` correction, and interactive overlay selection gestures while enforcing hardware latency and APK isolation gates.

## Two-Tier Architecture

1. **Host CI Tier (no device or emulator required):**
   - Runs automatically in [ci.yml](../.github/workflows/ci.yml) and `./scripts/verify-local.sh`.
   - `FixtureCatalogPipelineTest` renders all 21 synthetic fixtures deterministically via Robolectric Native Graphics (`@GraphicsMode(GraphicsMode.Mode.NATIVE)`) and verifies ground-truth invariants, oracle-perfect scoring, gestures, QR/barcode decoding, crop reuse, Assist correction, and RTL Assist fallback.
   - `GeometryOracleTest` runs `GeometryOracleVerifier` across 7 edge cases against an independent `ForegroundColorSpan` pixel reference (including wrapped multi-line URLs, opaque occlusion via `PorterDuff.Mode.CLEAR`, and a swapped-bounds negative self-test).
   - `TextDetectorCapTest` verifies `TextDetector`'s 96-region cap and `(centerY, centerX)` sort order across 95/96/97 synthetic blobs.
   - `WordBoundsRefinerMatrixTest` verifies horizontal/vertical ink refinement across light, dark, gradient, underlined, and chat-bubble crops plus flat/sub-threshold contrast fallbacks.
   - `OverlayTextOptionsResolutionTest` verifies all 6 `3×2` states in `resolveOverlayTextOptions` and `selectableWordCanvasRects` across nonzero crops, scaled screens, and RTL Assist blocks.
   - `TextSuiteScorerTest` and `TextSuiteProtocolTest` validate the exact 64-bit lexicographic Hungarian word matcher, NFC code-point CER, recognized line recall, reading-order concordance, and chunked SHA-256 stream protocol.
   - `TextSuiteIsolationTest` and [check-release-isolation.sh](../scripts/check-release-isolation.sh) enforce zero test code, fixture assets, or `android:name` instrumentation entries in release and ordinary debug APKs while confirming the `androidTest` APK packages `com.snipsearch.textsuite.TextSuiteInstrumentation`.
   - Python unit/CLI tests in `scripts/test_*.py` verify stream integrity, inventory reconciliation, checked-in golden streams in [testdata](../scripts/testdata/), HTML sanitization, paired A/B aggregation, baseline promotion safety, and AXML isolation checks.
   - Real-engine PP-OCRv6 Tiny checks are explicitly reported as **`NOT RUN (host CI)`** in host-only mode.

2. **On-Device Instrumentation Tier (Physical Pixel / Emulator):**
   - Runs inside `androidTest` via `com.snipsearch.textsuite.TextSuiteInstrumentation`, sharing fixture/scoring code from `app/src/textSuiteShared/kotlin` (never compiled into `main`, `debug`, or `release`).
   - Renders synthetic scenes strictly in RAM via `TextLayoutRecorder`, invokes production `OcrCoordinator` + `SessionOcrRunner` + `OcrTiming`, evaluates gestures via production `resolveOverlayTextOptions` / `selectableWordCanvasRects` / `classifyGestureIntent`, and streams integrity-verified JSON/PNG status events to [run-text-suite.py](../scripts/run-text-suite.py).

## 21-Fixture Coverage Matrix

| Order | Fixture ID | Category | Dimensions | Primary Verification Scope |
| :---: | :--- | :--- | :---: | :--- |
| 1 | `light_article_reader` | `LIGHT_MODE` | `1080×2340` | Headline/paragraphs, underlined URL entity, `TAP_WORD`/`DRAG_LTR`/`DRAG_RTL`/`DRAG_MULTILINE` |
| 2 | `dark_mode_feed` | `DARK_MODE` | `1080×2340` | High/muted contrast dark cards, `SEARCH_LENS` icon, `TAP_WORD`/`DRAG_LTR`/`DRAG_MULTILINE` |
| 3 | `article_with_ads` | `ADS_MIXED` | `1080×2340` | Editorial content around banner & textured ad cards, `forbiddenLeakTerms`, `LASSO_IMAGE` |
| 4 | `two_column_layout` | `MULTI_COLUMN` | `1080×2340` | Repeated left/right labels, column gutter isolation, 2x scaled nonzero crop, `KNOWN_LIMITATION` vertical drag |
| 5 | `app_ui_settings_and_files` | `APP_UI` | `1080×2340` | Toolbar icons, filter chips, toggles, checkboxes, truncated filenames, repeated `Enabled`/`Details` |
| 6 | `chat_messaging_dark` | `CHAT` | `1080×2340` | Dark incoming/outgoing chat bubbles, timestamps, inline URL entity, isolated bubble drags |
| 7 | `commerce_receipt_entities` | `COMMERCE_ENTITIES` | `1080×2340` | URL/email/phone/coupon/tracking, date anti-FP, QR (`260×260`) + Code-128 (`560×140`), 2 `AssistCorrectionCase`s |
| 8 | `code_terminal_dense` | `CODE_TABLE` | `1080×2340` | Dark monospace code snippet + 3-column metrics table (`DRAG_LTR` + table cell `TAP_WORD`) |
| 9 | `social_photo_overlay` | `PHOTO_OVERLAY` | `1080×2340` | Textured hero photo, dark scrim, shadowed captions, `-3.5°` rotated badge, thumbnail `LASSO_IMAGE` |
| 10 | `multilingual_typography` | `MULTILINGUAL_TYPOGRAPHY` | `1080×2340` | Latin diacritics, currencies, CJK/Greek symbols (verified in `ppocrv6_tiny_keys.txt`), mixed weights, Assist repair |
| 11 | `nontext_icons_negative` | `NEGATIVE_CONTROL` | `1080×2340` | Zero text blocks (`0` FP gate), toggles/checkboxes/gears/dots/chevron/gradient/textured panel + `LASSO_IMAGE` |
| 12 | `landscape_two_pane` | `LANDSCAPE_LARGE_SCREEN` | `2340×1080` | Tablet-width two-pane navigation & article split with 80px `ColumnGutter` & leak guards |
| 13 | `occluded_cropped_scaled` | `OCCLUDED_CROPPED` | `1080×2340` | Opaque modal `PorterDuff.Mode.CLEAR` occlusion, 2 `CropCheck`s (exact & empty), letterboxed `1440×2340` 2x `CropViewport` |
| 14 | `cyrillic_article` | `CYRILLIC_SCRIPT` | `1080×2340` | Russian article, Ukrainian line, all-caps heading, Latin brand inside Cyrillic, English navigation (Cyrillic recognizer re-read) |
| 15 | `japanese_article` | `JAPANESE_SCRIPT` | `1080×2340` | Kana and kanji paragraphs, a kanji-only heading Tiny lacks characters for, `Wi-Fi` inside Japanese, English navigation |
| 16 | `korean_feed` | `KOREAN_SCRIPT` | `1080×2340` | Dark feed, numbers inside Hangul, Latin brand, short button |
| 17 | `arabic_article` | `ARABIC_SCRIPT` | `1080×2340` | Right-to-left reading order, a year and a Latin brand inside Arabic, `DRAG_RTL` and `DRAG_LTR` over right-to-left text |
| 18 | `hebrew_chat` | `HEBREW_SCRIPT` | `1080×2340` | Dark chat, a time and a Latin brand inside Hebrew, `DRAG_RTL` and `DRAG_LTR` |
| 19 | `hindi_news` | `DEVANAGARI_SCRIPT` | `1080×2340` | Conjuncts and vowel signs, a year and a Latin brand inside Hindi |
| 20 | `thai_settings` | `THAI_SCRIPT` | `1080×2340` | Stacked vowels and tone marks, `Wi-Fi`, percentages and numbers inside Thai |
| 21 | `mixed_scripts` | `MIXED_SCRIPT` | `1080×2340` | English comments with one line each of Japanese, Korean, Arabic, Hebrew, Hindi, Thai and Russian |

## Policy, Matching & Gates

Policy thresholds are checked into [policy.json](benchmarks/text-suite/policy.json):

- **Exact Lexicographic Matching:** 64-bit integer Hungarian assignment maximizing `(matchedCardinality, sum(iouQ))` with strict IoU ties broken deterministically.
- **Metrics Reported:** Exact and normalized word P/R/F1, region-ordered NFC code-point CER / Char Accuracy, `Ink IoU` (against rendered stroke ink) vs `Target IoU` (against `StaticLayout` line selection target boxes), `recognizedLineRecall`, and `readingOrderConcordance`.
- **Negative Control Isolation:** `nontext_icons_negative` is excluded from positive macro averages and gated strictly on `falsePositiveWordCount == 0` plus its `LASSO_IMAGE` crop check.
- **Required Check IDs:** Every fixture's expected `GATED_PASS` gesture IDs, `cropCheckResults` IDs, `qrCheckResults` IDs, and `AssistCorrectionCase` counts must execute cleanly with strict boolean `passed == true` (cannot be silently omitted or duplicated).
- **Performance & Display Gating:** Cold-start and warm-suite/fixture medians are gated only on matching hardware (`deviceModel`, `abi`, `androidApi`) during `standard`/`full` profiles with `interactiveVerified == true` (`Awake` display) and `thermalCompromised == false` (below `MODERATE`).

## Usage Commands

### 1. Host Verification Gate
```bash
./scripts/verify-local.sh
```

### 2. Quick Diagnostic Pass (with HTML Preview Overlays)
```bash
scripts/with-android-env.sh python3 scripts/run-text-suite.py run \
  --profile quick \
  --export-previews \
  --output-dir build/text-suite-diag
```

### 3. Standard PR Gate Against Committed Pixel 7 Pro Baseline
```bash
scripts/with-android-env.sh python3 scripts/run-text-suite.py run \
  --profile standard \
  --compare docs/benchmarks/text-suite/baselines/pixel-7-pro-arm64.json \
  --policy docs/benchmarks/text-suite/policy.json \
  --output-dir build/text-suite-report
```

Diagnostic partial subsets require `--allow-partial-subset` (e.g., `--fixtures two_column_layout --allow-partial-subset`) and are ineligible for baseline promotion.

### 4. Paired Alternating A/B Comparison Across Two Builds
```bash
scripts/with-android-env.sh python3 scripts/run-text-suite.py compare-ab \
  --base-apk path/to/base-debug.apk \
  --base-test-apk path/to/base-debug-androidTest.apk \
  --head-apk path/to/head-debug.apk \
  --head-test-apk path/to/head-debug-androidTest.apk \
  --base-commit <base-sha> \
  --head-commit <head-sha> \
  --pairs 3
```

### 5. Re-render Reports or Promote a Verified Baseline
```bash
python3 scripts/run-text-suite.py report \
  --results build/text-suite-report/results.json \
  --baseline docs/benchmarks/text-suite/baselines/pixel-7-pro-arm64.json \
  --summary-out build/text-suite-report/summary.md \
  --html-out build/text-suite-report/report.html

python3 scripts/run-text-suite.py update-baseline \
  --candidate build/text-suite-report/results.json \
  --baseline docs/benchmarks/text-suite/baselines/pixel-7-pro-arm64.json \
  --policy docs/benchmarks/text-suite/policy.json
```

`update-baseline` refuses non-promotable profiles (`quick`/`accuracy`), non-interactive or thermally throttled runs, skipped checks, partial fixture inventories, or candidates that regress against an existing baseline.

## Committed Pixel 7 Pro Calibration Summary

Baseline file: [pixel-7-pro-arm64.json](benchmarks/text-suite/baselines/pixel-7-pro-arm64.json) (`Pixel 7 Pro`, `arm64-v8a`, Android API 37), promoted when the seven new script fixtures (`japanese_article`, `korean_feed`, `arabic_article`, `hebrew_chat`, `hindi_news`, `thai_settings`, `mixed_scripts`) joined the catalog. The previous 14-fixture baseline could not be compared with a 21-fixture run, so it was replaced by the median of three clean runs (`sumWarmMedianMs`).

Three awake, non-throttled `standard` runs of the same build produced identical accuracy across all 21 fixtures (and identical outputs to the previous baseline on all 14 existing fixtures):

| Metric | Run 1 | Run 2 (Promoted) | Run 3 | 3-Run Spread | 4th `--compare` Verify |
| :--- | :---: | :---: | :---: | :---: | :---: |
| Macro Exact Word F1 | `96.10%` | `96.10%` | `96.10%` | `0.00%` | `96.10%` |
| Macro Char Accuracy | `98.56%` | `98.56%` | `98.56%` | `0.00%` | `98.56%` |
| Median Ink IoU / Target IoU | `0.710` / `0.862` | `0.710` / `0.862` | `0.710` / `0.862` | `0.000` | `0.710` / `0.862` |
| Negative-Control FPs | `0` | `0` | `0` | `0` | `0` |
| Process-Cold Median (ms) | `891.9ms` | `758.2ms` | `758.1ms` | `17.7%` | `745.8ms` (`PASS`) |
| Summed Warm Median (ms) | `41423.6ms` | `41401.3ms` | `40494.0ms` | `2.2%` | `36786.8ms` (`PASS`) |

While the 3-run warm-sum spread was tight (`2.2%`), individual fixtures remained noisy across identical runs. The largest single-fixture warm-median spread across the three calibration runs was on `multilingual_typography` (`1359.6`–`2296.4ms`), followed by `nontext_icons_negative` (`1083.4`–`1603.8ms`), which never reaches recognition. An initial `--compare` verify run at 33 °C was faster overall (`39825.0ms`) with identical accuracy but tripped one fixture gate by 5.0 ms (`chat_messaging_dark`, `1629.9ms` against a `1624.9ms` limit over Run 2's `1354.1ms`); a clean cool-phone `--compare` verify run (28.1 °C, Thermal Status 0) passed all 21 fixtures (`745.8ms` cold, `36786.8ms` warm). Read a single-fixture latency failure with that noise in mind, and confirm latency claims with paired comparisons.

## Security & Privacy Guardrails

- **Zero Device Disk Persistence:** Fixture bitmaps and intermediate image/pixel arrays remain strictly in RAM and are zeroed/recycled on close; no files or screenshots are written to app data or external storage.
- **No Serial Leaks:** Host tooling sanitizes device serials from error output and never writes serials into JSON, Markdown, HTML reports, or git commits.
- **Strict HTML Report Boundary:** `render_html_report` validates PNG magic headers, `IHDR`/`IEND` structure, and CRC32 checksums before embedding preview bytes and rejects malformed/SVG payloads.
- **No Extra Dependencies:** Built purely with existing repository dependencies and Python 3 stdlib (`gradle/libs.versions.toml` and `gradle/verification-metadata.xml` unchanged).
