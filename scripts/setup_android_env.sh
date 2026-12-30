#!/usr/bin/env bash
set -euo pipefail

# Pinned target toolchain for MXDosBox-X native Android build
PINNED_COMPILE_SDK="platforms;android-37.0"
PINNED_BUILD_TOOLS="build-tools;37.0.0"
PINNED_NDK_VERSION="${PINNED_NDK_VERSION:-25.2.9519653}"

echo "==> MXDosBox-X Android environment check"

for cmd in java git curl; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "ERROR: Required tool '$cmd' not found in PATH." >&2
    exit 1
  fi
done

echo "Java version:"
java -version 2>&1
if command -v javac >/dev/null 2>&1; then
  javac -version 2>&1
fi

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "$SDK_ROOT" && -d "/usr/local/lib/android/sdk" ]]; then
  SDK_ROOT="/usr/local/lib/android/sdk"
fi
if [[ -z "$SDK_ROOT" ]]; then
  echo "ERROR: ANDROID_SDK_ROOT (or ANDROID_HOME) must be set." >&2
  exit 1
fi
export ANDROID_SDK_ROOT="$SDK_ROOT"
export ANDROID_HOME="$SDK_ROOT"
echo "ANDROID_SDK_ROOT=$SDK_ROOT"

SDKMANAGER=""
if [[ -x "$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" ]]; then
  SDKMANAGER="$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"
elif command -v sdkmanager >/dev/null 2>&1; then
  SDKMANAGER="$(command -v sdkmanager)"
else
  SDKMANAGER="$(find "$SDK_ROOT/cmdline-tools" "$SDK_ROOT/tools" -maxdepth 3 -name sdkmanager -type f -perm -u+x 2>/dev/null | sort -V | tail -n 1 || true)"
fi

if [[ -n "$SDKMANAGER" ]]; then
  echo "Using sdkmanager: $SDKMANAGER"
  if [[ ! -d "$SDK_ROOT/platforms/android-37.0" ]]; then
    echo "Installing $PINNED_COMPILE_SDK ..."
    yes | "$SDKMANAGER" --licenses >/dev/null || true
    "$SDKMANAGER" "$PINNED_COMPILE_SDK"
  fi
  if [[ ! -d "$SDK_ROOT/build-tools/37.0.0" ]]; then
    echo "Installing $PINNED_BUILD_TOOLS ..."
    "$SDKMANAGER" "$PINNED_BUILD_TOOLS"
  fi
  if [[ ! -d "$SDK_ROOT/ndk/$PINNED_NDK_VERSION" ]]; then
    echo "Installing ndk;$PINNED_NDK_VERSION ..."
    "$SDKMANAGER" "ndk;$PINNED_NDK_VERSION"
  fi
else
  echo "WARNING: sdkmanager not found; verifying pre-installed components only." >&2
fi

NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-$SDK_ROOT/ndk/$PINNED_NDK_VERSION}}"
if [[ ! -d "$NDK_HOME" ]]; then
  echo "ERROR: Pinned NDK $PINNED_NDK_VERSION not found at: $NDK_HOME" >&2
  exit 1
fi

if [[ -f "$NDK_HOME/source.properties" ]]; then
  ACTUAL_REV="$(grep '^Pkg.Revision' "$NDK_HOME/source.properties" | cut -d= -f2 | tr -d '[:space:]')"
  echo "Detected NDK revision: $ACTUAL_REV"
  if [[ "$ACTUAL_REV" != "$PINNED_NDK_VERSION" ]]; then
    echo "ERROR: NDK mismatch. Expected $PINNED_NDK_VERSION, found $ACTUAL_REV." >&2
    exit 1
  fi
fi

TOOLCHAIN="$NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64"
if [[ -x "$TOOLCHAIN/bin/clang" ]]; then
  "$TOOLCHAIN/bin/clang" --version | head -n 1
fi
if [[ -x "$TOOLCHAIN/bin/ld.lld" ]]; then
  "$TOOLCHAIN/bin/ld.lld" --version | head -n 1
fi

if [[ -x "./gradlew" ]]; then
  ./gradlew --version | head -n 5
fi

echo "==> Environment verification complete."
