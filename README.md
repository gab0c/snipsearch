<h1 align="center">SnipSearch</h1>

<p align="center">
  <strong>Select anything on your Android screen and search it.</strong><br>
  A privacy-first take on Circle to Search for GrapheneOS and Android 16–17.<br>
  Text and QR codes are read on the phone, and nothing leaves it until you tap Search.
</p>

<p align="center">
  <a href="https://github.com/gab0c/snipsearch/actions/workflows/ci.yml"><img src="https://github.com/gab0c/snipsearch/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="https://github.com/gab0c/snipsearch/actions/workflows/reproducible-build.yml"><img src="https://github.com/gab0c/snipsearch/actions/workflows/reproducible-build.yml/badge.svg" alt="Reproducible build"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache%202.0-blue" alt="License: Apache 2.0"></a>
</p>

<p align="center">
  <img src="docs/media/demo.gif" width="280" alt="Demo: selecting a phrase in a MoMA article and searching it, circling the artwork to copy it and identify it with Google Lens, then opening a QR code on Wikipedia from its link chip">
</p>

## What it does

- **Search any text on screen.** Drag across words, even in images or apps that don't let you select text, then search or copy them. Links, email addresses and phone numbers in the selection get their own buttons.
- **Translate in place.** Tap the translation provider on the frozen screen to read text where it appeared. Choose Google Translate or your own LibreTranslate server.
- **Search or copy part of an image.** Circle something to crop it, adjust the box, then search it with Google Lens, Bing Visual Search or Yandex, or copy it to paste somewhere else.
- **Open QR codes and barcodes.** Codes on screen are decoded on the phone and labeled with a chip. Tap it to open the link or copy the contents.
- **See results without leaving the screen.** Results from Google, DuckDuckGo, Brave Search or Startpage open in a sheet over the frozen screen. Results you tap open in your browser.
- **Open it your way.** Swipe up from a bottom corner in gesture navigation, touch and hold Home in 3-button navigation, or tap the Quick Settings tile.

## How it works

```mermaid
flowchart LR
    subgraph phone ["On the phone, in memory only"]
        capture["You open it:<br>screenshot and<br>view hierarchy"] --> ocr["OCR<br>PP-OCRv6 Tiny<br>on ONNX Runtime"]
        capture --> codes["QR and barcodes<br>ZXing"]
        ocr --> overlay["Overlay<br>select text or<br>circle an image"]
        codes --> overlay
    end
    subgraph web ["Only after you tap Search or Translate"]
        text["Text search<br>Google, DuckDuckGo,<br>Brave, Startpage"]
        translate["Screen text<br>Google Translate or LibreTranslate"]
        image["Image search<br>Google Lens,<br>Bing, Yandex"]
    end
    overlay --> text
    overlay --> translate
    overlay --> image
```

**No accessibility service, no screen recording.** SnipSearch is a digital assistant app built on Android's `VoiceInteractionService`. When you open it, Android hands it one screenshot and the view hierarchy of the current screen. Between uses it sees nothing and runs nothing in the background. Screens that apps mark as secure with `FLAG_SECURE`, such as banking apps, stay protected: Android sends no screenshot, and SnipSearch says so and closes.

**On-device OCR.** Text and the position of every word come from PaddleOCR's PP-OCRv6 Tiny models, running through ONNX Runtime on background threads. SnipSearch ships its own graph-optimized build of the models with INT8 weights, 1.7 MB for both. When the app on screen exposes its text in the view hierarchy, SnipSearch uses it to correct OCR misreads, and falls back to it if OCR finds nothing. ZXing decodes QR codes and barcodes in plain Kotlin/JVM code, without Google Play services or ML Kit.

**Explicit search.** A text search loads the search engine's results page in a locked-down WebView inside the sheet. An image search re-encodes the crop as a fresh PNG in memory, which drops any metadata, and uploads it from inside the WebView. To the search engine it looks like an ordinary browser upload, and CAPTCHAs can be solved right in the sheet.

## Translate a screen

Open SnipSearch over the screen you want to read. When recognition finishes, tap **Google Translate** or **LibreTranslate**. On first use, check the destination and choose **Translate**. Later taps on that provider send the visible recognized text immediately. The screenshot stays on your phone. Use the language buttons to change the source or target, then tap **Translate** again. Tap the translated page to move the language bar out of the way. Tap the translation icon to return to the original and select text or images.

Under **Screen translation** in SnipSearch settings, you can switch providers. For LibreTranslate, enter a trusted HTTPS URL ending in `/translate` and save. The server must accept batches of text without an API key. Leave the optional proxy port blank unless you forward an HTTP CONNECT proxy over USB. The server needs a certificate trusted by Android. Use a source and target supported by your server. If automatic detection gets short labels wrong, pick the source language yourself.

Google Translate uses Google's web service, which can change or rate-limit requests. If Google asks for verification, complete it in the embedded browser and tap **Retry**. Neither provider falls back to the other. Translation needs network access.

## Privacy and security

- **Screen content never touches storage.** Screenshots, crops and recognized text stay in RAM and are zeroed when the overlay closes. A copied image stays in memory for the clipboard and expires after an hour.
- **Nothing is sent automatically.** Recognized text, QR contents and pixels go nowhere until you tap Search, Translate or an action chip.
- **Works without network access.** With GrapheneOS's Network permission turned off, text selection, Copy and QR codes keep working, and Search hands off to your browser.
- **No Google or tracking SDKs.** No Google Play services, Firebase, ML Kit, analytics or crash reporting.
- **Hardened for GrapheneOS.** The app opts into synchronous hardware memory tagging (MTE) on phones that support it and ships 16 KB page-aligned native code. The WebView has no file or content access and keeps each search engine to its own HTTPS origins. Cookies can be cleared with one tap, or on every close.

See the [security model](SECURITY.md) for details and how to report a vulnerability.

## Engineering

- **Kotlin and Jetpack Compose**, targeting Android 17 (API 37) with Android 16 as the minimum.
- **More than 600 unit tests** (JUnit and Robolectric) guard the privacy rules: buffers are scrubbed when the overlay closes, app code has no file-writing APIs, the WebView stays locked down, the manifest requests no accessibility, overlay or screen-recording permissions, and the app degrades cleanly offline.
- **On-device OCR regression suite.** 13 reference screens run on a Pixel 7 Pro and are scored for accuracy, word positions, reading order and speed against a committed baseline (98% character accuracy today). Every OCR or overlay change has to pass it.
- **Supply-chain controls.** Gradle checks every dependency's SHA-256 checksum and PGP signature, versions are pinned exactly, and GitHub Actions are pinned to commit SHAs.
- **Reproducible, isolated releases.** CI builds each release twice from separate clean clones and checks that the APKs match byte for byte. Gradle can only produce unsigned release APKs. Signing and build-provenance attestation happen in a protected GitHub environment, so the release key never reaches the build.

## Status

SnipSearch is in active development and hasn't had a release yet. Text, image and QR search work today on a Pixel 7 Pro running GrapheneOS on Android 17. Next up: SearXNG and custom search engines ([#48](https://github.com/gab0c/snipsearch/issues/48), [#53](https://github.com/gab0c/snipsearch/issues/53)), answers from vision models ([#49](https://github.com/gab0c/snipsearch/issues/49), [#50](https://github.com/gab0c/snipsearch/issues/50)), and TalkBack support for text selection ([#64](https://github.com/gab0c/snipsearch/issues/64)).

## Build and install

You need JDK 21 and the Android SDK with API 37.

```bash
git clone https://github.com/gab0c/snipsearch.git
cd snipsearch
./gradlew assembleDogfood
adb install app/build/outputs/apk/dogfood/app-arm64-v8a-dogfood.apk
```

The `dogfood` build is the optimized release code signed with your local debug key, so it installs without a release key. Open SnipSearch and follow the setup: choose it as your digital assistant and turn on **Use screen and app data**.

The [development guide](docs/development.md) covers the full local check (`./scripts/verify-local.sh`), phone setup and the OCR test suite.

## Documentation

- [Architecture and roadmap](docs/plan.md)
- [Security model](SECURITY.md)
- [Development guide](docs/development.md)
- [OCR test suite](docs/text-test-suite.md)
- [Search engine settings](docs/provider-settings.md)

## License

[Apache License 2.0](LICENSE). The bundled OCR models come from PaddleOCR (Apache 2.0) and run on ONNX Runtime (MIT); see the [model notice](app/src/main/assets/ocr/NOTICE.txt).
