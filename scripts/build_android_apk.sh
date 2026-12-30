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

for abi in $ABIS; do
  echo "==> Building native libraries for $abi"
  if ! bash "$ROOT_DIR/scripts/build_dosboxx_android.sh" "$abi" 2>&1 | tee "$LOG_DIR/native-${abi}.log"; then
    echo "=== Native build failed for $abi; last 80 lines of $LOG_DIR/native-${abi}.log ===" >&2
    tail -n 80 "$LOG_DIR/native-${abi}.log" >&2 || true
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

echo "==> Running Gradle task :app:$TASK"
if ! "$ROOT_DIR/gradlew" ":app:$TASK" --stacktrace 2>&1 | tee "$LOG_DIR/gradle-${TASK}.log"; then
  echo "=== Gradle :app:$TASK failed; last 80 lines of $LOG_DIR/gradle-${TASK}.log ===" >&2
  tail -n 80 "$LOG_DIR/gradle-${TASK}.log" >&2 || true
  exit 1
fi
echo "==> Build finished: :app:$TASK"
