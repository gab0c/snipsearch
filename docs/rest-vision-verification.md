# REST vision transport verification

`RestVisionApiClient` is an explicit worker API. Provider editing, credential-envelope persistence, result rendering, and UI dispatch remain separate work. `BuiltInProviders.openAiCompatibleVision` produces its supported chat schema; a deterministic regression executes that configuration through the transport.

Host tests cover request formats, bounded parsing, credential/AAD binding, no redirect forwarding, cancellation, zeroization, actual deadline scheduling/removal, and socket-close unblock of stalled reads and writes. Response limits are 64 KiB of UTF-8 data, nesting depth 16, and 1024 members/items per container; larger model outputs/logprobs fail safely. Callers must pass freshly re-encoded UploadImageEncoder output: UploadEncodedImage is an ownership container, not a metadata validator. They use fake HTTP connections and do not establish Android TLS or hardware Keystore behavior.

The `RestVisionDeviceInstrumentation` runner exists only in the androidTest APK. APK isolation checks reject its name in ordinary debug/release APKs. It runs only when explicitly invoked, creates fresh 8×8 blue pixels in RAM, re-encodes them as PNG, and never takes or stores a screenshot. It sends no credential to a server. The encrypted-envelope test uses a synthetic secret in RAM with the app's provider-secret Keystore alias; it neither exports key material nor touches release-signing material.

On an awake, unlocked physical phone, install the debug and androidTest APKs built from the exact revision under test. Select the discovered phone explicitly, keeping its identifier out of published logs. Run:

```bash
scripts/with-android-env.sh adb -s '<selected-serial>' shell am instrument -r -w \
  -e mode online \
  com.snipsearch.test/com.snipsearch.search.RestVisionDeviceInstrumentation
```

The online checks require every safe boolean to pass: hardware-backed AES-256/unlocked-device key and envelope/AAD round trip; real Android HTTPS socket layering, TLS 1.2/1.3 restriction and socket cleanup; cancellation at the actual TLS-layer callback and from another thread during a delayed response; rejection of self-signed and wrong-host certificates; and refusal of an HTTP redirect. Public test servers are `httpbin.org` and the corresponding `badssl.com` negative endpoints. Unavailable servers are failures to diagnose, not reasons to weaken trust or assertions. Only generated pixels go to the echo server, and any echo response remains in RAM.

Through the phone's Settings UI, revoke SnipSearch's GrapheneOS Network permission, then run the same command with `-e mode offline`. It must report `network_revocation=true` and a successful final result, proving the client returns its safe network-unavailable category. Restore Network permission and all other changed phone settings, release the owning device session, and verify no session remains. The runner reports check names and booleans, never endpoints, bodies, secrets, exception text, or identifiers.

A passing probe covers the installed Android/WebView/network stack and available server behavior at that time. It does not prove all TLS servers, protocol downgrade negotiation, slow-model latency, DNS interruptibility, or callback behavior on every Android release. The total deadline revokes authority and closes known sockets; platform DNS/per-address TCP setup can outlive it. No revoked call may layer a later socket or send credentials/image data after that boundary. A per-call handoff guard prevents timeout plus cancellation from scheduling duplicate cleanup. Bounded cleanup workers keep platform `disconnect()` off the session and shared timer threads; the executing worker retains final connection cleanup ownership.

Because this PR includes instrumentation, also run the unmodified standard Pixel 7 Pro text suite required by AGENTS.md §5.2, besides the full host gate. Do not treat the targeted probe as a substitute for that gate.

REST requests set a fixed `User-Agent: SnipSearch`, avoiding Android's default model/build header. The platform default is constructed in [AOSP RuntimeInit](https://android.googlesource.com/platform/frameworks/base/+/master/core/java/com/android/internal/os/RuntimeInit.java) and applied by [HttpURLConnectionImpl](https://android.googlesource.com/platform/external/okhttp/+/master/okhttp-urlconnection/src/main/java/com/squareup/okhttp/internal/huc/HttpURLConnectionImpl.java). Browser-form searches retain the authentic WebView transport required by the separate browser pipeline.

The physical Pixel probe additionally requires StrongBox use when the phone advertises it, reporting only availability/use booleans. This is a smoke-test criterion for the controlled test phone; production still supports the specified hardware-TEE fallback after StrongBoxUnavailableException, and the probe never deletes an existing provider key to force a different result. Offline mode separately checks that the app's Network permission is denied, alongside the safe network-unavailable result; the operator also restores and verifies Allow through Settings.
