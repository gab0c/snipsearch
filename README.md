<h1 align="center">SnipSearch</h1>

<p align="center">
  <strong>Select anything on your Android screen and search it.</strong><br>
  A privacy-first take on Circle to Search for GrapheneOS and Android 16–17.<br>
  Text and QR codes are read on the phone. Nothing is sent until you choose an action.
</p>

<p align="center">
  <a href="https://github.com/gab0c/snipsearch/actions/workflows/ci.yml"><img src="https://github.com/gab0c/snipsearch/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="https://github.com/gab0c/snipsearch/actions/workflows/reproducible-build.yml"><img src="https://github.com/gab0c/snipsearch/actions/workflows/reproducible-build.yml/badge.svg" alt="Reproducible build"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache%202.0-blue" alt="License: Apache 2.0"></a>
</p>

<p align="center">
  <img src="docs/media/demo.gif" width="280" alt="SnipSearch searches selected text, copies and identifies artwork with Google Lens, opens a QR link, and translates the Japanese Wikipedia article on Mount Fuji into English on the phone.">
</p>

## What it does

- **Search any text on screen.** Drag across words, even in images or apps that don't let you select text, then search or copy them. Select a street address to open a map or a date or time to draft a calendar event. You can also dial a phone number, compose an email or copy a coupon or tracking code. When several actions match, tap **…** to choose one.
- **Hold a button for more.** Hold **Search** and slide to another search engine to use it once, **Copy** to copy wrapped lines as one paragraph, the translate button to pick the service, or a language to switch to a likely one.
- **[Translate in place](#translate-a-screen).** Read translated text right where it appeared on the screen. Translate on the phone with Mozilla's Firefox Translations models once you download a language, or with Google Translate or DeepL.
- **Search or copy part of an image.** Circle something to crop it, adjust the box, then search it with Google Lens, Bing Visual Search or Yandex, or copy it to paste somewhere else.
- **Open QR codes and barcodes.** Codes on screen are decoded on the phone and labeled with a chip. Tap a link to open it, or use the copy icon or a long press to copy it. Tap other codes to copy their contents. Wi-Fi chips show only the network name. Crowded codes share a numbered list.
- **See results without leaving the screen.** Results from Google, DuckDuckGo, Brave Search or Startpage open in a sheet over the frozen screen. Results you tap open in your browser, and the browser button opens the page you are on. Back returns to your selection.
- **Open it your way.** Swipe up from a bottom corner in gesture navigation, touch and hold Home in 3-button navigation, or tap the Quick Settings tile. Setup ends with an optional practice page, and Settings has an offline **How to use SnipSearch** page.

## How it works

```mermaid
flowchart LR
    subgraph phone ["On the phone, in memory only"]
        capture["You open it:<br>screenshot and<br>view hierarchy"] --> ocr["OCR<br>PP-OCRv6 Tiny<br>on ONNX Runtime"]
        capture --> codes["QR and barcodes<br>ZXing"]
        ocr --> overlay["Overlay<br>select text or<br>circle an image"]
        codes --> overlay
        overlay --> local["Translation<br>Firefox Translations<br>on ONNX Runtime"]
    end
    subgraph web ["Only after you tap Search or Translate"]
        text["Text search<br>Google, DuckDuckGo,<br>Brave, Startpage"]
        translate["Screen text<br>Google Translate or DeepL"]
        image["Image search<br>Google Lens,<br>Bing, Yandex"]
    end
    subgraph downloads ["Only when you tap Download in Settings"]
        packs["Language files<br>Mozilla's CDN or<br>GitHub mirror"]
    end
    %% The longer links keep the network group to the right of on-device translation.
    overlay ---> text
    overlay ---> translate
    overlay ---> image
    packs -.-> local
```

**No accessibility service, no screen recording.** SnipSearch is a digital assistant app built on Android's `VoiceInteractionService`. When you open it, Android hands it one screenshot and the view hierarchy of the current screen. Between uses it never sees the screen. A few things can outlive the overlay, each because of something you did: a language download, an image you copied (kept in memory for the clipboard for up to an hour), a Google Lens image you opened in your browser (ten seconds), and on-device translation models (unloaded after two idle minutes). Screens that apps mark as secure with `FLAG_SECURE`, such as banking apps, stay protected: Android blacks them out or sends no screenshot, and SnipSearch says the screen is protected and closes.

**On-device OCR.** Text and the position of every word come from PaddleOCR's PP-OCRv6 Tiny models, running through ONNX Runtime on background threads. SnipSearch ships its own graph-optimized build of the models with INT8 weights, 1.8 MB for both. They read Latin, Greek and Chinese text. While reading a line, SnipSearch also checks which script it is in, and reads it again with a recognizer for that script if needed: Cyrillic, Japanese, Korean, Arabic (including Persian and Urdu), Hebrew, Devanagari (Hindi, Marathi, Nepali) or Thai. Those seven are bundled too, 21 MB together, and open only when a screen needs them. All come from PaddleOCR except Hebrew, a community fine-tune of its PP-OCRv6 Small. When the app on screen exposes its text in the view hierarchy, SnipSearch uses it to correct OCR misreads, and falls back to it if OCR finds nothing. ZXing decodes QR codes and barcodes in plain Kotlin/JVM code, without Google Play services or ML Kit.

**Explicit search.** A text search loads the search engine's results page in a locked-down WebView inside the sheet. An image search re-encodes the crop in memory, as WebP for Google Lens and PNG for Bing and Yandex. That drops any metadata. SnipSearch then uploads it from inside the WebView. To the search engine it looks like an ordinary browser upload, and CAPTCHAs can be solved right in the sheet.

## Translate a screen

Open SnipSearch over the screen you want to read. When recognition finishes, tap the translate button. It names the service it uses, such as **On device** or **Google Translate**. Hold it and slide to another service to switch. The target defaults to your phone's language. The source starts as **Detect**, and the language bar highlights languages other than your target. For example, **French +1** means it found French and one other language. A stray word, a name or an icon doesn't count. Tap a language to search the full list, which starts with the languages on the screen. Hold it and slide to one of up to three likely languages, such as those you picked before. If a language isn't downloaded yet and there's at least a sentence of it, SnipSearch shows a **Download** button. For less, pick the source language yourself. The screen translates by itself when the download finishes. You can change either language even while a translation is loading, and the screen translates again. Tap the service name above the language buttons to switch services. SnipSearch starts with the one you used last. Select translated words to search or copy them. Drag the language bar up or down if it covers something, or tap away from the text to send it to the other end of the screen. Tap the back arrow in the language bar to show the original and select images.

**On device.** The first time you translate a language, tap **Download** in the language bar. To download languages ahead of time or delete them, open the SnipSearch app and tap **On-device translation**. There are 36 languages, SnipSearch can read the script of each on screen, and each one translates to and from English with Mozilla's Firefox Translations models. A language is a 43–106 MB download. After that, translation works without network access and the text never leaves your phone. **Detect** guesses the language of each block of text on its own. Blocks already in the target language, or in a language you haven't downloaded, stay as they are. Translating between two languages other than English, such as Spanish to German, goes through English, so download both.

To try the demo, open SnipSearch over [Japanese Wikipedia's Mount Fuji article](https://ja.wikipedia.org/wiki/富士山) and translate it with **On device**. **Detect** finds the Japanese by itself and offers its download.

**Google Translate.** You don't need to download a language, but it needs network access. The first time, confirm that you want to send the visible text to Google by tapping **Translate**. After that, translating or changing a language sends the text immediately. To be asked again, open SnipSearch and tap **Ask again** beside Google Translate. The screenshot stays on your phone. Google Translate uses Google's web service, which can change or rate-limit requests. If Google asks for verification, complete it in the embedded browser and tap **Retry**.

**DeepL.** To use DeepL's official API with your own key, open SnipSearch and tap **DeepL API key**. The key is stored encrypted, and DeepL then appears beside the other services. It asks before the first time it sends screen text, like Google Translate. With a free key, DeepL may use the text to train its models.

## Privacy and security

- **Screen content never touches storage.** Screenshots, crops and recognized text stay in RAM and are zeroed when the overlay closes. A copied image stays in memory for the clipboard and expires after an hour.
- **Nothing is sent automatically.** Recognized text, QR contents and pixels go nowhere until you tap Search, Translate or an action chip.
- **Works without network access.** With GrapheneOS's Network permission turned off, text selection, Copy, QR codes and on-device translation keep working, and Search hands off to your browser.
- **On-device translation sends nothing.** Languages download only when you tap **Download**, in Settings or in the language bar. Each file comes from Mozilla's CDN or, if that fails, from this repository's [`translation-models-1`](https://github.com/gab0c/snipsearch/releases/tag/translation-models-1) release. That server sees your phone's IP address and which language you downloaded. SnipSearch keeps a file only if it matches a SHA-256 hash built into the app.
- **No Google or tracking SDKs.** No Google Play services, Firebase, ML Kit, analytics or crash reporting.
- **Hardened for GrapheneOS.** The app opts into synchronous hardware memory tagging (MTE) on phones that support it and ships 16 KB page-aligned native code. The WebView has no file or content access and keeps each search engine to its own HTTPS origins. Cookies can be cleared with one tap or on every close. Otherwise they are deleted before the first search after a set idle time, 30 minutes by default.

See the [security model](SECURITY.md) for details and how to report a vulnerability.

## Engineering

- **Kotlin and Jetpack Compose**, targeting Android 17 (API 37) with Android 16 as the minimum.
- **More than 700 unit tests** (JUnit and Robolectric) guard the privacy rules: buffers are scrubbed when the overlay closes, only the language downloader can write files and it never sees screen content, the WebView stays locked down, the manifest requests no accessibility, overlay or screen-recording permissions, and the app degrades cleanly offline.
- **On-device OCR regression suite.** 21 reference screens, from English apps to Arabic and Thai pages, run on a Pixel 7 Pro and are scored for accuracy, word positions, reading order and speed against a committed baseline (98% character accuracy today). Every OCR or overlay change has to pass it.
- **Supply-chain controls.** Gradle checks every dependency's SHA-256 checksum and PGP signature, versions are pinned exactly, and GitHub Actions are pinned to commit SHAs.
- **Reproducible, isolated releases.** CI builds each release twice from separate clean clones and checks that the APKs match byte for byte. Gradle can only produce unsigned release APKs. Signing happens in a separate job in a protected GitHub environment, so the release key never reaches the build, and every release APK comes with a build-provenance attestation.

## Install

SnipSearch needs Android 16 or later and is tested on Pixel phones running GrapheneOS.

Download an APK from [GitHub Releases](https://github.com/gab0c/snipsearch/releases): `snipsearch-<version>-arm64-v8a.apk` for phones, `snipsearch-<version>-x86_64.apk` for emulators, or `snipsearch-<version>-universal.apk`, which runs on both. Or add `https://github.com/gab0c/snipsearch` in [Obtainium](https://github.com/ImranR98/Obtainium) to get updates. To test release candidates, turn on **Include prereleases** in Obtainium. To check that a download is genuine, follow [Verify a release](SECURITY.md#verify-a-release).

If you built SnipSearch yourself or installed a dogfood or debug build, uninstall it first. Those builds are signed with a different key, so Android won't install a release over them. Uninstalling deletes their settings and downloaded languages.

Then open SnipSearch and follow the setup: choose it as your digital assistant and turn on **Use screen and app data**.

Next up: SearXNG and custom search engines ([#48](https://github.com/gab0c/snipsearch/issues/48), [#53](https://github.com/gab0c/snipsearch/issues/53)), answers from vision models ([#49](https://github.com/gab0c/snipsearch/issues/49), [#50](https://github.com/gab0c/snipsearch/issues/50)), and TalkBack support for text selection ([#64](https://github.com/gab0c/snipsearch/issues/64)).

## Build from source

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

[Apache License 2.0](LICENSE). The bundled OCR models come from PaddleOCR or are fine-tuned from it (Apache 2.0) and run on ONNX Runtime (MIT); see the [model notice](app/src/main/assets/ocr/NOTICE.txt). Languages downloaded for on-device translation are Mozilla's Firefox Translations models (MPL 2.0); see the [translation notice](app/src/main/assets/translation/NOTICE.txt).

Search engine names and logos are trademarks of their respective owners (Google LLC, Duck Duck Go, Inc., Brave Software, Inc., Surfboard Holding B.V., Microsoft Corporation and Yandex LLC); SnipSearch is not affiliated with or endorsed by them. See [search engine icons](docs/engine-icons.md).
