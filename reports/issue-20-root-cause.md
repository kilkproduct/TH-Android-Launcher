# #20 — Improve the touch control options (integrated D-pad)

**Root cause report.** Not a single bug but a missing capability: the shipped
control options did not include the integrated D-pad the reporter asked for
(the GameKeyboard-style single pad), which is essential for touch players of
bullet-hell and fighting titles.

## What existed before this change

- v1.3.0 shipped: analog-stick vs arrow-key methods, handedness, button
  size/opacity, joystick dead zone, layout editor.
- Commit `ec5d94f` (already on the branch) added the D-pad's **model**:
  `TouchBoard.dpadGeometry` (pad sits exactly where the arrow pad sits, same
  size, side setting honoured), `TouchBoard.dpadDirectionOf` (eight 45°
  sectors read from the thumb's angle, 14 dp dead centre) plus unit tests, and
  `TouchPreferences.CONTROL_METHOD_DPAD` storage/parsing. Its message listed
  what was still to wire: the view, the Settings row and preview, and TH07.5's
  buttons.

## What was missing (now implemented)

1. **TouchBoardView wiring** — the pad is drawn (rounded square + knob that
   leans with the held direction), hit-tested, and emitted:
   - one pointer claims the pad; direction comes from `dpadDirectionOf`;
   - output is `DPAD` key events — the same keys the four arrow buttons
     press — so every engine reads it through a path it already has
     (diagonals = two keys, deterministic order via `SdlKey.entries`);
   - `steersAt` refuses the D-pad scheme, so no analog vector is sent on top
     (no double movement); `onStick` therefore only ever sends the neutral
     vector;
   - in a pause menu the pad is not claimed: the existing swipe scroller owns
     navigation, so a resting pad thumb cannot walk the cursor;
   - state resets on pointer up/cancel, `releaseAll`, and method switch.
2. **Settings row** — a third segmented option "D-pad" (regular / arrow keys /
   D-pad), the pad-side sub-row now shows for the D-pad too (it uses the same
   side setting), with D-pad-specific detail strings.
3. **Preview** — the controls sketch draws the D-pad (square with knob)
   wherever the arrow plus would appear, updates the playfield caption and the
   screen-reader description.
4. **`steersAt` guard** in `TouchBoard` (mirrors the arrow-keys guard).

## TH07.5 "fighting-game buttons" (roadmap item) — evaluated, not changed

The shim maps all four of the game's buttons onto the existing board:
A(weak)=SHOOT·Z, D(dash)=SHOOT·S, B(strong)=BOMB·X, C(spell)=FOCUS·SHIFT, plus
ESC=pause and RETURN=cancel for hardware keyboards. No game button is
unreachable, so no control was added; per-game button *labels* would need
per-game control lists and are out of scope for this issue.

## Tests

- `TouchBoardTest`: two new tests — the D-pad scheme never steers the analog
  stick (with a sanity assertion that the regular scheme does), and the scheme
  hides the four arrow keys while the arrow scheme shows them. The existing
  8-direction/dead-zone/geometry tests from `ec5d94f` still apply.
- All 16 game activities pass `TouchPreferences.controlMethod(prefs)` into
  their board, so the setting applies everywhere (verified by grep).

## Verification status

Kotlin static check reports no issues in the touched files (the 7 reported
items are pre-existing in the `rust/th08-upstream` submodule). Unit tests are
written for CI; no local Android build, device run, or CI run was possible in
this environment.
