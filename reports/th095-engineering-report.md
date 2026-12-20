# TH09.5 (Shoot the Bullet) Android Port — Engineering Report

Commit: `4fd35ba` on `arena/3fe41947-th-android-launcher` (PR #55).
Date: 2026-12-19. Ten items, per the task.

## 1. Scope and constraints honoured

TH09.5 only; TH07.5 and every other title untouched in behaviour (the one
shared-file change, `TouchBoardView`'s `labelFor`, defaults to identity, so
existing boards draw exactly what they drew). No WebView, no Rust, no second
launcher. No bundled game data anywhere in the tree or the ZIP (pinned by
`NoGameDataTest`). No mock/placeholder stands in for game functionality: the
engine is the real reconstruction, and where something is unverified the
support table says so instead of claiming playable.

## 2. Upstream investigation (facts, not guesses)

- Engine: `N0zoM1z0/th095` @ `0dac44c…d9806b`, MIT, `Copyright (c) 2026
  N0zoM1z0` — exact reconstruction of Japanese **Shoot the Bullet v1.02a**
  (TH09.5; the task's "St. Border of the Stars" name matches no Touhou title
  and is corrected in docs and UI).
- Backend: `N0zoM1z0/th08` @ `55e4aad…830a0`, MIT — d3d8→SDL2/legacy-GL
  compatibility layer, the same tree the upstream Linux preview builds.
- Fetched sparse by `scripts/fetch-eagler-upstream.sh` (two new pinned
  calls), gitignored, cached by both workflows.
- Data contract (from source, not invention): `th095.dat` + `thbgm.dat`
  opened by name; config `th095.cfg`, score `scoreth095.dat`,
  replays `replay/th95_XX.rpy`; BGM = WAV via `thbgm.dat` (MIDI mode needs a
  MIDI device Android does not have).
- Input contract: `Controller.cpp` maps `DIK_Z → TH_BUTTON_PHOTO` (camera
  charge/release), Shift → focus, X → bomb; movement is the digital arrow
  hat — there is no analog input to feed a stick vector to.

## 3. Engine integration design

`th095_engine.cmake` (registered from `cpp/CMakeLists.txt` after th06's SDL
targets) stages both trees fresh each configure, then patches: the `C_ASSERT`
layout guard; the layout-oracle relax as a **regex** (551+ sites in 73
headers, including multi-line `? 1\n : -1];` forms — the first single-line
`string(REPLACE)` missed four sites in `FrontEndController.hpp` whose array
sizes stayed `-1` on ARM64, caught by the host sweep before any device
build); the `uintptr_t` rebase of enemy subroutine pointers; the guarded
x87 `FromAngleMagnitude` + `math.h`; fontconfig/execinfo NDK guards with the
`TH08_FONT` override kept first; the `TH095_DATA_DIR` path shim; and the
`th095_android_audio_device()` accessor used by activity pause/resume.
Target: C++98, `-fms-extensions` (Controller's `__if_exists`), no
`-fasm-blocks`/`-mms-bitfields`, the three upstream `--wrap`s, links
SDL2/SDL2_image/SDL2_ttf/GLESv2/EGL. Missing trees ⇒ `th095_stub.cpp`
(`engineBundled()==false`) and a readable launcher message.

## 4. Rendering (GLES2)

`th095-port/d3d8_compat_gles.cpp` = upstream `d3d8.patch` + a full ES 2
rewrite: shader texture combiners ({DISABLE,REPLACE,MODULATE}×{TEXTURE,
TFACTOR,PRIMARY}), alpha-test `discard`, GL-exact fog from CPU fog coords,
one `Th095DrawScreenQuad` present path; all legacy GL (`glBegin`,
`glPushAttrib`, `glTexEnvi`, matrix stacks, draw/read buffers, `GL_LIGHTING`,
`GL_CLAMP`) removed. Contract test pins the absence.

## 5. Launcher wiring (Kotlin)

`:th095` process with `Th095GameActivity` (fullscreen, dense
configChanges, audio suspend/resume, session begin/end, launch-failure and
fatal reporting through the existing extras); `Th095Native` mirrors the
Th075 JNI pattern exactly (externals without prefix, `jobject` receivers);
`Th095InstallValidation` requires `th095.dat` + `thbgm.dat` by name before
Play; `GameRegistry`, `MainActivity` (slug `games/th095`), `LauncherScreens`,
`FolderImport`/`FolderGameImporter` (exact-name plan; refusals name the
missing files), `CreditsCatalog`, `BundledFont`, `LaunchReport`,
`TitleCatalog` (TH09.5, 2005, original poster art), manifest entry — all
mirroring the th075 pattern. JNI contract (Kotlin `external fun` ↔
`Java_org_touhou_android_Th095Native_*`) was found and fixed mid-implementation
by the contract test design (a `native`-prefix mismatch and `jclass` vs
`jobject` receivers).

## 6. Controls

Shared touch board → SDL key events (no native input code): **Photo** (Z,
hold to charge, release to shoot), **Aim** (Shift), Bomb (X), Auto, Pause
(Esc), D-pad or analog stick (translated to the 8-way DPAD keys the
Controller reads). Labels come from a new `labelFor` hook (default identity;
TH09.5 overrides SHOOT→"Photo", FOCUS→"Aim"). All movement/layout/size/
opacity/dead-zone/control-method settings reuse the existing settings screen;
`test_settings_plumbing` covers the new activity/board automatically.

## 7. Licensing

Both MIT upstreams recorded in `THIRD_PARTY_LICENSES/` in repo format:
engine-table row, `th095-upstream-MIT.txt`, `th08-upstream-MIT.txt` (header
+ unmodified LICENSE), `dependencies.json` entries with pinned SHAs (engine
count 15→16), poster-provenance note (the TH09.5 tile art is original, not
ZUN cover art). Launcher stays GPL-3.0. `CreditsCatalog` names both repos.

## 8. Testing performed (with exact results)

| Check | Result |
| --- | --- |
| Host configure of the real `th095_engine.cmake` | succeeds; 97 staged TUs; all patches verified in stage (oracle 73 headers, multiline sites included, uintptr rebase, GLES port staged, guards, audio accessor, math.h) |
| Host syntax sweep, **clang (NDK compiler family), exact target flags** | **97/97 pass** — caught both CI run #81 breakers: ES3-only `GL_DEPTH_COMPONENT24` (→ `GL_DEPTH_COMPONENT16`) and `Global.hpp` using `malloc`/`free` with no `<stdlib.h>` (libc++ does not pull it transitively; 19 TUs) |
| Host syntax sweep (GCC 12, `-std=c++98 -fms-extensions -D__ANDROID__`, target force-includes) | **96/97 pass**; only `Controller.cpp` (`__if_exists`/`__assume`) fails — clang-only constructs, which the clang sweep above proves compile in the NDK lane |
| `scripts/test_th095_engine_contract.py` (new, in both CI lists) | **53/53** |
| Full CI Python list (12 files) | **183/183** |
| `scripts/kotlin_compilation_check.py` | 0 real issues |
| th075 contract / settings plumbing (regression) | 25/25, 10/10 |
| Prior baseline: dry-run release dispatch `50607402840` | success (at `65b69ac`, pre-TH09.5) |

## 9. Explicitly NOT verified (limits)

- **No Android/NDK compile has run in this workspace** (no local NDK/gradle).
  Both ABIs' first compile truth is the CI Android build — dispatch
  "TH Android Launcher Release" for branch `arena/3fe41947-th-android-launcher`
  (dry_run=true) after this commit.
- **No gameplay verification**: rendering, timing, audio, camera loop and
  touch feel on a real device with real game data are untested. The README
  support row stays ❌ with an explicit "ported, not yet verified" footnote;
  nothing claims playable.
- MIDI BGM mode (no MIDI device on Android); replay files inside `replay/`
  subfolders are not imported (top-level `scoreth095.dat` is).

## 10. Next steps

1. CI dispatch cycle: run #80 failed only on contract tests reading the
   unfetched tree (fixed in `cc50f4c`); run #81's Android build failed on
   the two NDK issues the clang sweep then found and fixed (ES3 depth
   enum, missing stdlib include) — next dispatch should clear the build.
2. Device run with owned `th095.dat`/`thbgm.dat`: import → launch →
   photo/focus/bomb → pause → background/foreground (audio suspend) →
   relaunch (session restore) → exit report.
3. On gameplay evidence only: move the support row and record what was
   actually exercised.
