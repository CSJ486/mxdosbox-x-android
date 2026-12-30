#!/usr/bin/env bash
set -euo pipefail

TASK="${1:-assembleDebug}"
ABIS="${ABIS:-arm64-v8a armeabi-v7a x86_64 x86}"
SKIP_NATIVE="${SKIP_NATIVE:-0}"
CI_ADHOC_RELEASE_SIGNING="${CI_ADHOC_RELEASE_SIGNING:-false}"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LOG_DIR="$ROOT_DIR/build-logs"
mkdir -p "$LOG_DIR"

TEMP_FILES=()
cleanup() {
  for f in "${TEMP_FILES[@]}"; do
    if [[ -n "$f" && -f "$f" ]]; then
      rm -f "$f"
    fi
  done
}
trap cleanup EXIT

case "$TASK" in
  assembleDebug|assembleRelease) ;;
  *)
    echo "ERROR: Invalid Gradle task '$TASK'. Use assembleDebug or assembleRelease." >&2
    exit 1
    ;;
esac

write_summary() {
  local title="$1"
  local logfile="$2"
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" && -f "$logfile" ]]; then
    {
      echo "### $title"
      echo '```text'
      local matched
      matched="$(grep -n -E '(ERROR:|error:|fatal error:|undefined reference|undefined symbol|ld\.lld:|FAILURE:|What went wrong|Caused by:|Execution failed)' "$logfile" | tail -n 40 || true)"
      if [[ -n "$matched" ]]; then
        printf '%s\n' "$matched"
      fi
      echo "--- tail ---"
      tail -n 30 "$logfile" || true
      echo '```'
    } >> "$GITHUB_STEP_SUMMARY" || true
  fi
}

if [[ "$SKIP_NATIVE" != "1" ]]; then
  for abi in $ABIS; do
    echo "==> Building native libraries for $abi"
    if ! bash "$ROOT_DIR/scripts/build_dosboxx_android.sh" "$abi" 2>&1 | tee "$LOG_DIR/native-${abi}.log"; then
      echo "=== Native build failed for $abi; last 80 lines of $LOG_DIR/native-${abi}.log ===" >&2
      tail -n 80 "$LOG_DIR/native-${abi}.log" >&2 || true
      write_summary "Native build failed (\`$abi\`)" "$LOG_DIR/native-${abi}.log"
      exit 1
    fi
  done
else
  echo "==> SKIP_NATIVE=1; using pre-staged native libraries under app/src/main/jniLibs"
fi

for abi in $ABIS; do
  for lib in libSDL2.so libdosbox-x.so libmxdosbox_jni.so; do
    if [[ ! -s "$ROOT_DIR/app/src/main/jniLibs/$abi/$lib" ]]; then
      echo "ERROR: Missing native library $lib for declared ABI $abi." >&2
      exit 1
    fi
  done
done

if [[ "$TASK" == "assembleDebug" ]]; then
  if [[ ! -f "$ROOT_DIR/debug.keystore" && -f "$ROOT_DIR/debug.keystore.base64" ]]; then
    echo "==> Restoring debug.keystore from debug.keystore.base64"
    base64 -d "$ROOT_DIR/debug.keystore.base64" > "$ROOT_DIR/debug.keystore"
  fi

  if [[ ! -f "$ROOT_DIR/debug.keystore" ]]; then
    if ! command -v keytool >/dev/null 2>&1; then
      echo "ERROR: debug.keystore is missing and keytool was not found in PATH." >&2
      exit 1
    fi
    echo "==> Generating debug.keystore for debugConfig"
    keytool -genkeypair \
      -keystore "$ROOT_DIR/debug.keystore" \
      -storepass android \
      -alias androiddebugkey \
      -keypass android \
      -keyalg RSA \
      -keysize 2048 \
      -validity 10000 \
      -dname "CN=Android Debug,O=Android,C=US"
  fi
fi

if [[ "$TASK" == "assembleRelease" ]]; then
  RESOLVED_KS="${KEYSTORE_PATH:-$ROOT_DIR/my-upload-key.jks}"
  if [[ ! -f "$RESOLVED_KS" && -n "${ANDROID_KEYSTORE_BASE64:-}" ]]; then
    TMP_KS="$(mktemp "${TMPDIR:-/tmp}/mxdosbox-upload-XXXXXX.jks")"
    rm -f "$TMP_KS"
    printf '%s' "$ANDROID_KEYSTORE_BASE64" | base64 -d > "$TMP_KS"
    TEMP_FILES+=("$TMP_KS")
    export KEYSTORE_PATH="$TMP_KS"
    RESOLVED_KS="$TMP_KS"
    echo "==> Decoded release keystore from ANDROID_KEYSTORE_BASE64"
  fi

  if [[ -f "$RESOLVED_KS" && -n "${STORE_PASSWORD:-}" && -n "${KEY_PASSWORD:-}" ]]; then
    export KEYSTORE_PATH="$RESOLVED_KS"
    echo "==> Using configured release upload keystore"
    echo "production" > "$LOG_DIR/release-signing-mode.txt"
  elif [[ "$CI_ADHOC_RELEASE_SIGNING" == "true" ]]; then
    if ! command -v keytool >/dev/null 2>&1; then
      echo "ERROR: Release signing keystore is missing and keytool was not found in PATH." >&2
      exit 1
    fi
    TMP_KS="$(mktemp "${TMPDIR:-/tmp}/mxdosbox-ci-release-XXXXXX.jks")"
    rm -f "$TMP_KS"
    TEMP_FILES+=("$TMP_KS")
    if command -v openssl >/dev/null 2>&1; then
      RAND_PASS="$(openssl rand -hex 16)"
    else
      RAND_PASS="$(python3 -c 'import secrets; print(secrets.token_hex(16))')"
    fi
    echo "==> No release keystore secrets configured; generating temporary ad-hoc CI keystore (alias: upload)"
    keytool -genkeypair \
      -keystore "$TMP_KS" \
      -storepass "$RAND_PASS" \
      -alias upload \
      -keypass "$RAND_PASS" \
      -keyalg RSA \
      -keysize 2048 \
      -validity 3650 \
      -dname "CN=MXDosBox-X CI Release,O=MXDosBox-X,C=US"
    export KEYSTORE_PATH="$TMP_KS"
    export STORE_PASSWORD="$RAND_PASS"
    export KEY_PASSWORD="$RAND_PASS"
    echo "adhoc-ci" > "$LOG_DIR/release-signing-mode.txt"
  else
    echo "ERROR: Release signing credentials missing. Provide KEYSTORE_PATH/ANDROID_KEYSTORE_BASE64, STORE_PASSWORD, and KEY_PASSWORD (or set CI_ADHOC_RELEASE_SIGNING=true)." >&2
    exit 1
  fi
fi

echo "==> Running Gradle task :app:$TASK"
if ! "$ROOT_DIR/gradlew" ":app:$TASK" --stacktrace 2>&1 | tee "$LOG_DIR/gradle-${TASK}.log"; then
  echo "=== Gradle :app:$TASK failed; last 80 lines of $LOG_DIR/gradle-${TASK}.log ===" >&2
  tail -n 80 "$LOG_DIR/gradle-${TASK}.log" >&2 || true
  write_summary "Gradle \`:app:$TASK\` failed" "$LOG_DIR/gradle-${TASK}.log"
  exit 1
fi
echo "==> Build finished: :app:$TASK"
