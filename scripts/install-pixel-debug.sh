#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
source scripts/with-android-env.sh
# -d selects the single USB transport even when emulators are running.
pixel=$(adb -d get-serialno) || {
    echo "Connect and authorize one USB device. See docs/development.md." >&2
    exit 1
}
product=$(adb -s "$pixel" shell getprop ro.product.device | tr -d '\r')
if [[ "$product" != cheetah ]]; then
    echo "Expected a Pixel 7 Pro (cheetah), found $product." >&2
    exit 1
fi
sdk=$(adb -s "$pixel" shell getprop ro.build.version.sdk | tr -d '\r')
case "$sdk" in
    36|37) ;;
    *) echo "Expected Android API 36 or 37, found $sdk." >&2; exit 1 ;;
esac

./gradlew --dependency-verification strict assembleDebug
adb -s "$pixel" install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
