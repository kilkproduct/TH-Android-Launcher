# Touhou 12: Undefined Fantastic Object (`TH12`) — Native Android Integration

## Upstream Engine Selection

- **Submodule:** `android/app/src/main/cpp/th12-upstream` -> `https://github.com/saekaze/th12-switch`
- **Pinned Commit:** `c13dd01b66f561485b171219031f57148766d7c0`
- **License:** `CC0-1.0` (Switch/SDL2 port & build glue), `MIT` (Tweet-META / Ritosa2333 core reconstruction), `MIT-0 / Public Domain` (`miniaudio`), `zlib` (`SDL2`), `FTL / GPL-2.0+` (`FreeType`). Notices preserved under `THIRD_PARTY_LICENSES/`.
- **Runtime:** Pure native C++20 (`libth12.so`, `arm64-v8a`, 16 KiB ELF page alignment) linked against shared `libSDL2.so`, static `Freetype::Freetype`, `GLESv3`, and `EGL`, isolated in `android:process=":th12"` (`Th12GameActivity`).

## Deterministic Core & Build Flags

`th12_engine.cmake` compiles `core/game/*.cpp` and `core/wasm/Exports.cpp` with the exact upstream deterministic flags required for replay and simulation parity:

- `-std=c++20`
- `-O2`
- `-ffp-contract=off`
- `-fno-strict-aliasing`
- `-fsigned-char`

`cp932_table.inc` is generated at build time via `th12-upstream/scripts/gen_cp932.py`.

## Android Platform Adaptation (Pristine Submodule)

All Android adaptations keep `th12-upstream` unmodified:

- **`th12_android_platform.cpp`:** Replaces Switch `src/Platform.cpp` with private storage paths (`filesDir/games/th12`, `filesDir/saves/th12`), atomic file writes (`*.tmp` + `rename`), logcat + `th12-android.log`, and `last_error.txt` crash/error handoff.
- **`th12_android_main.cpp`:** SDL2/GLES3 entry point (`SDL_main`), locked 60 Hz simulation pacing (prevents 2x speed on 90/120 Hz Android screens), audio focus & lifecycle suspend/resume, auto-pause + `scoreth12.dat` save on backgrounding, multitouch + gamepad + keyboard input handling, and JNI hooks (`nativeSetPaths`, `nativeSetAudioFocus`, `nativeSetTouchVector`, `nativeIsInPauseMenu`, `nativeIsInGameplay`).
- **Build-tree staged patches (`th12_engine.cmake`):**
  - `src/TextRaster.cpp`: Android `/system/fonts/` CJK fallbacks behind user `msgothic.ttc`/`msmincho.ttc` and bundled M PLUS 1p.
  - `src/Game.hpp`: non-ABI-altering inline lifecycle hooks (`set_audio_suspended`, `save_now`, `is_in_gameplay`, `is_in_pause_menu`).
  - `src/Archive.cpp`: checks optional `<dataDir>/thpatch/<basename>` English translation overlay ahead of `th12.dat` without mutating user archives.
  - `src/Renderer.cpp`: uses unsynchronized `glMapBufferRange(GL_MAP_WRITE_BIT | GL_MAP_UNSYNCHRONIZED_BIT)` with `glBufferSubData` fallback to avoid Adreno/Mali streaming stalls.

## Game Files Import & Strict Validation

TH12 reads its sound-effect table (60 records), bullet-type table (31 rows), and camera planes directly from `th12.exe` (v1.00b), so **both `th12.dat` and `th12.exe` are strictly required**:

| File | Requirement | Validation |
| :--- | :--- | :--- |
| `th12.dat` (or `th12e.dat`/`th12c.dat`) | **Required** | Native THA1 decrypt + LZSS index + TH12 sentinel verification (`th12*.ver` / `pl02a.sht`+`pl02b.sht` / core files, cross-title `.ver` rejection) |
| `th12.exe` (or `th12e.exe`/`th12c.exe`) | **Required (v1.00b)** | Native PE32 + v1.00b VA table verification (`0x4af280` bullets, `0x4ae5a0`/`0x4aea50` 60 sound records `se_*.wav`, `0x4a3e14` camera planes) |
| `thbgm.dat` (root or `BGM/`/`music/`) | Optional | `ZWAV` magic & size check; absent or mismatched file never blocks Play |
| `msgothic.ttc` / `msmincho.ttc` | Optional (recommended) | TrueType/OpenType magic header check; falls back to bundled M PLUS 1p |
| `scoreth12.dat` / `th12.cfg` | Optional seed | Preserved in private save directory (`filesDir/saves/th12`) across updates |

## Verification Scope

- **CI / Host-Verified:** C++20 native validators (`th12_archive_validator_test`), upstream `Archive`/`ExeTables`/`Profile` host integration tests (`th12_engine_host_test`), JVM unit tests (`Th12ImportAndValidationTest`, `ThcrapPatchTest`, `TranslationInstallerTest`, `LauncherUiLogicTest`), Android lint, ARM64 `assembleDebug`, and `scripts/check-apk.sh` (verifying `libth12.so`, JNI exports, `SDL_main`, 16 KiB ELF alignment, and zero bundled copyrighted game files).
- **Pending Real-Device & Original-Data Verification:** End-to-end runtime testing on physical ARM64 Android hardware with legitimate user-supplied Touhou 12 v1.00b game files (all 6 stages + Extra, UFO collection mechanics, boss patterns, BGM streaming/looping, replays, and `thpatch` English overlay rendering).
