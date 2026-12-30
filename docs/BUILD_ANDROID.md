# Building MXDosBox-X for Android

## 1. Environment Split

| Target | compileSdk | targetSdk | minSdk | AGP / Gradle | JDK | NDK |
|---|---:|---:|---:|---|---|---|
| Requested Native Target | 30 | 28 | 23 | AGP 7.0.4 / Gradle 7.0.2 | 11 (or 17 for AGP 7.3+) | `25.2.9519653` |
| AI Studio Preview Container | 37 | 37 | 24 | AGP 9.1.1 | 21 | Not installed |

The AI Studio cloud container only has `android-36`, `android-36.1`, `android-37.0`, and `build-tools` `36.0.0` / `37.0.0`, with no NDK, CMake, or GNU Autotools. Therefore, `app/build.gradle.kts` stays aligned with the container for preview builds while `scripts/*.sh` and `.github/workflows/android.yml` target the real native cross-build.

## 2. Reproducible Native Build (Linux / GitHub Actions)

Prerequisites:
- `git`, `curl`, `java`, `cmake`, `ninja-build`, `autoconf`, `automake`, `libtool`, `pkg-config`, `make`, `zip`, `unzip`
- `ANDROID_SDK_ROOT` pointing to an Android SDK with `cmdline-tools`

Steps:
```bash
bash scripts/setup_android_env.sh
bash scripts/build_dosboxx_android.sh arm64-v8a
# Optional after independent arm64 validation:
# bash scripts/build_dosboxx_android.sh armeabi-v7a
bash scripts/build_android_apk.sh assembleDebug
bash scripts/validate_artifacts.sh
bash scripts/package_release.sh
```

## 3. Signing
No keystores or passwords are stored in the repository. For release builds in CI, supply:
- `ANDROID_KEYSTORE_PATH`
- `ANDROID_STORE_PASSWORD`
- `ANDROID_KEY_PASSWORD`

When absent, the workflow leaves the Release APK unsigned.

## 4. Troubleshooting
- **`libdosbox-x.so was not produced`**: Upstream DOSBox-X Autotools builds an executable binary unless patch `native/patches/0001-android-entry-and-paths.patch` is finalized and linked as a shared library (`-shared`) against `libSDL2.so`.
- **`UnsatisfiedLinkError` in app**: Confirm `app/src/main/jniLibs/<abi>/` contains `libSDL2.so`, `libdosbox-x.so`, and `libmxdosbox_jni.so` matching the device ABI (`arm64-v8a` or `armeabi-v7a`).
- **`NDK mismatch`**: Export `PINNED_NDK_VERSION=25.2.9519653` or install it via `sdkmanager "ndk;25.2.9519653"`.
