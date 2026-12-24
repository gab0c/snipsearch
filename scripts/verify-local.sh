#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

for tool in unzip readelf python3; do
    if ! command -v "$tool" >/dev/null; then
        echo "Missing $tool. See docs/development.md for build prerequisites." >&2
        exit 1
    fi
done

scripts/with-android-env.sh ./gradlew --dependency-verification strict help testDebugUnitTest lintRelease assembleRelease assembleDebug assembleDebugAndroidTest
scripts/check-elf-alignment.sh app/build/outputs/apk/release/*.apk
scripts/check-release-isolation.sh --expect-test-apk app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk app/build/outputs/apk/release/*.apk app/build/outputs/apk/debug/*.apk
scripts/with-android-env.sh scripts/check-apk-policy.py --release app/build/outputs/apk/release/*.apk --debug app/build/outputs/apk/debug/*.apk
python3 -m unittest discover -s scripts -v -p 'test_*.py'
