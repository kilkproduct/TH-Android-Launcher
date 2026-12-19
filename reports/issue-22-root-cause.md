# #22 — Add existing support for the native version of Touhou 7.5

**Root cause report.** Two defects: the TH07.5 engine was never bundled into
any build (primary), and the launch report computed the wrong directory slug
(secondary).

## Symptom

Reporter: TH07.5 appears unsupported — the launcher reports the game as
missing/failing even though a native port exists upstream.

## Root cause

### A. The engine was never bundled (primary)

- The CMake gate was `EXISTS src/th075.cpp` — a path that does not exist in
  any candidate upstream tree, so the gate was **never true in any build**.
- The intended upstream (`Goan114`) is 404 — it went away, so no fetch could
  ever satisfy the gate either.
- Consequence: every v1.3.0 build shipped `th075_stub.cpp`. The stub prints a
  failure and exits. The install chain itself was fine — validation passed on
  `games/th075`, the activity started — there was no `engineBundled` check on
  that path, so the player got the stub's failure instead of the game.

### B. Report slug mismatch (secondary)

`publishLaunchReport` derived the report directory from
`title.lowercase()` = **"th07.5"**, while the import writes to
**"th075"**. The report file itself is stored centrally (filesDir), so it was
never lost — but its embedded paths said "(missing)" and
`LaunchReport.logsFor(saveRoot)` looked in `saves/th07.5`, so the
`th075-switch.log` never appeared in the report.

## Fix

**Engine (per maintainer's decision in commit `19be378`: vendor
saekaze/th075-switch):**

- `scripts/fetch-eagler-upstream.sh` pins saekaze/th075-switch @ `73741ed`
  (fetched cleanly); `.gitignore` excludes `th075-upstream/`; both
  `android-release.yml` and `multi-abi.yml` cache it (a cache hit must not
  skip the fetch).
- `th075_engine.cmake` rewritten: saekaze gate, staging (upstream `main.cpp`
  excluded — the Android host is `th075_android_main.cpp`), three Platform
  patches (include/locate_data `#else`/fallback anchors verified exact) +
  Renderer fullscreen ifdef, CP932 table generation, upstream determinism
  flags, SDL2 + Freetype::Freetype link (with an explicit `NOT TARGET`
  fatal guard), stub fallback retained when the tree is absent.
- `th075_engine_shim.cpp` (new): implements the `th075_engine_*` C API on
  saekaze's `Application` — input mapping (Z→A, X→B, SHIFT→C spell, S→D dash,
  ESC pause, RETURN cancel for hardware keyboards; 8-way stick with radius
  ≥ .25 and ± .38 axes), pause-menu state, cadence. Host-verified: compiles
  against the real upstream headers; 9/9 symbol parity both directions.
- `th075_android_main.cpp`: no window/GL/density-env ownership (engine
  owns them), `argv[1]` = data dir, step-error capture, density default → 1,
  `<algorithm>` for `std::clamp`, `SDL_SCANCODE_LSHIFT` (SDL2 has no
  `SDL_SCANCODE_SHIFT`), saekaze/CC0 header.

**Slug:**

- `Th075LaunchConfig.SLUG = "th075"` (DATA/SAVE derive from it);
- `MainActivity.publishLaunchReport(..., slug)` + `EXTRA_LAUNCH_FAILURE_SLUG`;
  validation call and both `Th075GameActivity` failure paths pass it (2
  senders, verified); `Th06` senders intentionally omit it —
  `title.lowercase()` = "th06" already matches.

**Related:** density gate (`prefs.contains(GPU_MODE) ? gpuMode() : 1` →
`render_density_for_gpu_mode` default 1), saekaze credits entry (Goan114
absent, test-asserted).

## Tests

- `scripts/test_th075_engine_contract.py` — 23 tests: symbol parity, slug
  mechanics (comment-stripped counts, no other `File(storage, ...)` builders),
  density path (`contains(GPU_MODE)` → `gpuMode()` → engine init), vendoring
  gate, workflow cache registration, credits, header/licence anchors, and
  patch-call argument parsing.
- **CI follow-up (run #75):** the first release build died at
  `th075_engine.cmake:62` with `patch anchor not found (#include \\)` — the
  anchors were quoted strings whose backslash ladder (`\\"`, `\\n`) ended
  the cmake argument early and shifted VAR/MATCH/REPLACEMENT/LABEL, so the
  anchor cmake searched for was not the string the file appeared to
  contain. All four anchors are now CMake **bracket arguments**
  (`[[...]]` — literal text, no escaping). Verified by executing the
  extracted patch regions of th075, th19 and th20 against the real vendored
  trees with host cmake: every anchor matched and every replacement
  applied. The contract test's tokenizer proves each of the 61 patch calls
  across the three engine cmakes still parses to exactly four arguments.
- Registered in **both** `android-release.yml` unittest lists (11 and 9
  files; `multi-abi.yml` runs no tests).
- Host checks: shim + sample TUs compile with real headers (GLES type stub
  scaffolding in /tmp only); `bash -n` on the fetch script; ctest 19/19.

## Verification status

Host tests pass; the fetch script ran clean at the pinned commit. No local
Android/NDK build, no device run, no CI run was possible in this environment —
the Android link and on-device behaviour are unverified here.
