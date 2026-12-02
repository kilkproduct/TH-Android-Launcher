# Hand-off

For the agent picking this up. Written 2026-11-29, at the end of a long session on
`arena/85cd5fe6-touhouandroidnative` (PR #3). Read this before touching anything.

## What this is

An Android launcher that runs the user's own copies of **TH06** (*Embodiment of Scarlet
Devil*) and **TH07** (*Perfect Cherry Blossom*) under native SDL. It ships no game data, no
Mega Man-style "engine" of its own, and no proprietary fonts. TH06 runs the pinned
`GensokyoClub/th06` decompilation through SDL2. TH07 runs the pinned `some100/th07` fork
through SDL3. TH08 is not integrated and must stay that way until the documented gates
authorise it.

The launcher (Compose, `MainActivity.kt`) owns library, import, title pages, settings,
readiness, and failure reporting. The engines own simulation, rendering, frame timing,
input, and audio. Keep that split.

## Where things stand

| | State |
|---|---|
| Branch | `arena/85cd5fe6-touhouandroidnative`, PR #3 open against `main` |
| CI | Green on both jobs (`android`, `native-tests`) as of `8a8abb3` |
| Device | Both games were confirmed launching and playing by the user |
| Merge | **Not merged.** Nothing here has been merged or closed |

Do not merge, close, or rebase onto another branch. All work stays on this branch: the
session is tracked by it.

## Verification, and what counts as proof

`skills/verification-before-completion/SKILL.md` is binding. No claim of "works", "fixed",
"passing", or "ready" without the command that proves it, run in the same turn.

- **Kotlin has no local compiler here.** CI is the only thing that compiles Compose and the
  JVM tests. `android` job = JVM tests + lint + arm64 CMake + `assembleDebug` +
  `scripts/check-apk.sh`.
- **Native:** `native/` builds with host CMake/CTest, 8/8 as of `8a8abb3`. It needs the
  three gitlink submodules populated (`sdl2`, `th06-upstream`, `th07-upstream`); they are
  empty by default, so the build fails with "SDL2 headers missing" until you stage them.
  Restore the empty gitlinks afterwards or the tree will not be clean.
- **Engine patches are CMake text substitutions**, so no host test can call them. Verify by
  configuring the relevant `*_engine.cmake` section into a temp dir and compiling the
  generated `.cpp` with `g++ -fsyntax-only` against the pinned sources. Zero errors on the
  *whole file* is the only useful signal — upstream flags noise (see below).
- **A green build is not playability.** Device behaviour is the user's report, not ours.

**Upstream code fails strict warning flags.** `th06src/src/Player.cpp` produces 54 errors
under `-Wconversion -Wsign-conversion` before any patch is applied. Compile patched files
with `-w` or `-fsyntax-only` and compare against the *unpatched* file's count, or you will
chase upstream's warnings.

## Traps that cost time here

These are all real, and each one already happened once.

1. **`set()` expands immediately.** Naming a patched source (`${TH07_PLAYER_COPY}`) in a
   source list *before* the block that writes it substitutes an empty string and silently
   drops the file from the build. It surfaces much later as `undefined symbol`. Append
   patched sources where they are written. `27`-ish sources, one duplicate check, no
   missing file.
2. **A patched copy must REPLACE its upstream source**, never sit beside it. Two copies of
   one engine TU is a `duplicate symbol` at link. `th06_engine.cmake` has a guard that
   asserts this; extend it rather than remembering.
3. **`string(REPLACE)` replaces every occurrence.** Anchors here are unique today, but check
   `grep -c` on the anchor before and after.
4. **Never put `X` in SHOOT's keys.** `X` is `TH_BUTTON_BOMB` and the bomb fires on the
   rising edge, so a shoot key containing X spends a bomb per press.
5. **`AKEYCODE_BUTTON_A/B/L1` (96/97/102) are dead on both SDL2 and SDL3.** Both map them
   to `SDL_SCANCODE_UNKNOWN`. A key code of 97 injects nothing at all.
6. **Never give the joystick-remapping screen a tap-to-confirm** (`MainMenu.cpp:240`).
7. **The workspace can be re-cloned between turns**, silently resetting the branch. Verify
   with greps, not exit codes. Never `git add -A`; stage explicit paths.
8. **`gh pr edit` is broken here.** Use
   `gh api -X PATCH repos/kilkproduct/TouhouAndroidNative/pulls/3 -F body=@file`.
   `gh run list --json jobs` is unsupported; use `gh run view <id> --json jobs`.
9. **Large third-party repos.** `pbakaus/impeccable` is 943 MB and `Nutlope/hallmark` is
   233 MB at repository level. Use `--filter=blob:none --sparse` and
   `git sparse-checkout set --skip-checks <dir>`; a plain clone is expensive and pointless.

## The input system, which is where the recent work is

`TouchBoard.kt` is pure arithmetic and unit-tested (`TouchBoardTest.kt`, 42 tests).
`TouchBoardView.kt` draws and forwards. Two subclasses exist because the engines sit on
different SDL versions: `Th06TouchBoard` (SDL2 glue) and `Th07TouchBoard` (SDL3 glue).

Board rules worth knowing before you change them:

- The whole screen is the stick; only the buttons and their dead zone do something else.
- Arrow keys are pressed **and** a direction vector is sent. The keys keep the engine's
  menus working; the vector is what makes movement analog.
- The stick is not drawn, and it is not pinned to where the thumb landed. Past full throw
  it re-anchors to one full throw towards the thumb (`TouchBoard.reanchor`), so reversing
  does not need a drag back across the press point. The threshold carries a sub-pixel
  tolerance because computing the new centre and measuring back rounds to *either side* of
  full throw in `float`; without it the stick rewrote itself every touch event.
- Inside a pause session the stick presses no arrows and reports a zero vector, because the
  pause menu reads arrows as "swap selection" and a live vector walks the ship behind the
  menu.
- Buttons default to the left. `TouchPreferences.isLeftHanded` treats anything but a stored
  `"right"` as left.

Engine side:

- **TH06** (`th06_engine.cmake`) patches `Player::HandlePlayerInputs` to read the vector
  before its button ladder and replace the result with the game's **orthogonal** speed ×
  the vector. Not the diagonal speed: this engine sets *both* axes for a diagonal and its
  diagonal value is already `orthogonal / sqrt(2)`, so using it divides twice and walks
  every diagonal at 70% speed. `th06_analog_speed_test` pins this.
- **TH07** (`th07_engine.cmake`) merges the vector into `Touch::GetPlayerDelta`, because
  the board consumes every finger and its own touch handler never sees one. That function
  returns *distance travelled*, and the engine subtracts what it consumed — so the patch
  clears the vector after reading it, or the ship accelerates without limit.
- Both patches apply **before** the sprite-animation block, which picks the walk animation
  from the sign of this frame's speed.

## What changed most recently, and why

Three rounds of device feedback, in order:

1. Eight-way movement → analog, pause button no longer closed the game, controls moved to
   the left, TH07 got the board it never had.
2. The stick graphic was removed and the stick made to follow the thumb.
3. TH07 never called `goFullscreen()`, so its board was laid out inside the system bars and
   the same fractions put its buttons higher than TH06's. Fixed in `goFullscreen()`.

Two of the bugs fixed in this stretch were mine, found by reviewing my own patch rather
than by a test: the TH06 diagonal-speed error, and the TH07 acceleration. Assume the same
class of mistake is possible in anything you write here — arithmetic and bookkeeping are
where this codebase's remaining risk lives, not types.

## Loose ends

- **The analog feel is uncalibrated.** `FULL_THROW_FRACTION` (*18% of the view's height*)
  is the only dial for stick sensitivity and for where the stick re-anchors; both go
  through `fullThrowOf`, so retuning it moves the re-anchor point too. If movement is
  twitchy or sluggish on the device, that constant is what to change. `CENTRE_DEAD_ZONE_DP`
  (8 dp) only governs the dead zone around the buttons.
- **TH07 music.** It imports `thbgm.dat` only alongside `bgm/thbgm.fmt`; a missing table no
  longer blocks startup. Whether audio actually plays on a device is unverified.
- **No Compose UI automation exists.** `skills/SOURCE_REVIEW.md` records this as a known
  gap: the closest candidates were browser/Playwright based. Do not pretend a source review
  is visual acceptance.
- **Screenshots, insets, and rotation** have not been exercised on a device since the board
  was added to TH07.

## Skills

`skills/README.md` is the entry point; it has a routing table and you are expected to read
the selected `SKILL.md` in full. Recent additions cover prose and design craft —
`humanizer`, `stop-slop`, `design-taste`, `impeccable`, `hallmark`, `taste-skill` — plus two
link indexes (`anti-slop-atlas`, `awesome-humanizer-skills`). The skills directory adds
guidance, never authority: platform rules, this file, and `AGENTS.md` outrank it.

Two of those (`impeccable`, `hallmark`) normally run through a bundled launcher binary that
was **not** vendored. Where their text says to run `scripts/impeccable`, read the project
context directly instead.

## Facts that are easy to get wrong

- `TakeScreenshot` in `AnmManager.cpp` is **safe** — every failure path goes to
  `cleanup`. An earlier theory that the pause menu crashed there was wrong.
- TH06's pause menu Quit returns to the **title screen**, not out of the app.
- TH06 replaces three engine sources with patched copies: `MainMenu.cpp` (demo skip, tap
  confirm, replay-failure reporting), `AsciiManager.cpp` (pause) and `Player.cpp` (analog
  movement). TH07 replaces six: `Supervisor.cpp`, `GameErrorContext.cpp`, `pbg4/Lzss.cpp`,
  `Player.cpp`, `Touch.cpp` and `main.cpp`. The patched copies land in the *build*
  directory as `*-android.cpp`, so the pinned trees stay untouched and `git status` stays
  clean.
- `Th06Native` loads `th06_validation` **then** `th06main`; the JNI bridge lives in the
  first. Getting this wrong produced a `UnsatisfiedLinkError` that looked like "Play does
  nothing".
- TH07's natives live in `libmain.so`; `Th07GameActivity` declares them as `static native`.
