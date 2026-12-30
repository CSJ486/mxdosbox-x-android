cmake_minimum_required(VERSION 3.18.1)
project(mxdosbox_jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Paths populated by scripts/build_dosboxx_android.sh for each ABI
set(PREBUILT_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../build-native/${ANDROID_ABI}" CACHE PATH "ABI prebuilt root")
set(SDL2_INCLUDE_DIR "${PREBUILT_ROOT}/include/SDL2" CACHE PATH "SDL2 headers")

add_library(mxdosbox_jni SHARED
    mxdosbox_jni.cpp
)

target_include_directories(mxdosbox_jni PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
)

if(EXISTS "${SDL2_INCLUDE_DIR}/SDL.h" AND EXISTS "${PREBUILT_ROOT}/lib/libSDL2.so")
    add_library(SDL2 SHARED IMPORTED)
    set_target_properties(SDL2 PROPERTIES IMPORTED_LOCATION "${PREBUILT_ROOT}/lib/libSDL2.so")
    target_include_directories(mxdosbox_jni PRIVATE "${SDL2_INCLUDE_DIR}")
    target_compile_definitions(mxdosbox_jni PRIVATE MXDOSBOX_HAS_SDL2=1)
    set(LINK_SDL2 SDL2)
endif()

if(EXISTS "${PREBUILT_ROOT}/lib/libdosbox-x.so")
    add_library(dosbox-x SHARED IMPORTED)
    set_target_properties(dosbox-x PROPERTIES IMPORTED_LOCATION "${PREBUILT_ROOT}/lib/libdosbox-x.so")
    target_compile_definitions(mxdosbox_jni PRIVATE MXDOSBOX_HAS_CORE=1)
    set(LINK_CORE dosbox-x)
endif()

target_compile_definitions(mxdosbox_jni PRIVATE
    MXDOSBOX_UPSTREAM_REV="dosbox-x-v2026.12.01"
    MXDOSBOX_SDL2_VER="release-2.32.2"
)

find_library(LOG_LIB log)
find_library(ANDROID_LIB android)

target_link_libraries(mxdosbox_jni
    ${LINK_CORE}
    ${LINK_SDL2}
    ${LOG_LIB}
    ${ANDROID_LIB}
)

target_link_options(mxdosbox_jni PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,--exclude-libs,libc++_static.a"
    "-Wl,--exclude-libs,libc++abi.a"
)
