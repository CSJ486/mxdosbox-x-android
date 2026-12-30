#!/usr/bin/env bash
set -euo pipefail

ABI="${1:-arm64-v8a}"
API_LEVEL="${API_LEVEL:-24}"
DOSBOXX_TAG="${DOSBOXX_TAG:-dosbox-x-v2026.12.01}"
SDL2_TAG="${SDL2_TAG:-release-2.32.2}"
ZLIB_TAG="${ZLIB_TAG:-v1.3.1}"
LIBPNG_TAG="${LIBPNG_TAG:-v1.6.44}"
PINNED_NDK_VERSION="${PINNED_NDK_VERSION:-25.2.9519653}"

case "$ABI" in
  arm64-v8a)
    TRIPLE="aarch64-linux-android"
    HOST_TRIPLE="aarch64-linux-android"
    ;;
  armeabi-v7a)
    TRIPLE="armv7a-linux-androideabi"
    # DOSBox-X configure.ac maps bare arm* to ARMV8LE (64-bit); armv7a* maps to ARMV7LE.
    HOST_TRIPLE="armv7a-linux-androideabi"
    ;;
  x86_64)
    TRIPLE="x86_64-linux-android"
    HOST_TRIPLE="x86_64-linux-android"
    ;;
  x86)
    TRIPLE="i686-linux-android"
    HOST_TRIPLE="i686-linux-android"
    ;;
  *)
    echo "ERROR: Unsupported ABI '$ABI'. Supported: arm64-v8a, armeabi-v7a, x86_64, x86" >&2
    exit 1
    ;;
esac

NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-${ANDROID_SDK_ROOT:-}/ndk/$PINNED_NDK_VERSION}}"
if [[ ! -d "$NDK_HOME" ]]; then
  echo "ERROR: NDK not found at '$NDK_HOME'. Set ANDROID_NDK_HOME or run scripts/setup_android_env.sh." >&2
  exit 1
fi

for tool in git cmake autoconf automake libtoolize pkg-config make python3; do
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
export OBJCXX="$CXX"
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
ZLIB_SRC="$ROOT_DIR/native/zlib/src"
LIBPNG_SRC="$ROOT_DIR/native/libpng/src"
DOSBOXX_SRC="$ROOT_DIR/native/dosbox-x/src"

mkdir -p "$PREFIX" "$JNI_OUT" \
  "$ROOT_DIR/native/sdl2" "$ROOT_DIR/native/zlib" "$ROOT_DIR/native/libpng" "$ROOT_DIR/native/dosbox-x"

echo "==> Building SDL2 ($SDL2_TAG) for $ABI (API $API_LEVEL)"
if [[ ! -d "$SDL2_SRC/.git" ]]; then
  git clone --depth 1 --branch "$SDL2_TAG" https://github.com/libsdl-org/SDL.git "$SDL2_SRC"
fi

# Always start from a clean upstream SDL2 checkout before applying Android JNI safety patch.
git -C "$SDL2_SRC" checkout -- .

echo "==> Patching SDL2 src/core/android/SDL_android.c so JNI_OnLoad clears missing-class exceptions"
python3 - "$SDL2_SRC/src/core/android/SDL_android.c" <<'PY'
import sys

path = sys.argv[1]
with open(path, "r", encoding="utf-8", errors="replace") as f:
    src = f.read()

if "MXDOSBOX_SDL_JNI_EXCEPTION_CLEAR" in src:
    sys.exit(0)

old = """static void register_methods(JNIEnv *env, const char *classname, JNINativeMethod *methods, int nb)
{
    jclass clazz = (*env)->FindClass(env, classname);
    if (!clazz || (*env)->RegisterNatives(env, clazz, methods, nb) < 0) {
        __android_log_print(ANDROID_LOG_ERROR, "SDL", "Failed to register methods of %s", classname);
        return;
    }
}"""

new = """static void register_methods(JNIEnv *env, const char *classname, JNINativeMethod *methods, int nb)
{
    /* MXDOSBOX_SDL_JNI_EXCEPTION_CLEAR: prevent ART CheckJNI SIGABRT when SDL Java host classes are absent. */
    jclass clazz = (*env)->FindClass(env, classname);
    if (!clazz) {
        (*env)->ExceptionClear(env);
        __android_log_print(ANDROID_LOG_WARN, "SDL", "Optional SDL Java class '%s' not found; skipping registration.", classname);
        return;
    }
    if ((*env)->RegisterNatives(env, clazz, methods, nb) < 0) {
        (*env)->ExceptionClear(env);
        __android_log_print(ANDROID_LOG_ERROR, "SDL", "Failed to register methods of %s", classname);
    }
    (*env)->DeleteLocalRef(env, clazz);
}"""

if old not in src:
    raise RuntimeError("Could not locate register_methods() in SDL_android.c")

src = src.replace(old, new, 1)
with open(path, "w", encoding="utf-8") as f:
    f.write(src)
print("Patched SDL_android.c register_methods() successfully.")
PY

SDL2_BUILD="$WORK_ROOT/sdl2-build"
rm -rf "$SDL2_BUILD"
cmake -S "$SDL2_SRC" -B "$SDL2_BUILD" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK_HOME/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$ABI" \
  -DANDROID_PLATFORM="android-$API_LEVEL" \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_INSTALL_PREFIX="$PREFIX" \
  -DCMAKE_SHARED_LINKER_FLAGS="-Wl,-z,max-page-size=16384 -Wl,--exclude-libs,libc++_static.a -Wl,--exclude-libs,libc++abi.a" \
  -DSDL_SHARED=ON \
  -DSDL_STATIC=OFF \
  -DSDL_TEST=OFF
cmake --build "$SDL2_BUILD" --parallel
cmake --install "$SDL2_BUILD"

# Remove -lSDL2main / -Dmain=SDL_main from installed sdl2.pc because JNI launches
# dosbox_x_android_main() directly after SDL_SetMainReady(), and -lSDL2main breaks
# Autoconf AC_CHECK_LIB link probes with undefined reference to SDL_main.
if [[ -f "$PREFIX/lib/pkgconfig/sdl2.pc" ]]; then
  python3 - "$PREFIX/lib/pkgconfig/sdl2.pc" <<'PY'
import sys
path = sys.argv[1]
with open(path, "r", encoding="utf-8") as f:
    text = f.read()
for token in ("-lSDL2main", "-Dmain=SDL_main"):
    text = text.replace(f" {token}", "").replace(token, "")
with open(path, "w", encoding="utf-8") as f:
    f.write(text)
PY
  echo "Normalized $PREFIX/lib/pkgconfig/sdl2.pc:"
  cat "$PREFIX/lib/pkgconfig/sdl2.pc"
fi

echo "==> Building zlib ($ZLIB_TAG) static PIC for $ABI (API $API_LEVEL)"
if [[ ! -d "$ZLIB_SRC/.git" ]]; then
  git clone --depth 1 --branch "$ZLIB_TAG" https://github.com/madler/zlib.git "$ZLIB_SRC"
fi
ZLIB_BUILD="$WORK_ROOT/zlib-build"
rm -rf "$ZLIB_BUILD"
cmake -S "$ZLIB_SRC" -B "$ZLIB_BUILD" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK_HOME/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$ABI" \
  -DANDROID_PLATFORM="android-$API_LEVEL" \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
  -DCMAKE_INSTALL_PREFIX="$PREFIX" \
  -DBUILD_SHARED_LIBS=OFF \
  -DZLIB_BUILD_EXAMPLES=OFF
cmake --build "$ZLIB_BUILD" --parallel
cmake --install "$ZLIB_BUILD"
# Keep only static PIC libz.a in $PREFIX/lib so no unbundled libz.so is needed at runtime.
rm -f "$PREFIX/lib/libz.so"*

echo "==> Building libpng ($LIBPNG_TAG) static PIC for $ABI (API $API_LEVEL)"
if [[ ! -d "$LIBPNG_SRC/.git" ]]; then
  git clone --depth 1 --branch "$LIBPNG_TAG" https://github.com/glennrp/libpng.git "$LIBPNG_SRC"
fi
LIBPNG_BUILD="$WORK_ROOT/libpng-build"
rm -rf "$LIBPNG_BUILD"
cmake -S "$LIBPNG_SRC" -B "$LIBPNG_BUILD" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK_HOME/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$ABI" \
  -DANDROID_PLATFORM="android-$API_LEVEL" \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
  -DCMAKE_INSTALL_PREFIX="$PREFIX" \
  -DPNG_SHARED=OFF \
  -DPNG_STATIC=ON \
  -DPNG_TESTS=OFF \
  -DPNG_EXECUTABLES=OFF \
  -DZLIB_ROOT="$PREFIX" \
  -DZLIB_INCLUDE_DIR="$PREFIX/include" \
  -DZLIB_LIBRARY="$PREFIX/lib/libz.a"
cmake --build "$LIBPNG_BUILD" --parallel
cmake --install "$LIBPNG_BUILD"
if [[ ! -e "$PREFIX/lib/libpng.a" && -f "$PREFIX/lib/libpng16.a" ]]; then
  ln -sf libpng16.a "$PREFIX/lib/libpng.a"
fi
if [[ ! -f "$PREFIX/include/png.h" || ! -e "$PREFIX/lib/libpng.a" ]]; then
  echo "ERROR: libpng static headers/library missing under $PREFIX" >&2
  exit 1
fi

echo "==> Preparing DOSBox-X ($DOSBOXX_TAG) for $ABI"
if [[ ! -d "$DOSBOXX_SRC/.git" ]]; then
  git clone --depth 1 --branch "$DOSBOXX_TAG" https://github.com/joncampbell123/dosbox-x.git "$DOSBOXX_SRC"
fi

# Always start from a clean upstream checkout before applying Android entry shim.
git -C "$DOSBOXX_SRC" checkout -- .

DOSBOXX_REV="$(git -C "$DOSBOXX_SRC" rev-parse HEAD)"
echo "Upstream DOSBox-X commit: $DOSBOXX_REV"

echo "==> Patching configure.ac for Android Bionic (omit -lrt and direct LPT hardware passthrough)"
python3 - "$DOSBOXX_SRC/configure.ac" <<'PY'
import re
import sys

path = sys.argv[1]
with open(path, "r", encoding="utf-8", errors="replace") as f:
    src = f.read()

if "MXDOSBOX_ANDROID_CONFIGURE_PATCH" in src:
    sys.exit(0)

# 1. Android Bionic has no librt (-lrt). Leaving LIBS="$LIBS -lrt" inside *-*-linux*)
# breaks all subsequent AC_CHECK_LIB / AC_LINK_IFELSE checks (-lz, -lpng, -latomic).
rt_pattern = re.compile(r'^([ \t]*)(LIBS="\$LIBS\s+-lrt"[^\n]*)$', re.MULTILINE)
src, rt_count = rt_pattern.subn(
    r'\1# MXDOSBOX_ANDROID_CONFIGURE_PATCH\n\1case "$host" in\n\1  *-android*) ;;\n\1  *) \2 ;;\n\1esac',
    src,
)
if rt_count == 0:
    raise RuntimeError("Could not locate LIBS=\"$LIBS -lrt\" in configure.ac")

# 2. Android sandbox has no PC parallel port (/dev/parport* / ppdev).
lpt_pattern = re.compile(r'^([ \t]*)(AC_DEFINE\s*\(\s*C_DIRECTLPT\b[^\n]*\))$', re.MULTILINE)
src, lpt_count = lpt_pattern.subn(
    r'\1case "$host" in\n\1  *-android*) ;;\n\1  *) \2 ;;\n\1esac',
    src,
)

with open(path, "w", encoding="utf-8") as f:
    f.write(src)
print(f"Patched configure.ac successfully (rt_guards={rt_count}, directlpt_guards={lpt_count}).")
PY

echo "==> Patching src/dos/cdrom.cpp for Android (disable legacy Linux /dev/cdrom SDL1 ioctl backend)"
python3 - "$DOSBOXX_SRC/src/dos/cdrom.cpp" <<'PY'
import re
import sys

path = sys.argv[1]
with open(path, "r", encoding="utf-8", errors="replace") as f:
    src = f.read()

if "MXDOSBOX_ANDROID_CDROM_PATCH" in src:
    sys.exit(0)

# DOSBox-X configure sets LINUX=1 for aarch64-linux-android, while SDL2 headers define
# __ANDROID__ instead of __LINUX__. Consequently, vs/sdl/src/cdrom/linux/SDL_syscdrom.c
# skips <linux/cdrom.h> and fails on missing struct cdrom_subchnl / CDROM_* ioctls.
# Guarding the Linux CD-ROM branch routes Android cleanly to SDL_CDROM_DUMMY.
cdrom_pattern = re.compile(
    r"(#elif\s+defined\s*\(\s*LINUX\s*\)\s*\n\s*#define\s+SDL_CDROM_LINUX\b)"
)
src, cdrom_count = cdrom_pattern.subn(
    r"/* MXDOSBOX_ANDROID_CDROM_PATCH */\n#elif defined(LINUX) && !defined(__ANDROID__)\n#define SDL_CDROM_LINUX",
    src,
    count=1,
)
if cdrom_count == 0:
    raise RuntimeError("Could not locate #elif defined(LINUX) / SDL_CDROM_LINUX in src/dos/cdrom.cpp")

with open(path, "w", encoding="utf-8") as f:
    f.write(src)
print(f"Patched src/dos/cdrom.cpp successfully (cdrom_guards={cdrom_count}).")
PY

echo "==> Patching RetroWave Linux SPI/GPIO and POSIX serial headers for Android NDK"
python3 - "$DOSBOXX_SRC" <<'PY'
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])

def patch_file(rel: str, fn):
    p = root / rel
    if not p.exists():
        raise RuntimeError(f"Expected upstream file missing: {p}")
    with open(p, "r", encoding="utf-8", errors="replace", newline="") as f:
        text = f.read()
    updated = fn(text)
    if updated != text:
        with open(p, "w", encoding="utf-8", newline="") as f:
            f.write(updated)
        print(f"Patched {rel}")

# 1. Disable Linux spidev / gpiochip backend on Android (Android apps have no GPIO/SPI device access)
patch_file(
    "src/hardware/RetroWaveLib/Platform/Linux_SPI.h",
    lambda t: re.sub(r"^#ifdef __linux\b", "#if defined(__linux) && !defined(__ANDROID__)", t, count=1, flags=re.M),
)
patch_file(
    "src/hardware/RetroWaveLib/Platform/Linux_SPI.c",
    lambda t: re.sub(r"^#ifdef __linux\b", "#if defined(__linux) && !defined(__ANDROID__)", t, count=1, flags=re.M),
)
patch_file(
    "src/hardware/RetroWaveLib/RetroWave_DOSBoX.cpp",
    lambda t: t.replace(
        '} else if (bus == "spi") {\n#if defined (__linux__)',
        '} else if (bus == "spi") {\n#if defined (__linux__) && !defined(__ANDROID__)',
    ),
)

# 2. Ensure <alloca.h> is included in POSIX_SerialPort.h and avoid Linux-specific TCGETS/TCSETS ioctl on Android
def patch_posix_serial_h(t: str) -> str:
    if "<alloca.h>" not in t:
        t = t.replace(
            "#include <stdlib.h>",
            "#include <stdlib.h>\n#if defined(__linux__) || defined(__ANDROID__)\n#include <alloca.h>\n#endif",
            1,
        )
    return t

def patch_posix_serial_c(t: str) -> str:
    t = t.replace("#ifdef __linux__", "#if defined(__linux__) && !defined(__ANDROID__)")
    t = re.sub(
        r"([ \t]*)tio\.c_cflag &= ~CBAUD;",
        r"\1#ifdef CBAUD\n\1tio.c_cflag &= ~CBAUD;\n\1#endif",
        t,
    )
    t = re.sub(
        r"([ \t]*)tio\.c_cflag \|= B2000000;",
        r"\1#ifdef B2000000\n\1tio.c_cflag |= B2000000;\n\1#endif",
        t,
    )
    return t

patch_file("src/hardware/RetroWaveLib/Platform/POSIX_SerialPort.h", patch_posix_serial_h)
patch_file("src/hardware/RetroWaveLib/Platform/POSIX_SerialPort.c", patch_posix_serial_c)

# 2b. Avoid fopen64/ftello64/fseeko64 redefinition in src/misc/savestates.cpp on Android Bionic
patch_file(
    "src/misc/savestates.cpp",
    lambda t: t.replace(
        "#ifdef __APPLE__\n// In darwin and perhaps other BSD variants off_t is a 64 bit value, hence no need for specific 64 bit functions",
        "#if defined(__APPLE__) || defined(__ANDROID__)\n// off_t is 64-bit on Darwin and Android 64-bit; avoid undeclared/conflicting *64 stdio wrappers",
        1,
    ),
)

# 3. Preserve native 64-bit stdio helpers on Android (especially 32-bit armeabi-v7a API 24)
for rel in (
    "src/dos/dos_programs.cpp",
    "src/dos/drive_fat.cpp",
    "src/ints/bios_disk.cpp",
    "src/ints/bios_vhd.cpp",
    "src/ints/qcow2_disk.cpp",
):
    patch_file(
        rel,
        lambda t: t.replace(
            "#if defined(__linux__) && !defined(__GLIBC__)",
            "#if defined(__linux__) && !defined(__GLIBC__) && !defined(__ANDROID__)",
        ),
    )
PY

echo "==> Applying Android shared-library entry & lifecycle bridge to src/gui/sdlmain.cpp"
python3 - "$DOSBOXX_SRC/src/gui/sdlmain.cpp" <<'PY'
import re
import sys

path = sys.argv[1]
with open(path, "r", encoding="utf-8", errors="replace") as f:
    src = f.read()

if "MXDOSBOX_ANDROID_ENTRY_SHIM" in src:
    sys.exit(0)

shim_globals = """
#ifndef MXDOSBOX_ANDROID_ENTRY_SHIM
#define MXDOSBOX_ANDROID_ENTRY_SHIM 1
#ifdef __ANDROID__
#include <atomic>
#include <exception>
#include <android/log.h>
static std::atomic<bool> g_mxdosbox_shutdown_requested{false};
static std::atomic<bool> g_mxdosbox_pause_requested{false};
#endif
#endif
"""

# Place shim includes & atomics right after #include "sdlmain.h" (after _GNU_SOURCE and system headers)
sdlmain_inc = re.search(r'^#include\s+"sdlmain\.h"\s*$', src, re.MULTILINE)
if not sdlmain_inc:
    raise RuntimeError('Could not locate #include "sdlmain.h" in src/gui/sdlmain.cpp')
src = src[:sdlmain_inc.end()] + "\n" + shim_globals + src[sdlmain_inc.end():]

# 1. Inject thread-safe shutdown & pause handling inside GFX_Events()
gfx_pattern = re.compile(r"(void\s+GFX_Events\s*\(\s*(?:void)?\s*\)\s*\{)")
gfx_match = gfx_pattern.search(src)
if not gfx_match:
    raise RuntimeError("Could not locate GFX_Events() definition in src/gui/sdlmain.cpp")

gfx_hook = """
#ifdef __ANDROID__
    if (g_mxdosbox_shutdown_requested.load(std::memory_order_relaxed)) {
        throw(0);
    }
    while (g_mxdosbox_pause_requested.load(std::memory_order_relaxed) &&
           !g_mxdosbox_shutdown_requested.load(std::memory_order_relaxed)) {
        SDL_Event android_ev;
        while (SDL_PollEvent(&android_ev)) {
            if (android_ev.type == SDL_QUIT) {
                g_mxdosbox_shutdown_requested.store(true, std::memory_order_relaxed);
                throw(0);
            }
        }
        SDL_Delay(16);
    }
#endif
"""
src = src[:gfx_match.end()] + gfx_hook + src[gfx_match.end():]

# 2. Do not force SDL_VIDEODRIVER=x11 on Android (SDL2 only ships the Android video driver).
x11_drv_pattern = re.compile(
    r'(#if\s+defined\s*\(\s*LINUX\s*\)\s*\n[ \t]*putenv\s*\(\s*"SDL_VIDEODRIVER=x11"\s*\)\s*;)'
)
src, x11_drv_count = x11_drv_pattern.subn(
    r'#if defined(LINUX) && !defined(__ANDROID__)\n                putenv("SDL_VIDEODRIVER=x11");',
    src,
    count=1,
)
if x11_drv_count == 0:
    raise RuntimeError("Could not locate SDL_VIDEODRIVER=x11 fallback in src/gui/sdlmain.cpp")

# 3. Rename main(int argc, char* argv[]) -> static C++ mxdosbox_x_main_cpp(int argc, char* argv[]).
# Keeping C++ language linkage on the body is mandatory because upstream main() contains
# block-scope C++-linkage forward declarations (GUI_ResetResize, MAPPER_LosingFocus, CALLBACK_Init).
main_pattern = re.compile(
    r"^([ \t]*)int[ \t]+main[ \t]*\([ \t]*int[ \t]+argc[ \t]*,[ \t]*char[ \t]*(?:\*[ \t]*argv\[\]|\*\*[ \t]*argv)[ \t]*\)",
    re.MULTILINE
)
main_match = main_pattern.search(src)
if not main_match:
    raise RuntimeError("Could not locate main(int argc, char* argv[]) in src/gui/sdlmain.cpp")

replacement = f"{main_match.group(1)}static int mxdosbox_x_main_cpp(int argc, char* argv[])"
src = src[:main_match.start()] + replacement + src[main_match.end():]

# 4. Export JNI entry point and lifecycle controls with extern "C" linkage
exports = """
#ifdef __ANDROID__
extern "C" __attribute__((visibility("default"))) int dosbox_x_android_main(int argc, char* argv[]) {
    g_mxdosbox_shutdown_requested.store(false, std::memory_order_relaxed);
    g_mxdosbox_pause_requested.store(false, std::memory_order_relaxed);
    try {
        return mxdosbox_x_main_cpp(argc, argv);
    } catch (int code) {
        __android_log_print(ANDROID_LOG_INFO, "MXDosBoxX", "DOSBox-X exited via integer exception (%d)", code);
        return code;
    } catch (const std::exception& e) {
        __android_log_print(ANDROID_LOG_ERROR, "MXDosBoxX", "DOSBox-X threw exception: %s", e.what());
        return 1;
    } catch (...) {
        __android_log_print(ANDROID_LOG_ERROR, "MXDosBoxX", "DOSBox-X threw unknown exception");
        return 1;
    }
}

extern "C" __attribute__((visibility("default"))) void dosbox_x_android_request_shutdown(void) {
    g_mxdosbox_shutdown_requested.store(true, std::memory_order_relaxed);
    if (SDL_WasInit(SDL_INIT_EVENTS) != 0) {
        SDL_Event ev;
        memset(&ev, 0, sizeof(ev));
        ev.type = SDL_QUIT;
        SDL_PushEvent(&ev);
    }
}

extern "C" __attribute__((visibility("default"))) void dosbox_x_android_set_paused(int paused) {
    g_mxdosbox_pause_requested.store(paused != 0, std::memory_order_relaxed);
    if (SDL_WasInit(SDL_INIT_EVENTS) != 0) {
        SDL_Event ev;
        memset(&ev, 0, sizeof(ev));
        ev.type = SDL_USEREVENT;
        SDL_PushEvent(&ev);
    }
}
#endif
"""

src = src + exports
with open(path, "w", encoding="utf-8") as f:
    f.write(src)
print(f"Patched src/gui/sdlmain.cpp successfully (x11_drv_guards={x11_drv_count}).")
PY

DOSBOXX_BUILD="$WORK_ROOT/dosbox-x-build"
rm -rf "$DOSBOXX_BUILD"
mkdir -p "$DOSBOXX_BUILD"

pushd "$DOSBOXX_SRC" >/dev/null
if [[ -x "./autogen.sh" ]]; then
  ./autogen.sh
fi
popd >/dev/null

# Isolate pkg-config completely from host x86_64 libraries!
export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig"
unset PKG_CONFIG_PATH

echo "==> Verifying cross-link against SDL2, static zlib, and static libpng"
cat > "$DOSBOXX_BUILD/link_probe.c" <<'EOF'
#include <SDL.h>
#include <zlib.h>
#include <png.h>
int main(void) {
    SDL_version v;
    SDL_GetVersion(&v);
    z_stream zs;
    zs.zalloc = Z_NULL;
    zs.zfree = Z_NULL;
    zs.opaque = Z_NULL;
    inflateEnd(&zs);
    return (int)png_access_version_number() & 0;
}
EOF
"$CC" -O2 -fPIC -I"$PREFIX/include" -I"$PREFIX/include/SDL2" -D__ANDROID__ -D_GNU_SOURCE -DSDL_MAIN_HANDLED \
  "$DOSBOXX_BUILD/link_probe.c" -o "$DOSBOXX_BUILD/link_probe" \
  -L"$PREFIX/lib" -lpng -lz -lSDL2 -llog -landroid -lm
rm -f "$DOSBOXX_BUILD/link_probe" "$DOSBOXX_BUILD/link_probe.c"

EXTRA_CONFIGURE_FLAGS=()
if [[ "$ABI" == "x86" ]]; then
  # core_dyn_x86/risc_x86.h clobbers %ebx and emits non-PIC pushl $(label) relocations,
  # which fail in 32-bit x86 Android -fPIC shared libraries. core_dynrec remains enabled.
  EXTRA_CONFIGURE_FLAGS+=(--disable-dynamic-x86)
fi

pushd "$DOSBOXX_BUILD" >/dev/null
if ! CPPFLAGS="-I$PREFIX/include -I$PREFIX/include/SDL2 -D__ANDROID__ -D_GNU_SOURCE -DSDL_MAIN_HANDLED" \
     CFLAGS="-O2 -fPIC -I$PREFIX/include -I$PREFIX/include/SDL2 -D__ANDROID__ -D_GNU_SOURCE -DSDL_MAIN_HANDLED" \
     CXXFLAGS="-O2 -fPIC -I$PREFIX/include -I$PREFIX/include/SDL2 -D__ANDROID__ -D_GNU_SOURCE -DSDL_MAIN_HANDLED" \
     LDFLAGS="-L$PREFIX/lib -static-libstdc++ -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,libc++_static.a -Wl,--exclude-libs,libc++abi.a" \
     LIBS="-lm -ldl -llog -landroid" \
     ac_cv_header_linux_kvm_h=no \
     ac_cv_header_iconv_h=no \
     "$DOSBOXX_SRC/configure" \
       --host="$HOST_TRIPLE" \
       --prefix="$PREFIX" \
       --enable-sdl2 \
       --with-sdl2-prefix="$PREFIX" \
       --disable-opengl \
       --disable-freetype \
       --disable-mt32 \
       --disable-x11 \
       --disable-printer \
       --disable-debug \
       --disable-gamelink \
       --disable-alsa-midi \
       --disable-sdlnet \
       ${EXTRA_CONFIGURE_FLAGS[@]+"${EXTRA_CONFIGURE_FLAGS[@]}"}; then
  echo "=== DOSBox-X configure failed; matching conftest errors in config.log ===" >&2
  grep -n -B2 -A20 -E 'error:|unable to find|cannot find|undefined reference|undefined symbol' config.log | tail -n 120 >&2 || true
  echo "=== Last 60 lines of config.log ===" >&2
  tail -n 60 config.log >&2 || true
  exit 1
fi

echo "==> Configuring src/Makefile to link DOSBox-X core as shared library libdosbox-x.so"
BINARY_NAME="$(python3 - "$DOSBOXX_BUILD/src/Makefile" <<'PY'
import re
import sys

makefile_path = sys.argv[1]
with open(makefile_path, "r", encoding="utf-8") as f:
    text = f.read()

m = re.search(r"^bin_PROGRAMS\s*=\s*(\S+)", text, re.MULTILINE)
if not m:
    raise RuntimeError("Could not find bin_PROGRAMS in src/Makefile")
bin_name = m.group(1).replace("$(EXEEXT)", "")
safe_name = re.sub(r"[^A-Za-z0-9_]", "_", bin_name)

link_var = f"{safe_name}_LINK"
shared_flags = (
    "-shared -Wl,-soname,libdosbox-x.so -static-libstdc++ "
    "-Wl,-z,max-page-size=16384 "
    "-Wl,--exclude-libs,libc++_static.a -Wl,--exclude-libs,libc++abi.a "
    "-Wl,-u,dosbox_x_android_main "
    "-Wl,-u,dosbox_x_android_request_shutdown "
    "-Wl,-u,dosbox_x_android_set_paused"
)

def patch_link_rule(src_text: str, var_name: str) -> str | None:
    pattern = re.compile(
        rf"^({re.escape(var_name)}\s*=\s*[^\n]*\$\(CXXLD\))",
        re.MULTILINE,
    )
    if not pattern.search(src_text):
        return None
    return pattern.sub(rf"\1 {shared_flags}", src_text, count=1)

updated = patch_link_rule(text, link_var) or patch_link_rule(text, "CXXLINK")
if updated is None:
    raise RuntimeError(f"Could not patch {link_var} or CXXLINK with $(CXXLD) in src/Makefile")
text = updated

# Wrap static archive list in --start-group/--end-group to resolve circular
# inter-library dependencies when linking libdosbox-x.so with clang/ld.lld.
ldadd_var = f"$({safe_name}_LDADD)"
target_rule = re.compile(
    rf"^(\t[^\n]*\$\({re.escape(link_var)}\)[^\n]*){re.escape(ldadd_var)}",
    re.MULTILINE,
)
if target_rule.search(text):
    text = target_rule.sub(
        lambda m: f"{m.group(1)}-Wl,--start-group {ldadd_var} -Wl,--end-group",
        text,
        count=1,
    )

with open(makefile_path, "w", encoding="utf-8") as f:
    f.write(text)
print(bin_name)
PY
)"

MAKE_LOG="$WORK_ROOT/dosbox-x-make.log"
if ! make -j"$(nproc)" 2>&1 | tee "$MAKE_LOG"; then
  ERR_SNIPPET="$(grep -n -E '(error:|fatal error:|undefined reference|undefined symbol|ld\.lld:|clang(\+\+)?: error|No rule to make target|Permission denied)' "$MAKE_LOG" | tail -n 60 || true)"
  echo "=== DOSBox-X make failed; matching compiler/linker errors ===" >&2
  printf '%s\n' "$ERR_SNIPPET" >&2
  echo "=== Last 40 lines of $MAKE_LOG ===" >&2
  tail -n 40 "$MAKE_LOG" >&2 || true
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    {
      echo "### DOSBox-X native \`make\` failed (\`$ABI\`)"
      echo '```text'
      if [[ -n "$ERR_SNIPPET" ]]; then
        printf '%s\n' "$ERR_SNIPPET"
      else
        tail -n 40 "$MAKE_LOG" || true
      fi
      echo '```'
    } >> "$GITHUB_STEP_SUMMARY" || true
  fi
  exit 1
fi
popd >/dev/null

BUILT_SO="$DOSBOXX_BUILD/src/$BINARY_NAME"
if [[ ! -f "$BUILT_SO" ]]; then
  echo "ERROR: Expected built shared object at '$BUILT_SO' was not produced." >&2
  exit 1
fi
cp "$BUILT_SO" "$PREFIX/lib/libdosbox-x.so"

# Verify libdosbox-x.so is a real ELF shared object exporting required JNI entry points.
READELF_OUT="$("$TOOLCHAIN/bin/llvm-readelf" -h "$PREFIX/lib/libdosbox-x.so")"
if ! grep -q "DYN" <<<"$READELF_OUT"; then
  echo "ERROR: $PREFIX/lib/libdosbox-x.so is not an ELF shared object (ET_DYN)." >&2
  exit 1
fi
NM_SYMS="$("$TOOLCHAIN/bin/llvm-nm" -D --defined-only "$PREFIX/lib/libdosbox-x.so")"
for sym in dosbox_x_android_main dosbox_x_android_request_shutdown dosbox_x_android_set_paused; do
  if ! grep -Fq "$sym" <<<"$NM_SYMS"; then
    echo "ERROR: Required symbol '$sym' not exported by $PREFIX/lib/libdosbox-x.so" >&2
    exit 1
  fi
done

echo "==> Building JNI bridge (libmxdosbox_jni.so) for $ABI"
JNI_BUILD="$WORK_ROOT/jni-build"
rm -rf "$JNI_BUILD"
cmake -S "$ROOT_DIR/app/src/main/native/android-jni" -B "$JNI_BUILD" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK_HOME/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$ABI" \
  -DANDROID_PLATFORM="android-$API_LEVEL" \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_SHARED_LINKER_FLAGS="-Wl,-z,max-page-size=16384 -Wl,--exclude-libs,libc++_static.a -Wl,--exclude-libs,libc++abi.a" \
  -DPREBUILT_ROOT="$PREFIX" \
  -DSDL2_INCLUDE_DIR="$PREFIX/include/SDL2"
cmake --build "$JNI_BUILD" --parallel

for so in "$PREFIX/lib/libSDL2.so" "$PREFIX/lib/libdosbox-x.so" "$JNI_BUILD/libmxdosbox_jni.so"; do
  if [[ ! -f "$so" ]]; then
    echo "ERROR: Expected shared object missing: $so" >&2
    exit 1
  fi
  SO_ELF="$("$TOOLCHAIN/bin/llvm-readelf" -h "$so")"
  if ! grep -q "ELF" <<<"$SO_ELF"; then
    echo "ERROR: Invalid ELF file: $so" >&2
    exit 1
  fi
  echo "Program header alignment for $(basename "$so"):"
  "$TOOLCHAIN/bin/llvm-readelf" -l "$so" | grep "LOAD" || true
  cp "$so" "$JNI_OUT/"
done

echo "==> Validated native artifacts copied to $JNI_OUT"
ls -lh "$JNI_OUT"
