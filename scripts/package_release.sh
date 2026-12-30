#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="$ROOT_DIR/release-dist"
APK_DIR="$ROOT_DIR/app/build/outputs/apk"
LOG_DIR="$ROOT_DIR/build-logs"
rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR"

if [[ ! -d "$APK_DIR" ]]; then
  echo "ERROR: No APKs found at $APK_DIR" >&2
  exit 1
fi

VERSION_NAME="$(python3 - "$ROOT_DIR/app/build.gradle.kts" <<'PY'
import re
import sys

with open(sys.argv[1], "r", encoding="utf-8") as f:
    text = f.read()
m = re.search(r'versionName\s*=\s*"([^"]+)"', text)
print(m.group(1) if m else "0.0.0")
PY
)"

SIGNING_MODE="unknown"
if [[ -f "$LOG_DIR/release-signing-mode.txt" ]]; then
  SIGNING_MODE="$(tr -d '[:space:]' < "$LOG_DIR/release-signing-mode.txt")"
fi

classify_abi() {
  local base_name="$1"
  if [[ "$base_name" == *"arm64-v8a"* ]]; then
    echo "arm64-v8a"
  elif [[ "$base_name" == *"armeabi-v7a"* ]]; then
    echo "armeabi-v7a"
  elif [[ "$base_name" == *"x86_64"* ]]; then
    echo "x86_64"
  elif [[ "$base_name" == *"x86"* ]]; then
    echo "x86"
  else
    echo "universal"
  fi
}

shopt -s nullglob
for variant in debug release; do
  variant_src="$APK_DIR/$variant"
  if [[ ! -d "$variant_src" ]]; then
    continue
  fi
  apks=("$variant_src"/*.apk)
  if [[ ${#apks[@]} -eq 0 ]]; then
    continue
  fi

  variant_out="$OUT_DIR/$variant"
  mkdir -p "$variant_out"
  for apk in "${apks[@]}"; do
    base_name="$(basename "$apk")"
    abi="$(classify_abi "$base_name")"
    dest_name="MXDosBox-X-${VERSION_NAME}-${abi}-${variant}.apk"
    cp "$apk" "$variant_out/$dest_name"
  done

  pushd "$variant_out" >/dev/null
  sha256sum *.apk > SHA256SUMS.txt
  popd >/dev/null

  zip_name="MXDosBox-X-${VERSION_NAME}-${variant}.zip"
  pushd "$OUT_DIR" >/dev/null
  (
    cp "$ROOT_DIR/LICENSE" "$variant_out/LICENSE"
    cp "$ROOT_DIR/docs/LICENSES.md" "$variant_out/LICENSES.md"
    cp "$ROOT_DIR/docs/FEATURE_MATRIX.md" "$variant_out/FEATURE_MATRIX.md"
    cp "$ROOT_DIR/README.md" "$variant_out/README.md"
    cd "$variant_out"
    zip -r "$OUT_DIR/$zip_name" .
  )
  popd >/dev/null
  echo "==> Packaged $variant APKs into $variant_out and $OUT_DIR/$zip_name"
done
shopt -u nullglob

cp "$ROOT_DIR/LICENSE" "$OUT_DIR/LICENSE"
cp "$ROOT_DIR/docs/LICENSES.md" "$OUT_DIR/LICENSES.md"
cp "$ROOT_DIR/docs/FEATURE_MATRIX.md" "$OUT_DIR/FEATURE_MATRIX.md"
cp "$ROOT_DIR/README.md" "$OUT_DIR/README.md"

cat > "$OUT_DIR/RELEASE_METADATA.txt" <<EOF
App: MXDosBox-X
Version: $VERSION_NAME
ABIs: arm64-v8a, armeabi-v7a, x86_64, x86, universal
Upstream DOSBox-X Reference: dosbox-x-v2026.12.01
SDL2 Reference: release-2.32.2
Build Date (UTC): $(date -u +%Y-%m-%dT%H:%M:%SZ)
Git Commit: $(git -C "$ROOT_DIR" rev-parse HEAD 2>/dev/null || echo "uncommitted")
Release Signing Mode: $SIGNING_MODE
EOF

echo "$VERSION_NAME" > "$OUT_DIR/VERSION.txt"
echo "$SIGNING_MODE" > "$OUT_DIR/RELEASE_SIGNING_MODE.txt"

pushd "$OUT_DIR" >/dev/null
{
  [[ -f debug/SHA256SUMS.txt ]] && sed 's|  |  debug/|' debug/SHA256SUMS.txt || true
  [[ -f release/SHA256SUMS.txt ]] && sed 's|  |  release/|' release/SHA256SUMS.txt || true
} > SHA256SUMS.txt
popd >/dev/null

echo "==> Release distribution ready at $OUT_DIR"
find "$OUT_DIR" -maxdepth 2 -type f | sort
