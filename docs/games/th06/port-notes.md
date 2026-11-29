# TH06 port notes — Phase 1 investigation

**Implementation state:** infrastructure and an import-time validator are present; no TH06 engine source is vendored, linked or runnable. No gameplay has been implemented or tested.

## Audited source pins

- Primary SDL2 candidate: `CNTianQi233/th06-sdl2`, commit `01642ba2690a6ab559e29268f5e1c1ed322e9e82`.
- Reconstructed/reference source: `GensokyoClub/th06`, commit `52ee51b5fdefdbbcd1710cdcc0bc14178bdcc7b8`.
- Both repository licenses were inspected at the pinned checkout: CC0-1.0. TH06 commercial game data is not part of either project license and is never redistributed here.
- Candidate includes a GLES renderer and an Android touch plan. Its Android CMake refers to `android/SDL2_src`, `SDL2_image_src` and `SDL2_mixer_src`, which are absent from the shallow checkout; the Detours and munit submodules were uninitialized. This is not a reproducible dependency setup.

## Runtime file requirements established from source

`src/i18n.tpl` selects the language-specific archive names and `src/Supervisor.cpp`, `src/GameManager.cpp`, `src/MainMenu.cpp`, and `src/Ending.cpp` load these roles:

| Role | Japanese name in the pinned candidate | English name in the pinned candidate | Source use |
|---|---|---|---|
| CM | `紅魔郷CM.dat` | `KOUMAKYO_CM.dat` | GameManager initialization |
| ED | `紅魔郷ED.DAT` | `KOUMAKYO_ED.dat` | Ending |
| IN | `紅魔郷IN.dat` | `KOUMAKYO_IN.dat` | Supervisor startup |
| MD | `紅魔郷MD.dat` | `KOUMAKYO_MD.dat` | Supervisor after startup |
| ST | `紅魔郷ST.dat` | `KOUMAKYO_ST.dat` | GameManager initialization |
| TL | `紅魔郷TL.dat` | `KOUMAKYO_TL.dat` | Main menu |

`Supervisor::LoadPbg3` checks for an entry named `ver0102.dat`; `GAME_VERSION` is `0x102`. The new importer therefore validates all six suffix roles at the selected installation root and requires each archive to pass PBG3 structural bounds and contain that version entry. This is a conservative import preflight, not proof every archive entry is intact or that the game will run. Other raw files/audio outside those archives, translation overlays and modifications are not yet characterized as launch requirements.

## Input, rendering and lifecycle findings

- The source contains `Controller::GetInput`, SDL finger event handling in `GameWindow.cpp`, `AndroidTouchInput.cpp`, and `android/app/src/main/java/com/th06/game/CompatTouchOverlay.java`. The dedicated `ANDROID_TOUCH_PORT_PLAN.md` describes desired touch-to-button mapping/menu support; a plan and source hooks do not constitute device-verified behavior.
- GLES2 is an available renderer candidate, but renderer initialization, context-loss handling, touch calibration/aspect scaling, audio focus/suspension, Android back behavior, and full app pause/resume require end-to-end port work.
- The source `main.cpp` owns an event/render loop and initializes desktop-oriented sound/window systems. This cannot be called directly from the launcher until engine startup/shutdown and Android lifecycle ownership are separated.
- No device/emulator was available here. There is no evidence for a successful launch, controls, audio, full route, or ending.

## ARM64 and native layout blocker

The candidate CMake unconditionally supplies `-m32` for GCC/Clang and says its data/layout relies on 4-byte pointers. It cannot be made arm64-safe by deleting that flag or disabling assertions. `ReplayData.hpp` documents wire structures that remain byte-identical across pointer sizes and has size/offset assertions; many gameplay structs have legacy size assertions used in diff/match configurations. ECL, archive and gameplay state code also contains pointer-sized runtime relationships and offset-to-pointer conversions. Those need case-by-case source tracing: archive file offsets are not inherently bad, but serialized offsets must never become truncated process pointers.

Required before integration:

1. Map every serialized/runtime field and cast involved in startup, PBG3, ECL, ANM, stage, replay and gameplay state.
2. Use fixed-width integer offsets/IDs in file/network schemas; bounds-check before mapping to an in-process pointer.
3. Add ABI-specific assertions and ARM64 unit/fuzz tests for binary readers. Preserve source assertions instead of changing them to unconditional true.
4. Remove x86-only compile flags only after all source assumptions are corrected and verify a true arm64 link.

No truncation, 32-bit-only workaround or pointer reinterpretation is accepted. Consequently this phase's APK is intentionally an infrastructure app and not a playable TH06 port.
