# Per-game engine integration guide

The launcher is shared; engines remain title-specific. Never assume archive formats, versions, controls, save paths, music, lifecycle, rendering or licensing generalize across titles.

## Required adapter boundary

- **Kotlin app:** native Android screens, import picker, lifecycle coordination, user-visible readiness states, settings/accessibility, launch decision and private filesystem coordination.
- **Importer:** copy SAF streams into per-game private staging, reject traversal/collisions/oversized trees, validate expected version/archives, atomically replace only that game's install, preserve old install on failure, and recover interrupted swaps.
- **Native engine:** simulation, fixed/update timing, render loop/surface ownership, game input, archive interpretation at runtime, audio stream/mixing and game save/replay semantics. Keep heavy decode and frame work native where that is the engine's design.
- **Boundary:** use an explicit per-engine Activity/process when required by SDL/NativeActivity/event-loop constraints. Define launch/exit contract, data root, focus/pause/resume/surface callbacks, supported input, native library names and error reporting before wiring a launcher action.

## Integration sequence

1. Complete the candidate/license/source audit and pin immutable source and nested dependencies.
2. Build the smallest host target and synthetic tests; do not import copyrighted retail data into CI.
3. Implement and test per-title import validation and transactional installation separately from runtime loading.
4. Integrate engine loop/audio/input with private file paths and Android lifecycle; add fail-closed launch status that tracks actual install requirements.
5. Build every ABI in the supported set and inspect one unsplit APK for exact libraries, data exclusion and ELF/ZIP page alignment.
6. Test on device with legally obtained user data: install/import, title screen, first playable route, BGM/SFX, input, audio focus, pause/resume, activity/surface recreation, saves/re-import and return to launcher. Record exact device and scenarios.
7. Only then update compatibility/launcher claims and consider release signing/publication. Never turn “compiled” or “archive parsed” into “playable.”

## Current implementation boundary

TH06 has import/PBG3 validation plus the real decompilation's portable fork (`GensokyoClub/th06`, GPL-3.0, pinned) built against SDL2 for `arm64-v8a`; a previously present simulation was removed because it did not run the imported game. The 32-bit-only constraint belongs to `CNTianQi233/th06-sdl2`, not to this fork, which is 64-bit clean. TH07's pinned C++/SDL3 engine is integrated; its ARM64 CI package evidence is historical and no device gameplay/audio is verified. TH08 remains blocked until the pre-Phase-3 gates pass.
