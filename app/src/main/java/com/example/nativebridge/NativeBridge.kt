package com.example.nativebridge

import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

enum class EngineState(val label: String) {
    STOPPED("STOPPED"),
    STARTING("STARTING"),
    RUNNING("RUNNING"),
    PAUSED("PAUSED"),
    STOPPING("STOPPING"),
    ERROR_NATIVE_MISSING("CORE MISSING"),
    ERROR_RUNTIME("ERROR")
}

data class NativeLibraryStatus(
    val libraryName: String,
    val loaded: Boolean,
    val errorMessage: String? = null
)

data class NativeCapabilities(
    val coreLoaded: Boolean,
    val sdlHostReady: Boolean,
    val upstreamRevision: String,
    val sdlVersion: String,
    val abiList: List<String>,
    val primaryAbi: String,
    val supportedFeatures: List<String>,
    val unavailableFeatures: List<String>,
    val libraryStatuses: List<NativeLibraryStatus>
)

/**
 * Real JNI adapter for the native DOSBox-X + SDL2 Android shared libraries.
 *
 * Strictly honest: if libSDL2.so, libdosbox-x.so, or libmxdosbox_jni.so are not packaged
 * in this APK (for example when built in an environment without Android NDK/Autotools),
 * this bridge records the exact UnsatisfiedLinkError and reports ERROR_NATIVE_MISSING.
 * It NEVER simulates CPU execution, DOS prompts, audio, or fake emulator status.
 */
object NativeBridge {
    private const val TAG = "MXDosBoxNative"
    private const val MAX_LOG_LINES = 400
    const val PINNED_UPSTREAM_TAG = "dosbox-x-v2026.12.01"
    const val PINNED_SDL2_TAG = "release-2.32.2"

    private val _engineState = MutableStateFlow(EngineState.STOPPED)
    val engineState: StateFlow<EngineState> = _engineState.asStateFlow()

    private val _diagnosticLog = MutableStateFlow<List<String>>(emptyList())
    val diagnosticLog: StateFlow<List<String>> = _diagnosticLog.asStateFlow()

    private val logBuffer = ArrayDeque<String>(MAX_LOG_LINES)
    private var librariesProbed = false
    private var libraryStatuses: List<NativeLibraryStatus> = emptyList()
    private var allCoreLibrariesLoaded = false

    val isSdlHostReady: Boolean by lazy {
        runCatching {
            Class.forName("org.libsdl.app.SDLActivity", false, NativeBridge::class.java.classLoader)
            true
        }.getOrDefault(false)
    }

    val isNativeAvailable: Boolean
        get() {
            probeLibrariesIfNeeded()
            return allCoreLibrariesLoaded
        }

    @Synchronized
    fun probeLibrariesIfNeeded(): List<NativeLibraryStatus> {
        if (librariesProbed) return libraryStatuses
        librariesProbed = true

        val requiredLibs = listOf("SDL2", "dosbox-x", "mxdosbox_jni")
        val results = mutableListOf<NativeLibraryStatus>()
        var allOk = true

        for (lib in requiredLibs) {
            try {
                System.loadLibrary(lib)
                results.add(NativeLibraryStatus(lib, loaded = true))
                appendLog("INFO", "Loaded native library lib$lib.so")
            } catch (e: UnsatisfiedLinkError) {
                allOk = false
                val msg = e.message ?: "UnsatisfiedLinkError"
                results.add(NativeLibraryStatus(lib, loaded = false, errorMessage = msg))
                appendLog("ERROR", "Missing native library lib$lib.so: $msg")
            } catch (t: Throwable) {
                allOk = false
                val msg = t.message ?: t::class.java.simpleName
                results.add(NativeLibraryStatus(lib, loaded = false, errorMessage = msg))
                appendLog("ERROR", "Failed loading lib$lib.so: $msg")
            }
        }

        libraryStatuses = results
        allCoreLibrariesLoaded = allOk
        if (!allOk) {
            _engineState.value = EngineState.ERROR_NATIVE_MISSING
            appendLog(
                "WARN",
                "DOSBox-X native core is not packaged in this APK. No emulation is faked. " +
                    "Cross-compile using scripts/build_dosboxx_android.sh or .github/workflows/android.yml."
            )
        } else if (!isSdlHostReady) {
            _engineState.value = EngineState.ERROR_RUNTIME
            appendLog(
                "WARN",
                "Native libraries loaded, but SDL2 Android Java host (org.libsdl.app.SDLActivity) " +
                    "is not attached in this build. Video/audio execution is disabled to prevent crashes."
            )
        } else {
            _engineState.value = EngineState.STOPPED
        }
        return results
    }

    fun getCapabilities(): NativeCapabilities {
        val statuses = probeLibrariesIfNeeded()
        val abis = Build.SUPPORTED_ABIS?.toList() ?: emptyList()
        val primary = abis.firstOrNull() ?: "unknown"

        val compiledFeatures = if (allCoreLibrariesLoaded) {
            runCatching { nativeGetFeatureFlags() }.getOrDefault("").split(",")
                .map { it.trim() }.filter { it.isNotEmpty() }
        } else {
            emptyList()
        }

        val upstreamRev = if (allCoreLibrariesLoaded) {
            runCatching { nativeGetUpstreamRevision() }.getOrDefault(PINNED_UPSTREAM_TAG)
        } else {
            "$PINNED_UPSTREAM_TAG (not compiled)"
        }

        val sdlVer = if (allCoreLibrariesLoaded) {
            runCatching { nativeGetSdlVersion() }.getOrDefault(PINNED_SDL2_TAG)
        } else {
            "$PINNED_SDL2_TAG (not compiled)"
        }

        val unavailable = mutableListOf<String>()
        if (!allCoreLibrariesLoaded) {
            unavailable.add("DOSBox-X CPU/x86 emulation (libdosbox-x.so not built)")
            unavailable.add("SDL2 Android video surface & audio (libSDL2.so not built)")
            unavailable.add("JNI bridge (libmxdosbox_jni.so not built)")
        } else if (!isSdlHostReady) {
            unavailable.add(
                "SDL2 Android video/audio host (org.libsdl.app.SDLActivity surface bridge not yet integrated — launch blocked to prevent crashes)"
            )
        }
        unavailable.addAll(
            listOf(
                "Direct3D / Windows-only outputs (not supported on Android)",
                "FluidSynth MIDI (requires optional libfluidsynth + user SoundFont)",
                "MT-32 / Munt emulation (requires optional libmt32emu + user ROMs)",
                "NE2000 / Slirp networking (opt-in, not compiled by default)",
                "Save states / slots (disabled until verified on Android native build)",
                "3dfx / Glide hardware acceleration (not verified on target ABI)",
                "Printer redirection (not verified on Android)"
            )
        )

        return NativeCapabilities(
            coreLoaded = allCoreLibrariesLoaded,
            sdlHostReady = isSdlHostReady,
            upstreamRevision = upstreamRev,
            sdlVersion = sdlVer,
            abiList = abis,
            primaryAbi = primary,
            supportedFeatures = compiledFeatures,
            unavailableFeatures = unavailable,
            libraryStatuses = statuses
        )
    }

    fun startSession(configPath: String, workingDir: String): Boolean {
        if (!isNativeAvailable) {
            _engineState.value = EngineState.ERROR_NATIVE_MISSING
            appendLog("ERROR", "Cannot start session: native DOSBox-X core is unavailable.")
            return false
        }
        if (!isSdlHostReady || !runCatching { nativeIsSdlJavaReady() }.getOrDefault(false)) {
            _engineState.value = EngineState.ERROR_RUNTIME
            appendLog(
                "ERROR",
                "Cannot start DOSBox-X session: SDL2 Android Java host (org.libsdl.app.SDLActivity) " +
                    "is not attached in this build. Launch aborted safely to avoid native crash."
            )
            return false
        }
        _engineState.value = EngineState.STARTING
        appendLog("INFO", "Starting DOSBox-X with config: $configPath")
        return try {
            val ok = nativeStartEmulator(configPath, workingDir)
            if (ok) {
                _engineState.value = EngineState.RUNNING
                appendLog("INFO", "Native DOSBox-X worker thread started.")
            } else {
                _engineState.value = EngineState.ERROR_RUNTIME
                appendLog("ERROR", "nativeStartEmulator returned false.")
            }
            ok
        } catch (t: Throwable) {
            _engineState.value = EngineState.ERROR_RUNTIME
            appendLog("ERROR", "JNI start failure: ${t.message}")
            false
        }
    }

    fun notifyExternalSessionActive(active: Boolean) {
        if (!allCoreLibrariesLoaded) return
        runCatching { nativeSetExternalSessionActive(active) }
            .onFailure { appendLog("ERROR", "notifyExternalSessionActive failed: ${it.message}") }
    }

    fun requestCoreShutdown() {
        if (!allCoreLibrariesLoaded) return
        appendLog("INFO", "Requesting DOSBox-X core shutdown for SDLActivity.")
        runCatching { nativeRequestCoreShutdown() }
            .onFailure { appendLog("ERROR", "requestCoreShutdown failed: ${it.message}") }
    }

    fun setCorePaused(paused: Boolean) {
        if (!allCoreLibrariesLoaded) return
        runCatching { nativeSetCorePaused(paused) }
            .onFailure { appendLog("ERROR", "setCorePaused failed: ${it.message}") }
    }

    fun stopSession() {
        if (!allCoreLibrariesLoaded) {
            _engineState.value = EngineState.ERROR_NATIVE_MISSING
            return
        }
        _engineState.value = EngineState.STOPPING
        appendLog("INFO", "Requesting graceful DOSBox-X shutdown.")
        runCatching { nativeStopEmulator() }
            .onFailure { appendLog("ERROR", "Stop error: ${it.message}") }
        _engineState.value = EngineState.STOPPED
    }

    fun pauseSession() {
        if (!allCoreLibrariesLoaded || _engineState.value != EngineState.RUNNING) return
        runCatching { nativeSetPaused(true) }
            .onSuccess { _engineState.value = EngineState.PAUSED }
            .onFailure { appendLog("ERROR", "Pause error: ${it.message}") }
    }

    fun resumeSession() {
        if (!allCoreLibrariesLoaded || _engineState.value != EngineState.PAUSED) return
        runCatching { nativeSetPaused(false) }
            .onSuccess { _engineState.value = EngineState.RUNNING }
            .onFailure { appendLog("ERROR", "Resume error: ${it.message}") }
    }

    fun sendKeyEvent(androidKeyCode: Int, unicodeChar: Int, isDown: Boolean, shift: Boolean, ctrl: Boolean, alt: Boolean): Boolean {
        if (!allCoreLibrariesLoaded) return false
        return runCatching {
            nativeSendKeyEvent(androidKeyCode, unicodeChar, isDown, shift, ctrl, alt)
            true
        }.getOrDefault(false)
    }

    fun sendMouseMotion(x: Float, y: Float, relative: Boolean): Boolean {
        if (!allCoreLibrariesLoaded) return false
        return runCatching {
            nativeSendMouseMotion(x, y, relative)
            true
        }.getOrDefault(false)
    }

    fun sendMouseButton(button: Int, isDown: Boolean): Boolean {
        if (!allCoreLibrariesLoaded) return false
        return runCatching {
            nativeSendMouseButton(button, isDown)
            true
        }.getOrDefault(false)
    }

    fun setMasterVolume(percent: Int, muted: Boolean) {
        if (!allCoreLibrariesLoaded) return
        runCatching { nativeSetVolume(if (muted) 0 else percent.coerceIn(0, 100)) }
    }

    @Synchronized
    fun appendLog(level: String, message: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val line = "[$ts][$level] $message"
        if (logBuffer.size >= MAX_LOG_LINES) {
            logBuffer.removeFirst()
        }
        logBuffer.addLast(line)
        _diagnosticLog.value = logBuffer.toList()
        Log.i(TAG, line)
    }

    fun getLastLogsText(): String = _diagnosticLog.value.joinToString("\n")

    // Called from native code via JNI when DOSBox-X emits log messages or exits.
    @JvmStatic
    @Suppress("unused")
    fun onNativeLogCallback(level: String, message: String) {
        appendLog(level, message)
    }

    @JvmStatic
    @Suppress("unused")
    fun onNativeStateCallback(stateCode: Int) {
        _engineState.value = when (stateCode) {
            1 -> EngineState.STARTING
            2 -> EngineState.RUNNING
            3 -> EngineState.PAUSED
            4 -> EngineState.STOPPING
            5 -> EngineState.ERROR_RUNTIME
            else -> EngineState.STOPPED
        }
    }

    // Native JNI declarations implemented in native/android-jni/mxdosbox_jni.cpp
    private external fun nativeStartEmulator(configPath: String, workingDir: String): Boolean
    private external fun nativeStopEmulator()
    private external fun nativeSetPaused(paused: Boolean)
    private external fun nativeSendKeyEvent(
        androidKeyCode: Int,
        unicodeChar: Int,
        isDown: Boolean,
        shift: Boolean,
        ctrl: Boolean,
        alt: Boolean
    )
    private external fun nativeSendMouseMotion(x: Float, y: Float, relative: Boolean)
    private external fun nativeSendMouseButton(button: Int, isDown: Boolean)
    private external fun nativeSetVolume(volumePercent: Int)
    private external fun nativeGetUpstreamRevision(): String
    private external fun nativeGetSdlVersion(): String
    private external fun nativeGetFeatureFlags(): String
    private external fun nativeIsSdlJavaReady(): Boolean
    private external fun nativeSetExternalSessionActive(active: Boolean)
    private external fun nativeRequestCoreShutdown()
    private external fun nativeSetCorePaused(paused: Boolean)
}
