#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="$ROOT_DIR/release-dist"
APK_DIR="$ROOT_DIR/app/build/outputs/apk"
rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR"

if [[ ! -d "$APK_DIR" ]]; then
  echo "ERROR: No APKs found at $APK_DIR" >&2
  exit 1
fi

find "$APK_DIR" -name "*.apk" -type f -exec cp {} "$OUT_DIR/" \;
cp "$ROOT_DIR/LICENSE" "$OUT_DIR/LICENSE"
cp "$ROOT_DIR/docs/LICENSES.md" "$OUT_DIR/LICENSES.md"
cp "$ROOT_DIR/docs/FEATURE_MATRIX.md" "$OUT_DIR/FEATURE_MATRIX.md"
cp "$ROOT_DIR/README.md" "$OUT_DIR/README.md"

pushd "$OUT_DIR" >/dev/null
sha256sum *.apk > SHA256SUMS.txt
cat > RELEASE_METADATA.txt <<EOF
App: MXDosBox-X
Upstream DOSBox-X Reference: dosbox-x-v2026.12.01
SDL2 Reference: release-2.32.2
Build Date (UTC): $(date -u +%Y-%m-%dT%H:%M:%SZ)
Git Commit: $(git -C "$ROOT_DIR" rev-parse HEAD 2>/dev/null || echo "uncommitted")
Signing: Read exclusively from environment/CI secrets; unsigned when absent.
EOF
zip -r "MXDosBox-X-release.zip" . -x "MXDosBox-X-release.zip"
popd >/dev/null

echo "==> Release package created at $OUT_DIR/MXDosBox-X-release.zip"
ls -lh "$OUT_DIR"
