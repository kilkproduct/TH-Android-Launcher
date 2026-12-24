# v1.4.1 stability fixes — root causes, changes, tests, limitations

Branch work for the v1.4.1 stability release. Three reported problem areas:
TH07.5 (TH075) gameplay feel, TH19/TH20 audio+graphics stutter, and language
downloads that failed or appeared to succeed without effect. Each cause below
was established from source (and, for the language server, live probes of
`srv.thpatch.net`); device/runtime verification is listed separately from
source-level verification throughout.

## TH19 — frame pacing (fixed, source-proven)

**Root cause.** `th19_android_main.cpp` stepped the engine *before* pacing and
then computed a frame debt it discarded (`std::min(debt_ms - kTargetFrameMs,
kTargetFrameMs)` into a dead variable; `previous_ms` statically zero). The
only real guard was a 1 ms sleep after stepping. The engine step was therefore
called back-to-back; between ticks the SDL thread polled events and pumped
audio in a spin, and on high-refresh panels the internal `FixedStep`
accumulator was fed far more often than its 60 Hz design assumed. TH20's host
already paced correctly, which isolated the bug to TH19's loop.

**Fix.** Pace-before-step with TH20's exact scheme: elapsed clamped to
0–50 ms, debt accumulator, skip-and-`SDL_Delay(1)` when ahead, debt clamped to
one frame, backgrounded branch resets the debt. Files: `th19_android_main.cpp`.

Verified by `scripts/test_pacing_engine_contracts.py` (ordering, clamp,
dead-code absence). Not device-verified: frame-time consistency on hardware
still needs a pass; the fix removes the proven spin, it does not by itself
prove a given device's panel/GPU behaviour.

## TH20 — pacing already correct; audio path audited, no host change

**Finding.** TH20's host loop already implements pace-then-step correctly.
Its audio is module-driven: the wasm module decides queueing, the host maps
`SDL_PutAudioStreamData`→`SDL_QueueAudio` (1024-sample device buffers) and
already carried underrun diagnostics from earlier work. No sample-rate
conversion happens host-side. The pacing contract suite now pins TH20's loop
as a regression anchor so it cannot silently decay into TH19's old shape.

## TH075 — double pacing, 0-tick spins, dead physical gamepad (fixed, source-proven)

**Root causes.**

1. The host ran its own debt accumulator (`frame_pace()`) *on top of* the
   engine's `FrameCadence`, and stepped the engine every loop iteration
   regardless. When the cadence returned 0 ticks (normal between 60 Hz
   ticks), the step still called `commit()` (no-op without a presented frame)
   and `audio.pump()`, and the loop busy-polled events/touch at up to
   ~1000 Hz. Upstream paces by vsync-blocking swap plus a ≥1-tick guarantee —
   correct only on a 60 Hz panel.
2. A physical SDL gamepad did nothing: neither the shim nor upstream samples
   `SDL_GameController` state (the touch board's synthetic keys are the only
   input path that existed).

**Fix.** The host now sleeps in `SDL_WaitEventTimeout` until the next 60 Hz
step is due (waking instantly for touch/lifecycle events, so input latency
does not grow), drops owed slots after a stall instead of bursting, and keeps
the backgrounded 50 ms park + audio suspension. The engine cadence is
unchanged (≤4 catch-up ticks, debt ≤0.1 s) — at a 60 Hz step cadence it
returns ≥1 tick in steady state at any panel refresh. The shim merges the
first attached gamepad into the same held bits as the touch board
(D-pad/stick with the same 0.38 gate; South = weak attack + dash mirroring
touch SHOOT; East = strong; West = dash; North = spell; Start/Back =
Escape), sampled per-button so simultaneous inputs work; detach is handled.
Files: `th075_android_main.cpp`, `th075_engine_shim.cpp`.

Verified by `scripts/test_pacing_engine_contracts.py`. Not device-verified:
on-hardware frame pacing, touch latency, and physical-pad feel still need a
device pass (no device was available for this work).

## Language downloads — pipeline rebuilt where it lied (fixed, source + live-server proven)

**Root causes found by tracing selection → install → engine read:**

1. **Dependencies never installed.** `installTranslation` took only the first
   offer; the manifest's `dependencies` (`nmlgc/base_tsa`, `base_tasofro`,
   `script_latin`, `western_name_order`) were never fetched. Live probe also
   showed the server layout is **flat** — `nmlgc/base_tsa` is served at
   `/base_tsa/` — so the old repository-prefixed catalogue path 404s.
2. **Truncated downloads accepted.** `readBounded` ignored `Content-Length`
   (not visible through the old `open` lambda) and reported progress total
   `-1` forever; a connection dropped mid-body produced a clean EOF and a
   "complete" file on disk.
3. **Half-installed state reported as installed.** Files were written
   straight into the live overlay; a mid-install failure left new files
   under the previous `.installed` marker.
4. **Offline ≡ unavailable.** Discovery swallowed every exception (network
   failure looked like "language not published", English force-added) and
   `offersFor` swallowed manifest failures the same way.
5. **Dead formats installed as success.** `.jdiff` dialogue diffs and thcrap
   `.js` scripts (data for thcrap's hook engine, which no launcher engine
   implements — verified: no jdiff applicator exists in any engine or
   upstream) were written verbatim and counted as installed.
6. **Engine probes missed the installer's layout** (`thpatch/data/...`):
   TH09/TH10/TH11/TH12 probed basename-only; TH15/TH17/TH20 had no probe at
   all. TH06/07/13/14/16/19 were already aligned (TH19's cmake-injected
   `read_asset` probe was found, not assumed).

**Fixes** (`TranslationInstaller.kt`, `ThcrapPatch.kt`, `MainActivity.kt`,
plus native probes in TH09–TH12 repo files and TH12/TH15/TH17/TH20 cmakes):

- Dependency closure resolved before any disk write (flat path first);
  unreadable dependency manifest aborts; readable-but-unlisted dependency
  (`base_tsa` today — its `files.js` 404s/500s on the public server) installs
  zero files without aborting.
- Downloads stage into `.lang-staging/`, verify declared length and
  non-emptiness, then commit by whole-tree overlay swap (backup-restore on
  failure) with the marker written last. Marker gains `deps=`/`skipped=`.
- Progress totals come from `Content-Length`.
- Discovery/ offers surface transport failure distinctly from absence.
- `.jdiff`/`.js` (except `musiccmt.js`, converted to `musiccmt.txt`) are
  classified unsupported, skipped, counted in the marker and the install
  summary — never downloaded.
- TH09/TH10/TH11/TH12 now probe the full engine-relative path before
  basename; TH15 (`ApplicationState::read`), TH17 (web
  `ApplicationState::read`), TH20 (WASI `path_open`/`path_filestat_get`,
  read-only opens) gained `thpatch/` probes at their choke points.

**Tests.** `TranslationInstallerTest` (deps installed/aborted, truncation,
empty body, mid-install atomicity, jdiff/js skip+count, progress totals,
offline offers) and `ThcrapPatchTest` (classification) updated/extended;
`scripts/test_thpatch_overlay_contracts.py` pins every engine's probe shape
and simulates each new cmake patch sequence against the real fetched
upstreams (anchors unique, single application). `docs/localization.md`
documents the pipeline and the coverage table.

**Known limitation (honest).** TH17/TH19/TH20 dialogue in the language packs
is predominantly `.jdiff`; without a thcrap hook-engine/jdiff applicator
those texts stay in the original language while verbatim assets (images,
UI) localize. Implementing per-format jdiff applicators (TH19 `.msg` JSON
path→lines maps were inspected) needs the original game files to rebuild
against and is out of scope for a stability release; the installer now says
so instead of pretending.

## Verification status

- Python contract suites: 14/14 pass locally (12 pre-existing + pacing +
  overlay). CMake patch sequences simulated against fetched upstreams.
- Kotlin static precheck (`scripts/kotlin_compilation_check.py`): passes.
- **Not run** (no local JDK/Android SDK in the work environment, and the
  standing instruction was not to run GitHub workflows): JUnit tests, APK
  builds, CTest. First CI dry-run is the compile gate for the Kotlin and
  native changes.
- **Not device-verified**: TH19/TH075 frame pacing on hardware, TH075
  physical gamepad, end-to-end language installs against real game data.
  Source-level evidence is documented per item above; none of the fixes
  above claim device proof they do not have.
