# Native Port Notes (DOSBox-X + SDL2 on Android)

## Upstream References
- **DOSBox-X:** `https://github.com/joncampbell123/dosbox-x` — pinned tag `dosbox-x-v2026.12.01` (GPL-2.0+)
- **SDL2:** `https://github.com/libsdl-org/SDL` — pinned tag `release-2.32.2` (zlib)

## Audit Findings for Android Portability
1. **Build system:** Upstream DOSBox-X uses GNU Autotools (`autogen.sh` / `configure.ac` / `Makefile.am`). Android is not an official upstream platform, so desktop `./configure` assumptions fail without cross-compilation sysroot flags and disabling X11/OpenGL desktop backends.
2. **Entry point (`src/gui/sdlmain.cpp`):** Desktop builds expose `main()`. On Android, the JNI bridge (`app/src/main/native/android-jni/mxdosbox_jni.cpp`) calls `SDL_SetMainReady()` on a dedicated `std::thread` and invokes `dosbox_x_android_main(argc, argv)` exported by patch `0001-android-entry-and-paths.patch`.
3. **Disabled optional dependencies:**
   - `--disable-opengl` (desktop GL unavailable; use SDL2 `surface` / `texture` backend)
   - `--disable-fluidsynth` (requires `libfluidsynth` + user SoundFont)
   - `--disable-mt32` (requires `libmt32emu` + user-supplied Roland ROMs)
   - `--disable-x11` (desktop X11 unavailable)
   - `--disable-slirp` (guest networking is opt-in and off by default)
   - `--disable-printer` (virtual printer backend not verified on Android)
4. **File paths & SAF:** Android `content://` URIs are not POSIX paths. `SafStorageManager` stages selected disk/ISO/CUE images into app-private storage (`filesDir/staged_media/`), tracks persisted SAF grants, checks free space, and exports changes back via SAF.
5. **Security boundary:** Upstream DOSBox-X is not a sandbox against malicious guest binaries. `securemode=true` is enabled by default for new profiles.
6. **Current Environment Blocker:** The AI Studio container provides neither the Android NDK nor Autotools/CMake, so `libSDL2.so`, `libdosbox-x.so`, and `libmxdosbox_jni.so` have **not** been compiled or tested here.
