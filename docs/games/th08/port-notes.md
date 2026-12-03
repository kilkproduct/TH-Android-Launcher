# TH08 native Android port notes

## Selected upstream and evaluation

The integrated TH08 engine is [`kauri-off/th08-rs`](https://github.com/kauri-off/th08-rs), release `v0.2.1`, exact commit `7eb235211e71de8d48906908195bfd66ca75068d`, pinned as git submodule `android/app/src/main/rust/th08-upstream` (`GPL-3.0-or-later`).

### Audit summary

- **Gameplay completeness:** Clean-room Rust reimplementation of Touhou 8: Imperishable Night (1.00d). Covers the full game loop: main menu, team/solo character selection (all 12 shot types), difficulty selection, Stages 1–6A/6B + Extra, Human/Youkai gauge, Time Orbs / Night Clock, Spell Cards, Last Spells, Last Words, Spell Practice, dialogue, endings, Music Room, replays, `score.dat`, and `th08.cfg`. Upstream verifies determinism across 1,010 replays.
- **Renderer and Android lifecycle:** `wgpu` 30 + `winit` 0.30 (`android-native-activity` / vendored `android-activity`) hosted in an isolated `NativeActivity` (`Th08GameActivity` in `android:process=":th08"`). On Android `Suspended`, drops the GPU surface, pauses audio, freezes logic, and writes `score.dat` from a `World` clone (preserving RNG determinism); on `Resumed`, recreates the surface and opens the in-game Port Menu over the paused stage frame; on quit, flushes logs and exits `:th08` cleanly (`libc::_exit(0)`) so relaunches always start a fresh `winit` event loop without affecting the launcher, TH06, or TH07.
- **Input and touch controls:** Built-in GPU-rendered touch overlay (`src/platform/touch.rs`) supporting floating stick (`stick`), relative drag (`drag`), and fixed stick (`fixed`), auto-fire, hold/toggle focus, bomb, pause, skip, safe-area insets, Android system-gesture exclusion (`Th08GestureExclusion`), API 33+ predictive Back (`Th08BackBridge`), plus gamepad/keyboard support. The launcher's **Left-handed controls** setting (`TouchPreferences.HANDEDNESS`) is synchronized automatically on every launch via `saves/th08/launch.cfg` (`touch_side = left|right`), while preserving any custom touch layout configured in TH08's in-game Port Menu.
- **Audio:** `cpal` 0.18.2 (`realtime` AAudio LowLatency on Android) streaming `thbgm.dat` (raw PCM, `ZWAV` v1 format `0x800`) or `thbgm.pak` (Ogg Vorbis via `lewton`), decoding `se_*.wav` SFX from `th08.dat` via `hound`, and MIDI fallback via `rustysynth`. Audio pauses on `Focused(false)` / `Suspended`, and `Th08GameActivity` manages Android `AudioManager` focus (`AUDIOFOCUS_GAIN`).
- **Fonts:** `th08-render` loads `font` from `launch.cfg` first (pointing at the player's `msgothic.ttc` or the app's bundled SIL OFL 1.1 `MPLUS1p-Regular.ttf` staged into `filesDir/games/th08/msgothic.ttc`), falling back to Android system CJK fonts (`/system/fonts/NotoSansCJK-Regular.ttc`, etc.).

## Pristine submodule and build-tree patches

No files inside `android/app/src/main/rust/th08-upstream` are modified. Gradle's `buildTh08Native` task invokes `scripts/build-th08-android.py`, which stages a build-tree copy under `android/app/build/th08-rust-src`, applies four anchor-checked patches (failing the build if any upstream anchor changes), and builds `libth08.so` for `aarch64-linux-android` (API 26) with explicit `-C link-arg=-Wl,-z,max-page-size=16384` 16 KiB ELF alignment:

1. **`src/lib.rs` (private storage isolation):** Routes game assets to `filesDir/games/th08` and saves/config/logs/replays (`port.cfg`, `launch.cfg`, `score.dat`, `th08.cfg`, `replay/`, `th08.log`, `last_error.txt`) to `filesDir/saves/th08`; removes legacy external-storage fallback and APK-bundled game-data loading.
2. **`src/platform/back.rs`:** Binds predictive-back JNI bridge to `org.touhou.android.Th08BackBridge`.
3. **`src/platform/gestures.rs`:** Binds gesture-exclusion JNI helper to `org.touhou.android.Th08GestureExclusion`.
4. **`src/gameimport.rs`:** Namespaces optional JNI import entrypoint to `Java_org_touhou_android_Th08Native_importCall`.

## Private storage layout and archive validation

- **Game data:** `filesDir/games/th08/`
  - Required: `th08.dat` (PBGZ archive containing `th08_0100d.ver` and `thbgm.fmt`) or repacked `th08.pak` (`T8PK` v1 kind `1`).
  - Optional: `thbgm.dat` (`ZWAV` v1 format `0x800`) or repacked `thbgm.pak` (`T8PK` v1 kind `2`), `msgothic.ttc`, seed `score.dat`, seed `th08.cfg`.
- **Saves, config, logs, replays:** `filesDir/saves/th08/` (`port.cfg`, `launch.cfg`, `score.dat`, `th08.cfg`, `replay/`, `th08.log`, `last_error.txt`).
- **Native validator (`pbgz_validator.cpp` in `libth06_validation.so`):** Independently written C++17 bounded validator invoked from Kotlin via `Th08Native` before committing any imported file. Decrypts the 12-byte biased PBGZ header and file table, runs bounded LZSS decompression, checks entry bounds, and verifies `th08_0100d.ver` + `thbgm.fmt`. Also validates `T8PK` content/BGM pack headers and TH08 `ZWAV` `0x800` BGM headers (rejecting TH07's `0x700` `thbgm.dat`).
- **Crash and failure reporting:** Before launch, `MainActivity` clears stale `saves/th08/last_error.txt`; on resume, any error written by `:th08` is surfaced on TH08's card and packaged with `saves/th08/th08.log` into the copyable `LaunchReport`.

## Verification status

- **Native C++ validator tests:** Verified locally and in CI (`pbgz_validator_test`, synthetic PBGZ/T8PK/ZWAV fixtures).
- **TH08 Rust format tests:** Executed in CI (`cargo test --locked -p th08-formats`).
- **JVM unit tests:** Verified in CI (`Th08ImportRulesTest`, `Th08InstallValidationTest`, `Th08LaunchConfigTest`, `LaunchReportTest`, `FolderImportTest`, `FontStoreTest`).
- **ARM64 Android APK build & static verification:** Built and verified in CI (`libth08.so` AArch64, PT_LOAD >= 16 KiB alignment, `ANativeActivity_onCreate`/`android_main` export, `Th08Native` JNI exports, zero bundled game data, `zipalign -c -P 16`).
- **Physical-device runtime / playtest:** Not yet verified on physical Android hardware with retail user-imported TH08 data. Title rendering, gameplay, touch overlay, BGM/SFX audio output, suspend/resume, and return-to-launcher require on-device verification.
