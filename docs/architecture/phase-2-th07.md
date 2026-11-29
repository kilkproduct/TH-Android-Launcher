# Phase 2 TH07 integration boundary

## Current state

The existing `org.touhou.android` launcher remains the only app entry point. TH06 behavior and directory remain independent. `TransactionalGameImporter` is shared by the TH06 and TH07 importers, each of which applies title-specific acceptance rules before atomically replacing only its own private directory. TH07's accepted data lives under `filesDir/games/th07`; no broad storage permission or persistent source-URI dependency is used.

The PBG4 importer preflight is native C++17 and verifies the PBG4 signature, bounded entry count/table size, bounded LZSS index and every payload stream, supported version marker and record-aligned TH07 BGM format table. Kotlin performs only SAF, copy/swap, THBGMDAT header and font-signature validation. It rejects malformed compressed lengths/offsets before the runtime parser sees the import.

The pinned engine's own `SDL_App*` callback loop, C++ simulation, GLES renderer, `Touch` mapping and SDL gamepad/keyboard routing remain native. `Th07GameActivity` embeds SDL 3.4.12 Java glue in the existing package. SDL owns surface/context lifecycle and dispatches lifecycle events to the engine; it is not a second application or package. A narrow C++ filesystem adapter resolves immutable game assets under `filesDir/games/th07` and mutable config/score/replay/snapshot data under `filesDir/saves/th07`. Android `AudioManager` focus events and native SDL background/foreground events converge on a thread-safe miniaudio device suspend/resume adapter.

The exact pinned source has a decoder issue: its compressor resets the LZSS dictionary for each stream but its decompressor did not. CMake creates a build-tree copy with that missing per-stream reset restored. CMake fails closed if the expected source anchors change. This patch is not a gameplay/timing/ABI change.

## Integrated source and remaining runtime verification

The selected source is `some100/th07` `reallyportable` at the exact pin in the TH07 port notes. The app builds the upstream source list into SDL's `main` shared library and initializes pinned SDL3, SDL3_image, SDL3_ttf and FreeType dependencies. The upstream standalone launcher activity was not copied: the launcher starts the package-local `Th07GameActivity`, which inherits SDLActivity and loads the same native engine library. The shared engine contract V1 remains untouched and unused by this callback-driven SDL engine; this avoids imposing an incompatible host frame loop.

The Android CMake overlay sources only the upstream native engine and the local Android filesystem/audio-focus adapters. It uses SDL's native Android surface/context/lifecycle dispatch and upstream event/input/timing logic. The upstream engine branch's platform-specific paths remain untouched; the app target compiles the project-local private-storage adapter instead of upstream `FileSystem.cpp`. The source patch is validated during configure and emitted in the build directory rather than modifying the pinned submodule checkout.

## Verification status and remaining runtime gates

The pinned engine has been built for `arm64-v8a` in GitHub Actions, and the produced debug APK passed the CI ABI, game-data exclusion, ELF 16 KiB page-alignment, and ZIP alignment checks. See the run and exact status in [TH07 port notes](../games/th07/port-notes.md). This is build/package verification only.

1. Demonstrate activity launch, surface creation/recreation, lifecycle pause/resume and process teardown without leaking or duplicating the SDL loop.
2. Import user-owned 1.00b data on-device; test malformed/missing PBG4 archive, invalid THBGMDAT header, bad font signature, duplicate filename case, interrupted import, process death and low storage; confirm old install remains available after failure.
3. Verify runtime data loading, title screen, menus, game start and core play using upstream native logic; test malformed synthetic inputs against the runtime parser or harden it if evidence requires.
4. Verify native touch and gamepad input, fixed-step timing, miniaudio output/audio focus, save-path privacy, transactional re-import behavior, surface/lifecycle handling, and return to launcher.
5. Run on a physical ARM64 Android device before using a playable status. A successful APK build alone is not evidence of playability.
