# Search provider integration

## Explicit actions and state ownership

Drawing, moving, and resizing select pixels locally. Tapping **Search** submits the current crop. Only an independently allocated copy of the crop enters the upload pipeline, never the full screenshot. The full screenshot stays in RAM until the overlay session ends, so **Back to crop** can return to the whole screen (`AGENTS.md` §2.2, `docs/plan.md` §4.2). The app re-encodes a private copy on a background executor, and hands the resulting RAM buffer to the bridge. No text accompanies the crop: OCR text is never used as an image prompt, and the image results have no prompt bar. Cancel, clear, hide, and teardown invalidate pending work; stale completions scrub their owned buffers and cannot start a new upload. Clear never repeats a form POST. Retry is a new explicit action. With Network disabled, the pixel upload stays offline.

Image results open in the same sheet as text results, fully expanded as soon as **Search** is tapped, including while the crop is prepared and uploaded. The header matches text results (grip, the **Back to crop** arrow, **Open in browser** and the Clear broom). It or a reduced sheet drags between full and reduced height, and a header tap toggles them. At full height a downward drag at the top of the page reduces the sheet; a scrolled page keeps the gesture. **Back to crop**, or swiping the reduced sheet down, returns to the whole screen with the same area selected: adjust it and search again, select another area, or select text. Resizing the sheet never uploads again. Once the provider’s results page has loaded, **Open in browser** hands that page’s address to the browser on tap and closes SnipSearch; the bootstrap page and the upload endpoint are never handed off.

The provider-settings and crop-search branches both build on the cookie branch and share preference names and built-in IDs; neither depends on the other. When combined, the manifest capability exposes Google Lens, Yandex Images, and Bing Visual Search choices. Google Lens remains the default. The visual flow does not consume the selected text provider.

Google Lens uses a multipart file form. Bing's image picker uses a multipart base64 field and redirects to a same-origin result URL. Yandex's mobile image picker accepts a PNG request body, then returns the search ID and a Yandex image URL needed to open the actual result page. The bridge keeps the initial upload pinned to each provider's exact endpoint.

## Module boundaries and verification

The cookie manager coordinates the process-wide WebView jar across text results and browser-form uploads. Provider settings and the visual flow share built-in IDs, preference names and a manifest capability, while the REST vision client remains a separate transport API. Privacy controls are reached from the main Settings screen. Credentials use the keystore wrapper; REST redirect results remain inert data until an explicit caller action.

Each pull request records its current base, exact-head validation and known limits in its description. An unchanged-main diagnostic, an earlier-head review or a combined integration artifact does not replace the individual head's required host and physical-device gates. Preserve all assertions, waits, fixtures, policies and baselines when diagnosing a gate failure.
