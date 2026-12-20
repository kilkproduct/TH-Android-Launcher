# Touhou 9.5 — Shoot the Bullet (TH09.5) on Android

TH09.5 is a native SDL2/OpenGL ES port of the reconstructed Japanese
**Shoot the Bullet v1.02a** (東方文花帖 ～ Shoot the Bullet, released
2005-12-30 at Comiket 69). It runs inside the launcher's normal game-activity
flow (`:th095` process, isolated like every other title); there is no WebView,
no second launcher and no reimplementation of game logic.

> The task description called this title "St. Border of the Stars"; that name
> does not belong to TH09.5. The upstream repository, the game's own title
> string (`Shoot the Bullet. ver 1.02a`) and the Touhou wiki all identify the
> 9.5th game as *Shoot the Bullet*, so this document and the launcher UI use
> the correct title.

## Upstream

| | |
| --- | --- |
| Engine | [`N0zoM1z0/th095`](https://github.com/N0zoM1z0/th095) @ `0dac44c22294bc30015d9f330937afe1d2d9806b` |
| d3d8 backend | [`N0zoM1z0/th08`](https://github.com/N0zoM1z0/th08) @ `55e4aad7cb7d5707f40df86df97530ab5b3830a0` |
| License | MIT — `Copyright (c) 2026 N0zoM1z0` (both repositories; full texts in [`THIRD_PARTY_LICENSES/th095-upstream-MIT.txt`](../THIRD_PARTY_LICENSES/th095-upstream-MIT.txt) and [`th08-upstream-MIT.txt`](../THIRD_PARTY_LICENSES/th08-upstream-MIT.txt)) |
| Fetched by | [`scripts/fetch-eagler-upstream.sh`](../scripts/fetch-eagler-upstream.sh) (sparse checkout into `android/app/src/main/cpp/th095-upstream/` and `th08-upstream/`, both gitignored) |
| Launcher license | GPL-3.0 (unchanged; MIT components remain under MIT) |

The reconstruction targets the original Windows i386 executable's behaviour
(strict per-function match); upstream's Linux i386 preview lane is what this
port's platform layer is derived from. Upstream ships **no game data** —
players supply `th095.dat` and `thbgm.dat` from a copy they own, and this port
bundles none either.

## Build design

`android/app/src/main/cpp/th095_engine.cmake` stages the two pinned trees into
`th095_patched/` on every configure (fresh copy, so patches never double-apply)
and then patches the stage:

| Patch | Why |
| --- | --- |
| `windows.h` `C_ASSERT` → `#if defined(__ANDROID__) \|\| !defined(__i386__)` typedef `[1]` | The VC7.1 layout asserts cannot hold once pointers are 8 bytes; the Android branch keeps the header usable, the i386 branch is byte-identical to upstream. |
| Struct layout oracles `? 1 : -1]` → `? 1 : -1 \|\| TH095_LAYOUT_RELAXED ? 1 : -1]` (regex, incl. multi-line sites) | 551+ sites across 73 headers; on ARM64 the asserted offsets differ, so the array size must not be `-1`. The macro comes from `th095_android_port.hpp`, force-included first. Runtime never reads the oracle numbers. |
| `EnemyManagerUpdate` pointer rebase (`uintptr_t loadedSubroutineLocations`) | Absolute addresses are formed as `uintptr_t` at the use sites instead of truncating to `u32`. |
| `Float3::FromAngleMagnitude` guarded x87 → C `cos`/`sin` fallback (+ `#include <math.h>`) | The only unguarded FSINCOS site; the guard matches upstream's other three ANM sin/cos sites. |
| `fontconfig` guarded, `TH08_FONT` override kept first | Not in the NDK; `ResolveJapaneseFont` returns the launcher-installed `msgothic.ttc` path on Android. |
| `execinfo.h` / `backtrace` guarded in `linux_runtime.cpp` | Not in the NDK; the crash file keeps its signal line. |
| `paths.cpp` module path → `TH095_DATA_DIR` | The game resolves its data directory from the environment the launcher sets (same path the activity passes to `setStoragePaths`). |
| `th095_android_audio_device()` accessor | Lets `Th095GameActivity.onPause/onResume` suspend and resume the backend's SDL audio device. |
| Stage `d3d8_compat.cpp` = `th095-port/d3d8_compat_gles.cpp` | The backend's legacy-OpenGL renderer is replaced by the GLES2 port below. |

Target properties: `CXX_STANDARD 98` (matches upstream's game lane),
`-fms-extensions` (Controller.cpp's `__if_exists`/`__assume`; the NDK clang
accepts them), no `-fasm-blocks` and no `-mms-bitfields` (no MASM, and the
game's same-type `u32` bitfields already match MS layout on GCC/Clang), the
three `--wrap=GetModuleFileNameA/CreateFileA/WaitForSingleObject` link wraps
(same path translation as the ELF32 preview build), and links to the shared
`SDL2`, `SDL2_image`, `SDL2_ttf`, `GLESv2`, `EGL`, `android`, `log`, `m`, `dl`
targets. When either pinned tree is missing, CMake falls back to
`th095_stub.cpp` (JNI surface only, `engineBundled() == false`) and the
launcher explains that the build carries no engine instead of crashing.

### The GLES2 renderer

`th095-port/d3d8_compat_gles.cpp` starts from upstream's `d3d8.patch`
(d3d8 → SDL2 + desktop GL) and rewrites it for OpenGL ES 2:

- fixed-function texture combining → a small shader whose per-channel
  {DISABLE, REPLACE, MODULATE} × {TEXTURE, TFACTOR, PRIMARY} combinations
  cover everything the game's render states ask for;
- alpha test → `discard` on the raw `D3DCMP_*` value;
- GL fog → linear fog in the shader from the CPU-computed fog coordinate;
- `glBegin/glEnd`, `glPushAttrib`, `glTexEnvi`, matrix stacks, draw/read
  buffers, `glClearDepth`, `GL_CLAMP`, `GL_LIGHTING` are gone;
- `Present`/`FlushBackbuffer` serve the screen through one
  `Th095DrawScreenQuad` blit.

## ABIs

`arm64-v8a` and `armeabi-v7a`, via the existing three-APK release matrix
(ARM64 / ARMv7 / Universal). Nothing in the port is 64-bit-hostile any more:
the layout oracles and pointer rebasing above are exactly the 64-bit work
upstream's roadmap defers to a port lane.

## Required files and import

The launcher's Import screen copies from the folder the player picks:

- **required:** `th095.dat`, `thbgm.dat` (both opened by name; BGM must be the
  WAV archive — the game's MIDI mode has no MIDI device on Android),
- **optional, copied when present:** `th095.cfg`, `scoreth095.dat`.

A folder without either required archive is refused by name before any copy.
Play additionally re-validates both files (`Th095InstallValidation`) and
reports a readable reason instead of starting the engine. Files land in
`filesDir/games/th095/`; the engine's config, score and replays are written
beside them (the activity chdirs there), so nothing is duplicated.

## Controls

Touch input is the shared touch board sending SDL key events — the same
keyboard path the Linux build uses (`SDLActivity.onNativeKeyDown/Up` →
backend `FillKeyboard` → `Controller`):

| On-screen control | Key | In-game effect |
| --- | --- | --- |
| **Photo** (labelled SHOOT in other games) | Z (hold) | charge the camera, release to shoot |
| **Aim** (labelled FOCUS) | Left Shift | focus / slow movement |
| Bomb | X | bomb |
| Auto | Z latch | auto-shoot |
| Pause | Esc | pause menu |
| D-pad / analog stick | arrow keys | move Aya (the stick is translated to the 8-way DPAD the Controller reads) |

Layout, handedness, button size/opacity, stick dead zone, control method
(analog / arrow keys / d-pad) and pad side all use the existing touch settings
screen — no new settings rows.

## Verification status (honest limits)

Done:

- **Host staging + compile sweeps:** the real `th095_engine.cmake`
  configures through a host harness; all **97 staged translation units** were
  syntax-compiled under the target's exact flags (`-std=c++98 -fms-extensions
  -D__ANDROID__`, no `-fpermissive`, the target's force-includes) in four
  variants — **97/97 pass** in every clang variant:
  - clang (the NDK's compiler family) at `-O0` and at CI's `-O2 -g`,
  - clang for **aarch64** (the failing ABI in CI),
  - clang against **real `jni.h`/`android/log.h`** headers (not stubs).
    This matrix is what caught the two CI run #81 breakers: the ES3-only
    `GL_DEPTH_COMPONENT24` (replaced by `GL_DEPTH_COMPONENT16`) and
    `Global.hpp`'s `malloc`/`free` with no `<stdlib.h>` (libstdc++ hides
    it, the NDK's libc++ does not — 19 TUs).
  - **GCC 12: 96/97** — the single failure is `Controller.cpp`'s
    `__if_exists`/`__assume`, which GCC does not implement; upstream's own
    build compiles it with clang `-fms-extensions` (the NDK lane), where
    the clang sweep confirms it passes.
  - A green sweep is a triage aid, **not** an Android compile — CI remains
    the compile truth. How to rebuild the sweeps after a sandbox reset, and
    the full CI failure history, are documented in
    [docs/th095-ci-triage.md](th095-ci-triage.md).
- **Contract tests:** `scripts/test_th095_engine_contract.py` — 54 checks over
  pins, patch anchors, GLES invariants, JNI wiring, launch slug, validation,
  input semantics, licensing and the no-game-data rule (in both CI unittest
  lists).
- **Full CI Python list:** 185/185 across the 12 listed files.
- **Kotlin static precheck:** 0 real issues.

Not verified yet — do not read the support table as "playable":

- **No Android compile has run in this workspace** (no local NDK/gradle);
  the first truth for both ABIs is the CI Android build. As of this writing
  the CI release job has not yet gone green for TH09.5 — triage state and the
  debug workflow live in [docs/th095-ci-triage.md](th095-ci-triage.md).
- **No gameplay verification.** Nothing here claims the game runs on a
  device: rendering, timing, audio and the camera loop need a real launch
  with real game data before the support row can move off ❌.

## Troubleshooting

- *"This build carries no TH09.5 engine…"* — the APK was built without the
  pinned upstream trees (fetch skipped); rebuild with the fetch step.
- *"TH09.5 needs th095.dat and thbgm.dat…"* — import a folder containing both
  files from your own copy of the game.
- Missing BGM — `thbgm.dat` must be the WAV archive; MIDI mode is not
  supported on Android.
