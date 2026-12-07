#!/usr/bin/env bash
# Build the arm64 debug APK and install it on one physical test phone.
# Usage: scripts/install-pixel-debug.sh [serial]
# With several phones attached, pass the serial or set ANDROID_SERIAL.
set -euo pipefail

cd "$(dirname "$0")/.."
source scripts/with-android-env.sh

pixel=${1:-${ANDROID_SERIAL:-}}
if [[ -z "$pixel" ]]; then
    # -d selects the single USB transport even when emulators are running.
    pixel=$(adb -d get-serialno 2>/dev/null) || {
        echo "Connect and authorize a USB test phone, or pass its serial when several are attached:" >&2
        adb devices -l | awk 'NR > 1 && /usb:/' >&2
        echo "See docs/development.md." >&2
        exit 1
    }
fi
if [[ "$(adb -s "$pixel" get-state 2>/dev/null)" != device ]]; then
    echo "Device $pixel is not connected and authorized. Check adb devices -l." >&2
    exit 1
fi

product=$(adb -s "$pixel" shell getprop ro.product.device | tr -d '\r')
case "$product" in
    cheetah) model="Pixel 7 Pro" ;;
    raven) model="Pixel 6 Pro" ;;
    *) echo "Expected a Pixel 7 Pro (cheetah) or Pixel 6 Pro (raven), found $product." >&2; exit 1 ;;
esac
sdk=$(adb -s "$pixel" shell getprop ro.build.version.sdk | tr -d '\r')
case "$sdk" in
    36|37) ;;
    *) echo "Expected Android API 36 or 37, found $sdk." >&2; exit 1 ;;
esac

./gradlew --dependency-verification strict assembleDebug
echo "Installing on $model (API $sdk)."
adb -s "$pixel" install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
