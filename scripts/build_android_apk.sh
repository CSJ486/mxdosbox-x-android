#!/usr/bin/env bash
set -euo pipefail

TASK="${1:-assembleDebug}"
ABIS="${ABIS:-arm64-v8a armeabi-v7a}"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LOG_DIR="$ROOT_DIR/build-logs"
mkdir -p "$LOG_DIR"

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

for abi in $ABIS; do
  echo "==> Building native libraries for $abi"
  if ! bash "$ROOT_DIR/scripts/build_dosboxx_android.sh" "$abi" 2>&1 | tee "$LOG_DIR/native-${abi}.log"; then
    echo "=== Native build failed for $abi; last 80 lines of $LOG_DIR/native-${abi}.log ===" >&2
    tail -n 80 "$LOG_DIR/native-${abi}.log" >&2 || true
    write_summary "Native build failed (\`$abi\`)" "$LOG_DIR/native-${abi}.log"
    exit 1
  fi
  for lib in libSDL2.so libdosbox-x.so libmxdosbox_jni.so; do
    if [[ ! -s "$ROOT_DIR/app/src/main/jniLibs/$abi/$lib" ]]; then
      echo "ERROR: Missing native library $lib for declared ABI $abi." >&2
      exit 1
    fi
  done
done

if [[ ! -f "$ROOT_DIR/debug.keystore" && -f "$ROOT_DIR/debug.keystore.base64" ]]; then
  echo "==> Restoring debug.keystore from debug.keystore.base64"
  base64 -d "$ROOT_DIR/debug.keystore.base64" > "$ROOT_DIR/debug.keystore"
fi

if [[ "$TASK" == "assembleDebug" && ! -f "$ROOT_DIR/debug.keystore" ]]; then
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

echo "==> Running Gradle task :app:$TASK"
if ! "$ROOT_DIR/gradlew" ":app:$TASK" --stacktrace 2>&1 | tee "$LOG_DIR/gradle-${TASK}.log"; then
  echo "=== Gradle :app:$TASK failed; last 80 lines of $LOG_DIR/gradle-${TASK}.log ===" >&2
  tail -n 80 "$LOG_DIR/gradle-${TASK}.log" >&2 || true
  write_summary "Gradle \`:app:$TASK\` failed" "$LOG_DIR/gradle-${TASK}.log"
  exit 1
fi
echo "==> Build finished: :app:$TASK"
