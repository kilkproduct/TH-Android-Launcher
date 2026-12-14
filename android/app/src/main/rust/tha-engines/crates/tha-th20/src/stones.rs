//! Shot modes and the eight anomaly stones.
//!
//! *Stone God Resurrection* is built around collecting stones that change how you
//! shoot, and around four shot modes you switch between with the scope button. This
//! module is the whole rule set for both: a [`ShotMode`] says how the main shot behaves
//! and how fast the player moves, an [`AnomalyStone`] says what the stone you are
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

/// One of the eight anomaly stones.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AnomalyStone {
    /// Fire: more damage, less gauge.
    Flame,
    /// Water: more gauge, less damage.
    Water,
    /// Wind: faster shots and movement.
    Gale,
    /// Earth: an extra life, slightly slower.
    Earth,
    /// Thunder: shots pierce through enemies.
    Thunder,
    /// Moon: the supporting stone fires homing shots.
    Moon,
    /// Void: grazing counts from further away.
    Void,
    /// Star: score for everything.
    Star,
}

impl AnomalyStone {
    pub const ALL: [AnomalyStone; 8] = [
        AnomalyStone::Flame,
        AnomalyStone::Water,
        AnomalyStone::Gale,
        AnomalyStone::Earth,
        AnomalyStone::Thunder,
        AnomalyStone::Moon,
        AnomalyStone::Void,
        AnomalyStone::Star,
    ];

    pub fn name(self) -> &'static str {
        match self {
            AnomalyStone::Flame => "FLAME STONE",
            AnomalyStone::Water => "WATER STONE",
            AnomalyStone::Gale => "GALE STONE",
            AnomalyStone::Earth => "EARTH STONE",
            AnomalyStone::Thunder => "THUNDER STONE",
            AnomalyStone::Moon => "MOON STONE",
            AnomalyStone::Void => "VOID STONE",
            AnomalyStone::Star => "STAR STONE",
        }
    }

    pub fn description(self) -> &'static str {
        match self {
            AnomalyStone::Flame => "shot damage up, gauge slower",
            AnomalyStone::Water => "gauge up, shot damage down",
            AnomalyStone::Gale => "shot rate and movement up",
            AnomalyStone::Earth => "one extra life, a little slower",
            AnomalyStone::Thunder => "shots pierce enemies",
            AnomalyStone::Moon => "support shots home in",
            AnomalyStone::Void => "grazing counts from further away",
            AnomalyStone::Star => "score for everything",
        }
    }

    /// Colour used for the stone's icon and for the shot tint.
    pub fn color(self) -> u32 {
        use tha_core::canvas::rgb;
        match self {
            AnomalyStone::Flame => rgb(250, 130, 70),
            AnomalyStone::Water => rgb(90, 170, 250),
            AnomalyStone::Gale => rgb(150, 240, 180),
            AnomalyStone::Earth => rgb(200, 160, 100),
            AnomalyStone::Thunder => rgb(250, 240, 120),
            AnomalyStone::Moon => rgb(200, 190, 255),
            AnomalyStone::Void => rgb(150, 120, 200),
            AnomalyStone::Star => rgb(255, 220, 160),
        }
    }

    /// Damage multiplier when carried as the main stone.
    pub fn damage(self) -> f32 {
        match self {
            AnomalyStone::Flame => 1.25,
            AnomalyStone::Water => 0.90,
            AnomalyStone::Earth => 1.05,
            AnomalyStone::Thunder => 1.10,
            AnomalyStone::Gale => 0.95,
            AnomalyStone::Moon => 1.0,
            AnomalyStone::Void => 1.0,
            AnomalyStone::Star => 0.95,
        }
    }

    /// Shot-rate multiplier.
    pub fn rate(self) -> f32 {
        if self == AnomalyStone::Gale {
            1.2
        } else {
            1.0
        }
    }

    /// Movement multiplier.
    pub fn speed(self) -> f32 {
        match self {
            AnomalyStone::Gale => 1.15,
            AnomalyStone::Earth => 0.9,
            _ => 1.0,
        }
    }

    /// Gauge-gain multiplier.
    pub fn gauge(self) -> f32 {
        match self {
            AnomalyStone::Water => 1.4,
            AnomalyStone::Flame => 0.9,
            AnomalyStone::Void => 1.15,
            _ => 1.0,
        }
    }

    /// Extra lives granted at the start of the run.
    pub fn extra_lives(self) -> u8 {
        if self == AnomalyStone::Earth {
            1
        } else {
            0
        }
    }

    /// Score multiplier.
    pub fn score(self) -> f32 {
        if self == AnomalyStone::Star {
            1.5
        } else {
            1.0
        }
    }

    /// True when the stone's shots pass through enemies instead of stopping.
    pub fn piercing(self) -> bool {
        self == AnomalyStone::Thunder
    }

    /// Extra graze radius, in pixels.
    pub fn graze_bonus(self) -> f32 {
        if self == AnomalyStone::Void {
            10.0
        } else {
            0.0
        }
    }

    /// True when the stone gives the support satellites homing shots.
    pub fn homing_support(self) -> bool {
        self == AnomalyStone::Moon
    }
}

/// A main stone, a support stone and a shot mode.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Kit {
    pub main: AnomalyStone,
    pub support: AnomalyStone,
    pub mode: ShotMode,
}

impl Kit {
    /// The default kit: a balanced stone pair and the balanced mode.
    pub fn new() -> Kit {
        Kit {
            main: AnomalyStone::Flame,
            support: AnomalyStone::Moon,
            mode: ShotMode::Main,
        }
    }

    /// Builds a kit, refusing to carry the same stone twice in both slots. (The UI only
    /// offers distinct stones; this keeps a hand-edited config honest.)
    pub fn with(main: AnomalyStone, support: AnomalyStone, mode: ShotMode) -> Kit {
        let support = if support == main {
            AnomalyStone::ALL
                .iter()
                .copied()
                .find(|stone| *stone != main)
                .unwrap_or(AnomalyStone::Moon)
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

    /// Gauge gained per graze.
    pub fn gauge_per_graze(&self) -> f32 {
        0.055 * self.main.gauge() * (1.0 + (self.support.gauge() - 1.0) * 0.5)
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
        let mut names: Vec<&str> = AnomalyStone::ALL.iter().map(|stone| stone.name()).collect();
        assert_eq!(names.len(), 8);
        names.sort_unstable();
        names.dedup();
        assert_eq!(names.len(), 8);
        for stone in AnomalyStone::ALL {
            assert!(!stone.description().is_empty());
            assert_ne!(stone.color(), 0);
        }
    }

    #[test]
    fn each_stone_does_what_it_says() {
        assert!(AnomalyStone::Flame.damage() > 1.0);
        assert!(AnomalyStone::Water.gauge() > 1.0 && AnomalyStone::Water.damage() < 1.0);
        assert!(AnomalyStone::Gale.rate() > 1.0 && AnomalyStone::Gale.speed() > 1.0);
        assert_eq!(AnomalyStone::Earth.extra_lives(), 1);
        assert!(AnomalyStone::Thunder.piercing());
        assert!(AnomalyStone::Moon.homing_support());
        assert!(AnomalyStone::Void.graze_bonus() > 0.0);
        assert!(AnomalyStone::Star.score() > 1.0);
    }

    #[test]
    fn a_kit_cannot_carry_the_same_stone_in_both_slots() {
        let kit = Kit::with(AnomalyStone::Flame, AnomalyStone::Flame, ShotMode::Main);
        assert_ne!(kit.main, kit.support);
        assert_eq!(kit.main, AnomalyStone::Flame);
    }

    #[test]
    fn a_kit_adds_up_the_stones_and_the_mode() {
        let plain = Kit::with(AnomalyStone::Moon, AnomalyStone::Star, ShotMode::Main);
        let strong = Kit::with(AnomalyStone::Flame, AnomalyStone::Thunder, ShotMode::Concentration);
        assert!(strong.damage() > plain.damage());
        assert!(Kit::with(AnomalyStone::Gale, AnomalyStone::Star, ShotMode::Main).rate()
            <= Kit::with(AnomalyStone::Earth, AnomalyStone::Star, ShotMode::Main).rate());
        assert!(Kit::with(AnomalyStone::Star, AnomalyStone::Flame, ShotMode::Main)
            .score_multiplier()
            > 1.0);
        assert_eq!(
            Kit::with(AnomalyStone::Earth, AnomalyStone::Star, ShotMode::Main).extra_lives(),
            1
        );
    }

    #[test]
    fn a_kit_never_produces_a_zero_damage_or_endless_rate() {
        for main in AnomalyStone::ALL {
            for support in AnomalyStone::ALL {
                for mode in ShotMode::ALL {
                    let kit = Kit::with(main, support, mode);
                    assert!(kit.damage() >= 1, "{:?}", kit);
                    assert!(kit.rate() >= 1);
                    assert!(kit.speed() > 0.5);
                    assert!(kit.gauge_per_graze() > 0.0);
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
