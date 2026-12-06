# Touhou 10: Mountain of Faith (TH10) — Native Android Integration Plan & Architecture

## 1. Upstream Foundation & Reuse Strategy

This integration brings **Touhou 10: Mountain of Faith (v1.00a)** natively to `TH-Android-Launcher` using **`saekaze/th10-switch`** (pinned as a Git submodule at `android/app/src/main/cpp/th10-upstream`, commit `a75770404838c71a59c36e1d6d933107f345a72c`, release `1.00a-r7`), which is built directly on **`Ritosa2333/th10`**'s clean C++17 reimplementation of the original TH10 engine.

### What Is Reused Verbatim

All core game logic, deterministic math, platform adapters, rendering, audio mixing, font rendering, and Switch-port optimizations are compiled directly from `android/app/src/main/cpp/th10-upstream`:

| Upstream Path | Responsibility | Android Reuse |
| :--- | :--- | :--- |
| `game/*.cpp`, `game/*.hpp` | Core TH10 gameplay, ECL scripts, ANM sprites, bullets, lasers, spell cards, replays, score data, THA1 archive & LZSS codec (excluding legacy wasm freestanding stubs `LegacyBridge.cpp`, `LegacyCallbacks.cpp`, `Exports.cpp`, `Freestanding.cpp`) | Compiled verbatim with `-O2 -ffp-contract=off -fno-strict-aliasing -fno-exceptions -fno-rtti` and `TH_NATIVE_PLATFORM=1 TH_SDL3=1` |
| `platform/*.cpp`, `platform/*.hpp` | Game-side application state machine, startup, title, world, HUD, audio worker, fonts, replay files | Compiled verbatim |
| `rebuild/machine.hpp`, `rebuild/third_party/softfloat.c` | Berkeley SoftFloat x87 80-bit emulation (`SOFTFLOAT_FAST_INT64;INLINE_LEVEL=5`) for bit-exact RNG/replay determinism | Compiled verbatim |
| `portable/sdl/Renderer.cpp`, `Shaders.hpp`, `ResampleShader.hpp`, `FrameCadence.hpp`, `GraphicsState.hpp`, `RenderCommands.hpp`, `AssetPixelFormat.hpp` | Shared SDL2 + OpenGL ES 3.0 renderer with precompiled combiner programs and 4:3 letterboxing | Compiled from a configure-time patched copy (Android fullscreen landscape window, LP64 pointer casts, mobile tile-GPU buffer replacement & depth invalidation) |
| `portable/input/KeyboardMap.inc`, `MotionTrack.hpp`, `TouchController.hpp` | Key mappings, continuous analog `MotionTrack`, touch gesture helper | Compiled verbatim |
| `src/AudioHost.cpp` | DirectSound-compatible ring/stream mixer on bundled `miniaudio.h` + SDL2 `SDL_QueueAudio` | Compiled verbatim |
| `src/FileHost.cpp` | POSIX stdio file I/O separating read-only `paths().data` and writable `paths().save`, with 64 KiB `setvbuf` buffering for `thbgm.dat` | Compiled verbatim |
| `src/FontHost.cpp` | CP932/GBK decoding (`cp932_table.hpp`, `cp936_table.hpp`) + FreeType glyph rasterization with per-size 8192-glyph cache | Compiled from a configure-time patched copy (adds Android system font fallback paths and removes hard `std::abort()` on missing font) |
| `src/GraphicsHost.cpp`, `src/TimeHost.cpp` | Typed native graphics bridge (`TH_NATIVE_PLATFORM=1`) and monotonic/wall-clock providers | Compiled verbatim |

### Preserved Switch-Port Performance Optimizations

- **One tick per frame, no catch-up bursts** (`7cd9afb` / `1.00a-r7`): avoids the multi-tick cascade that froze spell-card captures.
- **Fast child animation spawn** (`9a798b2`): avoids linear full-list scans during heavy bullet-to-item conversion.
- **Bit-exact floating-point determinism**: `-ffp-contract=off` prevents AArch64 FMA contraction from diverging from x86/x87 replay/RNG math.
- **Prewarmed GLES3 shader combiner families**: avoids mid-gameplay shader compilation stutters.
- **64 KiB buffered `thbgm.dat` streaming**: avoids tiny syscall stalls while reading BGM PCM chunks.
- **Mobile GLES3 optimizations** (applied at configure time to `Renderer.cpp`): per-batch `glBufferData` buffer replacement & cached VAO attribute setup (`#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)`), plus `glInvalidateFramebuffer` on the offscreen depth attachment before `glBlitFramebuffer` to avoid tile-memory depth writeback on Adreno/Mali GPUs.

---

## 2. Switch-to-Android Architecture Mapping

| Subsystem | `saekaze/th10-switch` (Horizon OS) | `TH-Android-Launcher` (Android ARM64) |
| :--- | :--- | :--- |
| **Entry & Process** | `src/main.cpp` (`touhou10.nro` via `devkitA64` / `libnx`) | `android/app/src/main/cpp/th10_android_main.cpp` compiled into `libth10.so`, hosted by `Th10GameActivity` (`org.libsdl.app.sdl2.SDLActivity`) in an isolated process `android:process=":th10"` |
| **SDL2 & FreeType** | `devkitPro` portlibs (`SDL2`, `freetype`) | Reuses the already-vendored `SDL2::SDL2` (`libSDL2.so`, Java glue in `org.libsdl.app.sdl2`) and `Freetype::Freetype` built by `th06_engine.cmake` / `sdl3_build.cmake` — zero duplicate SDL2 or FreeType builds |
| **OpenGL ES 3** | Horizon Mesa/Nouveau GLES3, 1280×720 fullscreen | Android EGL + `GLESv3`, `sensorLandscape` immersive fullscreen, live EGL surface dimensions queried in `Renderer::commit()`, centered 4:3 pillarboxed upscale with `#000000` bars |
| **Storage & Paths** | `sdmc:/switch/touhou/touhou10/` (`src/Platform.cpp`) | `th10_android_platform.cpp`: read-only data in `<filesDir>/games/th10`, writable saves in `<filesDir>/saves/th10` (`th10.cfg`, `scoreth10.dat`, `replay/`, `snapshot/`, `th10-android.log`, `last_error.txt`) — never cache storage |
| **Font Resolution** | `msgothic.ttc` -> Switch `plGetSharedFontByType` | `<filesDir>/games/th10/msgothic.ttc` (user-supplied MS Gothic if imported; otherwise app-bundled OFL `MPLUS1p-Regular.ttf` installed by `BundledFont`, with Android `/system/fonts/` fallback) |
| **Touch Controls** | Switch touch screen -> `TouchController` | Shared launcher `TouchBoardView` (`Th10TouchBoard.kt`, configurable left/right handedness, tap-to-toggle Focus, Shoot, Auto-Shoot toggle, Bomb, Pause, Pause-menu vertical drag scroller) + direct 360° analog steering into `app->world->motion.target(1, x, y)` |
| **Hardware Input** | `libnx` `PadState` (`padUpdate`) | SDL2 `SDL_GetKeyboardState` (hardware keyboards) + SDL2 `SDL_GameController` hotplug (Bluetooth/USB controllers) mapped into TH10's `InputSnapshot` (`direct[0]`, `legacy[0]`, arrows) |
| **Audio & Focus** | `miniaudio` + `SDL_QueueAudio` | Same `src/AudioHost.cpp` (`miniaudio` + `SDL_QueueAudio`), gated by Android `AudioManager` `AudioFocusRequest` (`USAGE_GAME` / `CONTENT_TYPE_MUSIC`) and background lifecycle (`sdl_audio_pause`) |
| **Lifecycle** | `appletMainLoop()`, `appletSetFocusHandlingMode` | `SDL_APP_WILLENTERBACKGROUND` / `SDL_APP_DIDENTERBACKGROUND` (save state, pause audio, clear held inputs, halt rendering), `SDL_APP_WILLENTERFOREGROUND` / `SDL_APP_DIDENTERFOREGROUND` (resume rendering/audio if focused, reset clock delta), `SDL_WINDOWEVENT_FOCUS_LOST`, `SDL_QUIT` / `SDL_APP_TERMINATING`, plus single-instance `std::atomic<bool>` guard |
| **Error Reporting** | `consoleInit` + wait for `+` | Writes `<saveDir>/last_error.txt` and logs to Android `logcat` + `th10-android.log`; `MainActivity` consumes and displays the failure banner cleanly on return |

---

## 3. Verified Game Asset Requirements

Requirements below were verified directly against `th10-upstream`'s source code (`game/ArchiveLifecycle.cpp`, `game/ResourceCodec.cpp`, `game/WaveReader.cpp`, `platform/Startup.cpp`, `src/FileHost.cpp`, `src/FontHost.cpp`):

| File | Required? | Binary Format / Verification | Storage Destination |
| :--- | :--- | :--- | :--- |
| **`th10.dat`** | **Required** (blocks Play if absent or invalid) | Encrypted **`THA1`** archive (`v1.00a`). First 16 bytes decrypt via `transform_resource(..., 0x1b, 0x37, 16, 16)` to magic `0x31414854` (`"THA1"`), `unpacked_len = hdr[1] - 0x075bcd15`, `packed_len = hdr[2] - 0x3ade68b1`, `entry_count = hdr[3] + 0xf7e7f8ac`. Footer index at `file_size - packed_len` decrypts via `(0x3e, 0x9b, 0, 128, packed_len)` and LZSS-decompresses to `entry_count` 4-byte-padded name + `(offset, size, reserved)` entries. | `<filesDir>/games/th10/th10.dat` |
| **`thbgm.dat`** | **Optional** (never blocks Play; game runs with SFX only when absent) | Touhou PCM music stream container (`ZWAV` magic `0x5641575A`, > 16 bytes), indexed by `../../bgm/thbgm.fmt` inside `th10.dat` and streamed directly through `FileHost` / `WaveReader`. | `<filesDir>/games/th10/thbgm.dat` |
| **`msgothic.ttc`** | **Optional** (system/bundled replaceable) | Valid TrueType/OpenType font or collection (`ttcf`, `0x00010000`, `OTTO`, `true`, `typ1`). User-supplied `msgothic.ttc` always takes priority; when absent, `BundledFont` supplies OFL `MPLUS1p-Regular.ttf` under `msgothic.ttc`. | `<filesDir>/games/th10/msgothic.ttc` |
| **`scoreth10.dat`**, **`th10.cfg`** | **Optional** (user progress/config seed files) | Copied into private save storage if present in the imported folder, or created automatically by the engine on first run. | `<filesDir>/saves/th10/` |

No copyrighted Touhou assets are committed, bundled, or requested from users. `scripts/check-apk.sh` enforces that the built APK contains zero `.dat`/`.pak`/`.rpy`/audio/non-bundled font files.

---

## 4. Launcher Integration Points

TH10 integrates cleanly into the existing `TH-Android-Launcher` architecture without altering TH06–TH09:

- **Catalog & Theme**: `TitleCatalog` (`LauncherTheme.kt`) adds `th10` (`TH10`, `2007`, `"Mountain of Faith"`, original non-copyrighted autumn-shrine `R.drawable.th10_poster`).
- **Registry & Importer**: `GameRegistry.kt`, `FolderImport.kt`, `FolderGameImporter.kt`, `Th10ImportRules.kt`, `Th10InstallValidation.kt`, `Th10LaunchConfig.kt`, `Th10Native.kt`, `BundledFont.kt`, `FontInstaller.kt`, `LaunchReport.kt`, `MainActivity.kt`, `LauncherScreens.kt`.
- **Native Validation**: `th10_archive_validator.{hpp,cpp}` compiled into `libth06_validation.so` (JNI: `Th10Native.isValidContentArchive`, `Th10Native.isValidBgmArchive`) and exercised in `native/CMakeLists.txt` via `th10_archive_validator_test.cpp` using synthetic `THA1` and `ZWAV` fixtures.
- **Native Engine Build**: `android/app/src/main/cpp/th10_engine.cmake` included by `CMakeLists.txt`, building `libth10.so` with 16 KiB ELF `PT_LOAD` alignment (`-Wl,-z,max-page-size=16384`).
- **CI & Packaging**: `.github/workflows/android.yml`, `.github/workflows/android-release.yml`, and `scripts/check-apk.sh` initialize/verify the pinned `th10-upstream` submodule, run native + JVM tests, build the universal ARM64 APK, and verify `libth10.so` ABI, 16 KiB alignment, and JNI symbol exports.

---

## 5. Licensing & Attribution

All upstream licenses are preserved in `THIRD_PARTY_LICENSES/`:
- `saekaze/th10-switch` Switch-port adaptations: **CC0 1.0** (`THIRD_PARTY_LICENSES/th10-switch-CC0-1.0.txt`)
- `Ritosa2333/th10` core C++ engine & SDL host: **MIT License** (`THIRD_PARTY_LICENSES/th10-Ritosa2333-MIT.txt`)
- Berkeley SoftFloat 3e (`rebuild/third_party/softfloat.c`): **BSD-3-Clause** (`THIRD_PARTY_LICENSES/SoftFloat-3e-BSD-3-Clause.txt`)
- `miniaudio`, `stb_image`, `stb_vorbis`, `SDL2`, `FreeType`: notices in `THIRD_PARTY_LICENSES/` (`miniaudio-MIT-or-PD.txt`, `stb_image-MIT-or-PD.txt`, `stb_vorbis-MIT-or-PD.txt`, `SDL-zlib.txt`, `FreeType-FTL.txt`).
