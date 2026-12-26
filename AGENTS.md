# AGENTS.md — SnipSearch Engineering & Security Constitution

This file defines non-negotiable architectural, security, privacy, and build constraints for **SnipSearch** (`com.snipsearch`), a privacy-first, search-engine-agnostic "Circle to Search" assistant designed primarily for **GrapheneOS** and compatible with **Android 16–17 (API 36–37)**.

All AI coding agents (**Cursor**, **Codex**, and **Hermes**) and human contributors MUST strictly adhere to these rules on every task, commit, and pull request.

---

## 1. Core Architectural Invariants

1. **Trigger & Role Mechanism (`VoiceInteractionService` Only):**
   - SnipSearch operates strictly as a Digital Assistant (`android.permission.BIND_VOICE_INTERACTION` / `ROLE_ASSISTANT`) with a companion Quick Settings `TileService` that invokes `showSession()`.
   - **FORBIDDEN:** Never declare or use `AccessibilityService` (`BIND_ACCESSIBILITY_SERVICE`), `SYSTEM_ALERT_WINDOW`, or `MediaProjection` APIs.
2. **AOSP Trigger-Source Routing (Android 16–17):**
   - Inspect `args?.getInt("invocation_type", -1)` inside `VoiceInteractionSession.onShow(args: Bundle?, showFlags: Int)` using the AOSP `com.android.internal.app.AssistUtils` `INVOCATION_TYPE_*` values (hidden API, so `InvocationRouter` defines the integers itself):
     - `1` (`INVOCATION_TYPE_GESTURE`, swipe up from a bottom corner in gesture navigation) & `5` (`INVOCATION_TYPE_HOME_BUTTON_LONG_PRESS`, Home long-press in 3-button navigation): Launch the SnipSearch interactive overlay.
     - `6` (`INVOCATION_TYPE_POWER_BUTTON_LONG_PRESS`; never arrives on GrapheneOS, which keeps the power menu on long-press power): Route according to user preference:
       1. *Ignore / Disabled* (`hide()` immediately),
       2. *Delegate to Secondary Voice Assistant* (fire `Intent(Intent.ACTION_VOICE_COMMAND)` to user-selected package and call `hide()`), or
       3. *Trigger SnipSearch Overlay*.
   - Long-pressing the navigation handle is **not** an assistant trigger: AOSP routes it to Contextual Search, not to the `ROLE_ASSISTANT` app. Never describe or rely on it as a way to open SnipSearch.
3. **Single-APK + Scoped Network + GrapheneOS Network Toggle Degradation:**
   - The app is a single APK declaring `android.permission.INTERNET` to support the in-app Vanadium/System `WebView` bottom sheet and visual search uploads.
   - If the user revokes the **GrapheneOS Network toggle** (removing `AID_INET` / `GID 3003`), the app MUST NOT crash. It must detect offline state via `ConnectivityManager` / `SocketException`, disable the embedded `WebView` and remote image uploads, and degrade gracefully to offline text/QR extraction (`AssistStructure` + `PaddleOCR` + `ZXing`) and external browser `Intent.ACTION_VIEW` handoff.
4. **In-Process On-Device OCR:**
   - Primary on-screen text extraction and word bounds come from **PP-OCRv6 Tiny** (`det` + `rec` `.onnx` models bundled uncompressed in `src/main/assets/ocr/`) via `onnxruntime-android` (`>= 1.22.0`) in the main app process on background workers. Tiny covers Latin, Greek and Han only. Lines in Cyrillic, Japanese, Korean, Arabic, Hebrew, Devanagari or Thai are read again by a bundled recognizer for that script (`docs/plan.md` §4.3). OCR process isolation is not part of the security model; do not introduce a separate OCR service or process as a required security boundary.
   - `AssistStructure.ViewNode` data is kept for `FLAG_SECURE`/blocked-assist detection, local OCR misread correction hints (`OcrTextCorrection`), and fallback text selection when OCR returns no text or fails. Do **not** expose `AssistStructure` words as selectable before OCR completes (displaced view bounds and the mid-session swap degrade UX).
   - Keep pixel buffers and inference tensors in RAM with explicit ownership, cancellation, and cleanup. Load bundled models through local asset descriptors; no OCR Binder/AIDL or SharedMemory transport is required. OCR code must not perform network requests or persist screen content, but it shares the app UID, permissions, and address space: this is an application policy, not an OS-enforced sandbox.
   - Implementation note: OCR lives in `extraction.ocr`; the legacy isolated service and OCR AIDL transport have been removed. Native OCR faults can terminate or compromise the app process; this accepted tradeoff does not relax any other security or privacy rule.

---

## 2. Strict Memory, Storage & Privacy Rules

1. **Zero Disk Persistence for Screen Captures:**
   - **NEVER** write full screenshots, cropped bitmaps, `AssistStructure` dumps, or extracted screen text to disk (`cacheDir`, `filesDir`, `externalCacheDir`, `File.createTempFile()`, `Context.openFileOutput()`, or SQLite/Room).
   - Keep all screen capture buffers strictly in RAM (`Bitmap`, `ByteArrayOutputStream`, direct pixel/tensor buffers).
   - The one package allowed to write files is `translation.packs`, and only to install on-device translation language packs: Mozilla's model files, downloaded after the user taps **Download** in Settings or in the overlay's language bar and kept only when their size and SHA-256 match the catalog compiled into the APK, in `noBackupFilesDir`. It must never receive screenshots, OCR output, `AssistStructure` data or translations (`CapturePrivacyRegressionTest` enforces this).
2. **Uncropped Buffer Scrubbing & Active-Session Retention:**
   - The original frozen screenshot MAY stay in RAM for the active overlay session only: during text and image selection, after **Search** commits an image crop, while the results sheet is open, and when the user returns to the selection. This is a permission, not a requirement; releasing the screenshot earlier (for example, when the crop is committed) remains allowed. Keep at most that one full-screen bitmap: never retain an additional full-screen copy.
   - Only an independently allocated copy of the selected crop may enter the upload pipeline. Never pass the full screenshot, or a view of its pixels, to re-encoding, the `WebView` bridge, or `HttpsURLConnection`.
   - Release and zero transient full-screen intermediates (software copies of hardware bitmaps, luminance planes, OCR pixel and tensor buffers) as soon as the work that needed them finishes or is cancelled.
   - Immediately release the screenshot and scrub every session buffer when the overlay is dismissed, hidden or destroyed, when a new session replaces it, when the session is cancelled, and when a power-button press is delegated.
   - Inside `VoiceInteractionSession.onHide()` and `onDestroy()`, explicitly recycle/nullify all `Bitmap` references and zero out any `ByteArray` image buffers (`bytes.fill(0)`).
   - An exception is an image the user explicitly copies with the overlay's **Copy** action. It is clipboard data, pasted after the overlay closes: keep its re-encoded PNG only in RAM, serve it only through the clipboard's grant, zero it when the next image is copied, and refuse reads after one hour and zero it soon after (see `docs/plan.md` §4.2).
   - Only when the user taps **Open in browser** on Google Lens results, the independently re-encoded crop may outlive the overlay in RAM for up to 10 seconds. Serve the Lens form only to the default browser through a temporary read grant. Zero the crop on launch failure, replacement or expiry. Never pass the screenshot, extracted text, WebView cookies or session URL to the browser.
3. **Metadata Stripping on Image Upload:**
   - Before uploading any cropped image, re-encode the cropped `Bitmap` into a fresh in-memory `WebP` or `PNG` byte array (`Bitmap.compress()`), ensuring zero EXIF or device metadata is transmitted.
4. **Hardware-Backed Secret Storage (`AndroidKeyStore`):**
   - Custom provider API keys, Bearer tokens, and custom authentication headers MUST be encrypted using a zero-dependency `AndroidKeyStore` (`AES/GCM/NoPadding`, 256-bit) wrapper with `.setUnlockedDeviceRequired(true)` and StrongBox (`PackageManager.FEATURE_STRONGBOX_KEYSTORE`) with automatic fallback to standard hardware TEE.
   - **FORBIDDEN:** Do not use the deprecated `androidx.security:security-crypto` library, and never store plaintext credentials in Jetpack `DataStore` or `SharedPreferences`.
5. **Respect `FLAG_SECURE`:**
   - When `onHandleScreenshot(bitmap: Bitmap?)` receives `null` (because the foreground window set `FLAG_SECURE`), display a brief non-intrusive toast/banner explaining that the screen is protected by `FLAG_SECURE` and call `hide()`.
6. **No Automatic Text Search:**
   - Text extracted from the screen (`AssistStructure` text, OCR output, QR/barcode payloads) MUST stay on the device until the user explicitly acts on it: selecting text and tapping search, or tapping an action chip.
   - **FORBIDDEN:** Never send extracted text to a search provider, load it into the `WebView`, or hand it to an external browser automatically after the gesture.

---

## 3. Dependency & Supply-Chain Guardrails

1. **Forbidden Dependencies:**
   - **NO** Google Play Services (`com.google.android.gms.*`), Firebase (`com.google.firebase.*`), ML Kit (`com.google.mlkit.*`), or proprietary telemetry/analytics/crash-reporting SDKs (Sentry, Crashlytics, Bugsnag, Amplitude, etc.).
   - **NO** third-party HTTP client frameworks (`OkHttp`, `Retrofit`, `Ktor`) unless explicitly approved by the user. Use Android's built-in `javax.net.ssl.HttpsURLConnection` for REST/JSON Vision API calls and the System `WebView` for browser-based multipart searches.
   - **NO** native JNI libraries other than `com.microsoft.onnxruntime:onnxruntime-android` (`>= 1.22.0`, 16KB page-aligned) and `libandroidx.graphics.path.so`, which Jetpack Compose pulls in through `androidx.graphics:graphics-path` and loads at runtime (do not exclude it from packaging). QR/barcode decoding must use pure JVM/Kotlin `com.google.zxing:core`.
2. **Dependency Pinning & Checksum Verification:**
   - All dependencies must be declared in `gradle/libs.versions.toml` with exact version pins (no dynamic `+` versions or snapshot repositories).
   - Any addition or update in `gradle/libs.versions.toml` MUST be accompanied by updating `gradle/verification-metadata.xml` via:
     ```bash
     export GRADLE_USER_HOME="$(mktemp -d)"
     ./gradlew --write-verification-metadata sha256 help build
     ./gradlew --write-verification-metadata pgp,sha256 --export-keys help build
     ```
   - Both passes and the empty `GRADLE_USER_HOME` are required: with a warm cache, or with the `pgp,sha256` pass alone, Gradle omits some parent POMs and BOMs and the result fails on a clean machine. Confirm the result with `./gradlew --dependency-verification strict help build` from a second empty `GRADLE_USER_HOME`.
   - Pass `--no-daemon` to every run that uses a temporary `GRADLE_USER_HOME`, and delete the directory afterward. A daemon started there cannot be reused and keeps its heap until it idles out.
   - Gradle's key server lookups fail intermittently, and each failure is written as an `<ignored-key>` that later runs do not remove. If the result contains `<ignored-keys>`, repeat the second command with `--refresh-keys` added, then delete each `<ignored-key>` whose key now appears in `gradle/verification-keyring.keys`. The committed file should have no `<ignored-keys>`.
   - Set `<keyring-format>armored</keyring-format>` in the `<configuration>` block so only the reviewable `gradle/verification-keyring.keys` is used, and commit it together with `gradle/verification-metadata.xml`. Do not hand-edit checksums or add `<trusted-artifacts>` / `<ignored-keys>` entries to make a build pass.
3. **16KB Page Size & MTE Compatibility (Android 16/17 + GrapheneOS):**
   - Every native `.so` packaged in the APK must have 16KB ELF segment alignment (`-Wl,-z,max-page-size=16384`).
   - `AndroidManifest.xml` must keep `android:memtagMode="sync"` enabled on `<application>`.
4. **Release Signing Isolation (Protected `release` Environment Only):**
   - Gradle MUST only ever produce **unsigned** release APKs. Release signing happens exclusively in the `sign-and-attest` job of `release.yml`, inside the protected GitHub `release` Environment (see `docs/plan.md` §5.2 and `SECURITY.md`).
   - **FORBIDDEN:** Never add a release `signingConfigs` block (or `storeFile` / `storePassword` / `keyAlias` / `keyPassword` values) to any Gradle file, and never make a Gradle build read signing material from `local.properties`, `keystore.properties`, `gradle.properties`, or environment variables. Debug builds, and the non-debuggable `dogfood` build used for phone testing, use the Android Gradle Plugin's auto-generated debug keystore.
   - **FORBIDDEN:** AI coding agents must never generate, import, request, read, print, or commit a release keystore, its passwords, or any `release` Environment secret. The release key is created and held only by the human maintainer.

---

## 4. WebView & Network Security Rules

1. **Dual-Mode Visual Upload Pipeline (Anti-CAPTCHA & Agnostic):**
   - **Mode 1 — In-WebView Chromium `<form>` POST (for Browser Engines: Google Lens, Yandex, Bing, SearXNG):**
     - Load a minimal in-memory HTML bootstrap via `webView.loadDataWithBaseURL(providerOrigin, ...)` and serve the cropped image bytes from RAM via `WebViewClient.shouldInterceptRequest` into a `<form method="POST" enctype="multipart/form-data">`.
     - This preserves the authentic Vanadium/Chromium TLS (JA3/JA4) and HTTP/2/3 fingerprint and allows inline CAPTCHA challenges to be solved directly in the bottom sheet.
   - **Mode 2 — Scoped `HttpsURLConnection` (for REST / JSON / Vision LLM APIs):**
     - Execute `multipart/form-data` or JSON base64 `POST` requests strictly in memory with `HttpsURLConnection`, enforce TLS 1.3 / 1.2 via system trust anchors, and render the response or redirect URL in the bottom sheet.
2. **Smart Cookie & Session Isolation:**
   - Pre-seed stateless consent cookies (such as Google's `SOCS` cookie) in `CookieManager` to prevent EU/VPN GDPR consent walls from dropping image uploads.
   - Support two user-configurable cookie modes:
     - **Smart Retention (Default):** Retain anti-bot/CAPTCHA clearance cookies across searches with a configurable idle TTL and a 1-tap **"Clear Session"** broom button in the bottom-sheet header.
     - **Strict Ephemeral Mode (Opt-In):** Call `CookieManager.getInstance().removeAllCookies(null)`, `WebStorage.getInstance().deleteAllData()`, and `webView.clearCache(true)` on every `onHide()`.
3. **WebView Hardening:**
   - Disable file and content access inside the `WebView`:
     - `settings.allowFileAccess = false`
     - `settings.allowContentAccess = false`
     - `settings.javaScriptCanOpenWindowsAutomatically = false`
     - `settings.mediaPlaybackRequiresUserGesture = true`
   - Never register `@JavascriptInterface` bridges on untrusted remote origins.

---

## 5. Cursor, Codex & Hermes Workflow & Verification Rules

1. **Before Writing Code:**
   - Read `docs/plan.md` to confirm module boundaries, package structure, and current milestone requirements.
   - For overlay accessibility work, follow `docs/plan.md` §4.2 item 4: use semantics and custom accessibility actions, never visible controls gated on `AccessibilityManager.isEnabled`.
   - Keep changes scoped to a single milestone or package boundary (`assistant`, `extraction`, `extraction.ocr`, `search`, `security`, `storage`, `ui`) to enable conflict-free parallel execution across Cursor subagents, Codex tasks, and Hermes runs.
   - In fresh agent shells and worktrees, run Android commands through `scripts/with-android-env.sh` (for example, `scripts/with-android-env.sh ./gradlew assembleDebug`). It loads the workstation's SnipSearch environment, including its shared Gradle cache and debug identity. For initial provisioning see `docs/development.md`.
   - Do not set or override `GRADLE_USER_HOME` yourself (no per-task, per-worktree, or `mktemp` homes), except for the dependency-verification steps in §3.2. Gradle and Kotlin daemons are shared only within one Gradle home, so every extra home starts its own pair of JVMs. On a workstation with limited RAM, several sets of idle daemons are enough to push it into heavy swapping.
   - For changes requiring runtime verification, discover connected devices first and use an attached Android test phone. Two GrapheneOS test phones may be attached: the Pixel 7 Pro (`cheetah`), which is the only baseline-matching target for the standard text gate, and the Pixel 6 Pro (`raven`) for compatibility checks, manual scenarios, and parallel agents (see `docs/development.md`). In T3 use `device_list`, open the physical target by host and device ID, and use the returned agent-device command for interaction. Outside T3, discover targets with `scripts/with-android-env.sh adb devices -l`. Target the selected serial explicitly for installs and project test runners (`scripts/install-pixel-debug.sh <serial>`, `run-text-suite.py --serial <serial>`). If agent-device `open` reports `DEVICE_IN_USE`, another agent holds that phone: never close or reuse its session. Use a free phone that meets the check, or queue with `open ... --wait 120000`. If the required phone is missing, offline, unauthorized, ambiguous, or stays in use, ask the user to connect, authorize, or identify the available test device before substituting an emulator or skipping the check. Report the target and behavior actually verified.
   - During authorized device testing, wake the selected phone and swipe to unlock it yourself. If the lock screen requests authentication, use the approved credential flow or ask the owner to authenticate on the phone.
   - On the dedicated test phones (Pixel 7 Pro and Pixel 6 Pro), the maintainer has granted standing permission to uninstall and reinstall the SnipSearch debug app (com.snipsearch) when a verified debug signing-key mismatch prevents an update. Proceed without asking again, including when this clears app settings and stored provider credentials. Install the intended debug APK, restore the assistant role and test baseline settings, and continue verification.
   - Release your T3 device session as soon as device work ends, including after a failed test and before pausing for user input or handing off. Run the exact agent-device command returned by `device_open` with `close` and no app argument. Confirm your session is absent from `session list` and report any cleanup failure. Reacquire the device when testing resumes. Only the owning agent may close its session.
2. **Standard Verification Commands (Run Before Finishing Any Task):**
   - **Full Local Host Gate (Recommended — matches `.github/workflows/ci.yml`):** `./scripts/verify-local.sh`
     - Runs strict dependency verification, `lintRelease`, `testDebugUnitTest`, `assembleRelease` + 16KB ELF alignment (`scripts/check-elf-alignment.sh`), `assembleDebug assembleDebugAndroidTest`, binary AXML/DEX APK isolation (`scripts/check-release-isolation.sh`), the APK policy check (`scripts/check-apk-policy.py`), and Python host tests (`python3 -m unittest discover -s scripts -v -p 'test_*.py'`).
   - **Unit & Security Regression Tests:** `./gradlew testDebugUnitTest`
   - **Android Lint Security Gate:** `./gradlew lintRelease`
   - **Dependency Integrity Check:** `./gradlew --dependency-verification strict help`
   - **Release APK Assembly & 16KB Alignment Check:** `./gradlew assembleRelease`
   - **APK Isolation & Python Text-Suite Host Tests:** `./gradlew assembleDebug assembleDebugAndroidTest && scripts/check-release-isolation.sh && python3 -m unittest discover -s scripts -v -p 'test_*.py'`
   - **APK Policy Check:** `scripts/check-apk-policy.py` compares the built APKs with exact lists of permissions, exported components, native libraries and forbidden dependencies (§1.1, §3.1, §3.3). Change a list only when the maintainer asked for the new permission, component or library, and say so in the PR. Never extend a list just to make a build pass.
   - **On-Device Text Regression & Benchmark Gate (Required for OCR / Extraction / Overlay PRs):**
     - Required whenever a PR modifies `extraction.ocr`, `extraction` (`AssistStructure`, entity, QR/barcode), overlay text selection / gesture / crop logic (`ui`), or the text suite itself (`app/src/textSuiteShared`, `app/src/androidTest`, `scripts/run-text-suite.py`, `scripts/text_suite_lib.py`, `docs/benchmarks/text-suite/`).
     - Run on an awake physical Pixel 7 Pro (`interactiveVerified=true`; see `docs/text-test-suite.md` and `docs/development.md`):
       ```bash
       scripts/with-android-env.sh python3 scripts/run-text-suite.py run \
         --profile standard \
         --compare docs/benchmarks/text-suite/baselines/pixel-7-pro-arm64.json \
         --policy docs/benchmarks/text-suite/policy.json
       ```
     - Rules: pass `--serial <serial>` when explicitly targeting a device, and never print or commit device serials; use `--profile quick --export-previews` (and `--fixtures ... --allow-partial-subset`) only for local diagnostics (never as a PR gate or baseline candidate); use `compare-ab --pairs 3` when changes affect latency or accuracy; promote new baselines strictly via `scripts/run-text-suite.py update-baseline` on a matching awake, non-throttled Pixel 7 Pro (`arm64-v8a`, API 37) and never hand-edit baseline JSON or weaken `docs/benchmarks/text-suite/policy.json` to mask regressions; if no physical test phone is available, ask the user before skipping or substituting an emulator (per §5.1) and report real-engine checks as `NOT RUN (host CI)`.
3. **Testing Requirements:**
   - Every new domain parser (`AssistStructure` spatial tree, provider schema, URL/QR entity extractor, `AndroidKeyStore` cipher wrapper) must include deterministic JUnit / Robolectric unit tests.
   - Security invariants (zero disk writes during session lifecycle, buffer zeroization on `onHide()`, `WebView` file-access lockdown, and graceful fallback when `AID_INET` is revoked) must have dedicated regression tests.
   - Changes to OCR, word-bounds refinement, reading order, column isolation, entity/QR extraction, `AssistStructure` repair, or overlay text/gesture handling must keep all 21 fixtures in `app/src/textSuiteShared` passing, maintain zero test/fixture leakage into `debug`/`release` APKs (`TextSuiteIsolationTest` + `scripts/check-release-isolation.sh`), and add or update fixture or host tests for new edge cases.
4. **Harness-Specific Guidelines:**
   - **Cursor:** Leverage parallel subagents (`Task` / worktrees) per package after Milestone 1 is merged, and run `security-review` / `bugbot` subagents on branch diffs before merging.
   - **Codex:** Because Codex environments often run with network disabled after setup, never introduce unpinned dependencies mid-task without updating `gradle/libs.versions.toml` and `gradle/verification-metadata.xml`.
   - **Hermes:** Execute one milestone or package module at a time, using `./scripts/verify-local.sh` (or `./gradlew testDebugUnitTest lintRelease`) as the mandatory completion gate before committing.
