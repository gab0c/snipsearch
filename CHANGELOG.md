# Changelog

What changed in each SnipSearch release, newest first.

<!-- The release workflow publishes a version's section as its GitHub release notes, and fails for a
     version without one. Start each section with "## " and the version, as in the tag without its "v"
     ("## 1.0.0-rc.1" for v1.0.0-rc.1). The section runs to the next "## " heading. Write it for people
     installing the app, and use absolute links, because relative links break on the release page.
     Comments like this one are left out. See docs/releasing.md. -->

## 1.0.0-rc.1

The first release candidate of SnipSearch 1.0.0, a privacy-first take on Circle to Search for GrapheneOS and Android 16–17. Please try it and report problems in [GitHub issues](https://github.com/gab0c/snipsearch/issues), or privately as described in the [security policy](https://github.com/gab0c/snipsearch/blob/main/SECURITY.md) if they are security problems.

### What it does

- **Search any text on screen.** When you open SnipSearch, it recognizes the text on screen on the phone itself, with PaddleOCR's PP-OCRv6 Tiny models, so you can select text even in images and in apps that don't let you select it. Drag across words, adjust the handles, then search or copy. Cyrillic text, such as Russian, Ukrainian or Serbian, goes to PaddleOCR's Cyrillic recognizer. Links, email addresses and phone numbers in a selection get their own buttons.
- **Search or copy part of an image.** Circle something, or tap a spot without text, then adjust the box. Search it with Google Lens, Bing Visual Search or Yandex Images, or copy it to paste somewhere else. **Back to crop** returns to the whole screen with the same area selected.
- **Open QR codes and barcodes.** Codes on screen are decoded on the phone and labeled with a chip. Tap a link's chip to open it, or another code's chip to copy its contents.
- **Translate the screen in place.** Tap the translate button, which names the service it uses, to read the translation where the text was. Use Google Translate, or translate on the phone with Firefox's translation models: download any of 36 languages under **Languages for on-device translation** in Settings. You can select translated words to search or copy them.
- **See results without leaving the screen.** Text searches with Google, DuckDuckGo, Brave Search or Startpage, and image searches, open in a sheet over the frozen screen. Results you tap, and **Open in browser**, continue in your browser. Choose the default engines in Settings.
- **Open it your way.** Swipe up from a bottom corner in gesture navigation, touch and hold Home in 3-button navigation, or tap the SnipSearch tile in Quick Settings. On phones that open the digital assistant with the power button, hold that instead. Setup in the app shows how to make SnipSearch your digital assistant.

### Privacy

- Screenshots, crops and recognized text stay in memory, never in storage, and are cleared when SnipSearch closes. An image you copy stays in memory for the clipboard and expires after an hour.
- Nothing leaves the phone until you tap Search, Translate or an action chip. On-device translation sends no text anywhere. Downloading a language tells Mozilla's servers, or GitHub, your IP address and which language you fetched.
- With GrapheneOS's Network permission turned off, text selection, Copy, QR codes and on-device translation keep working, and text searches open in your browser.
- Screens that apps protect with `FLAG_SECURE`, such as banking apps, stay protected: SnipSearch receives no screenshot, says so and closes.
- No accessibility service and no screen recording. No Google Play services, Firebase, ML Kit, analytics or crash reporting.
- Search sites keep cookies in SnipSearch's built-in browser, so you see fewer CAPTCHAs. Under **Cookies and site data** in Settings, keep them until SnipSearch goes unused for a while, clear them every time it closes, or clear them right away. Results also have a button that clears them.

### Known limitations

- Text selection doesn't work with TalkBack yet ([#64](https://github.com/gab0c/snipsearch/issues/64)).
- There's no setting for the power button yet ([#47](https://github.com/gab0c/snipsearch/issues/47)). GrapheneOS keeps the power menu on a long press of power and never sends it to the assistant. On Android builds that do send it, SnipSearch opens.
- Long-pressing the navigation handle doesn't open SnipSearch. Android sends that gesture to Contextual Search, not to the digital assistant.
- Only the built-in search engines are available. SearXNG and custom engines ([#48](https://github.com/gab0c/snipsearch/issues/48), [#53](https://github.com/gab0c/snipsearch/issues/53)) and answers from vision models ([#49](https://github.com/gab0c/snipsearch/issues/49), [#50](https://github.com/gab0c/snipsearch/issues/50)) are planned.
- Google Lens, Bing Visual Search, Yandex Images and Google Translate are used through their websites, which can change or rate-limit requests without notice. When a site asks for a CAPTCHA or verification, you can complete it without leaving SnipSearch.
- Translations are drawn over the screenshot and look best on plain backgrounds.

### Verifying and upgrading

- On a phone, install `snipsearch-1.0.0-rc.1-arm64-v8a.apk`. The `x86_64` APK is for emulators, and `universal` contains both.
- To check that an APK is the real release, see [Verify a release](https://github.com/gab0c/snipsearch/blob/main/SECURITY.md#verify-a-release): compare its signing certificate, check its build provenance, or rebuild it yourself.
- If you built SnipSearch yourself, or installed a `dogfood` or debug build, uninstall it first. Those builds are signed with a different key, so Android won't install the release over them. Uninstalling deletes SnipSearch's settings and downloaded translation languages.
- Later releases install over this one and keep your settings and languages.
