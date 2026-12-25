# Cookie sessions

Open **SnipSearch**, then **Cookies and site data** under **Privacy**. Under
**Between searches**, choose **Keep for a while** (Smart Retention, the default: a 30 minute
idle timeout, configurable from 1 minute to 24 hours) or **Clear every time** (Strict
Ephemeral mode). These controls share the nonsecret
`snipsearch_settings` preferences file. No query, screen text, image, URL, or
credential is stored there.

The screen has no Save button:

- The **Between searches** choice is saved and applied as soon as it changes.
  **Clear every time** hides the idle timeout, which it does not use. Switching either way
  also clears cookies and site data; the screen says so beforehand and confirms it.
- The idle timeout sits under **Keep for a while**. It is a draft while you type; no
  keystroke changes the policy. The checkmark beside it applies a valid, changed value
  (1–1440 minutes) once, as does the keyboard's Done key. The field then reads "Saved"
  with the applied minutes. The draft keeps exactly what was typed or pasted, and digits of
  any script count. An empty or out-of-range draft, or one that is not a whole number,
  disables the checkmark but never blocks switching modes.
- Switching modes discards any unapplied draft. Returning to **Keep for a while** shows the
  last applied timeout.
- **Clear now** has **Clear cookies and site data**, with the same broom icon and label as
  the results sheet.

Smart Retention keeps CAPTCHA cookies between searches. Last-use metadata survives
process restart. Before the next authorized network load, expired or missing
metadata, or a clock rollback, causes cleanup. Expiry is enforced before reuse;
it does not schedule background work while the app is stopped. Strict mode clears
cookies, WebStorage and each registered WebView's cache on hide. Changing modes
revokes all current gates and clears global state. Clear Session also revokes all
views and requires another explicit search action to continue.

## WebView integration

Use the process singleton `CookieSessionManager.get(context)` on the main thread.
Do not create a second manager for another WebView: Android cookie and WebStorage
state is process-wide.

1. Construct a hardened WebView with network loads blocked. Register `block`,
   `clearCache`, and `unblock` callbacks. `block` must revoke the request-interception
   gate, set `blockNetworkLoads=true` and stop loading. `unblock` may restore that
   gate but must not submit or upload again.
2. Only after explicit user action call `session.authorize(providerOrigin) { ... }`.
   The callback can enable network loads and execute the requested navigation or
   upload. It runs once for that request, after all prior cleanup and any approved
   Google consent seeding complete. Origins outside the exact Google allowlist
   receive no consent cookie.
3. Call `session.close()` before destroying its WebView on hide/disposal. If no
   WebView was constructed, call `manager.onHide()` once for that lifecycle.
4. Read `manager.busy` for the Clear Session button's enabled state. The manager
   exposes observable Compose state; disable the action while a barrier is pending.

A newer request supersedes an older pending callback. Clear or a mode change
invalidates all pending callbacks. Strict hide pauses other views and places their
pending requests behind cleanup. Views whose explicit request already completed
receive only `unblock` after cleanup/seed, never a repeated upload/navigation.
A failed seed leaves its network gate closed. Delayed callbacks cannot bypass a
newer generation or append cookie writes after the cleanup that invalidated them.

Both `TextSearchSession` and `WebViewFormUploadBridge` register with the shared
process-wide `CookieSessionManager`, so Clear Session, mode changes, and strict
hides coordinate both text and visual WebViews.

## Authorization and UI observation

TTL expiry applies even when another registered session remains authorized. A retained origin is needed for strict-mode resume; it is not evidence of recent user activity. Expiry revokes peers before the cleanup barrier and the next explicit load. A completed cleanup records a process-local freshness time so concurrent requests can share the fresh jar without an extra cleanup.

Saving a new idle TTL clears the jar at once if the last use is already past either the previous or the new limit, so shortening the TTL takes effect without waiting for the next search.

Global Clear and policy changes revoke each view before blocking its gate, so an interrupted upload reports `Idle` rather than a load failure. A strict hide still pauses other views and reports an interrupted bootstrap as failed. A view closed during a cleanup does not start a second strict cleanup, because the enclosing cleanup's removal is already queued after it. A new explicit request drops the previous one before any cleanup can resume it, so even a backend that completes synchronously cannot reload a superseded origin. Every cleanup queues its cookie wipe before it runs any owner callback. A request that a callback starts, such as a re-search after revocation or a strict resume, therefore cannot seed cookies or load until the wipe has finished. The text view's request gate also checks the grant's thread-safe `allowed` flag, so it closes the moment the manager suspends or revokes the grant, before the owner's own callback runs. When one overlay hide closes several owners in strict mode, a hide that arrives while an earlier wipe is still queued and not yet started shares that wipe. A wipe that has already started may predate the closing view's cookies, so a hide that arrives then queues one more wipe. A wipe started by a policy change also serves as the process's first-use wipe, so the first request after the change does not wipe again. If a cleanup inside authorization closes or cancels an upload without denying its grant, `submit` reports that upload as closed or cancelled, not pending. A policy refresh or first-use wipe inside `authorize` suspends the requesting view rather than revoking it. If another owner's callback cancels, replaces or denies the request during that wipe, the outer request stops: it does not seed cookies, grant access, renew the idle timer or keep the request. A new request replaces the previous one's callbacks before any wipe starts. A failed wipe or other denial therefore reaches only the request that owns the view at that moment, exactly once. A cancelled or replaced request is never denied afterwards.

`submit` returns `Pending` while cookie authorization is queued, `Dispatched` only after the bootstrap is handed to WebView, or `Failed` for an immediate error. `BootstrapPending` state covers preparation; endpoint POST interception produces `Submitted`. Callers must handle pending acceptance and observe later state changes, including denial or cancellation.

Compose 1.12.1's AndroidViewHolder observes snapshot reads inside its update callback through OwnerSnapshotObserver. Mounted real-composition Robolectric regressions cover delayed busy completion and denied-seed fallback. These tests do not manually call ResultsSheet.updateContent after the callback.

If SnipSearch lacks Network access, an explicit text Search opens the selected provider in the external browser immediately. No embedded request begins. If Android cannot launch the browser, SnipSearch shows a brief error and preserves the overlay selection.

## Consent preset policy

The scoped SOCS preset is intended to record rejection of additional cookies, not acceptance of advertising or account sign-in. The current value is a historical compatibility preset, not an official Google API contract. Google documents SOCS as storing cookie-choice state but does not publish its wire schema: [Google cookie policy](https://policies.google.com/technologies/cookies?hl=en). The reject-all family is documented by its implementers in [uAssets issue 23701](https://github.com/uBlockOrigin/uAssets/issues/23701); this is observational provenance, not proof of future provider interpretation.

The encoded top-level state is 1; do not replace it with the short CAI value, which [yt-dlp explicitly uses for accept-all](https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/extractor/youtube/_base.py). The preset carries no account identifier and adds no Expires or Max-Age. Application TTL/strict cleanup controls retention. Only the exact approved Google origins may request the scoped parent-domain seed.

Google may change consent behavior. Shared hard-coded presets can also trigger CAPTCHA: [current uAssets implementation notes](https://github.com/uBlockOrigin/uAssets/blob/master/filters/annoyances-cookies.txt) now prefer interacting with the reject control for that reason. SnipSearch keeps the explicitly requested pre-seeding design, but never treats successful CookieManager insertion as proof that Google honored the intended choice. Consent/CAPTCHA remains visible in the hardened WebView; there is no automatic accept-all or alternate HTTP upload fallback. Native cookie-content and EU/VPN consent-outcome verification remain separate runtime evidence limits.

Strict mode also clears the shared jar when a WebView session is retired or replaced, including an explicit image resubmission. This conservative lifetime boundary may require a new CAPTCHA even without hiding the assistant. Worker bridge close revokes ownership immediately; its Closed notification follows main-thread native teardown asynchronously.

## Native device probe

The androidTest-only `CookiePrivacyDeviceInstrumentation` runner exercises the production singleton/backend against Android's actual cookie jar. Invoke it explicitly on the selected physical phone after installing this revision's debug and androidTest APKs:

```bash
scripts/with-android-env.sh adb -s '<selected-serial>' shell am instrument -r -w \
  com.snipsearch.test/com.snipsearch.search.CookiePrivacyDeviceInstrumentation
```

It loads no remote page and uses no screenshot, extracted text, account credential, or personal data. It checks actual scoped SOCS insertion, a generated synthetic cookie surviving Smart session replacement, manual removal plus blocked gates, and Strict session-close removal. It restores the original mode/TTL and clears the synthetic jar. Output contains only check names and booleans; no cookie value or device identifier is emitted. This proves native insertion and cleanup on the installed stack, not Google's interpretation of consent, EU/VPN consent outcomes, WebStorage contents, or behavior if a native callback is permanently lost. Its bounded test waits fail rather than advancing the production cookie queue.
