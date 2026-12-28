# Releasing SnipSearch

This is the maintainer's runbook. Pushing a `v*` tag starts [release.yml](../.github/workflows/release.yml), which builds, checks, signs and publishes a GitHub release. Only the maintainer creates the release key, pushes tags and approves the signing job. Coding agents do none of these (AGENTS.md §3.4).

## How a release runs

| Job | Runs with | What it does |
| --- | --- | --- |
| `build-unsigned` | No secrets, read-only | Fails within seconds unless the tag is `v` plus a version, the tagged commit is on `main`, `CHANGELOG.md` has a section for that version, and `SECURITY.md` pins a certificate fingerprint. Builds the unsigned APKs, fails unless each one's `versionName` (read with `aapt2`) matches the tag, and keeps the R8 mapping file. |
| `reproducibility` | No secrets, read-only | Builds the tag twice more in clean clones ([reproducible-build.yml](../.github/workflows/reproducible-build.yml)) and fails unless all three builds are identical. |
| `sign` | The `release` environment, after your approval. No token permissions | Checks the APKs against the checksums the reproducibility job compared, decodes the keystore into `/dev/shm`, signs with `apksigner`, shreds the keystore and uploads the signed APKs. It checks out no code and installs nothing. |
| `verify` | No secrets, read-only | Runs `apksigner verify`, `zipalign -c -P 16 4` and `apksigcopier compare` on every signed APK, and fails unless every certificate `apksigner verify --print-certs` reports is the one `SECURITY.md` pins. |
| `publish` | No secrets. Writes releases and attestations | Attests build provenance and creates the release, titled `SnipSearch <version>`, with the tag's `CHANGELOG.md` section as its notes. A tag with a hyphen becomes a prerelease. Any other tag is marked Latest. |

A release has these assets, which the README and [SECURITY.md](../SECURITY.md#verify-a-release) describe:

- `snipsearch-<version>-arm64-v8a.apk`, `-x86_64.apk` and `-universal.apk`, each with a `.sha256` file
- `signing-certificate-sha256.txt`: the certificate fingerprint, in the same form as `SECURITY.md`
- `snipsearch-<version>-mapping.txt`: R8's mapping file. Release code is obfuscated and there is no crash reporter, so this file is the only way to read a stack trace from a user: `retrace snipsearch-<version>-mapping.txt trace.txt`, with `retrace` from the Android SDK command-line tools.

The tag, notes, version and fingerprint checks live in `scripts/release-check.py`, and `scripts/test_release_check.py` tests them in CI. Nothing else in the workflow can run before a real tag, so the first release candidate is its first real test.

## One-time setup

The [checklist in SECURITY.md](../SECURITY.md#before-the-first-release) lists what must be true before the first tag. In order:

1. Under **Settings → Environments**, create `release` before any `v*` tag exists. Add yourself under **Required reviewers** and leave **Prevent self-review** off. Under **Deployment branches and tags**, choose **Selected branches and tags** and add a tag rule for `v*`.
2. Under **Settings → Rules → Rulesets**, add a tag ruleset that targets `v*` and restricts creations, updates and deletions to you.
3. Create the key and the environment's secrets on your own machine, in a directory outside any git checkout. Back up the keystore and its password offline.

   ```bash
   # keytool asks for the keystore password. A PKCS12 keystore uses it for the key as well.
   keytool -genkeypair -keystore snipsearch-release.p12 -storetype PKCS12 \
     -alias snipsearch -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=SnipSearch"

   # The fingerprint for SECURITY.md is the value after "SHA256:" under "Certificate fingerprints".
   keytool -list -v -keystore snipsearch-release.p12 -alias snipsearch

   # Without --body, gh prompts for the value, which keeps it out of your shell history.
   base64 -w0 snipsearch-release.p12 | gh secret set RELEASE_KEYSTORE_BASE64 --env release --repo gab0c/snipsearch
   gh secret set RELEASE_KEYSTORE_PASSWORD --env release --repo gab0c/snipsearch
   gh secret set RELEASE_KEY_PASSWORD --env release --repo gab0c/snipsearch  # the same password
   gh secret set RELEASE_KEY_ALIAS --env release --repo gab0c/snipsearch --body snipsearch
   ```

4. Replace `PENDING` in `SECURITY.md` with the fingerprint, in keytool's `AB:CD:...` form, and merge that change. `python3 scripts/release-check.py fingerprint` prints the pin back once it parses.

## Versions

- `versionName` in `app/build.gradle.kts` is `MAJOR.MINOR.PATCH` for a release and `MAJOR.MINOR.PATCH-rc.N` for a release candidate. The tag is `v` followed by the `versionName`: `v1.0.0-rc.1` for `1.0.0-rc.1`.
- A tag with a hyphen is published as a GitHub prerelease. It never becomes Latest, and Obtainium skips it unless prereleases are turned on. A tag without one is marked Latest.
- `versionCode` is 1 for `v1.0.0-rc.1`, because nothing was published before it. Every tag you push adds 1 to `versionCode`, even if its release run fails, and a published `versionCode` is never reused. Android won't install a lower `versionCode` over a higher one, so the number only goes up, and each number names exactly one build.
- Never delete, move or re-push a tag. If a release can't go out from a tag, fix `main` and tag the next version.

| Tag | `versionName` | `versionCode` |
| --- | --- | --- |
| `v1.0.0-rc.1` | `1.0.0-rc.1` | 1 |
| `v1.0.0-rc.2`, if needed | `1.0.0-rc.2` | 2 |
| `v1.0.0` | `1.0.0` | 3, or 2 without a second candidate |
| `v1.0.1` | `1.0.1` | the next number |

## Write the CHANGELOG section

Each version gets a `## <version>` section at the top of [CHANGELOG.md](../CHANGELOG.md), in the same pull request that sets the version. The workflow publishes it as the release notes, so write it for people installing the app: what it does or what changed, known limitations, anything they must do to upgrade, and a link to [Verify a release](../SECURITY.md#verify-a-release).

- Use absolute links. Relative links break on the release page, and `#123` issue numbers don't link in the file, so link issues in full.
- HTML comments are left out of the notes.
- CI fails while the `versionName` in `app/build.gradle.kts` has no section, or the file has a relative link.
- `python3 scripts/release-check.py notes v1.0.0` prints exactly what the release will say.

## Freeze main before a release candidate

From a release candidate's tag until its final release, merge only fixes for problems the candidate turned up, security fixes, and documentation. Hold features, refactors and dependency updates, Dependabot's included, unless they fix a security problem. Any app change after a candidate means another candidate before the final release, so the final release's commit differs from the last candidate's only in its version, `CHANGELOG.md` and documentation.

## Check the commit before tagging

1. Merge a pull request that sets `versionName` and `versionCode` and adds the CHANGELOG section. For the first release, the `SECURITY.md` fingerprint must already be on `main`.
2. Find the commit you will tag and check that CI, CodeQL and the reproducible build passed on it:

   ```bash
   git fetch origin
   sha=$(git rev-parse origin/main)
   gh run list --repo gab0c/snipsearch --commit "$sha"
   ```

3. Check out that exact commit and run the local gate and the standard text suite on an awake Pixel 7 Pro (AGENTS.md §5.2; add `--serial` when both phones are attached):

   ```bash
   git switch --detach "$sha"
   ./scripts/verify-local.sh
   scripts/with-android-env.sh python3 scripts/run-text-suite.py run \
     --profile standard \
     --compare docs/benchmarks/text-suite/baselines/pixel-7-pro-arm64.json \
     --policy docs/benchmarks/text-suite/policy.json
   ```

4. Run the checks `build-unsigned` starts with:

   ```bash
   python3 scripts/release-check.py tag v1.0.0-rc.1
   python3 scripts/release-check.py notes v1.0.0-rc.1
   python3 scripts/release-check.py fingerprint
   ```

## Tag and approve

```bash
git tag -a v1.0.0-rc.1 -m "SnipSearch 1.0.0-rc.1" "$sha"
git push origin v1.0.0-rc.1
```

Follow the run in the Actions tab or with `gh run watch --repo gab0c/snipsearch`. About 15 minutes after the push, once `build-unsigned` and `reproducibility` pass, the run waits for you at `sign`. Check that the run shows the tag you pushed and the commit you checked, then choose **Review deployments**, tick `release` and choose **Approve and deploy**. `verify` and `publish` follow without another approval.

### If a run fails

- Before `sign`, nothing is signed or published. For a problem in the commit, such as the version, notes or fingerprint, fix `main` and push the next version with the next `versionCode`. Don't delete or move the failed tag.
- For a transient failure, such as a network error or apt, choose **Re-run failed jobs**. The artifacts from the first attempt last 7 days, and a re-run of `sign` asks for approval again.
- If `sign` reports a missing secret, or the environment refuses the tag, fix the `release` environment and re-run the failed jobs.
- If `verify` fails, nothing is published. A certificate mismatch means the environment's secrets hold a different key from the one `SECURITY.md` pins. Fix the secrets, then re-run the `sign` job, which also re-runs `verify` and `publish`. Never publish a release by hand.
- If `publish` fails partway, `gh release create` deletes its draft, so re-running the job is safe. Check the Releases page first.

## Check the published release

Download the release into an empty directory and check it:

```bash
cd "$(mktemp -d)"
gh release download v1.0.0-rc.1 --repo gab0c/snipsearch
ls
sha256sum --check -- *.sha256
cat signing-certificate-sha256.txt
for apk in *.apk; do
  gh attestation verify "$apk" --repo gab0c/snipsearch
  apksigner verify --print-certs "$apk" | grep 'certificate SHA-256 digest'
done
```

- The release is titled `SnipSearch 1.0.0-rc.1`, is marked **Pre-release** (or **Latest** for a final release), and its notes match the CHANGELOG section.
- It has the three APKs, their `.sha256` files, `signing-certificate-sha256.txt` and the mapping file, and nothing else.
- Each APK's certificate digest, `signing-certificate-sha256.txt` and `SECURITY.md` show the same fingerprint. apksigner prints it in lowercase without colons.
- From a fresh clone, rebuild the tag with `KEEP_BUILDS=1 scripts/check-reproducible-release.sh v1.0.0-rc.1` and run `apksigcopier compare` on each downloaded APK against its unsigned build, as [SECURITY.md](../SECURITY.md#rebuild-the-release) describes.

## QA checklist

Test the signed APKs downloaded from the release, never a local build.

On both test phones, the Pixel 7 Pro and the Pixel 6 Pro (GrapheneOS, Android 17):

- [ ] Uninstall the debug or dogfood build, install `snipsearch-<version>-arm64-v8a.apk` fresh, and go through setup: digital assistant, **Use screen and app data**, and the Quick Settings tile.
- [ ] Open SnipSearch all three ways: the bottom-corner swipe in gesture navigation, touch and hold Home in 3-button navigation, and the Quick Settings tile. On a phone that opens the assistant with the power button, hold that too. The last setup step shows the shortcut that matches the phone's settings.
- [ ] Search selected text with Google, DuckDuckGo, Brave Search and Startpage. Try the link, email, phone, address and date chips, and **Copy text**. Hold **Search** to use another engine once, and hold **Copy** to join lines or keep them.
- [ ] Select image areas by lasso and by tap. Search them with Google Lens, Bing Visual Search and Yandex Images. Try **Back to crop**, **Copy image** (paste the image in another app) and **Open in browser**.
- [ ] Tap a QR code's link to open it, hold it to copy it, and tap a code that isn't a link to copy it. Try a screen with several codes close together.
- [ ] Translate with Google Translate. Download one language from the language bar and another in Settings, translate on the phone, then delete both. Hold a language and hold the translate button. Select and translate text on a Cyrillic and a Japanese screen.
- [ ] Turn off SnipSearch's Network permission: text selection, Copy, QR codes and on-device translation work, text search opens the browser, and image search says it needs network access. Turn it back on and search again.
- [ ] Open SnipSearch over a `FLAG_SECURE` screen: it says the screen is protected and closes.
- [ ] Try each cookie mode under **Cookies and site data**: Smart (**Keep for a while**), Strict (**Clear every time**), and Clear Session from the results header.
- [ ] Pull the notification shade down over the overlay and close it. Rotate the phone with the overlay open: the overlay keeps its orientation.

On emulators:

- [ ] Install `snipsearch-<version>-x86_64.apk` on an API 36 (Android 16) emulator, the oldest supported version, and run a text and an image search.
- [ ] On a large-screen emulator ([docs/plan.md §2.1](plan.md#21-what-targeting-android-17-api-37-changes)), check that Settings lays out at any window size and the overlay keeps the orientation it opened in.

Once per release:

- [ ] Install the release through Obtainium, with prereleases turned on for a candidate, and check the installed app with AppVerifier.

## Promote a release candidate to 1.0.0

When the last candidate passes QA with no further fixes:

1. Merge a pull request that sets `versionName` to `1.0.0`, adds 1 to `versionCode`, and adds a `## 1.0.0` section. People installing 1.0.0 never read the candidate's notes, so write the full notes again rather than changes since the candidate.
2. Check the commit as above, then tag `v1.0.0`. It is published as Latest.
3. Test the upgrade: on a test phone with the candidate installed from its release, change some settings, such as the default engines and the cookie mode, and download a language. Install the 1.0.0 APK over it, with `adb install -r` or through Obtainium. The settings and the language must survive, and SnipSearch must still be the digital assistant.

The 1.0.0 APK is signed only when it's published, so step 3 happens after the release is out. If you cut a second candidate, test the upgrade from the first candidate to it before the final release as well.

## Hotfixes

A hotfix goes through `main` like any other change: merge the fix, bump `PATCH` and `versionCode`, add the CHANGELOG section, check the commit and tag it. There are no release branches, so `main` must stay releasable. For a security fix, also publish a GitHub security advisory that names the fixed version.

## Translation model mirrors

`translation-models-N` releases mirror Mozilla's translation model files for the in-app downloader, which falls back to them when Mozilla's CDN fails. Shipped APKs pin the mirror's URL (`MIRROR` in [PackCatalog.kt](../app/src/main/kotlin/com/snipsearch/translation/packs/PackCatalog.kt)) and the SHA-256 of every file, so:

- A mirror release is always a prerelease, so it never becomes Latest or the newest regular release, which Obtainium would search for APKs.
- Never delete or rename a mirror release, or delete, rename or replace its assets.
- Mirror tags never start with `v`, which would start the release workflow.
- When the catalog only adds files, upload them to the current mirror. When a file changes, upload everything to the next `translation-models-N` and update `MIRROR` (see [Try on-device translation](development.md#try-on-device-translation)).

## Obtainium and AppVerifier

Obtainium installs and updates apps from GitHub releases. Users add `https://github.com/gab0c/snipsearch`.

- Obtainium follows the newest release and skips prereleases unless its prerelease option is on. To test a candidate, turn it on.
- With prereleases on, translation mirrors count too, and they have no APKs. Filtering release titles with the regular expression `^SnipSearch ` skips them.
- Each release has three APKs, so Obtainium asks which one to install. Its **Filter APKs by Regular Expression** option set to `arm64-v8a` picks the phone APK.
- **Verify Latest Tag** makes Obtainium follow the release GitHub marks Latest, which is never a candidate.
- Android installs an update only if the same key signed it, but nothing checks the first install. Check it with AppVerifier.

AppVerifier checks an installed app's signing certificate. Its verification info is the package name, `com.snipsearch`, on one line and the fingerprint from `SECURITY.md` on the next. If the release key ever changes, `SECURITY.md` and the release notes say so ([If the key is lost](../SECURITY.md#if-the-key-is-lost)).
