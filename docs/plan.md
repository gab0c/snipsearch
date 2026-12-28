# SnipSearch — Master Architecture & Implementation Plan (`docs/plan.md`)

## 1. Project Overview & Goals

**SnipSearch** (`com.snipsearch`) is an open-source, search-engine-agnostic "Circle to Search" assistant for **GrapheneOS** and **Android 16–17 (API 36–37)**.

### Core Value Proposition
- **Native Assistant Trigger Without Accessibility Abuse:** Uses Android's `VoiceInteractionService` (`ROLE_ASSISTANT`) to receive an on-demand screenshot (`onHandleScreenshot`) and view hierarchy (`onHandleAssist`) strictly at the moment the user invokes it—requiring **zero** `AccessibilityService`, **zero** `SYSTEM_ALERT_WINDOW`, and **zero** persistent background observation.
- **Trigger-Source Routing:** Uses AOSP `invocation_type` routing so swiping up from a bottom corner (or long-pressing Home in 3-button navigation) opens SnipSearch.
- **Unified In-App Bottom-Sheet UX:** Mounts a Jetpack Compose `BottomSheetScaffold` hosting the system `WebView` (Vanadium WebView on GrapheneOS) directly inside the `VoiceInteractionSession` window so users can resize the crop box and browse results seamlessly.
- **100% Offline Text, Entity & QR Extraction:** Uses **PP-OCRv6 Tiny** via **ONNX Runtime** on background workers in the main app process for on-screen text and its positions. `AssistStructure` supplies correction hints and fallback text. Pure JVM `ZXing` decodes QR codes and barcodes.
- **GrapheneOS Hardened & Reproducible:** Supports synchronous hardware Memory Tagging (`memtagMode="sync"`), 16KB page sizes, graceful offline degradation when the GrapheneOS Network toggle is disabled, `AndroidKeyStore` StrongBox/TEE encryption for custom API keys, and reproducible multi-ABI GitHub Releases with SLSA Level 3 provenance and `apksigcopier` verification.

---

## 2. Locked Architectural Decisions Summary

| Area | Locked Decision | Rationale |
| :--- | :--- | :--- |
| **Target Platform** | Android 16–17 (API 36–37): `minSdk` 36, `targetSdk` 37, `compileSdk` 37. 100% Kotlin + Jetpack Compose | Covers current GrapheneOS (Android 17) and the previous release; modern `VoiceInteractionSession`, in-memory OCR, and 16KB page-alignment support; zero legacy bloat. See §2.1 for what targeting API 37 changes. |
| **Assistant Role & Trigger** | `VoiceInteractionService` (`ROLE_ASSISTANT`) + AOSP `invocation_type` routing + Quick Settings `TileService` (`showSession()`) | Zero `AccessibilityService` or `MediaProjection` permissions. |
| **Process & Network Model** | Single APK with `INTERNET` + in-process OCR on background workers + GrapheneOS Network toggle degradation | Enables native single-window bottom-sheet `WebView` UX and offline OCR. OCR shares the app UID and address space; the OS Network toggle applies to the app as a whole. No OCR isolation guarantee is made. |
| **Text & Entity Extraction** | Primary: Bundled **PP-OCRv6 Tiny** (`onnxruntime-android >= 1.22.0`) in `/assets/ocr/`<br>Hints and fallback: `AssistStructure` ViewNode tree<br>Offline `com.google.zxing:core` QR/barcode and local selection actions | Screenshot-based word positions, zero disk I/O, zero Play Services, and 16KB page alignment. |
| **Visual Upload Pipeline** | **Hybrid Pipeline:**<br>1. In-WebView Chromium `<form>` POST (via `shouldInterceptRequest` RAM stream) for browser engines<br>2. `HttpsURLConnection` for REST/JSON Vision APIs | Preserves authentic Vanadium/Chromium TLS (JA3/JA4) & HTTP/2/3 fingerprint to prevent VPN CAPTCHAs and allows inline CAPTCHA solving. |
| **Cookie & Anti-CAPTCHA Policy** | **Smart Cookie Retention (Default)** + Pre-seeded `SOCS` consent cookie + 1-tap "Clear Session" broom button + "Strict Ephemeral" toggle | Prevents endless CAPTCHA loops on Mullvad/Proton VPNs and bypasses EU GDPR consent walls that drop image POST payloads. |
| **Post-Gesture UX** | Text selection on the frozen screen and an explicit **Search** action for image crops. | Keeps offline text selection separate from image upload. |
| **Search Providers** | Built-in Presets (Google Lens, Yandex, Bing Visual, Google, DuckDuckGo, Brave, Startpage) | Works out-of-the-box for all users while remaining 100% search-engine agnostic. |
| **Secret Storage** | Zero-dependency `AndroidKeyStore` (`AES-256-GCM`, StrongBox with TEE fallback, `setUnlockedDeviceRequired(true)`) | Protects custom API keys/headers against AFU lock-screen state, LFI, and rooted/recovery file extraction across GrapheneOS and Stock Android. |
| **Release & Supply Chain** | ABI Splits (`arm64-v8a`, `x86_64`) + Universal APK, signed in a protected GitHub `release` Environment + SLSA v1.0 provenance + `apksigcopier` reproducibility | Keeps Pixel/GrapheneOS APK ~18 MB smaller, isolates signing keys from coding agents, and enables cryptographic verification via Obtainium/AppVerifier. |

### 2.1 What Targeting Android 17 (API 37) Changes
`targetSdk = 37` opts the app into these Android 17 behaviours. Later milestones must account for them:
- **Local network endpoints are not supported for now:** on Android 17, connecting to a host on the local network requires the `ACCESS_LOCAL_NETWORK` runtime permission, which SnipSearch does not declare or request. A user-configured SearXNG or OpenAI-compatible endpoint on the LAN (for example a self-hosted SearXNG or Ollama) is therefore not supported on Android 17. Built-in presets and internet-hosted endpoints are unaffected. No milestone covers this.
- **Certificate Transparency is on by default** for the app's TLS connections. Android 16 leaves it off, so `network_security_config.xml` turns it on for every host (`NetworkSecurityConfigTest`). Android enforces it only while the phone has a log list less than 70 days old; the stock Android 16 emulator images have none and accept unlogged certificates. Do not opt out there.
- **Orientation, resizability and aspect-ratio locks are ignored on large screens (sw >= 600dp).** The settings UI must lay out correctly at any window size and must not rely on `screenOrientation`. The overlay keeps the orientation it opened in (§4.2); verify that this also holds on a large-screen emulator.
- **Native libraries loaded with `System.load()` must be read-only.** Bundled libraries loaded from the APK with `System.loadLibrary()` are unaffected; never extract and load a `.so` from writable storage.

---

## 3. System Architecture & Module Layout

The layout and OCR specification below describe the in-process architecture implemented under `extraction.ocr`. OCR isolation is not a security boundary.

```
snipsearch/
├── AGENTS.md
├── docs/
│   └── plan.md
├── gradle/
│   ├── libs.versions.toml
│   └── verification-metadata.xml
├── app/
│   ├── build.gradle.kts
│   ├── proguard-rules.pro
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/ocr/
│       │   │   ├── PP-OCRv6_tiny_det_infer.onnx
│       │   │   ├── PP-OCRv6_tiny_rec_infer.onnx
│       │   │   ├── ppocrv6_tiny_keys.txt
│       │   │   └── ...  (a recognizer and dictionary per further script, listed in ScriptReader.kt)
│       │   ├── kotlin/com/snipsearch/
│       │   │   ├── assistant/
│       │   │   │   ├── SnipVoiceInteractionService.kt
│       │   │   │   ├── SnipVoiceInteractionSessionService.kt
│       │   │   │   ├── SnipVoiceInteractionSession.kt
│       │   │   │   ├── OverlayActivity.kt
│       │   │   │   ├── SnipRecognitionServiceStub.kt
│       │   │   │   ├── InvocationRouter.kt
│       │   │   │   └── SnipQuickSettingsTileService.kt
│       │   │   ├── extraction/
│       │   │   │   ├── AssistStructureParser.kt
│       │   │   │   ├── EntityAndQrDetector.kt
│       │   │   │   ├── ScreenCodeScanner.kt
│       │   │   │   ├── CodeLuminance.kt
│       │   │   │   └── ocr/
│       │   │   │       ├── OcrCoordinator.kt
│       │   │   │       ├── SessionOcrRunner.kt
│       │   │   │       ├── PaddleOcrEngine.kt
│       │   │   │       └── CtcBeamDecoder.kt
│       │   │   ├── search/
│       │   │   │   ├── SearchProviderConfig.kt
│       │   │   │   ├── BuiltInProviders.kt
│       │   │   │   ├── CustomProviderSchema.kt
│       │   │   │   ├── WebViewFormUploadBridge.kt
│       │   │   │   ├── RestVisionApiClient.kt
│       │   │   │   └── CookieSessionManager.kt
│       │   │   ├── security/
│       │   │   │   ├── KeystoreSecretCipher.kt
│       │   │   │   └── MemoryScrubber.kt
│       │   │   ├── storage/
│       │   │   │   └── ProviderSelectionStore.kt
│       │   │   ├── translation/
│       │   │   │   ├── ondevice/          # Firefox Translations models on ONNX Runtime; no network, no files
│       │   │   │   └── packs/             # Language pack catalog, downloads and storage; never screen content
│       │   │   └── ui/
│       │   │       ├── overlay/
│       │   │       │   ├── OverlayScreen.kt
│       │   │       │   ├── AdjustableCropBox.kt
│       │   │       │   ├── SelectableTextLayer.kt
│       │   │       │   ├── EntityActionChipsRow.kt
│       │   │       │   └── ResultsSheet.kt
│       │   │       └── settings/
│       │   │           ├── SettingsActivity.kt
│       │   │           ├── SettingsPage.kt
│       │   │           ├── SetupActivity.kt
│       │   │           ├── PracticeActivity.kt
│       │   │           ├── HelpActivity.kt
│       │   │           ├── AboutActivity.kt
│       │   │           ├── PrivacySettingsActivity.kt
│       │   │           └── TranslationLanguagesActivity.kt
│       │   └── res/
│       │       └── xml/
│       │           ├── interaction_service.xml
│       │           ├── recognition_service.xml
│       │           ├── network_security_config.xml
│       │           └── data_extraction_rules.xml
│       └── test/
│           └── kotlin/com/snipsearch/...
```

---

## 4. Detailed Subsystem Specifications

### 4.1 Assistant Lifecycle, Trigger Routing & Quick Settings Tile

#### Manifest Declarations (`AndroidManifest.xml`)
```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />

    <queries>
        <!-- Default browser for Custom Tabs and the text results header icon -->
        <intent>
            <action android:name="android.intent.action.VIEW" />
            <category android:name="android.intent.category.BROWSABLE" />
            <data android:scheme="https" />
        </intent>
        <!-- Power-button hand-off targets -->
        <intent>
            <action android:name="android.intent.action.VOICE_COMMAND" />
        </intent>
        <intent>
            <action android:name="android.intent.action.ASSIST" />
        </intent>
    </queries>

    <application
        android:label="@string/app_name"
        android:memtagMode="sync"
        android:allowBackup="false"
        android:fullBackupContent="false"
        android:dataExtractionRules="@xml/data_extraction_rules"
        android:networkSecurityConfig="@xml/network_security_config"
        android:usesCleartextTraffic="false"
        android:supportsRtl="true">

        <!-- 1. VoiceInteractionService (ROLE_ASSISTANT entry point) -->
        <service
            android:name=".assistant.SnipVoiceInteractionService"
            android:label="@string/app_name"
            android:permission="android.permission.BIND_VOICE_INTERACTION"
            android:exported="true">
            <meta-data
                android:name="android.voice_interaction"
                android:resource="@xml/interaction_service" />
            <intent-filter>
                <action android:name="android.service.voice.VoiceInteractionService" />
            </intent-filter>
        </service>

        <!-- 2. VoiceInteractionSessionService -->
        <service
            android:name=".assistant.SnipVoiceInteractionSessionService"
            android:permission="android.permission.BIND_VOICE_INTERACTION"
            android:exported="false" />

        <!-- 3. Mandatory Stub RecognitionService required by Android RoleManager -->
        <service
            android:name=".assistant.SnipRecognitionServiceStub"
            android:permission="android.permission.BIND_REMOTEVIEWS"
            android:exported="true">
            <intent-filter>
                <action android:name="android.speech.RecognitionService" />
            </intent-filter>
            <meta-data
                android:name="android.speech"
                android:resource="@xml/recognition_service" />
        </service>

        <!-- OCR runs in-process on background workers; no OCR service is declared. -->

        <!-- 4. Quick Settings Tile (triggers showSession() when ROLE_ASSISTANT is active) -->
        <service
            android:name=".assistant.SnipQuickSettingsTileService"
            android:label="@string/tile_label"
            android:icon="@drawable/ic_qs_snipsearch"
            android:permission="android.permission.BIND_QUICK_SETTINGS_TILE"
            android:exported="true">
            <intent-filter>
                <action android:name="android.service.quicksettings.action.QS_TILE" />
            </intent-filter>
        </service>

        <activity
            android:name=".ui.settings.SettingsActivity"
            android:exported="true"
            android:launchMode="singleTop"
            android:windowSoftInputMode="adjustResize">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
            <!-- Holding the Quick Settings tile. -->
            <intent-filter>
                <action android:name="android.service.quicksettings.action.QS_TILE_PREFERENCES" />
            </intent-filter>
        </activity>
    </application>
</manifest>
```

#### AOSP Invocation Routing (`InvocationRouter.kt`)
Android 16–17 passes `"invocation_type"` inside `args: Bundle?` to `VoiceInteractionSession.onShow(args, showFlags)`:
- `INVOCATION_TYPE_GESTURE = 1` (Swipe up from a bottom corner in gesture navigation)
- `INVOCATION_TYPE_HOME_BUTTON_LONG_PRESS = 5` (3-button navigation Home long-press)
- `INVOCATION_TYPE_POWER_BUTTON_LONG_PRESS = 6` (Long-press Power button. This is the AOSP and stock Pixel default; GrapheneOS reverts long-press power to the power menu and removes the setting, so this value never arrives there)
- `INVOCATION_TYPE_QUICK_SETTINGS_TILE = 100` (Custom internal constant passed when triggered via `SnipQuickSettingsTileService`)

The tile starts the translucent `TileCaptureActivity` with `startActivityAndCollapse`, so SnipSearch is the foreground UID that Android 17 requires before it keeps `SHOW_WITH_SCREENSHOT`. The assist screenshot captures the whole display, and the activity resumes while the shade is still collapsing. `TileCaptureGate` waits until the activity gains window focus from the shade, with a timeout fallback. After gaining focus, the activity sets its window alpha to zero, releases input focus, and waits briefly for the underlying app's system bars before calling `showSession()`. The activity declares an empty `taskAffinity`, so it never joins an open SnipSearch task and brings settings to the front, which would leave the assistant capturing its own app.

The tile is never `STATE_UNAVAILABLE`, because System UI drops taps on an unavailable tile. Without the assistant role a tap opens setup. If the role is held but Android has not started the assistant service, there is no session to show, so `TileCaptureActivity` stays and says what to do. Holding the tile opens Settings.

A show ends in one of three notices when there is nothing to capture:
- **Protected screen.** A blocked assist structure means `FLAG_SECURE`. It wins whichever signal arrives first, including after another notice is up. The capture is scrubbed at once, and the notice closes by itself after 2.5 seconds or the time chosen in Android's accessibility settings, up to 30 seconds.
- **Screen access off.** Android refused the screenshot (`null`). The card pictures the setting and links to it.
- **Timeout.** No screenshot came within 2.5 seconds. The card offers another try first and the setting second, because nothing says the setting is off. The retry goes through `TileCaptureActivity`, for the same foreground requirement as the tile.

If the overlay activity cannot start, a toast says SnipSearch couldn't open, with no screen content.

The first three values come from the hidden `com.android.internal.app.AssistUtils` class and are identical on the AOSP `android16-release` branch and on GrapheneOS's Android 17 branch, so `InvocationRouter` defines them itself. Two neighbouring values are **not** SnipSearch triggers: `7` is `INVOCATION_TYPE_ASSIST_BUTTON` (a physical assistant key) and `8` is `INVOCATION_TYPE_NAV_HANDLE_LONG_PRESS`.

Long-pressing the navigation handle does not open the `ROLE_ASSISTANT` app. AOSP's launcher sends it to Contextual Search (`config_defaultContextualSearchPackageName`), which is Circle to Search on stock Pixel and is unset in the AOSP and GrapheneOS framework configuration.

When `invocationType == 6` (`POWER_BUTTON_LONG_PRESS`), `InvocationRouter` applies the action from `PowerButtonPolicy`: `IGNORE` scrubs and hides, `DELEGATE` scrubs, launches the chosen assistant and hides, and `OPEN_SNIPSEARCH` opens the overlay. `PowerButtonPolicy` always returns `OPEN_SNIPSEARCH`; no setting selects another action.

---

### 4.2 Interactive Overlay, Gesture Capture & Post-Gesture UX

1. **Frozen screen and floating controls**
   - The session keeps capture, routing, OCR and the screen state, but never shows its own window: Android stacks the session window above the notification shade, so a shade pulled over it opened unseen. The session starts `OverlayActivity`, a translucent, non-exported, `excludeFromRecents` activity, with `startAssistantActivity()` as soon as a show needs a screen, while the capture is still arriving, and draws into it once attached. The status bar and shade stay above the activity, so the shade opens over the overlay and closing it comes back to it. The capture never leaves the process: the activity reaches the session in RAM, never through Intent extras.
   - Closing: the activity closes the overlay when it stops or loses the top resumed spot to another activity (Home, Recents, an app opened from the shade, a notification or the overlay). Whichever side ends first, the session scrubs at once and the other side ends too. Invoking the assistant again while the overlay is open keeps the overlay as it is, and brings it back if it is fading out, because that capture would show the overlay itself. The paused app stays visible under the activity; touches on the status bar go to System UI, so text under the status bar cannot be selected.
   - Use the activity's full drawing area, under the status bar, navigation bar and display cutout, for the screenshot. Anchor translucent controls above it and apply system insets to the controls. Moving or resizing a card must preserve the screenshot's scale, position, and selection coordinates.
   - Lock the overlay to the display orientation at launch. Rotating the device during a session must not rotate the overlay or move the screenshot.
   - Treat protected and unavailable captures according to §4.1.
2. **Text selection**
   - Start in text mode. Tap a word to select it, drag across words to select a range, and adjust either endpoint with a handle. Draw the highlight over the screenshot pixels at their existing positions.
   - Offer **Copy text** for the selected range and entity actions based on that range. Put explicitly copied text on the standard Android clipboard as plain text. Keep the assistant and current selection open so the user can search after copying. A tap on Copy copies the selection exactly. Holding it offers **Copy as paragraph**, which joins lines that only wrapped at the margin (without a space in Chinese, Japanese and Thai, and dropping a line-end hyphen only with evidence that it split a word), and **Copy with line breaks**, which keeps every line of the screen. Say "Copied" only when Android's clipboard took the write, and show a message when it did not. Keep extracted text local until the user chooses an action.
   - A selection stays until something replaces or clears it. A tap away from text clears a text or image selection and brings back the starting state; only the next such tap selects an image square. An unclear stroke or an interrupted drag leaves the selection as it was. The toolbar hides while a finger drags a handle, the crop or a new stroke. Dragging a handle magnifies the text at it, and a handle stays in its column unless the finger is clearly on a word of another one. Text is recognized from top to bottom across the whole screen, so a selection whose ends both sit in one column leaves out the rows beside it.
   - On GrapheneOS Android 17, Copy shows a tappable clipboard preview above the assistant and keeps the text selection active even after the preview times out. Opening the system clipboard editor from the preview card or the Android Sharesheet from its Share button dismisses the assistant and ends the selection. The preview sits in the bottom left corner, so after a copy the toolbar moves out of that corner.
   - Keep the frozen screen in RAM for the duration of text selection and scrub session buffers on hide. The screenshot retention rule for the whole session is in **Screenshot retention** below.
3. **Image selection**
   - Circle an area, or tap a spot without text, to select image pixels. A tap selects a 100 dp square centred on it, moved inside the screenshot at its edges. A tap that lands before OCR finishes waits for it, so a tap on a word still selects the word. Selecting a region before full-screen OCR finishes cancels that OCR and scans the region for QR codes and barcodes offline. Leaving the image selection restarts OCR. Until a tap resolves, a ring marks where it landed. A crop never includes the rows under the live status bar, which the overlay does not show. Once the full-screen code scan has finished, a selection reads its codes from that scan without scanning again and hides code chips outside the selection. When the crop locks, show the crop at its original screen coordinates while the image results are open. The full screenshot, its OCR text and its decoded codes stay for **Back to crop** (see **Screenshot retention**).
   - The selection's actions float below the box, or above it when there is no room, in the same bubble as a text selection's: **Search**, **Copy** and any codes found inside the box. There is no bottom panel. A tap outside the box and its corner targets clears it, or selects the word it hits. A stroke there selects text or a new lasso, which replaces the box. Screen readers get a **Clear image selection** action on the box, and hear its size, its position and the screen edges it touches.
   - **Copy** re-encodes the selected pixels in RAM as a fresh PNG without metadata and puts a `content://` link to it on the clipboard, keeping the overlay and selection open. A paste happens after the overlay closes, so the PNG bytes outlive the session: SnipSearch keeps the one copied image in RAM, never on disk, served by a non-exported provider that only the clipboard's grant opens. It zeroes the image when the next one is copied. After one hour, when Android clears the clipboard, reads are refused and an inexact alarm zeroes it; Android can defer that alarm, so opening the overlay also zeroes an expired image. A paste streams through a non-blocking pipe that gives up after 30 seconds, so a stalled reader cannot keep a copy. A process restart loses it.
   - **Search** is the explicit crop commit action. Tapping **Search** commits the crop and starts the visual search flow. Open the results sheet fully expanded at once, including while loading. It shares the text results sheet's sizes and gestures. **Back to crop**, Back, or a downward swipe from reduced height, ends the image search and returns to the whole screen with the same area selected, so the user can adjust it and search again, select another area, or select text. Drawing, moving, and resizing never submit the crop. Re-encode the crop in RAM before upload. Send extracted text only through an explicit user action.
   - **Screenshot retention.** The policy (`AGENTS.md` §2.2) allows the original frozen screenshot to stay in RAM for the active overlay session, including after **Search** commits a crop, while results are shown and after **Back to crop**. Releasing it earlier is also allowed. Only an independently allocated copy of the crop enters the upload pipeline, no second full-screen copy is kept, transient full-screen buffers are scrubbed when their work ends, and dismissal, hide, destruction, session replacement, cancellation and power-button delegation release the screenshot at once. *Current behavior:* **Search** copies the crop into a new bitmap for the upload and keeps the screenshot until the overlay closes, so **Back to crop** returns to the whole screen. Returning scrubs and recycles the crop copy.
4. **Screen reader access**
   - Give screen reader users semantics, not extra visible controls: labels, roles, live-region announcements, and custom accessibility actions on existing nodes. The overlay must look and behave the same whether or not accessibility services are running.
   - Do not gate visible UI on `AccessibilityManager.isEnabled`. It is true whenever any accessibility service runs, including password managers, automation apps, and UiAutomation test tools. A visible **Select text** button gated this way (#59) showed up for sighted users, selected the whole capture despite its label, and pushed code chips and the selection toolbar upward. It was removed.
   - Overlay text selection with TalkBack is not implemented yet. Follow the plan in issue #64 (semantic nodes for recognized lines with select actions) rather than adding a button.
5. **Hold to choose**
   - `HoldButton` is the one way a button offers alternatives. A tap does the usual thing. Holding it fans compact round choices out of the button's start side (left in LTR, up-start / start / down-start on a fixed arc), mirroring to the other side if there is no room, wrapping long names to stay beside the button, then falling back to a row above or below — always measured from the button, clear of the fingertip, and sliding/fading out over 150 ms with a small stagger (or jumping when system animations are off). Dragging onto one without lifting highlights it, and lifting picks it; lifting on the button or away from every choice cancels. `HoldChoicesLayer` draws the choices last in the overlay and takes no touches.
   - Every choice is also a custom accessibility action on the button. With a keyboard, holding Enter, Menu or Shift+F10 opens the choices, arrows move, Enter picks and Escape cancels.
   - **Search** offers the other engines for one search in fixed `SearchEngine.text` / visual order; the default changes only in Settings, and the button carries the default engine's bundled icon (see [search engine icons](engine-icons.md)). A one-off engine goes through the same session, origin, navigation and cookie policy as when it is the default. **Copy** fans out the two text formats above with the same layout and motion. **Translate** offers only the other translation services, including **On device** before a language is downloaded, which opens the downloads. The two **language buttons** offer up to three likely languages, by name only, in a column over or under the button, whichever side has more room. Opening the choices sends nothing.

#### In-place translation

The translation action appears after OCR finds words and stays while something is selected, unless a crop reaches under it. It uses visible OCR lines and their screenshot coordinates, excluding the live status bar and avoiding displaced Assist-only bounds. Adjacent lines are grouped for translation and reflowed inside their original area, sampling the local background and ink. Each translation keeps the original's text size, weight, line spacing, left edge and baseline, found by comparing the recognized text in the system font with its ink on the screen; labels measured within a few percent of each other share one size. Only a one-line Chinese, Japanese or Korean label translated into a sparser script such as Latin is set larger (1.25×), because its characters fill more of their nominal size. A single line can use clear space around it, up to the screen's own text margin. A translation that still needs more room first closes up its lines, then shrinks. Centered headings and button labels keep their midpoint. A title and smaller details under it are translated and set apart. Nearby blocks share the gap between them, and a change in background color stops expansion before an icon or other content. This approximation works best on plain backgrounds. Over a translated screen, text selection covers the translated words where they are drawn, plus original words outside translated paragraphs; Search and Copy act on the selection, but image selection and code chips are suspended, and a tap away from text sends the language bar to the other end of the screen. The bar can also be dragged up and down at any time, including before a translation, and stays where it is left until the original is shown. Its drag handle is a labelled button for screen readers. The source, the arrow, the target and the back button share one row at every width and text size, with messages, consent and downloads in a scrolling area above them. A name that doesn't fit shrinks by up to 30%, then fades at its end; Chinese puts "Simplified" or "Traditional" on a second line. The full names stay in the buttons' screen reader labels. Holding the source offers Detect once a source is set, then the languages found on the screen, the user's earlier picks and downloaded languages; holding the target offers earlier picks, the phone's languages, English and downloaded languages. The current choice and the language on the other side are left out. Showing the original restores normal interaction.

Providers implement `ScreenTranslator` and register through `TranslationProviders`, each with the source and target languages its menus offer. With no provider registered, the overlay shows no translation action. With more than one, the language bar shows a provider menu. The overlay starts with the provider of the last submission, otherwise the first that offers the saved target. Switching providers keeps the languages the new one offers and behaves like a language change. A remote provider receives recognized text, never the screenshot. The user confirms each remote provider once before its first submission. After that, tapping the provider or changing a language submits immediately, and a language change cancels any request in flight. Before confirmation, opening the assistant or editing a language never submits text. A local provider needs neither consent nor network access. The target defaults to the system language when it is offered, otherwise English. Only the chosen target language, the last five languages the user picked by hand on each side (tags, never what was detected), the provider of the last submission and per-provider consent persist. A batch is limited to 128 blocks and 4,800 characters. Missing, duplicated or unparseable results leave the original visible. Closing the overlay, editing a language or switching providers closes the translator, and replies from a closed translator are ignored.

Google Translate is the first provider. It sends one bounded HTTPS POST per submission to the web batch endpoint, without automatic redirects, and matches each reply to its block by RPC id. Its cookie session is scoped to the fixed Google endpoint. A redirect, HTTP 403 or 429, or an HTML reply opens verification in a hardened WebView with restricted main-frame navigation and session clearing. Only an explicit **Try again** resubmits. Closing the overlay cancels the request and releases the verification view.

On-device translation runs Firefox Translations models in the app process on the bundled ONNX Runtime, with no network and no new native code. It reads Mozilla's own files as they are: the int8 model (`model.*.intgemm.alphas.bin`), the SentencePiece vocabulary and the lexical shortlist. Every tensor goes to ONNX Runtime as an external initializer of a weightless graph, one encoder and decoder per architecture ("base-memory" and "tiny"), generated by `scripts/build-marian-graphs.py`. A model whose settings, tensor names or shapes don't match a bundled graph is refused. The code lives in `translation.ondevice`:

- A Kotlin SentencePiece unigram tokenizer that matches the reference implementation, including the precompiled normalization map and byte fallback.
- Sentence splitting inside each block. Sentences longer than 128 pieces are translated in parts, as Firefox does.
- Greedy decoding capped at twice the input length, as Firefox sets it.
- One vocabulary shortlist per submission, built from every sentence on the screen. Built per batch of 16 lines, short UI strings got too few candidates and some words came out misspelled; the research measured that as a significant COMET-22 loss on Russian.
- An English pivot when no direct pack exists.
- **Detect** treats a block as already being in the target language until there is real evidence of another one. Evidence is a block's writing system, or for Latin script its common words, word endings and telling letters such as ß, ł or ó (`LanguageWords.kt`; a word several languages share counts for each). File names, handles, code and words with digits are skipped, and a capitalized word inside a line may be a name, so it barely counts.
  - **To name a language**, one block needs at least 18 letters (or 30% of the screen's) and a clear lead over the target, or many short labels have to lean the same way. For other writing systems it takes four different kana, Han or Hangul characters or eight letters of another script in one block, or 40% of the screen in short labels or replies with different characters. The OCR reads icons as one to three such characters ("日" for a terminal icon), which used to turn English chats into Chinese.
  - **To offer its download**, it needs more, in every writing system: one block of at least 20 letters that is 8% of the screen by itself, or shorter blocks that add up to 30%. Below that the language is only named, and picking it as the source offers the download.
  - **Blocks without evidence** follow the screen's language. Malay and Indonesian, and Czech and Slovak, are too close to tell apart block by block, so a whole screen is in one of them.
  - Blocks already in the target language, or in a language with no pack, stay as they are, so a mostly English screen with a few Chinese titles translates just the titles. The language bar counts other languages by block, putting the most common first. The source picker shows counts for the languages the provider can translate. Tapping a language opens the full list, which fills a phone and is a centered panel from 600 dp: languages on the screen and suggested ones come first, then all by name. Search matches a language's local name, its own name or its tag, ignoring case and accents. Detect stays pinned above the source list. Where evidence is close, a language that is already installed wins, so a Spanish reader isn't asked to download Catalan for an ambiguous label. Russian, Ukrainian and Bulgarian are told apart the same way. When a language is missing or its pack is damaged, the language bar names it and offers the download in place, the one with the most blocks first and at most two. A row beyond those opens Settings with that language highlighted; only the language tag crosses that boundary. The screen translates by itself once the download finishes, if its translation is still open. Google Translate reports the source per block when its response includes it. The overlay distinguishes unchanged, unidentified and already translated text, and gives each paragraph its own screen-reader target. Ink below 4.5:1 contrast on the sampled background falls back to black or white.
- Work on one background thread shared by every overlay in the process. A newer submission or closing the overlay stops it at the next decoding step. Up to two loaded directions stay loaded across overlays, so reopening the assistant or changing a language doesn't reload a model. They are released after two minutes without a submission, or when the system reports memory pressure. They hold no screen text.
- **Numbers.** Mozilla's Japanese model sometimes changes a digit ("3776.12 m" became "37766.12 m", in Firefox's own engine too). `TranslatedNumbers` puts such a measurement back only when the sentence and its translation differ in exactly one number, by one digit, and the same unit symbol (m, km, kg, °C, % and a few more) directly follows it in both. Every other number stays as the model wrote it: a wrong repair is worse than none.

The provider is always offered, listed before Google Translate. Its menus include every downloadable language so the selected target stays available while packs download.

Language packs are downloaded in Settings (**On-device translation**) or from the language bar, and only after a tap on **Download**, never automatically. The language is guessed on the phone after the user taps Translate, and the download request carries nothing from the screen: the server learns which language was fetched, as it does from Settings. The code lives in `translation.packs`, the only package allowed to write files (AGENTS.md §2.1), and it never handles screen content:

- **Catalog in the APK.** `PackCatalogData.kt`, generated by `scripts/build-translation-catalog.py`, lists each direction's files with size, SHA-256, Mozilla's CDN path and the file's name on the mirror. It takes the release Firefox for Android gets for every app language paired with English, and keeps only models the engine can run: a "base-memory" or "tiny" architecture, checked against the settings embedded in each model, with a setting an older Marian left out counting as Marian's default. Most directions share one vocabulary between the languages. English to Chinese, Japanese and Korean, and both Traditional Chinese directions, have one per language (`srcvocab.spm` and `trgvocab.spm`): the engine then embeds the source with the model's encoder embedding and the output with its decoder embedding, which is also the output layer, and the shortlist doesn't copy source pieces into the output. Traditional Chinese has the pack code `zh_hant`, and **Detect** prefers it for a block with more Traditional than Simplified forms of common characters. There is no remote index, so the APK signature covers every file the app can load. 72 directions over 36 languages, 2.4 GB in all; a language downloads both of its directions, 43–106 MB. Irish isn't offered: Mozilla has no model.
- **Download.** One language at a time, over `HttpsURLConnection` with no cookies, a generic User-Agent, and HTTPS-only redirects. Each file comes from Mozilla's CDN (`firefox-settings-attachments.cdn.mozilla.net`, the uncompressed copies Firefox's older model collection serves) or, when that fails or serves other bytes, from the `translation-models-1` release on this repository, which mirrors the same files. Bytes are hashed while streaming and a file is kept only when its size and SHA-256 match. The server learns the phone's IP address and which language it fetched.
- **Install.** Files are written to a staging directory under `noBackupFilesDir/translation-packs/`, synced, checked again and renamed into place, so a direction is complete or absent; leftovers from an interrupted download are deleted at startup. Each direction records the hashes it was installed with, and a pack whose hashes the catalog no longer lists is not offered. Each file is hashed again once per process before its first use, and a pack that no longer matches is deleted. `data_extraction_rules.xml` keeps packs out of backups and device transfers.
- **States.** Settings groups installed, pending and available languages on entry and updates progress in place. It shows total storage, asks before deletion or a metered download, and distinguishes queued from active downloads. Cancellation remains available through verification. The final rename and state change exclude cancellation so the two cannot both succeed. A failed download names its cause: no network access (including GrapheneOS's Network permission revoked), not enough space, a network error, or files that didn't match. Downloads keep running while the app process lives; one that stops partway installs nothing.

#### Glowing feedback and gesture intent

- Use the same thick white finger trail and blue fingertip halo for text and image drags. Keep the full white stroke until release, including while the finger pauses. Ignore small touch jitter. Outline the white trail so it stays visible on light backgrounds. Each blue halo sample fades over 240 ms. Acceleration narrows newly drawn samples. Clear the trail and halo when the finger lifts or the gesture is cancelled. A completed text gesture leaves the regular highlight and handles. A completed image lasso leaves a white frame with thicker, round-ended corner grips and a dark outline. The grips shorten on small selections. The crop remains rectangular and the corner touch targets stay 64 dp across. Choose the nearest corner when targets overlap. Dragging anywhere else inside the box moves the whole box. Its size and the finger's exact offset inside it are kept from the first touch, and its edges stay within the captured image. Corner targets keep precedence over moving and keep their full reach outside the box. Inside the box, each corner claims at most a third of each side, so even a minimum-size box keeps a central core that moves it. A touch outside the box clears it or starts a new selection, and moving never starts a search. Keep the screenshot's position and scale fixed throughout.
- Give an existing text or crop handle first claim on the gesture. For a new stroke, show a neutral preview while intent is unclear. On release, treat a closed or nearly closed path that encloses enough area as an image lasso, including a rough square or rectangle. Treat an open path that follows visible words or crosses adjacent text lines as text selection. Use word hit tests and reading order so horizontal drags work in both directions and vertical drags can span lines.
- Keep the explicit text and image controls available for ambiguous gestures. A straight diagonal drag selects text when both ends sit on words; a diagonal that starts or ends off text could describe either a text range or an image crop and stays ambiguous. Gesture detection can suggest an adjustable crop. **Search** commits that crop; the full screenshot stays for **Back to crop** (see **Screenshot retention**).
- Verify tap and handle behavior, left-to-right and right-to-left text drags, vertical multiline drags, and rough rectangles even when they enclose text. Verify that diagonal drags between words select text at any angle, and that short jitter and diagonal strokes that start or end off text do not create a crop. Prototype with the current word bounds and verify text hit accuracy in Android Files and browser pages after OCR lands.
- The overlay fades in over 320 ms with a light dim, a 24 dp blue border glow along the display outline, and a soft blue glow along every screen edge with no visible edge, deepest along the short edges, with wide pools of brighter light drifting slowly through it for its first 24 s. The first touch anywhere fades the soft glow out for the rest of that overlay. The OCR traces and settled border share the display shape Android reports when it supplies a single non-rectangular outline matching the overlay. Otherwise each corner uses Android’s window geometry, falling back to the matching display corner in screen coordinates and then a square corner if neither applies. A back swipe that will close SnipSearch ducks the dim and both glows and thins the border glow. One that will only close the results sinks their sheet instead, and one that goes back in the results page changes nothing until it commits. Abandoning the swipe restores them. A round X in the top-left corner, 16 dp from the side, closes the overlay. While a finger is dragging out a selection or moving a handle, the X and Translate corner buttons fade to 20% opacity so text underneath can be read and selected, and return when the finger lifts.

---

### 4.3 Offline Text, QR & Entity Extraction

#### `AssistStructureParser` (OCR hints and fallback text)
- Traverses `AssistStructure.WindowNode` and `AssistStructure.ViewNode` trees captured in `onHandleAssist(state: AssistState)`.
- Computes absolute screen coordinates `(left, top, right, bottom)` for each `ViewNode` by accumulating parent offsets (`node.left + parentX - parentScrollX`).
- Include visible screen text from `node.text` and exclude password fields. Accessibility descriptions can label icons and whole rows and have no reliable on-screen text position.
- Use view bounds and available line metadata to estimate word positions without shifting text origins at viewport edges. The hierarchy can supply a correct string with an approximate or displaced position. Use those estimates as a fallback when OCR is unavailable and the bounds are usable. Phone testing reported large offsets in Android Files and browser text.
- **Do not expose `AssistStructure` text before OCR finishes:** surfacing view-hierarchy word selection while OCR is still running caused displaced highlights and a jarring layout swap on device and was intentionally reverted.
- **Future opportunities (non-layout metadata):** Because `AssistStructure` arrives alongside the screenshot without ML cost, its non-layout metadata can be leveraged later without relying on noisy word bounds—for example, using view bounds/widget structure to help filter non-text UI-icon false positives in OCR, or enriching user-triggered entity/action chips with metadata such as `ViewNode.webDomain` or non-truncated strings (strictly on explicit user action).

#### `EntityAndQrDetector` and `ScreenCodeScanner` (Offline QR and entities)
- **QR & Barcode Decoding:** After full-screen OCR completes, `ScreenCodeScanner` scans the whole screenshot once on `Dispatchers.Default`. On the main thread, `CodeLuminance` draws the pixels into an `ALPHA_8` luminance bitmap in one native pass. The worker copies that plane into RAM and scrubs the bitmap. `QRCodeMultiReader` finds every QR code, both dark-on-light and inverted. Then `MultiFormatReader` (`DATA_MATRIX`, `AZTEC`, `EAN_13`, `CODE_128`) finds the first other barcode. Results report as each pass finishes. Dark non-QR codes are found only by a selection scanned before the full scan finishes, a tradeoff that saves about a second per screen. `GenericMultipleBarcodeReader` was dropped because it took seconds on a Pixel. `ScreenCodeScans` keeps the decoded codes and their screen positions in RAM for the session. Selections reuse them, and the session zeroes the planes. Zero native C++ code.
- **Code chips:** Each decoded code fades in over its position using the same surface style as the selection bubble. Link chips are two-part actions: tapping the host/path side opens the browser directly via the shared Custom Tab launcher, holding it copies as a shortcut, and a dedicated Copy button after a vertical divider copies the original spelling without closing the overlay. Host takes space first (with start ellipsis if alone too wide), followed by a quieter path (never query or fragment) fading out when overflowing; HTTP links carry no badge or warning icon. Ordinary text in non-link codes is shown on one line with the same fade, and numeric barcodes show their digits. Wi-Fi passwords (showing only the network name), `otpauth` and other login or payment payloads, private keys, and long opaque tokens stay masked under plain descriptions ("Wi-Fi: Cafe", "Login code", "Payment code", "Private key", "Access code") and copy with `ClipDescription.EXTRA_IS_SENSITIVE`. Hit targets freeze during a press so late scan passes cannot retarget a tap. When nearby chips collide, SnipSearch drops paths first, then staggers colliding pairs inside their symbols while keeping 8 dp clearance; only codes that still crowd collapse into a count chip that opens a modal bottom sheet ordered by visual row and reading direction, with matching temporary markers over the symbols.
- **Selection actions:** Parse text inside SnipSearch. Android's [classifier service](https://source.android.com/docs/core/display/textclassifier) can vary by device. The tested GrapheneOS build uses ExtServices. Google documents [Android System Intelligence](https://support.google.com/pixelphone/answer/12112173) for smart selection on Pixel. SnipSearch cannot establish that every implementation keeps selected text local and unlogged, so it never passes selections to the service.
- Check app availability with synthetic intents. Offer **geo:** for numbered streets with common English suffixes, a dialer for phone numbers (ignoring digit runs right after `#`, identifier-labeled numbers, and 10+ bare digits without a nearby phone cue), an email composer and a calendar insert form for ISO dates, English month-first dates with a year or clock times. A time alone uses today in local time. Dates alone are all-day events. Nothing is saved automatically. Coupon and tracking actions copy just the code. A small list of common domain suffixes allows links without a scheme. These open over HTTPS. Explicit schemes are lowercased for launch only. No preview is fetched.

#### In-process OCR (Primary text selection using PP-OCRv6 Tiny)
- Once OCR is available, run it first for on-screen text selection, including when `AssistStructure` also returns text. Return recognized words and their bounds in screenshot coordinates. Use those bounds for highlights, hit tests, and selection handles.
- Use `AssistStructure` strings as local hints to correct likely OCR misreads when there is a unique, strong match in the same screen area. Keep the OCR bounds and preserve the visibly recognized span. Skip corrections for ambiguous matches, conflicting positions, or text extending past what is visible, such as a truncated filename. Avoid duplicate highlights.
- **Execution and ownership:** Run detector/recognizer inference on bounded background workers inside the main app process. A coordinator owns model sessions and initialization; the session runner owns scan generations and cancellation. Use ordinary Kotlin result types rather than AIDL parcelables. Keep existing model settings, confidence filtering, correction hints, and screenshot-coordinate bounds.
- **RAM-only input:** Convert the screenshot or crop to an explicitly owned pixel buffer before asynchronous work can outlive the source bitmap. Avoid redundant copies while preventing bitmap recycling races. Scrub pixel arrays and direct/tensor buffers on completion, cancellation, hide, and destroy as applicable. Retained model sessions must not retain prior screen pixels or text.
- **Model access:** Keep `.onnx` assets uncompressed (`noCompress += "onnx"`) and read them through local asset descriptors. Model assets may be read from the APK; screen content must never be written to disk. OCR runs in-process, without service binding, Binder/AIDL transport, or SharedMemory plumbing.
- **Trust boundary:** OCR shares the app's memory, UID and permissions. It must not make network requests or persist screen content, but no OS-enforced OCR network/storage sandbox or native-crash containment is promised. A native OCR failure may terminate the app; a native compromise may gain app privileges. Memory tagging, dependency verification, explicit user action before search, and all other privacy controls remain required.
- **Lifecycle and recovery:** Initialize outside the main thread, serialize model ownership against active recognition, bound concurrency, reject stale results, and close resources safely on idle eviction/destroy. Reuse only screen-independent model state. Handle recoverable initialization/inference errors with existing AssistStructure fallback; do not claim coroutine cancellation can interrupt an arbitrary stuck native call. The coordinator uses one dedicated serial worker for initialization/inference/close, retaining models for 60 seconds after hide; the detector runs with up to 2 intra-op threads, while a single shared CPU recognizer session serves a bounded 2–6 worker pool initialized asynchronously alongside dictionary parsing. `startScan` synchronously copies into one owned direct pixel buffer before scheduling inference, so no inference job retains the source bitmap. Cancellation rejects stale progress/results immediately; input buffers are scrubbed after native readers finish. Hide/destroy never wait for inference or model close. Copying is a bounded RAM transfer on the caller thread and may briefly delay that callback; cooperative cancellation cannot forcibly interrupt native inference or initialization.
- **Other scripts:** Tiny's dictionary covers Latin, Greek and Han. Japanese, Korean, Arabic, Hebrew, Devanagari and Thai come out as confident look-alikes ("刀又語等在表記寸" for "アイヌ語等を表記す"), so neither its text nor its confidence says which script a line is in. Its features do: `scripts/train-ocr-script-probe.py` fits one linear layer over them and four neighbouring steps on each side (35 KB, right on 90% of steps it was not trained on), and the bundled Tiny carries it as a third output with each step's likeliest script. Tiny's text output is bit for bit what it was. `LineScript` turns the steps into a script per line, and `PaddleOcrEngine` reads those lines again with the script's recognizer (`ScriptReader`), on the detector's boxes and the same workers and scratch buffers.
  - A recognizer opens the first time a screen has one line clearly in its script, or two short labels, because a single one could be an icon. It then also reads lines with weaker signs. It closes after the first scan that doesn't use it, because each open recognizer takes 75 MB or more. Its reading replaces Tiny's only when it contains letters of that script, so a wrong guess costs time but never text. On eleven real web pages in Latin, Greek and Cyrillic script none opened. On a screen with several kana lines, lines of Han alone go to the Japanese recognizer too, because Tiny lacks a quarter of the common kanji.
  - Script recognizers read a line cut to its ink. The detector's box grows with a superscript, and Arabic error rises from 1% to 20% once the padding reaches half the letters' height.
  - **Right to left:** the Arabic recognizer drops Latin words and digits inside Arabic, and the Hebrew one garbles them, while Tiny reads both well. A right-to-left line is therefore split where the probe and Tiny's characters agree on Latin or digits. Tiny reads those parts and the script's recognizer the rest. `RightToLeftLine` puts the words in reading order with ICU's inverse bidi algorithm, each keeping its box, so selection, highlights and Copy follow the text. The Hebrew recognizer was trained on flipped lines, so its input is flipped and its steps mapped back. On a screen that looks Persian or Urdu, Arabic yeh and kaf become the Persian characters.
  - The Arabic recognizer never reads a full stop, so `FullStops` finds them in the line's pixels and puts them back, which keeps sentences apart for translation. It also often misreads or drops native Arabic and Persian digits (about half of the numbers written with them); Western digits are read by Tiny.
  - **Models:** PP-OCRv6 Small for Japanese and PP-OCRv5 mobile for the others come from PaddleOCR, which has no Hebrew model. Hebrew uses a community fine-tune of PP-OCRv6 Small under the same license (see `NOTICE.txt`).
- **Cyrillic text:** Tiny has no Cyrillic keys and reads Cyrillic as Latin look-alikes mixed with digits and symbols ("HacTpoÑkn" for "Настройки"). `CyrillicReading` flags those lines from Tiny's text alone: a capital after a lowercase letter in the same part of a word (unless the word has a letter Tiny never uses for Cyrillic, such as d, f, g or S, which marks camel-case code and names), a digit standing in for a letter, or symbols such as ∏. Nothing is read again unless some line has at least two such words. Then, when at least 30% of a screen's lines with letters are flagged, every such line is read again; otherwise only the flagged ones. They go to the bundled PP-OCRv5 Cyrillic recognizer (33 Cyrillic-script languages plus English), re-recognizing Tiny's boxes with the detector's output, on the same workers and scratch buffers. It opens and closes like the recognizers above. Each word that mixes scripts takes one script, and the reading replaces Tiny's only when at least half its letters are Cyrillic, so English lines on a Russian page keep Tiny's reading. On rendered lines from 17 languages, no Latin line had two flagged words and none were replaced; Cyrillic character error fell from about 90% to under 1%. On the Pixel 7 Pro, re-reading the 11-line `cyrillic_article` fixture took 1.2–1.7 s in the standard text suite, plus about 0.2–0.3 s the first time the recognizer opens. None of the 13 Latin fixtures loaded it, and a paired comparison with the previous build showed no latency change on them.

---

### 4.4 Search-Engine Agnostic Provider Architecture

#### Declarative Provider Schema (`SearchProviderConfig.kt`)
Provider configurations perform no I/O. Their capabilities are derived from the fields and never stored. `CustomProviderSchema` encodes and decodes provider configurations as canonical JSON.
```kotlin
enum class ProviderCapability { TEXT, VISUAL }

sealed interface SearchProviderConfig {
    val id: String
    val displayName: String
    val capabilities: Set<ProviderCapability>

    // GET text search; exactly one {searchTerms} placeholder as a whole query-parameter value.
    data class TextOnlyProvider(
        override val id: String,
        override val displayName: String,
        val textSearchUrlTemplate: String,
    ) : SearchProviderConfig // capabilities = {TEXT}

    // Mode 1: embedded browser multipart <form> POST (WebViewFormUploadBridge).
    data class BrowserFormVisualProvider(
        override val id: String,
        override val displayName: String,
        val uploadEndpointUrl: String,
        val fileFormFieldName: String,
        val extraFormFields: Map<String, String> = emptyMap(),
        val textSearchUrlTemplate: String? = null,
    ) : SearchProviderConfig // capabilities = {VISUAL} plus TEXT when a template is set

    // Mode 2: scoped HTTPS REST/JSON vision API (RestVisionApiClient).
    data class RestVisionProvider(
        override val id: String,
        override val displayName: String,
        val endpointUrl: String,
        val requestFormat: VisionRequestFormat, // OPENAI_CHAT_COMPLETIONS or MULTIPART_REDIRECT_JSON
        val modelName: String? = null,
        val systemPrompt: String? = null,
        val jsonRedirectPath: String? = null,
        val fileFormFieldName: String? = null,
        val credential: CredentialBinding? = null, // opaque store reference, never secret material
    ) : SearchProviderConfig // capabilities = {VISUAL}
}
```

#### Built-In Out-of-the-Box Presets (`BuiltInProviders.kt`)
1. **Google Lens (Visual + Text):**
   - Upload Endpoint: `https://lens.google.com/v3/upload`
   - File Field: `encoded_image`
   - Pre-seeds stateless `SOCS=CAESHAgBEhJnd3NfMjAyMzA4MTAtMF9SQzIaAmVuIAEaBgiAo_CmBg` cookie on `.google.com` to bypass EU/VPN GDPR interstitials.
2. **Yandex Visual Search:**
   - The mobile image picker sends the PNG body to `https://yandex.com/images-apphost/image-download` and opens image results using the returned search ID and Yandex image URL.
3. **Bing Visual Search:**
   - The image picker submits `imageBin` as a base64 form field to `https://www.bing.com/images/kblob` and follows the same-origin redirect to visual results.
4. **Text Search Presets:**
   - **Google**, **DuckDuckGo**, **Brave Search**, **Startpage**.

#### Hybrid Upload Pipeline & Anti-CAPTCHA Execution (`WebViewFormUploadBridge.kt`)
To avoid `HttpsURLConnection` TLS fingerprint mismatches (JA3/JA4) that trigger Google/Yandex/Cloudflare CAPTCHAs on VPNs:
1. When executing a `BrowserFormVisualProvider` upload, `WebViewFormUploadBridge` registers a one-time in-memory token (`https://<provider-origin>/__snipsearch_internal_blob__/<random_uuid>.webp`) holding the cropped `ByteArray`.
2. It calls `webView.loadDataWithBaseURL(providerOrigin, bootstrapHtml, "text/html", "UTF-8", null)`.
3. Inside `bootstrapHtml`, a minimal script fetches `/__snipsearch_internal_blob__/<uuid>.webp` (intercepted strictly in RAM by `shouldInterceptRequest`, which immediately deletes the one-time token upon read), populates a `DataTransfer` file input on `<form method="POST" enctype="multipart/form-data">`, and calls `form.submit()`.
4. Chromium executes a real top-level navigation with authentic Vanadium BoringSSL TLS & HTTP/2/3 framing. If a CAPTCHA is presented on a shared VPN IP, the user solves it directly inside the bottom sheet and the clearance cookie is preserved according to the **Smart Cookie Retention** policy.

---

### 4.5 Hardware-Backed Secret Storage (`KeystoreSecretCipher.kt`)

`KeystoreSecretCipher` encrypts provider secrets such as API keys and custom headers:
1. Generate a 256-bit AES-GCM master key in `"AndroidKeyStore"` under alias `"snipsearch_provider_secrets_v1"`:
   ```kotlin
   val specBuilder = KeyGenParameterSpec.Builder(
       KEY_ALIAS,
       KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
   )
       .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
       .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
       .setKeySize(256)
       .setUnlockedDeviceRequired(true)

   if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)) {
       specBuilder.setIsStrongBoxBacked(true)
   }
   ```
2. Include a safe fallback catch for `StrongBoxUnavailableException` to regenerate in standard hardware TEE on non-Pixel devices.
3. Encrypt each secret with a fresh 12-byte IV (`Cipher.getInstance("AES/GCM/NoPadding")`, 128-bit auth tag) and return a `base64(version + iv + ciphertext)` envelope. The cipher does not persist envelopes.

---

## 5. Supply Chain, Reproducible Builds & GitHub CI/CD Architecture

### 5.1 Gradle Reproducibility & ABI Split Configuration (`app/build.gradle.kts`)
```kotlin
android {
    namespace = "com.snipsearch"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.snipsearch"
        minSdk = 36
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0-rc.1"
    }

    // Keep ONNX models uncompressed for direct local asset-descriptor access
    androidResources {
        noCompress += listOf("onnx", "txt")
    }

    // Disable Google Play encrypted dependency block for F-Droid / Obtainium / apksigcopier reproducibility
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // Multi-ABI Splits + Universal APK (~18 MB smaller arm64-v8a APK for Pixel/GrapheneOS)
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    packaging {
        jniLibs {
            // Enforce 16KB ELF page alignment & uncompressed page-aligned .so packaging
            useLegacyPackaging = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Keep the APK independent of the checkout type (clone, worktree, source archive)
            vcsInfo.include = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        error += setOf(
            "ExportedService",
            "UnsafeImplicitIntentLaunch",
            "TrustAllX509TrustManager",
            "BadHostnameVerifier",
            "SetJavaScriptEnabled",
            "HardcodedDebugMode"
        )
    }
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
```

### 5.2 GitHub Actions Workflows (`.github/workflows/`)

All GitHub Actions MUST be pinned to full 40-character commit SHAs with top-level `permissions: contents: read`.

1. **`ci.yml` (Every Push & Pull Request):**
   - Runs its Gradle work as parallel matrix jobs. Each has its own dependency cache, which only pushes to `main` write; build outputs are never cached.
     - **Verify dependencies:** checks Gradle dependency checksums and signatures (`./gradlew --refresh-dependencies --dependency-verification strict help`).
     - **Android Lint:** runs the lint security gate (`./gradlew lintRelease`).
     - **Android Lint (release blockers):** runs `lintVitalRelease`, which **Release APKs** leaves out because it slows R8 down.
     - **Unit tests:** runs JUnit / Robolectric unit & security regression tests (`./gradlew testDebugUnitTest`).
     - **Release APKs** and **Debug APKs:** build the unsigned release APKs, and the debug and instrumentation APKs.
   - The final job, `Verify, lint, test, assemble`, is the check that the `main` ruleset requires. It always runs and fails unless every Gradle job succeeded, because GitHub counts a skipped required check as passed. It then takes the APKs built in the same run and:
     - Verifies 16KB ELF alignment on all packaged `.so` files with `scripts/check-elf-alignment.sh` (`readelf -lW`, every `LOAD` segment aligned to a multiple of 16384).
     - Checks that the release and debug APKs contain no text-suite code with `scripts/check-release-isolation.sh`.
     - Checks the APKs against exact lists of permissions, exported components and native libraries, and for forbidden libraries, with `scripts/check-apk-policy.py`. It reads the merged manifest, so it also covers what dependencies add.
     - Runs the Python host tests.
   - Lints the workflows and shell scripts with actionlint, ShellCheck and zizmor.
   - Runs `actions/dependency-review-action` on PRs.
2. **`codeql.yml` (Push to `main`, PRs, Weekly Schedule):**
   - Runs GitHub CodeQL (`java-kotlin` security-extended suite), except the WebView content-access rule, which flags reads of WebViews that are already locked down. `CapturePrivacyRegressionTest` covers it instead. The build stops after compiling and merging manifests and resources, because CodeQL does not read the APK.
   - Runs the same suite on the workflows (`actions`) and the scripts (`python`).
3. **`release.yml` (Tag Push `v*` — Protected `release` Environment):** Only `sign` sees the release key. The checks in `scripts/release-check.py` are covered by `scripts/test_release_check.py`; the maintainer's runbook is [`docs/releasing.md`](releasing.md).
   - **Job 1 (`build-unsigned`):** Runs in a clean runner with zero secrets and read-only permissions. Before building, fails unless the tag is `v` plus a SemVer version on `main`, `CHANGELOG.md` has a non-empty section for that version, and `SECURITY.md` pins a real signing certificate fingerprint. Builds deterministic unsigned release APKs (`arm64-v8a`, `x86_64`, `universal`), fails unless `aapt2 dump badging` shows the tag's `versionName` in each, and uploads them with their SHA-256 hashes (`SHA256SUMS`, APKs only). The release notes and R8 `mapping.txt` go in a separate artifact.
   - **Reproducibility gate (`reproducibility`):** Calls `reproducible-build.yml` with zero secrets after Job 1. It builds the tag in two clean clones at different paths, on a separate runner, and fails unless every unsigned APK hash matches across both clean builds and Job 1's `unsigned-apks` artifact. The same workflow also runs after each merge to `main` and weekly.
   - **Job 2 (`sign`):** Runs inside the protected GitHub Environment `release` (restricted to `refs/tags/v*` tags) after both jobs above pass, with no token permissions, no checkout and nothing installed.
     - Checks the unsigned APKs against `SHA256SUMS`, decodes the release keystore from environment secrets into `/dev/shm` (`tmpfs`), signs APKs with the SDK's `apksigner sign --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false --alignment-preserved true`, shreds the keystore file and uploads the signed APKs. `--alignment-preserved true` is required: without it `apksigner` re-aligns zip entries and the `apksigcopier compare` step below fails.
   - **Job 3 (`verify`):** No environment, no secrets, read-only. Verifies each signed APK with `apksigner verify`, `zipalign -c -P 16 4`, and `apksigcopier compare` against the unsigned APK from Job 1, and fails unless every certificate `apksigner verify --print-certs` reports for it matches the fingerprint pinned in `SECURITY.md`. Writes the `.sha256` checksums and the certificate fingerprint file.
   - **Job 4 (`publish`):** No environment or secrets. The only job that can write releases and mint attestations, so it runs no repository code. Generates SLSA v1.0 build provenance attestations via `actions/attest-build-provenance` and publishes signed APKs, `.sha256` checksums, the public signing certificate fingerprint (`SHA-256`) and `snipsearch-<version>-mapping.txt` to GitHub Releases for **Obtainium** and **AppVerifier**, with the tag's `CHANGELOG.md` section as release notes. Tags with a hyphen (`v1.0.0-rc.1`) become prereleases; other tags are marked Latest.
4. **`dependency-report.yml` (Weekly Schedule, Manual):**
   - Lists the pinned Gradle dependencies that have a newer stable release (`scripts/report-outdated-dependencies.py`) and keeps one GitHub issue up to date with the list. Dependabot covers only GitHub Actions, because it cannot update `gradle/verification-metadata.xml`. The workflow can write issues but not code.

---

## 6. Phased Implementation Roadmap (For Agent Execution)

### Milestone 1: Project Scaffold, Reproducible Gradle & CI Guardrails
- Initialize Gradle Kotlin DSL project (`app/build.gradle.kts`, `settings.gradle.kts`, `gradle/libs.versions.toml`).
- Generate `gradle/verification-metadata.xml` (`pgp,sha256`).
- Configure `AndroidManifest.xml`, `network_security_config.xml`, `data_extraction_rules.xml`, and SHA-pinned GitHub Actions (`ci.yml`, `codeql.yml`, `release.yml`).
- **Verification:** `./gradlew assembleRelease lintRelease` succeeds and outputs 16KB-aligned `arm64-v8a`, `x86_64`, and `universal` APKs.

### Milestone 2: Assistant Role, AOSP Trigger Routing & Memory Scrubber
- Implement `SnipVoiceInteractionService`, `SnipVoiceInteractionSessionService`, `SnipVoiceInteractionSession`, `SnipRecognitionServiceStub`, and `SnipQuickSettingsTileService`.
- Implement `InvocationRouter` for AOSP `invocation_type` (`1` Gesture, `5` Home Long-Press, `6` Power Button with delegation to Gemini/external voice assistant or ignore).
- Implement `MemoryScrubber` and `FLAG_SECURE` null-screenshot handling.
- **Verification:** Unit tests for `InvocationRouter` and memory scrubbing lifecycle (`onHide()` zeroes byte arrays and recycles bitmaps).

### Milestone 3: Compose Overlay, Lasso Gesture & Offline Extraction Before OCR
- Build `OverlayScreen`, `GestureLassoCanvas`, and `AdjustableCropBox` with corner resize handles.
- Implement `AssistStructureParser` (ViewNode spatial intersection) and `EntityAndQrDetector` (ZXing QR/barcode + URL/email/phone regex).
- Render `SelectableTextLayer` on the frozen screen and float `EntityActionChipsRow` above it. Keep lasso and crop handles in image selection.
- Draw a glowing finger trail during text drags and image lassos. Give the adjustable crop a thick white border and larger corner touch targets.
- **Next overlay goal:** Prototype text versus image gesture detection in §4.2. Verify geometry-dependent behavior with milestone 4.
- **Verification:** Unit tests for `AssistStructureParser` coordinate math and `EntityAndQrDetector` QR/URL extraction.

### Milestone 4: In-Process PP-OCRv6 Tiny
- Run OCR through a background in-process coordinator and ordinary Kotlin result types under `extraction.ocr`. The OCR service declaration and OCR-only AIDL/IPC plumbing have been removed.
- Bundle quantized PP-OCRv6 Tiny `.onnx` models in `src/main/assets/ocr/`. The recognizer exports only `[1,T]` ArgMax IDs and maximum probabilities; keep Softmax internal and reject uncertain words/glyphs before publishing the complete OCR result. See the pinned upstream hashes and regeneration commands in `assets/ocr/NOTICE.txt`.
- Keep `PaddleOcrEngine` (Kotlin pixel preprocessing + `OrtSession` inference + `CtcBeamDecoder`) and move model/session ownership into `OcrCoordinator`. Preserve existing inference settings and cancellation/generation behavior in `SessionOcrRunner`; use locally owned RAM buffers.
- Use screenshot-coordinate OCR word bounds for text selection and test hierarchy-assisted corrections against displaced bounds, repeated labels, and truncated filenames. Retest highlight alignment and text drags on a real phone in Android Files and a browser, including after scrolling.
- **Verification:** Deterministic tests for no screen-content disk writes, pixel/tensor scrubbing, cancellation/hide/destroy races, stale-result rejection, idle model reuse/eviction, initialization/inference failure fallback, and output/word-bound equivalence. Exercise the real inference path on an emulator; do not assert OCR isolation or process-crash containment.

### Milestone 5: Search UI & WebView (incremental)
- Search interaction contract: Search and Copy act on the selected text. Search snapshots the query; later selections do not change it. Embedded results preserve their page across pane-height changes. Session teardown destroys and clears owned WebViews. Pixel uploads require the explicit crop **Search** action. Feature availability is reported by the owning Settings and search controls.
- Selection actions anchor beside the last-touched selection handle using the same RTL-aware geometry as the drawn handle (tracking the moving endpoint when handles cross), with safe viewport clamping and fallback placement. Holding an entity icon shows its description (including the full URL for a single link) without invoking the action; tapping a single link opens it directly in the browser, and holding Search or Copy offers its choices (§4.2 item 5). Search and Copy keep fixed slots separated by a divider; one more button follows Copy or wraps below, opening a modal bottom sheet when several actions match.
- The overlay has no text/image instruction panel. OCR progress uses the border glow; text selection and image gestures work directly on the frozen screen.
- Google, DuckDuckGo, Brave, and Startpage text results expose Clear Session in the embedded header. Each provider uses its own HTTPS navigation scope. Tapped result links that leave that scope open in the external browser. At full height WebView gestures work normally; downward drag at the top returns to peek, while scrolled content continues to scroll. At peek height vertical gestures move the sheet, sideways gestures belong to the page, and page taps expand it. Both headers carry a back arrow, a browser button and Clear Session. Image results use the same sheet, open fully expanded, and have no prompt bar.
- Back goes one level at a time, at either height: the results page's own history, then the results (back to the selection or crop), then SnipSearch. A downward peek drag, the back arrow and the header's screen reader dismiss action take the middle step for text and images alike, and all are named **Back to selection** or **Back to crop**. The X on the selection screen closes everything. A second Back while the sheet slides away closes SnipSearch.
- The browser button says what it does: **Open in browser** for text results (opening the current safe `http`/`https` page URL without credentials, falling back to the original search when none is loaded) and for loaded Yandex or Bing pages, and **Search again in browser**, with a magnifier instead of the arrow, for Google Lens, where the browser uploads the crop again.
- Both kinds of results show a thin progress line until the page is ready. Header controls use borderless icon buttons. A failure shows a title, a short hint when helpful, and a filled **Try again** alone in the body (Back and browser stay in the header). **Try again** repeats the same search only when tapped; offline, **Try again** says so again rather than opening the browser. After an image session's cookies fail to clear, a filled **Clear again** and a text **Search again** are separate; clearing never uploads the crop. In a reduced sheet, a failure pane taller than the visible part scrolls until its last button shows.
- A reduced sheet that would show less than 240 dp of the page (more at larger text sizes), as in landscape on a phone or on a folded screen, opens expanded. So does an open one when its window becomes that short. The user can still reduce it. The page is never reloaded.
- The screenshot-level Close control is hidden while a results pane is open. The sheet slides up from the bottom over 200 ms on first display, respecting the system animation scale. The page runs behind the transparent gesture handle. A swipe that starts on the handle belongs to the system: it moves neither the sheet nor the page. Navigation buttons and display cutouts get a matching sheet surface beneath them, and the page stays above the keyboard.
- JavaScript is enabled for rendered provider results and CAPTCHA. Each provider grants main-frame navigation only to its own approved HTTPS origins, without userinfo or nonstandard ports. User-tapped external result links use Custom Tabs. JavaScript remains enabled for these pages, with the origin and privilege boundary covered by regression tests; content access is disabled explicitly at construction, and the session encapsulates WebView ownership.
- The embedded WebView is hardened, has no file/content access, blocks remote requests before explicit submission, can warm locally after OCR completes without loading a page, and is destroyed on pane close or session hide/destroy. When SnipSearch lacks Network access, the explicit text Search action opens the selected provider directly in the external browser. If an embedded load fails while SnipSearch still has Network, the pane offers explicit retry and browser actions.
- Successful external activity launches dismiss the assistant after launch, including Custom Tabs and URL/email/phone actions. Another activity taking over from the overlay activity (such as the system clipboard editor) dismisses and scrubs the overlay. Copy alone leaves selection available.
- User-tapped main-frame non-search-engine links (including Google outbound redirect links such as `/url`, `/aclk`, `/amp/`, and `/maps/`) open a Custom Tab in the default browser, with a regular browser-tab fallback. Search-engine navigation such as modified queries, pagination, consent, and CAPTCHA stays embedded within its approved provider origins. Warm-up does not prefetch or bind the browser.
- Cookie retention is implemented: Smart Retention uses a validated idle TTL renewed by explicit interaction, Strict Ephemeral clears on hide, and Clear Session reports asynchronous completion/failure. Privacy controls are reached from the main Settings screen.
- Implementation boundaries: provider preferences and text routing, browser-form visual sessions, and the REST vision transport are separate integrations, each with its own verification.
- Implement `SearchProviderConfig` schema, `BuiltInProviders` (Google Lens, Yandex, Bing, Google, DuckDuckGo, Brave, Startpage), and `KeystoreSecretCipher` (`AndroidKeyStore` AES-256-GCM).
- Implement `WebViewFormUploadBridge` (`shouldInterceptRequest` in-memory multipart `<form>` submission), `RestVisionApiClient` (`HttpsURLConnection`), and `CookieSessionManager` (pre-seeded `SOCS` cookie + Smart Retention + 1-tap Clear Session).
- REST vision transport: see [REST vision verification](rest-vision-verification.md) for deadlines, platform DNS limits and host/device evidence.
- **Verification:** Unit tests for `KeystoreSecretCipher`, provider config serialization, one-time RAM blob interception, and offline degradation.

### Milestone 6: Settings UI, Onboarding & Release Hardening
- The main Settings screen has five sections: Assistant, Search, Translation, Privacy and Help. Each row shows its current value, read again on resume and focus. The search engine rows open in place, so changing an engine takes two taps. Subpages have a title bar with Back, and pages keep to a 640 dp column in landscape and on tablets.
- Pages explain themselves with `SettingsExplanation`: one sentence on what the page is for, a privacy note with an info icon, and background behind **Learn more**. What a person needs before acting stays visible, as a `WarningNote` right before the control when it is a side effect. Confirmations use `ConfirmDialog`: a question as the title, the consequence under it, a filled button for the action (in the error color when it deletes) and Cancel as text.
- Setup opens by itself only on the first launch. After a skip, a card in Settings offers it while SnipSearch is not the assistant. The last step offers a practice page of made-up text, a picture and a QR code to open SnipSearch over. **How to use SnipSearch** covers the gestures and what is sent, offline.
- The Strict switch saves and applies immediately, and the Smart idle TTL applies from a checkmark beside its field. Agreement to send screen text to Google Translate can be withdrawn in Settings but only given in the overlay, beside the explanation.
- Settings integration contracts:
  1. Digital Assistant role status and a guarded system-settings shortcut.
  2. Validated built-in default providers, exposing choices only for installed capabilities.
  3. Strict cookie mode and idle TTL, delivered by the privacy integration.
- Configure R8 `proguard-rules.pro` and verify full release build shrinking and reproducibility.

Delivered provider-settings behavior and query limits are recorded in [Provider settings](provider-settings.md).
