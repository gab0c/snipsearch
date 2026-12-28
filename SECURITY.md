# Security Policy

## Reporting a vulnerability

Report vulnerabilities privately through
[GitHub private vulnerability reporting](https://github.com/gab0c/snipsearch/security/advisories/new).
Please do not open a public issue for a security problem.

## Supported versions

Only the latest release gets security fixes, and they ship as a new release rather than as patches to older ones. Release candidates are test builds: once a newer release or release candidate is out, they get no fixes either.

## Verify a release

Each [GitHub release](https://github.com/gab0c/snipsearch/releases) has an APK per ABI, named `snipsearch-<version>-<abi>.apk`: `arm64-v8a` for phones, `x86_64` for emulators, and `universal` with both. Next to each APK is a `.sha256` checksum file. The release also has `signing-certificate-sha256.txt`, which holds the fingerprint below, and `snipsearch-<version>-mapping.txt`, which turns stack traces from the obfuscated release code back into readable ones. The examples below use version `1.0.0` and the arm64 APK.

### Signing certificate

<!-- release.yml reads the fingerprint line below with scripts/release-check.py and won't release
     without it. Keep exactly one such line, with the fingerprint in backticks, in the form keytool -list -v
     prints after "SHA256:": 32 colon-separated hex bytes. -->
- Package: `com.snipsearch`
- Certificate SHA-256 fingerprint: `PENDING`

The release key hasn't been created yet, so there is no fingerprint and no release. Releases fail until the maintainer replaces `PENDING` with the key's fingerprint. From then on, the release workflow refuses to publish APKs signed with any other certificate.

### Check the signing certificate

Check the APK's signature and print its certificate with `apksigner` from the Android SDK build tools:

```bash
apksigner verify --print-certs snipsearch-1.0.0-arm64-v8a.apk
```

Its `certificate SHA-256 digest` must be the fingerprint above, and it must report no other certificate. Build tools 37 label the line after the signature scheme, as in `V3.0 Signer: certificate SHA-256 digest:`, and older build tools as `Signer #1 certificate SHA-256 digest:`. apksigner prints the digest in lowercase without colons. To print it in the form above:

```bash
apksigner verify --print-certs snipsearch-1.0.0-arm64-v8a.apk \
  | sed -n 's/.*certificate SHA-256 digest: //p' | tr a-f A-F | sed 's/../&:/g; s/:$//'
```

### Check the installed app with AppVerifier

[AppVerifier](https://github.com/soupslurpr/AppVerifier) checks the signing certificate of an installed app. Share SnipSearch's verification info to it as text, with the package name on the first line and the fingerprint above on the second:

```text
com.snipsearch
<the fingerprint above>
```

You can also select SnipSearch in AppVerifier and compare the SHA-256 hash it shows with the fingerprint above.

### Check the build provenance

The release workflow attests the build provenance of each APK. Check it with the [GitHub CLI](https://cli.github.com/):

```bash
gh attestation verify snipsearch-1.0.0-arm64-v8a.apk --repo gab0c/snipsearch
```

To also require that the release workflow built it from the version's tag, add `--signer-workflow gab0c/snipsearch/.github/workflows/release.yml --source-ref refs/tags/v1.0.0`.

### Rebuild the release

Release builds are reproducible: building a release tag gives the same unsigned APKs that were signed. Set up JDK 21 and the Android SDK as described in the [development guide](docs/development.md#set-up-a-linux-workstation), then build the tag:

```bash
git clone https://github.com/gab0c/snipsearch.git
cd snipsearch
KEEP_BUILDS=1 scripts/check-reproducible-release.sh v1.0.0
```

The script builds the tag twice, in two clean clones, and fails unless both builds match. With `KEEP_BUILDS=1` it keeps them and prints `Keeping both builds under <directory>`. Then check that the downloaded APK is your build plus the release signature, using [apksigcopier](https://github.com/obfusk/apksigcopier) (`apt install apksigcopier` or `pip install apksigcopier`):

```bash
apksigcopier compare snipsearch-1.0.0-arm64-v8a.apk \
  --unsigned <directory>/a/snipsearch/app/build/outputs/apk/release/app-arm64-v8a-release-unsigned.apk
```

apksigcopier copies the release signature onto your unsigned APK and fails unless the result is byte for byte the downloaded APK.

## OCR security model

Bundled PP-OCR models (PP-OCRv6 Tiny and one recognizer for each further script) run on ONNX Runtime in the main app process on background workers. OCR isolation is not a security boundary. See [`docs/plan.md`](docs/plan.md) §4.3.

OCR shares the app's UID, permissions, and address space. A native OCR crash can terminate the app, and a native-code compromise can gain app-process privileges. We accept the loss of separate-process containment; we do not claim OCR has an independently enforced network or storage sandbox. This change does not alter Android's normal app sandbox or system WebView isolation.

Screen pixels, intermediate tensors and extracted text must remain in RAM, with explicit lifecycle cleanup. The original screenshot may stay in RAM only while its overlay session is active and is released when the overlay closes, hides or is replaced; only a separately allocated crop is uploaded (see `AGENTS.md` §2.2). OCR code must not make network requests or persist screen content. Extracted content leaves the device only after an explicit user action. These are application-level requirements; the GrapheneOS Network toggle can additionally revoke networking for the entire app. `FLAG_SECURE` handling, synchronous memory tagging on supported hardware, pinned/verified dependencies, hardware-backed credential storage requirements, and release signing protections remain in force. Feature requirements in the plan do not imply that every feature is already implemented.

## Release signing

Release APKs are built unsigned and then signed in a separate CI job that runs in the protected GitHub `release` environment, as described in [`docs/plan.md`](docs/plan.md) §5.2. No signing material is stored in this repository, and Gradle has no release signing configuration (see `AGENTS.md` §3.4). The signing job only checks, signs and uploads the APKs. The jobs that verify, attest and publish them never see the key. The maintainer's runbook is [`docs/releasing.md`](docs/releasing.md).

### Where the key lives

- The maintainer holds the master copy of the release keystore and its passwords offline. It is never committed, and it is never given to CI outside the `release` environment or to coding agents.
- The `release` environment holds a copy as environment secrets. Only the secret names are documented here:

| Secret | Contents |
| :--- | :--- |
| `RELEASE_KEYSTORE_BASE64` | Base64-encoded release keystore |
| `RELEASE_KEYSTORE_PASSWORD` | Keystore password |
| `RELEASE_KEY_ALIAS` | Alias of the signing key |
| `RELEASE_KEY_PASSWORD` | Password of the signing key |

### Before the first release

The maintainer does each of these once, before pushing the first `v*` tag:

- [ ] Generate the release keystore on the maintainer's own machine, outside any checkout, and back it up offline. Keep personal names out of the certificate's `-dname`, for example `-dname "CN=SnipSearch"`: every APK shows it publicly.
- [ ] Create the `release` environment before any `v*` tag exists. A job that names a missing environment makes GitHub create it with no protection.
- [ ] Add the maintainer as the environment's required reviewer, and leave **Prevent self-review** off: a solo maintainer approves their own runs.
- [ ] Under **Deployment branches and tags**, allow deployments from `v*` tags only.
- [ ] Add a tag ruleset that limits who can create, update or delete `v*` tags.
- [ ] Add the four secrets above to the `release` environment, not to the repository. For a PKCS12 keystore, `RELEASE_KEY_PASSWORD` must equal `RELEASE_KEYSTORE_PASSWORD`.
- [ ] Record the certificate fingerprint under [Signing certificate](#signing-certificate) in place of `PENDING`, and merge that change to `main` before tagging.

### If the key is lost

Updates can no longer be signed with the same certificate, and Android will not install an APK signed with a different certificate over an existing install. A new key means a new fingerprint published here and in the release notes, and existing users have to uninstall and reinstall. The release workflow publishes APKs signed with a new key only once its fingerprint replaces the old one here.

### If the key is compromised

1. Delete the secrets from the `release` environment.
2. Publish a GitHub security advisory that names the last release known to be trustworthy.
3. Move to a new key and publish its fingerprint here. If the old key is still held, the change can use APK Signature Scheme v3 key rotation so updates install over existing installs. Otherwise, follow the key-loss path above.
