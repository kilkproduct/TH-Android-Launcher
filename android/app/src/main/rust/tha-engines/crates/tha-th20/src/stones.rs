//! Shot modes and the eight anomaly stones.
//!
//! *Fossilized Wonders* is built around collecting stones that change how you
//! shoot, and around four shot modes you switch between with the scope button. This
//! module is the whole rule set for both: a [`ShotMode`] says how the main shot behaves
//! and how fast the player moves, an [`Stone`] says what the stone you are
//! carrying does, and a [`Kit`] combines one main stone, one support stone and a mode
//! into the numbers the simulation actually uses.
//!
//! The numbers below are tuned for this engine rather than copied from the original
//! game, whose exact tables are not published. `docs/engines/TH20.md` marks which
//! numbers are documented behaviour (four modes, eight stones, stones changing the
//! shot) and which are this engine's own tuning.

/// The four shot modes, cycled with the scope button.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ShotMode {
    /// Two tight shots. The default: good damage, small spread.
    Main,
    /// Five wide shots. Covers the screen, weaker per bullet.
    Diffusion,
    /// Three narrow shots and slow movement. The high-damage, high-precision mode.
    Concentration,
    /// Two forward shots plus a pair of satellites that fire on their own.
    Support,
}

impl ShotMode {
    pub fn name(self) -> &'static str {
        match self {
            ShotMode::Main => "MAIN",
            ShotMode::Diffusion => "DIFFUSION",
            ShotMode::Concentration => "CONCENTRATION",
            ShotMode::Support => "SUPPORT",
        }
    }

    pub fn description(self) -> &'static str {
        match self {
            ShotMode::Main => "two tight shots, balanced",
            ShotMode::Diffusion => "five wide shots, spread out",
            ShotMode::Concentration => "three narrow shots, slow and strong",
            ShotMode::Support => "satellites fire on their own",
        }
    }

    /// Bullets per volley.
    pub fn count(self) -> u8 {
        match self {
            ShotMode::Main => 2,
            ShotMode::Diffusion => 5,
            ShotMode::Concentration => 3,
            ShotMode::Support => 2,
        }
    }

    /// Damage per bullet before stones.
    pub fn damage(self) -> i32 {
        match self {
            ShotMode::Main => 20,
            ShotMode::Diffusion => 11,
            ShotMode::Concentration => 30,
            ShotMode::Support => 16,
        }
    }

    /// Degrees between neighbouring bullets.
    pub fn spread(self) -> f32 {
        match self {
            ShotMode::Main => 4.0,
            ShotMode::Diffusion => 22.0,
            ShotMode::Concentration => 2.0,
            ShotMode::Support => 5.0,
        }
    }

    /// Frames between volleys.
    pub fn rate(self) -> u32 {
        match self {
            ShotMode::Main => 4,
            ShotMode::Diffusion => 5,
            ShotMode::Concentration => 3,
            ShotMode::Support => 4,
        }
    }

    /// Movement multiplier: concentrating slows the player down.
    pub fn speed(self) -> f32 {
        match self {
            ShotMode::Main => 1.0,
            ShotMode::Diffusion => 1.05,
            ShotMode::Concentration => 0.55,
            ShotMode::Support => 1.0,
        }
    }

    /// Satellites that fire on their own.
    pub fn satellites(self) -> u8 {
        if self == ShotMode::Support {
            2
        } else {
            0
        }
    }

    pub const ALL: [ShotMode; 4] = [
        ShotMode::Main,
        ShotMode::Diffusion,
        ShotMode::Concentration,
        ShotMode::Support,
    ];

    /// The next mode in the cycle.
    pub fn next(self) -> ShotMode {
        match self {
            ShotMode::Main => ShotMode::Diffusion,
            ShotMode::Diffusion => ShotMode::Concentration,
            ShotMode::Concentration => ShotMode::Support,
            ShotMode::Support => ShotMode::Main,
        }
    }
}

pub use crate::weapons::Stone;

/// A main stone, a support stone and a shot mode.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Kit {
    pub main: Stone,
    pub support: Stone,
    pub mode: ShotMode,
}

impl Kit {
    /// The default kit: a balanced stone pair and the balanced mode.
    pub fn new() -> Kit {
        Kit {
            main: Stone::FocusBoost,
            support: Stone::Yellow,
            mode: ShotMode::Main,
        }
    }

    /// Builds a kit, refusing to carry the same stone twice in both slots. (The UI only
    /// offers distinct stones; this keeps a hand-edited config honest.)
    pub fn with(main: Stone, support: Stone, mode: ShotMode) -> Kit {
        let support = if support == main {
            Stone::ALL
                .iter()
                .copied()
                .find(|stone| *stone != main)
                .unwrap_or(Stone::Yellow)
        } else {
            support
        };
        Kit {
            main,
            support,
            mode,
        }
    }

    /// Damage per bullet: the mode's damage scaled by both stones. The support stone
    /// contributes half of its damage multiplier, because it is the secondary slot.
    pub fn damage(&self) -> i32 {
        let multiplier = self.main.damage() * (1.0 + (self.support.damage() - 1.0) * 0.5);
        ((self.mode.damage() as f32) * multiplier).round().max(1.0) as i32
    }

    /// Frames between volleys.
    pub fn rate(&self) -> u32 {
        let multiplier = self.main.rate() * (1.0 + (self.support.rate() - 1.0) * 0.5);
        ((self.mode.rate() as f32) / multiplier).round().max(1.0) as u32
    }

    /// Movement speed for the player, in pixels per frame.
    pub fn speed(&self) -> f32 {
        self.mode.speed() * self.main.speed() * (1.0 + (self.support.speed() - 1.0) * 0.5) * 3.1
    }

    pub fn graze_bonus(&self) -> f32 {
        self.main.graze_bonus().max(self.support.graze_bonus())
    }

    pub fn piercing(&self) -> bool {
        self.main.piercing() || self.support.piercing()
    }

    pub fn extra_lives(&self) -> u8 {
        self.main.extra_lives() + self.support.extra_lives()
    }

    pub fn score_multiplier(&self) -> f32 {
        self.main.score() * (1.0 + (self.support.score() - 1.0) * 0.5)
    }

    pub fn homing_support(&self) -> bool {
        self.main.homing_support() || self.support.homing_support()
    }

    /// True when the stone in the main slot has its passive switched on.
    ///
    /// Only the main slot can be switched: the support stone's overlay is the backup
    /// weapon, and the reference's `passive_active` belongs to the overlay that is
    /// currently firing.
    pub fn passive_active(&self, focused: bool, shooting: bool) -> bool {
        self.main.passive_active(focused, shooting)
    }

    /// Damage multiplier added while the passive is active.
    pub fn active_damage_bonus(&self, focused: bool, shooting: bool) -> f32 {
        if self.passive_active(focused, shooting) {
            self.main.active_damage_bonus()
        } else {
            0.0
        }
    }

    /// Extra shots per volley while the passive is active.
    pub fn active_extra_shots(&self, focused: bool, shooting: bool) -> u8 {
        if self.passive_active(focused, shooting) {
            self.main.active_extra_shots()
        } else {
            0
        }
    }

    /// Shot radius multiplier.
    pub fn shot_size(&self) -> f32 {
        self.main.shot_size()
    }

    /// Radius the shield clears while the passive is active, or zero.
    pub fn clear_radius(&self, focused: bool, shooting: bool) -> f32 {
        if self.passive_active(focused, shooting) {
            self.main.clear_radius()
        } else {
            0.0
        }
    }

    /// The main stone's overlay script variant for this character.
    pub fn script_variant(&self, character: crate::bombs::Character) -> u8 {
        self.main.script_variant(character)
    }

    /// The colour the player's shots take on.
    pub fn tint(&self) -> u32 {
        self.main.color()
    }

    /// A short line for the HUD, e.g. `FLAME / MOON / MAIN`.
    pub fn label(&self) -> String {
        format!(
            "{} / {} / {}",
            self.main.name(),
            self.support.name(),
            self.mode.name()
        )
    }
}

impl Default for Kit {
    fn default() -> Kit {
        Kit::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_four_modes_are_all_different() {
        let names: Vec<&str> = ShotMode::ALL.iter().map(|mode| mode.name()).collect();
        let mut sorted = names.clone();
        sorted.sort_unstable();
        sorted.dedup();
        assert_eq!(sorted.len(), 4, "every mode needs its own name: {:?}", names);
        for mode in ShotMode::ALL {
            assert!(mode.count() > 0);
            assert!(mode.damage() > 0);
            assert!(mode.rate() > 0);
            assert!(!mode.description().is_empty());
        }
    }

    #[test]
    fn cycling_through_the_modes_comes_back_to_the_start() {
        let mut mode = ShotMode::Main;
        for _ in 0..4 {
            mode = mode.next();
        }
        assert_eq!(mode, ShotMode::Main);
    }

    #[test]
    fn concentration_is_slower_and_stronger_than_main() {
        assert!(ShotMode::Concentration.speed() < ShotMode::Main.speed());
        assert!(ShotMode::Concentration.damage() > ShotMode::Main.damage());
    }

    #[test]
    fn diffusion_spreads_wider_than_the_others() {
        assert!(ShotMode::Diffusion.spread() > ShotMode::Main.spread());
        assert!(ShotMode::Diffusion.spread() > ShotMode::Concentration.spread());
        assert!(ShotMode::Diffusion.count() > ShotMode::Main.count());
    }

    #[test]
    fn support_mode_brings_satellites_and_the_others_do_not() {
        assert_eq!(ShotMode::Support.satellites(), 2);
        for mode in [ShotMode::Main, ShotMode::Diffusion, ShotMode::Concentration] {
            assert_eq!(mode.satellites(), 0);
        }
    }

    #[test]
    fn there_are_eight_stones_with_unique_names_and_colours() {
        let mut names: Vec<&str> = Stone::ALL.iter().map(|stone| stone.name()).collect();
        assert_eq!(names.len(), 8);
        names.sort_unstable();
        names.dedup();
        assert_eq!(names.len(), 8);
        for stone in Stone::ALL {
            assert!(!stone.description().is_empty());
            assert_ne!(stone.color(), 0);
        }
    }

    #[test]
    fn each_stone_does_what_it_says() {
        // FocusBoost pays out only while focused and firing, so its flat damage is the
        // mode's and the bonus carries the stone.
        assert_eq!(Stone::FocusBoost.damage(), 1.0);
        assert!(Stone::FocusBoost.active_damage_bonus() > 0.0);
        assert!(Stone::FocusBoost.passive_active(true, true));
        assert!(Stone::FlagBoost.rate() > 1.0);
        assert!(Stone::Orbit.active_extra_shots() > 0);
        assert!(Stone::Orbit.passive_active(false, true));
        assert!(Stone::Bar.piercing());
        assert!(Stone::Shield.clear_radius() > 0.0);
        assert_eq!(Stone::Shield.extra_lives(), 1);
        assert!(Stone::Yellow.shot_size() > 1.0);
        assert!(Stone::Yellow.rate() < 1.0, "bigger shots, fired slower");
        assert!(Stone::Ring.graze_bonus() > 0.0);
        assert!(Stone::Cloud.homing_support());
        assert!(Stone::Cloud.score() > 1.0);
    }

    #[test]
    fn a_kit_cannot_carry_the_same_stone_in_both_slots() {
        let kit = Kit::with(Stone::FocusBoost, Stone::FocusBoost, ShotMode::Main);
        assert_ne!(kit.main, kit.support);
        assert_eq!(kit.main, Stone::FocusBoost);
    }

    #[test]
    fn a_kit_adds_up_the_stones_and_the_mode() {
        let plain = Kit::with(Stone::Yellow, Stone::Cloud, ShotMode::Main);
        let strong = Kit::with(Stone::FocusBoost, Stone::Shield, ShotMode::Concentration);
        assert!(strong.damage() > plain.damage());
        assert!(Kit::with(Stone::Orbit, Stone::Cloud, ShotMode::Main).rate()
            <= Kit::with(Stone::Bar, Stone::Cloud, ShotMode::Main).rate());
        assert!(Kit::with(Stone::Cloud, Stone::FocusBoost, ShotMode::Main)
            .score_multiplier()
            > 1.0);
        assert_eq!(
            Kit::with(Stone::Shield, Stone::Cloud, ShotMode::Main).extra_lives(),
            1
        );
        assert_eq!(
            Kit::with(Stone::Bar, Stone::Cloud, ShotMode::Main).extra_lives(),
            0,
            "only the shield stone carries a life"
        );
    }

    #[test]
    fn a_kit_never_produces_a_zero_damage_or_endless_rate() {
        for main in Stone::ALL {
            for support in Stone::ALL {
                for mode in ShotMode::ALL {
                    let kit = Kit::with(main, support, mode);
                    assert!(kit.damage() >= 1, "{:?}", kit);
                    assert!(kit.rate() >= 1);
                    assert!(kit.speed() > 0.5);
                }
            }
        }
    }

    #[test]
    fn the_default_kit_is_the_balanced_one() {
        let kit = Kit::default();
        assert_eq!(kit.mode, ShotMode::Main);
        assert_ne!(kit.main, kit.support);
        assert!(kit.label().contains("MAIN"));
    }
}
