# Provider settings

This integration delivers the assistant role status and guarded setup shortcut, validated saved built-in defaults, and text-provider routing. Google and Google Lens are the defaults. Google, DuckDuckGo, Brave Search and Startpage show embedded results within each provider’s approved HTTPS origins. When SnipSearch lacks Network access, an explicit Search opens the selected provider in the external browser immediately. Only preset IDs are saved, never queries or pixels.

A clicked result opens in the browser. If DuckDuckGo (`/l?uddg=`) or Brave (`/redirect?url=`) wraps the result, SnipSearch unwraps it before opening it. That unwrapping happens only on the provider's own origins, and equivalent spellings of the wrapper path also count there. The same path on any other origin is treated as an ordinary link and opened exactly as clicked.

The destination is percent-decoded once from the raw query, so a literal `+` stays `+`. It must be a single, non-empty value, and it must not be another wrapper.

The host comes only from the authority before any `?` or `#`. User info, backslashes, whitespace, encoded authorities, ports outside 1–65535, and non-web schemes are all refused. Two independent parsers must agree on the host.

Brave rewrites a tapped result into `search.brave.com/go/v1/<token>`. That page decodes the destination in script and then navigates to it, so the navigation carries no gesture. SnipSearch handles this the same way as Google's opaque `/goto`:
- The `/go/` page never loads as an embedded page.
- Only a clicked GET to it arms a one-shot allowance, valid for 10 s.
- The single navigation it resolves to opens in the browser, and the sheet then returns to the results.

Unclicked, redirected or POST requests to that page are blocked, and a `/go/` path on any other origin is an ordinary link.

Standalone, the image section shows the saved Lens default and explains that image search is unavailable. It exposes image choices only when the manifest advertises an installed visual flow. The visual-upload UI and REST vision transport are separate integrations; their availability is not claimed by this settings change. Custom provider editing and credential entry remain future work.

Text and image results share one rounded header: a grip above a back arrow, a browser button and the Clear broom. The back arrow (**Back to selection** in text results, **Back to crop** in image results) ends the search and returns to the whole captured screen without closing SnipSearch, with the text or crop still selected. Back does the same once the results page has no earlier page of its own, and so does swiping the reduced sheet down. From there the user can adjust it, select other text, or draw a new crop. The browser button shows the default browser’s icon beside an outward arrow. SnipSearch uses the same generic HTTPS lookup as Custom Tabs and shows a globe if Android cannot supply a browser icon. For text it is named **Open original search in browser**: it opens the query as first searched, not a page the user moved to, whose address can carry session identifiers. For Bing and Yandex images it is **Open in browser** and opens the loaded results page. For Google Lens it is **Search again in browser**, with a magnifier instead of the arrow, because it uploads the same crop again from the default browser (see [Search provider integration](search-provider-integration.md)). Image results show the button only after a results page loads. If an embedded text search fails to load, the pane says whether SnipSearch is offline, the engine can’t be reached or it took too long, and offers **Retry** (the same search, only on a tap), **Open original search in browser** and **Back to selection**.

The broom clears cookies and site data in SnipSearch’s embedded WebView. In text results, clearing closes the pane and returns to the retained selection. In image results, a failed clear offers **Try clearing again** apart from **Search again**; only the second one uploads the crop. The same clearing action is available under **Cookies and site data** in Settings.

Every text engine uses the shared provider validator: at most 2048 normalized query characters and an 8192-character constructed URL after percent-encoding (so non-ASCII queries can reach the URL limit before the character limit), with malformed UTF-16 rejected. Oversized queries are rejected with feedback and leave the selection editable. They are never silently truncated or automatically submitted; the original selection remains available for another explicit action. The same limit now applies to Google, whose earlier direct URL helper had no bound.

Strict cookies and idle TTL are provided by the privacy integration. The system chooser and provider rows are checked on the physical phone; preference, manifest-capability, routing and role edge cases also have deterministic host coverage.

The text pane starts at 60% of the safe session height, or expanded where that would show too little of the page, as in landscape. Page taps reach embedded content before expansion, and existing upward/downward drag behavior remains unchanged. Standalone this settings integration retains the existing image-selection bar and provides no image upload flow.
