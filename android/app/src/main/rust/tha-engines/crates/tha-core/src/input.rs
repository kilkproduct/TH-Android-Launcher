//! Input abstraction shared by the three engines.
//!
//! Physical inputs arrive from the host as *codes*: SDL keyboard scancodes (0..512),
//! synthetic controller button codes ([`CODE_CONTROLLER_A`] and friends) and analog
//! stick axes. A [`KeyMap`] turns codes into the engine-level [`Button`] bits, and
//! [`InputState`] adds the per-frame press/release edges and the eight-way direction
//! the games reason with.
//!
//! Why codes and not named keys: the launcher persists key maps as numbers in each
//! engine's config file, and Android's on-screen buttons already deliver key events
//! through SDL. Nothing here knows about Android, touch, or keyboards, so the same
//! mapping code runs in host tests.

/// Digital buttons, one bit each.
pub mod button {
    pub const UP: u32 = 1 << 0;
    pub const DOWN: u32 = 1 << 1;
    pub const LEFT: u32 = 1 << 2;
    pub const RIGHT: u32 = 1 << 3;
    /// TH07.5 A (weak attack / close melee), TH19 and TH20 shot.
    pub const A: u32 = 1 << 4;
    /// TH07.5 B (strong attack), TH19 and TH20 spell card / bomb.
    pub const B: u32 = 1 << 5;
    /// TH07.5 C (projectile), TH19 spirit strike / ability card.
    pub const C: u32 = 1 << 6;
    /// TH07.5 D (dash, graze, hyper jump), unused by TH19/TH20.
    pub const D: u32 = 1 << 7;
    /// TH19/TH20 focused (slow) movement.
    pub const FOCUS: u32 = 1 << 8;
    pub const START: u32 = 1 << 9;
    pub const SELECT: u32 = 1 << 10;
    pub const PAUSE: u32 = 1 << 11;
    pub const L: u32 = 1 << 12;
    pub const R: u32 = 1 << 13;

    /// Every direction bit, for convenience.
    pub const DIRECTIONS: u32 = UP | DOWN | LEFT | RIGHT;
}

pub use button::*;

/// Synthetic code space for controller buttons. Chosen above the 512 SDL scancodes so
/// a keyboard and a gamepad can be mapped at the same time without collision.
pub const CODE_CONTROLLER_BASE: u32 = 0x2000;
pub const CODE_CONTROLLER_A: u32 = CODE_CONTROLLER_BASE;
pub const CODE_CONTROLLER_B: u32 = CODE_CONTROLLER_BASE + 1;
pub const CODE_CONTROLLER_X: u32 = CODE_CONTROLLER_BASE + 2;
pub const CODE_CONTROLLER_Y: u32 = CODE_CONTROLLER_BASE + 3;
pub const CODE_CONTROLLER_BACK: u32 = CODE_CONTROLLER_BASE + 4;
pub const CODE_CONTROLLER_START: u32 = CODE_CONTROLLER_BASE + 5;
pub const CODE_CONTROLLER_LEFT_SHOULDER: u32 = CODE_CONTROLLER_BASE + 6;
pub const CODE_CONTROLLER_RIGHT_SHOULDER: u32 = CODE_CONTROLLER_BASE + 7;
pub const CODE_CONTROLLER_DPAD_UP: u32 = CODE_CONTROLLER_BASE + 8;
pub const CODE_CONTROLLER_DPAD_DOWN: u32 = CODE_CONTROLLER_BASE + 9;
pub const CODE_CONTROLLER_DPAD_LEFT: u32 = CODE_CONTROLLER_BASE + 10;
pub const CODE_CONTROLLER_DPAD_RIGHT: u32 = CODE_CONTROLLER_BASE + 11;

/// Player two's controller codes occupy the next block, so two pads on one device do
/// not press each other's buttons. The host offsets by `0x100` per pad index.
pub const CODE_CONTROLLER_BASE_P2: u32 = CODE_CONTROLLER_BASE + 0x100;

/// SDL keyboard scancodes the engines bind by default. Values are USB HID usages,
/// which is what SDL calls a scancode; they are stable across SDL2 releases.
pub mod scancode {
    pub const RETURN: u32 = 40;
    pub const ESCAPE: u32 = 41;
    pub const SPACE: u32 = 44;
    // Letters, in USB HID order (SDL's scancode == HID usage for the keyboard page).
    pub const A: u32 = 4;
    pub const B: u32 = 5;
    pub const C: u32 = 6;
    pub const D: u32 = 7;
    pub const F: u32 = 9;
    pub const I: u32 = 12;
    pub const J: u32 = 13;
    pub const K: u32 = 14;
    pub const L: u32 = 15;
    pub const M: u32 = 16;
    pub const N: u32 = 17;
    pub const T: u32 = 23;
    pub const U: u32 = 24;
    pub const V: u32 = 25;
    pub const X: u32 = 27;
    pub const Z: u32 = 29;
    pub const RIGHT: u32 = 79;
    pub const LEFT: u32 = 80;
    pub const DOWN: u32 = 81;
    pub const UP: u32 = 82;
    pub const LEFT_CTRL: u32 = 224;
    pub const LEFT_SHIFT: u32 = 225;
    pub const P: u32 = 19;
    pub const RETURN_ALT: u32 = 88;
}

/// One key binding table.
#[derive(Clone, Debug, Default)]
pub struct KeyMap {
    bindings: Vec<(u32, u32)>,
}

impl KeyMap {
    pub fn new() -> KeyMap {
        KeyMap {
            bindings: Vec::new(),
        }
    }

    /// Binds `code` to `button`, replacing any previous binding for that code.
    pub fn bind(&mut self, code: u32, button: u32) {
        if let Some(slot) = self.bindings.iter_mut().find(|(entry, _)| *entry == code) {
            slot.1 = button;
        } else {
            self.bindings.push((code, button));
        }
    }

    /// Removes every binding for `button`.
    pub fn unbind_button(&mut self, button: u32) {
        self.bindings.retain(|(_, bound)| *bound != button);
    }

    /// Removes the binding for `code`.
    pub fn unbind_code(&mut self, code: u32) {
        self.bindings.retain(|(bound, _)| *bound != code);
    }

    pub fn bindings(&self) -> &[(u32, u32)] {
        &self.bindings
    }

    /// The buttons held, given the codes that are down this frame.
    pub fn resolve(&self, held_codes: &[u32]) -> u32 {
        let mut mask = 0u32;
        for (code, button) in &self.bindings {
            if held_codes.contains(code) {
                mask |= *button;
            }
        }
        mask
    }

    /// Keyboards default for TH07.5: arrows move, Z/X/C/V are A/B/C/D, matching the
    /// original's documented default mapping, plus Enter for start and Escape for
    /// pause. A gamepad's d-pad and face buttons are bound too, since the launcher
    /// supports controllers everywhere else.
    pub fn fighting_default() -> KeyMap {
        let mut map = KeyMap::new();
        map.bind(scancode::UP, button::UP);
        map.bind(scancode::DOWN, button::DOWN);
        map.bind(scancode::LEFT, button::LEFT);
        map.bind(scancode::RIGHT, button::RIGHT);
        map.bind(scancode::Z, button::A);
        map.bind(scancode::X, button::B);
        map.bind(scancode::V, button::C);
        map.bind(scancode::C, button::D);
        map.bind(scancode::RETURN, button::START);
        map.bind(scancode::ESCAPE, button::PAUSE);
        map.bind(CODE_CONTROLLER_DPAD_UP, button::UP);
        map.bind(CODE_CONTROLLER_DPAD_DOWN, button::DOWN);
        map.bind(CODE_CONTROLLER_DPAD_LEFT, button::LEFT);
        map.bind(CODE_CONTROLLER_DPAD_RIGHT, button::RIGHT);
        map.bind(CODE_CONTROLLER_A, button::A);
        map.bind(CODE_CONTROLLER_B, button::B);
        map.bind(CODE_CONTROLLER_X, button::C);
        map.bind(CODE_CONTROLLER_Y, button::D);
        map.bind(CODE_CONTROLLER_START, button::START);
        map.bind(CODE_CONTROLLER_LEFT_SHOULDER, button::L);
        map.bind(CODE_CONTROLLER_RIGHT_SHOULDER, button::R);
        map
    }

    /// Second-player mappings for local versus: the original's second player would use
    /// its own keys. IJKL plus numpad-style action keys keeps the two players apart on
    /// a physical keyboard, and a second controller works too.
    pub fn fighting_default_player2() -> KeyMap {
        let mut map = KeyMap::new();
        // SDL scancodes: I=12, K=14, J=13, L=15.
        map.bind(12, button::UP);
        map.bind(14, button::DOWN);
        map.bind(13, button::LEFT);
        map.bind(15, button::RIGHT);
        map.bind(23, button::A); // T
        map.bind(28, button::B); // Y
        map.bind(24, button::C); // U
        map.bind(30, button::D); // 1
        map.bind(CODE_CONTROLLER_BASE_P2 + 8, button::UP);
        map.bind(CODE_CONTROLLER_BASE_P2 + 9, button::DOWN);
        map.bind(CODE_CONTROLLER_BASE_P2 + 10, button::LEFT);
        map.bind(CODE_CONTROLLER_BASE_P2 + 11, button::RIGHT);
        map.bind(CODE_CONTROLLER_BASE_P2, button::A);
        map.bind(CODE_CONTROLLER_BASE_P2 + 1, button::B);
        map.bind(CODE_CONTROLLER_BASE_P2 + 2, button::C);
        map.bind(CODE_CONTROLLER_BASE_P2 + 3, button::D);
        map
    }

    /// Keyboard defaults for TH19 and TH20: arrows move, Z shoots, X is the
    /// charge/bomb button, C is the spirit strike / ability card, Left Shift focuses,
    /// Escape pauses. This mirrors the original games' defaults (Z shot, X spell card,
    /// Shift slow) with the extra button TH19 needs for spirits and TH20 for stones.
    pub fn shooter_default() -> KeyMap {
        let mut map = KeyMap::new();
        map.bind(scancode::UP, button::UP);
        map.bind(scancode::DOWN, button::DOWN);
        map.bind(scancode::LEFT, button::LEFT);
        map.bind(scancode::RIGHT, button::RIGHT);
        map.bind(scancode::Z, button::A);
        map.bind(scancode::X, button::B);
        map.bind(scancode::C, button::C);
        map.bind(scancode::LEFT_SHIFT, button::FOCUS);
        map.bind(scancode::RETURN, button::START);
        map.bind(scancode::ESCAPE, button::PAUSE);
        map.bind(scancode::P, button::PAUSE);
        map.bind(CODE_CONTROLLER_DPAD_UP, button::UP);
        map.bind(CODE_CONTROLLER_DPAD_DOWN, button::DOWN);
        map.bind(CODE_CONTROLLER_DPAD_LEFT, button::LEFT);
        map.bind(CODE_CONTROLLER_DPAD_RIGHT, button::RIGHT);
        map.bind(CODE_CONTROLLER_A, button::A);
        map.bind(CODE_CONTROLLER_B, button::B);
        map.bind(CODE_CONTROLLER_X, button::C);
        map.bind(CODE_CONTROLLER_LEFT_SHOULDER, button::FOCUS);
        map.bind(CODE_CONTROLLER_RIGHT_SHOULDER, button::FOCUS);
        map.bind(CODE_CONTROLLER_START, button::START);
        map.bind(CODE_CONTROLLER_BACK, button::PAUSE);
        map
    }

    /// Serialises to `<prefix>.keyN=` / `<prefix>.btnN=` pairs.
    pub fn write_config(&self, config: &mut crate::config::Config, prefix: &str) {
        config.set(&format!("{}.count", prefix), self.bindings.len().to_string());
        for (index, (code, button)) in self.bindings.iter().enumerate() {
            config.set(&format!("{}.key{}", prefix, index), code.to_string());
            config.set(&format!("{}.btn{}", prefix, index), button.to_string());
        }
    }

    /// Reads bindings written by [`KeyMap::write_config`]. A stored binding that is
    /// out of range is skipped and reported through the config's warnings rather than
    /// leaving a button that can never be pressed.
    pub fn read_config(&mut self, config: &mut crate::config::Config, prefix: &str) -> bool {
        let count_key = format!("{}.count", prefix);
        if !config.contains(&count_key) {
            return false;
        }
        let count = config.get_i32_clamped(&count_key, 0, 0, 128) as usize;
        let mut restored = KeyMap::new();
        for index in 0..count {
            let code_key = format!("{}.key{}", prefix, index);
            let button_key = format!("{}.btn{}", prefix, index);
            let code = config.get_i32_clamped(&code_key, -1, 0, 0xFFFF);
            let button = config.get_i32_clamped(&button_key, 0, 0, 0x3FFF);
            if code < 0 || button == 0 {
                continue;
            }
            restored.bind(code as u32, button as u32);
        }
        if restored.bindings.is_empty() {
            return false;
        }
        self.bindings = restored.bindings;
        true
    }
}

/// The eight directions, expressed the way the fighting game's notation is written:
/// numpad digits with 5 meaning neutral.
pub fn numpad_direction(buttons: u32) -> u8 {
    let up = buttons & button::UP != 0;
    let down = buttons & button::DOWN != 0;
    let left = buttons & button::LEFT != 0;
    let right = buttons & button::RIGHT != 0;
    // Opposite directions at once cancel out, which is what a slider does when both
    // ends are held and what a keyboard does when a player rolls their hand.
    let vertical: i8 = if up && !down {
        3
    } else if down && !up {
        -3
    } else {
        0
    };
    let horizontal: i8 = if right && !left {
        1
    } else if left && !right {
        -1
    } else {
        0
    };
    (5 + vertical + horizontal) as u8
}

/// Converts a numpad digit into a unit vector in screen space (y down).
pub fn numpad_to_vector(digit: u8) -> crate::math::Vec2 {
    let x = match digit {
        1 | 4 | 7 => -1.0,
        3 | 6 | 9 => 1.0,
        _ => 0.0,
    };
    let y = match digit {
        7 | 8 | 9 => -1.0,
        1 | 2 | 3 => 1.0,
        _ => 0.0,
    };
    crate::math::Vec2::new(x, y)
}

/// Whether a numpad digit is a "back" direction for a fighter facing `facing` (+1
/// right, -1 left). Back-guarding uses this.
pub fn is_back_direction(digit: u8, facing: i8) -> bool {
    if facing >= 0 {
        digit == 4 || digit == 1 || digit == 7
    } else {
        digit == 6 || digit == 3 || digit == 9
    }
}

/// Whether a numpad digit is a "down" direction (crouching guard).
pub fn is_crouching(digit: u8) -> bool {
    matches!(digit, 1 | 2 | 3)
}

/// One player's input for the current frame.
#[derive(Clone, Copy, Debug, Default)]
pub struct InputState {
    held: u32,
    pressed: u32,
    released: u32,
    pub axis_x: f32,
    pub axis_y: f32,
}

impl InputState {
    /// Updates held/pressed/released from the new held mask, and folds the analog
    /// stick into the four direction bits past `deadzone` so a gamepad and a d-pad
    /// behave the same to the games.
    pub fn update(&mut self, new_held: u32, axis_x: f32, axis_y: f32, deadzone: f32) {
        // Direction bits from the keyboard or d-pad are kept as they are; the stick
        // only adds the directions it is actually deflected into.
        let mut held = new_held;
        // A zero deadzone means "trust the digital input only". Without this guard every
        // axis of a resting stick would compare as deflected (`0.0 >= 0.0`), which hands
        // the game all four directions at once.
        if deadzone > 0.0 && axis_x <= -deadzone {
            held |= button::LEFT;
        }
        if deadzone > 0.0 && axis_x >= deadzone {
            held |= button::RIGHT;
        }
        if deadzone > 0.0 && axis_y <= -deadzone {
            held |= button::UP;
        }
        if deadzone > 0.0 && axis_y >= deadzone {
            held |= button::DOWN;
        }
        self.pressed = held & !self.held;
        self.released = self.held & !held;
        self.held = held;
        self.axis_x = axis_x;
        self.axis_y = axis_y;
    }

    /// Clears edges without changing what is held. Used when a frame is skipped.
    pub fn clear_edges(&mut self) {
        self.pressed = 0;
        self.released = 0;
    }

    /// Releases everything (focus loss, pause, activity teardown).
    pub fn release_all(&mut self) {
        self.released = self.held;
        self.held = 0;
        self.pressed = 0;
        self.axis_x = 0.0;
        self.axis_y = 0.0;
    }

    #[inline]
    pub fn held_mask(&self) -> u32 {
        self.held
    }

    #[inline]
    pub fn pressed_mask(&self) -> u32 {
        self.pressed
    }

    #[inline]
    pub fn released_mask(&self) -> u32 {
        self.released
    }

    #[inline]
    pub fn held(&self, mask: u32) -> bool {
        self.held & mask != 0
    }

    #[inline]
    pub fn pressed(&self, mask: u32) -> bool {
        self.pressed & mask != 0
    }

    #[inline]
    pub fn released(&self, mask: u32) -> bool {
        self.released & mask != 0
    }

    /// Held mask widened with the previous frame's press, which is what menu code
    /// wants: a tap counts on the frame it happens even if it is released quickly.
    pub fn held_or_pressed(&self, mask: u32) -> bool {
        self.held & mask != 0 || self.pressed & mask != 0
    }

    #[inline]
    pub fn numpad(&self) -> u8 {
        numpad_direction(self.held)
    }

    #[inline]
    pub fn direction_vector(&self) -> crate::math::Vec2 {
        numpad_to_vector(self.numpad())
    }

    /// The analog direction, falling back to the digital bits when the stick rests.
    pub fn movement_vector(&self) -> crate::math::Vec2 {
        let analog = crate::math::Vec2::new(self.axis_x, self.axis_y);
        if analog.length() > 0.15 {
            analog.clamped_length(1.0)
        } else {
            self.direction_vector().normalized()
        }
    }
}

/// Menu navigation derived from [`InputState`], with key repeat so holding a
/// direction scrolls a list at a usable speed.
#[derive(Clone, Debug, Default)]
pub struct MenuInput {
    repeat_up: Repeat,
    repeat_down: Repeat,
    repeat_left: Repeat,
    repeat_right: Repeat,
}

impl MenuInput {
    pub fn new() -> MenuInput {
        MenuInput::default()
    }

    /// Call once per frame; returns the navigation events for this frame.
    pub fn update(&mut self, input: &InputState) -> MenuFrame {
        MenuFrame {
            up: self.repeat_up.step(input.held_or_pressed(button::UP)),
            down: self.repeat_down.step(input.held_or_pressed(button::DOWN)),
            left: self.repeat_left.step(input.held_or_pressed(button::LEFT)),
            right: self.repeat_right.step(input.held_or_pressed(button::RIGHT)),
            confirm: input.pressed(button::A | button::START | button::C),
            cancel: input.pressed(button::B | button::PAUSE | button::D),
            special: input.pressed(button::C),
        }
    }

    /// Clears the repeat state, so returning to a menu does not fire immediately.
    pub fn reset(&mut self) {
        self.repeat_up.reset();
        self.repeat_down.reset();
        self.repeat_left.reset();
        self.repeat_right.reset();
    }
}

/// Navigation events for one frame.
#[derive(Clone, Copy, Debug, Default)]
pub struct MenuFrame {
    pub up: bool,
    pub down: bool,
    pub left: bool,
    pub right: bool,
    pub confirm: bool,
    pub cancel: bool,
    pub special: bool,
}

impl MenuFrame {
    /// Any event at all — used to advance "press any button" screens.
    pub fn any(&self) -> bool {
        self.up || self.down || self.left || self.right || self.confirm || self.cancel
    }
}

/// Press-repeat helper: fires on the first frame, waits, then repeats.
#[derive(Clone, Debug, Default)]
pub struct Repeat {
    frames: u32,
}

impl Repeat {
    /// Frames to hold before repeating starts.
    pub const DELAY: u32 = 18;
    /// Frames between repeats once started.
    pub const INTERVAL: u32 = 5;

    pub fn reset(&mut self) {
        self.frames = 0;
    }

    /// Returns true on the frames the direction should register.
    pub fn step(&mut self, held: bool) -> bool {
        if !held {
            self.frames = 0;
            return false;
        }
        self.frames = self.frames.saturating_add(1);
        if self.frames == 1 {
            true
        } else if self.frames > Self::DELAY {
            (self.frames - Self::DELAY) % Self::INTERVAL == 1
        } else {
            false
        }
    }
}

/// Deadzone applied to an analog stick before it counts as a direction. Fighting games
/// want a fairly wide one so a resting thumb does not walk the character backwards into
/// a guard, and shooters want it narrow enough to dodge by a few pixels.
pub const STICK_DEADZONE: f32 = 0.25;

/// Raw host input for one frame: the codes that are down plus up to two analog sticks.
///
/// The host fills this every frame from SDL's keyboard state and from any connected
/// controllers. Keeping it as plain codes means input handling is testable on a host
/// build without SDL, and a replay can store exactly these codes.
#[derive(Clone, Debug, Default)]
pub struct RawInput {
    pub codes: Vec<u32>,
    pub axis1: (f32, f32),
    pub axis2: (f32, f32),
}

impl RawInput {
    pub fn new() -> RawInput {
        RawInput {
            codes: Vec::with_capacity(32),
            axis1: (0.0, 0.0),
            axis2: (0.0, 0.0),
        }
    }

    /// Reuses the allocation between frames.
    pub fn clear(&mut self) {
        self.codes.clear();
        self.axis1 = (0.0, 0.0);
        self.axis2 = (0.0, 0.0);
    }

    pub fn push(&mut self, code: u32) {
        if !self.codes.contains(&code) {
            self.codes.push(code);
        }
    }

    pub fn is_down(&self, code: u32) -> bool {
        self.codes.contains(&code)
    }
}

/// Both players' processed input for one frame.
#[derive(Clone, Copy, Debug, Default)]
pub struct InputSet {
    pub p1: InputState,
    pub p2: InputState,
}

impl InputSet {
    pub fn new() -> InputSet {
        InputSet {
            p1: InputState::default(),
            p2: InputState::default(),
        }
    }

    /// Resolves raw codes through each player's key map and updates the edges.
    pub fn update(&mut self, raw: &RawInput, map1: &KeyMap, map2: &KeyMap) {
        let held1 = map1.resolve(&raw.codes);
        let held2 = map2.resolve(&raw.codes);
        self.p1
            .update(held1, raw.axis1.0, raw.axis1.1, STICK_DEADZONE);
        self.p2
            .update(held2, raw.axis2.0, raw.axis2.1, STICK_DEADZONE);
    }

    pub fn player(&self, index: usize) -> &InputState {
        if index == 0 {
            &self.p1
        } else {
            &self.p2
        }
    }

    pub fn release_all(&mut self) {
        self.p1.release_all();
        self.p2.release_all();
    }
}

#[cfg(test)]
mod input_set_tests {
    use super::*;

    #[test]
    fn raw_codes_resolve_per_player() {
        let map1 = KeyMap::fighting_default();
        let map2 = KeyMap::fighting_default_player2();
        let mut raw = RawInput::new();
        raw.push(scancode::Z);
        raw.push(12); // I, player two's up
        let mut set = InputSet::new();
        set.update(&raw, &map1, &map2);
        assert!(set.p1.held(button::A));
        assert!(!set.p1.held(button::UP));
        assert!(set.p2.held(button::UP));
        assert!(!set.p2.held(button::A));
    }

    #[test]
    fn analog_axis_reaches_each_player() {
        let map = KeyMap::shooter_default();
        let mut raw = RawInput::new();
        raw.axis1 = (0.9, 0.0);
        let mut set = InputSet::new();
        set.update(&raw, &map, &map);
        assert!(set.p1.held(button::RIGHT));
        assert!(!set.p2.held(button::RIGHT));
    }

    #[test]
    fn duplicate_codes_are_collapsed() {
        let mut raw = RawInput::new();
        raw.push(29);
        raw.push(29);
        assert_eq!(raw.codes.len(), 1);
        raw.clear();
        assert!(raw.codes.is_empty());
    }

    #[test]
    fn player_index_selects_the_right_state() {
        let mut set = InputSet::new();
        let map = KeyMap::shooter_default();
        let mut raw = RawInput::new();
        raw.push(scancode::UP);
        set.update(&raw, &map, &KeyMap::new());
        assert!(set.player(0).held(button::UP));
        assert!(!set.player(1).held(button::UP));
    }
}
#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pressed_edges_only_fire_once() {
        let mut input = InputState::default();
        input.update(button::A, 0.0, 0.0, 0.1);
        assert!(input.pressed(button::A));
        assert!(input.held(button::A));
        input.update(button::A, 0.0, 0.0, 0.1);
        assert!(!input.pressed(button::A));
        input.update(0, 0.0, 0.0, 0.1);
        assert!(input.released(button::A));
        assert!(!input.held(button::A));
    }

    #[test]
    fn axis_folds_into_directions_past_deadzone() {
        let mut input = InputState::default();
        input.update(0, 0.4, -0.7, 0.2);
        assert!(input.held(button::RIGHT));
        assert!(input.held(button::UP));
        assert!(!input.held(button::DOWN));
        input.update(0, 0.05, 0.0, 0.2);
        assert_eq!(input.held_mask() & button::DIRECTIONS, 0);
    }

    #[test]
    fn numpad_digits_match_notation() {
        assert_eq!(numpad_direction(0), 5);
        assert_eq!(numpad_direction(button::UP), 8);
        assert_eq!(numpad_direction(button::LEFT), 4);
        assert_eq!(numpad_direction(button::DOWN | button::RIGHT), 3);
        assert_eq!(numpad_direction(button::UP | button::LEFT), 7);
        assert_eq!(numpad_direction(button::UP | button::DOWN), 5);
    }

    #[test]
    fn numpad_vectors_point_the_right_way() {
        let up = numpad_to_vector(8);
        assert_eq!(up.y, -1.0);
        assert_eq!(up.x, 0.0);
        let down_back = numpad_to_vector(1);
        assert_eq!(down_back.x, -1.0);
        assert_eq!(down_back.y, 1.0);
    }

    #[test]
    fn back_direction_depends_on_facing() {
        assert!(is_back_direction(4, 1));
        assert!(!is_back_direction(6, 1));
        assert!(is_back_direction(6, -1));
    }

    #[test]
    fn crouching_digits() {
        assert!(is_crouching(2));
        assert!(is_crouching(1));
        assert!(!is_crouching(8));
    }

    #[test]
    fn fighting_default_binds_z_to_weak_attack() {
        let map = KeyMap::fighting_default();
        let mask = map.resolve(&[scancode::Z, scancode::RIGHT]);
        assert!(mask & button::A != 0);
        assert!(mask & button::RIGHT != 0);
        assert_eq!(mask & button::D, 0);
        let all = map.resolve(&[scancode::X, scancode::C, scancode::V]);
        assert!(all & button::B != 0);
        assert!(all & button::C != 0);
        assert!(all & button::D != 0);
    }

    #[test]
    fn shooter_default_binds_shift_to_focus() {
        let map = KeyMap::shooter_default();
        let mask = map.resolve(&[scancode::LEFT_SHIFT, scancode::Z]);
        assert!(mask & button::FOCUS != 0);
        assert!(mask & button::A != 0);
    }

    #[test]
    fn keymap_round_trips_through_config() {
        let mut map = KeyMap::fighting_default();
        map.bind(1234, button::L);
        let mut config = crate::config::Config::new();
        map.write_config(&mut config, "p1");
        let mut restored = KeyMap::new();
        assert!(restored.read_config(&mut config, "p1"));
        assert_eq!(restored.bindings(), map.bindings());
    }

    #[test]
    fn keymap_config_is_absent_before_it_is_written() {
        let mut config = crate::config::Config::new();
        let mut map = KeyMap::new();
        assert!(!map.read_config(&mut config, "p1"));
    }

    #[test]
    fn menu_repeat_waits_then_scrolls() {
        let mut repeat = Repeat::default();
        assert!(repeat.step(true));
        for frame in 2..=Repeat::DELAY {
            assert!(!repeat.step(true), "frame {} should still be waiting", frame);
        }
        assert!(repeat.step(true), "first repeat fires after the delay");
        for _ in 0..(Repeat::INTERVAL - 1) {
            assert!(!repeat.step(true));
        }
        assert!(repeat.step(true));
        repeat.step(false);
        assert!(repeat.step(true), "release resets the delay");
    }

    #[test]
    fn release_all_clears_state() {
        let mut input = InputState::default();
        input.update(button::A | button::UP, 0.5, 0.5, 0.1);
        input.release_all();
        assert_eq!(input.held_mask(), 0);
        assert_eq!(input.axis_x, 0.0);
    }

    #[test]
    fn movement_vector_uses_analog_when_deflected() {
        let mut input = InputState::default();
        input.update(0, 0.8, 0.0, 0.1);
        let v = input.movement_vector();
        assert!((v.x - 0.8).abs() < 1.0e-5);
        input.update(button::LEFT, 0.0, 0.0, 0.1);
        let v = input.movement_vector();
        assert_eq!(v.x, -1.0);
    }
    #[test]
    fn a_zero_deadzone_does_not_fabricate_directions() {
        let mut state = InputState::default();
        state.update(button::A, 0.0, 0.0, 0.0);
        assert_eq!(state.held_mask(), button::A);
        state.update(0, 0.0, 0.0, 0.0);
        assert_eq!(state.held_mask(), 0);
        // A real deadzone still folds the stick in, which is what engines rely on.
        let mut state = InputState::default();
        state.update(0, 0.0, -1.0, STICK_DEADZONE);
        assert!(state.held(button::UP));
        assert!(!state.held(button::DOWN));
    }

}
