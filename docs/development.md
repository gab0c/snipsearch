# Developing SnipSearch

## Set up a Linux workstation

Install a full JDK 21 (CI uses Temurin), Bash, `unzip`, GNU binutils for `readelf`, and `python3`. Set `JAVA_HOME` to the JDK directory. Use the Gradle wrapper included in the checkout.

Open the repository root in Android Studio and select JDK 21 as the Gradle JDK. In SDK Manager, install Android SDK Command-line Tools and Platform-Tools. Set `ANDROID_HOME` to the SDK location shown in Studio. For a command-line build, install the following packages and review the SDK licenses when prompted.

```bash
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
sdkmanager 'platforms;android-37.0' 'build-tools;36.0.0' 'build-tools;37.0.0' 'platform-tools'
```

The app compiles against API 37 and supports devices running API 36 or 37. The current Android Gradle plugin uses Build-Tools 36.0.0. The APK verification command below uses 37.0.0.

For project-specific state, set `GRADLE_USER_HOME` (dependency cache), `ANDROID_USER_HOME` (including the debug keystore), and `ANDROID_AVD_HOME` (virtual devices) to directories outside the checkout. Launch Studio from the same environment as the shell so IDE and command-line builds use the same debug key. Keep desktop launchers, SDK paths, caches, APKs, and signing material local.

For non-interactive shells, keep the workstation’s shell exports in `${XDG_CONFIG_HOME:-$HOME/.config}/snipsearch/android-env`. Run commands as `scripts/with-android-env.sh ./gradlew assembleDebug` or `scripts/with-android-env.sh adb devices -l`. The launcher sources that user-owned Bash file when present and otherwise inherits the shell environment. The local verification script uses the launcher automatically.

## Verify a change

```bash
./scripts/verify-local.sh
```

This runs strict Gradle dependency verification, unit and security regression tests, release lint, unsigned release assembly, debug and instrumentation APK assembly, ELF 16 KB alignment checks, APK release/debug isolation checks ([check-release-isolation.sh](../scripts/check-release-isolation.sh)), a check of the APKs' permissions, exported components, native libraries and dependencies ([check-apk-policy.py](../scripts/check-apk-policy.py)), and Python host tests (`scripts/test_*.py`). These host checks run without an emulator or phone. CI runs the same checks in parallel jobs with JVM settings of its own; this script runs them in one Gradle build with the settings in `gradle.properties`, which suits a workstation with little RAM. When you add a check to one, add it to the other. See the [CI workflow](../.github/workflows/ci.yml), [text-test-suite.md](text-test-suite.md), and the [dependency-update instructions](../AGENTS.md) when changing version pins.

## Check that release builds are reproducible

Anyone must be able to rebuild a release tag and get the same unsigned APKs, which `apksigcopier compare` checks against the signed release. To check a commit:

```bash
scripts/check-reproducible-release.sh             # HEAD
scripts/check-reproducible-release.sh <revision>
```

The script clones the revision into two new directories at different paths and runs `assembleRelease` in each, with strict dependency verification and without the Gradle build cache. It prints the SHA-256 of each unsigned APK and fails if any APK differs between the two builds. Only committed files are built, so commit a change before checking it. Expect two full release builds.

The [reproducible build workflow](../.github/workflows/reproducible-build.yml) runs the same script after every merge to `main`, weekly, and in [release.yml](../.github/workflows/release.yml) before the APKs are signed. In a release it also checks that the APKs about to be signed match both clean builds. It does not run on pull requests.

If the APKs differ, rerun with `KEEP_BUILDS=1` to keep both clones, then compare a pair of APKs with `diffoscope`, or unzip both and diff the entries. Typical causes are timestamps, absolute paths, and unordered file lists in generated code, resources or assets.

## Test on the GrapheneOS test phones

Two physical GrapheneOS phones on Android 17 (API 37) serve as run and debug targets. They exercise the arm64 OCR runtime, assistant gestures, Vanadium WebView, and GrapheneOS Network permission on the devices users carry.

| Phone | Codename | Role |
| --- | --- | --- |
| Pixel 7 Pro | `cheetah` | Primary target. The only phone that matches the committed text-suite baseline, so run the standard text gate and baseline updates here. |
| Pixel 6 Pro | `raven` | Second target, for compatibility checks, manual scenarios, and a second agent while the Pixel 7 Pro is busy. Its text-suite results are diagnostic only. |

### Connect and deploy

1. In the phone's Settings, tap **About phone → Build number** seven times, then enable **System → Developer options → USB debugging**. On a dedicated test phone, also enable **Disable adb authorization timeout** so the workstation key does not expire after seven days without a connection. Unlock the phone before plugging in a USB data cable. If the USB-C port policy restricts data, use a mode that permits connections while unlocked and reconnect. Approve this workstation's RSA fingerprint on the phone and tick **Always allow from this computer**.
2. Run `scripts/with-android-env.sh adb devices -l`. Look for `model:Pixel_7_Pro`, `device:cheetah` or `model:Pixel_6_Pro`, `device:raven`, with state `device`. For `unauthorized`, unlock the phone and acknowledge the prompt. For an empty list, check the cable, USB port, and USB-C policy. Each phone needs its own data-capable cable and port, or a powered hub. A charge-only cable leaves the phone absent from `lsusb` as well as from `adb`. For `no permissions`, check the workstation's Android udev rules.
3. In Android Studio, select the phone in the run-target menu and Run or Debug the **app** configuration. For a shell deployment, run the following from the checkout. The helper checks the codename (Pixel 7 Pro or Pixel 6 Pro) and API level, builds the arm64 debug APK, and installs it over a matching debug build. With one USB phone attached it selects that phone. With both attached, pass the target's serial (from `adb devices -l`) or set `ANDROID_SERIAL`, otherwise the helper lists the phones and stops. Running emulators can stay connected.

```bash
./scripts/install-pixel-debug.sh            # one USB phone attached
./scripts/install-pixel-debug.sh <serial>   # several phones attached
```

Reuse the same workstation debug key for updates. If Android reports `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, check which key signed the installed app before proceeding. For a confirmed debug-key mismatch on either dedicated test phone, follow the standing reinstall authorization in AGENTS.md. Uninstalling SnipSearch erases its settings and stored credentials.

Open SnipSearch. In **Settings → Apps → Default apps → Digital assistant app**, select SnipSearch and enable **Use screen and app data**. For gesture navigation, search Settings for **Swipe to invoke assistant** and enable it. In the Quick Settings tile editor, tap the plus on **SnipSearch** under Utilities. A newly added tile may appear on the second page. Repeat the deploy command after a code change. The assistant selection and tile normally carry over.

For automation, the same setup is available over adb. Target the phone explicitly, because both may be attached:

```bash
serial=PHONE_SERIAL  # from adb devices -l
adb_phone() { scripts/with-android-env.sh adb -s "$serial" shell "$@"; }
adb_phone cmd role add-role-holder android.app.role.ASSISTANT com.snipsearch
for key in assist_structure_enabled assist_screenshot_enabled assist_touch_gesture_enabled; do
  adb_phone settings put secure "$key" 1
done
adb_phone settings get secure voice_interaction_service  # com.snipsearch/.assistant.SnipVoiceInteractionService
```

If the screenshot and structure settings are `0`, SnipSearch shows how to turn on screen access instead of the overlay.

### Share the phones between agents

In T3, each agent opens a phone with `device_list` and `device_open` and drives it through the returned agent-device command. Several agents can work at once, one per phone. A phone is claimed by the first agent-device `open` of a session, not by `device_open`. `device_open` returns a command even when another agent holds the phone and does not report the holder. A second agent's `open` on a held phone fails at once with `DEVICE_IN_USE` and names the holding session. To queue for it, run the same `open` with `--wait <ms>`. The command blocks, printing `Waiting for <phone>: held by session …`, and claims the phone as soon as the holder runs `close`. A budget of `--wait 120000` works. agent-device 0.21.41 rejects `300000` as invalid. Do not pipe a waiting `open` into `head`, which ends the wait early. Redirect its output to a file instead.

Release a phone with the bound command's `close` as soon as device work ends, so queued agents can proceed. To avoid waiting, pick a free phone that meets the check. For example, use the Pixel 6 Pro for a manual scenario while another agent runs the text gate on the Pixel 7 Pro.

### Keep a dedicated test phone reachable

The GrapheneOS default, **Charging-only when locked**, lets an established USB connection continue when the screen locks. If the cable disconnects, unlock the phone before reconnecting. For unattended reconnection on a dedicated test phone, search Settings for **USB-C port** and choose **On**. This permits new USB data connections while locked. USB debugging still requires a trusted workstation key. See [GrapheneOS USB port controls](https://grapheneos.org/features#usb-c-port-and-pogo-pins-control).

### If USB keeps disconnecting

On Linux, repeated Pixel disconnects or device descriptor timeouts in `journalctl -k` indicate a USB transport problem. Try a known-good data cable and a direct workstation port. To keep using the physical phone over a trusted Wi-Fi network, enable **Wireless debugging** in the phone's Developer options. Choose **Pair device using pairing code**, then use **Pair Devices Using Wi-Fi** in Android Studio and enter the code there. Select the paired Pixel as the run target. The shell helper uses USB. Turn off wireless debugging when finished.

### Smoke test on a phone

- Open Files or a page with harmless sample text in Vanadium. Swipe inward from a bottom corner in gesture navigation, or long-press Home in three-button navigation. Verify the overlay opens and stays local until you act.
- Wait for OCR, select a word, drag the handles across a line, and adjust a crop. Check highlight alignment after scrolling. Dismiss the overlay and invoke it from the Quick Settings tile on a different screen. Check that the previous selection is gone.
- In SnipSearch's app permissions, temporarily turn off **Network**. Reopen the overlay and confirm local text selection works. Explicitly search the sample text and check the external browser handoff. Restore the original permission afterward.
- Invoke SnipSearch over a known protected screen with sample content. Verify the protected-screen notice appears and the overlay closes.

For a test report, record the commit, Pixel model, GrapheneOS build, API level, navigation mode, and which checks passed. Use synthetic content and omit device serials and personal screen data.

### Run the text regression and benchmark suite

To run the on-device PP-OCRv6 Tiny text, gesture, QR/barcode, entity, and performance suite against the committed Pixel 7 Pro baseline, run the following on the Pixel 7 Pro. With both phones attached, add `--serial <serial>` for the Pixel 7 Pro, because the runner refuses an ambiguous target:

```bash
scripts/with-android-env.sh python3 scripts/run-text-suite.py run \
  --profile standard \
  --compare docs/benchmarks/text-suite/baselines/pixel-7-pro-arm64.json \
  --policy docs/benchmarks/text-suite/policy.json
```

Keep the Pixel display awake (`interactiveVerified=True`) while timed trials execute so background throttling does not invalidate latency gates, and reuse the workstation debug keystore that signed the installed debug build when available. See [text-test-suite.md](text-test-suite.md) for profiles, paired A/B comparisons, and baseline calibration rules.

### Try on-device translation

Open SnipSearch's Settings, then **On-device translation**, and download a language, or translate a screen **On device** and tap **Download** in the language bar. Every build type offers the same catalog; packs live in the app's no-backup storage, so reinstalling over an existing build keeps them, and uninstalling deletes them. The overlay starts with the provider used last, otherwise **On device** when its catalog includes the saved target. The menus include languages you can download even if another pack is already installed. It logs one timing line per submission under the `SnipTranslate` tag, with sentence and block counts but no text; downloads log under `SnipPacks`.

When Mozilla ships new models, regenerate the catalog and review the diff:

```bash
python3 scripts/build-translation-catalog.py           # rewrites translation/packs/PackCatalogData.kt
python3 scripts/build-translation-catalog.py --check   # fails if the committed catalog is out of date
```

A changed catalog needs its files on the mirror too. `--mirror DIR` downloads every catalogued file into `DIR`, verified, under its mirror name. When the catalog only adds files, upload the new ones to the current release. When a file changes, upload everything to a new `translation-models-N` release and bump the tag in `PackCatalog.kt`, so older APKs keep finding the files they pin.

Regenerate the weightless graphs in `app/src/main/assets/translation/graphs/` with `scripts/build-marian-graphs.py` (needs `onnx`) when the graph code changes, and the tokenizer test fixture with `scripts/make-sentencepiece-fixture.py`.

## Supplemental emulator testing

Use emulation for a second API level, reproducible fixtures, or development while the Pixel is unavailable. Install Android Emulator in SDK Manager. On an x86_64 Linux desktop, use Device Manager to create a Pixel virtual device with the Android 17 (API 37) x86_64 system image. Use an Android 16 image to check the minimum supported version. Start the virtual device and select it as the run target in Studio.

On Fedora, run `emulator -accel-check` before troubleshooting a failed boot. If KVM is unavailable, check that CPU virtualization is enabled in firmware (AMD SVM or Intel VT-x), that the matching KVM kernel module is loaded, and that your account has read/write access to `/dev/kvm`. A firmware change takes effect after reboot.

For a smoke test, choose SnipSearch as the default digital assistant, open a screen with selectable text, and invoke the overlay with a bottom-corner swipe in gesture navigation or a Home long-press in three-button navigation. Try selecting text and adjusting a crop. Add the SnipSearch Quick Settings tile and open the overlay from the tile as well.

## Send a test APK to a GrapheneOS phone

Send the `dogfood` build, not the debug build. GrapheneOS disables the JIT, and ART only verifies a debuggable app, so a debug build runs interpreted and the whole app stutters. The `dogfood` build runs the minified release code, is not debuggable, and is signed with the workstation debug keystore, so it installs over a debug build and keeps its settings. Keep debug builds for the debugger, instrumentation, and the text suite.

Build from the revision under test and verify the APK before sharing it.

```bash
source scripts/with-android-env.sh   # SDK path and the workstation debug keystore
./gradlew --dependency-verification strict assembleDogfood
apk=app/build/outputs/apk/dogfood/app-arm64-v8a-dogfood.apk
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify "$apk"
git rev-parse HEAD
sha256sum "$apk"
```

Send the APK as a file attachment with the commit ID, SHA-256, and the behavior to check on the phone. In T3 Code, a chat attachment transfers the file to the mobile client. A desktop workspace path can be inaccessible from the phone.

For subsequent test builds, keep using the same debug keystore so Android can install updates over the previous build. Debug, dogfood, and release builds all use `com.snipsearch`; debug and dogfood share the debug key, and release builds use a different one. Local release builds produce unsigned APKs. The protected release workflow signs and publishes releases; the maintainer follows the [release runbook](releasing.md).

## Record the README demo GIF

`docs/media/demo.gif` is a single looping capture (`360×828`, rendered at `width="280"` in `README.md`, ~12 s total) showing SnipSearch on a physical Pixel test phone.

### Prepare the phone

1. Build and install the `dogfood` APK (see above) rather than `debug`, so overlay and sheet animations run at compiled speed.
2. Confirm SnipSearch is the active digital assistant with screenshot and structure access enabled, and download **Japanese** in **Settings → On-device translation**.
3. Clear notifications and avoid screens with personal data or location banners. Enable **Developer options → Show taps** (or overlay a touch dot in post) so taps and drags are visible at README width.

### Scenes and captions

Record clean public pages for four short clips (all shown on a `1080×2340` portrait screen):

1. **Select text → search** — bottom-corner swipe over a MoMA *Physichromie 21* article, drag-select a phrase, tap **Search**, and show the results sheet.
2. **Circle an image → copy or search** — lasso the artwork on the same page, tap **Copy**, then **Search** with Google Lens.
3. **QR codes, decoded on-device** — open the overlay over Wikipedia’s QR code article and tap the decoded link chip.
4. **Translate on-device** — open the overlay over [Japanese Wikipedia’s Mount Fuji article](https://ja.wikipedia.org/wiki/富士山), wait for recognition, tap **On device** (**Detect** → English), and hold on the translated result long enough to read without zooming.

Capture raw MP4 takes with `adb shell screenrecord` (or `agent-device` recording). For reproducible swipe, drag, and lasso paths, scripted touch events can be played through Android’s built-in `hid` virtual touchscreen command over `adb`. Keep raw takes, `ffmpeg`, and caption fonts in a local cache outside the repository (such as `~/.cache/snipsearch-readme-demo/`).

### Cut, caption, and encode

Use `ffmpeg` to normalize takes to constant frame rate (`fps=30`), scale with `lanczos` to `360×780`, trim idle waits, concatenate the segments, and add a 48 px dark caption bar (`#111827`, total `360×828`) with centered white 18 px text (`Inter SemiBold`):

```bash
ffmpeg -y -hide_banner -loglevel error \
  -i take1.mp4 -i take2.mp4 \
  -filter_complex "
    ... trim & concat at 360x780 ...
    [cat]pad=360:828:0:0:color=0x111827,
    drawtext=fontfile=$FONT:textfile=caption.txt:fontsize=18:fontcolor=white:x=(w-tw)/2:y=794:enable='between(t,0,3.5)',
    fps=20,split[a][b];
    [a]palettegen=max_colors=256:stats_mode=full[p];
    [b][p]paletteuse=dither=bayer:bayer_scale=4:diff_mode=rectangle[out]
  " \
  -map '[out]' -loop 0 docs/media/demo.gif
```

When updating or appending a single scene without re-recording earlier clips, you can keep the existing GIF’s frames and global palette, encode only the new segment with its own `palettegen`/`paletteuse`, attach that palette as a local color table on the appended frames, and tune frame delays (e.g., 40–50 ms) to stay at or under 12 seconds.

Before committing `docs/media/demo.gif`, check that `loop` is `0`, total duration is ~12 seconds, file size is reasonable for GitHub, and key frames remain legible when scaled down to `280` px wide. Update the `alt` text and instructions in `README.md` to match any scene changes.
