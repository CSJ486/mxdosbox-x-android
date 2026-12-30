#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK_DIR="$ROOT_DIR/app/build/outputs/apk"
DECLARED_ABIS="${ABIS:-arm64-v8a armeabi-v7a}"

if [[ ! -d "$APK_DIR" ]]; then
  echo "ERROR: APK output directory not found: $APK_DIR" >&2
  exit 1
fi

mapfile -t APKS < <(find "$APK_DIR" -name "*.apk" -type f | sort)
if [[ ${#APKS[@]} -eq 0 ]]; then
  echo "ERROR: No APK files found under $APK_DIR" >&2
  exit 1
fi

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
AAPT="$(find "$SDK_ROOT/build-tools" -name aapt2 -o -name aapt 2>/dev/null | sort -V | tail -n 1 || true)"

for apk in "${APKS[@]}"; do
  echo "==> Validating APK: $apk"
  if [[ ! -s "$apk" ]]; then
    echo "ERROR: APK is empty: $apk" >&2
    exit 1
  fi

  unzip -t "$apk" >/dev/null || {
    echo "ERROR: APK archive integrity check failed: $apk" >&2
    exit 1
  }

  if [[ -n "$AAPT" ]]; then
    echo "Manifest badging ($AAPT):"
    "$AAPT" dump badging "$apk" | grep -E '^(package:|sdkVersion:|targetSdkVersion:|native-code:)' || true
  else
    echo "WARNING: aapt/aapt2 not found; skipping manifest badging dump." >&2
  fi

  APK_LISTING="$(unzip -l "$apk")"
  for abi in $DECLARED_ABIS; do
    for lib in libSDL2.so libdosbox-x.so libmxdosbox_jni.so; do
      if ! grep -Fq "lib/$abi/$lib" <<<"$APK_LISTING"; then
        echo "ERROR: APK missing declared native library lib/$abi/$lib" >&2
        exit 1
      fi
    done
  done
  echo "PASS: $apk"
done

echo "==> All APKs validated."
