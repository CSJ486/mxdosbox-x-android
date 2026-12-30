#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK_DIR="$ROOT_DIR/app/build/outputs/apk"
DECLARED_ABIS="${ABIS:-arm64-v8a armeabi-v7a x86_64 x86}"
VARIANT_FILTER="${1:-all}"

if [[ ! -d "$APK_DIR" ]]; then
  echo "ERROR: APK output directory not found: $APK_DIR" >&2
  exit 1
fi

case "$VARIANT_FILTER" in
  all)
    mapfile -t APKS < <(find "$APK_DIR" -name "*.apk" -type f | sort)
    ;;
  debug|release)
    mapfile -t APKS < <(find "$APK_DIR/$VARIANT_FILTER" -name "*.apk" -type f 2>/dev/null | sort)
    ;;
  *)
    echo "ERROR: Invalid variant filter '$VARIANT_FILTER'. Use all, debug, or release." >&2
    exit 1
    ;;
esac

if [[ ${#APKS[@]} -eq 0 ]]; then
  echo "ERROR: No APK files found under $APK_DIR (filter: $VARIANT_FILTER)" >&2
  exit 1
fi

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
AAPT="$(find "$SDK_ROOT/build-tools" -name aapt2 -o -name aapt 2>/dev/null | sort -V | tail -n 1 || true)"

detect_apk_abis() {
  local base_name="$1"
  # Check x86_64 before x86 so x86_64 does not falsely match x86.
  if [[ "$base_name" == *"arm64-v8a"* ]]; then
    echo "arm64-v8a"
  elif [[ "$base_name" == *"armeabi-v7a"* ]]; then
    echo "armeabi-v7a"
  elif [[ "$base_name" == *"x86_64"* ]]; then
    echo "x86_64"
  elif [[ "$base_name" == *"x86"* ]]; then
    echo "x86"
  else
    echo "$DECLARED_ABIS"
  fi
}

for apk in "${APKS[@]}"; do
  base_name="$(basename "$apk")"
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

  EXPECTED_ABIS="$(detect_apk_abis "$base_name")"
  APK_LISTING="$(unzip -l "$apk")"
  for abi in $EXPECTED_ABIS; do
    for lib in libSDL2.so libdosbox-x.so libmxdosbox_jni.so; do
      if ! grep -Fq "lib/$abi/$lib" <<<"$APK_LISTING"; then
        echo "ERROR: APK '$base_name' missing expected native library lib/$abi/$lib" >&2
        exit 1
      fi
    done
  done
  echo "PASS: $base_name (verified ABIs: $EXPECTED_ABIS)"
done

# Ensure each present variant contains all requested split + universal APKs.
for variant in debug release; do
  if [[ "$VARIANT_FILTER" != "all" && "$VARIANT_FILTER" != "$variant" ]]; then
    continue
  fi
  if [[ -d "$APK_DIR/$variant" ]]; then
    variant_apks="$(find "$APK_DIR/$variant" -name "*.apk" -type f)"
    if [[ -n "$variant_apks" ]]; then
      for expected in $DECLARED_ABIS universal; do
        if ! grep -q -E "(^|/|-)${expected}(-|\.apk$)" <<<"$variant_apks"; then
          echo "ERROR: Variant '$variant' is missing expected '${expected}' APK under $APK_DIR/$variant" >&2
          exit 1
        fi
      done
      echo "PASS: Variant '$variant' contains all split + universal APKs ($DECLARED_ABIS universal)"
    fi
  fi
done

echo "==> All APKs validated."
