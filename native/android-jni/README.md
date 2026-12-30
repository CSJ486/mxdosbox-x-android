# JNI Bridge Location

The JNI bridge source (`mxdosbox_jni.h`, `mxdosbox_jni.cpp`, and `CMakeLists.txt`) is located in:
`app/src/main/native/android-jni/`

This keeps Android Studio's Gradle module self-contained while allowing `scripts/build_dosboxx_android.sh` to invoke CMake against prebuilt `libSDL2.so` and `libdosbox-x.so` artifacts.
