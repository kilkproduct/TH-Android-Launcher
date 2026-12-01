# TH06 port notes — Phase 1 investigation

**Implementation state:** import/PBG3 validation only. **There is no TH06 engine in this app**, and the launcher intentionally offers no Play action for TH06.

## Why the previous "engine" was removed

An earlier revision of this branch shipped `android/app/src/main/cpp/th06/` (`sim.cpp`, `renderer.cpp`, `data.cpp`, `main.cpp`) and a `libth06main.so`, described as a TH06 gameplay engine. That description did not survive inspection:

- `renderer.cpp` drew the whole game out of `SDL_RenderFillRect` rectangles, `drawCircle`, `drawDiamond` and a triangle ship. It contained no texture loading, no ANM reader, no image decoding and no reference to the archives at all.
- The only archive-derived values reaching the screen were an FNV fingerprint, per-archive entry counts and a list of entry names used as a debug label.
- `sim.cpp` owned its own invented danmaku rules, stages and enemies rather than executing the game's ECL scripts.
- Consequently a user who imported their own Scarlet Devil Devil data saw circles, not Touhou. That is a fabricated game and it has been deleted along with its host tests, its CMake targets, `Th06GameActivity` and its APK requirement.

Passing `th06_sim` mutation tests were evidence about the simulation's own rules; they were never evidence that TH06 ran.

## What remains for TH06

| Piece | Location | Status |
|---|---|---|
| Six-role archive resolution | `Th06ImportRules.kt` | Suffix-based, case-insensitive, TOLOL/TOTOL fallback preference; unit-tested |
| PBG3 structural + `ver0102.dat` check | `pbg3_validator.cpp` | Bit-exact match to the reference `${IPbg3Parser}`; host-tested |
| Transactional import | `TransactionalGameImporter` / `Th06Importer` | Atomic swap, rollback, size/depth limits |
| Gameplay engine | — | **Absent.** No Play action is shown. |

## Engine options and blockers

Two real TH06 implementations exist and both were re-checked while removing the simulation:

- `CNTianQi233/th06-sdl2` (ships an Android app module and a GLES2 renderer) — 32-bit by design: its CMake forces `-m32` and its Android Gradle config uses `abiFilters 'armeabi-v7a'` with the comment that the game file format requires `sizeof(void*) == 4`.
- `GensokyoClub/th06` `portable` branch (the decompilation's portable fork, SDL2 + a GLES2 `WebGL` backend) — modern and 64-bit friendly, but it has **no Android target at all** (no Android/EGL code, premake-only build), so integration means writing the platform layer: storage access, GLES surface/context, touch→`TouhouButton` mapping, audio, lifecycle.

The packaging constraint is the deciding factor. This project ships `arm64-v8a` only (`AGENTS.md`), while the most complete TH06 port builds `armeabi-v7a` only. Integrating it therefore needs one of:

1. a real 64-bit port of the `th06-sdl2` tree (its ReplayData/ECL/struct layout work is non-trivial), then an arm64 build with device evidence; or
2. an `armeabi-v7a` product flavour, which widens the packaged ABI and must be justified with build and runtime evidence; or
3. a first-party Android platform layer for the 64-bit `portable` fork.

None of these is done, so TH06 stays import-only. Import success must never be presented as playability.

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
