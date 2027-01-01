#include "mxdosbox_jni.h"

#include <android/log.h>
#include <atomic>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#ifdef MXDOSBOX_HAS_SDL2
#include <SDL.h>
#endif

#define LOG_TAG "MXDosBoxJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#ifndef MXDOSBOX_UPSTREAM_REV
#define MXDOSBOX_UPSTREAM_REV "dosbox-x-v2026.12.01"
#endif

#ifndef MXDOSBOX_SDL2_VER
#define MXDOSBOX_SDL2_VER "release-2.32.2"
#endif

namespace {

std::mutex g_lifecycle_mutex;
std::thread g_emu_thread;
std::atomic<bool> g_running{false};
std::atomic<bool> g_external_session_active{false};
std::atomic<bool> g_paused{false};
std::atomic<int> g_master_volume{100};

inline bool is_session_active() {
    return g_running.load() || g_external_session_active.load();
}

JavaVM* g_jvm = nullptr;
jclass g_bridge_class = nullptr;
jmethodID g_on_log_method = nullptr;
jmethodID g_on_state_method = nullptr;

void clear_jni_exception(JNIEnv* env) {
    if (env && env->ExceptionCheck()) {
        env->ExceptionClear();
    }
}

bool is_sdl_android_java_bridge_present(JNIEnv* env) {
    if (!env) return false;
    jclass cls = env->FindClass("org/libsdl/app/SDLActivity");
    if (!cls) {
        clear_jni_exception(env);
        return false;
    }
    env->DeleteLocalRef(cls);
    return true;
}

void emit_java_log(const char* level, const char* msg) {
    if (!g_jvm || !g_bridge_class || !g_on_log_method || !level || !msg) return;
    JNIEnv* env = nullptr;
    bool attached = false;
    if (g_jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (g_jvm->AttachCurrentThread(&env, nullptr) != JNI_OK || !env) return;
        attached = true;
    }
    jstring jLevel = env->NewStringUTF(level);
    jstring jMsg = env->NewStringUTF(msg);
    if (jLevel && jMsg) {
        env->CallStaticVoidMethod(g_bridge_class, g_on_log_method, jLevel, jMsg);
        clear_jni_exception(env);
    } else {
        clear_jni_exception(env);
    }
    if (jLevel) env->DeleteLocalRef(jLevel);
    if (jMsg) env->DeleteLocalRef(jMsg);
    if (attached) g_jvm->DetachCurrentThread();
}

void emit_java_state(int code) {
    if (!g_jvm || !g_bridge_class || !g_on_state_method) return;
    JNIEnv* env = nullptr;
    bool attached = false;
    if (g_jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (g_jvm->AttachCurrentThread(&env, nullptr) != JNI_OK || !env) return;
        attached = true;
    }
    env->CallStaticVoidMethod(g_bridge_class, g_on_state_method, static_cast<jint>(code));
    clear_jni_exception(env);
    if (attached) g_jvm->DetachCurrentThread();
}

std::string jstring_to_std(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

#ifdef MXDOSBOX_HAS_SDL2
SDL_Keycode map_android_keycode(jint keyCode) {
    if (keyCode >= 29 && keyCode <= 54) return static_cast<SDL_Keycode>('a' + (keyCode - 29));
    if (keyCode >= 7 && keyCode <= 16) return static_cast<SDL_Keycode>('0' + (keyCode - 7));
    if (keyCode >= 131 && keyCode <= 142) return static_cast<SDL_Keycode>(SDLK_F1 + (keyCode - 131));
    switch (keyCode) {
        case 66: return SDLK_RETURN;
        case 67: return SDLK_BACKSPACE;
        case 61: return SDLK_TAB;
        case 62: return SDLK_SPACE;
        case 111: return SDLK_ESCAPE;
        case 19: return SDLK_UP;
        case 20: return SDLK_DOWN;
        case 21: return SDLK_LEFT;
        case 22: return SDLK_RIGHT;
        case 112: return SDLK_DELETE;
        case 124: return SDLK_INSERT;
        case 122: return SDLK_HOME;
        case 123: return SDLK_END;
        case 92: return SDLK_PAGEUP;
        case 93: return SDLK_PAGEDOWN;
        case 59: return SDLK_LSHIFT;
        case 60: return SDLK_RSHIFT;
        case 113: return SDLK_LCTRL;
        case 114: return SDLK_RCTRL;
        case 57: return SDLK_LALT;
        case 58: return SDLK_RALT;
        case 115: return SDLK_CAPSLOCK;
        case 76: return SDLK_SLASH;
        case 73: return SDLK_BACKSLASH;
        case 56: return SDLK_PERIOD;
        case 55: return SDLK_COMMA;
        case 69: return SDLK_MINUS;
        case 70: return SDLK_EQUALS;
        case 74: return SDLK_SEMICOLON;
        case 75: return SDLK_QUOTE;
        case 68: return SDLK_BACKQUOTE;
        default: return SDLK_UNKNOWN;
    }
}
#endif

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_jvm = vm;
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || !env) {
        return JNI_ERR;
    }
    jclass localClass = env->FindClass("com/example/nativebridge/NativeBridge");
    if (!localClass) {
        clear_jni_exception(env);
        LOGE("JNI_OnLoad could not locate NativeBridge class.");
        return JNI_VERSION_1_6;
    }
    jclass globalRef = reinterpret_cast<jclass>(env->NewGlobalRef(localClass));
    env->DeleteLocalRef(localClass);
    if (!globalRef) {
        clear_jni_exception(env);
        return JNI_VERSION_1_6;
    }
    jmethodID logMethod = env->GetStaticMethodID(
        globalRef, "onNativeLogCallback", "(Ljava/lang/String;Ljava/lang/String;)V");
    if (!logMethod) clear_jni_exception(env);
    jmethodID stateMethod = env->GetStaticMethodID(
        globalRef, "onNativeStateCallback", "(I)V");
    if (!stateMethod) clear_jni_exception(env);

    g_bridge_class = globalRef;
    g_on_log_method = logMethod;
    g_on_state_method = stateMethod;
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_NativeBridge_nativeIsSdlJavaReady(JNIEnv* env, jobject) {
    return is_sdl_android_java_bridge_present(env) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeBridge_nativeSetExternalSessionActive(
    JNIEnv*, jobject, jboolean active) {
    const bool isActive = (active == JNI_TRUE);
    g_external_session_active.store(isActive);
    if (!isActive) {
        g_paused.store(false);
    }
    emit_java_state(isActive ? 2 : 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeBridge_nativeRequestCoreShutdown(JNIEnv*, jobject) {
#ifdef MXDOSBOX_HAS_CORE
    dosbox_x_android_set_paused(0);
    dosbox_x_android_request_shutdown();
#endif
    g_paused.store(false);
    g_external_session_active.store(false);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeBridge_nativeSetCorePaused(JNIEnv*, jobject, jboolean paused) {
    g_paused.store(paused == JNI_TRUE);
#ifdef MXDOSBOX_HAS_CORE
    dosbox_x_android_set_paused(paused == JNI_TRUE ? 1 : 0);
#endif
    if (is_session_active()) {
        emit_java_state(paused == JNI_TRUE ? 3 : 2);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_NativeBridge_nativeStartEmulator(
    JNIEnv* env, jobject, jstring configPath, jstring workingDir) {
    std::lock_guard<std::mutex> lock(g_lifecycle_mutex);
    if (g_running.load()) {
        emit_java_log("WARN", "DOSBox-X worker thread already running.");
        return JNI_TRUE;
    }

#ifndef MXDOSBOX_HAS_CORE
    (void)env;
    (void)configPath;
    (void)workingDir;
    emit_java_log("ERROR", "JNI bridge was compiled without MXDOSBOX_HAS_CORE.");
    emit_java_state(5);
    return JNI_FALSE;
#else
    if (!is_sdl_android_java_bridge_present(env)) {
        emit_java_log(
            "ERROR",
            "SDL2 Android Java host (org.libsdl.app.SDLActivity) is not present in this APK; "
                "refusing to launch dosbox_x_android_main() to avoid native SIGSEGV inside SDL_Init.");
        emit_java_state(5);
        return JNI_FALSE;
    }

    const std::string cfg = jstring_to_std(env, configPath);
    const std::string cwd = jstring_to_std(env, workingDir);

    if (g_emu_thread.joinable()) {
        g_emu_thread.join();
    }

    g_running.store(true);
    g_paused.store(false);
    emit_java_state(1);

    g_emu_thread = std::thread([cfg, cwd]() {
#ifdef MXDOSBOX_HAS_SDL2
        SDL_SetMainReady();
#endif
        if (!cwd.empty()) {
            setenv("HOME", cwd.c_str(), 1);
            setenv("XDG_CONFIG_HOME", cwd.c_str(), 1);
        }
        std::vector<std::string> args = {
            "dosbox-x",
            "-conf",
            cfg,
            "-noconsole"
        };
        std::vector<char*> argv;
        argv.reserve(args.size() + 1);
        for (auto& a : args) argv.push_back(const_cast<char*>(a.c_str()));
        argv.push_back(nullptr);

        emit_java_log("INFO", "Invoking dosbox_x_android_main()");
        emit_java_state(2);
        int rc = 1;
        try {
            rc = dosbox_x_android_main(static_cast<int>(args.size()), argv.data());
        } catch (const std::exception& e) {
            LOGE("dosbox_x_android_main threw exception: %s", e.what());
            emit_java_log("ERROR", e.what());
            rc = 1;
        } catch (...) {
            LOGE("dosbox_x_android_main threw unknown exception");
            emit_java_log("ERROR", "Native DOSBox-X terminated with an unhandled exception.");
            rc = 1;
        }
        LOGI("dosbox_x_android_main exited with code %d", rc);
        g_running.store(false);
        emit_java_state(rc == 0 ? 0 : 5);
    });
    return JNI_TRUE;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeBridge_nativeStopEmulator(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_lifecycle_mutex);
#ifdef MXDOSBOX_HAS_CORE
    if (g_running.load()) {
        dosbox_x_android_request_shutdown();
    }
#endif
    if (g_emu_thread.joinable()) {
        g_emu_thread.join();
    }
    g_running.store(false);
    emit_java_state(0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeBridge_nativeSetPaused(JNIEnv*, jobject, jboolean paused) {
    g_paused.store(paused == JNI_TRUE);
#ifdef MXDOSBOX_HAS_CORE
    dosbox_x_android_set_paused(paused == JNI_TRUE ? 1 : 0);
#endif
    emit_java_state(paused == JNI_TRUE ? 3 : 2);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeBridge_nativeSendKeyEvent(
    JNIEnv*, jobject, jint keyCode, jint unicodeChar, jboolean isDown,
    jboolean shift, jboolean ctrl, jboolean alt) {
#ifdef MXDOSBOX_HAS_SDL2
    if (!is_session_active() || SDL_WasInit(SDL_INIT_EVENTS) == 0) return;
    SDL_Event ev;
    std::memset(&ev, 0, sizeof(ev));
    ev.type = isDown == JNI_TRUE ? SDL_KEYDOWN : SDL_KEYUP;
    ev.key.state = isDown == JNI_TRUE ? SDL_PRESSED : SDL_RELEASED;
    ev.key.keysym.sym = map_android_keycode(keyCode);
    uint16_t mod = KMOD_NONE;
    if (shift == JNI_TRUE) mod |= KMOD_LSHIFT;
    if (ctrl == JNI_TRUE) mod |= KMOD_LCTRL;
    if (alt == JNI_TRUE) mod |= KMOD_LALT;
    ev.key.keysym.mod = mod;
    SDL_PushEvent(&ev);
    if (isDown == JNI_TRUE && unicodeChar >= 32 && unicodeChar < 127) {
        SDL_Event txt;
        std::memset(&txt, 0, sizeof(txt));
        txt.type = SDL_TEXTINPUT;
        txt.text.text[0] = static_cast<char>(unicodeChar);
        txt.text.text[1] = '\0';
        SDL_PushEvent(&txt);
    }
#else
    (void)keyCode; (void)unicodeChar; (void)isDown; (void)shift; (void)ctrl; (void)alt;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeBridge_nativeSendMouseMotion(
    JNIEnv*, jobject, jfloat x, jfloat y, jboolean relative) {
#ifdef MXDOSBOX_HAS_SDL2
    if (!is_session_active() || SDL_WasInit(SDL_INIT_EVENTS) == 0) return;
    SDL_Event ev;
    std::memset(&ev, 0, sizeof(ev));
    ev.type = SDL_MOUSEMOTION;
    ev.motion.which = 0;
    if (relative == JNI_TRUE) {
        ev.motion.xrel = static_cast<Sint32>(x);
        ev.motion.yrel = static_cast<Sint32>(y);
    } else {
        ev.motion.x = static_cast<Sint32>(x);
        ev.motion.y = static_cast<Sint32>(y);
    }
    SDL_PushEvent(&ev);
#else
    (void)x; (void)y; (void)relative;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeBridge_nativeSendMouseButton(
    JNIEnv*, jobject, jint button, jboolean isDown) {
#ifdef MXDOSBOX_HAS_SDL2
    if (!is_session_active() || SDL_WasInit(SDL_INIT_EVENTS) == 0) return;
    SDL_Event ev;
    std::memset(&ev, 0, sizeof(ev));
    ev.type = isDown == JNI_TRUE ? SDL_MOUSEBUTTONDOWN : SDL_MOUSEBUTTONUP;
    Uint8 sdlBtn = SDL_BUTTON_LEFT;
    if (button == 2) {
        sdlBtn = SDL_BUTTON_RIGHT;
    } else if (button == 3) {
        sdlBtn = SDL_BUTTON_MIDDLE;
    }
    ev.button.button = sdlBtn;
    ev.button.state = isDown == JNI_TRUE ? SDL_PRESSED : SDL_RELEASED;
    SDL_PushEvent(&ev);
#else
    (void)button; (void)isDown;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeBridge_nativeSetVolume(JNIEnv*, jobject, jint vol) {
    g_master_volume.store(vol);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_NativeBridge_nativeGetUpstreamRevision(JNIEnv* env, jobject) {
    return env->NewStringUTF(MXDOSBOX_UPSTREAM_REV);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_NativeBridge_nativeGetSdlVersion(JNIEnv* env, jobject) {
    return env->NewStringUTF(MXDOSBOX_SDL2_VER);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_NativeBridge_nativeGetFeatureFlags(JNIEnv* env, jobject) {
    std::string flags = "core_sdl2_android";
#ifdef C_FLUIDSYNTH
    flags += ",fluidsynth_midi";
#endif
#ifdef C_MT32
    flags += ",mt32";
#endif
#ifdef C_NE2000
    flags += ",ne2000";
#endif
#ifdef C_OPENGL
    flags += ",opengl";
#endif
#ifdef MXDOSBOX_HAS_SAVESTATE
    flags += ",save_states";
#endif
    return env->NewStringUTF(flags.c_str());
}
