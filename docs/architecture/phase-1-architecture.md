# Phase 1 Android architecture (foundation status)

**Historical status (superseded):** this snapshot predates TH07 integration and current launcher edits. The active pre-Phase-3 status is in [`docs/testing/th06.md`](../testing/th06.md), and ABI claims are in [`supported-abis.md`](supported-abis.md). Retain the following as a record of the earlier TH06 design, not as a description of all current app components.

## Components and ownership

- `android/app` is the Android shell: one launcher Activity, Android lifecycle/UI, SAF folder selection, private-file staging, and JNI coordination. It has no broad storage permission and no Internet permission.
- `Th06Importer` copies a selected tree into an app-private staging sibling, validates the six PBG3 archives actually requested by the inspected TH06 source, then swaps the new tree into `files/games/th06`. On a failed validation/copy or failed rename, it removes staging and restores/retains the previous install. A small recovery path handles process death during the two-directory rename transaction.
- `th06_validation` is a C++17 native helper, not the game engine. It checks bounded PBG3 headers/tables for the expected `ver0102.dat` entry and exposes that check to Kotlin.
- [`engine_contract.h`](../../android/app/src/main/cpp/engine_contract.h) records the versioned in-process C ABI boundary. It uses fixed-width event fields and documents borrowed native-window lifetime; it is a contract declaration only and currently has no TH06 adapter implementation or linked engine.
- The UI deliberately leaves Play disabled and names the actual status. No game loop, title-screen mock, or placeholder game is shipped.
- A future game adapter owns its own renderer, audio, input translation, and timing/gameplay loop. The launcher must not make SDL, GLES, or a shared game loop mandatory for unrelated engines. Phase 1 can use SDL2 and GLES2 for TH06 only if the source port is made safe for that target.

## Targeting and build pins

- Phase 1 foundation originally targeted `arm64-v8a` only. The current collection configuration is Phase 3's universal `arm64-v8a` + `x86_64` APK; see [supported ABIs](supported-abis.md). `armeabi-v7a` remains unsupported/unclaimed.
- Android SDK platform/build tools: 36 / 36.0.0; minimum Android API 26; target API 35.
- NDK: 28.2.13676358; CMake: 3.22.1; Gradle: 8.13; AGP: 8.13.2; Kotlin Gradle plugin: 2.2.20; Java: Temurin 17.0.16+8 in CI.
- Native linker requests 16 KiB maximum ELF page size. CI inspects every packaged `.so` for AArch64 and all `PT_LOAD` alignment values, then runs `zipalign -c -P 16`.
- These pins describe the **foundation pipeline**, not a complete SDL/TH06 dependency lock. SDL2, SDL2_image, SDL2_mixer and the game source have not been integrated. Upstream SDL/native versions must be aligned with their Java glue and locked before engine work proceeds.

## TH06 candidate and ARM64 decision

Candidate source is `CNTianQi233/th06-sdl2` commit `01642ba2690a6ab559e29268f5e1c1ed322e9e82`; the baseline reconstructed TH06 source inspected separately is `GensokyoClub/th06` commit `52ee51b5fdefdbbcd1710cdcc0bc14178bdcc7b8`. Neither is copied into this repository at this stage.

The candidate's root `CMakeLists.txt` adds `-m32` to GCC/Clang compile and link options and explicitly comments that file formats/structure layout require `sizeof(void*) == 4`. That is incompatible with the required `arm64-v8a` ABI. It also contains many legacy state-size assertions guarded by `BINARYMATCHBUILD`/`DIFFBUILD`/`DLLBUILD`, fixed-width replay/network wire structures with explicit assertions, and separately uses pointer-sized runtime objects and offsets. Therefore the existing source cannot simply be relabeled ARM64 or compiled with `-m32` removed. The 32-bit Android ABI is not included as a workaround. Porting requires an itemized audit: distinguish serialized offsets/IDs from process pointers, replace on-disk pointer-like fields with fixed-width offsets/handles, and retain compile-time layout checks for any intentionally fixed wire structures. Work is blocked until that audit and architecture-preserving changes can be completed and tested.

## Lifecycle/input/render contract

The Android shell owns SAF and Activity lifecycle only. When an engine is integrated, surface loss, pause/resume, focus loss, audio suspension, and destruction must be delivered to that engine; the engine must stop touching a lost EGL/native surface and must define whether gameplay pauses. Touch-to-menu and touch-to-gameplay semantics belong in the TH06 adapter, with pointer ownership and multi-touch release behavior tested. The candidate has a touch-port plan, but that plan is not proof those features are implemented. No Android lifecycle or touch behavior for TH06 has been verified yet.

## Import security/transaction

SAF grants are used only for the user-selected import. Files are copied to private app storage; the imported source is never modified. Names are validated against path separators and traversal components; depth, file count, and aggregate bytes are bounded. The six source-confirmed archive roles are checked at the selected root because the inspected engine opens those names relative to its game working directory. Each candidate archive is parsed as bounded PBG3 metadata and must contain `ver0102.dat` (source `GAME_VERSION == 0x102`). No copyrighted original data is in source control, APK assets, or CI inputs.

## Acceptance gates

1. **Builds:** pinned CI compiles, tests, lints, packages and inspects an APK (not run locally yet).
2. **Launches:** install and Activity startup verified on a real ARM64 device/emulator.
3. **Playable Alpha:** actual TH06 engine loads imported owned data, can start and play with touch/input, lifecycle and audio verified.
4. **Playable:** meaningful full-game route including ending, save/replay behavior and repeatable relaunch verified.

The infrastructure-only package passed gate 1 in GitHub Actions run [46167459202](https://github.com/kilkproduct/TouhouAndroidNative/actions/runs/46167459202), including its APK/ABI/16 KiB checks. This does **not** establish that the TH06 engine builds, that the APK launches on a device, or that the game is playable. No device result is asserted here.
