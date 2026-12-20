#!/bin/bash
# Regenerate the release asset without a network download or Gradle.
set -euo pipefail
cd "$(dirname "$0")"
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-"$HOME/Android/Sdk"}}
platform=${ANDROID_JAR:-"$sdk/platforms/android-36/android.jar"}
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
javac --release 8 -Xlint:-options -cp "$platform" -d "$out" ./*.java
"${D8:-$sdk/build-tools/36.0.0/d8}" --min-api 30 --lib "$platform" --output "$out" \
    "$out"/org/waydroid/helper/*.class
cp "$out/classes.dex" ../versions/2026.12.20.1/xtprofiles.dex
