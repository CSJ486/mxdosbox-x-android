#!/usr/bin/env bash
set -euo pipefail

ABI="${1:-arm64-v8a}"
API_LEVEL="${API_LEVEL:-23}"
DOSBOXX_TAG="${DOSBOXX_TAG:-dosbox-x-v2026.12.01}"
SDL2_TAG="${SDL2_TAG:-release-2.32.2}"
PINNED_NDK_VERSION="${PINNED_NDK_VERSION:-25.2.9519653}"

case "$ABI" in
  arm64-v8a)
    TRIPLE="aarch64-linux-android"
    HOST_TRIPLE="aarch64-linux-android"
    ;;
  armeabi-v7a)
    TRIPLE="armv7a-linux-androideabi"
    HOST_TRIPLE="arm-linux-androideabi"
    ;;
  *)
    echo "ERROR: Unsupported ABI '$ABI'. Supported: arm64-v8a, armeabi-v7a" >&2
    exit 1
    ;;
esac

NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-${ANDROID_SDK_ROOT:-}/ndk/$PINNED_NDK_VERSION}}"
if [[ ! -d "$NDK_HOME" ]]; then
  echo "ERROR: NDK not found at '$NDK_HOME'. Set ANDROID_NDK_HOME or run scripts/setup_android_env.sh." >&2
  exit 1
fi

for tool in git cmake autoconf automake libtoolize pkg-config make; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERROR: Required native build tool '$tool' not found." >&2
    exit 1
  fi
done

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TOOLCHAIN="$NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64"
if [[ ! -d "$TOOLCHAIN" ]]; then
  echo "ERROR: NDK LLVM toolchain directory missing: $TOOLCHAIN" >&2
  exit 1
fi

export CC="$TOOLCHAIN/bin/${TRIPLE}${API_LEVEL}-clang"
export CXX="$TOOLCHAIN/bin/${TRIPLE}${API_LEVEL}-clang++"
export AR="$TOOLCHAIN/bin/llvm-ar"
export RANLIB="$TOOLCHAIN/bin/llvm-ranlib"
export STRIP="$TOOLCHAIN/bin/llvm-strip"
export SYSROOT="$TOOLCHAIN/sysroot"

if [[ ! -x "$CC" || ! -x "$CXX" ]]; then
  echo "ERROR: Clang compilers not executable for ${TRIPLE}${API_LEVEL}." >&2
  exit 1
fi

WORK_ROOT="$ROOT_DIR/build-native/$ABI"
PREFIX="$WORK_ROOT"
JNI_OUT="$ROOT_DIR/app/src/main/jniLibs/$ABI"
SDL2_SRC="$ROOT_DIR/native/sdl2/src"
DOSBOXX_SRC="$ROOT_DIR/native/dosbox-x/src"

mkdir -p "$PREFIX" "$JNI_OUT" "$ROOT_DIR/native/sdl2" "$ROOT_DIR/native/dosbox-x"

echo "==> Building SDL2 ($SDL2_TAG) for $ABI (API $API_LEVEL)"
if [[ ! -d "$SDL2_SRC/.git" ]]; then
  git clone --depth 1 --branch "$SDL2_TAG" https://github.com/libsdl-org/SDL.git "$SDL2_SRC"
fi

SDL2_BUILD="$WORK_ROOT/sdl2-build"
rm -rf "$SDL2_BUILD"
cmake -S "$SDL2_SRC" -B "$SDL2_BUILD" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK_HOME/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$ABI" \
  -DANDROID_PLATFORM="android-$API_LEVEL" \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_INSTALL_PREFIX="$PREFIX" \
  -DSDL_SHARED=ON \
  -DSDL_STATIC=OFF \
  -DSDL_TEST=OFF
cmake --build "$SDL2_BUILD" --parallel
cmake --install "$SDL2_BUILD"

echo "==> Preparing DOSBox-X ($DOSBOXX_TAG) for $ABI"
if [[ ! -d "$DOSBOXX_SRC/.git" ]]; then
  git clone --depth 1 --branch "$DOSBOXX_TAG" https://github.com/joncampbell123/dosbox-x.git "$DOSBOXX_SRC"
fi

DOSBOXX_REV="$(git -C "$DOSBOXX_SRC" rev-parse HEAD)"
echo "Upstream DOSBox-X commit: $DOSBOXX_REV"

DOSBOXX_BUILD="$WORK_ROOT/dosbox-x-build"
rm -rf "$DOSBOXX_BUILD"
mkdir -p "$DOSBOXX_BUILD"

pushd "$DOSBOXX_SRC" >/dev/null
if [[ ! -x "./configure" && -x "./autogen.sh" ]]; then
  ./autogen.sh
fi
popd >/dev/null

# Explicitly disable desktop/optional dependencies not bundled in Android APK:
# OpenGL (desktop GL), FluidSynth, MT-32, X11, Wayland, libslirp/libpcap (opt-in networking), printer
pushd "$DOSBOXX_BUILD" >/dev/null
PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig" \
CPPFLAGS="-I$PREFIX/include -I$PREFIX/include/SDL2 -D__ANDROID__" \
LDFLAGS="-L$PREFIX/lib -llog -landroid" \
"$DOSBOXX_SRC/configure" \
  --host="$HOST_TRIPLE" \
  --prefix="$PREFIX" \
  --with-sysroot="$SYSROOT" \
  --enable-sdl2 \
  --with-sdl2-prefix="$PREFIX" \
  --disable-opengl \
  --disable-fluidsynth \
  --disable-mt32 \
  --disable-x11 \
  --disable-slirp \
  --disable-printer \
  --disable-debug \
  --enable-core-inline

make -j"$(nproc)"
echo "NOTE: Upstream Autotools produces an executable by default unless Android shared-library"
echo "      patch 0001-android-entry-and-paths.patch is applied and linked as libdosbox-x.so."
popd >/dev/null

if [[ ! -f "$PREFIX/lib/libdosbox-x.so" ]]; then
  echo "ERROR: $PREFIX/lib/libdosbox-x.so was not produced. Verify Android patch 0001-android-entry-and-paths.patch." >&2
  exit 1
fi

echo "==> Building JNI bridge (libmxdosbox_jni.so) for $ABI"
JNI_BUILD="$WORK_ROOT/jni-build"
rm -rf "$JNI_BUILD"
cmake -S "$ROOT_DIR/app/src/main/native/android-jni" -B "$JNI_BUILD" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK_HOME/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$ABI" \
  -DANDROID_PLATFORM="android-$API_LEVEL" \
  -DCMAKE_BUILD_TYPE=Release \
  -DPREBUILT_ROOT="$PREFIX" \
  -DSDL2_INCLUDE_DIR="$PREFIX/include/SDL2"
cmake --build "$JNI_BUILD" --parallel

for so in "$PREFIX/lib/libSDL2.so" "$PREFIX/lib/libdosbox-x.so" "$JNI_BUILD/libmxdosbox_jni.so"; do
  if [[ ! -f "$so" ]]; then
    echo "ERROR: Expected shared object missing: $so" >&2
    exit 1
  fi
  "$TOOLCHAIN/bin/llvm-readelf" -h "$so" | grep -q "ELF" || {
    echo "ERROR: Invalid ELF file: $so" >&2
    exit 1
  }
  cp "$so" "$JNI_OUT/"
done

echo "==> Validated native artifacts copied to $JNI_OUT"
ls -lh "$JNI_OUT"
