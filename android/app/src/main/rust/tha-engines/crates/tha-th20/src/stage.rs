//! The six stages.
//!
//! A stage is data: a list of waves (when they start, how many enemies, how they move
//! and shoot) plus a boss with a pattern. Nothing here needs the random generator, so
//! the same stage plays out the same way every time until the player's own actions
//! change it — which is what makes the run deterministic and a reported bug replayable.
//!
//! Six stages is the documented shape of the game. The wave tables, enemy counts and
//! boss health are this engine's own tuning; `docs/engines/TH20.md` says which is which.

use crate::stones::ShotMode;
use tha_core::canvas::rgb;

/// How an enemy moves.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Motion {
    /// Straight down.
    Dive,
    /// Down and to the left, then back.
    SwayLeft,
    /// Down and to the right.
    SwayRight,
    /// Stops at a height and holds station.
    Hover,
    /// Enters from the side.
    Crosser,
}

/// How an enemy shoots.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FirePattern {
    /// Nothing.
    None,
    /// A single aimed pellet.
    Aimed,
    /// Three pellets fanned around the aim.
    Fan,
    /// A ring of bullets around itself.
    Ring,
    /// Two spiralling streams.
    Spiral,
}

/// One wave of ordinary enemies.
#[derive(Clone, Copy, Debug)]
pub struct WaveSpec {
    /// Frame, counted from the start of the stage, at which the wave appears.
    pub at: u32,
    /// Enemies in the wave.
    pub count: u8,
    /// Frames between one enemy and the next within the wave.
    pub spacing: u32,
    /// Health per enemy.
    pub health: i32,
    pub motion: Motion,
    pub fire: FirePattern,
    /// Frames between that wave's volleys.
    pub fire_rate: u32,
    /// Score for each kill.
    pub score: i32,
}

impl WaveSpec {
    pub const fn new(at: u32, count: u8, health: i32, motion: Motion, fire: FirePattern) -> WaveSpec {
        WaveSpec {
            at,
            count,
            spacing: 14,
            health,
            motion,
            fire,
            fire_rate: 96,
            score: 250,
        }
    }

    pub const fn with_spacing(mut self, spacing: u32) -> WaveSpec {
        self.spacing = if spacing < 1 { 1 } else { spacing };
        self
    }

    pub const fn with_fire_rate(mut self, rate: u32) -> WaveSpec {
        self.fire_rate = if rate < 4 { 4 } else { rate };
        self
    }

    pub const fn with_score(mut self, score: i32) -> WaveSpec {
        self.score = score;
        self
    }
}

/// A stage boss.
#[derive(Clone, Copy, Debug)]
pub struct BossSpec {
    pub name: &'static str,
    /// Health for the whole fight.
    pub health: i32,
    /// The pattern it cycles through, in order.
    pub patterns: &'static [FirePattern],
    /// Frames each pattern lasts before the next one.
    pub pattern_frames: u32,
    /// Frames between volleys.
    pub fire_rate: u32,
}

/// One stage.
#[derive(Clone, Copy, Debug)]
pub struct StageDef {
    /// 1-based stage number.
    pub number: u8,
    pub name: &'static str,
    /// The field's tint.
    pub color: u32,
    pub waves: &'static [WaveSpec],
    pub boss: BossSpec,
}

impl StageDef {
    /// The frame on which the boss appears: after the last wave plus a short breather.
    pub fn boss_frame(&self) -> u32 {
        self.waves
            .iter()
            .map(|wave| wave.at + wave.spacing * u32::from(wave.count))
            .max()
            .unwrap_or(0)
            + 90
    }
}

const STAGE_ONE_WAVES: [WaveSpec; 5] = [
    WaveSpec::new(30, 4, 40, Motion::Dive, FirePattern::Aimed),
    WaveSpec::new(200, 5, 40, Motion::SwayLeft, FirePattern::Fan),
    WaveSpec::new(380, 4, 60, Motion::Hover, FirePattern::Aimed).with_fire_rate(80),
    WaveSpec::new(560, 6, 45, Motion::Dive, FirePattern::None).with_spacing(10),
    WaveSpec::new(700, 3, 90, Motion::Crosser, FirePattern::Fan).with_score(400),
];

const STAGE_TWO_WAVES: [WaveSpec; 6] = [
    WaveSpec::new(30, 5, 55, Motion::SwayRight, FirePattern::Aimed),
    WaveSpec::new(180, 4, 70, Motion::Hover, FirePattern::Ring).with_fire_rate(110),
    WaveSpec::new(340, 6, 55, Motion::Dive, FirePattern::Fan),
    WaveSpec::new(500, 4, 110, Motion::Crosser, FirePattern::Aimed).with_score(400),
    WaveSpec::new(640, 6, 60, Motion::SwayLeft, FirePattern::Fan).with_spacing(9),
    WaveSpec::new(760, 3, 130, Motion::Hover, FirePattern::Ring).with_score(500),
];

const STAGE_THREE_WAVES: [WaveSpec; 6] = [
    WaveSpec::new(30, 6, 65, Motion::Dive, FirePattern::Fan),
    WaveSpec::new(190, 5, 80, Motion::SwayLeft, FirePattern::Ring),
    WaveSpec::new(350, 6, 70, Motion::Crosser, FirePattern::Aimed),
    WaveSpec::new(520, 5, 120, Motion::Hover, FirePattern::Fan).with_fire_rate(70),
    WaveSpec::new(660, 8, 60, Motion::Dive, FirePattern::None).with_spacing(8),
    WaveSpec::new(800, 4, 150, Motion::SwayRight, FirePattern::Ring).with_score(600),
];

const STAGE_FOUR_WAVES: [WaveSpec; 7] = [
    WaveSpec::new(30, 6, 80, Motion::SwayRight, FirePattern::Fan),
    WaveSpec::new(170, 6, 90, Motion::Dive, FirePattern::Aimed),
    WaveSpec::new(320, 5, 140, Motion::Hover, FirePattern::Ring).with_fire_rate(64),
    WaveSpec::new(460, 8, 70, Motion::Crosser, FirePattern::Fan).with_spacing(8),
    WaveSpec::new(600, 6, 150, Motion::SwayLeft, FirePattern::Ring),
    WaveSpec::new(730, 5, 170, Motion::Hover, FirePattern::Spiral).with_fire_rate(56),
    WaveSpec::new(880, 4, 190, Motion::Dive, FirePattern::Fan).with_score(700),
];

const STAGE_FIVE_WAVES: [WaveSpec; 7] = [
    WaveSpec::new(30, 7, 95, Motion::Dive, FirePattern::Fan).with_spacing(9),
    WaveSpec::new(170, 6, 120, Motion::SwayLeft, FirePattern::Spiral),
    WaveSpec::new(310, 6, 160, Motion::Hover, FirePattern::Ring).with_fire_rate(58),
    WaveSpec::new(450, 8, 90, Motion::Crosser, FirePattern::Aimed).with_spacing(7),
    WaveSpec::new(590, 6, 180, Motion::SwayRight, FirePattern::Ring),
    WaveSpec::new(740, 6, 200, Motion::Hover, FirePattern::Spiral).with_fire_rate(50),
    WaveSpec::new(880, 5, 220, Motion::Dive, FirePattern::Fan).with_score(800),
];

const STAGE_SIX_WAVES: [WaveSpec; 8] = [
    WaveSpec::new(30, 8, 110, Motion::SwayRight, FirePattern::Fan).with_spacing(8),
    WaveSpec::new(170, 7, 140, Motion::Dive, FirePattern::Spiral),
    WaveSpec::new(310, 6, 190, Motion::Hover, FirePattern::Ring).with_fire_rate(52),
    WaveSpec::new(450, 9, 110, Motion::Crosser, FirePattern::Aimed).with_spacing(6),
    WaveSpec::new(590, 7, 210, Motion::SwayLeft, FirePattern::Fan),
    WaveSpec::new(730, 6, 230, Motion::Hover, FirePattern::Spiral).with_fire_rate(46),
    WaveSpec::new(870, 8, 160, Motion::Dive, FirePattern::Ring).with_spacing(7),
    WaveSpec::new(1010, 6, 260, Motion::Hover, FirePattern::Spiral).with_score(900),
];

/// The six stages, in order.
pub const STAGES: [StageDef; 6] = [
    StageDef {
        number: 1,
        name: "Fossil Road",
        color: rgb(120, 200, 160),
        waves: &STAGE_ONE_WAVES,
        boss: BossSpec {
            name: "Stone Sentinel",
            health: 2_400,
            patterns: &[FirePattern::Fan, FirePattern::Ring],
            pattern_frames: 300,
            fire_rate: 80,
        },
    },
    StageDef {
        number: 2,
        name: "Amber Forest",
        color: rgb(200, 170, 90),
        waves: &STAGE_TWO_WAVES,
        boss: BossSpec {
            name: "Amber Keeper",
            health: 3_200,
            patterns: &[FirePattern::Ring, FirePattern::Aimed, FirePattern::Fan],
            pattern_frames: 280,
            fire_rate: 74,
        },
    },
    StageDef {
        number: 3,
        name: "Flooded Quarry",
        color: rgb(90, 150, 220),
        waves: &STAGE_THREE_WAVES,
        boss: BossSpec {
            name: "Tide Warden",
            health: 4_000,
            patterns: &[FirePattern::Spiral, FirePattern::Fan, FirePattern::Ring],
            pattern_frames: 260,
            fire_rate: 68,
        },
    },
    StageDef {
        number: 4,
        name: "Thunder Terrace",
        color: rgb(220, 200, 90),
        waves: &STAGE_FOUR_WAVES,
        boss: BossSpec {
            name: "Storm Caller",
            health: 5_000,
            patterns: &[FirePattern::Aimed, FirePattern::Spiral, FirePattern::Fan],
            pattern_frames: 240,
            fire_rate: 62,
        },
    },
    StageDef {
        number: 5,
        name: "Void Shrine",
        color: rgb(160, 120, 210),
        waves: &STAGE_FIVE_WAVES,
        boss: BossSpec {
            name: "Void Miko",
            health: 6_200,
            patterns: &[FirePattern::Ring, FirePattern::Spiral, FirePattern::Fan],
            pattern_frames: 230,
            fire_rate: 58,
        },
    },
    StageDef {
        number: 6,
        name: "Stone God's Throne",
        color: rgb(240, 210, 150),
        waves: &STAGE_SIX_WAVES,
        boss: BossSpec {
            name: "The Stone God",
            health: 8_000,
            patterns: &[
                FirePattern::Spiral,
                FirePattern::Ring,
                FirePattern::Fan,
                FirePattern::Spiral,
            ],
            pattern_frames: 220,
            fire_rate: 52,
        },
    },
];

/// The stage with this 1-based number.
pub fn stage(number: u8) -> Option<&'static StageDef> {
    if number == 0 {
        return None;
    }
    STAGES.get(usize::from(number - 1))
}

/// The number of stages in a run.
pub fn stage_count() -> u8 {
    STAGES.len() as u8
}

/// The shot mode a stage's bonus suggests, used by the intermission screen. Stage one
/// rewards spread, later stages reward concentration; it is advice, not a requirement.
pub fn suggested_mode(number: u8) -> ShotMode {
    match number {
        1 => ShotMode::Diffusion,
        2 | 3 => ShotMode::Main,
        4 => ShotMode::Support,
        _ => ShotMode::Concentration,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn there_are_six_stages_numbered_in_order() {
        assert_eq!(stage_count(), 6);
        for (index, definition) in STAGES.iter().enumerate() {
            assert_eq!(definition.number as usize, index + 1);
            assert!(!definition.name.is_empty());
        }
        assert!(stage(7).is_none());
        assert!(stage(0).is_none());
        assert_eq!(stage(6).unwrap().name, "Stone God's Throne");
    }

    #[test]
    fn every_stage_starts_its_boss_after_its_waves() {
        for definition in STAGES.iter() {
            let last_wave_end = definition
                .waves
                .iter()
                .map(|wave| wave.at + wave.spacing * u32::from(wave.count))
                .max()
                .unwrap();
            assert!(definition.boss_frame() > last_wave_end);
            assert!(definition.boss_frame() < 2_000);
        }
    }

    #[test]
    fn stages_get_harder_as_they_go_on() {
        let mut last_health = 0;
        let mut last_boss_health = 0;
        for definition in STAGES.iter() {
            let total: i32 = definition
                .waves
                .iter()
                .map(|wave| wave.health * i32::from(wave.count))
                .sum();
            assert!(total > last_health, "stage {} is not harder", definition.number);
            last_health = total;
            assert!(definition.boss.health > last_boss_health);
            last_boss_health = definition.boss.health;
        }
    }

    #[test]
    fn every_wave_is_well_formed() {
        for definition in STAGES.iter() {
            for wave in definition.waves {
                assert!(wave.count > 0);
                assert!(wave.spacing > 0);
                assert!(wave.health > 0);
                assert!(wave.fire_rate >= 4);
                assert!(wave.score > 0);
            }
            assert!(!definition.boss.patterns.is_empty());
            assert!(definition.boss.pattern_frames > 0);
            assert!(definition.boss.fire_rate >= 4);
        }
    }

    #[test]
    fn the_big_final_boss_has_the_most_patterns() {
        let final_boss = STAGES.last().unwrap().boss;
        assert!(final_boss.patterns.len() >= 4);
        assert!(final_boss.health > STAGES[0].boss.health * 3);
    }

    #[test]
    fn every_stage_suggests_a_mode() {
        let mut seen = Vec::new();
        for number in 1..=stage_count() {
            let mode = suggested_mode(number);
            assert!(ShotMode::ALL.contains(&mode));
            if !seen.contains(&mode) {
                seen.push(mode);
            }
        }
        assert!(seen.len() >= 3, "the advice should not be one mode for everything");
    }

    #[test]
    fn wave_builders_keep_their_values_sane() {
        let wave = WaveSpec::new(10, 3, 20, Motion::Dive, FirePattern::Aimed)
            .with_spacing(0)
            .with_fire_rate(1)
            .with_score(-5);
        assert_eq!(wave.spacing, 1);
        assert_eq!(wave.fire_rate, 4);
        assert_eq!(wave.score, -5);
    }
}
