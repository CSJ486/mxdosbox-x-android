# SDL2 Android Backend (Pinned Reference)

- **Repository:** https://github.com/libsdl-org/SDL
- **Pinned Release Tag:** `release-2.32.2`
- **License:** zlib License

Fetch reproducibly before running `scripts/build_dosboxx_android.sh`:

```bash
git clone --depth 1 --branch release-2.32.2 https://github.com/libsdl-org/SDL.git native/sdl2/src
```

The Android integration uses SDL2's official Java glue (`android-project/app/src/main/java/org/libsdl/app/SDLActivity.java` and friends) paired with `libSDL2.so` cross-compiled via CMake + Android NDK toolchain for each enabled ABI (`arm64-v8a`, `armeabi-v7a`).
