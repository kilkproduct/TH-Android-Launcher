//! One player's lane: the player, the enemies, the bullets, the spirits and the phase
//! progression.
//!
//! A versus match in *Unfinished Dream of All Living Ghost* is two of these running at
//! the same time, with the attacks one side charges up being sent across. The rules the
//! engine implements are the documented ones (see `docs/engines/TH19.md`):
//!
//! * the shot is automatic while the shot button is held; holding it builds a charge
//!   that releases at L1, L2, L3 or L4 depending on how long it was held;
//! * L1 and L2 land on the shooter's own field, L3 and L4 are sent to the opponent as
//!   well — the mechanic the whole versus mode is built around;
//! * the four-segment gauge pays for spirits and for surviving hits; grazing fills it;
//! * spirits (wolf, otter, eagle) attack on their own, and a kill made by a spirit
//!   spawns an EX attack at the opponent;
//! * chains reward killing quickly; a chain of five or more releases a bonus attack;
//! * a story run is a sequence of phases. The last phase is the boss; phases freeze
//!   while a boss is alive, and the run is cleared by finishing the last one.

use crate::characters::{AbilityCard, CharacterId, SpiritType};
use crate::routes::{self, Route};
use crate::taming::{TameLedger, WildSpirit, MAX_WILD, OWNED_LIFE, SPAWN_INTERVAL};
use tha_core::input::{button, InputState};
use tha_core::math::Vec2;
use tha_core::rng::Rng;

/// Lane size in pixels. Both players see a lane of this size, side by side.
pub const LANE_WIDTH: f32 = 384.0;
pub const LANE_HEIGHT: f32 = 448.0;
/// The player's movement box: the classic shooter play area.
pub const FIELD_LEFT: f32 = 16.0;
pub const FIELD_RIGHT: f32 = LANE_WIDTH - 16.0;
pub const FIELD_TOP: f32 = 20.0;
pub const FIELD_BOTTOM: f32 = LANE_HEIGHT - 24.0;
/// Player collision radius when focused (the visible hitbox).
pub const HITBOX_RADIUS: f32 = 3.0;
/// Gauge segments.
pub const GAUGE_MAX: f32 = 4.0;
/// Frames of invulnerability after a hit.
pub const RESPAWN_FRAMES: u32 = 90;
/// Charge thresholds, in frames held, for releasing at L1..L4.
pub const CHARGE_L1: u32 = 18;
pub const CHARGE_L2: u32 = 42;
pub const CHARGE_L3: u32 = 72;
pub const CHARGE_L4: u32 = 108;
/// Frames after letting go of the charge during which the shot stays silent. The game
/// stops the shot while the aura is out and needs a moment before it resumes; how long
/// that moment lasts is this engine's choice.
pub const CHARGE_RECOVERY: u32 = 8;
/// Where the attack gauge starts. The game begins a run with a single charge and the
/// maximum grows as spirit power items are collected, so this is not 4.
pub const GAUGE_START: f32 = 1.0;
/// How much one point of gauge gain raises the gauge's maximum. Smaller than the gain
/// itself: the bar fills faster than its ceiling climbs, which is what makes a long run
/// feel like it is building towards something.
pub const GAUGE_GROWTH: f32 = 0.5;
/// What each charge phase costs in gauge segments. Phase 1 is free — the game says so —
/// and the three above it each spend more.
pub const CHARGE_COST: [f32; 4] = [0.0, 1.0, 2.0, 3.0];
/// The highest level an EX attack or a sent boss reaches.
pub const MAX_SENT_LEVEL: u8 = 8;
/// Spirit power items a lane can hold at once.
pub const MAX_ITEMS: usize = 128;
/// Bullets a lane can hold at once.
pub const MAX_BULLETS: usize = 320;
/// Kills needed to advance a non-boss phase.
pub const KILLS_PER_PHASE: u32 = 18;
/// Number of phases in a story run; the last one is a boss.
pub const PHASES: u8 = 4;
/// Frames a chain survives without a kill.
pub const CHAIN_WINDOW: u32 = 78;
/// Chain length that releases a bonus attack.
pub const CHAIN_BONUS: u32 = 5;

/// Bullet shapes, which only affect drawing and a couple of behaviours.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum BulletKind {
    /// Round pellet.
    Pellet,
    /// Elongated shot.
    Rice,
    /// Large slow orb.
    Orb,
    /// Fast laser segment.
    Laser,
    /// A spirit's own projectile.
    SpiritShot,
}

/// One bullet on the lane.
#[derive(Clone, Copy, Debug)]
pub struct Bullet {
    pub position: Vec2,
    pub velocity: Vec2,
    pub radius: f32,
    pub damage: i32,
    pub kind: BulletKind,
    pub color: u32,
    /// Frames left before it leaves on its own.
    pub life: u32,
    /// Grazing this bullet fills the gauge.
    pub grazable: bool,
    /// The player it came from, for sent attacks (`None` for stage enemies).
    pub source: Option<usize>,
    /// True for bullets the *other* player sent: these can be cancelled.
    pub sent: bool,
    /// True for anything that can hurt this lane's player. The player's own shots are
    /// not hostile, which is what keeps them from grazing their owner.
    pub hostile: bool,
    /// True once the aura has caught this bullet and let a spirit power item out of it.
    pub caught: bool,
}

/// The exorcism aura: the field the charge button deploys around the player.
///
/// Bullets inside it slow down and give up a spirit power item the first time they are
/// caught, and a wild spirit inside it is *quelled* — it stops where it is and takes
/// double damage, which is how the game makes spirits huntable.
#[derive(Clone, Copy, Debug)]
pub struct Aura {
    pub position: Vec2,
    pub radius_x: f32,
    pub radius_y: f32,
}

impl Aura {
    /// True for a point inside the ellipse.
    pub fn contains(self, point: Vec2) -> bool {
        let dx = (point.x - self.position.x) / self.radius_x.max(1.0);
        let dy = (point.y - self.position.y) / self.radius_y.max(1.0);
        dx * dx + dy * dy <= 1.0
    }
}

/// How large a character's aura is, from the spirit that character commands. The game
/// gives every character a differently shaped aura; the sizes are this engine's reading
/// of "a wide one", "a tall one", so a wolf's is narrow and long, an otter's round and an
/// eagle's broad.
pub fn aura_shape(kind: crate::characters::SpiritType) -> (f32, f32) {
    use crate::characters::SpiritType;
    match kind {
        SpiritType::Wolf => (36.0, 64.0),
        SpiritType::Otter => (64.0, 46.0),
        SpiritType::Eagle => (72.0, 42.0),
    }
}

/// A bullet inside the aura moves this much of its speed: the game slows bullets caught
/// in the field down.
pub const AURA_SLOW: f32 = 0.45;

impl Bullet {
    pub fn new(position: Vec2, velocity: Vec2, damage: i32) -> Bullet {
        Bullet {
            position,
            velocity,
            radius: 5.0,
            damage,
            kind: BulletKind::Pellet,
            color: crate::ui::WHITE,
            life: 600,
            grazable: true,
            source: None,
            sent: false,
            hostile: false,
            caught: false,
        }
    }

    /// Marks the bullet as belonging to the other side of the fight.
    pub fn hostile(mut self) -> Bullet {
        self.hostile = true;
        self
    }

    pub fn with_radius(mut self, radius: f32) -> Bullet {
        self.radius = radius;
        self
    }

    pub fn with_kind(mut self, kind: BulletKind) -> Bullet {
        self.kind = kind;
        self
    }

    pub fn with_color(mut self, color: u32) -> Bullet {
        self.color = color;
        self
    }

    pub fn sent_by(mut self, player: usize) -> Bullet {
        self.source = Some(player);
        self.sent = true;
        self
    }
}

/// An enemy drifting down the lane.
#[derive(Clone, Copy, Debug)]
pub struct Enemy {
    pub position: Vec2,
    pub velocity: Vec2,
    pub health: i32,
    pub radius: f32,
    pub color: u32,
    /// Frames until it fires; zero means it does not.
    pub fire_timer: u32,
    /// Frames between volleys.
    pub fire_rate: u32,
    /// Score awarded on death.
    pub score: i32,
    /// True for the phase boss.
    pub boss: bool,
    /// Set when the enemy was killed by a spirit, which spawns an EX attack.
    pub killed_by_spirit: bool,
}

/// One of the spirits a player summons.
#[derive(Clone, Copy, Debug)]
pub struct Spirit {
    pub position: Vec2,
    pub velocity: Vec2,
    pub kind: SpiritType,
    pub life: u32,
    /// Frames between its own shots.
    pub fire_timer: u32,
    /// True for a spirit tamed on the field rather than summoned with the gauge. A tamed
    /// one fights for far longer and does more damage at a higher taming level.
    pub tamed: bool,
}

/// A collectable dropped by a kill.
#[derive(Clone, Copy, Debug)]
pub struct Item {
    pub position: Vec2,
    pub velocity: Vec2,
    pub kind: ItemKind,
    pub life: u32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ItemKind {
    /// Adds score.
    Point,
    /// Refills part of the gauge.
    Gauge,
}

/// What the lane asks of the match after a frame.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LaneEvent {
    /// A charged attack at this level should be mirrored to the opponent.
    SendAttack { level: u8, count: u8, damage: i32 },
    /// An EX attack spawned by a spirit kill.
    SendEx { damage: i32 },
    /// A chain bonus.
    SendBonus { damage: i32 },
    /// A bomb was used; the opponent sees a burst.
    SendBomb { damage: i32 },
    /// A phase-4 release: a boss, sent to the opponent's field at this strength.
    SendBoss { level: u8 },
    /// The player was hit.
    PlayerHit { from_opponent: bool },
    /// The phase advanced (or a boss appeared / died).
    PhaseChanged { phase: u8, boss: bool },
    /// The boss of the final phase died: the run is cleared.
    Cleared,
    /// The player ran out of lives.
    GameOver,
}

/// Which input buttons a lane reads.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct LaneInput {
    /// Shot (Z).
    pub shot: bool,
    /// Charge (X): held, it builds the charge and deploys the aura; released, it fires.
    pub charge: bool,
    /// Focus / slow (Shift).
    pub focus: bool,
    /// Bomb / spirit attack (C).
    pub spirit: bool,
    /// Movement.
    pub up: bool,
    pub down: bool,
    pub left: bool,
    pub right: bool,
}

impl LaneInput {
    pub fn from_state(state: &InputState) -> LaneInput {
        LaneInput {
            shot: state.held(button::A),
            charge: state.held(button::B),
            focus: state.held(button::FOCUS),
            spirit: state.pressed(button::C),
            up: state.held(button::UP),
            down: state.held(button::DOWN),
            left: state.held(button::LEFT),
            right: state.held(button::RIGHT),
        }
    }

    /// Packs the lane's buttons into the mask the network sends.
    pub fn to_mask(self) -> u32 {
        let mut mask = 0;
        if self.shot {
            mask |= button::A;
        }
        if self.charge {
            mask |= button::B;
        }
        if self.focus {
            mask |= button::FOCUS;
        }
        if self.spirit {
            mask |= button::C;
        }
        if self.up {
            mask |= button::UP;
        }
        if self.down {
            mask |= button::DOWN;
        }
        if self.left {
            mask |= button::LEFT;
        }
        if self.right {
            mask |= button::RIGHT;
        }
        mask
    }

    /// Unpacks the mask the peer sent.
    pub fn from_mask(mask: u32) -> LaneInput {
        LaneInput {
            shot: mask & button::A != 0,
            charge: mask & button::B != 0,
            focus: mask & button::FOCUS != 0,
            spirit: mask & button::C != 0,
            up: mask & button::UP != 0,
            down: mask & button::DOWN != 0,
            left: mask & button::LEFT != 0,
            right: mask & button::RIGHT != 0,
        }
    }

    pub fn idle() -> LaneInput {
        LaneInput {
            shot: false,
            charge: false,
            focus: false,
            spirit: false,
            up: false,
            down: false,
            left: false,
            right: false,
        }
    }
}

/// The player's state in one lane.
#[derive(Clone, Copy, Debug)]
pub struct Player {
    pub character: CharacterId,
    pub card: AbilityCard,
    pub position: Vec2,
    pub lives: u8,
    /// 0..=gauge_max.
    pub gauge: f32,
    /// The gauge's ceiling: how far it can be filled, and so how high a charge can go.
    /// It grows with the spirit power items the player collects.
    pub gauge_max: f32,
    /// How strong the EX attack this player sends is, 1..=MAX_SENT_LEVEL. Each one sent
    /// raises it, as the game's does.
    pub ex_level: u8,
    /// The same for the boss a phase-4 release sends.
    pub boss_level: u8,
    /// Frames the shot button has been held, for the charge.
    pub charge_frames: u32,
    /// Frames until the next main shot.
    pub shot_timer: u32,
    /// Invulnerability frames left.
    pub invulnerable: u32,
    /// True while the focus button is held: slower, tighter, smaller hitbox drawn.
    pub focused: bool,
    /// Frames the shot stays silent after a charge was released.
    pub charge_recovery: u32,
    /// Frames of spirit cooldown, so one press cannot summon an army.
    pub spirit_cooldown: u32,
    pub graze: u32,
    pub hit_count: u32,
}

impl Player {
    pub fn new(character: CharacterId, card: AbilityCard) -> Player {
        Player {
            character,
            card,
            position: Vec2::new(LANE_WIDTH * 0.5, FIELD_BOTTOM - 12.0),
            lives: character.profile().lives,
            gauge: GAUGE_START,
            gauge_max: GAUGE_START,
            ex_level: 1,
            boss_level: 1,
            charge_frames: 0,
            shot_timer: 0,
            invulnerable: 90,
            focused: false,
            charge_recovery: 0,
            spirit_cooldown: 0,
            graze: 0,
            hit_count: 0,
        }
    }

    fn speed(&self) -> f32 {
        let profile = self.character.profile();
        let base = if self.focused {
            profile.focus_speed
        } else {
            profile.speed
        };
        base * self.card.speed()
    }
}

/// One lane of a match.
pub struct Lane {
    pub index: usize,
    pub player: Player,
    pub enemies: Vec<Enemy>,
    pub bullets: Vec<Bullet>,
    pub spirits: Vec<Spirit>,
    pub items: Vec<Item>,
    pub phase: u8,
    pub kills_this_phase: u32,
    pub boss_active: bool,
    pub cleared: bool,
    pub game_over: bool,
    pub score: u64,
    pub chain: u32,
    pub chain_timer: u32,
    pub best_chain: u32,
    pub kills: u32,
    pub graze_total: u32,
    pub phase_banner: u32,
    pub flash: u32,
    pub rng: Rng,
    /// Attacks the opponent sent that have not landed yet.
    incoming: Vec<PendingAttack>,
    /// Set for one frame after a rule change that the session should see.
    pub events: Vec<LaneEvent>,
    /// Phase timer, used to pace enemy waves.
    pub phase_frames: u32,
    /// Beast spirits on the field that have not been tamed yet.
    pub wild: Vec<WildSpirit>,
    /// How much taming has been done and what it has earned.
    pub ledger: TameLedger,
    /// Frames until the next wild spirit wanders in.
    wild_timer: u32,
    /// Who this character meets on their route.
    pub route: Route,
    /// The character the last boss was, once one has appeared.
    pub boss_character: Option<CharacterId>,
    /// The aura, while the charge button holds one open. `None` when not charging, so the
    /// field costs nothing when it is not in use.
    pub aura: Option<Aura>,
}

/// An attack queued by the other player, applied when its delay expires.
#[derive(Clone, Copy, Debug)]
struct PendingAttack {
    frames: u32,
    count: u8,
    damage: i32,
    kind: PendingKind,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum PendingKind {
    Volley,
    Ex,
    Bomb,
    Boss,
}

impl Lane {
    pub fn new(index: usize, character: CharacterId, card: AbilityCard, seed: u64) -> Lane {
        debug_assert!(card == character.profile().cards[0] || card == character.profile().cards[1]);
        Lane {
            index,
            player: Player::new(character, card),
            enemies: Vec::with_capacity(32),
            bullets: Vec::with_capacity(256),
            spirits: Vec::with_capacity(8),
            items: Vec::with_capacity(16),
            phase: 1,
            kills_this_phase: 0,
            boss_active: false,
            cleared: false,
            game_over: false,
            score: 0,
            chain: 0,
            chain_timer: 0,
            best_chain: 0,
            kills: 0,
            graze_total: 0,
            phase_banner: 90,
            flash: 0,
            rng: Rng::new(seed ^ (index as u64).wrapping_mul(0x9E37_79B9)),
            incoming: Vec::with_capacity(8),
            events: Vec::with_capacity(8),
            phase_frames: 0,
            wild: Vec::with_capacity(MAX_WILD),
            ledger: TameLedger::new(),
            wild_timer: SPAWN_INTERVAL / 2,
            route: routes::route(character),
            boss_character: None,
            aura: None,
        }
    }

    // ── One frame ─────────────────────────────────────────────────────────────

    /// Advances the lane. `opponent` is only used for aim assist on sent attacks.
    pub fn step(&mut self, input: &LaneInput, opponent_position: Vec2) -> &[LaneEvent] {
        self.events.clear();
        self.phase_banner = self.phase_banner.saturating_sub(1);
        self.flash = self.flash.saturating_sub(1);
        if self.game_over || self.cleared {
            self.step_bullets_only();
            return &self.events;
        }
        self.phase_frames = self.phase_frames.saturating_add(1);
        self.step_player(input);
        self.step_charge(input);
        self.step_aura();
        self.step_wild();
        self.step_spirits();
        self.step_enemies();
        self.step_incoming(opponent_position);
        self.step_bullets();
        self.step_items();
        self.step_chain();
        self.step_phase();
        &self.events
    }

    fn step_player(&mut self, input: &LaneInput) {
        let speed = self.player.speed();
        let mut delta = Vec2::ZERO;
        if input.left {
            delta.x -= 1.0;
        }
        if input.right {
            delta.x += 1.0;
        }
        if input.up {
            delta.y -= 1.0;
        }
        if input.down {
            delta.y += 1.0;
        }
        if delta.length_sq() > 1.0 {
            delta = delta.normalized();
        }
        let position = self.player.position + delta * speed;
        self.player.position = Vec2::new(
            position.x.clamp(FIELD_LEFT, FIELD_RIGHT),
            position.y.clamp(FIELD_TOP, FIELD_BOTTOM),
        );
        self.player.focused = input.focus;
        self.player.invulnerable = self.player.invulnerable.saturating_sub(1);
        self.player.spirit_cooldown = self.player.spirit_cooldown.saturating_sub(1);
        self.player.shot_timer = self.player.shot_timer.saturating_sub(1);
        self.player.charge_recovery = self.player.charge_recovery.saturating_sub(1);

        // The shot is silent while the aura is out and for a moment after it closes: the
        // game will not let a player charge for free and keep shooting through it.
        let holding_aura = input.charge || self.player.charge_frames > 0;
        if input.shot && !holding_aura && self.player.charge_recovery == 0 && self.player.shot_timer == 0 {
            self.fire_main_shot();
            self.player.shot_timer = self.player.character.profile().shot.rate;
        }
        if input.spirit && self.player.spirit_cooldown == 0 && self.player.gauge >= 1.0 {
            self.spirit_strike();
        }
    }

    /// The charge button builds the charge; letting go fires whatever level was reached
    /// and leaves the shot silent for [`CHARGE_RECOVERY`] frames.
    fn step_charge(&mut self, input: &LaneInput) {
        if input.charge {
            // Charging stops at the phase the gauge can pay for: holding longer is not a
            // way to skip saving up.
            let cap = charge_cap_frames(self.player.gauge_max);
            self.player.charge_frames = (self.player.charge_frames + 1).min(cap);
        } else if self.player.charge_frames > 0 {
            let frames = self.player.charge_frames;
            self.player.charge_frames = 0;
            self.player.charge_recovery = CHARGE_RECOVERY;
            if frames >= CHARGE_L1 {
                let level = charge_level(frames);
                self.release_charge(level);
            }
        }
    }

    /// Opens the aura while the charge is held, slows what it catches and makes the first
    /// catch of each bullet give up a spirit power item.
    fn step_aura(&mut self) {
        self.aura = if self.player.charge_frames > 0 {
            let (radius_x, radius_y) = aura_shape(self.player.character.profile().spirit);
            Some(Aura {
                position: self.player.position,
                radius_x,
                radius_y,
            })
        } else {
            None
        };
        let Some(aura) = self.aura else {
            return;
        };
        // At most a handful of items per frame, so a dense screen cannot flood the field.
        let mut released = 0;
        for bullet in self.bullets.iter_mut() {
            if !bullet.hostile || bullet.caught || !aura.contains(bullet.position) {
                continue;
            }
            bullet.caught = true;
            if released < 6 && self.items.len() < MAX_ITEMS {
                self.items.push(Item {
                    position: bullet.position,
                    velocity: Vec2::new(0.0, 0.6),
                    kind: ItemKind::Gauge,
                    life: 240,
                });
                released += 1;
            }
        }
    }

    fn charge(&self) -> u32 {
        self.player.charge_frames
    }

    /// The level a release would produce right now, for the HUD.
    pub fn charge_level(&self) -> u8 {
        charge_level(self.charge())
    }

    // ── The player's own bullets ──────────────────────────────────────────────

    fn fire_main_shot(&mut self) {
        let profile = self.player.character.profile();
        let shot = profile.shot;
        // Scoping narrows the spread, which is the whole point of the button.
        let spread_scale: f32 = if self.player.focused { 0.35 } else { 1.0 };
        let base = spread_scale.min(1.0) * shot.spread[0];
        let count = if self.player.focused {
            shot.count[0].max(1)
        } else {
            shot.count[0] + 1
        };
        let damage = (shot.damage[0] as f32 * self.player.card.shot_damage()).round() as i32;
        let origin = self.player.position + Vec2::new(0.0, -10.0);
        let face = self.player.character.profile().color;
        for index in 0..count {
            let offset = index as f32 - (count as f32 - 1.0) * 0.5;
            let angle = -90.0 + offset * base;
            self.push_player_bullet(origin, angle, 9.0, damage, face, BulletKind::Rice);
        }
    }

    fn push_player_bullet(
        &mut self,
        origin: Vec2,
        angle_degrees: f32,
        speed: f32,
        damage: i32,
        color: u32,
        kind: BulletKind,
    ) {
        if self.bullets.len() >= 320 {
            return;
        }
        let angle = angle_degrees.to_radians();
        let velocity = Vec2::new(angle.cos(), angle.sin()) * speed;
        self.bullets.push(
            Bullet::new(origin, velocity, damage)
                .with_radius(4.0)
                .with_kind(kind)
                .with_color(color),
        );
    }

    /// Releases the charge.
    ///
    /// The four phases are the game's: phase 1 is a free attack on this field, phase 2 a
    /// skill that costs gauge and clears bullets at point-blank range, phase 3 an EX attack
    /// sent to the opponent that grows stronger each time it is used, and phase 4 a boss
    /// sent to the opponent's field, which also grows stronger. A phase the gauge cannot
    /// pay for drops to the strongest one that can be paid for.
    fn release_charge(&mut self, level: u8) {
        let mut level = level.clamp(1, 4);
        while level > 1 && self.player.gauge + 0.001 < CHARGE_COST[level as usize - 1] {
            level -= 1;
        }
        let cost = CHARGE_COST[level as usize - 1];
        self.player.gauge = (self.player.gauge - cost).max(0.0);
        let profile = self.player.character.profile();
        let shot = profile.shot;
        let index = (level.max(1) - 1) as usize;
        let count = shot.count[index.min(3)];
        let damage = (shot.damage[index.min(3)] as f32 * self.player.card.shot_damage()).round() as i32;
        let spread = shot.spread[index.min(3)];
        let origin = self.player.position + Vec2::new(0.0, -12.0);
        let color = profile.color;
        for bullet in 0..count {
            let offset = bullet as f32 - (count as f32 - 1.0) * 0.5;
            let angle = -90.0 + offset * spread.max(2.0) / count.max(1) as f32;
            self.push_player_bullet(origin, angle, 11.0, damage, color, BulletKind::Orb);
        }
        // Phases two and up clear bullets around the player, which is what the game's
        // charge skill does at point-blank range.
        if level >= 2 {
            self.clear_bullets_near(if level >= 3 { 96.0 } else { 72.0 });
            self.flash = 10;
        }
        // The Echo card also clones a level-3 or level-4 attack onto this field.
        if level >= 3 {
            let cloned = if self.player.card == AbilityCard::Echo { count } else { 0 };
            for bullet in 0..cloned {
                let offset = bullet as f32 - (cloned as f32 - 1.0) * 0.5;
                let angle = -110.0 + offset * 6.0;
                self.push_player_bullet(origin, angle, 6.0, damage / 2, color, BulletKind::Rice);
            }
        }
        match level {
            1 | 2 => {}
            3 => {
                // An EX attack, sent to the other field, stronger with each one used.
                let strength = self.player.ex_level;
                self.player.ex_level = self.player.ex_level.saturating_add(1).min(MAX_SENT_LEVEL);
                self.events.push(LaneEvent::SendAttack {
                    level,
                    count,
                    damage: damage + 40 * i32::from(strength),
                });
            }
            _ => {
                // A boss, sent to the other field, with the same levelling rule.
                let strength = self.player.boss_level;
                self.player.boss_level = self
                    .player
                    .boss_level
                    .saturating_add(1)
                    .min(MAX_SENT_LEVEL);
                self.events.push(LaneEvent::SendBoss { level: strength });
            }
        }
    }

    /// Cancels hostile bullets close to the player, which is what a charge skill and a
    /// spirit strike do. Returns how many were cleared.
    fn clear_bullets_near(&mut self, radius: f32) -> u32 {
        let position = self.player.position;
        let mut cleared = 0;
        for bullet in self.bullets.iter_mut() {
            if bullet.hostile && bullet.position.distance(position) <= radius {
                bullet.life = 0;
                cleared += 1;
            }
        }
        self.score += u64::from(cleared) * 10;
        cleared
    }

    /// The spirit strike: uses the whole attack gauge, as the game's does, clears the
    /// bullets around the player and sends the character's spirits out for as long as the
    /// gauge was worth — a full bar keeps them out longer than a scrap.
    fn spirit_strike(&mut self) {
        let kind = self.player.character.profile().spirit;
        let gauge = self.player.gauge;
        self.player.gauge = 0.0;
        self.player.spirit_cooldown = 24;
        self.player.invulnerable = self.player.invulnerable.max(24);
        self.clear_bullets_near(110.0);
        let life = 120 + 45 * gauge.max(1.0) as u32;
        let count = kind.count();
        for index in 0..count {
            let offset = index as f32 - (count as f32 - 1.0) * 0.5;
            let position = self.player.position + Vec2::new(offset * 26.0, -20.0);
            let velocity = Vec2::new(offset * 0.6, -kind.speed());
            self.spirits.push(Spirit {
                position,
                velocity,
                kind,
                life,
                fire_timer: 6 + index as u32 * 3,
                tamed: false,
            });
        }
        self.flash = 12;
    }

    // ── Wild spirits and taming ───────────────────────────────────────────────

    /// Advances the wild spirits, spawning one when the field has room.
    fn step_wild(&mut self) {
        self.wild_timer = self.wild_timer.saturating_sub(1);
        if self.wild_timer == 0 && self.wild.len() < MAX_WILD {
            self.wild_timer = SPAWN_INTERVAL;
            let roll = self.rng.next_u32() % 3;
            let kind = match roll {
                0 => SpiritType::Wolf,
                1 => SpiritType::Otter,
                _ => SpiritType::Eagle,
            };
            let x = 24.0 + (self.rng.next_u32() % 190) as f32;
            let drift = if self.rng.next_u32() % 2 == 0 { 0.9 } else { -0.9 };
            self.wild
                .push(WildSpirit::entering(kind, Vec2::new(x, -20.0), drift));
        }
        let frame = self.phase_frames;
        let aura = self.aura;
        for spirit in self.wild.iter_mut() {
            spirit.quelled = aura.is_some_and(|aura| aura.contains(spirit.position));
            spirit.step(frame);
        }
        self.wild
            .retain(|spirit| !spirit.off_field(LANE_WIDTH, LANE_HEIGHT));
    }

    /// A spirit submitted: it joins the field as an owned spirit and the ledger counts it.
    fn on_spirit_tamed(&mut self, kind: SpiritType, position: Vec2) {
        if self.ledger.record_tame().is_some() {
            // The level rose: the field flashes so the player knows the spirits hit harder.
            self.flash = 30;
        }
        self.score += 500;
        if self.spirits.len() < 12 {
            self.spirits.push(Spirit {
                position,
                velocity: Vec2::new(0.0, -1.6),
                kind,
                life: OWNED_LIFE,
                fire_timer: 10,
                tamed: true,
            });
        }
    }

    // ── Spirits ───────────────────────────────────────────────────────────────

    fn step_spirits(&mut self) {
        let mut shots: Vec<(Vec2, Vec2, i32, SpiritType)> = Vec::new();
        let tamed_scale = self.ledger.damage_scale();
        for spirit in self.spirits.iter_mut() {
            spirit.position += spirit.velocity;
            spirit.life = spirit.life.saturating_sub(1);
            // Otters zigzag; eagles accelerate; wolves go straight.
            match spirit.kind {
                SpiritType::Otter => {
                    let sway = ((self.phase_frames + 7) as f32 * 0.09).sin() * 2.4;
                    spirit.position.x += sway;
                }
                SpiritType::Eagle => {
                    spirit.velocity.y -= 0.04;
                    spirit.velocity.x += if spirit.velocity.x >= 0.0 { 0.03 } else { -0.03 };
                }
                SpiritType::Wolf => {}
            }
            spirit.fire_timer = spirit.fire_timer.saturating_sub(1);
            if spirit.fire_timer == 0 {
                spirit.fire_timer = 26;
                let spread = match spirit.kind {
                    SpiritType::Wolf => 0.0,
                    SpiritType::Otter => 16.0,
                    SpiritType::Eagle => 30.0,
                };
                // A tamed spirit hits harder at a higher taming level; a summoned one
                // is the character's own strength and does not change.
                let damage = if spirit.tamed {
                    (55.0 * tamed_scale) as i32
                } else {
                    55
                };
                for direction in [-1.0f32, 1.0] {
                    let angle = (-90.0 + direction * spread).to_radians();
                    let velocity = Vec2::new(angle.cos(), angle.sin()) * 8.5;
                    shots.push((spirit.position, velocity, damage, spirit.kind));
                }
            }
        }
        for (position, velocity, damage, kind) in shots {
            if self.bullets.len() >= 320 {
                break;
            }
            self.bullets.push(
                Bullet::new(position, velocity, damage)
                    .with_radius(6.0)
                    .with_kind(BulletKind::SpiritShot)
                    .with_color(kind.color()),
            );
        }
        let before = self.spirits.len();
        self.spirits
            .retain(|spirit| spirit.life > 0 && spirit.position.y > -40.0);
        let lost = before - self.spirits.len();
        for _ in 0..lost {
            self.ledger.record_lost();
        }
    }

    // ── Enemies ───────────────────────────────────────────────────────────────

    fn step_enemies(&mut self) {
        if !self.boss_active && self.enemies.len() < 8 {
            let spawn_interval = if self.phase >= 3 { 26 } else { 34 };
            if self.phase_frames % spawn_interval == 0 {
                self.spawn_enemy();
            }
        }
        let mut fired: Vec<(Vec2, f32, i32)> = Vec::new();
        for enemy in self.enemies.iter_mut() {
            enemy.position += enemy.velocity;
            if enemy.position.y > FIELD_BOTTOM - 40.0 {
                enemy.position.y = FIELD_BOTTOM - 40.0;
                enemy.velocity.y = -enemy.velocity.y.abs();
            }
            if enemy.position.y < FIELD_TOP + 30.0 {
                enemy.position.y = FIELD_TOP + 30.0;
                enemy.velocity.y = enemy.velocity.y.abs();
            }
            enemy.position.x = enemy.position.x.clamp(FIELD_LEFT + 10.0, FIELD_RIGHT - 10.0);
            if enemy.fire_rate > 0 {
                enemy.fire_timer = enemy.fire_timer.saturating_sub(1);
                if enemy.fire_timer == 0 {
                    enemy.fire_timer = enemy.fire_rate;
                    let aim = 90.0 + (enemy.position.x - LANE_WIDTH * 0.5) * 0.12;
                    fired.push((enemy.position, aim, if enemy.boss { 26 } else { 18 }));
                }
            }
        }
        for (position, angle, damage) in fired {
            let kind = if self.phase >= 3 {
                BulletKind::Orb
            } else {
                BulletKind::Pellet
            };
            let spread = if self.phase >= 3 { [-18.0f32, 0.0, 18.0] } else { [0.0; 3] };
            for offset in spread {
                let angle = (angle + offset).to_radians();
                let velocity = Vec2::new(angle.cos(), angle.sin()) * (3.4 + self.phase as f32 * 0.3);
                if self.bullets.len() < 320 {
                    self.bullets.push(
                        Bullet::new(position, velocity, damage)
                            .with_radius(if kind == BulletKind::Orb { 7.0 } else { 5.0 })
                            .with_kind(kind)
                            .with_color(crate::ui::ENEMY)
                            .hostile(),
                    );
                }
            }
        }
    }

    fn spawn_enemy(&mut self) {
        let boss = self.phase == PHASES;
        let health = if boss {
            2_600
        } else {
            120 + self.phase as i32 * 55
        };
        let x = self.rng.range_f32(FIELD_LEFT + 30.0, FIELD_RIGHT - 30.0);
        let velocity = Vec2::new(
            if boss { 0.5 } else { self.rng.range_f32(-0.7, 0.7) },
            if boss { 0.35 } else { self.rng.range_f32(0.35, 0.9) },
        );
        self.enemies.push(Enemy {
            position: Vec2::new(x, FIELD_TOP + 12.0),
            velocity,
            health,
            radius: if boss { 26.0 } else { 12.0 },
            color: if boss {
                // The boss is the last name on the route, drawn in their own colour.
                self.route
                    .final_opponent()
                    .profile()
                    .color
            } else {
                crate::ui::ENEMY
            },
            fire_timer: if boss { 40 } else { 60 + self.rng.range_i32(0, 40) as u32 },
            fire_rate: if boss { 34 } else { 90 },
            score: if boss { 20_000 } else { 350 * self.phase as i32 },
            boss,
            killed_by_spirit: false,
        });
        if boss {
            self.boss_active = true;
            self.boss_character = Some(self.route.final_opponent());
            self.phase_banner = 120;
            self.events.push(LaneEvent::PhaseChanged {
                phase: self.phase,
                boss: true,
            });
        }
    }

    // ── Bullets and collisions ───────────────────────────────────────────────

    fn step_bullets_only(&mut self) {
        self.step_bullets();
    }

    fn step_bullets(&mut self) {
        let player_position = self.player.position;
        let aura = self.aura;
        let mut grazed = 0u32;
        for bullet in self.bullets.iter_mut() {
            let speed = if aura.is_some_and(|aura| aura.contains(bullet.position)) {
                AURA_SLOW
            } else {
                1.0
            };
            bullet.position += bullet.velocity * speed;
            bullet.life = bullet.life.saturating_sub(1);
        }
        // Player bullets taming a wild spirit: one hit per bullet, and the bullet stops.
        let mut wild_hits: Vec<(usize, i32)> = Vec::new();
        let mut spent: Vec<usize> = Vec::new();
        for (index, bullet) in self.bullets.iter().enumerate() {
            if bullet.hostile {
                continue;
            }
            for (wild_index, spirit) in self.wild.iter().enumerate() {
                if bullet.position.distance(spirit.position) <= 14.0 + bullet.radius {
                    // A quelled spirit is the point of the aura: it stops and it is easier
                    // to finish.
                    let damage = if spirit.quelled {
                        bullet.damage * 2
                    } else {
                        bullet.damage
                    };
                    wild_hits.push((wild_index, damage));
                    spent.push(index);
                    break;
                }
            }
        }
        // Player bullets hit enemies.
        let mut enemy_hits: Vec<(usize, i32, bool)> = Vec::new();
        for (index, bullet) in self.bullets.iter().enumerate() {
            // A bullet that just tamed a spirit is spent; it cannot hit an enemy too.
            if bullet.hostile || spent.contains(&index) {
                continue;
            }
            for (enemy_index, enemy) in self.enemies.iter().enumerate() {
                if bullet.position.distance(enemy.position) <= enemy.radius + bullet.radius {
                    enemy_hits.push((
                        enemy_index,
                        bullet.damage,
                        bullet.kind == BulletKind::SpiritShot,
                    ));
                    break;
                }
            }
        }
        // Enemy and sent bullets hit the player.
        let mut player_hit = false;
        let mut hit_from_opponent = false;
        if self.player.invulnerable == 0 {
            for bullet in self.bullets.iter() {
                if bullet.hostile {
                    let distance = bullet.position.distance(player_position);
                    if distance <= bullet.radius + HITBOX_RADIUS {
                        player_hit = true;
                        hit_from_opponent = bullet.sent;
                        break;
                    }
                }
            }
        }
        // Grazing: close passes on player-side bullets.
        if !self.player.focused {
            for bullet in self.bullets.iter() {
                if bullet.grazable && bullet.hostile {
                    let distance = bullet.position.distance(player_position);
                    if distance < 22.0 && distance > HITBOX_RADIUS + bullet.radius {
                        grazed += 1;
                    }
                }
            }
        }

        // Apply enemy damage.
        for (index, damage, by_spirit) in enemy_hits {
            if let Some(enemy) = self.enemies.get_mut(index) {
                enemy.health -= damage;
                if by_spirit {
                    enemy.killed_by_spirit = true;
                }
            }
        }
        // Apply the taming damage, and tame whatever gave out.
        let mut tamed: Vec<(SpiritType, Vec2)> = Vec::new();
        for (index, damage) in wild_hits {
            let Some(spirit) = self.wild.get_mut(index) else {
                continue;
            };
            if spirit.hit(damage) {
                tamed.push((spirit.kind, spirit.position));
            }
        }
        if !tamed.is_empty() {
            // Tamed spirits leave the wild list; the batch is bounded by MAX_WILD.
            self.wild.retain(|spirit| spirit.health > 0);
            for (kind, position) in tamed {
                self.on_spirit_tamed(kind, position);
            }
        }

        // Remove player bullets that hit something, including the ones spent on a spirit.
        let mut cursor = 0;
        self.bullets.retain(|bullet| {
            let index = cursor;
            cursor += 1;
            if bullet.hostile {
                return true;
            }
            if spent.contains(&index) {
                return false;
            }
            let hit = self
                .enemies
                .iter()
                .any(|enemy| bullet.position.distance(enemy.position) <= enemy.radius + bullet.radius);
            !hit
        });

        // Take the dead out in one pass: removing by index while the list shifts is how
        // a kill ends up deleting the wrong enemy.
        let mut dead: Vec<Enemy> = Vec::new();
        let mut alive: Vec<Enemy> = Vec::with_capacity(self.enemies.len());
        for enemy in self.enemies.drain(..) {
            if enemy.health <= 0 {
                dead.push(enemy);
            } else {
                alive.push(enemy);
            }
        }
        self.enemies = alive;
        for enemy in dead {
            let by_spirit = enemy.killed_by_spirit;
            self.on_enemy_kill(enemy, by_spirit);
        }

        if grazed > 0 {
            self.player.graze = self.player.graze.saturating_add(grazed);
            self.graze_total = self.graze_total.saturating_add(grazed);
            let gain = 0.02 * grazed as f32 * self.player.card.graze_gain();
            self.add_gauge(gain);
            self.score += grazed as u64 * 12;
        }

        if player_hit && self.player.lives > 0 {
            self.take_hit(hit_from_opponent);
        }

        // Off-field bullets are dropped.
        self.bullets.retain(|bullet| {
            bullet.life > 0
                && bullet.position.y > -30.0
                && bullet.position.y < LANE_HEIGHT + 30.0
                && bullet.position.x > -30.0
                && bullet.position.x < LANE_WIDTH + 30.0
        });
    }

    fn on_enemy_kill(&mut self, enemy: Enemy, by_spirit: bool) {
        self.kills = self.kills.saturating_add(1);
        self.chain = self.chain.saturating_add(1);
        self.best_chain = self.best_chain.max(self.chain);
        self.chain_timer = CHAIN_WINDOW;
        let multiplier = 1 + self.chain.min(20) / 4;
        self.score += (enemy.score as u64) * multiplier as u64;
        self.kills_this_phase = self.kills_this_phase.saturating_add(1);
        if by_spirit {
            self.events.push(LaneEvent::SendEx {
                damage: if enemy.boss { 260 } else { 120 },
            });
        }
        if self.chain > 0 && self.chain % CHAIN_BONUS == 0 {
            self.events.push(LaneEvent::SendBonus {
                damage: 90 + self.chain as i32 * 12,
            });
        }
        // Drops: bosses give a lot, ordinary enemies a couple.
        let drops = if enemy.boss { 8 } else { 2 };
        for index in 0..drops {
            if self.items.len() >= MAX_ITEMS {
                break;
            }
            self.items.push(Item {
                position: enemy.position + Vec2::new(index as f32 * 7.0 - 7.0, 0.0),
                velocity: Vec2::new(self.rng.signed(0.6), 1.2),
                kind: if index % 3 == 0 {
                    ItemKind::Gauge
                } else {
                    ItemKind::Point
                },
                life: 240,
            });
        }
        if enemy.boss {
            self.boss_active = false;
            // A boss kill must not also count towards the next phase's kill quota.
            self.kills_this_phase = 0;
            if self.phase >= PHASES {
                self.cleared = true;
                self.events.push(LaneEvent::Cleared);
            } else {
                self.phase += 1;
                self.kills_this_phase = 0;
                self.phase_banner = 120;
                self.enemies.clear();
                self.bullets.clear();
                self.events.push(LaneEvent::PhaseChanged {
                    phase: self.phase,
                    boss: false,
                });
            }
        }
        self.step_phase();
    }

    fn take_hit(&mut self, from_opponent: bool) {
        self.player.hit_count = self.player.hit_count.saturating_add(1);
        self.player.invulnerable = RESPAWN_FRAMES;
        self.flash = 20;
        self.chain = 0;
        self.chain_timer = 0;
        let loss = 1.0 * self.player.card.hit_gauge_loss();
        self.player.gauge = (self.player.gauge - loss).max(0.0);
        // Clearing nearby bullets is the genre's standard mercy after a hit.
        self.bullets.retain(|bullet| bullet.sent
            || bullet.position.distance(self.player.position) > 70.0);
        if self.player.gauge <= 0.01 {
            if self.player.lives > 1 {
                self.player.lives -= 1;
                self.player.gauge = self.player.gauge_max * 0.5;
                self.player.position =
                    Vec2::new(LANE_WIDTH * 0.5, FIELD_BOTTOM - 12.0);
            } else {
                self.player.lives = 0;
                self.game_over = true;
                self.events.push(LaneEvent::GameOver);
            }
        }
        self.events.push(LaneEvent::PlayerHit { from_opponent });
    }

    // ── Sent attacks from the other lane ─────────────────────────────────────

    /// Queues an attack from the opponent. L3/L4 volleys arrive as aimed bullets.
    pub fn receive_attack(&mut self, kind: PendingKindPublic, count: u8, damage: i32) {
        let kind = match kind {
            PendingKindPublic::Volley => PendingKind::Volley,
            PendingKindPublic::Ex => PendingKind::Ex,
            PendingKindPublic::Bomb => PendingKind::Bomb,
            PendingKindPublic::Boss => PendingKind::Boss,
        };
        let delay = match kind {
            PendingKind::Volley => 70,
            PendingKind::Ex => 45,
            PendingKind::Bomb => 25,
            // A sent boss takes its time arriving: the other player should see it coming.
            PendingKind::Boss => 90,
        };
        self.incoming.push(PendingAttack {
            frames: delay,
            count,
            damage: (damage as f32 * self.player.card.sent_attack_scale()).round() as i32,
            kind,
        });
        if self.incoming.len() > 12 {
            self.incoming.remove(0);
        }
    }

    /// Puts a boss on this field on behalf of the other player. It is an ordinary boss
    /// enemy — it shoots, it takes damage — and while it is up the phases hold, which is
    /// the rule the game states for a boss on the screen.
    fn spawn_sent_boss(&mut self, level: u8) {
        let level = level.clamp(1, MAX_SENT_LEVEL);
        let health = 420 + 140 * i32::from(level);
        self.enemies.push(Enemy {
            position: Vec2::new(LANE_WIDTH * 0.5, FIELD_TOP + 40.0),
            velocity: Vec2::new(0.8, 0.0),
            health,
            radius: 24.0,
            color: crate::ui::GOLD,
            fire_timer: 40,
            fire_rate: 46 - level.min(8) as u32 * 2,
            score: 4_000 + 400 * i32::from(level),
            boss: true,
            killed_by_spirit: false,
        });
        self.boss_active = true;
        self.phase_banner = 60;
        self.events.push(LaneEvent::PhaseChanged {
            phase: self.phase,
            boss: true,
        });
    }

    fn step_incoming(&mut self, _opponent_position: Vec2) {
        let mut fired: Vec<(PendingKind, u8, i32)> = Vec::new();
        for attack in self.incoming.iter_mut() {
            attack.frames = attack.frames.saturating_sub(1);
            if attack.frames == 0 {
                fired.push((attack.kind, attack.count, attack.damage));
            }
        }
        self.incoming.retain(|attack| attack.frames > 0);
        for (kind, count, damage) in fired {
            let source = Some(self.index);
            match kind {
                PendingKind::Volley => {
                    // A cone from the top of the lane, aimed at where the player is.
                    let origin = Vec2::new(LANE_WIDTH * 0.5, FIELD_TOP);
                    let count = count.max(3);
                    for index in 0..count {
                        let offset = index as f32 - (count as f32 - 1.0) * 0.5;
                        let angle = (95.0 + offset * 13.0).to_radians();
                        let velocity = Vec2::new(angle.cos(), angle.sin()) * 4.6;
                        if self.bullets.len() < 320 {
                            self.bullets.push(
                                Bullet::new(origin, velocity, damage)
                                    .with_radius(7.0)
                                    .with_kind(BulletKind::Orb)
                                    .with_color(crate::ui::SENT)
                                    .hostile()
                                    .sent_by(source.unwrap_or(1)),
                            );
                        }
                    }
                }
                PendingKind::Ex => {
                    let origin = Vec2::new(FIELD_LEFT + 24.0, FIELD_TOP + 8.0);
                    for index in 0..4 {
                        let angle = (60.0 + index as f32 * 20.0).to_radians();
                        let velocity = Vec2::new(angle.cos(), angle.sin()) * 6.2;
                        if self.bullets.len() < 320 {
                            self.bullets.push(
                                Bullet::new(origin, velocity, damage)
                                    .with_radius(9.0)
                                    .with_kind(BulletKind::Laser)
                                    .with_color(crate::ui::EX)
                                    .hostile()
                                    .sent_by(source.unwrap_or(1)),
                            );
                        }
                    }
                }
                PendingKind::Boss => self.spawn_sent_boss(count),
                PendingKind::Bomb => {
                    let origin = Vec2::new(FIELD_RIGHT - 24.0, FIELD_TOP + 8.0);
                    for index in 0..10 {
                        let angle = (index as f32 * 36.0).to_radians();
                        let velocity = Vec2::new(angle.cos(), angle.sin()) * 3.2;
                        if self.bullets.len() < 320 {
                            self.bullets.push(
                                Bullet::new(origin, velocity, damage)
                                    .with_radius(6.0)
                                    .with_kind(BulletKind::Pellet)
                                    .with_color(crate::ui::BOMB)
                                    .hostile()
                                    .sent_by(source.unwrap_or(1)),
                            );
                        }
                    }
                }
            }
        }
    }

    // ── Items, chains, phases ────────────────────────────────────────────────

    fn step_items(&mut self) {
        let collection_radius = if self.player.focused { 60.0 } else { 26.0 };
        let player_position = self.player.position;
        let appetite = self.player.card == AbilityCard::Appetite;
        let mut collected: [u8; 2] = [0, 0];
        for item in self.items.iter_mut() {
            item.position += item.velocity;
            item.velocity.y = (item.velocity.y + 0.05).min(2.4);
            item.life = item.life.saturating_sub(1);
            if item.position.distance(player_position) < collection_radius {
                item.life = 0;
                match item.kind {
                    ItemKind::Point => collected[0] += 1,
                    ItemKind::Gauge => collected[1] += 1,
                }
            }
        }
        for _ in 0..collected[0] {
            self.score += 120;
            if appetite {
                self.add_gauge(0.05);
                self.score += 80;
            }
        }
        for _ in 0..collected[1] {
            self.add_gauge(0.12);
        }
        self.items
            .retain(|item| item.life > 0 && item.position.y < LANE_HEIGHT + 20.0);
    }

    fn step_chain(&mut self) {
        if self.chain_timer > 0 {
            self.chain_timer -= 1;
            if self.chain_timer == 0 {
                self.chain = 0;
            }
        }
    }

    fn step_phase(&mut self) {
        if self.boss_active || self.cleared || self.game_over {
            return;
        }
        if self.phase < PHASES && self.kills_this_phase >= KILLS_PER_PHASE {
            self.phase += 1;
            self.kills_this_phase = 0;
            self.phase_banner = 120;
            self.events.push(LaneEvent::PhaseChanged {
                phase: self.phase,
                boss: false,
            });
            if self.phase == PHASES {
                self.spawn_enemy();
            }
        }
    }

    fn add_gauge(&mut self, amount: f32) {
        let gain = amount * self.player.card.charge_gain();
        // A spirit power item fills the gauge and, more slowly, raises what the gauge can
        // hold: the game's rule is that the maximum grows with the items collected.
        self.player.gauge_max = (self.player.gauge_max + gain * GAUGE_GROWTH).min(GAUGE_MAX);
        self.player.gauge = (self.player.gauge + gain).min(self.player.gauge_max);
    }

    // ── Views used by the renderer and the HUD ───────────────────────────────

    /// The character this phase is against, for the HUD.
    pub fn phase_opponent(&self) -> Option<CharacterId> {
        self.route.opponent(self.phase)
    }

    /// The boss's name while one is on the field.
    pub fn boss_name(&self) -> Option<&'static str> {
        if self.boss_active {
            self.boss_character.map(|character| character.profile().name)
        } else {
            None
        }
    }

    /// How many of the gauge's four segments the ceiling currently reaches: the rest are
    /// locked until enough spirit power has been collected.
    pub fn gauge_available(&self) -> usize {
        (self.player.gauge_max.floor() as usize).clamp(1, 4)
    }

    pub fn gauge_segments(&self) -> [f32; 4] {
        let mut segments = [0.0f32; 4];
        for (index, segment) in segments.iter_mut().enumerate() {
            let filled = (self.player.gauge - index as f32).clamp(0.0, 1.0);
            *segment = filled;
        }
        segments
    }

    pub fn incoming_count(&self) -> usize {
        self.incoming.len()
    }

    /// A short digest of the whole lane, used by the multiplayer session to detect a
    /// desync between the two peers.
    pub fn checksum(&self) -> u32 {
        let mut hash = 2_166_136_261u32;
        let mut mix = |value: u32| {
            hash ^= value;
            hash = hash.wrapping_mul(16_777_619);
        };
        mix(self.player.position.x.round() as u32);
        mix(self.player.position.y.round() as u32);
        mix((self.player.gauge * 1000.0) as u32);
        mix((self.player.gauge_max * 1000.0) as u32);
        mix(u32::from(self.player.ex_level));
        mix(u32::from(self.player.boss_level));
        mix(self.player.lives as u32);
        mix(self.phase as u32);
        mix(self.kills);
        mix(self.bullets.len() as u32);
        mix(self.enemies.len() as u32);
        mix(self.score as u32);
        mix(self.chain);
        for bullet in self.bullets.iter().take(64) {
            mix(bullet.position.x.round() as u32);
            mix(bullet.position.y.round() as u32);
        }
        for enemy in self.enemies.iter().take(16) {
            mix(enemy.health.max(0) as u32);
            mix(enemy.position.x.round() as u32);
        }
        // Taming is part of the simulation both peers run, so a disagreement about it is
        // a desync like any other.
        mix(self.ledger.tamed());
        mix(u32::from(self.ledger.level()));
        mix(self.wild.len() as u32);
        for spirit in self.wild.iter().take(MAX_WILD) {
            mix(spirit.health.max(0) as u32);
            mix(spirit.position.x.round() as u32);
            mix(spirit.position.y.round() as u32);
        }
        hash
    }
}

/// Public mirror of the private pending-attack kinds, so the match can queue one.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PendingKindPublic {
    Volley,
    Ex,
    Bomb,
    Boss,
}

/// The frames of charge a gauge ceiling can pay for: one phase per gauge segment it can
/// hold. A gauge that only reaches 1.0 cannot be charged past phase 1.
pub fn charge_cap_frames(gauge_max: f32) -> u32 {
    match gauge_max.floor() as u8 {
        0 | 1 => CHARGE_L1,
        2 => CHARGE_L2,
        3 => CHARGE_L3,
        _ => CHARGE_L4,
    }
}

/// The charge level for a number of held frames.
pub fn charge_level(frames: u32) -> u8 {
    if frames >= CHARGE_L4 {
        4
    } else if frames >= CHARGE_L3 {
        3
    } else if frames >= CHARGE_L2 {
        2
    } else if frames >= CHARGE_L1 {
        1
    } else {
        0
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::characters::CharacterId;

    /// A second lane, for the tests that send something across.
    fn lane2() -> Lane {
        Lane::new(
            1,
            CharacterId::Marisa,
            CharacterId::Marisa.profile().cards[0],
            11,
        )
    }

    fn lane() -> Lane {
        Lane::new(
            0,
            CharacterId::Reimu,
            CharacterId::Reimu.profile().cards[0],
            1234,
        )
    }

    #[test]
    fn a_new_lane_is_ready_to_play() {
        let lane = lane();
        assert_eq!(lane.phase, 1);
        assert_eq!(lane.player.lives, 3);
        assert!(lane.player.gauge > 0.0);
        assert!(lane.query_position_inside_field());
    }

    impl Lane {
        fn query_position_inside_field(&self) -> bool {
            self.player.position.x >= FIELD_LEFT
                && self.player.position.x <= FIELD_RIGHT
                && self.player.position.y >= FIELD_TOP
                && self.player.position.y <= FIELD_BOTTOM
        }
    }

    #[test]
    fn shooting_spawns_bullets_and_costs_nothing() {
        let mut lane = lane();
        let before = lane.player.gauge;
        lane.step(
            &LaneInput {
                shot: true,
                ..LaneInput::idle()
            },
            Vec2::ZERO,
        );
        assert!(!lane.bullets.is_empty());
        assert_eq!(lane.player.gauge, before);
    }

    #[test]
    fn the_gauge_ceiling_starts_at_one_segment_and_grows_with_spirit_power_items() {
        let mut lane = lane();
        assert_eq!(lane.player.gauge_max, GAUGE_START);
        assert_eq!(lane.gauge_available(), 1, "a run starts with one segment");
        for _ in 0..400 {
            let position = lane.player.position;
            lane.items.push(Item {
                position,
                velocity: Vec2::ZERO,
                kind: ItemKind::Gauge,
                life: 60,
            });
            lane.step(&LaneInput::idle(), Vec2::ZERO);
            if lane.player.gauge_max >= 3.0 {
                break;
            }
        }
        assert!(
            lane.player.gauge_max > 2.0,
            "collecting items raises the ceiling: {}",
            lane.player.gauge_max
        );
        assert!(lane.gauge_available() >= 3);
        assert!(lane.player.gauge <= lane.player.gauge_max);
    }

    #[test]
    fn the_charge_stops_at_what_the_gauge_can_pay_for() {
        let mut lane = lane();
        assert_eq!(lane.player.gauge_max, GAUGE_START);
        for _ in 0..CHARGE_L4 + 40 {
            lane.step(
                &LaneInput {
                    charge: true,
                    ..LaneInput::idle()
                },
                Vec2::ZERO,
            );
        }
        assert_eq!(
            lane.charge_level(),
            1,
            "a one-segment gauge can only be charged to phase 1"
        );
    }

    #[test]
    fn a_phase_two_release_spends_a_segment_and_clears_bullets_at_point_blank() {
        let mut lane = lane();
        lane.player.gauge_max = GAUGE_MAX;
        lane.player.gauge = GAUGE_MAX;
        let near = lane.player.position + Vec2::new(0.0, -40.0);
        lane.bullets.push(Bullet::new(near, Vec2::ZERO, 10).hostile());
        for _ in 0..CHARGE_L2 + 2 {
            lane.step(
                &LaneInput {
                    charge: true,
                    ..LaneInput::idle()
                },
                Vec2::ZERO,
            );
        }
        lane.step(&LaneInput::idle(), Vec2::ZERO);
        assert!(
            lane.player.gauge <= GAUGE_MAX - 1.0 + 0.001,
            "phase 2 costs a segment: {}",
            lane.player.gauge
        );
        assert!(
            lane.bullets.iter().all(|bullet| !bullet.hostile),
            "the bullets around the player are cleared"
        );
        assert!(
            !lane
                .events
                .iter()
                .any(|event| matches!(event, LaneEvent::SendAttack { .. })),
            "phase 2 stays on this field"
        );
    }

    #[test]
    fn a_phase_three_release_is_sent_and_hardens_with_each_use() {
        let mut lane = lane();
        lane.player.gauge_max = GAUGE_MAX;
        let mut sent = Vec::new();
        for _ in 0..2 {
            lane.player.gauge = GAUGE_MAX;
            for _ in 0..CHARGE_L3 + 2 {
                lane.step(
                    &LaneInput {
                        charge: true,
                        ..LaneInput::idle()
                    },
                    Vec2::ZERO,
                );
            }
            lane.step(&LaneInput::idle(), Vec2::ZERO);
            let damage = lane
                .events
                .iter()
                .find_map(|event| match event {
                    LaneEvent::SendAttack { damage, .. } => Some(*damage),
                    _ => None,
                })
                .expect("a phase-3 release is sent to the opponent");
            sent.push(damage);
        }
        assert!(sent[1] > sent[0], "each EX attack sent is stronger: {sent:?}");
        assert_eq!(lane.player.ex_level, 3, "and the level has risen twice");
    }

    #[test]
    fn a_phase_four_release_sends_a_boss_that_arrives_as_one() {
        let mut lane = lane();
        lane.player.gauge_max = GAUGE_MAX;
        lane.player.gauge = GAUGE_MAX;
        for _ in 0..CHARGE_L4 + 2 {
            lane.step(
                &LaneInput {
                    charge: true,
                    ..LaneInput::idle()
                },
                Vec2::ZERO,
            );
        }
        lane.step(&LaneInput::idle(), Vec2::ZERO);
        let level = lane
            .events
            .iter()
            .find_map(|event| match event {
                LaneEvent::SendBoss { level } => Some(*level),
                _ => None,
            })
            .expect("a phase-4 release sends a boss");
        assert_eq!(level, 1, "the first boss sent is level 1");
        assert_eq!(lane.player.boss_level, 2);

        // The receiving lane gets it after its warning.
        let mut victim = lane2();
        victim.receive_attack(PendingKindPublic::Boss, level, 0);
        for _ in 0..120 {
            victim.step(&LaneInput::idle(), Vec2::ZERO);
        }
        let boss = victim
            .enemies
            .iter()
            .find(|enemy| enemy.boss)
            .expect("the sent boss stands on the field");
        assert_eq!(boss.health, 420 + 140, "a level-1 boss's health");
        assert!(victim.boss_active, "and the phases hold while it is up");
    }

    #[test]
    fn a_spirit_strike_spends_the_whole_gauge_and_lasts_as_long_as_it_was_worth() {
        let mut short = lane();
        short.player.gauge = 1.0;
        short.step(
            &LaneInput {
                spirit: true,
                ..LaneInput::idle()
            },
            Vec2::ZERO,
        );
        let long = {
            let mut lane = lane();
            lane.player.gauge = 4.0;
            lane.step(
                &LaneInput {
                    spirit: true,
                    ..LaneInput::idle()
                },
                Vec2::ZERO,
            );
            lane
        };
        assert_eq!(short.player.gauge, 0.0, "the strike spends everything");
        assert!(short.spirits.iter().any(|spirit| !spirit.tamed));
        let short_life = short.spirits.iter().map(|spirit| spirit.life).max().unwrap();
        let long_life = long.spirits.iter().map(|spirit| spirit.life).max().unwrap();
        assert!(
            long_life > short_life,
            "a full gauge keeps the spirits out longer: {long_life} against {short_life}"
        );
    }

    #[test]
    fn charge_levels_follow_the_thresholds() {
        assert_eq!(charge_level(0), 0);
        assert_eq!(charge_level(CHARGE_L1), 1);
        assert_eq!(charge_level(CHARGE_L2), 2);
        assert_eq!(charge_level(CHARGE_L3), 3);
        assert_eq!(charge_level(CHARGE_L4), 4);
        assert_eq!(charge_level(9999), 4);
    }

    #[test]
    fn holding_the_charge_builds_a_level_and_releasing_sends_high_ones() {
        let mut lane = lane();
        // A fresh gauge only reaches one segment, so the ceiling is raised here as
        // collecting spirit power items would raise it in play.
        lane.player.gauge_max = GAUGE_MAX;
        lane.player.gauge = GAUGE_MAX;
        for _ in 0..CHARGE_L3 + 2 {
            lane.step(
                &LaneInput {
                    charge: true,
                    ..LaneInput::idle()
                },
                Vec2::ZERO,
            );
        }
        assert_eq!(lane.charge_level(), 3);
        // The shot is silent while the aura is up: the charge is not a free overlay.
        assert!(
            lane.bullets.iter().all(|bullet| bullet.sent),
            "no shot may leave the player while the charge is held"
        );
        assert!(lane.aura.is_some(), "holding the charge deploys the aura");
        lane.step(&LaneInput::idle(), Vec2::ZERO);
        assert!(lane.aura.is_none(), "letting go closes the aura");
        assert!(
            lane.events
                .iter()
                .any(|event| matches!(event, LaneEvent::SendAttack { level: 3, .. })),
            "a level-3 release must be sent to the opponent: {:?}",
            lane.events
        );
        // The release also put ordinary bullets on this field.
        assert!(lane.bullets.iter().any(|bullet| !bullet.sent));
    }

    /// A hostile bullet parked where the aura can reach it.
    fn bullet_in_the_aura() -> Vec2 {
        Vec2::new(LANE_WIDTH * 0.5, FIELD_BOTTOM - 60.0)
    }

    #[test]
    fn a_bullet_caught_by_the_aura_crawls() {
        let mut quiet = lane();
        let mut loud = lane();
        let position = bullet_in_the_aura();
        let velocity = Vec2::new(0.0, 2.0);
        quiet.bullets.push(Bullet::new(position, velocity, 10).hostile());
        loud.bullets.push(Bullet::new(position, velocity, 10).hostile());
        quiet.step(&LaneInput::idle(), Vec2::ZERO);
        loud.step(
            &LaneInput {
                charge: true,
                ..LaneInput::idle()
            },
            Vec2::ZERO,
        );
        let quiet_moved = quiet.bullets[0].position.y - position.y;
        let loud_moved = loud.bullets[0].position.y - position.y;
        assert!(quiet_moved > 1.5, "the uncontrolled bullet moves at full speed");
        assert!(
            loud_moved < quiet_moved * 0.6,
            "the bullet inside the aura should crawl: {loud_moved} against {quiet_moved}"
        );
    }

    #[test]
    fn a_caught_bullet_lets_out_one_spirit_power_item() {
        let mut lane = lane();
        lane.bullets
            .push(Bullet::new(bullet_in_the_aura(), Vec2::ZERO, 10).hostile());
        for _ in 0..6 {
            lane.step(
                &LaneInput {
                    charge: true,
                    ..LaneInput::idle()
                },
                Vec2::ZERO,
            );
        }
        let items = lane
            .items
            .iter()
            .filter(|item| item.kind == ItemKind::Gauge)
            .count();
        assert_eq!(items, 1, "a caught bullet gives up exactly one item");
    }

    #[test]
    fn the_aura_quells_a_wild_spirit_and_doubles_what_hurts_it() {
        use crate::characters::SpiritType;
        let mut lane = lane();
        let position = lane.player.position + Vec2::new(0.0, -30.0);
        lane.wild
            .push(WildSpirit::entering(SpiritType::Wolf, position, 0.0));
        lane.step(
            &LaneInput {
                charge: true,
                ..LaneInput::idle()
            },
            Vec2::ZERO,
        );
        assert!(lane.wild[0].quelled, "the aura holds the spirit in place");
        assert_eq!(
            lane.wild[0].position, position,
            "a quelled spirit does not drift"
        );
        // A ten-point shot inside the aura takes twenty off the spirit.
        let health = lane.wild[0].health;
        lane.bullets
            .push(Bullet::new(position + Vec2::new(0.0, 2.0), Vec2::ZERO, 10));
        lane.step(
            &LaneInput {
                charge: true,
                ..LaneInput::idle()
            },
            Vec2::ZERO,
        );
        assert_eq!(
            lane.wild[0].health,
            health - 20,
            "a quelled spirit takes double damage"
        );
    }

    #[test]
    fn the_shot_comes_back_after_the_charge_is_released() {
        let mut lane = lane();
        for _ in 0..CHARGE_L1 + 2 {
            lane.step(
                &LaneInput {
                    charge: true,
                    ..LaneInput::idle()
                },
                Vec2::ZERO,
            );
        }
        lane.step(&LaneInput::idle(), Vec2::ZERO);
        let before = lane.bullets.iter().filter(|bullet| !bullet.sent).count();
        let firing = LaneInput {
            shot: true,
            ..LaneInput::idle()
        };
        lane.step(&firing, Vec2::ZERO);
        assert_eq!(
            lane.bullets.iter().filter(|bullet| !bullet.sent).count(),
            before,
            "the shot stays silent right after a release"
        );
        for _ in 0..CHARGE_RECOVERY {
            lane.step(&firing, Vec2::ZERO);
        }
        assert!(
            lane.bullets.iter().filter(|bullet| !bullet.sent).count() > before,
            "the shot resumes once the recovery is over"
        );
    }

    #[test]
    fn the_aura_is_as_wide_as_the_spirit_that_makes_it() {
        let wolf = aura_shape(crate::characters::SpiritType::Wolf);
        let otter = aura_shape(crate::characters::SpiritType::Otter);
        let eagle = aura_shape(crate::characters::SpiritType::Eagle);
        assert!(wolf.1 > wolf.0, "a wolf's aura reaches further up than across");
        assert!(otter.0 > otter.1, "an otter's is wider than it is tall");
        assert!(eagle.0 > wolf.0, "an eagle's reaches widest");
    }

    #[test]
    fn low_charge_stays_local() {
        let mut lane = lane();
        lane.player.gauge_max = GAUGE_MAX;
        lane.player.gauge = GAUGE_MAX;
        for _ in 0..CHARGE_L1 + 2 {
            lane.step(
                &LaneInput {
                    charge: true,
                    ..LaneInput::idle()
                },
                Vec2::ZERO,
            );
        }
        lane.step(&LaneInput::idle(), Vec2::ZERO);
        assert!(!lane
            .events
            .iter()
            .any(|event| matches!(event, LaneEvent::SendAttack { .. })));
    }

    #[test]
    fn spirits_cost_a_gauge_segment_and_shoot() {
        let mut lane = lane();
        let gauge = lane.player.gauge;
        lane.step(
            &LaneInput {
                spirit: true,
                ..LaneInput::idle()
            },
            Vec2::ZERO,
        );
        assert!(lane.player.gauge < gauge);
        assert!(!lane.spirits.is_empty());
        for _ in 0..30 {
            lane.step(&LaneInput::idle(), Vec2::ZERO);
        }
        assert!(lane
            .bullets
            .iter()
            .any(|bullet| bullet.kind == BulletKind::SpiritShot));
    }

    #[test]
    fn a_spirit_cannot_be_summoned_without_gauge() {
        let mut lane = lane();
        lane.player.gauge = 0.5;
        lane.step(
            &LaneInput {
                spirit: true,
                ..LaneInput::idle()
            },
            Vec2::ZERO,
        );
        assert!(lane.spirits.is_empty());
    }

    #[test]
    fn grazing_fills_the_gauge_and_scores() {
        let mut lane = lane();
        lane.player.gauge = 0.0;
        lane.player.invulnerable = 0;
        lane.bullets.push(
            Bullet::new(
                lane.player.position + Vec2::new(10.0, 0.0),
                Vec2::new(0.0, 0.1),
                10,
            )
            .with_radius(2.0)
            .hostile(),
        );
        let score = lane.score;
        lane.step(&LaneInput::idle(), Vec2::ZERO);
        assert!(lane.player.gauge > 0.0);
        assert!(lane.score > score);
    }

    #[test]
    fn a_sent_bullet_hurts_and_costs_gauge() {
        let mut lane = lane();
        lane.player.invulnerable = 0;
        lane.player.gauge = 3.0;
        let position = lane.player.position;
        lane.bullets.push(
            Bullet::new(position, Vec2::new(0.0, 0.0), 30)
                .with_radius(6.0)
                .hostile()
                .sent_by(1),
        );
        lane.step(&LaneInput::idle(), Vec2::ZERO);
        assert!(lane.player.gauge < 3.0);
        assert!(lane
            .events
            .iter()
            .any(|event| matches!(event, LaneEvent::PlayerHit { from_opponent: true })));
    }

    #[test]
    fn losing_all_lives_ends_the_run() {
        let mut lane = lane();
        lane.player.lives = 1;
        lane.player.gauge = 0.2;
        lane.player.invulnerable = 0;
        let position = lane.player.position;
        lane.bullets
            .push(Bullet::new(position, Vec2::new(0.0, 0.0), 30).hostile().sent_by(1));
        lane.step(&LaneInput::idle(), Vec2::ZERO);
        assert!(lane.game_over || lane.player.lives == 0);
    }

    #[test]
    fn kills_advance_the_phase_and_the_last_phase_is_a_boss() {
        let mut lane = lane();
        for _ in 0..KILLS_PER_PHASE {
            lane.on_enemy_kill(
                Enemy {
                    position: Vec2::ZERO,
                    velocity: Vec2::ZERO,
                    health: 1,
                    radius: 8.0,
                    color: 0,
                    fire_timer: 0,
                    fire_rate: 0,
                    score: 100,
                    boss: false,
                    killed_by_spirit: false,
                },
                false,
            );
        }
        assert_eq!(lane.phase, 2);
        while lane.phase < PHASES {
            for _ in 0..KILLS_PER_PHASE {
                lane.on_enemy_kill(
                    Enemy {
                        position: Vec2::ZERO,
                        velocity: Vec2::ZERO,
                        health: 1,
                        radius: 8.0,
                        color: 0,
                        fire_timer: 0,
                        fire_rate: 0,
                        score: 100,
                        boss: false,
                        killed_by_spirit: false,
                    },
                    false,
                );
            }
        }
        assert_eq!(lane.phase, PHASES);
        assert!(lane.boss_active, "the final phase must start a boss");
    }

    #[test]
    fn killing_the_final_boss_clears_the_run() {
        let mut lane = lane();
        lane.phase = PHASES;
        lane.boss_active = true;
        lane.on_enemy_kill(
            Enemy {
                position: Vec2::ZERO,
                velocity: Vec2::ZERO,
                health: 1,
                radius: 26.0,
                color: 0,
                fire_timer: 0,
                fire_rate: 0,
                score: 20_000,
                boss: true,
                killed_by_spirit: false,
            },
            true,
        );
        assert!(lane.cleared);
        assert!(!lane.boss_active);
        assert!(lane
            .events
            .iter()
            .any(|event| matches!(event, LaneEvent::Cleared)));
    }

    #[test]
    fn spirit_kills_spawn_an_ex_attack() {
        let mut lane = lane();
        lane.on_enemy_kill(
            Enemy {
                position: Vec2::ZERO,
                velocity: Vec2::ZERO,
                health: 1,
                radius: 8.0,
                color: 0,
                fire_timer: 0,
                fire_rate: 0,
                score: 100,
                boss: false,
                killed_by_spirit: true,
            },
            true,
        );
        assert!(lane
            .events
            .iter()
            .any(|event| matches!(event, LaneEvent::SendEx { .. })));
    }

    #[test]
    fn chains_multiply_score_and_reset_after_the_window() {
        let mut lane = lane();
        let base = lane.score;
        for _ in 0..CHAIN_BONUS {
            lane.on_enemy_kill(
                Enemy {
                    position: Vec2::ZERO,
                    velocity: Vec2::ZERO,
                    health: 1,
                    radius: 8.0,
                    color: 0,
                    fire_timer: 0,
                    fire_rate: 0,
                    score: 100,
                    boss: false,
                    killed_by_spirit: false,
                },
                false,
            );
        }
        assert_eq!(lane.chain, CHAIN_BONUS);
        assert!(lane.score > base);
        assert!(lane
            .events
            .iter()
            .any(|event| matches!(event, LaneEvent::SendBonus { .. })));
        for _ in 0..CHAIN_WINDOW + 2 {
            lane.step_chain_for_test();
        }
        assert_eq!(lane.chain, 0);
    }

    impl Lane {
        fn step_chain_for_test(&mut self) {
            self.step_chain();
        }

        fn spawn_enemy_for_test(&mut self) {
            self.spawn_enemy();
        }

        fn step_spirits_for_test(&mut self) {
            self.step_spirits();
        }

        /// Tames one more spirit of the wolf kind, the way a shot landing would.
        fn on_spirit_tamed_for_test(&mut self) {
            self.on_spirit_tamed(crate::characters::SpiritType::Wolf, Vec2::new(120.0, 160.0));
        }

        fn first_incoming_damage(&self) -> i32 {
            self.incoming.first().map(|attack| attack.damage).unwrap_or(0)
        }
    }

    #[test]
    fn an_incoming_attack_arrives_after_its_delay() {
        let mut lane = lane();
        lane.player.invulnerable = 999;
        lane.receive_attack(PendingKindPublic::Volley, 4, 40);
        for _ in 0..80 {
            lane.step(&LaneInput::idle(), Vec2::ZERO);
        }
        assert!(lane.bullets.iter().any(|bullet| bullet.sent));
    }

    #[test]
    fn the_contract_card_weakens_sent_attacks() {
        let mut normal = Lane::new(0, CharacterId::Reimu, AbilityCard::GrazeGauge, 1);
        let mut guarded = Lane::new(0, CharacterId::Yachie, AbilityCard::Contract, 1);
        normal.receive_attack(PendingKindPublic::Volley, 4, 100);
        guarded.receive_attack(PendingKindPublic::Volley, 4, 100);
        assert!(guarded.first_incoming_damage() < normal.first_incoming_damage());
    }

    #[test]
    fn the_checksum_tracks_the_simulation() {
        let mut lane = lane();
        let before = lane.checksum();
        for _ in 0..30 {
            lane.step(
                &LaneInput {
                    shot: true,
                    ..LaneInput::idle()
                },
                Vec2::ZERO,
            );
        }
        assert_ne!(before, lane.checksum());
    }

    #[test]
    fn two_lanes_with_the_same_seed_stay_identical() {
        let mut first = lane();
        let mut second = lane();
        for _ in 0..400 {
            let input = LaneInput {
                shot: true,
                left: true,
                ..LaneInput::idle()
            };
            first.step(&input, Vec2::ZERO);
            second.step(&input, Vec2::ZERO);
        }
        assert_eq!(first.checksum(), second.checksum());
    }

    #[test]
    fn the_player_cannot_leave_the_field() {
        let mut lane = lane();
        for _ in 0..200 {
            lane.step(
                &LaneInput {
                    left: true,
                    up: true,
                    ..LaneInput::idle()
                },
                Vec2::ZERO,
            );
        }
        assert!(lane.player.position.x >= FIELD_LEFT);
        assert!(lane.player.position.y >= FIELD_TOP);
        for _ in 0..400 {
            lane.step(
                &LaneInput {
                    right: true,
                    down: true,
                    ..LaneInput::idle()
                },
                Vec2::ZERO,
            );
        }
        assert!(lane.player.position.x <= FIELD_RIGHT);
        assert!(lane.player.position.y <= FIELD_BOTTOM);
    }

    /// A profiling harness, not a correctness test: it prints what a lane's frame costs on
    /// this machine. Run with
    /// `cargo test --release -p tha-th19 a_frame -- --ignored --nocapture`.
    ///
    /// Two runs, because the two are not the same frame: with the charge held the aura is
    /// open but the shot is silent, and the aura thins the field; with the shot held there
    /// are more bullets to move. Neither is a number to quote without the other.
    #[test]
    #[ignore = "profiling harness, run with --release --ignored --nocapture"]
    fn a_frame_costs_what_it_costs() {
        let frames = 5_000;
        for (label, charge) in [("shot", false), ("charge+aura", true)] {
            let mut lane = lane();
            let start = std::time::Instant::now();
            for _ in 0..frames {
                lane.player.invulnerable = 4;
                lane.step(
                    &LaneInput {
                        shot: true,
                        charge,
                        ..LaneInput::idle()
                    },
                    Vec2::ZERO,
                );
            }
            let elapsed = start.elapsed();
            println!(
                "tha19 [{label}]: {frames} frames in {:.1} ms, {:.1} us/frame, at the end bullets {}, enemies {}, spirits {}, wild {}",
                elapsed.as_secs_f64() * 1_000.0,
                elapsed.as_secs_f64() * 1_000_000.0 / frames as f64,
                lane.bullets.len(),
                lane.enemies.len(),
                lane.spirits.len(),
                lane.wild.len()
            );
        }
    }

    #[test]
    fn the_lane_knows_who_each_phase_is_against() {
        let lane = lane();
        let opponent = lane.phase_opponent().expect("phase one has an opponent");
        assert_ne!(opponent, CharacterId::Reimu, "nobody fights themselves");
        assert_eq!(lane.route.opponent(1), Some(opponent));
        assert!(lane.boss_name().is_none(), "no boss yet");
    }

    #[test]
    fn the_boss_is_the_last_name_on_the_route_in_their_own_colour() {
        let mut lane = lane();
        lane.phase = crate::world::PHASES;
        lane.spawn_enemy_for_test();
        let boss = lane.enemies.iter().find(|enemy| enemy.boss).expect("a boss");
        let expected = lane.route.final_opponent();
        assert_eq!(lane.boss_character, Some(expected));
        assert_eq!(boss.color, expected.profile().color);
        assert_eq!(lane.boss_name(), Some(expected.profile().name));
    }

    #[test]
    fn wild_spirits_wander_onto_the_field() {
        let mut lane = Lane::new(0, CharacterId::Reimu, CharacterId::Reimu.profile().cards[0], 3);
        assert!(lane.wild.is_empty());
        for _ in 0..crate::taming::SPAWN_INTERVAL / 2 + 2 {
            lane.step(&LaneInput::idle(), Vec2::ZERO);
        }
        assert_eq!(lane.wild.len(), 1, "one spirit wandered in");
        assert!(lane.wild[0].position.y > -20.0, "and it is drifting downwards");
    }

    #[test]
    fn shooting_a_spirit_tames_it_and_it_joins_the_fight() {
        let mut lane = Lane::new(0, CharacterId::Reimu, CharacterId::Reimu.profile().cards[0], 11);
        lane.player.invulnerable = 999;
        // Put a spirit right in front of the player and shoot it down.
        let spawn = lane.player.position + Vec2::new(0.0, -40.0);
        lane.wild.push(crate::taming::WildSpirit::entering(
            crate::characters::SpiritType::Wolf,
            spawn,
            0.0,
        ));
        let mut frames = 0;
        while lane.ledger.tamed() == 0 && frames < 120 {
            lane.step(
                &LaneInput {
                    shot: true,
                    ..LaneInput::idle()
                },
                Vec2::ZERO,
            );
            frames += 1;
        }
        assert!(lane.ledger.tamed() >= 1, "the spirit submitted");
        assert!(lane.ledger.owned() >= 1);
        assert!(lane.spirits.iter().any(|spirit| spirit.tamed), "it now fights");
        assert!(lane.wild.iter().all(|spirit| spirit.health > 0), "it left the wild list");
    }

    #[test]
    fn taming_two_spirits_raises_the_level_and_the_field_flashes() {
        let mut lane = Lane::new(0, CharacterId::Reimu, CharacterId::Reimu.profile().cards[0], 5);
        lane.ledger.record_tame();
        lane.on_spirit_tamed_for_test();
        assert_eq!(lane.ledger.level(), 1);
        assert!(lane.flash > 0, "the level-up is visible");
    }

    #[test]
    fn a_tamed_spirit_hits_harder_than_a_summoned_one() {
        let mut lane = Lane::new(0, CharacterId::Reimu, CharacterId::Reimu.profile().cards[0], 9);
        lane.ledger.record_tame();
        lane.ledger.record_tame();
        lane.spirits.clear();
        lane.spirits.push(Spirit {
            position: Vec2::new(120.0, 200.0),
            velocity: Vec2::ZERO,
            kind: crate::characters::SpiritType::Wolf,
            life: 100,
            fire_timer: 1,
            tamed: true,
        });
        lane.step_spirits_for_test();
        let tamed_damage = lane
            .bullets
            .iter()
            .filter(|bullet| bullet.kind == BulletKind::SpiritShot)
            .map(|bullet| bullet.damage)
            .max()
            .unwrap_or(0);
        assert!(tamed_damage > 55, "level 1 tamed spirit hits harder, got {tamed_damage}");
    }

    #[test]
    fn an_owned_spirit_leaving_the_field_lowers_the_owned_count() {
        let mut lane = Lane::new(0, CharacterId::Reimu, CharacterId::Reimu.profile().cards[0], 13);
        lane.ledger.record_tame();
        lane.spirits.clear();
        lane.spirits.push(Spirit {
            position: Vec2::new(120.0, -60.0),
            velocity: Vec2::ZERO,
            kind: crate::characters::SpiritType::Otter,
            life: 0,
            fire_timer: 10,
            tamed: true,
        });
        lane.step_spirits_for_test();
        assert_eq!(lane.ledger.owned(), 0);
        assert_eq!(lane.ledger.level(), 0, "the level was never earned");
    }
}
