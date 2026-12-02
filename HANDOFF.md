# Hand-off

For the agent picking this up. Written 2026-11-29, at the end of a long session on
`arena/85cd5fe6-touhouandroidnative` (PR #3). Read this before touching anything.

## What this is

An Android launcher that runs the user's own copies of **TH06** (*Embodiment of Scarlet
Devil*) and **TH07** (*Perfect Cherry Blossom*) under native SDL. It bundles no game data,
no invented stand-in engine, and no proprietary fonts: what runs is the pinned upstream
decompilation and the archives the user imports. TH06 runs the pinned `GensokyoClub/th06`
port through SDL2. TH07 runs the pinned `some100/th07` fork through SDL3.

TH08 is **not** integrated and must stay that way until gates A–E pass. That is not a
preference; it is written down in `docs/games/th08/port-notes.md`, and that file also
explains why the older TH08 plan in `docs/architecture-audit.md` is historical and is not
authorisation to start.

The launcher (Compose, `MainActivity.kt`) owns library, import, title pages, settings,
readiness, and failure reporting. The engines own simulation, rendering, frame timing,
input, and audio. Keep that split.

## Where things stand

| | State |
|---|---|
| Branch | `arena/85cd5fe6-touhouandroidnative`, PR #3 open against `main` |
| CI | Green on both jobs (`android`, `native-tests`) as of `fc9f053` |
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
  generated `.cpp` with `g++ -fsyntax-only` against the pinned sources. The useful signal is
  *no new diagnostics over the unpatched file*, not zero diagnostics: upstream does not
  compile clean (below).
- **A green build is not playability.** Device behaviour is the user's report, not ours.

The two commands worth knowing, since neither is obvious:

```sh
# Native regression suite (host). Needs the gitlinks populated first -- see above --
# and pins them back to empty gitlinks afterwards, or the tree is dirty.
cp -a native /tmp/mirror/native          # mirror the layout the CMakeLists expects
cmake -S /tmp/mirror/native -B /tmp/vn -DCMAKE_BUILD_TYPE=Debug
cmake --build /tmp/vn -j4
ctest --test-dir /tmp/vn --output-on-failure        # expect 8/8

# The channel maths on its own, with the project's own flags, no CMake needed.
g++ -std=c++17 -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG \
    -o /tmp/mvtest android/app/src/main/cpp/android_move_vector_test.cpp \
    android/app/src/main/cpp/android_move_vector.cpp && /tmp/mvtest
```

CI is a single Gradle invocation, `testDebugUnitTest lintDebug assembleDebug`, run under
`set -o pipefail`. So a green `android` job means the JVM tests passed, lint passed, the
ARM64 native build linked, and `scripts/check-apk.sh` verified the APK. Read a failure there
as "the tests failed" before assuming the build broke.

**Upstream code does not survive strict warning flags.** TH06's `src/Player.cpp` emits 56
warnings under `-Wall -Wextra -Wconversion -Wsign-conversion` *before* any patch is
applied, so it becomes 56 errors with `-Werror`. The host tests use those flags because our
own code is clean under them; the engine is not. Compile a patched engine file with
`-fsyntax-only` (or `-w`) and compare its count against the unpatched file, never with
`-Werror`, or you will spend the session on upstream's casts. Reproduce the baseline with:

```sh
g++ -std=c++17 -Wall -Wextra -Wconversion -Wsign-conversion -fsyntax-only \
    -I <th06>/src -I <sdl2-include-with-SDL2-prefix> <th06>/src/Player.cpp
```

It needs an include directory laid out as `SDL2/SDL_video.h`, because the engine includes
the headers with the `SDL2/` prefix; `native/` builds that shim itself.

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

## Where a failure message appears

This was reworked last, and the rule is easy to undo by accident. A message is about **one
game or none**; `messageGame: String?` on `MainActivity` holds which.

- A launch failure, a crash note, and a stored report each set it to the game they came
  from. `LaunchReport.gameOf` reads it back out of the report's first line
  (`<NAME> could not start`, matched case-insensitively and only when a space follows, so
  `TH060` and `TH08` stay unattributed).
- Attribution shows the message and its copy-log button under that game's poster in
  `TitleRow`, and on that game's page via `statusOverride`. It is **not** shown on the
  library line — otherwise opening the other game reports a failure you were not running.
- `messageGame == null` is the library's own line: import results, translation progress,
  and failures whose title the build does not recognise. An unrecognised title falls back
  here on purpose, because attributed messages skip the library line and a bad id would
  otherwise be shown nowhere.

`TitleRow` takes `statusGame`/`status`/`showCopyLog`/`onCopyLog` for this; `PosterTile` no
longer takes a `modifier` because each card is now wrapped in a `Column`. Two tests cover
`gameOf`, including the near-miss titles.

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

- **The analog feel is uncalibrated**, and it is tuned in two places that are easy to
  confuse. The *stick's* geometry is `FULL_THROW_FRACTION` (18% of the view's height) in
  `TouchBoard.kt`: how far a thumb must travel to reach full throttle, and therefore where
  the stick re-anchors, since both go through `fullThrowOf`. `CENTRE_DEAD_ZONE_DP` (8 dp)
  only governs the dead zone around the buttons. The *engine's* sense of it differs per
  title, and this is worth understanding before touching either: **TH07** multiplies the
  vector by `ANDROID_STICK_PIXELS` (64.0, in `th07_engine.cmake`) to produce a distance,
  deliberately larger than any speed the game allows, so the engine's own clamp sets the
  pace. **TH06** has no such constant: its patch multiplies the game's own orthogonal
  speed by the vector's length, so the table sets the pace and the stick only supplies
  direction and fraction. Two different means to the same division of labour. If the ship
  lurches or feels sluggish, `FULL_THROW_FRACTION` is the shared dial; `ANDROID_STICK_PIXELS`
  affects TH07 alone, and only matters if it ever drops below the game's top speed.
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
