//! Taming the animal spirits.
//!
//! *Unfinished Dream of All Living Ghost* is not only a versus duel: beast spirits wander
//! both fields, and shooting one until it submits makes it fight for you. That is the
//! mechanic this module owns, and it is deliberately separate from the spirit a character
//! summons with the gauge:
//!
//! * a wild spirit spawns on the field and drifts;
//! * the player's own shots wear it down;
//! * when it submits it joins the player as an owned spirit that keeps firing;
//! * every [`SPIRITS_PER_LEVEL`] spirits tamed raises the level, and the level is what
//!   makes later spirits hit harder.
//!
//! The rules below are this engine's: the reference code for TH19 was not available (the
//! port in the reference repository is an empty stub, and the companion tool only exposes
//! memory layouts). The *shape* of the mechanic — wild, tamed, levelled, fighting — is the
//! game's; the thresholds and numbers are marked as engine choices so nobody mistakes
//! them for the game's tables. `docs/engines/TH19.md` keeps the same list.

use tha_core::math::Vec2;

use crate::characters::SpiritType;

/// Shot damage a wild spirit absorbs before it submits.
pub const WILD_HEALTH: i32 = 40;
/// Wild spirits that may be on the field at once.
pub const MAX_WILD: usize = 4;
/// Frames between wild spirit spawns.
pub const SPAWN_INTERVAL: u32 = 150;
/// Spirits that must be tamed to reach the next level.
pub const SPIRITS_PER_LEVEL: u32 = 2;
/// The highest taming level.
pub const MAX_LEVEL: u8 = 3;
/// Frames an owned spirit fights before it drifts away. Long, but not forever: the field
/// has to be able to empty out.
pub const OWNED_LIFE: u32 = 900;

/// A beast spirit wandering the field, not yet tamed.
#[derive(Clone, Copy, Debug)]
pub struct WildSpirit {
    pub position: Vec2,
    pub velocity: Vec2,
    pub kind: SpiritType,
    /// Shot damage still needed before it submits.
    pub health: i32,
    /// Frames the last hit flashes for, so the player can see the shot land.
    pub flash: u8,
    /// True while the player's aura holds this spirit in place: quelled spirits stop where
    /// they are and take double damage, which is what makes them worth catching.
    pub quelled: bool,
}

impl WildSpirit {
    /// A spirit entering from above, drifting sideways.
    pub fn entering(kind: SpiritType, position: Vec2, drift: f32) -> WildSpirit {
        WildSpirit {
            position,
            velocity: Vec2::new(drift, 0.35),
            kind,
            health: WILD_HEALTH,
            flash: 0,
            quelled: false,
        }
    }

    /// Applies shot damage. Returns true when this hit tames the spirit.
    pub fn hit(&mut self, damage: i32) -> bool {
        if damage > 0 {
            self.health -= damage;
            self.flash = 6;
        }
        self.health <= 0
    }

    /// One frame of drifting.
    pub fn step(&mut self, frame: u32) {
        self.flash = self.flash.saturating_sub(1);
        if self.quelled {
            // Held by the aura: no drift, no approach. The lane sets this each frame.
            return;
        }
        // The drift bends with a sine so a spirit crosses the field instead of leaving it.
        let bend = ((frame as f32 + self.position.x) * 0.03).sin() * 0.06;
        self.velocity.x += bend;
        self.velocity.x = self.velocity.x.clamp(-2.2, 2.2);
        self.position += self.velocity;
    }

    /// True once it has drifted off the field and should be dropped.
    pub fn off_field(&self, width: f32, height: f32) -> bool {
        self.position.y > height + 30.0
            || self.position.x < -40.0
            || self.position.x > width + 40.0
    }
}

/// How many spirits have been tamed and what that has earned.
#[derive(Clone, Copy, Debug, Default)]
pub struct TameLedger {
    tamed: u32,
    owned: u32,
    level: u8,
}

impl TameLedger {
    pub fn new() -> TameLedger {
        TameLedger::default()
    }

    /// Total spirits tamed this phase.
    pub fn tamed(&self) -> u32 {
        self.tamed
    }

    /// Spirits currently fighting for the player.
    pub fn owned(&self) -> u32 {
        self.owned
    }

    /// The current taming level, `0..=MAX_LEVEL`.
    pub fn level(&self) -> u8 {
        self.level
    }

    /// Progress towards the next level, `0..SPIRITS_PER_LEVEL`.
    pub fn level_progress(&self) -> u32 {
        if self.level >= MAX_LEVEL {
            return 0;
        }
        self.tamed % SPIRITS_PER_LEVEL
    }

    /// Records one captured spirit. Returns `Some(level)` when the level rose, so the
    /// caller can flash the field and speak about it.
    pub fn record_tame(&mut self) -> Option<u8> {
        self.tamed += 1;
        self.owned += 1;
        let level = (self.tamed / SPIRITS_PER_LEVEL).min(u32::from(MAX_LEVEL)) as u8;
        if level > self.level {
            self.level = level;
            Some(level)
        } else {
            None
        }
    }

    /// Records a spirit leaving the field.
    pub fn record_lost(&mut self) {
        self.owned = self.owned.saturating_sub(1);
    }

    /// Damage multiplier for an owned spirit: one per level of taming.
    pub fn damage_scale(&self) -> f32 {
        1.0 + f32::from(self.level) * 0.25
    }

    /// A cleared phase keeps the level — the beast spirits stay loyal — but the spirits
    /// themselves drift off, which is what this call records.
    pub fn phase_changed(&mut self) {
        self.owned = 0;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_spirit_takes_the_players_shots_until_it_submits() {
        let mut spirit = WildSpirit::entering(SpiritType::Wolf, Vec2::new(100.0, 40.0), 0.5);
        assert!(!spirit.hit(WILD_HEALTH - 1), "one point short");
        assert!(spirit.hit(1), "the last point tames it");
        assert_eq!(spirit.flash, 6);
    }

    #[test]
    fn a_glancing_hit_of_nothing_does_not_tame() {
        let mut spirit = WildSpirit::entering(SpiritType::Otter, Vec2::new(10.0, 10.0), 0.0);
        assert!(!spirit.hit(0));
        assert_eq!(spirit.health, WILD_HEALTH);
    }

    #[test]
    fn the_level_rises_every_two_spirits() {
        let mut ledger = TameLedger::new();
        assert_eq!(ledger.record_tame(), None);
        assert_eq!(ledger.level(), 0);
        assert_eq!(ledger.record_tame(), Some(1));
        assert_eq!(ledger.level(), 1);
        assert_eq!(ledger.level_progress(), 0);
        assert_eq!(ledger.owned(), 2);
    }

    #[test]
    fn the_level_stops_at_the_maximum() {
        let mut ledger = TameLedger::new();
        for _ in 0..20 {
            ledger.record_tame();
        }
        assert_eq!(ledger.level(), MAX_LEVEL);
        assert_eq!(ledger.level_progress(), 0, "a full level has no progress to show");
        assert_eq!(ledger.tamed(), 20, "the count keeps going");
    }

    #[test]
    fn damage_grows_with_the_level() {
        let mut ledger = TameLedger::new();
        let base = ledger.damage_scale();
        ledger.record_tame();
        ledger.record_tame();
        assert!(ledger.damage_scale() > base);
        assert_eq!(ledger.damage_scale(), 1.25);
    }

    #[test]
    fn a_lost_spirit_lowers_the_owned_count_but_not_the_level() {
        let mut ledger = TameLedger::new();
        ledger.record_tame();
        ledger.record_tame();
        ledger.record_lost();
        assert_eq!(ledger.owned(), 1);
        assert_eq!(ledger.level(), 1, "the level was earned");
    }

    #[test]
    fn losing_more_than_was_owned_is_not_negative() {
        let mut ledger = TameLedger::new();
        ledger.record_lost();
        assert_eq!(ledger.owned(), 0);
    }

    #[test]
    fn a_spirit_crossing_the_field_leaves_it() {
        let mut spirit = WildSpirit::entering(SpiritType::Eagle, Vec2::new(20.0, 0.0), 2.0);
        for frame in 0..600 {
            spirit.step(frame);
            if spirit.off_field(240.0, 320.0) {
                return;
            }
        }
        panic!("the spirit never left the field");
    }

    #[test]
    fn a_phase_change_keeps_the_level_and_clears_the_spirits() {
        let mut ledger = TameLedger::new();
        ledger.record_tame();
        ledger.record_tame();
        ledger.phase_changed();
        assert_eq!(ledger.owned(), 0);
        assert_eq!(ledger.level(), 1);
    }
}
