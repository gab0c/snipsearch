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

This runs strict Gradle dependency verification, unit and security regression tests, release lint, unsigned release assembly, debug and instrumentation APK assembly, ELF 16 KB alignment checks, APK release/debug isolation checks ([check-release-isolation.sh](../scripts/check-release-isolation.sh)), and Python host text-suite tests (`scripts/test_*.py`). These host checks run without an emulator or phone. See the [CI workflow](../.github/workflows/ci.yml), [text-test-suite.md](text-test-suite.md), and the [dependency-update instructions](../AGENTS.md) when changing version pins.

## Test on the GrapheneOS Pixel 7 Pro

Use the physical Pixel 7 Pro as the primary run and debug target. It exercises the arm64 OCR runtime, assistant gestures, Vanadium WebView, and GrapheneOS Network permission on the device users carry.

### Connect and deploy

1. In the phone's Settings, tap **About phone → Build number** seven times, then enable **System → Developer options → USB debugging**. Unlock the phone before plugging in a USB data cable. If the USB-C port policy restricts data, use a mode that permits connections while unlocked and reconnect. Approve this workstation's RSA fingerprint on the phone.
2. Run `scripts/with-android-env.sh adb devices -l`. Look for `model:Pixel_7_Pro`, `device:cheetah`, and state `device`. For `unauthorized`, unlock the phone and acknowledge the prompt. For an empty list, check the cable, USB port, and USB-C policy. For `no permissions`, check the workstation's Android udev rules.
3. In Android Studio, select **Pixel 7 Pro** in the run-target menu and Run or Debug the **app** configuration. For a shell deployment, run the following from the checkout. The helper selects the single USB device, checks the Pixel 7 Pro codename and API level, builds the arm64 debug APK, and installs it over a matching debug build. Running emulators can stay connected.

```bash
./scripts/install-pixel-debug.sh
```

Reuse the same workstation debug key for updates. If Android reports `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, check which key signed the installed app before proceeding. For a confirmed debug-key mismatch on the dedicated test Pixel, follow the standing reinstall authorization in AGENTS.md. Uninstalling SnipSearch erases its settings and stored credentials.

Open SnipSearch. In **Settings → Apps → Default apps → Digital assistant app**, select SnipSearch and enable **Use screen and app data**. For gesture navigation, search Settings for **Swipe to invoke assistant** and enable it. In the Quick Settings tile editor, tap the plus on **SnipSearch** under Utilities. A newly added tile may appear on the second page. Repeat the deploy command after a code change. The assistant selection and tile normally carry over.

### Keep a dedicated test phone reachable

The GrapheneOS default, **Charging-only when locked**, lets an established USB connection continue when the screen locks. If the cable disconnects, unlock the phone before reconnecting. For unattended reconnection on a dedicated test phone, search Settings for **USB-C port** and choose **On**. This permits new USB data connections while locked. USB debugging still requires a trusted workstation key. See [GrapheneOS USB port controls](https://grapheneos.org/features#usb-c-port-and-pogo-pins-control).

### If USB keeps disconnecting

On Linux, repeated Pixel disconnects or device descriptor timeouts in `journalctl -k` indicate a USB transport problem. Try a known-good data cable and a direct workstation port. To keep using the physical phone over a trusted Wi-Fi network, enable **Wireless debugging** in the phone's Developer options. Choose **Pair device using pairing code**, then use **Pair Devices Using Wi-Fi** in Android Studio and enter the code there. Select the paired Pixel as the run target. The shell helper uses USB. Turn off wireless debugging when finished.

### Smoke test on the Pixel

- Open Files or a page with harmless sample text in Vanadium. Swipe inward from a bottom corner in gesture navigation, or long-press Home in three-button navigation. Verify the overlay opens and stays local until you act.
- Wait for OCR, select a word, drag the handles across a line, and adjust a crop. Check highlight alignment after scrolling. Dismiss the overlay and invoke it from the Quick Settings tile on a different screen. Check that the previous selection is gone.
- In SnipSearch's app permissions, temporarily turn off **Network**. Reopen the overlay and confirm local text selection works. Explicitly search the sample text and check the external browser handoff. Restore the original permission afterward.
- Invoke SnipSearch over a known protected screen with sample content. Verify the protected-screen notice appears and the overlay closes.

For a test report, record the commit, Pixel model, GrapheneOS build, API level, navigation mode, and which checks passed. Use synthetic content and omit device serials and personal screen data.

### Run the text regression and benchmark suite

To run the on-device PP-OCRv6 Tiny text, gesture, QR/barcode, entity, and performance suite against the committed Pixel 7 Pro baseline:

```bash
scripts/with-android-env.sh python3 scripts/run-text-suite.py run \
  --profile standard \
  --compare docs/benchmarks/text-suite/baselines/pixel-7-pro-arm64.json \
  --policy docs/benchmarks/text-suite/policy.json
```

Keep the Pixel display awake (`interactiveVerified=True`) while timed trials execute so background throttling does not invalidate latency gates, and reuse the workstation debug keystore that signed the installed debug build when available. See [text-test-suite.md](text-test-suite.md) for profiles, paired A/B comparisons, and baseline calibration rules.

## Supplemental emulator testing

Use emulation for a second API level, reproducible fixtures, or development while the Pixel is unavailable. Install Android Emulator in SDK Manager. On an x86_64 Linux desktop, use Device Manager to create a Pixel virtual device with the Android 17 (API 37) x86_64 system image. Use an Android 16 image to check the minimum supported version. Start the virtual device and select it as the run target in Studio.

On Fedora, run `emulator -accel-check` before troubleshooting a failed boot. If KVM is unavailable, check that CPU virtualization is enabled in firmware (AMD SVM or Intel VT-x), that the matching KVM kernel module is loaded, and that your account has read/write access to `/dev/kvm`. A firmware change takes effect after reboot.

For a smoke test, choose SnipSearch as the default digital assistant, open a screen with selectable text, and invoke the overlay with a bottom-corner swipe in gesture navigation or a Home long-press in three-button navigation. Try selecting text and adjusting a crop. Add the SnipSearch Quick Settings tile and open the overlay from the tile as well.

## Send a debug APK for GrapheneOS testing

Build from the revision under test and verify the universal APK before sharing it.

```bash
./gradlew --dependency-verification strict assembleDebug
apk=app/build/outputs/apk/debug/app-universal-debug.apk
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify "$apk"
git rev-parse HEAD
sha256sum "$apk"
```

Send the APK as a file attachment with the commit ID, SHA-256, and the behavior to check on the phone. In T3 Code, a chat attachment transfers the file to the mobile client. A desktop workspace path can be inaccessible from the phone.

For subsequent test builds, keep using the same debug keystore so Android can install updates over the previous build. Debug and release builds both use `com.snipsearch` and have different signing keys. Local release builds produce unsigned APKs. The protected release workflow handles release signing.
