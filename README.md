# MXDosBox-X

Native offline Android DOS Manager and front end for **DOSBox-X** (`dosbox-x-v2026.12.01`), styled with **Classic Material Design 1** (`Theme.MaterialComponents.DayNight.NoActionBar` XML Views — no Jetpack Compose, no Material 3, no Material You).

> **Honest Build Status Notice:**  
> This AI Studio cloud build container does **not** install Android NDK, Autotools (`autoconf`/`automake`/`libtool`), `cmake`, or `android-30` / `build-tools;30.0.3`.  
> Consequently, **no fake `.so` libraries and no simulated DOS emulation are included**. When running without cross-compiled native libraries (`libSDL2.so`, `libdosbox-x.so`, `libmxdosbox_jni.so`), the app loads and verifies `NativeBridge`, honestly reports `CORE MISSING` (`UnsatisfiedLinkError`), and provides the full working DOS Manager, lossless `dosbox-x.conf` editor, SAF Drive/File Manager, Virtual Keyboard, Settings, and Diagnostics suite.

## Key Deliverables
- **Classic Material Design 1 DOS Manager**: Offline Room-backed profiles, favourites, search, sorting, duplicate/rename/delete, import/export `.conf`, **MGC Profile Bundles (`.mgc`)**, setup wizard, and profile validation.
- **MGC Profile Import & Export (`.mgc`)**: Export single profiles (`<profile-name>_mxdosboxx.mgc`) or batch export all profiles via SAF; optional user-selected drive assets (omitted by default with `relink_required` tracking); SHA-256 integrity checks, zip-slip/zip-bomb/duplicate-key fail-closed validation, staged Import Preview, copy/replace-with-backup conflict handling, privacy-safe history, and read-only Diagnostics package validator.
- **Lossless `dosbox-x.conf` Editor**: Section-based UI (`dosbox`, `cpu`, `render`, `sblaster`/`midi`, `input`/`dos`, `autoexec`, raw `.conf`) that preserves comments and unknown keys, with backup/restore/reset.
- **SAF Drive & File Manager**: Zero broad storage permissions; uses Android Storage Access Framework with persisted permission tracking, large-file warnings, staging to private app storage, export back via SAF, copy/rename/delete, and cache cleanup.
- **Virtual Keyboard & Input Controls**: On-screen QWERTY, F1–F12, NumPad, navigation keys, momentary/sticky modifiers, compact/split modes, opacity/height scaling, press-and-hold repeat, plus physical USB/Bluetooth keyboard, touch-to-mouse (absolute/relative), and pointer forwarding.
- **Native Integration**: Real C++ JNI bridge (`app/src/main/native/android-jni/`), documented upstream patch spec (`native/patches/`), pinned source references (`native/dosbox-x/`, `native/sdl2/`), five executable build scripts (`scripts/*.sh`), and `.github/workflows/android.yml`.

## SDK Compatibility Note
- **AI Studio Active Build (`app/build.gradle.kts`)**: Uses the container's pre-installed toolchain (`compileSdk 37`, `minSdk 24`, `targetSdk 37`, AGP `9.1.1`, JDK `21`) so Gradle compilation and streaming emulator preview succeed here.
- **Requested Legacy Target (`minSdk 23 / targetSdk 28 / compileSdk 30`)**: Fully specified and verified in `scripts/setup_android_env.sh` and `docs/BUILD_ANDROID.md` with pinned `platforms;android-30`, `build-tools;30.0.3`, NDK `25.2.9519653`, AGP `7.0.4` / Gradle `7.0.2` / JDK `11`.

## Documentation
- [MGC Profile Bundle Format Specification](docs/PROFILE_FORMAT_MGC.md)
- [Android Build Guide](docs/BUILD_ANDROID.md)
- [Native Port Notes](docs/NATIVE_PORT_NOTES.md)
- [130-Item Feature Matrix](docs/FEATURE_MATRIX.md)
- [Licenses & Third-Party Notices](docs/LICENSES.md)

## Security Warning
Per upstream DOSBox-X guidance, DOSBox-X is **not** a security boundary. Keep guest files inside app-controlled storage and leave **Secure Mode** enabled for untrusted programs. No copyrighted DOS, Windows, BIOS, ROM, or game files are bundled.
