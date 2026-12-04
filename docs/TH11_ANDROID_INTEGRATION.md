# Touhou 11: Subterranean Animism (TH11) — Native Android Integration

## 1. Upstream Base Selection & Architecture

This integration brings **Touhou 11: Subterranean Animism (v1.00a)** natively to `TH-Android-Launcher` using **`saekaze/th11-switch`** (pinned as a Git submodule at `android/app/src/main/cpp/th11-upstream`, commit `085668b174145a96849532f87dc3b6d0f2eb4acf`), which wraps **`Ritosa2333/th11`**'s portable C++17 gameplay engine and SDL2/GLES3 renderer.

### Reused Unmodified From `th11-upstream`
- `game/*.cpp` / `game/*.hpp`: Complete TH11 gameplay engine, ECL/ANM/STD/SHT loaders, partner shot types (`pl00a..c`, `pl01a..c`), bullets, lasers, spell cards, replays (`.rpy` / `.rpyx`), scores (`scoreth11.dat`), config (`th11.cfg`), and `THA1`/LZSS archive decoder — compiled with `-O2 -ffp-contract=off -fno-strict-aliasing -fno-exceptions -fno-rtti -DTH_NATIVE_PLATFORM=1 -DTH11_DEVELOPMENT_HARNESS=0`.
- `src/{GraphicsDevice,AudioDevice,BgmStream,FontDevice}.cpp`: Shared GLES3 device adapter, `miniaudio` no-device software mixer feeding SDL2 queued audio, direct `thbgm.dat` streaming with `thbgm.fmt` loop points, and persistent `fontcache/` glyph caching.
- `scripts/gen_cp932.py`: Generates `cp932_table.inc` at CMake build time.

### Replaced / Adapted For Android (Build-Tree Only; Submodule Kept Clean)
- **Entry & Isolated Process:** `android/app/src/main/cpp/th11_android_main.cpp` compiled into `libth11.so`, hosted by `Th11GameActivity` (`org.libsdl.app.sdl2.SDLActivity`) in isolated `android:process=":th11"`.
- **Storage & Logging:** `android/app/src/main/cpp/th11_android_platform.cpp` routes read-only data to `<filesDir>/games/th11` and writable saves (`scoreth11.dat`, `th11.cfg`, `replay/`, `snapshot/`, `fontcache/`, `th11-android.log`, `last_error.txt`) to `<filesDir>/saves/th11` using atomic temporary-file writes.
- **GLES3 & EGL Surface Lifecycle:** `android/app/src/main/cpp/th11_engine.cmake` stages build-tree patches to `portable/sdl/Renderer.cpp` (Android fullscreen landscape window, live `eglQuerySurface` drawable query, per-batch `glBufferData` replacement + VAO setup for mobile Adreno/Mali GPUs, explicit `std::uintptr_t` pointer casts, and `glInvalidateFramebuffer` on depth before final 4:3 blit).
- **Fonts:** User-supplied `msgothic.ttc` and optional `msmincho.ttc` take priority; otherwise `BundledFont` provides OFL `MPLUS1p-Regular.ttf` as `msgothic.ttc`, with Android `/system/fonts/` fallbacks patched into staged `FontBaker.cpp`.
- **Touch & Gamepad Controls:** `Th11TouchBoard.kt` feeds continuous 360° analog steering directly into `battle->player_input.movement` (`touch_mode = 1`, playfield target coordinates), switches to 2D 4-way `MenuScroller` during pause/game-over/name-entry screens, and pairs with SDL2 hardware keyboards and `SDL_GameController` hotplug.
- **Lifecycle & Audio Focus:** `AudioDevice::suspend(bool)` pauses SDL2 audio on Android audio-focus loss or background transitions; gameplay auto-pauses and persists `scoreth11.dat` and `th11.cfg` on background and clean exit.

## 2. Game Data Requirements (`th11.dat` + Optional Files)

| File | Required? | Format & Validation | Destination |
| :--- | :--- | :--- | :--- |
| **`th11.dat`** (or `th11e.dat`/`th11c.dat`) | **Required** | `THA1` archive (`v1.00a`), verified via `th11_archive_validator.cpp` (rejects TH10/TH12 `.ver` markers and requires TH11 sentinels such as `pl00a.sht`/`default.ecl`/`th11_*.ver`). | `<filesDir>/games/th11/th11.dat` |
| **`thbgm.dat`** | **Optional** | `ZWAV` streaming PCM music archive (> 16 bytes). Absence never blocks Play. | `<filesDir>/games/th11/thbgm.dat` |
| **`msgothic.ttc`**, **`msmincho.ttc`** | **Optional** | TrueType/OpenType font or collection (`ttcf`, `0x00010000`, `OTTO`, `true`, `typ1`). Falls back to bundled OFL `MPLUS1p-Regular.ttf`. | `<filesDir>/games/th11/` |
| **`scoreth11.dat`**, **`th11.cfg`** | **Optional** | Optional progress/config seed files copied if present. | `<filesDir>/saves/th11/` |

No copyrighted Touhou game assets are committed or packaged in the APK.

## 3. Licensing
- `saekaze/th11-switch` glue/scripts: **CC0-1.0** (`THIRD_PARTY_LICENSES/th11-switch-CC0-1.0.txt`)
- `Ritosa2333/th11` core C++17 engine & SDL renderer: **MIT** (`THIRD_PARTY_LICENSES/th11-Ritosa2333-MIT.txt`)
- `miniaudio`: **MIT-0 / Public Domain** (`THIRD_PARTY_LICENSES/miniaudio-MIT-or-PD.txt`)
- `SDL2` (**zlib**) and `FreeType` (**FTL / GPLv2**): shared with existing Android build.
