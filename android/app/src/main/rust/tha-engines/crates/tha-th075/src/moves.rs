//! Frame data and geometry for every attack in Touhou 07.5.
//!
//! The original's move *list* is documented (all characters share A, B, 6A, 6B, 2A,
//! 2B, 8A, 8B, 22A, 22B, dash attacks, fA/fB/C with angled variants, plus personal
//! specials and two spell cards), and so is the close/far split where A and B are
//! melee at close range and projectiles at distance. The numbers below are this
//! engine's own: they are tuned for the same *feel* — 4-8 frame light normals,
//! 8-14 frame heavies, 20-30 frame spell activation — because the original's frames
//! are not public. TH075.md lists which parts are documented and which are tuned.
//!
//! Geometry convention: hitboxes are written facing **right**, in pixels relative to
//! the fighter's origin (feet centre, `+x` forward, `-y` up). Combat mirrors them for
//! a fighter facing left, so a move only has to be authored once.

use crate::characters::{CharacterId, CharacterProfile, ProjectileStyle};
use tha_core::math::Rect;

/// Identifies one attack.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum MoveId {
    // Ground melee normals.
    A,
    SixA,
    TwoA,
    B,
    SixB,
    TwoB,
    DashA,
    DashTwoA,
    DashB,
    DashTwoB,
    GuardCrushA,
    GuardCrushB,
    // Air melee normals.
    AirA,
    AirUpA,
    AirDownA,
    AirB,
    AirDownB,
    // Long-range projectiles (the "f" versions in the original's notation).
    FarA,
    FarSixA,
    FarTwoA,
    FarB,
    FarSixB,
    FarTwoB,
    FarAirA,
    FarAirUpA,
    FarAirDownA,
    FarAirB,
    FarAirDownB,
    FarC,
    FarSixC,
    FarTwoC,
    FarAirC,
    FarAirUpC,
    FarAirDownC,
    // Bomb and spells.
    Bomb,
    SpellFirst,
    SpellSecond,
    /// Character special, indexed into the profile's special table.
    Special(u8),
}

impl MoveId {
    /// Short label for the move list screen.
    pub fn label(self) -> &'static str {
        match self {
            MoveId::A => "A",
            MoveId::SixA => "6A",
            MoveId::TwoA => "2A",
            MoveId::B => "B",
            MoveId::SixB => "6B",
            MoveId::TwoB => "2B",
            MoveId::DashA => "66A",
            MoveId::DashTwoA => "662A",
            MoveId::DashB => "66B",
            MoveId::DashTwoB => "662B",
            MoveId::GuardCrushA => "22A",
            MoveId::GuardCrushB => "22B",
            MoveId::AirA => "j.A",
            MoveId::AirUpA => "j.8A",
            MoveId::AirDownA => "j.2A",
            MoveId::AirB => "j.B",
            MoveId::AirDownB => "j.2B",
            MoveId::FarA => "fA",
            MoveId::FarSixA => "6fA",
            MoveId::FarTwoA => "2fA",
            MoveId::FarB => "fB",
            MoveId::FarSixB => "6fB",
            MoveId::FarTwoB => "2fB",
            MoveId::FarAirA => "j.fA",
            MoveId::FarAirUpA => "j.8fA",
            MoveId::FarAirDownA => "j.2fA",
            MoveId::FarAirB => "j.fB",
            MoveId::FarAirDownB => "j.2fB",
            MoveId::FarC => "C",
            MoveId::FarSixC => "6C",
            MoveId::FarTwoC => "2C",
            MoveId::FarAirC => "j.C",
            MoveId::FarAirUpC => "j.8C",
            MoveId::FarAirDownC => "j.2C",
            MoveId::Bomb => "22C",
            MoveId::SpellFirst => "236D",
            MoveId::SpellSecond => "214D",
            MoveId::Special(_) => "SPECIAL",
        }
    }

    /// True for moves that spawn a projectile rather than a melee hitbox.
    pub fn is_projectile(self) -> bool {
        matches!(
            self,
            MoveId::FarA
                | MoveId::FarSixA
                | MoveId::FarTwoA
                | MoveId::FarB
                | MoveId::FarSixB
                | MoveId::FarTwoB
                | MoveId::FarAirA
                | MoveId::FarAirUpA
                | MoveId::FarAirDownA
                | MoveId::FarAirB
                | MoveId::FarAirDownB
                | MoveId::FarC
                | MoveId::FarSixC
                | MoveId::FarTwoC
                | MoveId::FarAirC
                | MoveId::FarAirUpC
                | MoveId::FarAirDownC
        )
    }

    /// True for the two spell-card activations.
    pub fn is_spell(self) -> bool {
        matches!(self, MoveId::SpellFirst | MoveId::SpellSecond)
    }
}

/// Which guard position blocks an attack correctly.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum GuardKind {
    /// Blocked by standing, crouching or air guard.
    Mid,
    /// Must be crouch-blocked.
    Low,
    /// Must be stand-blocked (jump attacks and overheads).
    Overhead,
    /// Cannot be blocked; only dodged or grazed.
    Unblockable,
}

/// What happens on a clean hit.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HitEffect {
    None,
    /// Knocks the target to the ground; they must wake up.
    Knockdown,
    /// Launches the target upward.
    Launch,
    /// Drags the target towards the attacker.
    Pull,
    /// Burns a large chunk of the target's spirit instead of damage.
    SpiritBreak,
}

/// Sound cue the renderer/audio layer plays for this move.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MoveSound {
    Swing,
    HeavySwing,
    Projectile,
    HeavyProjectile,
    Spell,
    Bomb,
}

/// A projectile spawned by a move.
#[derive(Clone, Copy, Debug)]
pub struct ProjectileSpec {
    pub style: ProjectileStyle,
    /// Speed in pixels per frame.
    pub speed: f32,
    /// Launch angle in degrees; 0 is horizontal forward, positive aims down.
    pub angle_deg: f32,
    pub radius: f32,
    pub lifetime: u32,
    /// How many projectiles the move fires.
    pub count: u8,
    /// Total spread across `count` projectiles, in degrees.
    pub spread_deg: f32,
    /// Homing strength in pixels per frame squared; 0 for straight shots.
    pub homing: f32,
    /// True when the projectile passes through and keeps hitting.
    pub pierce: bool,
    /// True when the projectile can be grazed by a dash.
    pub grazable: bool,
}

impl ProjectileSpec {
    pub fn straight(style: ProjectileStyle, speed: f32, radius: f32, damage_lifetime: u32) -> ProjectileSpec {
        ProjectileSpec {
            style,
            speed,
            angle_deg: 0.0,
            radius,
            lifetime: damage_lifetime,
            count: 1,
            spread_deg: 0.0,
            homing: 0.0,
            pierce: false,
            grazable: true,
        }
    }

    pub fn angled(mut self, degrees: f32) -> ProjectileSpec {
        self.angle_deg = degrees;
        self
    }

    pub fn spread(mut self, count: u8, degrees: f32) -> ProjectileSpec {
        self.count = count;
        self.spread_deg = degrees;
        self
    }

    pub fn homing(mut self, strength: f32) -> ProjectileSpec {
        self.homing = strength;
        self
    }

    pub fn piercing(mut self) -> ProjectileSpec {
        self.pierce = true;
        self
    }
}

/// One attack definition.
#[derive(Clone, Copy, Debug)]
pub struct MoveDef {
    pub id: MoveId,
    /// Frames before the hitbox or projectile appears.
    pub startup: u32,
    /// Frames the hitbox is live (or, for projectiles, the spawning window).
    pub active: u32,
    /// Frames of recovery. Cancel windows are the tail of this.
    pub recovery: u32,
    pub damage: i32,
    /// Damage dealt when the hit is blocked correctly.
    pub chip_damage: i32,
    pub hitstun: u32,
    pub blockstun: u32,
    pub knockback_x: f32,
    pub knockback_y: f32,
    /// Melee hitbox, relative to the fighter origin facing right. Ignored for
    /// projectile moves.
    pub hitbox: Rect,
    pub spirit_cost: f32,
    pub projectile: Option<ProjectileSpec>,
    pub guard_kind: GuardKind,
    pub effect: HitEffect,
    /// Spirit returned to the attacker when the hit lands.
    pub spirit_gain: f32,
    /// Moves this one may be cancelled into during its active frames.
    pub cancels: &'static [MoveId],
    pub sound: MoveSound,
    /// Frames of invulnerability from the start of the move.
    pub invuln: u32,
    /// Frames both fighters freeze when this move connects (hitstop).
    pub hitstop: u32,
}

impl MoveDef {
    pub fn total_frames(&self) -> u32 {
        self.startup + self.active + self.recovery
    }

    /// True on the frames the hitbox is live.
    pub fn is_active_frame(&self, frame: u32) -> bool {
        frame >= self.startup && frame < self.startup + self.active
    }

    /// True when the move can be cancelled into something else.
    pub fn is_cancel_window(&self, frame: u32) -> bool {
        frame >= self.startup && frame < self.startup + self.recovery
    }
}

fn melee(
    id: MoveId,
    startup: u32,
    active: u32,
    recovery: u32,
    damage: i32,
    hitbox: Rect,
    guard_kind: GuardKind,
    effect: HitEffect,
    sound: MoveSound,
) -> MoveDef {
    MoveDef {
        id,
        startup,
        active,
        recovery,
        damage,
        chip_damage: (damage / 12).max(20),
        hitstun: 14 + active * 2,
        blockstun: 10 + active,
        knockback_x: 1.5 + damage as f32 * 0.0012,
        knockback_y: 0.0,
        hitbox,
        spirit_cost: 0.0,
        projectile: None,
        guard_kind,
        effect,
        spirit_gain: 0.05,
        cancels: &[],
        sound,
        invuln: 0,
        hitstop: 4 + (damage / 400) as u32,
    }
}

fn projectile_move(
    id: MoveId,
    startup: u32,
    recovery: u32,
    damage: i32,
    spirit_cost: f32,
    spec: ProjectileSpec,
) -> MoveDef {
    MoveDef {
        id,
        startup,
        active: 1,
        recovery,
        damage,
        chip_damage: (damage / 6).max(30),
        hitstun: 16,
        blockstun: 12,
        knockback_x: 1.0,
        knockback_y: 0.0,
        hitbox: Rect::new(0.0, 0.0, 0.0, 0.0),
        spirit_cost,
        projectile: Some(spec),
        guard_kind: GuardKind::Mid,
        effect: HitEffect::None,
        spirit_gain: 0.02,
        cancels: &[],
        sound: MoveSound::Projectile,
        invuln: 0,
        hitstop: 3,
    }
}

/// Whether a character has the 6fA projectile variant. The wiki lists Reimu, Sakuya,
/// Remilia, Suika and Meiling; everyone else's 6+fA is their ordinary fA.
pub fn has_six_fa(character: CharacterId) -> bool {
    matches!(
        character,
        CharacterId::Reimu | CharacterId::Sakuya | CharacterId::Remilia | CharacterId::Suika | CharacterId::Meiling
    )
}

/// 6fB is Marisa, Sakuya, Alice and Patchouli.
pub fn has_six_fb(character: CharacterId) -> bool {
    matches!(
        character,
        CharacterId::Marisa | CharacterId::Sakuya | CharacterId::Alice | CharacterId::Patchouli
    )
}

/// Downward air projectile variants (82fA): Reimu, Sakuya, Alice, Remilia, Yukari, Suika.
pub fn has_air_down_fa(character: CharacterId) -> bool {
    matches!(
        character,
        CharacterId::Reimu
            | CharacterId::Sakuya
            | CharacterId::Alice
            | CharacterId::Remilia
            | CharacterId::Yukari
            | CharacterId::Suika
    )
}

/// Downward air projectile variants (82fB): Marisa, Sakuya, Patchouli, Remilia.
pub fn has_air_down_fb(character: CharacterId) -> bool {
    matches!(
        character,
        CharacterId::Marisa | CharacterId::Sakuya | CharacterId::Patchouli | CharacterId::Remilia
    )
}

/// Downward air C variants: Reimu, Marisa, Sakuya, Alice, Remilia, Yukari.
pub fn has_air_down_c(character: CharacterId) -> bool {
    matches!(
        character,
        CharacterId::Reimu
            | CharacterId::Marisa
            | CharacterId::Sakuya
            | CharacterId::Alice
            | CharacterId::Remilia
            | CharacterId::Yukari
    )
}

/// 6C exists for everyone except Youmu and Meiling.
pub fn has_six_c(character: CharacterId) -> bool {
    !matches!(character, CharacterId::Youmu | CharacterId::Meiling)
}

/// 86/C upwards air variants: Patchouli and Suika.
pub fn has_air_up_c(character: CharacterId) -> bool {
    matches!(character, CharacterId::Patchouli | CharacterId::Suika)
}

/// Meiling's 8A aims upward (86fA).
pub fn has_air_up_fa(character: CharacterId) -> bool {
    matches!(character, CharacterId::Meiling)
}

/// Builds the definition for `id` for `character`.
///
/// Returns `None` for a move the character does not have (for example 6fB for Youmu),
/// which is how the input layer falls back to the plain variant.
pub fn move_def(character: CharacterId, id: MoveId) -> Option<MoveDef> {
    let profile = character.profile();
    let speed = profile.melee_speed;
    let scale = |frames: u32| -> u32 {
        let scaled = (frames as f32 / speed).round() as u32;
        scaled.max(2)
    };
    let power = |damage: i32| -> i32 { (damage as f32 * profile.melee_power).round() as i32 };

    let def = match id {
        // ── Ground normals ──────────────────────────────────────────────────
        MoveId::A => {
            let mut def = melee(
                id,
                scale(4),
                3,
                scale(8),
                power(400),
                Rect::from_center(30.0, -58.0, 46.0, 30.0),
                GuardKind::Mid,
                HitEffect::None,
                MoveSound::Swing,
            );
            def.cancels = &[MoveId::A, MoveId::SixA, MoveId::B, MoveId::SixB, MoveId::FarC];
            def
        }
        MoveId::SixA => melee(
            id,
            scale(7),
            4,
            scale(12),
            power(600),
            Rect::from_center(36.0, -56.0, 56.0, 30.0),
            GuardKind::Mid,
            HitEffect::None,
            MoveSound::Swing,
        ),
        MoveId::TwoA => melee(
            id,
            scale(5),
            3,
            scale(9),
            power(350),
            Rect::from_center(28.0, -24.0, 44.0, 24.0),
            GuardKind::Low,
            HitEffect::None,
            MoveSound::Swing,
        ),
        MoveId::B => melee(
            id,
            scale(8),
            4,
            scale(14),
            power(900),
            Rect::from_center(34.0, -62.0, 58.0, 36.0),
            GuardKind::Mid,
            HitEffect::None,
            MoveSound::HeavySwing,
        ),
        MoveId::SixB => melee(
            id,
            scale(11),
            5,
            scale(16),
            power(1100),
            Rect::from_center(42.0, -58.0, 70.0, 36.0),
            GuardKind::Mid,
            HitEffect::Knockdown,
            MoveSound::HeavySwing,
        ),
        MoveId::TwoB => melee(
            id,
            scale(9),
            4,
            scale(15),
            power(800),
            Rect::from_center(32.0, -20.0, 56.0, 26.0),
            GuardKind::Low,
            HitEffect::None,
            MoveSound::HeavySwing,
        ),
        // Dash attacks graze projectiles and travel with the dash.
        MoveId::DashA => {
            let mut def = melee(
                id,
                scale(6),
                5,
                scale(12),
                power(700),
                Rect::from_center(38.0, -56.0, 56.0, 34.0),
                GuardKind::Mid,
                HitEffect::None,
                MoveSound::Swing,
            );
            def.cancels = &[MoveId::B, MoveId::TwoB, MoveId::FarC];
            def
        }
        MoveId::DashTwoA => melee(
            id,
            scale(7),
            4,
            scale(13),
            power(650),
            Rect::from_center(34.0, -24.0, 52.0, 26.0),
            GuardKind::Low,
            HitEffect::None,
            MoveSound::Swing,
        ),
        MoveId::DashB => melee(
            id,
            scale(10),
            5,
            scale(16),
            power(1000),
            Rect::from_center(40.0, -60.0, 62.0, 38.0),
            GuardKind::Mid,
            HitEffect::Knockdown,
            MoveSound::HeavySwing,
        ),
        MoveId::DashTwoB => melee(
            id,
            scale(11),
            4,
            scale(17),
            power(950),
            Rect::from_center(36.0, -22.0, 58.0, 28.0),
            GuardKind::Low,
            HitEffect::Knockdown,
            MoveSound::HeavySwing,
        ),
        // Guard crush: the strongest normals, and blocking them wrong empties spirit.
        MoveId::GuardCrushA => {
            let mut def = melee(
                id,
                scale(14),
                5,
                scale(22),
                power(1300),
                Rect::from_center(36.0, -60.0, 60.0, 44.0),
                GuardKind::Overhead,
                HitEffect::Knockdown,
                MoveSound::HeavySwing,
            );
            def.effect = HitEffect::SpiritBreak;
            def
        }
        MoveId::GuardCrushB => {
            let mut def = melee(
                id,
                scale(16),
                6,
                scale(24),
                power(1500),
                Rect::from_center(34.0, -22.0, 58.0, 30.0),
                GuardKind::Low,
                HitEffect::Knockdown,
                MoveSound::HeavySwing,
            );
            def.effect = HitEffect::SpiritBreak;
            def
        }
        // ── Air normals ─────────────────────────────────────────────────────
        MoveId::AirA => melee(
            id,
            scale(5),
            4,
            scale(10),
            power(450),
            Rect::from_center(30.0, -52.0, 46.0, 32.0),
            GuardKind::Overhead,
            HitEffect::None,
            MoveSound::Swing,
        ),
        MoveId::AirUpA => melee(
            id,
            scale(6),
            4,
            scale(12),
            power(500),
            Rect::from_center(16.0, -84.0, 40.0, 32.0),
            GuardKind::Overhead,
            HitEffect::None,
            MoveSound::Swing,
        ),
        MoveId::AirDownA => melee(
            id,
            scale(6),
            4,
            scale(12),
            power(500),
            Rect::from_center(22.0, -18.0, 44.0, 30.0),
            GuardKind::Overhead,
            HitEffect::None,
            MoveSound::Swing,
        ),
        MoveId::AirB => melee(
            id,
            scale(9),
            5,
            scale(14),
            power(950),
            Rect::from_center(34.0, -50.0, 58.0, 38.0),
            GuardKind::Overhead,
            HitEffect::None,
            MoveSound::HeavySwing,
        ),
        MoveId::AirDownB => melee(
            id,
            scale(9),
            5,
            scale(15),
            power(900),
            Rect::from_center(24.0, -16.0, 52.0, 32.0),
            GuardKind::Overhead,
            HitEffect::Knockdown,
            MoveSound::HeavySwing,
        ),
        // ── Projectiles ─────────────────────────────────────────────────────
        MoveId::FarA => projectile_move(
            id,
            scale(9),
            scale(12),
            320,
            0.04,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed, 7.0, 70),
        ),
        MoveId::FarSixA if has_six_fa(character) => projectile_move(
            id,
            scale(9),
            scale(12),
            320,
            0.04,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed, 7.0, 70).angled(-22.0),
        ),
        MoveId::FarTwoA => projectile_move(
            id,
            scale(9),
            scale(12),
            360,
            0.05,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed, 7.0, 70).angled(18.0),
        ),
        MoveId::FarB => projectile_move(
            id,
            scale(13),
            scale(16),
            620,
            0.07,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed * 0.9, 10.0, 80),
        ),
        MoveId::FarSixB if has_six_fb(character) => projectile_move(
            id,
            scale(13),
            scale(16),
            620,
            0.07,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed * 0.9, 10.0, 80)
                .angled(-26.0)
                .spread(2, 8.0),
        ),
        MoveId::FarTwoB => projectile_move(
            id,
            scale(13),
            scale(16),
            680,
            0.08,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed * 0.8, 12.0, 80).angled(24.0),
        ),
        MoveId::FarAirA => projectile_move(
            id,
            scale(8),
            scale(12),
            320,
            0.04,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed, 7.0, 60).angled(12.0),
        ),
        MoveId::FarAirUpA if has_air_up_fa(character) => projectile_move(
            id,
            scale(8),
            scale(12),
            340,
            0.04,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed, 7.0, 60).angled(-38.0),
        ),
        MoveId::FarAirDownA if has_air_down_fa(character) => projectile_move(
            id,
            scale(8),
            scale(12),
            340,
            0.04,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed, 7.0, 60).angled(48.0),
        ),
        MoveId::FarAirB => projectile_move(
            id,
            scale(12),
            scale(14),
            600,
            0.07,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed * 0.9, 10.0, 70).angled(10.0),
        ),
        MoveId::FarAirDownB if has_air_down_fb(character) => projectile_move(
            id,
            scale(12),
            scale(14),
            600,
            0.07,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed * 0.8, 11.0, 70).angled(52.0),
        ),
        MoveId::FarC => projectile_move(
            id,
            scale(15),
            scale(20),
            900,
            0.10,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed * 0.85, 12.0, 100).spread(3, 16.0),
        ),
        MoveId::FarSixC if has_six_c(character) => projectile_move(
            id,
            scale(15),
            scale(20),
            900,
            0.10,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed * 0.85, 12.0, 100)
                .angled(-20.0)
                .spread(3, 14.0),
        ),
        MoveId::FarTwoC => projectile_move(
            id,
            scale(15),
            scale(20),
            940,
            0.11,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed * 0.8, 13.0, 100)
                .angled(22.0)
                .spread(2, 18.0),
        ),
        MoveId::FarAirC => projectile_move(
            id,
            scale(13),
            scale(18),
            880,
            0.10,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed * 0.85, 12.0, 90)
                .angled(14.0)
                .spread(3, 16.0),
        ),
        MoveId::FarAirUpC if has_air_up_c(character) => projectile_move(
            id,
            scale(13),
            scale(18),
            900,
            0.10,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed * 0.8, 12.0, 90).angled(-34.0),
        ),
        MoveId::FarAirDownC if has_air_down_c(character) => projectile_move(
            id,
            scale(13),
            scale(18),
            900,
            0.10,
            ProjectileSpec::straight(profile.projectile, profile.projectile_speed * 0.8, 12.0, 90).angled(46.0),
        ),
        // ── Bomb: invulnerable, close range, knocks back ─────────────────────
        MoveId::Bomb => {
            let mut def = melee(
                id,
                scale(6),
                6,
                scale(26),
                1100,
                Rect::from_center(44.0, -50.0, 96.0, 70.0),
                GuardKind::Unblockable,
                HitEffect::Knockdown,
                MoveSound::Bomb,
            );
            def.invuln = scale(30);
            def.spirit_cost = 0.0;
            def.hitstop = 8;
            def.cancels = &[];
            def
        }
        // ── Spells ──────────────────────────────────────────────────────────
        MoveId::SpellFirst | MoveId::SpellSecond => {
            let index = if id == MoveId::SpellFirst { 0 } else { 1 };
            let spell = profile.spells[index];
            let mut def = melee(
                id,
                // Declaring takes about a second in the original; the *use* is faster
                // and mostly invulnerable.
                16,
                8,
                24,
                spell.damage,
                Rect::from_center(70.0, -50.0, 150.0, 150.0),
                GuardKind::Unblockable,
                HitEffect::Knockdown,
                MoveSound::Spell,
            );
            def.invuln = 44;
            def.spirit_cost = spell.spirit_cost;
            def.hitstop = 10;
            def
        }
        // ── Character specials ──────────────────────────────────────────────
        MoveId::Special(index) => {
            let slot = (index as usize).min(profile.specials.len() - 1);
            let special = profile.specials[slot];
            let mut def = melee(
                id,
                (special.startup as f32 / speed).round().max(2.0) as u32,
                special.active,
                special.recovery,
                special.damage,
                Rect::from_center(46.0, -56.0, 84.0, 44.0),
                GuardKind::Mid,
                HitEffect::None,
                MoveSound::HeavySwing,
            );
            def.spirit_cost = special.spirit_cost;
            def.invuln = if special.kind == crate::characters::SpecialKind::RisingStrike {
                special.startup.max(3)
            } else {
                0
            };
            // Specially named moves that rely on projectiles get one.
            if matches!(
                special.kind,
                crate::characters::SpecialKind::ProjectileBarrage
                    | crate::characters::SpecialKind::BatSwarm
                    | crate::characters::SpecialKind::ButterflyField
                    | crate::characters::SpecialKind::BoundaryWarp
            ) {
                def.projectile = Some(
                    ProjectileSpec::straight(profile.projectile, profile.projectile_speed * 0.95, 11.0, 90)
                        .spread(3, 22.0),
                );
            }
            def
        }
        // Variants this character does not have.
        _ => return None,
    };
    Some(def)
}

/// The move a character's special index uses, for the move list screen.
pub fn special_move_id(index: u8) -> MoveId {
    MoveId::Special(index)
}

/// Every move a character can perform, in move-list order.
pub fn move_list(character: CharacterId) -> Vec<MoveId> {
    let mut list = vec![
        MoveId::A,
        MoveId::SixA,
        MoveId::TwoA,
        MoveId::B,
        MoveId::SixB,
        MoveId::TwoB,
        MoveId::DashA,
        MoveId::DashTwoA,
        MoveId::DashB,
        MoveId::DashTwoB,
        MoveId::GuardCrushA,
        MoveId::GuardCrushB,
        MoveId::AirA,
        MoveId::AirUpA,
        MoveId::AirDownA,
        MoveId::AirB,
        MoveId::AirDownB,
        MoveId::FarA,
        MoveId::FarTwoA,
        MoveId::FarB,
        MoveId::FarTwoB,
        MoveId::FarAirA,
        MoveId::FarAirB,
        MoveId::FarC,
        MoveId::FarTwoC,
        MoveId::FarAirC,
        MoveId::Bomb,
    ];
    if has_six_fa(character) {
        list.push(MoveId::FarSixA);
    }
    if has_six_fb(character) {
        list.push(MoveId::FarSixB);
    }
    if has_six_c(character) {
        list.push(MoveId::FarSixC);
    }
    if has_air_down_fa(character) {
        list.push(MoveId::FarAirDownA);
    }
    if has_air_down_fb(character) {
        list.push(MoveId::FarAirDownB);
    }
    if has_air_down_c(character) {
        list.push(MoveId::FarAirDownC);
    }
    if has_air_up_c(character) {
        list.push(MoveId::FarAirUpC);
    }
    for index in 0..3u8 {
        list.push(MoveId::Special(index));
    }
    list.push(MoveId::SpellFirst);
    list.push(MoveId::SpellSecond);
    list
}

/// Convenience accessor used by the HUD and tests.
pub fn profile_of(character: CharacterId) -> &'static CharacterProfile {
    character.profile()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::characters::ROSTER;

    #[test]
    fn every_character_has_the_documented_normal_list() {
        let required = [
            MoveId::A,
            MoveId::SixA,
            MoveId::TwoA,
            MoveId::B,
            MoveId::SixB,
            MoveId::TwoB,
            MoveId::AirA,
            MoveId::AirB,
            MoveId::FarA,
            MoveId::FarB,
            MoveId::FarC,
            MoveId::GuardCrushA,
            MoveId::GuardCrushB,
            MoveId::Bomb,
        ];
        for character in ROSTER {
            for id in required {
                assert!(
                    move_def(character, id).is_some(),
                    "{} is missing {:#?}",
                    character.name(),
                    id
                );
            }
        }
    }

    #[test]
    fn frame_data_is_sane_for_every_move() {
        for character in ROSTER {
            for id in move_list(character) {
                let def = move_def(character, id)
                    .unwrap_or_else(|| panic!("{} has no {:#?}", character.name(), id));
                assert!(def.startup > 0, "{:?} has no startup", id);
                assert!(def.active > 0, "{:?} has no active frames", id);
                assert!(def.damage > 0, "{:?} deals no damage", id);
                assert!(
                    def.total_frames() < 90,
                    "{:?} takes {} frames",
                    id,
                    def.total_frames()
                );
                assert!(def.hitstun > def.blockstun);
                assert!(def.chip_damage < def.damage);
                if def.projectile.is_none() && !id.is_projectile() {
                    assert!(
                        def.hitbox.w > 0.0 && def.hitbox.h > 0.0,
                        "{:?} has an empty hitbox",
                        id
                    );
                }
            }
        }
    }

    #[test]
    fn active_window_is_inside_the_move() {
        let def = move_def(CharacterId::Reimu, MoveId::A).unwrap();
        assert!(!def.is_active_frame(0));
        assert!(def.is_active_frame(def.startup));
        assert!(def.is_active_frame(def.startup + def.active - 1));
        assert!(!def.is_active_frame(def.startup + def.active));
    }

    #[test]
    fn cancel_windows_admit_the_listed_followups() {
        let def = move_def(CharacterId::Marisa, MoveId::A).unwrap();
        assert!(def.cancels.contains(&MoveId::B));
        assert!(def.is_cancel_window(def.startup));
    }

    #[test]
    fn fast_characters_start_attacks_sooner() {
        let slow = move_def(CharacterId::Patchouli, MoveId::B).unwrap();
        let fast = move_def(CharacterId::Remilia, MoveId::B).unwrap();
        assert!(
            fast.startup <= slow.startup,
            "Remilia {} vs Patchouli {}",
            fast.startup,
            slow.startup
        );
        assert!(move_def(CharacterId::Patchouli, MoveId::B).unwrap().damage
            >= move_def(CharacterId::Remilia, MoveId::B).unwrap().damage);
    }

    #[test]
    fn unavailable_variants_return_none() {
        assert!(move_def(CharacterId::Youmu, MoveId::FarSixB).is_none());
        assert!(move_def(CharacterId::Youmu, MoveId::FarSixC).is_none());
        assert!(move_def(CharacterId::Reimu, MoveId::FarSixA).is_some());
        assert!(move_def(CharacterId::Marisa, MoveId::FarSixB).is_some());
        assert!(move_def(CharacterId::Reimu, MoveId::FarAirDownA).is_some());
        assert!(move_def(CharacterId::Youmu, MoveId::FarAirDownA).is_none());
    }

    #[test]
    fn guard_crush_empties_spirit_and_is_position_specific() {
        let overhead = move_def(CharacterId::Meiling, MoveId::GuardCrushA).unwrap();
        let low = move_def(CharacterId::Meiling, MoveId::GuardCrushB).unwrap();
        assert_eq!(overhead.guard_kind, GuardKind::Overhead);
        assert_eq!(low.guard_kind, GuardKind::Low);
        assert_eq!(overhead.effect, HitEffect::SpiritBreak);
        assert_eq!(low.effect, HitEffect::SpiritBreak);
    }

    #[test]
    fn specs_of_special_moves_follow_the_profile() {
        for character in ROSTER {
            let profile = character.profile();
            for index in 0..3u8 {
                let def = move_def(character, MoveId::Special(index)).unwrap();
                let special = profile.specials[index as usize];
                assert!((def.spirit_cost - special.spirit_cost).abs() < 1.0e-6);
                assert_eq!(def.damage, special.damage);
            }
        }
    }

    #[test]
    fn spell_moves_are_invulnerable_and_cost_spirit() {
        for character in ROSTER {
            for id in [MoveId::SpellFirst, MoveId::SpellSecond] {
                let def = move_def(character, id).unwrap();
                assert!(def.invuln > 0);
                assert!(def.spirit_cost > 0.0);
                assert_eq!(def.guard_kind, GuardKind::Unblockable);
            }
        }
    }

    #[test]
    fn projectile_moves_declare_a_projectile_spec() {
        for character in ROSTER {
            let def = move_def(character, MoveId::FarC).unwrap();
            let spec = def.projectile.expect("C should fire a projectile");
            assert!((spec.count as u32) >= 1);
            assert!(spec.speed > 0.0);
            assert!(spec.radius > 0.0);
            assert!(spec.grazable);
        }
    }

    #[test]
    fn move_list_has_no_duplicates() {
        for character in ROSTER {
            let list = move_list(character);
            let mut seen = Vec::new();
            for id in &list {
                assert!(!seen.contains(id), "{} lists {:#?} twice", character.name(), id);
                seen.push(*id);
            }
        }
    }

    #[test]
    fn move_labels_are_unique_enough_for_the_move_list() {
        assert_eq!(MoveId::SixA.label(), "6A");
        assert_eq!(MoveId::GuardCrushB.label(), "22B");
        assert!(MoveId::FarSixC.is_projectile());
        assert!(!MoveId::B.is_projectile());
        assert!(MoveId::SpellFirst.is_spell());
    }
}
