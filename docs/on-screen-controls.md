# On-screen controls

All three titles (TH06, TH07, and TH08) are keyboard games. On a phone none can be played
without a board of some kind, and TH06 could not get past its title screen at all until one
existed. This is how the shared board works across TH06, TH07, and TH08.

## The layout

Five buttons and a stick that is the whole rest of the screen.

| Button | Label | Purpose |
| --- | --- | --- |
| Shoot | Shoot | Fires. Held for a whole stage, so it is the largest. |
| Bomb | Bomb | Bombs. |
| Focus | Focus | A latch: tap once to focus (slow speed + hitbox) until tapped again to unfocus. |
| Auto | Auto | A latch: one tap holds Shoot down until the next tap. |
| Pause | II (corner) | Escape, which opens and closes the game menu. |

The cluster takes the bottom corner and the stick is everything else. That is deliberate:
a stick you have to find is a stick that gets you killed, so the whole screen steers and
only the buttons do something else. The region around the buttons is a dead zone, so a
thumb sliding onto a button is not also steering.

Nothing is drawn for the stick — no ring, no knob. There is nothing to aim at: it starts
wherever the thumb lands, so a picture of it would only add clutter on top of the game
while telling the player nothing they did not just do. The buttons are drawn because they
are the things that have to be found.

**Both games place them identically.** The board fills the whole content view and is laid
out from the board's own rectangle alone, so a fraction of the height is the same point in
both games. What the two activities have to agree on is that rectangle: TH06 requested
fullscreen and TH07 did not, so with the system bars showing, TH07's board was laid out
inside a shorter area and the same fractions put its buttons higher up. TH07 now makes the
same request.

**The buttons start on the left.** `TouchPreferences.isLeftHanded` treats anything other
than a stored `"right"` as left, so a player who has never opened the setting gets the
left board. The setting still mirrors the cluster for anyone who wants the other side.

## Movement is analog

The engines move on eight button combinations, 45 degrees apart, and a stick made of key
presses inherits that: a thumb halfway between two of the eight is indistinguishable from
a thumb on one of them. Both engines are given a real direction instead.

`TouchBoard.vectorOf` turns a thumb's distance and bearing into `[x, y, magnitude]`: x to
the right, y down, magnitude the fraction of full speed from 0 to 1. A centred thumb is all
zeroes, which means "no direction" rather than "walk at speed zero". `TouchBoardView` sends
it on every touch event, and again as a zero vector when the finger lifts.

The vector is measured from `TouchBoard.reanchor`, not from the point the thumb pressed.
A stick pinned to its landing point cannot be thrown far enough on a phone: a thumb at the
screen edge is still only half a screen from where it started, so it never reaches full
speed, and reversing means dragging all the way back across that point before the ship
turns around. So once the thumb is *beyond* full throw, the stick moves to the point
exactly one full throw towards it. The heading is unchanged and the speed stays at maximum
— the distance is still exactly one full throw — but the thumb is no longer pinned, so
pulling back turns the ship at once and a thumb at the screen edge has somewhere to go.

The move is idempotent, which matters because it runs on every touch event: afterwards the
thumb is exactly one full throw from the new centre and the test is a strict `>`, so a
resting thumb settles instead of ratcheting the stick across the screen.

That vector travels two different ways, because the two engines are different:

- **TH06** (`th06_engine.cmake`) patches `Player::HandlePlayerInputs` to read the vector
  before the button ladder and to replace its result with the game's per-axis speed times
  the vector. TH06 has no analog path of its own.

  It must be the per-axis (`orthogonal`) speed, not the diagonal one. This engine stores a
  per-axis speed and sets *both* axes for a diagonal, so its diagonal speed is already
  `orthogonal / sqrt(2)`; scaling both axes of a unit vector by that value divides twice
  and walks every diagonal at seventy per cent speed. `th06_analog_speed_test` pins this
  against the engine's own table.
- **TH07** (`th07_engine.cmake`) patches `Touch::GetPlayerDelta`, which is the function the
  engine already uses for its own touch steering. TH07 *has* analog movement, but its touch
  handler needs raw finger events and the board consumes every finger to have buttons at
  all. Merging the vector in there keeps the engine's own touch logic -- focus, auto-shoot
  while moving, the bomb zone -- in charge.

  That delta is a *distance the finger travelled*, not a velocity: the engine turns it into
  a speed and then subtracts what it consumed, or zeroes it. The patch clears the vector
  after reading it for the same reason. Handing the engine the same value twice would read
  as continued finger travel and the player would accelerate for as long as the stick was
  held. The board re-sends the vector on every event, so nothing is lost.

Both patches apply the vector before the sprite-animation block, because that block picks
the walk animation from the sign of this frame's speed. Applying it later would move the
player without ever changing the sprite.

Both also clamp: the app clamps the vector to unit length, and each engine multiplies its
own maximum speed by it. Nothing on a phone can move faster than the game allows, and
half a stick is half speed.

`android_move_vector.{hpp,cpp}` is the shared channel: one atomic 64-bit word holding both
floats, so the engine cannot read a new x beside an old y, and NaN is refused as a stop
because a NaN in a position is permanent.

## The pause menu

Pause presses Escape, which is `TH_BUTTON_MENU` / `PAUSE` across all three engines.

Four separate input issues previously broke pause-menu navigation on touchscreens:

1. **An in-flight steering thumb could jump the pause cursor.** On the rising edge of
   Pause (and whenever the engine reports the pause menu open),
   `TouchBoard.Presses.suppressSteering()` drops the currently active steering pointer
   until that finger lifts.
2. **Pause menus read strict rising edges with no key repeat.** TH06 (`WAS_PRESSED`),
   TH07 (`WAS_PRESSED_RAW`), and TH08 (`inp.pressed`) advance the pause cursor once per
   rising edge of UP/DOWN without auto-repeat, so holding a continuous stick direction
   could never scroll past the first option and reversing required crossing back past the
   original touchdown anchor. All three engines now expose their real pause/retry menu
   state (`Th06Native.isInPauseMenu`, `Th07GameActivity.isInPauseMenu`,
   `Th08BoardNative.isInPauseMenu`). While paused, `TouchBoardView` switches non-button
   touches to `TouchBoard.MenuScroller` + `TouchBoard.KeyPulseQueue`, emitting discrete
   50 ms pulses separated by 50 ms release gaps as the finger drags or flicks up/down.
3. **Quick swipes and taps (< 16 ms) were lost between 60 Hz polls.** Both
   `KeyPulseQueue` and `MinHoldTracker` keep menu scroll steps and action button taps
   held for at least 50 ms (~3 frames at 60 Hz) so fast swipes and confirmations always
   register.
4. **Latched `Auto` shoot blocked confirmation.** While the pause menu is active,
   `TouchBoardView` temporarily suspends latched auto-shoot so `KEYCODE_Z` is released
   and tapping `Shoot` delivers a crisp rising edge to confirm the selected option,
   automatically resuming `Auto` once gameplay continues.
5. **Escape was consumed twice on the opening frame in TH06.** The TH06 patch disables
   that one close-on-Escape call site.

## What is not claimed

Source wiring is not runtime proof. The board has been verified to compile and its pure
functions are unit-tested, but the analog feel on a device, and whether the pause menu
behaves for every engine menu, still need a device check.
