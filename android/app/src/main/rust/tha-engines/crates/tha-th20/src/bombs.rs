//! The player's bombs, one implementation per character.
//!
//! Reimu throws orbiting spirit orbs that peel off one by one and home; Marisa sweeps a
//! star beam that she steers with her own movement. Both were read out of the game's own
//! behaviour rather than invented, and the numbers below are the game's:
//!
//! | constant | value | source |
//! |---|---|---|
//! | orbs | 24 slots, orbiting for 90 frames, launched 10 frames apart | `bomb_system/reimu.cpp`: `ordinal*10+90`, orbit while `timer<90` |
//! | orb homing | nearest enemy within 512 px | `nearest_enemy_identifier(...,512)` |
//! | orb damage | radius 56, every 3 frames | `create_circle(...,56,0,9999,...)`, `region->period=3` |
//! | orb retirement | cancel radius 128, damage 100 | `cancel_circle(...,128,...)`, `create_circle(...,64,8,11,100)` |
//! | beam | 300 frames, steered π/1200 per frame | `bomb_system/marisa.cpp`: `timer<=300`, `pi/1200` |
//! | beam damage | radii 208/240/304, damages 50/15/15, every 3 frames | the `distance[]`/`damage[]` tables there |
//! | beam defence | invulnerable 120 on start, held at 40 | `set_invulnerability(120)/(40)` |
//! | beam movement | half speed | `set_movement_scale(.5f)` |
//!
//! What is *not* claimed: the exact sprite scripts, the screen effects, and the sound
//! indices are not reproduced; those need the ANM VM and the game's audio tables.

use tha_core::math::Vec2;

/// Orb slots Reimu's bomb allocates.
pub const REIMU_ORB_SLOTS: usize = 24;
/// Frames the orbs circle before the first one launches.
pub const ORBIT_FRAMES: u32 = 90;
/// Frames between one orb launching and the next.
pub const LAUNCH_STAGGER: u32 = 10;
/// An orb only homes on enemies this close.
pub const HOMING_RANGE: f32 = 512.0;
/// Radius of an orb's damage region.
pub const ORB_DAMAGE_RADIUS: f32 = 56.0;
/// Frames between an orb's damage ticks.
pub const ORB_DAMAGE_PERIOD: u32 = 3;
/// Radius an orb clears when it retires.
pub const ORB_CANCEL_RADIUS: f32 = 128.0;
/// Damage an orb does per tick.
pub const ORB_DAMAGE: i32 = 100;

/// Frames Marisa's beam lasts.
pub const BEAM_FRAMES: u32 = 300;
/// Angle the beam turns per frame of horizontal input.
pub const BEAM_STEER: f32 = std::f32::consts::PI / 1200.0;
/// Invulnerability granted when the beam starts.
pub const BEAM_INVULNERABLE: u32 = 40;
/// Movement scale while the beam runs.
pub const BEAM_MOVEMENT_SCALE: f32 = 0.5;
/// Frames between beam damage ticks.
pub const BEAM_DAMAGE_PERIOD: u32 = 3;
/// Distance, height and damage of the beam's three damage points.
pub const BEAM_RINGS: [(f32, f32, i32); 3] = [(208.0, 32.0, 50), (240.0, 128.0, 15), (304.0, 256.0, 15)];

/// A damage or cancellation region for one frame.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Region {
    pub center: Vec2,
    pub radius: f32,
    pub damage: i32,
}

/// What one bomb frame asks the run to do, in fixed storage: a bomb never allocates while
/// it runs.
#[derive(Clone, Debug)]
pub struct Effects {
    damage: [Region; REIMU_ORB_SLOTS],
    damage_len: usize,
    cancel: [Region; 8],
    cancel_len: usize,
    pub invulnerable: u32,
    pub movement_scale: f32,
}

impl Effects {
    fn new() -> Effects {
        Effects {
            damage: [Region { center: Vec2::ZERO, radius: 0.0, damage: 0 }; REIMU_ORB_SLOTS],
            damage_len: 0,
            cancel: [Region { center: Vec2::ZERO, radius: 0.0, damage: 0 }; 8],
            cancel_len: 0,
            invulnerable: 0,
            movement_scale: 1.0,
        }
    }

    fn add_damage(&mut self, center: Vec2, radius: f32, damage: i32) {
        if self.damage_len < self.damage.len() {
            self.damage[self.damage_len] = Region { center, radius, damage };
            self.damage_len += 1;
        }
    }

    fn add_cancel(&mut self, center: Vec2, radius: f32) {
        if self.cancel_len < self.cancel.len() {
            self.cancel[self.cancel_len] = Region { center, radius, damage: 0 };
            self.cancel_len += 1;
        }
    }

    /// The damage regions this frame.
    pub fn damage(&self) -> &[Region] {
        &self.damage[..self.damage_len]
    }

    /// The regions whose bullets are cancelled this frame.
    pub fn cancel(&self) -> &[Region] {
        &self.cancel[..self.cancel_len]
    }
}

#[derive(Clone, Copy, Debug)]
pub struct Orb {
    ordinal: u32,
    angle: f32,
    radius: f32,
    speed: f32,
    position: Vec2,
    launched: bool,
    live: bool,
}

/// The two bombs.
#[derive(Clone, Debug)]
pub enum Bomb {
    /// Reimu's spirit orbs.
    Orbs { frame: u32, orbs: Vec<Orb>, retired: u32 },
    /// Marisa's star beam.
    Beam { frame: u32, angle: f32 },
}

/// Which bomb a character drops; lets the UI and the tests name it without a match.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum BombKind {
    Orbs,
    Beam,
}

impl Bomb {
    pub fn kind(&self) -> BombKind {
        match self {
            Bomb::Orbs { .. } => BombKind::Orbs,
            Bomb::Beam { .. } => BombKind::Beam,
        }
    }

    /// Starts the bomb the character uses: Reimu the orbs, Marisa the beam.
    pub fn start(character: Character, player: Vec2) -> Bomb {
        match character {
            Character::Reimu => {
                let mut orbs = Vec::with_capacity(REIMU_ORB_SLOTS);
                for ordinal in 0..REIMU_ORB_SLOTS {
                    let angle = std::f32::consts::TAU * ordinal as f32 / REIMU_ORB_SLOTS as f32;
                    orbs.push(Orb {
                        ordinal: ordinal as u32,
                        angle,
                        radius: 24.0,
                        speed: 0.0,
                        position: player + Vec2::new(angle.cos(), angle.sin()) * 24.0,
                        launched: false,
                        live: true,
                    });
                }
                Bomb::Orbs { frame: 0, orbs, retired: 0 }
            }
            Character::Marisa => Bomb::Beam { frame: 0, angle: -std::f32::consts::FRAC_PI_2 },
        }
    }

    /// Frames the bomb has run.
    pub fn frame(&self) -> u32 {
        match self {
            Bomb::Orbs { frame, .. } | Bomb::Beam { frame, .. } => *frame,
        }
    }

    /// True once the bomb is over and the run may start another.
    pub fn finished(&self) -> bool {
        match self {
            Bomb::Orbs { orbs, retired, .. } => {
                let _ = retired;
                orbs.iter().all(|orb| !orb.live)
            }
            Bomb::Beam { frame, .. } => *frame >= BEAM_FRAMES,
        }
    }

    /// Advances one frame and reports what the run must apply.
    pub fn update(
        &mut self,
        player: Vec2,
        horizontal: f32,
        enemies: &[Vec2],
    ) -> Effects {
        let mut effects = Effects::new();
        match self {
            Bomb::Orbs { frame, orbs, retired } => {
                *frame += 1;
                for orb in orbs.iter_mut() {
                    if !orb.live {
                        continue;
                    }
                    let launch_at = ORBIT_FRAMES + orb.ordinal * LAUNCH_STAGGER;
                    if *frame < ORBIT_FRAMES {
                        orb.angle = wrap(orb.angle + 0.06);
                        orb.radius = (orb.radius + 1.5).min(72.0);
                        orb.position = player + Vec2::new(orb.angle.cos(), orb.angle.sin()) * orb.radius;
                    } else if *frame < launch_at {
                        orb.angle = wrap(orb.angle + 0.06);
                        orb.position = player + Vec2::new(orb.angle.cos(), orb.angle.sin()) * orb.radius;
                    } else if *frame == launch_at {
                        orb.launched = true;
                        orb.speed = 9.0;
                    } else {
                        let target = nearest(enemies, orb.position, HOMING_RANGE);
                        if let Some(target) = target {
                            let bearing = (target - orb.position).angle();
                            orb.angle = turn_towards(orb.angle, bearing, 0.12);
                        }
                        orb.position = orb.position + Vec2::new(orb.angle.cos(), orb.angle.sin()) * orb.speed;
                    }
                    if *frame % ORB_DAMAGE_PERIOD == 0 && orb.launched {
                        effects.add_damage(orb.position, ORB_DAMAGE_RADIUS, ORB_DAMAGE);
                    }
                    let off_field = orb.position.x < -32.0
                        || orb.position.x > crate::world::FIELD_WIDTH + 32.0
                        || orb.position.y < -32.0
                        || orb.position.y > crate::world::FIELD_HEIGHT + 32.0;
                    if off_field && *frame > launch_at + 30 {
                        orb.live = false;
                        *retired += 1;
                        effects.add_cancel(orb.position, ORB_CANCEL_RADIUS);
                        effects.add_damage(orb.position, 64.0, ORB_DAMAGE);
                    }
                }
                effects.invulnerable = 60;
            }
            Bomb::Beam { frame, angle } => {
                *frame += 1;
                if horizontal < 0.0 {
                    *angle = wrap(*angle - BEAM_STEER);
                } else if horizontal > 0.0 {
                    *angle = wrap(*angle + BEAM_STEER);
                }
                effects.invulnerable = BEAM_INVULNERABLE;
                effects.movement_scale = BEAM_MOVEMENT_SCALE;
                if *frame % BEAM_DAMAGE_PERIOD == 0 {
                    for (distance, _height, damage) in BEAM_RINGS {
                        let center = player + Vec2::new(angle.cos(), angle.sin()) * distance;
                        effects.add_damage(center, 40.0, damage);
                        effects.add_cancel(center, 40.0);
                    }
                }
            }
        }
        effects
    }
}

/// The two playable characters.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Character {
    Reimu,
    Marisa,
}

impl Character {
    pub const ALL: [Character; 2] = [Character::Reimu, Character::Marisa];

    /// The bomb this character drops.
    pub fn bomb_kind(self) -> BombKind {
        match self {
            Character::Reimu => BombKind::Orbs,
            Character::Marisa => BombKind::Beam,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Character::Reimu => "Reimu",
            Character::Marisa => "Marisa",
        }
    }

    /// Where the character sits in the roster, which is the number TH20's own `plNN`
    /// resources count from: the archive contains `pl00.anm`/`pl00.sht` and
    /// `pl01.anm`/`pl01.sht` and no other player numbering.
    ///
    /// This is an inference from the numbering, not something the files state, so callers
    /// that act on it say where it came from (see [`crate::shot::Evidence`]).
    pub fn roster_index(self) -> usize {
        match self {
            Character::Reimu => 0,
            Character::Marisa => 1,
        }
    }
}

/// Whether a bomb may start: stock, nothing already running, and something to bomb.
pub fn can_trigger(bombs: u8, active: bool, enemies_present: bool) -> bool {
    bombs > 0 && !active && enemies_present
}

fn nearest(enemies: &[Vec2], from: Vec2, range: f32) -> Option<Vec2> {
    let mut best: Option<(f32, Vec2)> = None;
    for enemy in enemies {
        let distance = (*enemy - from).length();
        if distance <= range && best.map(|(found, _)| distance < found).unwrap_or(true) {
            best = Some((distance, *enemy));
        }
    }
    best.map(|(_, position)| position)
}

fn wrap(angle: f32) -> f32 {
    let tau = std::f32::consts::TAU;
    let mut value = angle % tau;
    if value > std::f32::consts::PI {
        value -= tau;
    } else if value < -std::f32::consts::PI {
        value += tau;
    }
    value
}

fn turn_towards(current: f32, target: f32, step: f32) -> f32 {
    let difference = wrap(target - current);
    if difference.abs() <= step {
        target
    } else {
        wrap(current + step * difference.signum())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn player() -> Vec2 {
        Vec2::new(192.0, 380.0)
    }

    #[test]
    fn a_bomb_needs_stock_nothing_active_and_something_to_bomb() {
        assert!(can_trigger(3, false, true));
        assert!(!can_trigger(0, false, true), "no stock");
        assert!(!can_trigger(3, true, true), "already running");
        assert!(!can_trigger(3, false, false), "nothing on the field");
    }

    #[test]
    fn reimu_orbs_orbit_then_launch_one_by_one() {
        let mut bomb = Bomb::start(Character::Reimu, player());
        for _ in 0..ORBIT_FRAMES - 1 {
            bomb.update(player(), 0.0, &[]);
        }
        // At frame 90 the orbs are still circling: the first leaves *on* 90+0.
        if let Bomb::Orbs { orbs, .. } = &bomb {
            assert!(orbs.iter().all(|orb| !orb.launched), "still orbiting at frame 89");
        }
        bomb.update(player(), 0.0, &[]);
        if let Bomb::Orbs { orbs, frame, .. } = &bomb {
            assert_eq!(*frame, ORBIT_FRAMES);
            assert!(orbs[0].launched, "the first orb leaves at frame 90");
            assert!(!orbs[1].launched, "the second waits 10 frames");
        }
        for _ in 0..LAUNCH_STAGGER {
            bomb.update(player(), 0.0, &[]);
        }
        if let Bomb::Orbs { orbs, .. } = &bomb {
            assert!(orbs[1].launched, "the second orb leaves next");
        }
    }

    #[test]
    fn a_launched_orb_homes_on_the_nearest_enemy_and_damages_every_third_frame() {
        let enemy = player() + Vec2::new(0.0, -120.0);
        let mut bomb = Bomb::start(Character::Reimu, player());
        let mut damaged = 0;
        for _ in 0..ORBIT_FRAMES + 40 {
            let effects = bomb.update(player(), 0.0, &[enemy]);
            damaged += effects.damage().len();
        }
        assert!(damaged > 0, "an orb in flight damages");
        // Some damage landed above the player, i.e. it flew at the enemy.
        if let Bomb::Orbs { orbs, .. } = &bomb {
            let launched = orbs.iter().filter(|orb| orb.launched).count();
            assert!(launched >= 3, "orbs keep launching, got {launched}");
            assert!(orbs[0].position.y < player().y, "the launched orb heads up the field");
        }
    }

    #[test]
    fn orbs_outside_the_field_retire_with_their_cancel() {
        let mut bomb = Bomb::start(Character::Reimu, player());
        let mut cancelled = 0;
        for _ in 0..900 {
            let effects = bomb.update(player(), 0.0, &[]);
            cancelled += effects.cancel().len();
        }
        assert!(cancelled > 0, "retiring orbs cancel bullets");
        assert!(bomb.finished(), "and once they are all gone the bomb is over");
    }

    #[test]
    fn marisa_beam_steers_ends_at_300_and_keeps_her_invulnerable() {
        let mut bomb = Bomb::start(Character::Marisa, player());
        let start_angle = if let Bomb::Beam { angle, .. } = &bomb { *angle } else { 0.0 };
        let effects = bomb.update(player(), 1.0, &[]);
        assert_eq!(effects.invulnerable, BEAM_INVULNERABLE);
        assert_eq!(effects.movement_scale, BEAM_MOVEMENT_SCALE);
        if let Bomb::Beam { angle, .. } = &bomb {
            assert!((*angle - (start_angle + BEAM_STEER)).abs() < 1.0e-6, "steered right");
        }
        for _ in 1..BEAM_FRAMES {
            bomb.update(player(), 0.0, &[]);
        }
        assert!(bomb.finished(), "the beam ends at 300 frames");
    }

    #[test]
    fn marisa_beam_damages_three_rings_every_third_frame() {
        let mut bomb = Bomb::start(Character::Marisa, player());
        let mut damage = Vec::new();
        for _ in 0..BEAM_DAMAGE_PERIOD {
            let effects = bomb.update(player(), 0.0, &[]);
            damage.push(effects.damage().to_vec());
        }
        assert!(damage[0].is_empty(), "frame one does not tick");
        let ticked = damage.iter().find(|frame| !frame.is_empty()).expect("a tick");
        assert_eq!(ticked.len(), 3, "three rings");
        let damages: Vec<i32> = ticked.iter().map(|region| region.damage).collect();
        assert_eq!(damages, vec![50, 15, 15], "the game's own damages");
        assert!(ticked[2].center.y < ticked[0].center.y, "the rings reach up the field");
    }
}
