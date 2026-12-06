# Touhou Android Native Collection — Architecture Audit and Roadmap

**Audit date:** 2026-11-28 (UTC)  
**Scope:** source-level audit of the three required GitHub repositories, focused public-source discovery for TH07–TH20, and the requested architecture, compatibility, translation, legal, build, test, and rollout plan.  
**Repository status at audit time:** this checkout initially contained only a one-line `README.md`; this report was the first project deliverable. No engine or Android application had been modified, built, or tested at that point.

> **Current-state correction (2026-11-28):** The remainder of this file is a historical source audit and contains superseded TH08-first/Phase 1 recommendations. The current user direction is pre-Phase 3: TH08 must not be integrated until gates A–E pass. The current engine inventory and evidence are in [`engine-catalogue.md`](engine-catalogue.md), discovery protocol in [`engine-discovery.md`](engine-discovery.md), live test state in [`testing/th06.md`](testing/th06.md), and the top-level README. This branch removed its TH08 integration files/submodule entry; Android CI and release workflows have been rewritten for the current TH06/TH07 pre-Phase-3 scope, but those edits still require build/CI validation. Do not use historical recommendations below as current authorization.

> **Historical executive conclusion (preserved from the prior audit):** this is a multi-engine integration and game-porting program, not a launcher project. The most credible first playable is TH08 from `kauri-off/th08-rs`, which already has Android packaging, a Kotlin/Compose launcher/importer, ARM64 build checks, user-data import, translation tooling, and a claimed complete game implementation. Keep that engine intact and add a very thin host contract around it. Do not declare TH06 playable from `cng605568-art/th06-android`: its own README explicitly says it currently runs a test stage and lacks original stages, enemies, bosses, dialogue, menus, and BGM. The other TH06 candidate is more game-complete in design but has a legacy 32-bit assumption, an old Android build configuration, contradictory/stale packaging wiring, and archive status. No single game engine can be treated as compatible with the others.

## 1. Decision summary

1. **Phase 1 is complete for the three required source trees, at source-review level.** This report does not claim device, gameplay, or reproducible local build validation.
2. **Use a single Android application ID and app shell**, but keep each game engine as a separate, independently versioned native module. Load only one game engine per game session; isolate in a separate process if a plugin requires incompatible global state, graphics, or runtime assumptions.
3. **Select TH08 as the first integrated playable**, because `th08-rs` states that all modes, stages, endings, saves/replays, audio, and Android gameplay are present and has a dedicated Android APK build path. These are upstream claims backed by extensive replay tests and CI checks; a collection milestone still requires our own signed-off ARM64 handset gameplay run.
4. **Preserve TH06 SDL2 (`CNTianQi233/th06-sdl2`) as a possible second engine candidate, not as the first foundation.** It is an SDL2/C++ port of the community reconstructed TH06 source with multiple renderers and Android work, but README claims a 32-bit pointer assumption, armv7-only APK, archived maintenance, and game assets staged from a Windows build directory. Review and prove a clean user-data-only ARM64 build before adoption.
5. **Keep `cng605568-art/th06-android` as a distinct experimental TH06 engine module.** It is a clean C++20/SDL2/GLES3 Android app with excellent modern PBG3/PKGL reader and ARM64 CI, but only implements a stress/test stage—not the original game. Its repository has no declared project license, so its code is not reusable absent an explicit license grant.
6. **Use English patch availability as translation-data discovery, not a promise of native compatibility.** Touhou Patch Center currently marks English as over 95% coverage for TH06–TH20, but that says nothing by itself about translation patch licensing, compatibility with an engine, missing UI/art text, or the Steam TH06 New Classic format. TH08 already integrates a THCRAP-compatible pack path on Android; evaluate that implementation before generalizing.
7. **Do not advertise unimplemented titles.** The game registry can show future titles as “planned,” but a game becomes “Ready to play” only after its specific importer, validation, engine, localization fallback and gameplay gates pass.

## 2. Method and evidence boundaries

- Cloned shallow working copies of the three specified public repositories and inspected their current default-branch source, build configuration, workflows, tests, manifests, and license files/metadata. Clone snapshots: `th08-rs` `fdbe46695a62b29e4c36324debdf2602b6741ad2`; `th06-sdl2` `01642ba2690a6ab559e29268f5e1c1ed322e9e82`; `th06-android` `dcd27f10bfeaaddb9fcb42210026d21385853c31`.
- Checked GitHub API metadata, open issues, available releases and branches for the three projects. TH08 latest visible release was `v0.1.6` (2026-11-12); TH06 SDL2 has releases including `Archived-fix1.1.0` and explicitly says it is archived; TH06 Android has a `v1.0` release (2026-11-14). A GitHub release is not proof of complete gameplay or validation on a physical device. TH06 Android’s open issues #30–32 propose a shared native core/TH06 module, a TH07 PBG4/ZWAV skeleton and a TH08 skeleton, respectively; #29 proposes downloading THPatch diffs and names CC BY-SA 3.0 attribution. They are open proposals, not verified merged code or legal proof. TH06 SDL2’s only open issue is a non-technical compliment; TH08’s visible open issue requests THRotator/portrait rotation and does not alter the architecture findings.
- Read the Touhou Patch Center translation progress, patch listing and English story-translation category. Its translation table defines the “complete” column as **languages with >95% coverage**. It is an upstream coverage signal, not a certification of all dialogue, menus, endings, graphics, or patch legal terms.
- Public source discovery found TH07 and TH09 decompilation/reconstruction work, TH10/TH11 reconstruction projects, and a TH20 reconstruction that explicitly says it does not build a playable game. These candidates were not cloned or reviewed line-by-line and are **discovery leads only**, not adoption recommendations. For games without audited source below, “none verified” means none was verified in this bounded audit; it is not a claim that no project exists anywhere.
- No Android SDK/NDK build, emulator run, device run, import of real game data, or gameplay completion was performed as part of this audit. No original copyrighted game data was downloaded or used.

## 3. Mandatory repository audits

### A. `kauri-off/th08-rs` — strongest native Android/gameplay foundation

**Project identity and state.** The upstream README calls this an unofficial clean-room Rust reimplementation, not affiliated with Team Shanghai Alice, and explicitly says it contains no game data and requires user-owned `th08.dat` + `thbgm.dat` (or `.pak` alternatives) [README lines 7–9, 16–25](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/README.md#L7-L25). It describes frame-accurate logic, full stages (including Extra), all shot types, UI, dialogue, replays, endings, music room and BGM; the README reports comparisons against community replays and sessions [lines 34–80](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/README.md#L34-L80). Treat “complete” and replay parity as upstream-reported evidence; this audit did not independently rerun those game-data tests.

**Architecture.** It is not “Rust engine + Kotlin UI only.” It is a Cargo workspace with separate Rust crates for TH08 game logic, binary formats, output/draw lists, rendering, audio, UI, repacking/import, THCRAP patches, replay and tooling; see the [crate map](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/docs/ARCHITECTURE.md) and root [layout](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/README.md#L110-L128). Its core deliberately separates game logic from the window, sound and filesystem [README lines 82–93](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/README.md#L82-L93). The current renderer is WGPU/winit; the audio crate uses CPAL and pure-Rust Vorbis decoding; TH08 format work is specific to its own `th08` archive and the PBG/THBG paths, not a generic Touhou engine.

**Android entry and lifecycle.** Android uses a Kotlin launcher Activity and a Rust `NativeActivity` game Activity, in a distinct `:game` process [Android manifest lines 12–33](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/android/app/src/main/AndroidManifest.xml#L12-L33). Rust exports winit’s `android_main`, initializes logcat/crash handling, reads app-private paths, selects imported data and manages process-level game-loop constraints [Rust entry lines 74–130](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/src/lib.rs#L74-L130). `GameActivity.kt` handles immersive mode, Android Back and configuration callbacks [source](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/android/app/src/main/java/org/th08/port/GameActivity.kt). Since the NativeActivity/winit event loop cannot simply be entered a second time in the same process, the manifest retains many configuration changes, and the code handles “one game Activity at a time”; preserve/test these lifecycle rules rather than wrapping it as an ordinary reusable View.

**UI/import/storage.** The host screen is Kotlin + Jetpack Compose (Material3) and starts the Rust game Activity. The Android importer selects the user’s two data files, calls Rust through a JNI entry point, runs a cancellable/progress-reporting repack/conversion job, checks outcomes such as wrong file, version, space, failure and cancellation, and stores converted files below `filesDir/game`; see [`GameImport.kt`](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/android/app/src/main/java/org/th08/port/GameImport.kt#L82-L220), [`LauncherActivity.kt`](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/android/app/src/main/java/org/th08/port/LauncherActivity.kt#L45-L118), and Rust [`gameimport.rs`](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/src/gameimport.rs). SAF document selection and private-copy/repack are established patterns; do not copy TH08’s file list or repacker as universal collection code. The app also contains per-game (currently TH08-only) settings, save, replay, stats, and translation screens.

**Input/render/audio.** It has Android touch overlay customization, safe-area/gesture support and platform input mapping under `src/platform/`; audio is engine-side with Android CPAL/AAudio configured as a target dependency. WGPU/winit is a useful implementation precedent, not a shared renderer abstraction. Its own Android activity/process can remain a thin per-engine host while launcher Compose remains shared.

**Build/CI/tests/ARM64.** `android/app/build.gradle.kts` defaults to `arm64-v8a`, uses a custom CargoBuild task to build `libth08.so` for each ABI, and sets min SDK 26 [lines 1–8, 21–56, 150–162](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/android/app/build.gradle.kts#L1-L56). The Android build script explicitly maps `arm64-v8a` to `aarch64-linux-android` [script lines 1–26](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/tools/android/cargo_android.sh#L1-L26). Its check workflow includes fmt, cargo-deny, clippy, workspace tests, wasm checks and an Android target check using pinned NDK 27.1; it explicitly separates tests requiring user game data/GPU from no-data CI [workflow lines 1–5, 21–38, 78–135](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/.github/workflows/check.yml#L1-L5). Release workflow assembles an APK and validates native libraries. There are hundreds of unit-test annotations, but the existence of tests and an Android cross-compile do not replace a device gameplay gate.

**License/dependencies.** The repository declares GPL-3.0-or-later; README says distributed binaries use Slint’s GPL-3.0-only option, so binaries are GPL-3.0-only while the source remains GPL-3.0-or-later [license note](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/README.md#L125-L128). It has `Cargo.lock`, `deny.toml` and CI license/advisory checks. Direct notable dependencies include winit, WGPU, CPAL, encoding_rs and optional native codecs; a new combined distribution must review the **resolved** dependency tree and notices rather than extrapolate from the top-level license. Its English pack pipeline and code are reusable as a TH08 adapter only, not the translation-content rights.

**Reuse recommendation.** Reuse patterns (and, if legally/architecturally acceptable, source) for a Kotlin/Compose launcher, SAF importer UX, app-private file lifecycle, progress/cancel/error state, Android ARM64 Cargo task wiring, game Activity boundary, test strategy, and translation-pack inventory. Keep `th08-core`, its file formats, renderer, audio, game settings, native input and repacker within the TH08 engine module. Do not “generalize” its world/game model into other titles.

### B. `CNTianQi233/th06-sdl2` — real legacy TH06 port candidate, integration risks

**Project identity/status.** README identifies a cross-platform port of TH06 v1.02h built on the community-reconstructed source, with D3D8/Win32 systems replaced by SDL2 and renderer backends [lines 17–29](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/README.md#L17-L29). It describes SDL2_mixer audio, image loading, PBG3, encoding, touch input, Android and CMake [lines 41–52](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/README.md#L41-L52). The README says it is now in archive mode and will not be actively maintained [lines 3–8](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/README.md#L3-L8).

**Engine/render/audio/input.** This is not the small C++ test-stage foundation in repository C. It contains TH06-specific game classes (`GameManager`, `Stage`, `EclManager`, `EnemyManager`, `Player`, `AnmManager`, menus, endings, results, replay, score and music room), PBG3 parsing, `IRenderer`, desktop GL, GLES2 and optional Vulkan, plus SDL2 and Android touch-specific source. The README’s project map and “other features” inventory documents those code areas [lines 111–160](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/README.md#L111-L160). It claims game engine replacement from a reconstructed source, but exact gameplay parity, stage completeness and current runtime quality were not independently verified here. Android-specific input includes `AndroidTouchInput.cpp`, touch buttons and Java overlay support; `ANDROID_TOUCH_PORT_PLAN.md` itself lists several missing interaction pieces at that plan’s revision, so confirm current implementation against device behavior rather than assuming all plans shipped.

**Android build/data reality.** README calls for NDK 21.4/JDK17, says the game structures assume `sizeof(void*) == 4`, and says the APK is `armeabi-v7a` only [lines 54–63, 91–109](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/README.md#L54-L63). The Android Gradle file confirms `abiFilters 'armeabi-v7a'`, compile/target SDK 34, NDK 21.4, Gradle plugin 8.1.1 and an Android assets sync task [Gradle lines 3–28, 61–126](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/android/app/build.gradle#L3-L28). That task copies `.DAT` files and BGM from a `build_sdl2/Release` directory to APK assets. This is a **serious product-policy conflict**: the collection must never bundle original game assets. CI in this snapshot builds Windows projects, not the Android APK [workflow](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/.github/workflows/ci.yml); the README’s Android build wiring points CMake at `android/SDL2_src`, `SDL2_image_src`, and `SDL2_mixer_src`, which were not present in the inspected shallow tree. Therefore the old Android project is not accepted as reproducible ARM64-ready simply because it exists. The archive format and pointer-width assumptions must be audited/ported safely, not “fixed” by changing a compiler flag.

**Tests/build.** Tests include a small PBG3 archive test and other host test code, while CI is primarily Windows build/decomp workflows; no ARM64 APK release path or Android-specific CI job was identified in this snapshot. It has many potential build and optional platform dependencies (SDL2, SDL2_image/mixer, Dear ImGui, Vulkan/volk/VMA, zstd, rapidjson, Detours, munit). Avoid bringing all desktop extras into the collection APK.

**License/reuse.** GitHub metadata and `LICENSE` designate the repo CC0-1.0. The README credits the community reconstruction and lists SDL2 (zlib), Zstd (BSD), stb_image (public domain), bcdec (MIT) and other dependencies [lines 163–167](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/README.md#L163-L167). CC0 on the repo does not waive rights in the original game or third-party code; confirm upstream provenance and embedded license notices before copying. The engine itself may be retained as a separate TH06 module if source/build/legal review passes.

**Reuse recommendation.** Candidate TH06 game logic, format knowledge, and possibly its own rendering/audio abstractions should remain inside a TH06 engine module. Do not reuse its Gradle app, game asset sync behavior, renderer stack wholesale, or assume pointer-size conversion is safe. Its README states its Android APK is 32-bit, so it does **not** meet this product’s ARM64 primary target today.

### C. `cng605568-art/th06-android` — modern Android archive/rendering foundation, not original-game implementation

**Status and scope.** README calls it a “TH06 Android Port (engine foundation)” and says C++20 + SDL2 + OpenGL ES 3, user-supplied data, no game files in repo/APK [lines 1–7](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/README.md#L1-L7). The honest capability boundary is explicit: it currently runs a test stage with a player, shots/bombs, graze/hit and generated bullet patterns; “not yet” are original stages, enemies, bosses, dialogue, menus and BGM [lines 9–25](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/README.md#L9-L25). It is **not yet playable TH06** and should never be catalogued as such.

**Android shell and native entry.** It has a small Java Activity to choose a folder using `ACTION_OPEN_DOCUMENT_TREE`, persist read permission and scan the selection [ImportActivity lines 20–63, 91–133](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/app/src/main/java/io/github/cng605568art/th06/ImportActivity.java#L20-L63). The importer keeps SAF access and reads data in place; it does not make an app-private verified copy, provides no robust game/version/integrity status beyond archive scanning, and enables “Play” even with no data to run its demo [lines 109–172](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/app/src/main/java/io/github/cng605568art/th06/ImportActivity.java#L109-L172). CMake builds `libSDL2.so` and `libmain.so`; SDLActivity invokes `SDL_main()` [CMake lines 1–4, 22–49](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/app/src/main/cpp/CMakeLists.txt#L1-L49), and native `main` constructs `th06::App` [main.cpp](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/app/src/main/cpp/src/main.cpp#L1-L10). The Java/Kotlin UI and storage patterns are plain Android, not Compose.

**Rendering/audio/input/archive support.** SDL2 is built as a shared library, engine rendering uses GLES3, app manifest requires GLES3 [manifest lines 4–9](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/app/src/main/AndroidManifest.xml#L4-L9) (see repository commit links; use current README’s CMake for canonical build wiring). Audio initializes an SDL audio mixer, but README says BGM is not played. Virtual touch controls are represented as SDL virtual controllers, with physical input converging on the SDL input path [README lines 17–25](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/README.md#L17-L25). Archive reader supports legacy PBG3 and the newer New Classic PKGL format; direct source documents the PKGL header, name-derived XOR key and Zstd payload [PkglArchive.cpp](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/app/src/main/cpp/src/io/PkglArchive.cpp#L1-L16), while the PBG3 parser validates table bounds, decompresses LZSS and warns on checksum mismatch [Pbg3Archive.cpp](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/app/src/main/cpp/src/io/Pbg3Archive.cpp#L37-L124). Archive support is valuable for TH06 but does not create a game engine or general archive abstraction.

**Build, ARM64, tests and legal.** Its `app/build.gradle` defaults to `arm64-v8a`, min SDK 24, target/compile SDK 36, NDK r28c, CMake 3.22.1, and 16 KB page-aligned native packaging settings [build.gradle lines 13–43, 67–98](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/app/build.gradle#L13-L43). The GitHub workflow builds host tests, an Android APK, checks required libraries and signature, and checks ZIP alignment [workflow](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/.github/workflows/build.yml). Host tests include archive and engine-foundation tests, not full gameplay. No project `LICENSE` file and GitHub API metadata reported no SPDX license; README only states dependency licenses [lines 42–50](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/README.md#L42-L50). **Do not copy this project’s authored code until its copyright holder grants a clear license.** Dependency notices named in README: SDL2 zlib, Zstandard BSD, stb_image public domain, bcdec MIT.

**Open roadmap issue review.** The repository’s open [issue #30](https://github.com/cng605568-art/th06-android/issues/30) describes a proposed `engine/native/` split into SDL-free core and SDL host, with TH06 as a module; [issue #31](https://github.com/cng605568-art/th06-android/issues/31) proposes a TH07 PBG4/ZWAV module skeleton; [issue #32](https://github.com/cng605568-art/th06-android/issues/32) proposes a TH08 status-screen skeleton; and [issue #29](https://github.com/cng605568-art/th06-android/issues/29) proposes on-demand THPatch diff downloads, text-only coverage, and CC BY-SA 3.0 attribution. All were still open in the checked issue metadata. The inspected checkout does not contain the proposed `engine/native/`, `th07/` or `th08/` modules. Treat this as a possible roadmap/architecture signal only—not implemented capability, completed tests, or a verified translation license. If evaluating that branch later, inspect the merge commits and license notices first.

**Reuse recommendation.** Treat archive parser, Android NDK/Gradle workflow, 16 KB alignment practice, test-stage performance work and filesystem lessons as a technical reference. Do not transplant code without a license. If it is later relicensed compatibly, evaluate its archive parsers independently from its test-stage/game layer.

## 4. Architecture comparison

### Current repository shapes (simplified)

```text
A: th08-rs
Compose/SAF Launcher ── JNI import helpers ── Rust NativeActivity(:game)
        │                                       ├─ TH08 core/world
        │                                       ├─ TH08-specific archive/repack + THCRAP
        │                                       ├─ winit + wgpu renderer
        │                                       └─ CPAL audio / Rust input / saves
        └─ Android Gradle + Cargo task -> libth08.so (ARM64)

B: th06-sdl2
SDL Java Activity/overlay ── SDL JNI glue ── C++ reconstructed TH06 loop
                                              ├─ TH06-specific game logic + PBG3
                                              ├─ SDL2 + GLES2 / desktop GL / optional Vulkan
                                              ├─ SDL_mixer and touch/physical input
                                              └─ legacy 32-bit assumptions / old Android app

C: th06-android
Java folder picker (SAF URI) ── SDLActivity/JNI ── C++20 App
                                                   ├─ TH06 PBG3 + New Classic PKGL readers
                                                   ├─ SDL2 + GLES3, 60 Hz test-stage simulation
                                                   ├─ SDL audio mixer (no BGM yet)
                                                   └─ test stage only; no original game progression
```

### Target shape

```text
:app (one application ID)
  Kotlin + Compose launcher, registry, settings, library/import/translation UX
  Room/JSON metadata; app-private per-game data roots; storage accounting; notices
  GameProvider registry -> per-game capability and import adapter

:engine-api (small Kotlin contract + versioned C ABI/JNI structs)
  GameManifest, ImportValidator, EngineSession, status/error enums, capability flags

:engine-th08 (existing Rust engine preserved; its own NativeActivity/render loop/audio)
:engine-th06 (C++ SDL2 candidate; separate CMake target and SDL lifecycle)
:engine-th07 ... :engine-th20 (added only as each actual engine is implemented)

Optional split-install/dynamic feature only after APK size is measured; otherwise bundle ARM64
native modules but load/initialize exactly one game engine at a time. No browser or WebView path.
```

**Why one app shell:** one user-facing library, setting, import history and consistent permissions reduces install friction and stores per-game status in one place. **Why engines remain separate:** different Windows versions, archives, script interpreters, render/audio stacks, languages and licensing are real product boundaries. Commonality belongs in Android storage/import/metadata/capability contracts, not in an invented universal gameplay runtime.

### Single APK vs multiple APKs

| Choice | Advantages | Costs / constraints | Recommendation |
|---|---|---|---|
| One APK with all ARM64 `.so` modules | One install/update, stable user experience, modules can share small Kotlin API | APK growth and dependency/native-library collisions; all bundled engines incur install/download cost; mixing JNI libraries requires ABI and license review | Initial release if compressed and installed size is acceptable; measure before setting a budget. Build engine libraries as separate Gradle modules and namespace their dependencies. |
| One app with on-demand Play dynamic features | Smaller initial download; engines can be installed only when chosen | Store-specific delivery and sideload complexity; modules share app lifecycle; complicates F-Droid/direct APK | Consider only after store distribution target and size data exist. |
| Multiple APKs for each game | Engine dependencies and release cadence isolated | Conflicts with “install one app,” duplicated app UI/storage, user confusion and update burden | Reject as product default; can remain a developer/research escape hatch. |

Use a separate Android process for an engine when its event loop/render/audio globals cannot be safely stopped and restarted or it conflicts with another runtime. Do not start all engine processes at launcher startup. Verify memory release after closing a game and Android process recreation behavior on low-memory devices.

## 5. Reuse assessment

| Component | Reusable? | Constraints / decision |
|---|---|---|
| Compose launcher screens, settings and Android lifecycle lessons in A | Yes, mostly as design/source candidate | Remove TH08-only rows and flows; preserve its game Activity contract as one provider, not the generic engine. Verify GPL compatibility for the combined app. |
| SAF document selection, import progress, cancellation and app-private copy in A | Yes, conceptually and possibly code | Per-game import plans and engines decide their own required file sets, checksums, version ranges and conversions. Keep source URIs transient, never pass unsafe path guesses. |
| A’s Rust game loop, world, render, audio, replays, save files, formats | TH08-only | Do not reuse as TH06/other game logic or claim its file formats are shared. |
| B’s TH06 engine and format knowledge | Candidate for TH06 only | Isolate; verify 32-bit assumptions, license provenance, user-data-only packaging, Android NDK and complete gameplay. No unreviewed copy of root build, desktop-only dependencies or BGM asset sync. |
| B’s Android touch overlay / SDL activity | Maybe | SDL glue is tied to B’s SDL version and event path; its app build is old/armv7-only. Port only after actual device tests. Common touch UX spec can be shared, not engine input implementation. |
| C’s PBG3/PKGL logic and arm64 CI | Reference only until license clarified | Supports TH06 data parsing; not an engine and not licensed for reuse today. A format algorithm and copied implementation have different legal statuses. |
| Common archive, renderer, audio, physics abstraction | No, not before proven need | Similar concepts are not compatible file or simulation semantics. Add shared libraries only after two engines independently demonstrate stable common requirements. |
| Translation pack client | A’s TH08 integration is a candidate | Keep pack execution/rendering engine-specific; shared layer manages provider metadata, engine compatibility and installation status. Respect each patch’s license/redistribution terms. |

## 6. TH06–TH20 game compatibility matrix

**Status terminology:** “Verified source” means a concrete implementation/reconstruction lead was found, not that this collection supports the game. *Playable* requires full original title game flow on Android with user files, not a source tree, test stage, or matching binary project. Difficulty is a planning estimate, not measured effort.

| Game | Engine/source foundation | Language / Android / rendering / audio / input | Data & translation state | ARM64 / completeness / complexity / major risk |
|---|---|---|---|---|
| TH06 Embodiment of Scarlet Devil | B is TH06-specific community-source port; C is separate test-stage engine with two TH06 archive readers | B C++17 + SDL2; GLES2 + desktop GL + optional Vulkan; SDL_mixer/MIDI and SDL input/touch; Android tree old. C C++20, SDL2/GLES3, virtual touch controller; no gameplay audio | B readme lists `th06*_CM/IN/MD/ST` etc and optional `BGM/`; C recognizes 2002 PBG3 and Steam New Classic PKGL (`CM, ED, FN, IN, MD, ST, TL`). English >95% in THPatch; TH06/07 `Static_English` patch listed | B only armv7 in README and pointer-size 32 assumption; candidate likely much more game code but needs current-gameplay check. C ARM64 builds but test stage only. High complexity for B migration; very high for C game completion. Risk: 32-bit data structure assumptions, asset policy and legal provenance. |
| TH07 Perfect Cherry Blossom | Public decompilation/reconstruction leads discovered (`some100/th07`; `Cirno-Labs/th07`); reallyportable branch mentioned, not inspected | C++ / original Windows x86 architecture in decomp lead; one result says a portable branch targets iOS/Android, but unverified here; no Android renderer/audio validation | Specific file list/validators not audited. THPatch English >95%; legacy `Static_English` patch listed for TH07 | No ARM64 port verified. A matching decomp is not a portable runtime. Very high unless portable branch proves complete. Risk: reverse-engineering-to-port gap and game/version variants. |
| TH08 Imperishable Night | A is complete-game Rust reimplementation; principal candidate | Rust + Kotlin Compose; Android NativeActivity/winit; wgpu; CPAL audio; touch/gamepad/keyboard; custom app-private importer and saves/replays | `th08.dat` + `thbgm.dat`, or repacked `.pak` pair; importer validates/converts supported sources. THPatch English >95%; A has a THCRAP-based pack workflow | ARM64 target and Android CI exist; first candidate, but device gameplay/import test still required in this project. Integration complexity low–medium; shared-source extraction medium. Risk: GPL combination and engine process/lifecycle ownership. |
| TH09 Phantasmagoria of Flower View | `Cirno-Labs/th09` partial matching decomp discovered; source reconstruction candidate also listed in THPatch related landscape | C++ desktop reconstruction; no Android rendering/audio/input port verified; split-screen versus gameplay is not equivalent to TH06/08 | Per-title archives/validation unverified; English >95%, story pages listed | No ARM64 Android engine verified; incomplete decomp status in search evidence. Very high. Risk: two-player/versus systems and a different game-loop model. |
| TH10 Mountain of Faith | Public source reconstruction discovered, but its README says whole Windows i386 build graph remains open, semantic reconstruction and portability not started | C++ research source reconstruction; no verified Android graphics/audio/input/runtime | Requirements unverified per this audit; THPatch English >95% | No ARM64 port. Very high. Risk: source reconstruction not yet a full product; archive/format work and engine still needed. |
| TH11 Subterranean Animism | Public source reconstruction lead discovered; not cloned or verified | No verified Android engine, rendering, audio or touch implementation | Requirements unverified; THPatch English >95% | No ARM64 port verified. Very high. Risk: incomplete recon and game-specific script/runtime behavior. |
| TH12 Undefined Fantastic Object | No suitable native Android engine verified in this bounded source sweep | Unknown | Exact archive requirements unverified; THPatch English >95% | No ARM64 support evidence. Very high. Risk: implementation likely must begin from a new audited codebase or clean-room/spec project. |
| TH13 Ten Desires | No suitable native Android engine verified in this bounded source sweep | Unknown | Exact archive requirements unverified; THPatch English >95% | No ARM64 support evidence. Very high. |
| TH14 Double Dealing Character | No suitable native Android engine verified in this bounded source sweep | Unknown | Exact archive requirements unverified; THPatch English >95% | No ARM64 support evidence. Very high. |
| TH15 Legacy of Lunatic Kingdom | No suitable native Android engine verified in this bounded source sweep | Unknown | Exact archive requirements unverified; THPatch English >95% | No ARM64 support evidence. Very high. Risk: difficulty/point-device mechanics need faithful frame/input modeling. |
| TH16 Hidden Star in Four Seasons | Matching decomp source lead surfaced in search, but no Android/portable branch audited | C++ matching-reconstruction source; no Android runtime verified | Requirements unverified; THPatch English >95% | No ARM64 port verified. Very high. |
| TH17 Wily Beast and Weakest Creature | No suitable native Android engine verified in this bounded source sweep | Unknown | Requirements unverified; THPatch English >95% | No ARM64 support evidence. Very high. |
| TH18 Unconnected Marketeers | No suitable native Android engine verified in this bounded source sweep | Unknown | Requirements unverified; THPatch English >95% | No ARM64 support evidence. Very high. |
| TH19 Unfinished Dream of All Living Ghost | No suitable native Android engine verified in this bounded source sweep | Unknown | Requirements unverified; THPatch English >95%; some English story pages exist | No ARM64 support evidence. Very high. Risk: versus/dream-world mechanics may demand distinct simulation and test strategy. |
| TH20 Fossilized Wonders | Public source-reconstruction lead discovered; project README explicitly says reconstruction in progress and does **not yet build a playable game** | C++ research reconstruction; no verified Android engine/render/audio/input | Requirements unverified; THPatch currently lists English in >95% coverage and several ongoing variants. New title must be evaluated against its exact retail/Steam version | No ARM64 support evidence. Extremely high. Risk: incomplete reverse engineering, version churn and project/target mismatch. |

**Important interpretation:** THPatch English progress is encouraging for all 15, but does not lower engine implementation complexity. Third-party research repos may contain source reconstructed from executable semantics and are not necessarily a redistributable or clean Android engine. Audit license, intended scope, completeness, target version, and portability before each title’s Phase.

## 7. English translation matrix and policy

### Evidence and availability

Touhou Patch Center’s current [Translation progress](https://www.thpatch.net/wiki/Touhou_Patch_Center:Translation_progress) page uses columns “Languages with >95% coverage” and “Languages started & in progress.” The table lists English in the >95% column for each of TH06–TH20. The [English story translation category](https://www.thpatch.net/wiki/Category:Story_translations_(English)) lists scenario/Extra pages for TH06/07/08/10/11 and character scenarios for TH09 among the pages visible in its index. It does not itself certify ending, menu, achievement, spell-card, manual or graphics completeness for each title. Current patch listing also names `Static_English` as older static English patches for TH06 and TH07, not as a universal patch system [List of Patches](https://www.thpatch.net/wiki/List_of_Patches).

| Game | English listed >95%? | Scope/coverage finding | Format/source/license/compatibility and Android adaptation status |
|---|---:|---|---|
| TH06 | Yes | English story pages and English patch availability; not independently itemized for menus/endings/graphics here | THPatch lists legacy static English and current external patch availability. Its current notice says THCRAP support for the newly released TH06 New Classic is still being worked on. Do not assume a standard patch works with PKGL version. Legal terms are patch-specific and not cleared. |
| TH07 | Yes | Story scenario/Extra pages listed; no verified full menu/graphics coverage | `Static_English` listed. Original Windows patch compatibility does not equal this Android engine’s support. Must adapt text table/script plus any graphics separately. |
| TH08 | Yes | Story pages for all four teams and Extra are listed; upstream project integrates THCRAP-based patch/download/build path | Best first adaptation candidate. Validate installed pack version, file hashes, content/schema, translated UI geometry and Japanese fallback in the Android native renderer. Rights still need per-pack review. |
| TH09 | Yes | Many character scenario pages visible; “more than 95%” table signal | Versus game’s text and UI must be tested; patch build/format and rights not yet assessed. |
| TH10 | Yes | Coverage threshold, no per-screen inventory in this audit | Adaptation and graphics requirements unverified. |
| TH11 | Yes | Coverage threshold, no per-screen inventory in this audit | Adaptation and graphics requirements unverified. |
| TH12 | Yes | Coverage threshold, no per-screen inventory in this audit | Adaptation and graphics requirements unverified. |
| TH13 | Yes | Coverage threshold, no per-screen inventory in this audit | Adaptation and graphics requirements unverified. |
| TH14 | Yes | Coverage threshold, no per-screen inventory in this audit | Adaptation and graphics requirements unverified. |
| TH15 | Yes | Coverage threshold, no per-screen inventory in this audit | Adaptation and graphics requirements unverified. |
| TH16 | Yes | Coverage threshold, no per-screen inventory in this audit | Adaptation and graphics requirements unverified. |
| TH17 | Yes | Coverage threshold, no per-screen inventory in this audit | Adaptation and graphics requirements unverified. |
| TH18 | Yes | English listed >95% and Literal English in-progress; no full content inventory | TH06 New Classic THCRAP delay should not be generalized to TH18 or vice versa. Per-game target and current compatibility must be tested. |
| TH19 | Yes | English story pages present and English >95% | Patch rights and game-engine extraction still unverified. |
| TH20 | Yes (as of page snapshot reviewed) | Newest game; English >95% appears in current matrix, while Literal English, Yoda English and other variants remain in progress | Availability is not a content freeze or licence grant. TH20 executable/data version must match patch target. |

**Patch mechanics and legal caveat.** A THCRAP patch is an overlay/mod package with metadata, file rules/translations and sometimes image/font resources; it is not necessarily a self-contained plain text table that can be fed to an unrelated engine. The TH08 source has `crates/th08-thcrap` for patch catalog/build/virtual-file/font handling and a pack UI. That is proof of an adaptation route for TH08 only. No license for translation text/images is inferred from visibility or downloadability on thpatch.net. Do not bundle or mirror patch data until the maintainer’s license and redistributed assets are individually reviewed.

**Recommended common model:** a shared `TranslationCatalog` record with `(gameId, patchId, locale="en", patchVersion, source, licenseId/URL, targetGameVersion, contentDigest, requiredEngineApi, files, attribution, installState)`. Each engine owns its content adapter; host validates package integrity, version compatibility, install/remove, and provides Japanese fallback. Fonts must be redistributable and license-tagged. Preserve source encoding metadata and render Unicode in-engine, with font fallback, text shaping, line wrapping and overflow tests. Start with the working TH08 pack route, no cross-title runtime translation abstraction until two engines have implemented it.

## 8. User game-data import specification

### Shared flow

1. User chooses a game entry; UI shows exact title/version-specific requirement manifest from that game’s engine adapter (not a static “all games need `.dat`” rule).
2. SAF `OpenDocument` / `OpenDocumentTree` selection uses persisted grants only when the app has a continuing reason. For large data use `ContentResolver` streams and bounded copy; never depend on absolute URI path translation.
3. Candidate detection uses expected set, file magic/format parsing, archive table bounds, expected internal members, version probes and optional hashes. A filename alone is not acceptance. Add stream size and decompression limits to guard malformed input.
4. Copy into `filesDir/games/<gameId>/staging/<importId>`; progress is byte-based where possible; cancellation closes streams and removes staging; only atomically promote after all checks pass. Preserve an existing working install until replacement fully validates.
5. Store manifest/version and per-file size/hash; revalidate on launch and surface missing/corrupt/incompatible separately. A game-specific importer may retain the selected files in place only if its provider security grant, stability and engine access are tested; default is app-private managed copy.
6. Keep originals, generated translations, saves/config/replays in separate roots to permit safe uninstall/reimport and accurate storage accounting. Never send original data to CI or external services.

### Verified per-title data facts vs unknowns

| Game(s) | Verified requirement in the audited sources | Validator status / next action |
|---|---|---|
| TH06 | B README requires a collection of versioned `th06*_CM.DAT`, `_IN.DAT`, `_MD.DAT`, `_ST.DAT` etc and optional `BGM/`; C identifies 2002 PBG3 and New Classic PKGL archive sets. C’s PKGL parser knows canonical stems `th06CM`, `th06ED`, `th06FN`, `th06IN`, `th06MD`, `th06ST`, `th06TL`. | Separate validator per format/version; parse all required archive tables and expected content; discover exact complete archive set from engine source. Don’t import C’s demo-only accepted state as full game readiness. |
| TH08 | `th08.dat` + `thbgm.dat`, or `th08.pak` + `thbgm.pak`; Android importer performs conversion/repack before game load. | Reuse A’s manifest/validator only for TH08; include supported game release/revision check, file table checks, copy integrity, no-space/cancellation/re-import tests. |
| TH07, TH09, TH10–TH20 | No exact original file inventory or validator was verified in this audit. | **Unknown; do not guess.** Each engine phase must document its source version, required/optional archives, version ranges, hashes where meaningful, internal format parser and clear errors before being shown as installable. |

Shared import state enum: `NotInstalled`, `Selecting`, `Copying`, `Validating`, `ImportIncomplete`, `MissingFiles`, `Incompatible`, `Ready`, `Failed`, `Cancelled`. Show exact engine/version/data format in diagnostics. A built-in no-data demo or test stage is a developer/test affordance and must never be marked “Ready to play.”

## 9. Proposed modules and stable engine contract

### Directory/module layout recommendation

```text
android/
  app/                       # Kotlin/Compose launcher, one app ID
  core-model/                # GameId, manifest, storage/import/translation status
  storage/                   # SAF, staging/atomic promotion, size/hash, cleanup
  engine-api/                # Versioned Kotlin contracts + small C ABI header
  engine-th08/               # wrapper around preserved Rust workspace/lib/activity
  engine-th06/               # selected C++ implementation, SDL/CMake isolated
  engine-th07/ ... engine-th20/ # only after source+license+data audit
  native-common/             # only independently proven JNI/diagnostic utilities
  test-fixtures/             # synthetic archive fixtures only; no copyrighted game data
config/games/                # declarative metadata, supported versions, status/capabilities
THIRD_PARTY_LICENSES/    # per-engine, dependency and patch notices/clearance records
ci/                           # archive scanner, APK native-library/ABI verifier
```

Do **not** copy external repositories wholesale into this repo. Prefer a pinned git submodule/subtree or reproducible source fetch with exact commit, license notice, provenance and patch queue; module extraction can follow after first engine integration proves the boundary.

### Contract proposal

The Android-facing contract should be small and capability-based. Data validation remains an engine adapter because formats are title-specific.

```kotlin
interface GameEngineProvider {
  val manifest: EngineManifest // gameId, engineVersion, supported game builds, capabilities
  suspend fun inspect(selection: SafSelection): ImportPlan
  suspend fun import(plan: ImportPlan, progress: (ImportProgress) -> Unit): ImportResult
  suspend fun validate(install: GameInstall): ValidationResult
  fun createSession(host: GameHost, config: GameConfig): EngineSession
}

interface EngineSession {
  fun launch(install: GameInstall): EngineResult
  fun pause(reason: PauseReason)
  fun resume()
  fun onInput(event: InputEvent) // normalized buttons/pointer/gamepad; engine maps semantics
  fun onConfigurationChanged(config: HostConfiguration)
  fun onAudioFocusChanged(focus: AudioFocus)
  fun stop(reason: StopReason)
  fun status(): EngineStatus
  fun close() // idempotent native release; never assumes Activity survives
}
```

**Native boundary:** Kotlin callbacks and C ABI/JNI error/status values use explicit versioned structs/JSON only where small and diagnostic; never hand raw Java objects or `Surface` lifetimes to a native engine without an owner-thread contract. The engine provider may own a `NativeActivity`, SDL Activity, GL surface, Vulkan surface or Rust event loop. It must document exactly when it acquires/releases render/audio/input, app background behavior, process model, and native resources. Define required functions as `create`, `validate`, `start`, `pause`, `resume`, `input`, `configure`, `audioFocus`, `status`, `stop`, `destroy`; optional features (save-state, external controller, touch overlay, replay, translation) are capability flags rather than false universal promises.

**Why not a universal native `renderFrame()` plugin ABI now?** Winit/wgpu, SDL GLES and future engines may own event loops/surfaces differently. A lowest-common-denominator API would break actual engine behavior. First prove a boundary with the intact TH08 NativeActivity and TH06 SDL activity; use the shared Kotlin provider to route lifecycle, files and settings while each native backend owns its rendering/audio loop.

## 10. Licensing report (initial, not legal advice)

| Work/dependency | Observed license/status | Obligations/decision |
|---|---|---|
| `kauri-off/th08-rs` source/docs | GPL-3.0-or-later; distributed binaries noted GPL-3.0-only due Slint GPL-3.0-only option | Provide corresponding source and preserve GPL notices; combined launcher distribution requires GPL-compatible design. Review every transitive crate, Slint option, fonts, replay/test fixtures and downstream changes. |
| `CNTianQi233/th06-sdl2` repo code | CC0-1.0 metadata/file | CC0 does not waive rights in Team Shanghai Alice assets or third-party-derived code; audit reconstruction provenance and all vendored notices before reuse. |
| `cng605568-art/th06-android` authored code | No repository license file / GitHub SPDX license metadata observed | All rights reserved by default absent explicit grant. No copying/reuse in this collection until clarified in writing/repository license. |
| SDL2 | zlib license (C and Java glue) | Include notices; check SDL2 version, Java glue and any bundled HID components. |
| Zstandard | BSD-style license | Preserve notice and source attribution. |
| stb_image | Public domain (per C README) | Preserve origin note where required by project practice; verify exact fetched version. |
| bcdec | MIT | Include MIT notice. |
| SDL2_image / SDL2_mixer / Dear ImGui / volk / VMA / Vulkan headers / rapidjson / Detours / munit in B | Multiple upstream licenses; B README names project dependencies but a full per-file license inventory was not completed | Generate SPDX/SBOM for actual Android link set; exclude unused desktop Vulkan/ImGui/netplay pieces. Inspect transitive licenses and source distribution rules before release. |
| THCRAP / English translations / patch assets | Individual patch/source licenses not verified; page presence is not a license | Keep patch catalog metadata separate; only download through permitted client/use; do not mirror, bundle, extract/redistribute translations or graphics absent clear rights. Request maintainer permission/license and attribution for each selected patch. |
| Original Touhou game data | Copyright Team Shanghai Alice; user supplies their own files | Never add assets to Git, APK, CI, demos, screenshots, tests, logs, uploads or release artifacts. Synthetic format fixtures only. |

**Release gate:** produce a machine-readable dependency SBOM and a human-readable third-party notices bundle for each APK flavor. Verify which source files from reconstructed repositories are original clean-room/reimplementation work, derived work, or third-party content. If a project’s license is absent or provenance unclear, isolate it as an external reference and do not redistribute it.

## 11. ARM64, Android lifecycle, performance and build/CI

### ARM64 and graphics

- TH08 has explicit `aarch64-linux-android` Cargo target support and an Android NDK cross-compile CI check. This establishes a plausible ARM64 build path—not performance or complete app-install proof.
- TH06 B’s README explicitly states 32-bit pointer assumptions and `armeabi-v7a` only. Do not change `sizeof(void*)` expectation without a full data-structure/serialization audit; either keep it out of ARM64 release or fork/port and validate all archive objects, replays and simulation behavior.
- TH06 C’s C++20 code and Gradle ABI list include ARM64, but only compile/host tests and an experimental test-stage app are evidenced. GLES3 requirement may exclude older hardware; it is acceptable to establish GLES 3.0 as initial game-specific capability, not collection-wide requirement.
- Use ARM64 as initial supported ABI; optionally x86_64 for emulator/dev. Verify every packaged `.so` (`lib/<abi>/...`), page alignment for 16 KB page devices, minimum API, shared C++ runtime conflicts, SDL/wgpu Vulkan/GLES requirements and load/unload behavior. Do not promise Vulkan or GLES capabilities without device probes.

### CI baseline

1. Pin Gradle wrapper + checksum, AGP, JDK, SDK platform/build tools, NDK, CMake, Rust toolchain and Rust targets. Avoid “latest” dependency resolution.
2. Run per-module jobs keyed by changed paths (launcher, engine-th08, engine-th06 etc.); run full assembly on integration/release. Cache downloads and compiled artifacts, not game data.
3. Build shared Kotlin app and only selected engine modules; run unit tests, formatting, Kotlin lint, clippy/cargo-deny or C++ static analysis, CMake tests and archive-parser fuzz/sanitizer tests.
4. Assemble debug and release ARM64 APKs without original data. Inspect manifest and APK contents; assert no unexpected `assets/*.dat`, no game BGM/images, expected libraries per ABI, signature verification and 16 KB alignment.
5. Store a small, synthetic, legally distributable test archive fixture generated specifically for parser tests; never upload personal game data, log filenames/content, or import-directory snapshots.
6. Keep real-data replay comparison, stage/gameplay tests and device smoke runs in controlled local/device CI that uses licensed developer-owned files and uploads no data/artifacts. Document that this is not public PR CI.
7. Use workflow artifacts only for installable APKs, checksum/SBOM/notices, with short retention. A successful compile is not a gameplay compatibility badge.

### Reproducible command shape

Once module names and pinned versions land, document a root wrapper such as:

```sh
./gradlew :app:assembleDebug -PengineSet=th08
./gradlew :app:assembleRelease -PengineSet=th08
./gradlew :engine-th08:test :engine-th08:lint
./gradlew :engine-th06:test
```

Native module scripts should be deterministic and build outside tracked source. Initial TH08-specific upstream commands are `cargo xtask dist --target android-apk` (build pipeline) and `tools/android_check` (Android target check); neither is a command for this empty collection checkout.

### Measurable performance gates (set device matrix before release)

- Aim for 60 simulation ticks/s with no sustained frame-time spikes; game uses its original fixed-step behavior where appropriate, not a generic variable timestep.
- Measure cold launch to title, peak PSS during title/gameplay, APK/install size, storage-copy throughput, dropped frames, touch-to-simulation latency, audio underruns and memory after return to launcher. Set numeric budgets after first-device baseline, not before.
- Verify rendering and audio stop or pause promptly in background; no game engine remains active while in launcher; clean JNI/global refs, SDL subsystems, GPU buffers and audio streams on `close()`.
- No foreground service, background process, wakelock or persistent notification by default. Require explicit measured platform need and product/legal review for exceptions.

## 12. Test strategy and compatibility definition

### Unit tests

- Per-game archive type/version detection; truncated table, invalid offsets, duplicate names, excessive count/member size, bad compression, invalid encoding and malicious zip-bomb-like inputs.
- Import state transitions, cancellation, no-space and atomic replacement while preserving old data; file SHA-256 and missing-file detection.
- Manifest schema/capabilities, config migrations, translation metadata/signature/hash/version and fallback to Japanese.
- Touch mapping normalization (aspect ratio, safe area, pointer ownership), controller input and lifecycle state machine.

### Integration tests

- Kotlin-to-native contract version and error mapping; engine create/start/pause/resume/config/audio-focus/stop/destroy idempotence.
- SAF with local provider, cloud-backed delayed provider, revoked grants and read failures; large-file streaming/cancel; device app-private permissions.
- Import into game-specific directory then native loader validates; launch with translated and Japanese content; clean up process and re-open from launcher.
- Audio focus loss, device route changes, surface recreation and Activity/process recreation.

### Device tests

- ARM64 install on at least two contemporary GPU families and multiple Android API levels; 16 KB page-size capable phone; portrait launcher -> landscape game; notch/cutout and high refresh.
- Touch controls, multi-touch, physical controller, edge/back gestures, system bars, rotation policy, app background/foreground, incoming call/audio focus, force-stop and low-memory kill.
- Validate storage use and imports using user-owned data; no file is copied into external shared storage or submitted to CI.

### Gameplay acceptance per title

Each promoted game has title screen, all menus/options, start mode/stage, full stage progression, boss encounters, death/bomb/game over, endings/credits, save/score/replay where supported, audio, touch and controller, translation fallback, pause/resume, and a sustained session test. Compare same-version original behavior with replay/state traces where lawful and feasible. Passing compilation, showing a test stage, loading an archive, or a desktop-only run does **not** satisfy this gate.

## 13. Risk register

| Risk | Severity | Evidence/uncertainty | Mitigation / owner gate |
|---|---:|---|---|
| Lack of complete game engines for most titles | Critical | Only TH06/08 candidate implementations were directly audited; several other public projects are partial decomp/reconstruction leads | One title per phase; no playable UI state until gameplay gate is satisfied. Reassess source inventory at each game phase. |
| TH06 archive/platform width incompatibility | High | B documents `sizeof(void*) == 4`, armv7-only; C handles archive formats but not real game | Keep B out of ARM64 release until port verified; independently test C parsers and full game integration. |
| TH06 SDL repo packaging may bundle original assets | Critical | Android Gradle sync task copies `.DAT` and BGM from a local game build to APK assets | Remove/disable sync task before any collection integration; CI fails if original asset extensions/content enter APK. |
| C candidate license missing | High | No license file or SPDX metadata observed | No source copy until an explicit license is added/obtained; record provenance and attribution. |
| Multi-engine lifecycle and renderer ownership | High | NativeActivity/winit vs SDLActivity and different event loop/render stacks | Keep provider/Activity per engine; formal lifecycle process contract; integration tests and optional process isolation. |
| APK size/dependency collision | Medium–high | Multiple SDL, wgpu, Rust/C++ runtimes and potential graphics assets | Measure first ARM64 APK; avoid duplicate shared libs; optionally on-demand modules once store/side-load path decided. |
| Translation licensing/compatibility | High | >95% table is not licensing; THCRAP support for TH06 New Classic is still in progress | Use official patch client only where compatible; no mirroring/bundling absent patch clearance; test each engine/game release. |
| English coverage gaps in graphics/menus/endings | Medium–high | Table measures coverage threshold; category covers story pages only | Add per-screen QA checklist, retain Japanese fallback; accurately expose translation scope. |
| Data import large-file reliability | High | TH08 importer converts/copies; other games unknown | streaming, progress, cancellation, staging, atomic swap, no-space and interrupted-process tests. |
| Source-reconstruction quality and maintainability | High | B archived; several newer source recon leads are partial and platform-specific | License + code review and upstream health assessment per phase; keep upstream pinned and changes small. |
| User game data leakage | Critical | Imports contain copyrighted game material | Private local storage, no analytics/content logs, no public CI, no user data in crash reports or artifacts; automated APK asset denylist. |
| Performance/lifecycle claims based on source alone | High | No physical device runs in this audit | Define baseline device matrix and test logs before release statements. |

## 14. Phased delivery plan (one title per game phase)

The requested stages are kept in order; each subsequent game is a separately scoped phase, not parallel “support all games” work.

### Phase 1 — Repository audit (this report)
- Complete source-level review of all three required repositories and document findings, line-linked evidence, unknowns, reuse, build/license risks and roadmap.
- Exit: audit signed off; no code integration. **Done in this report.**

### Phase 2 — Foundation selection
- Adopt the TH08 Android app/engine as the reference host implementation and first engine, while keeping all TH08 code TH08-specific.
- Write a small ADR that pins the first app architecture and compares source linkage/submodule/module extraction, single APK vs dynamic modules, and process/lifecycle decisions.
- Confirm GPL obligations, dependency notices, TH08 import/translation and build reproducibility before distributing a combined app.
- Exit: app/engine API versioned and one preserved TH08 path builds from clean checkout; no generic framework beyond proved contracts.

### Phase 3 — Shared application infrastructure
- Build Compose library/home/details, declarative game registry/capabilities, settings, import coordinator, storage accounting, per-game data roots and status model.
- Reuse the proven TH08 importer via a TH08 provider; synthetic tests for all status transitions. Do not display other titles as playable.
- Exit: app provides the TH08 flow end-to-end without breaking upstream TH08 standalone behavior; CI denies accidental game assets.

### Phase 4 — First playable integration (TH08)
- Integrate existing Rust engine with user-provided supported data into the single app. Preserve the Rust implementation and its Activity/process behavior.
- Add Android ARM64 APK assembly and contents verification; validate SAF import, pause/resume/audio cleanup, translation-off fallback, controller/touch, title -> stages -> ending and replays on physical ARM64 phone.
- Exit: installable APK + repeatable evidence of actual gameplay (not merely successful compilation). **No claim of this phase until device test is done.**

### Phase 5 — Second game integration (TH06)
- Before choosing engine, compare B and C under a reproducible branch-local test plan. B may have closer complete game mechanics but is armv7/legacy and has risky asset packaging; C is ARM64-capable but lacks the original game. Neither qualifies as playable based only on current evidence.
- Resolve B’s source/provenance and rebuild an ARM64, user-import-only path, or continue C only if full game functionality can be developed and code license cleared. Keep whichever engine as independent C++ module; do not blend B/C source without explicit license and semantic provenance review.
- Exit: real TH06 title/gameplay on ARM64, archive format/version importer, no bundled assets, per-title lifecycle and full acceptance.

### Phase 6 — English translation infrastructure
- Implement the shared metadata/installation status and Japanese fallback based on the TH08 adapter. Make patch IDs, versions, digests, target version, attribution and rights visible.
- Integrate the first translation only after obtaining a suitable patch license and verifying scope. Prioritize TH08; separately determine TH06/legacy vs New Classic patch feasibility.
- Exit: translated dialogue and all claimed UI/text surfaces tested on Android, no game data included in patch payload.

### Phase 7 — TH07 through TH20, one game at a time
- **TH07 (next):** audit the discovered `some100/th07`/`Cirno-Labs/th07` and portable branch candidates fully; establish code license, Android support, actual running game state, user data and upstream activity before choosing. Do not trust “Android support” label without building/testing the exact branch.
- **TH09:** first obtain a completed engine/reconstruction; account for versus mode and AI/two-player simulation, not just a shared vertical shooter shell.
- **TH10/TH11:** reconstruction sources are candidates, not ports; ensure faithful source/product completes before porting. Do not treat a function-matching percentage as semantic or Android readiness.
- **TH12–TH19:** do source/license/format survey independently per title. Build an engine or adopt a maintainable, compatible implementation only after proving its actual title runtime.
- **TH20:** current source reconstruction lead explicitly does not build a playable game; start only when target/version/reconstruction/runtime gates are met. Recheck translations and Steam format as title evolves.
- Each game phase begins with individual format/import spec and licensing memo, then engine adaptation, native build, UI capability registration, tests and documented playable status.

### Phase 8 — Release preparation
- Device coverage, performance budgets, storage resilience, crash diagnostics with redacted paths, source/attribution/translation notices, user-data privacy review, accessible touch controls and update/security policy.
- Public “supported game” table only includes individually passed gameplay acceptance. Keep releases reproducible; retain source and short-lived APK/SBOM artifacts only.

## 15. Primary sources

- TH08 Rust project: [README](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/README.md), [architecture](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/docs/ARCHITECTURE.md), [Android Gradle](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/android/app/build.gradle.kts), [Android check workflow](https://github.com/kauri-off/th08-rs/blob/fdbe46695a62b29e4c36324debdf2602b6741ad2/.github/workflows/check.yml).
- TH06 SDL2: [README](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/README.md), [Android Gradle](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/android/app/build.gradle), [Android CMake](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/android/app/jni/CMakeLists.txt), [touch plan](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/ANDROID_TOUCH_PORT_PLAN.md), [license](https://github.com/CNTianQi233/th06-sdl2/blob/01642ba2690a6ab559e29268f5e1c1ed322e9e82/LICENSE).
- TH06 Android foundation: [README](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/README.md), [CMake](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/app/src/main/cpp/CMakeLists.txt), [ImportActivity](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/app/src/main/java/io/github/cng605568art/th06/ImportActivity.java), [build workflow](https://github.com/cng605568-art/th06-android/blob/dcd27f10bfeaaddb9fcb42210026d21385853c31/.github/workflows/build.yml).
- Translation status: [Touhou Patch Center progress](https://www.thpatch.net/wiki/Touhou_Patch_Center:Translation_progress), [patch catalogue](https://www.thpatch.net/wiki/List_of_Patches), [English story pages](https://www.thpatch.net/wiki/Category:Story_translations_(English)).
- Discovery leads (not independently audited): [some100/th07](https://github.com/some100/th07), [Cirno-Labs/th07](https://github.com/Cirno-Labs/th07), [Cirno-Labs/th09](https://github.com/Cirno-Labs/th09), [N0zoM1z0/th10](https://github.com/N0zoM1z0/th10), [N0zoM1z0/th11](https://github.com/N0zoM1z0/th11), [N0zoM1z0/th20](https://github.com/N0zoM1z0/th20).

---

## Follow-up records that must exist before integrations

- `docs/decisions/0001-android-host-and-engine-modules.md` — approved foundation and boundary.
- `THIRD_PARTY_LICENSES/engines.csv` and generated SPDX/SBOM + notices per release.
- `config/games/thXX.json` — source version, requirements, validator and real support state per title.
- `test-plans/thXX.md` — device/gameplay coverage and result artifacts that contain no game data.
- `docs/import/thXX.md` — required files, import behavior, validated versions, known failures and reimport/storage behavior.
