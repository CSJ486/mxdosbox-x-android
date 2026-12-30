# MXDosBox-X Feature Status Matrix (130 Items)

Status legend:
- **Implemented**: Functional in the Android Kotlin/XML application layer.
- **Partial**: UI/parser/bridge implemented; requires NDK-compiled `libdosbox-x.so` / `libSDL2.so` for live guest execution.
- **Not implemented**: Intentionally disabled or awaiting native cross-build verification.
- **Not supported on Android**: Desktop/Windows-only feature unavailable on Android.

## DOS Manager and Profiles (001–016)
| ID | Feature | Status | Notes |
|---|---|---|---|
| 001 | DOS Manager home screen with profile list | Implemented | `MainActivity` + `ProfileAdapter` + Room `Flow` |
| 002 | Create a new DOS profile | Implemented | `ProfileEditorActivity` |
| 003 | Edit an existing profile | Implemented | `ProfileEditorActivity` |
| 004 | Duplicate a profile (config only by default) | Implemented | `DosRepository.duplicateProfile` |
| 005 | Rename a profile | Implemented | Overflow menu dialog |
| 006 | Delete a profile with confirmation dialog | Implemented | Removes DB row and `.conf` / `.bak` |
| 007 | Import a DOSBox-X configuration file | Implemented | SAF `OpenDocument` |
| 008 | Export a DOSBox-X configuration file | Implemented | SAF `CreateDocument` |
| 009 | Assign profile-specific icon/label | Implemented | Short badge + color selector |
| 010 | Mark profiles as favourites | Implemented | Star toggle + Favourites tab |
| 011 | Search profiles by name | Implemented | Real-time filter bar |
| 012 | Sort profiles by name, last used, creation date | Implemented | Spinner persisted in `AppPreferences` |
| 013 | Show last-run date and session metadata | Implemented | Displayed on profile card |
| 014 | Show profile hardware summary | Implemented | Machine, CPU/core, RAM, Sound Blaster |
| 015 | First-run setup wizard | Implemented | 3-step `SetupWizardActivity`, no copyrighted files |
| 016 | Profile validation screen | Implemented | `ProfileValidationActivity` (incl. `relinkRequired` checks) |
| 016a | Export Profile Bundle (`.mgc`) | Implemented | `<name>_mxdosboxx.mgc`, SHA-256 manifest, optional assets (OFF by default), SAF + Share |
| 016b | Import Profile Bundle (`.mgc`) | Implemented | Fail-closed ZIP/JSON/checksum validation, staged Import Preview, copy/replace-with-backup |
| 016c | Batch Export All Profiles (`.mgc`) | Implemented | SAF `OpenDocumentTree` exporting individual `<name>_mxdosboxx.mgc` files |
| 016d | Read-only MGC Diagnostics Validator & Privacy-Safe History | Implemented | `DiagnosticsActivity` validator + `mgc_history` table & `SettingsActivity` controls |

## Emulator Session and Console (017–030)
| ID | Feature | Status | Notes |
|---|---|---|---|
| 017 | Start DOSBox-X using selected profile | Partial | Real JNI call in `NativeBridge`; blocked on NDK `.so` build |
| 018 | Stop emulator gracefully | Partial | `nativeStopEmulator()` + thread join |
| 019 | Restart current profile | Partial | Requires built native core |
| 020 | Accurate Running/Paused/Stopped/Error state | Implemented | Honestly shows `CORE MISSING` when `.so` absent |
| 021 | Readable startup errors & diagnostics screen | Implemented | `DiagnosticsActivity` + bounded log ring buffer |
| 022 | Real SDL2/DOSBox-X console surface | Partial | `SurfaceView` wired; requires `libSDL2.so` |
| 023 | Portrait and landscape orientation | Implemented | Configurable in Settings |
| 024 | Immersive full-screen with exit control | Implemented | `Controls` exit button remains visible |
| 025 | Optional hideable on-screen toolbar | Implemented | Toggleable via Settings & fullscreen |
| 026 | Quick access to keyboard and mouse controls | Implemented | Top emulator bar icons |
| 027 | Quick access to mounted-drive info | Implemented | Launches `DriveManagerActivity` |
| 028 | Controlled pause/resume | Partial | `nativeSetPaused()` wired; requires core |
| 029 | Preserve profile/drive metadata on recreation | Implemented | Room SQLite + `AppPreferences` |
| 030 | Honest save-state policy | Implemented | No fake RAM-state claims |

## Virtual Keyboard and Input (031–048)
| ID | Feature | Status | Notes |
|---|---|---|---|
| 031 | On-screen DOS virtual keyboard | Implemented | `VirtualKeyboardView` |
| 032 | Standard QWERTY layout | Implemented | Full/compact/split rows |
| 033 | Function keys F1–F12 | Implemented | `F1–12` layout tab |
| 034 | Esc, Tab, Enter, Backspace, Space, nav keys | Implemented | Top bar + bottom bar |
| 035 | Ctrl, Alt, Shift, Caps Lock modifiers | Implemented | Visible active highlight |
| 036 | Insert, Delete, Home, End, PgUp, PgDn | Implemented | `F1–12` layout tab |
| 037 | Arrow-key cluster | Implemented | Always visible in top row |
| 038 | Numeric keypad layout | Implemented | `NUM` layout tab |
| 039 | Toggleable special-key row | Implemented | `ABC` / `F1–12` / `NUM` mode buttons |
| 040 | Press-and-hold key repeat | Implemented | Toggleable in Settings |
| 041 | Modifier latch / sticky behavior | Implemented | Configurable in Settings |
| 042 | Configurable keyboard layout mapping | Partial | Saved to `dos.keyboardlayout`; needs core |
| 043 | Physical USB/Bluetooth keyboard events | Implemented | `dispatchKeyEvent` forwarding |
| 044 | Safe external keyboard handling | Implemented | Leaves Back/Volume keys untouched |
| 045 | Touchscreen tap-to-key input | Implemented | Multi-mode `VirtualKeyboardView` |
| 046 | Split / compact keyboard modes | Implemented | `full`, `compact`, `split` |
| 047 | Resize and opacity controls | Implemented | SeekBars in Settings |
| 048 | Save keyboard prefs per profile | Implemented | Stored on `DosProfileEntity` |

## Touch, Mouse, and Controller Input (049–060)
| ID | Feature | Status | Notes |
|---|---|---|---|
| 049 | Absolute / relative touch-to-mouse | Implemented | Toggleable in emulator & Settings |
| 050 | Single-tap left click | Implemented | `GestureDetector` |
| 051 | Configurable double-tap behavior | Implemented | Settings switch |
| 052 | Long-press right click | Implemented | `GestureDetector.onLongPress` |
| 053 | Two-finger right-click gesture | Implemented | Settings switch |
| 054 | Trackpad / relative drag mode | Implemented | `mouseMode = "relative"` |
| 055 | Mouse sensitivity setting | Implemented | Settings SeekBar |
| 056 | Mouse capture toggle & release | Implemented | Mouse control bar button |
| 057 | Show/hide cursor | Partial | Requires active SDL2 cursor path |
| 058 | USB/Bluetooth mouse pointer support | Implemented | `OnGenericMotionListener` |
| 059 | Game controller input APIs | Partial | Gamepad/DPAD forwarded in `dispatchKeyEvent` |
| 060 | Map controller buttons to DOS keys | Partial | Schema field `controllerMapJson` reserved; UI editor not implemented |

## DOS and Hardware Configuration (061–080)
| ID | Feature | Status | Notes |
|---|---|---|---|
| 061 | Section-based configuration editor | Implemented | 7 tabs in `ConfigEditorActivity` |
| 062 | Preserve unknown config entries | Implemented | Lossless `DosBoxConfig` parser + unit tested |
| 063 | Parse and validate before applying | Implemented | `DosBoxConfig.validate()` |
| 064–071 | CPU type/core/cycles/RAM/machine/video/SB | Implemented | Real upstream-supported values |
| 072 | MIDI device selection | Partial | Defaults to `none`; optional libs disabled |
| 073 | Joystick configuration | Implemented | `joystick.joysticktype` |
| 074 | Mouse configuration | Implemented | `sdl.sensitivity` |
| 075 | Keyboard layout/locale config | Implemented | `dos.keyboardlayout` |
| 076 | DOS country/code-page config | Implemented | `dos.country` |
| 077 | Startup command & autoexec editor | Implemented | Dedicated `Autoexec` tab |
| 078 | Reset config to safe defaults | Implemented | Auto-backup created first |
| 079 | Per-profile backup and restore | Implemented | `config_backups/*.bak` |
| 080 | Raw `dosbox-x.conf` editor | Implemented | Monospace `Raw .conf` tab |

## Drive and File Manager (081–096)
| ID | Feature | Status | Notes |
|---|---|---|---|
| 081 | SAF file picker integration | Implemented | Zero broad storage permissions |
| 082 | Select folder for DOS C: drive | Implemented | `OpenDocumentTree` |
| 083 | Map folder to DOS drive letter | Implemented | `A`–`F` selector |
| 084 | Mount/unmount via config autoexec | Implemented | Synced into `[autoexec]` |
| 085 | Floppy image mounting | Partial | Stages image & generates `imgmount`; needs core |
| 086 | HDD image mounting | Partial | Stages image & generates `imgmount`; needs core |
| 087 | ISO CD-ROM mounting | Partial | Stages image & generates `imgmount`; needs core |
| 088 | CUE/audio track mounting | Partial | CUE selection supported; companion tracks require native build |
| 089 | Show drive letter, source, media type | Implemented | `DriveAdapter` |
| 090 | Eject/unmount removable media | Implemented | Switch + remove button |
| 091 | Import files into app DOS storage | Implemented | `SafStorageManager.stageUriToPrivateStorage` |
| 092 | Export files via SAF | Implemented | `CreateDocument` streaming copy |
| 093 | Copy, rename, delete in app DOS area | Implemented | `DriveManagerActivity` (move not implemented separately) |
| 094 | Show available storage & warn large files | Implemented | Warning at >100 MB |
| 095 | Validate file existence before mounting | Implemented | `ProfileValidationActivity` |
| 096 | Remember persisted SAF permissions | Implemented | Detects revoked permissions |

## Display, Audio, MIDI, and Advanced (097–130)
| ID | Feature | Status | Notes |
|---|---|---|---|
| 097–101 | Aspect ratio, scaling modes, rotation | Implemented | Settings + config keys |
| 102–106 | Resolution, scaler, filtering, overscan, V-Sync | Partial | Config persisted; rendering requires `libSDL2.so` |
| 107–108 | Screenshot capture & export | Not implemented | Explicitly informs user until SDL2 surface is active |
| 109 | SDL2 Android audio output | Partial | Requires built `libSDL2.so` |
| 110 | Master volume control | Implemented | Persisted + passed to `NativeBridge.setMasterVolume` |
| 111 | Separate music/effects volume | Not implemented | Awaits core mixer hooks |
| 112 | Audio focus handling | Implemented | `AudioFocusRequest` in `EmulatorActivity` |
| 113–117 | Buffer, SB, GUS, PC speaker, Tandy config | Partial | Config written; audio requires core |
| 118–120 | MIDI, FluidSynth SoundFont, MT-32 ROMs | Not implemented | Disabled in native configure; no copyrighted ROMs |
| 121–122 | Save/load states & slots | Not implemented | Explicitly disabled until verified natively |
| 123 | Printer redirection | Not implemented | Disabled (`--disable-printer`) |
| 124 | NE2000 networking / modem | Not implemented | Disabled (`--disable-slirp`) |
| 125 | PC-98 / AX / DOS-V machine modes | Partial | Config option exposed; needs Android core test |
| 126 | 3dfx / Glide emulation | Not implemented | Not compiled on target ABI |
| 127 | FLAC/MP3/WAV/OGG/Opus CUE audio | Not implemented | Audio decoder libs not linked |
| 128 | Long filenames / FAT32 DOS 7+ | Partial | Depends on built DOSBox-X core |
| 129 | Built-in DOSBox-X tools documentation | Implemented | Linked in docs/README; no fake equivalents |
| 130 | Diagnostics & capability report | Implemented | `DiagnosticsActivity` |
