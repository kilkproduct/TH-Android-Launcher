//! The Incident Stones as weapon overlays, one per character.
//!
//! In *Fossilized Wonders* a stone is not an item you hold: it selects which weapon
//! overlay the player's shot spawns from. The reference builds them as
//! `factories[character * 9 + stone]`, in a fixed order, and three details of that order
//! are load-bearing and are reproduced here:
//!
//! | fact | evidence |
//! |---|---|
//! | the roster is `FocusBoost, FlagBoost, Orbit, Bar, Shield, Yellow, Ring, Cloud, FocusBoost` | the nine factory slots, read out of the port's `player_entity/weapon` table |
//! | `FocusBoost` is passive only while the player is focused *and* shooting | `FocusBoost::passive_active = focused_shooting` |
//! | `Orbit` is passive only while the player is *not* focusing and shooting | `Orbit::passive_active = unfocused_shooting` |
//! | `FlagBoost`'s script variant is the stone's own index for Reimu and `0` for Marisa | `FlagBoost`: `script_variant = stone_id` for Reimu, `0` for Marisa |
//!
//! The ninth slot repeats `FocusBoost`, so there are eight distinct stones and each
//! character has one weapon per stone. Slot 8 is where the reference's duplicate sits;
//! [`Stone::INDEX`] keeps it so screen order matches the game's.
//!
//! What is *not* claimed: the per-stone scripts. The reference's overlays are compiled
//! behaviour, and this file does not translate them. Each stone's numbers below are this
//! engine's own reading of the stone's role, chosen so the stone does something a player
//! can feel and a test can pin down; `docs/engines/TH20.md` lists them as engine balance.
//! Only `passive_active`, `script_variant`, the roster and its order are the game's.

use crate::bombs::Character;

/// One of the eight Incident Stones.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Stone {
    /// Passive while focused and shooting.
    FocusBoost,
    /// Carries a script variant per character.
    FlagBoost,
    /// Passive while unfocused and shooting.
    Orbit,
    /// A long bar overlay.
    Bar,
    /// A shield overlay close to the player.
    Shield,
    /// A yellow overlay.
    Yellow,
    /// A ring overlay.
    Ring,
    /// A cloud overlay.
    Cloud,
}

impl Stone {
    /// The factory order, including the game's repeated `FocusBoost` in slot 8.
    pub const INDEX: [Stone; 9] = [
        Stone::FocusBoost,
        Stone::FlagBoost,
        Stone::Orbit,
        Stone::Bar,
        Stone::Shield,
        Stone::Yellow,
        Stone::Ring,
        Stone::Cloud,
        Stone::FocusBoost,
    ];

    /// The eight distinct stones, in slot order.
    pub const ALL: [Stone; 8] = [
        Stone::FocusBoost,
        Stone::FlagBoost,
        Stone::Orbit,
        Stone::Bar,
        Stone::Shield,
        Stone::Yellow,
        Stone::Ring,
        Stone::Cloud,
    ];

    /// The stone's first slot in the factory list.
    pub fn slot(self) -> usize {
        Stone::INDEX
            .iter()
            .position(|candidate| *candidate == self)
            .unwrap_or(0)
    }

    /// The reference's flat weapon index for a character and stone.
    ///
    /// `factories[character * 9 + slot]`: Reimu 0..9, Marisa 9..18.
    pub fn factory_index(self, character: Character) -> usize {
        let base = match character {
            Character::Reimu => 0,
            Character::Marisa => 9,
        };
        base + self.slot()
    }

    pub fn name(self) -> &'static str {
        match self {
            Stone::FocusBoost => "FOCUS STONE",
            Stone::FlagBoost => "FLAG STONE",
            Stone::Orbit => "ORBIT STONE",
            Stone::Bar => "BAR STONE",
            Stone::Shield => "SHIELD STONE",
            Stone::Yellow => "YELLOW STONE",
            Stone::Ring => "RING STONE",
            Stone::Cloud => "CLOUD STONE",
        }
    }

    pub fn description(self) -> &'static str {
        match self {
            Stone::FocusBoost => "focusing while shooting strengthens the shot",
            Stone::FlagBoost => "a wide banner shot, its script per character",
            Stone::Orbit => "unfocused shooting adds orbiting shots",
            Stone::Bar => "long bar shots down the middle",
            Stone::Shield => "clears bullets close in while shooting",
            Stone::Yellow => "bigger, slower shots",
            Stone::Ring => "shots fan out in a ring",
            Stone::Cloud => "shots drift towards enemies",
        }
    }

    /// Colour used for the stone's icon and its shot tint.
    pub fn color(self) -> u32 {
        use tha_core::canvas::rgb;
        match self {
            Stone::FocusBoost => rgb(250, 130, 70),
            Stone::FlagBoost => rgb(90, 170, 250),
            Stone::Orbit => rgb(150, 240, 180),
            Stone::Bar => rgb(200, 160, 100),
            Stone::Shield => rgb(250, 240, 120),
            Stone::Yellow => rgb(255, 220, 120),
            Stone::Ring => rgb(200, 190, 255),
            Stone::Cloud => rgb(255, 255, 255),
        }
    }

    /// True when the stone's passive is switched on this frame.
    ///
    /// The two rules the reference states are reproduced exactly; every other stone is
    /// active whenever the player is shooting.
    pub fn passive_active(self, focused: bool, shooting: bool) -> bool {
        match self {
            Stone::FocusBoost => focused && shooting,
            Stone::Orbit => !focused && shooting,
            _ => shooting,
        }
    }

    /// The overlay script variant handed to the weapon.
    ///
    /// `FlagBoost` selects per character (its own slot for Reimu, `0` for Marisa); every
    /// other stone uses the plain variant.
    pub fn script_variant(self, character: Character) -> u8 {
        match (self, character) {
            (Stone::FlagBoost, Character::Reimu) => self.slot() as u8,
            _ => 0,
        }
    }

    // ---- engine balance: this engine's reading of each stone's role ----

    /// Damage multiplier while the stone is the main one.
    pub fn damage(self) -> f32 {
        match self {
            Stone::FocusBoost => 1.0,
            Stone::FlagBoost => 1.10,
            Stone::Orbit => 0.95,
            Stone::Bar => 1.15,
            Stone::Shield => 0.90,
            Stone::Yellow => 1.20,
            Stone::Ring => 0.85,
            Stone::Cloud => 1.0,
        }
    }

    /// Extra damage multiplier on top, only while the passive is active.
    pub fn active_damage_bonus(self) -> f32 {
        match self {
            Stone::FocusBoost => 0.15,
            Stone::Bar => 0.10,
            _ => 0.0,
        }
    }

    /// Shots added while the passive is active.
    pub fn active_extra_shots(self) -> u8 {
        match self {
            Stone::Orbit => 2,
            Stone::Ring => 4,
            _ => 0,
        }
    }

    /// Shot-rate multiplier.
    pub fn rate(self) -> f32 {
        match self {
            Stone::FlagBoost => 1.15,
            Stone::Yellow => 0.85,
            _ => 1.0,
        }
    }

    /// Movement multiplier.
    pub fn speed(self) -> f32 {
        match self {
            Stone::Cloud => 1.10,
            Stone::Bar => 0.95,
            Stone::Yellow => 0.90,
            _ => 1.0,
        }
    }

    /// Extra lives granted at the start of the run.
    pub fn extra_lives(self) -> u8 {
        match self {
            Stone::Shield => 1,
            _ => 0,
        }
    }

    /// Score multiplier.
    pub fn score(self) -> f32 {
        match self {
            Stone::Ring => 1.25,
            Stone::Cloud => 1.10,
            _ => 1.0,
        }
    }

    /// True when the stone's shots pass through enemies instead of stopping.
    pub fn piercing(self) -> bool {
        matches!(self, Stone::Bar)
    }

    /// Extra graze radius, in pixels.
    pub fn graze_bonus(self) -> f32 {
        match self {
            Stone::Ring => 8.0,
            _ => 0.0,
        }
    }

    /// True when the stone gives the support satellites homing shots.
    pub fn homing_support(self) -> bool {
        matches!(self, Stone::Cloud)
    }

    /// Shot radius multiplier.
    pub fn shot_size(self) -> f32 {
        match self {
            Stone::Yellow => 2.0,
            Stone::Bar => 1.5,
            _ => 1.0,
        }
    }

    /// Radius inside of which the shield clears bullets while active, or `0`.
    pub fn clear_radius(self) -> f32 {
        match self {
            Stone::Shield => 40.0,
            _ => 0.0,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_roster_matches_the_games_factory_order() {
        assert_eq!(Stone::INDEX.len(), 9);
        assert_eq!(Stone::INDEX[0], Stone::FocusBoost);
        assert_eq!(Stone::INDEX[8], Stone::FocusBoost, "the game repeats it");
        assert_eq!(Stone::ALL.len(), 8, "eight distinct stones");
        for stone in Stone::ALL {
            assert_eq!(Stone::INDEX[stone.slot()], stone);
        }
    }

    #[test]
    fn weapon_indices_are_character_times_nine() {
        assert_eq!(Stone::FocusBoost.factory_index(Character::Reimu), 0);
        assert_eq!(Stone::Cloud.factory_index(Character::Reimu), 7);
        assert_eq!(Stone::FocusBoost.factory_index(Character::Marisa), 9);
        assert_eq!(Stone::Cloud.factory_index(Character::Marisa), 16);
    }

    #[test]
    fn focus_boost_needs_focus_and_fire() {
        assert!(Stone::FocusBoost.passive_active(true, true));
        assert!(!Stone::FocusBoost.passive_active(false, true));
        assert!(!Stone::FocusBoost.passive_active(true, false));
    }

    #[test]
    fn orbit_needs_the_absence_of_focus() {
        assert!(Stone::Orbit.passive_active(false, true));
        assert!(!Stone::Orbit.passive_active(true, true));
        assert!(!Stone::Orbit.passive_active(false, false));
    }

    #[test]
    fn every_other_stone_is_active_when_shooting() {
        for stone in Stone::ALL {
            if matches!(stone, Stone::FocusBoost | Stone::Orbit) {
                continue;
            }
            assert!(stone.passive_active(false, true), "{}", stone.name());
            assert!(stone.passive_active(true, true), "{}", stone.name());
            assert!(!stone.passive_active(true, false), "{}", stone.name());
        }
    }

    #[test]
    fn flag_boost_has_a_script_variant_only_for_reimu() {
        assert_eq!(Stone::FlagBoost.script_variant(Character::Reimu), 1);
        assert_eq!(Stone::FlagBoost.script_variant(Character::Marisa), 0);
        for stone in Stone::ALL {
            if stone == Stone::FlagBoost {
                continue;
            }
            assert_eq!(stone.script_variant(Character::Reimu), 0);
        }
    }
}
