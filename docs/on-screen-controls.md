# On-screen controls

Both games are keyboard games. On a phone neither can be played without a board of
some kind, and TH06 could not get past its title screen at all until one existed. This
is how the board works, for both engines.

## The layout

Five circle buttons and a stick that is the whole rest of the screen.

| Button | Label | Purpose |
| --- | --- | --- |
| Shoot | S | Fires. Held for a whole stage, so it is the largest. |
| Bomb | B | Bombs. |
| Focus | F | Slows the player and shows the hitbox. |
| Auto | A | A latch: one tap holds Shoot down until the next tap. |
| Pause | (corner) | Escape, which opens and closes the game menu. |

The cluster takes the bottom corner and the stick is everything else. That is deliberate:
a stick you have to find is a stick that gets you killed, so the whole screen steers and
only the buttons do something else. The region around the buttons is a dead zone, so a
thumb sliding onto a button is not also steering.

**The buttons start on the left.** `TouchPreferences.isLeftHanded` treats anything other
than a stored `"right"` as left, so a player who has never opened the setting gets the
left board. The setting still mirrors the cluster for anyone who wants the other side.

## Movement is analog

The engines move on eight button combinations, 45 degrees apart, and a stick made of key
presses inherits that: a thumb halfway between two of the eight is indistinguishable from
a thumb on one of them. Both engines are given a real direction instead.

`TouchBoard.vectorOf` turns a thumb's distance and bearing from where it landed into
`[x, y, magnitude]`: x to the right, y down, magnitude the fraction of full speed from 0
to 1. A centred thumb is all zeroes, which means "no direction" rather than "walk at speed
zero". `TouchBoardView` sends it on every touch event, and again as a zero vector when the
finger lifts.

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

Pause presses Escape, which is `TH_BUTTON_MENU` in both engines: it opens the game menu and
closes it again.

Two things made this feel broken before:

1. **The stick kept pressing arrow keys.** The pause menu has two items and reads
   `WAS_PRESSED(UP) || WAS_PRESSED(DOWN)` as "swap the selection". A thumb still on the
   stick therefore picked Quit for the player, and the game returned to the title screen.
   `TouchBoard.stickPressesArrows` stops the stick pressing arrows from the pause key going
   down until it goes down again -- exactly the stretch in which a menu is open. It is not
   a permanent latch, because the title screen's menus need arrows like anything else.
2. **Escape was consumed twice on the opening frame.** The frame that opens the menu also
   ran the menu's own update, which read the same Escape and closed it again. The TH06
   patch disables that one call site.

## What is not claimed

Source wiring is not runtime proof. The board has been verified to compile and its pure
functions are unit-tested, but the analog feel on a device, and whether the pause menu
behaves for every engine menu, still need a device check.
