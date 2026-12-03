# TH09 Architecture & Feasibility Audit (`Ritosa2333/th09` -> Native Android)

## 1. Executive Summary

**Verdict: Go — Direct Native Android Integration Is Feasible Without Rewriting the Engine.**

Auditing `https://github.com/Ritosa2333/th09` (pinned at commit `e1d44cf4a7eb13eecfacfed5120f112b058d8e7c`) shows that the game core (`th09_web/cpp/game/`) is a self-contained, portable C++17 reimplementation of *Touhou 9: Phantasmagoria of Flower View* (v1.50a) with **zero Emscripten, WebAssembly, browser, JavaScript, or x86-emulation dependencies**.

Even better, its platform layer uses **SDL3**, **SDL3_ttf**, **OpenGL ES 3.0**, **miniaudio**, **stb_image**, and **stb_vorbis** — and `TH-Android-Launcher` **already builds and ships `libSDL3.so` and `libSDL3_ttf.so`** (plus FreeType and OpenGL ES 3.0) for TH07.

By compiling the upstream C++17 game core (`th09_web/cpp/game/*.cpp`) and shared GLES3 renderer (`portable/sdl/Renderer.cpp`) into an isolated native library **`libth09.so`** hosted in a dedicated **`android:process=":th09"`** SDL3 `Activity` (`Th09GameActivity`), TH09 integrates cleanly into the existing Kotlin/Compose launcher with:
- Zero WebView or browser runtime.
- Zero regression risk to TH06 (`libth06main.so` / SDL2), TH07 (`libmain.so` / SDL3), or TH08 (`libth08.so` / Rust `:th08`).
- Direct native reading of user-supplied `th09.dat` (PBGZ) and `thbgm.dat` (ZWAV raw 44.1 kHz 16-bit stereo PCM with exact `thbgm.fmt` loop points).

---

## 2. Existing `TH-Android-Launcher` Architecture Audit

| Layer | Existing Pattern | Notes for TH09 Integration |
| :--- | :--- | :--- |
| **App & UI** | Kotlin + Jetpack Compose M3 (`MainActivity.kt`, `LauncherScreens.kt`, `LauncherTheme.kt`) | Add `th09` to `TitleCatalog`, `GameRegistry`, `MainActivity`, and `LauncherScreens` with zero redesign of existing TH06–TH08 screens. |
| **Game Registry & Importer** | Android SAF (`OpenDocumentTree`) via `FolderImport.kt`, `FolderGameImporter.kt`, per-title `*ImportRules.kt` & `*InstallValidation.kt`, private storage `<filesDir>/games/<id>/` and `<filesDir>/saves/<id>/` | Follow `Th08ImportRules` / `Th08InstallValidation` pattern with dedicated `Th09ImportRules`, `Th09InstallValidation`, and native `th09_archive_validator.cpp` in `libth06_validation.so`. |
| **Fonts** | `FontStore` (`files/font/msgothic.ttc`) + `BundledFont` (`assets/font/MPLUS1p-Regular.ttf`, SIL OFL 1.1) | Reuse identically for TH09 (`msgothic.ttc` preferred; falls back to `MPLUS1p-Regular.ttf`). |
| **Native Build & Packaging** | `android/app/src/main/cpp/CMakeLists.txt` (NDK 28.2.13676358, CMake 3.22.1, `arm64-v8a`, 16 KiB ELF alignment) + `native/CMakeLists.txt` (host CTest validators) + `scripts/check-apk.sh` | Add `th09_engine.cmake` reusing `SDL3::SDL3` and `SDL3_ttf::SDL3_ttf` from `sdl3_build.cmake`; add `th09_archive_validator_test` to `native/CMakeLists.txt`; extend `scripts/check-apk.sh` to verify `libth09.so` and TH09 JNI exports. |
| **Touch & Input** | Shared `TouchBoard.kt` / `TouchBoardView.kt` (smooth 360° analog stick, tap-to-toggle Focus, Auto-shoot, Bomb, Pause + engine-backed pause-menu scroller) | Subclass `TouchBoardView` in `Th09TouchBoard.kt` forwarding SDL3 keys + continuous 360° vector (`android_move_vector`) + pause-menu state query. Hardware keyboards and 1P/2P gamepads continue through SDL3 events directly. |
| **Process Isolation** | TH08 runs in `android:process=":th08"` | Run `Th09GameActivity` in `android:process=":th09"` extending `org.libsdl.app.SDLActivity` (`getMainSharedObject() -> "libth09.so"`, `getLibraries() -> ["SDL3", "SDL3_ttf", "th09"]`), completely isolating globals, GL context, and `SDL_main` from TH07's `libmain.so`. |
| **CI & Release** | `.github/workflows/android.yml` (`native-tests` + `android`, debug APK artifact `Touhou Launcher.zip`) and `.github/workflows/android-release.yml` (`dist/Touhou-Native-Android-Universal.apk` + `SHA256SUMS.txt`) | Initialize pinned `th09-upstream` submodule in both workflows without altering existing TH06/TH07/TH08 jobs. |

---

## 3. Upstream `Ritosa2333/th09` Architecture & Component Map

Pinned commit: `e1d44cf4a7eb13eecfacfed5120f112b058d8e7c` (2026-10-07).

### 3.1 Reusable Core Components (Pure Portable C++17 — Zero Browser Dependencies)

| Directory | Contents | Portable? |
| :--- | :--- | :--- |
| `th09_web/cpp/game/` | Complete TH09 v1.50a simulation & presentation: `Archive.cpp`, `ResourceCrypt.cpp`, `Lzss.cpp`, `AnmRenderer.cpp`, `EclVm.cpp`, `GameBattle.cpp`, `GameWorld.cpp`, `GameSession.cpp`, `GameResources.cpp`, `GamePresentation.cpp`, `GameConfiguration.cpp`, `Player.cpp`, `PlayerMotion.cpp`, `CpuPlayer.cpp`, `BulletManager.cpp`, `EnemyManager.cpp`, `ExAttack.cpp`, `Dialogue.cpp`, `Ending.cpp`, `TitleMenus.cpp`, `TitleMusic.cpp`, `TitleRankings.cpp`, `TitleReplays.cpp`, `InGameMenus.cpp`, `ReplaySession.cpp`, `ScoreFile.cpp`, `SoundEffects.cpp`, `MusicCatalog.hpp`, `NetworkInput.hpp`, `KeyboardInput.hpp`. | **100% portable C++17** (`-fno-exceptions -fno-rtti`). Zero `<emscripten.h>` or JS references. |
| `portable/sdl/` | `Renderer.hpp/.cpp` (GLES 3.0 sprite/mesh batcher, fixed-function D3D8 combiner shader generator, triangle resampler), `Shaders.hpp`, `ResampleShader.hpp`, `FrameCadence.hpp`, `third_party/{miniaudio.h,stb_image.h,stb_vorbis.h}`. | **99% portable.** Only 1 `EM_JS` (`touhou_clip_control`, unused for TH09 `version==9`), 2 Wasm `export_name` wrappers (`sdl_canvas`/`sdl_pump`), and hardcoded `640x480` blit in `Renderer::commit()` need Android adaptation. |
| `portable/input/` | `TouchController.hpp`, `MotionTrack.hpp`, `KeyboardMap.inc`. | **100% portable C++17.** |
| `th09_web/cpp/sdl/GraphicsDevice.cpp` | Surface registry, PNG/JPG decoding via `stb_image`, texture uploads, wraps `touhou::sdl::Renderer`. | **99% portable.** Only 1 line calls `SDL_SetHint(SDL_HINT_EMSCRIPTEN_KEYBOARD_ELEMENT, ...)` — guarded for non-Emscripten builds. |

### 3.2 Browser-Specific Components Replaced on Android

| Upstream File | Browser/Emscripten Dependency | Native Android Replacement |
| :--- | :--- | :--- |
| `th09_web/cpp/sdl/Application.cpp` | `<emscripten.h>`, `<emscripten/html5.h>`, `emscripten_request_animation_frame_loop`, 4 `EM_JS` hooks (`th09_browser_frame`, `th09_network_result`, `th09_network_request`, `th09_network_send`), hardcoded `/th09.dat` & `/save/...` Emscripten MEMFS/IDBFS paths, `TH09_EXPORT` Wasm exports. | `android/app/src/main/cpp/th09_android_main.cpp`: native `SDL_main` event/cadence loop (`SDL_PollEvent` + `FrameCadence` + `SDL_DelayNS`), real Android private paths (`<filesDir>/games/th09/`, `<filesDir>/saves/th09/`), Android lifecycle pause/resume/audio-suspend, `last_error.txt` crash reporting, `TouchBoard` 360° analog hook, and JNI callbacks for netplay & pause-menu state. |
| `th09_web/cpp/sdl/Assets.cpp` | Opens hardcoded `"/th09.dat"` in Emscripten VFS. | `android/app/src/main/cpp/th09_android_assets.cpp`: opens `<dataDir>/th09.dat` directly via `Archive`, with optional `<dataDir>/thpatch/<name>` loose-file overlay support. |
| `th09_web/cpp/sdl/AudioDevice.cpp` | Loads pre-converted `/music/<stem>.ogg` via `stb_vorbis` and pumps a WebAudio-friendly `miniaudio` / SDL audio stream. | `android/app/src/main/cpp/th09_android_audio.cpp`: native SDL3 audio stream (`SDL_OpenAudioDeviceStream`) + `miniaudio` PCM decoder reading **lossless 44.1 kHz 16-bit stereo PCM directly from retail `thbgm.dat`** using `thbgm.fmt`'s exact `(offset, intro, total)` loop points (with optional fallback to `<dataDir>/music/<stem>.ogg` if present, and graceful silent BGM if absent). |
| `th09_web/cpp/sdl/FontDevice.cpp` | Opens `/fonts/msgothic.ttc`, `/fonts/cp932.bin`, and `/fonts/blend.bin`. | `android/app/src/main/cpp/th09_android_font.cpp`: computes the 128 KiB `blend` RGB555 4-bit coverage table in memory at startup (exact arithmetic, zero external file), loads `<dataDir>/cp932.bin` (generated deterministically on device from Android's built-in `MS932` charset by `Th09Cp932Table.kt`), and opens `<dataDir>/msgothic.ttc` (user font or bundled `MPLUS1p-Regular.ttf`). |
| `portable/sdl/Renderer.cpp` | `<emscripten.h>`, `EM_JS(touhou_clip_control)`, hardcoded `glBlitFramebuffer(..., 0, 480, 640, 0, ...)`, `sdl_canvas` export. | Configure-time guarded patch in `th09_engine.cmake`: guards `<emscripten.h>`/`EM_JS`/`sdl_canvas` under `#ifdef __EMSCRIPTEN__`, adds `#include <GLES3/gl3.h>`, uses `SDL_WINDOW_FULLSCREEN` on Android, and blits into a centered aspect-preserving 4:3 viewport inside `SDL_GetWindowSizeInPixels(window, &w, &h)` with black pillarboxes. |
| `th09_web/sdl-runtime/netplay.mjs` | Browser `WebSocket` client connecting to `/netplay` JSON relay (`th09_web/scripts/netplay-relay.mjs`). | `Th09NetplayClient.kt`: native Kotlin RFC 6455 WebSocket client over `Socket`/`SSLSocketFactory` preserving the exact upstream JSON protocol (`create`, `join`, `room`, `prepare`, `ready`, `start`, `input`, `hash`, `result`, `leave`, `ended`) wired directly to `NetworkInput` via JNI. |
| `th09_web/launcher/`, `th09_web/scripts/`, `th09_web/reference/` | Web launcher, Node.js tooling, Emscripten build scripts, dev reference oracle. | **Not compiled or shipped** in Android builds. |

---

## 4. Assets, Formats & Importer Specification (Verified From Source)

Every filename and format below was verified directly from `th09_web/cpp/game/` and `th09_web/scripts/prepare-assets.py`:

- **Required retail file:** `th09.dat`
  - Container: **PBGZ** archive (`magic = "PBGZ"`, encrypted 12-byte header with cipher `{0x1b, 0x37, 12, 0x400}` and biases `(123456, 345678, 567891)`, LZSS-compressed table encrypted with `{0x3e, 0x9b, 0x80, 0x400}`).
  - Verified TH09 internal entries (distinguishing TH09 from TH08's PBGZ `th08.dat`): `thbgm.fmt`, `title01.anm`, `text.anm`, `ascii.anm`, `etama.anm`, `enemy.ecl`, `pl00.sht`..`pl15.sht`, `musiccmt.txt`, `title00.png`.
  - No extraction required: `Archive::open_index` reads `th09.dat` directly on demand.
- **Optional retail music file:** `thbgm.dat`
  - Format: `ZWAV` magic (`"ZWAV"`) containing raw 44,100 Hz 16-bit signed stereo PCM streams at byte offsets/intro-lengths/total-lengths specified by the 52-byte records in `thbgm.fmt` inside `th09.dat` (19 tracks: `th09_00`..`th09_17` plus `th07_09`, `th07_10_b`, `th08_12`).
  - Optional: missing `thbgm.dat` never blocks launch (SFX from `th09.dat` continue normally).
- **Optional retail font:** `msgothic.ttc`
  - Optional: falls back cleanly to TH-Android-Launcher's bundled SIL OFL 1.1 `MPLUS1p-Regular.ttf`.
- **Optional user saves:** `score.dat`, `th09.cfg` (copied to `<filesDir>/saves/th09/` if present during import without overwriting newer saves).
- **Unconfirmed / Out-of-scope variants:** Non-v1.50a retail releases (e.g., v1.00a) or third-party repacked archives have not been tested against real retail files and are marked unverified until tested with user-owned files.

---

## 5. Multiplayer Architecture Audit

- **Mode 1 — Single-Player Story / Extra / Match vs CPU:** Handled natively in C++ (`CpuPlayer.cpp`, `GameSession.cpp`).
- **Mode 2 — Local 2-Player Versus:** Handled natively in C++ (`TitleMenus` versus mode `0`, paired keyboard/controller sampling in `th09_android_main.cpp` via SDL3 keyboard + dual gamepads).
- **Mode 3 — Online 2-Player Versus:** Upstream implements deterministic lockstep input exchange (`NetworkInput.hpp`: `lead = 6` frames default, 512-frame ring buffer, 16-bit key mask + optional touch motion `(enabled, x, y)`, periodic 120-frame FNV-1a state hash verification) over a JSON WebSocket relay (`th09_web/scripts/netplay-relay.mjs`, endpoint `/netplay`).
  - Preserved natively via `Th09NetplayClient.kt` + JNI hooks into `NetworkInput` in `libth09.so`.
  - **Explicit Scope Boundary:** Compatible with the upstream `Ritosa2333/th09` `/netplay` WebSocket relay protocol; **not** wire-compatible with the original Windows DirectPlay / third-party Adonis/caster UDP netplay tools. Live two-device gameplay requires a user-reachable relay URL and retail `th09.dat`, and remains pending real-device verification.

---

## 6. Licensing & Compliance Audit

- `TH-Android-Launcher` is licensed under **GPL-3.0-only**.
- Every compiled TH09 component is permissive/GPL-3.0-compatible:
  - `Ritosa2333/th09` (`th09_web/cpp/game/`, `portable/`): **MIT** (declared in upstream root `README.md`; note: upstream has no standalone root `LICENSE` file — attribution & full MIT text preserved in `THIRD_PARTY_LICENSES/th09-upstream-MIT.txt`).
  - TH08-derived codec (`th09_web/cpp/licenses/th08-reference-MIT.txt`): **MIT**.
  - `miniaudio.h`, `stb_image.h`, `stb_vorbis.h`: **MIT / Public Domain** dual-licensed.
  - `SDL3`, `SDL3_ttf`: **zlib** (already shipped by TH07).
  - `FreeType`: **FTL / GPL-2.0+** (already shipped by TH07).
- `th09_web/launcher/` (GPL-3.0) and `th09_web/scripts/` (`ws`, MIT) are **excluded** from Android builds.
- **Zero copyrighted Touhou game assets** are committed, generated, or packaged into the APK, CI artifacts, or Releases. `scripts/check-apk.sh` enforces this strictly on every build.

---

## 7. Blockers & Implementation Plan

**Critical blockers found:** **None.**

**Implementation Phases (proceeding immediately):**
1. **Native Engine (`libth09.so`):** Pin `th09-upstream` submodule (`e1d44cf4a7eb13eecfacfed5120f112b058d8e7c`), write `th09_engine.cmake`, `th09_android_assets.cpp`, `th09_android_audio.cpp`, `th09_android_font.cpp`, `th09_android_main.cpp`, and `th09_archive_validator.{hpp,cpp}` (+ host CTest).
2. **Android Platform & Multiplayer:** Add `Th09GameActivity.java` (`:th09` process), `Th09TouchBoard.kt`, `Th09NetplayClient.kt`, `Th09Cp932Table.kt`, `Th09Native.kt`, `Th09LaunchConfig.kt`.
3. **Importer & Launcher UI:** Add `Th09ImportRules.kt`, `Th09InstallValidation.kt`, wire TH09 into `FolderImport`, `FolderGameImporter`, `GameRegistry`, `FontStore`, `BundledFont`, `LauncherTheme`, `LauncherScreens`, `MainActivity`, and `AndroidManifest.xml`.
4. **Build, CI & Docs:** Update `scripts/check-apk.sh`, `.github/workflows/android.yml`, `.github/workflows/android-release.yml`, write `docs/TH09_ANDROID_PORT.md`, `docs/TH09_IMPORT_FORMAT.md`, `docs/TH09_MULTIPLAYER.md`, and verify via full GitHub Actions CI.
