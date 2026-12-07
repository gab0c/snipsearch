#!/usr/bin/env bash
# Build the unsigned release APKs twice from clean clones in two different directories
# and fail unless every APK is byte-for-byte identical.
# Usage: scripts/check-reproducible-release.sh [revision]   (default: HEAD)
# Set KEEP_BUILDS=1 to keep both clones for diffing after a mismatch.
set -euo pipefail

cd "$(dirname "$0")/.."
rev=$(git rev-parse --verify "${1:-HEAD}^{commit}")
repo=$(pwd)

work=$(mktemp -d)
if [[ "${KEEP_BUILDS:-0}" == 1 ]]; then
    echo "Keeping both builds under $work"
else
    trap 'rm -rf "$work"' EXIT
fi

# Different names and depths catch absolute or checkout-relative paths leaking into the APKs.
dirs=("$work/a/snipsearch" "$work/second-build/nested/checkout")

for dir in "${dirs[@]}"; do
    # A clone holds only committed files: no build/, local.properties or untracked inputs.
    git clone --quiet --no-checkout "$repo" "$dir"
    git -C "$dir" checkout --quiet --detach "$rev"
    echo "Building $rev in $dir"
    # The build cache would hand the second build the first build's outputs.
    (cd "$dir" && "$repo/scripts/with-android-env.sh" ./gradlew --quiet \
        --dependency-verification strict --no-build-cache assembleRelease)
done

sums=()
for dir in "${dirs[@]}"; do
    out="$dir/app/build/outputs/apk/release"
    sums+=("$(cd "$out" && sha256sum -- *-release-unsigned.apk)")
done
echo "${sums[0]}"

if [[ "${sums[0]}" != "${sums[1]}" ]]; then
    echo "Release APKs differ between the two builds:" >&2
    diff <(echo "${sums[0]}") <(echo "${sums[1]}") >&2 || true
    echo "Rerun with KEEP_BUILDS=1 and compare the APKs with diffoscope or unzip." >&2
    exit 1
fi
echo "Both builds produced identical unsigned release APKs."
