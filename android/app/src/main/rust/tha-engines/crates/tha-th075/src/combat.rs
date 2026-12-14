//! Touhou 07.5's fight simulation: fighters, states, hit resolution and rounds.
//!
//! The rules implemented here come from the documented mechanics of *Immaterial and
//! Missing Power* (sources in `docs/engines/TH075.md`):
//!
//! * two health bars of 10 000 each per life; emptying a bar ends the round, emptying
//!   both costs a life;
//! * spirit powers projectiles, specials, blocking and air blocking, refills after a
//!   pause in use, and running dry locks the character out until it is full again;
//! * guarding means holding back; low attacks need a crouching guard, jump attacks and
//!   overheads need a standing guard, and blocking the wrong way costs health and a lot
//!   of spirit;
//! * dashing and super jumping graze projectiles;
//! * Sign Power (0-9) accumulates from damage and pays for one spell declaration per
//!   round, which heals the recoverable (red) part of the health bar;
//! * 22C spends a bomb for an invulnerable close-range strike;
//! * a hit turns the victim's in-flight projectiles into spirit items for the attacker.
//!
//! Frame data lives in `moves.rs`; the numbers there are this engine's tuning, not the
//! original's (the original's are not public).

use crate::characters::{CharacterId, ProjectileStyle};
use crate::command::CommandBuffer;
use crate::moves::{self, GuardKind, HitEffect, MoveDef, MoveId, MoveSound, ProjectileSpec};
use tha_core::input::{button, InputState};
use tha_core::math::{circles_overlap, Rect, Vec2};
use tha_core::rng::Rng;

// ── Stage geometry and constants ───────────────────────────────────────────────

/// Y of the stage floor, in canvas pixels.
pub const GROUND_Y: f32 = 404.0;
/// Logical stage width. The camera follows the fighters inside it.
pub const WORLD_WIDTH: f32 = 960.0;
/// Fighters cannot walk past these x values.
pub const STAGE_LEFT: f32 = 44.0;
pub const STAGE_RIGHT: f32 = WORLD_WIDTH - 44.0;
/// Canvas size the engine draws into.
pub const VIEW_WIDTH: u32 = 640;
pub const VIEW_HEIGHT: u32 = 480;
/// Health in one bar.
pub const MAX_HEALTH: i32 = 10_000;
/// Bars per life, as in the original.
pub const BARS_PER_LIFE: u8 = 2;
/// Lives per player in versus modes.
pub const DEFAULT_LIVES: u8 = 2;
/// Spirit gauge capacity.
pub const SPIRIT_MAX: f32 = 1.0;
/// Spirit a correct ground block costs.
pub const BLOCK_SPIRIT_COST: f32 = 0.06;
/// Spirit an air block costs.
pub const AIR_BLOCK_SPIRIT_COST: f32 = 0.10;
/// Spirit a *wrong* block costs.
pub const WRONG_BLOCK_SPIRIT_COST: f32 = 0.34;
/// Frames without using spirit before it starts refilling.
pub const SPIRIT_IDLE_FRAMES: u32 = 54;
/// Spirit refilled per frame once refilling has started.
pub const SPIRIT_REFILL_PER_FRAME: f32 = 0.012;
/// Spell declaration timer: base frames plus frames per point of Sign Power.
pub const SPELL_TIMER_BASE: u32 = 120;
pub const SPELL_TIMER_PER_SIGN: u32 = 45;
/// Round length in frames (99 seconds, the original's default).
pub const ROUND_FRAMES: u32 = 99 * 60;
/// Frames the round banner shows before the next round.
pub const ROUND_BANNER_FRAMES: u32 = 100;
/// Frames the intro shows before control is handed over.
pub const INTRO_FRAMES: u32 = 80;
/// Fighter collision half-width used for pushback.
pub const BODY_HALF_WIDTH: f32 = 20.0;

/// Which branch of the state machine a fighter is in.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum State {
    Idle,
    Walk,
    Crouch,
    JumpSquat,
    Airborne,
    Dash,
    AirDash,
    Attack,
    Hitstun,
    Blockstun,
    GuardCrushed,
    Knockdown,
    Wakeup,
    SpellDeclare,
    Defeated,
    RoundWin,
    Intro,
}

impl State {
    pub fn is_actionable(self) -> bool {
        matches!(
            self,
            State::Idle
                | State::Walk
                | State::Crouch
                | State::Airborne
                | State::Dash
                | State::AirDash
                | State::JumpSquat
        )
    }

    pub fn is_knocked_down(self) -> bool {
        matches!(
            self,
            State::Hitstun | State::Blockstun | State::GuardCrushed | State::Knockdown | State::Wakeup
        )
    }
}

/// A declared spell card.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct DeclaredSpell {
    /// 0 = first sign (first bar), 1 = second sign.
    pub spell_index: u8,
    pub timer: u32,
    pub uses: u8,
}

/// The move a fighter is performing.
#[derive(Clone, Copy, Debug)]
pub struct ActiveMove {
    pub id: MoveId,
    pub def: MoveDef,
    pub frame: u32,
    pub connected: bool,
    pub spawned: bool,
}

impl ActiveMove {
    pub fn new(id: MoveId, def: MoveDef) -> ActiveMove {
        ActiveMove {
            id,
            def,
            frame: 0,
            connected: false,
            spawned: false,
        }
    }
}

/// One fighter.
pub struct Fighter {
    pub slot: usize,
    pub character: CharacterId,
    pub x: f32,
    pub y: f32,
    pub vx: f32,
    pub vy: f32,
    /// +1 faces right, -1 faces left.
    pub facing: i8,
    pub state: State,
    pub state_frames: u32,
    pub airborne: bool,
    pub crouching: bool,
    pub health: i32,
    /// Recoverable part of the health lost in the current bar.
    pub red_health: i32,
    pub bars: u8,
    pub lives: u8,
    pub spirit: f32,
    pub spirit_drained: bool,
    pub spirit_idle_frames: u32,
    pub sign_power: u8,
    pub sign_gauge: f32,
    pub bombs: u8,
    pub declared: Option<DeclaredSpell>,
    pub declared_this_round: bool,
    pub move_state: Option<ActiveMove>,
    pub invuln: u32,
    pub jumps_left: u8,
    pub air_dashes_left: u8,
    pub combos_taken: u16,
    pub hitstop: u32,
    pub graze_frames: u32,
    pub blocking: bool,
    pub guard_crouching: bool,
    pub commands: CommandBuffer,
    pub damage_dealt: i32,
    pub hits_taken: u32,
    pub airtime: u32,
    pub crash_stun: u32,
    pub hitstun: u32,
    pub blockstun: u32,
    /// Frames left in a dash and the direction it travels.
    pub dash_frames_left: u32,
    pub dash_direction: f32,
    /// Spell aura, drawn by the renderer while a declaration is active.
    pub spell_aura: u32,
    /// Set when a move started this frame, drained by the battle for sound.
    pub pending_sound: Option<MoveSound>,
    /// Projectile a move wants spawned this frame, drained by the battle.
    pub pending_projectile: Option<(MoveDef, ProjectileSpec)>,
    /// Spell declaration or use that happened this frame.
    pub pending_spell_event: Option<SpellEventKind>,
}

/// Which spell event happened.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SpellEventKind {
    Declared,
    Used,
}

impl Fighter {
    pub fn new(slot: usize, character: CharacterId, lives: u8) -> Fighter {
        let facing = if slot == 0 { 1 } else { -1 };
        let x = if slot == 0 { 300.0 } else { WORLD_WIDTH - 300.0 };
        Fighter {
            slot,
            character,
            x,
            y: GROUND_Y,
            vx: 0.0,
            vy: 0.0,
            facing,
            state: State::Idle,
            state_frames: 0,
            airborne: false,
            crouching: false,
            health: MAX_HEALTH,
            red_health: 0,
            bars: BARS_PER_LIFE,
            lives,
            spirit: SPIRIT_MAX,
            spirit_drained: false,
            spirit_idle_frames: 0,
            sign_power: 0,
            sign_gauge: 0.0,
            bombs: 2,
            declared: None,
            declared_this_round: false,
            move_state: None,
            invuln: 0,
            jumps_left: 2,
            air_dashes_left: character.profile().air_dashes,
            combos_taken: 0,
            hitstop: 0,
            graze_frames: 0,
            blocking: false,
            guard_crouching: false,
            commands: CommandBuffer::new(),
            damage_dealt: 0,
            hits_taken: 0,
            airtime: 0,
            crash_stun: 0,
            hitstun: 0,
            blockstun: 0,
            dash_frames_left: 0,
            dash_direction: 1.0,
            spell_aura: 0,
            pending_sound: None,
            pending_projectile: None,
            pending_spell_event: None,
        }
    }

    pub fn profile(&self) -> &'static crate::characters::CharacterProfile {
        self.character.profile()
    }

    /// Hurtbox in world space, which changes with stance.
    pub fn hurtbox(&self) -> Rect {
        if self.state == State::Knockdown {
            Rect::from_center(self.x, self.y - 12.0, 60.0, 26.0)
        } else if self.crouching && !self.airborne {
            Rect::from_center(self.x, self.y - 30.0, 44.0, 60.0)
        } else if self.airborne {
            Rect::from_center(self.x, self.y - 40.0, 42.0, 76.0)
        } else {
            Rect::from_center(self.x, self.y - 50.0, 44.0, 96.0)
        }
    }

    pub fn is_invulnerable(&self) -> bool {
        self.invuln > 0
            || matches!(
                self.state,
                State::Defeated | State::RoundWin | State::Wakeup
            )
    }

    /// True while dashing, airdashing or super jumping, i.e. grazing projectiles.
    pub fn is_grazing(&self) -> bool {
        self.graze_frames > 0 || matches!(self.state, State::Dash | State::AirDash)
    }

    pub fn can_act(&self) -> bool {
        self.move_state.is_none() && self.hitstop == 0 && self.state.is_actionable()
    }

    /// Spends spirit, refusing when there is not enough or the gauge is locked.
    pub fn spend_spirit(&mut self, amount: f32) -> bool {
        if amount <= 0.0 {
            return true;
        }
        if self.spirit_drained || self.spirit + 1.0e-6 < amount {
            return false;
        }
        self.spirit -= amount;
        self.spirit_idle_frames = 0;
        if self.spirit <= 0.0 {
            self.spirit = 0.0;
            self.spirit_drained = true;
        }
        true
    }

    pub fn add_spirit(&mut self, amount: f32) {
        self.spirit = (self.spirit + amount).clamp(0.0, SPIRIT_MAX);
        if self.spirit_drained && self.spirit >= SPIRIT_MAX - 1.0e-4 {
            self.spirit_drained = false;
        }
    }

    pub fn add_sign(&mut self, gauge: f32) {
        if self.declared_this_round {
            return;
        }
        self.sign_gauge += gauge.max(0.0);
        while self.sign_gauge >= 1.0 && self.sign_power < 9 {
            self.sign_gauge -= 1.0;
            self.sign_power += 1;
        }
        if self.sign_power >= 9 {
            self.sign_gauge = self.sign_gauge.clamp(0.0, 0.999);
        }
    }

    pub fn apply_damage(&mut self, damage: i32) -> i32 {
        let applied = damage.max(0).min(self.health);
        self.health -= applied;
        self.red_health = (self.red_health + applied).min(MAX_HEALTH);
        self.hits_taken = self.hits_taken.saturating_add(1);
        applied
    }

    fn enter(&mut self, state: State) {
        self.state = state;
        self.state_frames = 0;
        self.move_state = None;
        self.blocking = false;
        self.crouching = false;
        self.dash_frames_left = 0;
    }

    /// Restores a fresh bar and neutral state at the start of a round.
    fn begin_round(&mut self) {
        self.health = MAX_HEALTH;
        self.red_health = 0;
        self.spirit = SPIRIT_MAX;
        self.spirit_drained = false;
        self.spirit_idle_frames = 0;
        self.sign_gauge = 0.0;
        self.sign_power = 0;
        self.declared = None;
        self.declared_this_round = false;
        self.move_state = None;
        self.hitstop = 0;
        self.invuln = 0;
        self.graze_frames = 0;
        self.combos_taken = 0;
        self.crash_stun = 0;
        self.hitstun = 0;
        self.blockstun = 0;
        self.airborne = false;
        self.crouching = false;
        self.vx = 0.0;
        self.vy = 0.0;
        self.y = GROUND_Y;
        self.dash_frames_left = 0;
        self.spell_aura = 0;
        self.pending_sound = None;
        self.pending_projectile = None;
        self.pending_spell_event = None;
        self.commands.clear();
        self.state = State::Intro;
        self.state_frames = 0;
        self.jumps_left = 2;
        self.air_dashes_left = self.character.profile().air_dashes;
        if self.bombs < 2 {
            self.bombs = 2;
        }
    }

    /// Gravity, ground contact and stage bounds.
    fn apply_physics(&mut self) {
        if self.airborne {
            self.vy += self.profile().gravity;
            self.airtime = self.airtime.saturating_add(1);
        }
        self.x = (self.x + self.vx).clamp(STAGE_LEFT, STAGE_RIGHT);
        self.y += self.vy;
        if self.y >= GROUND_Y {
            self.y = GROUND_Y;
            if self.airborne {
                self.airborne = false;
                self.jumps_left = 2;
                self.air_dashes_left = self.profile().air_dashes;
                self.airtime = 0;
                match self.state {
                    State::Airborne | State::AirDash | State::JumpSquat => {
                        self.state = State::Idle;
                        self.state_frames = 0;
                    }
                    State::Hitstun => {
                        self.state = State::Knockdown;
                        self.state_frames = 0;
                    }
                    _ => {}
                }
            }
            self.vy = 0.0;
            if self.state != State::Dash {
                self.vx *= 0.72;
            }
        }
    }

    // ── Moving forward through one frame ──────────────────────────────────────

    /// Advances the fighter by one frame: timers, then input, then physics.
    fn step(&mut self, frame: u64, input: &InputState, opponent_x: f32) {
        self.commands.record(
            frame,
            tha_core::input::numpad_direction(input.held_mask()),
            input.pressed_mask(),
        );
        self.blocking = false;
        self.crouching = false;
        self.spell_aura = self.spell_aura.saturating_sub(1);

        if self.state == State::SpellDeclare {
            self.state_frames = self.state_frames.saturating_add(1);
            if self.state_frames >= 8 {
                self.invuln = self.invuln.max(1);
            }
            self.vx *= 0.7;
            self.apply_physics();
            if self.state_frames >= 30 {
                self.enter(State::Idle);
            }
            return;
        }

        match self.state {
            State::Intro | State::RoundWin | State::Defeated => {
                self.vx = 0.0;
                self.apply_physics();
                return;
            }
            State::Hitstun => {
                self.state_frames = self.state_frames.saturating_add(1);
                if self.hitstun > 0 {
                    self.hitstun -= 1;
                }
                self.apply_physics();
                if self.hitstun == 0 && !self.airborne {
                    self.combos_taken = 0;
                    self.enter(State::Idle);
                }
                return;
            }
            State::Blockstun => {
                self.state_frames = self.state_frames.saturating_add(1);
                if self.blockstun > 0 {
                    self.blockstun -= 1;
                }
                self.apply_physics();
                if self.blockstun == 0 && !self.airborne {
                    self.enter(State::Idle);
                }
                return;
            }
            State::GuardCrushed => {
                self.state_frames = self.state_frames.saturating_add(1);
                if self.crash_stun > 0 {
                    self.crash_stun -= 1;
                }
                self.vx *= 0.9;
                self.apply_physics();
                if self.crash_stun == 0 {
                    self.enter(State::Idle);
                }
                return;
            }
            State::Knockdown => {
                self.state_frames = self.state_frames.saturating_add(1);
                self.vx *= 0.85;
                self.apply_physics();
                if !self.airborne && self.state_frames > 22 {
                    self.enter(State::Wakeup);
                    self.invuln = 14;
                }
                return;
            }
            State::Wakeup => {
                self.state_frames = self.state_frames.saturating_add(1);
                self.apply_physics();
                if self.state_frames >= 16 {
                    self.enter(State::Idle);
                }
                return;
            }
            _ => {}
        }

        if self.move_state.is_some() {
            self.advance_move(input);
            return;
        }

        // Face the opponent whenever nothing interrupts.
        if !self.airborne {
            self.facing = if opponent_x >= self.x { 1 } else { -1 };
        }
        self.handle_free_input(frame, input, opponent_x);
    }

    fn advance_move(&mut self, input: &InputState) {
        let mut finished = false;
        if let Some(active) = self.move_state.as_mut() {
            active.frame = active.frame.saturating_add(1);
            let def = active.def;
            let frame = active.frame;
            if def.projectile.is_some() && !active.spawned && frame >= def.startup {
                active.spawned = true;
                if let Some(spec) = def.projectile {
                    self.pending_projectile = Some((def, spec));
                }
            }
            if def.is_cancel_window(frame) && !def.cancels.is_empty() {
                if let Some(next) = cancel_target(input, def.cancels) {
                    if let Some(next_def) = moves::move_def(self.character, next) {
                        if self.spirit_drained || self.spirit + 1.0e-6 >= next_def.spirit_cost {
                            self.spirit -= next_def.spirit_cost.min(self.spirit);
                            self.move_state = Some(ActiveMove::new(next, next_def));
                            self.pending_sound = Some(next_def.sound);
                            return;
                        }
                    }
                }
            }
            if frame >= def.total_frames() {
                finished = true;
            }
        }
        if finished {
            self.move_state = None;
            self.state = if self.airborne {
                State::Airborne
            } else {
                State::Idle
            };
            self.state_frames = 0;
        }
        self.apply_physics();
    }

    /// Starts `id` with its definition. Public so training mode and the test suite can
    /// put a fighter into a specific move without simulating the input that selects it.
    pub fn start_move(&mut self, id: MoveId, def: MoveDef) {
        self.move_state = Some(ActiveMove::new(id, def));
        self.state = State::Attack;
        self.state_frames = 0;
        if def.invuln > 0 {
            self.invuln = self.invuln.max(def.invuln);
        }
        self.pending_sound = Some(def.sound);
    }

    fn start_dash(&mut self, direction: f32) {
        self.state = State::Dash;
        self.state_frames = 0;
        self.dash_direction = direction;
        self.dash_frames_left = self.profile().dash_frames;
        self.graze_frames = self.profile().dash_frames;
        self.vx = self.profile().dash_speed * direction;
    }

    /// Declares the character's spell card for this round, healing the recoverable part
    /// of the health bar. Public for the same reason as [`Fighter::start_move`].
    pub fn start_spell_declaration(&mut self) {
        let spell_index = if self.bars >= BARS_PER_LIFE { 0u8 } else { 1u8 };
        let uses = self.sign_power.clamp(1, 3);
        let timer = SPELL_TIMER_BASE + SPELL_TIMER_PER_SIGN * u32::from(uses);
        self.health = (self.health + self.red_health).min(MAX_HEALTH);
        self.red_health = 0;
        self.declared = Some(DeclaredSpell {
            spell_index,
            timer,
            uses,
        });
        self.declared_this_round = true;
        self.spell_aura = 90;
        self.enter(State::SpellDeclare);
        self.invuln = 0;
        self.pending_spell_event = Some(SpellEventKind::Declared);
    }

    fn use_spell(&mut self, first_sign: bool) {
        let declared = match self.declared {
            Some(declared) => declared,
            None => return,
        };
        if declared.uses == 0 || self.sign_power == 0 {
            return;
        }
        let index = if first_sign { 0usize } else { 1usize };
        let spell = self.profile().spells[index];
        if !self.spend_spirit(spell.spirit_cost) {
            return;
        }
        let id = if index == 0 {
            MoveId::SpellFirst
        } else {
            MoveId::SpellSecond
        };
        if let Some(def) = moves::move_def(self.character, id) {
            self.sign_power = self.sign_power.saturating_sub(spell.sign_cost.max(1));
            let mut declared = declared;
            declared.uses = declared.uses.saturating_sub(1);
            self.declared = Some(declared);
            self.start_move(id, def);
            self.spell_aura = 120;
            self.pending_spell_event = Some(SpellEventKind::Used);
        }
    }

    /// Handles a fighter with no move running.
    fn handle_free_input(&mut self, frame: u64, input: &InputState, opponent_x: f32) {
        // Dash frames keep their momentum; the dash ends on its own timer.
        if self.state == State::Dash && self.dash_frames_left > 0 {
            self.dash_frames_left -= 1;
            self.vx = self.profile().dash_speed * self.dash_direction;
            self.graze_frames = self.graze_frames.max(1);
            if input.held(button::LEFT | button::RIGHT) {
                let direction = if input.held(button::RIGHT) { 1.0 } else { -1.0 };
                self.dash_direction = direction;
            }
            // Dash attacks are available; anything else has to wait for the dash to end.
            if let Some((id, def)) = self.dash_attack(input) {
                if self.spirit + 1.0e-6 >= def.spirit_cost && !self.spirit_drained {
                    self.spend_spirit(def.spirit_cost);
                    self.start_move(id, def);
                }
                return;
            }
            if self.dash_frames_left == 0 {
                self.state = State::Idle;
                self.state_frames = 0;
                self.vx *= 0.5;
            }
            self.apply_physics();
            return;
        }

        let digit = tha_core::input::numpad_direction(input.held_mask());
        let back = tha_core::input::is_back_direction(digit, self.facing);
        if back && !self.airborne {
            self.blocking = true;
            self.guard_crouching = tha_core::input::is_crouching(digit);
        } else if back && self.airborne && self.spirit > 0.05 {
            self.blocking = true;
        }

        // 22D declares a spell card, once per round, for at least one Sign Power.
        if input.pressed(button::D)
            && self.commands.double_tap_any(2, frame)
            && !self.declared_this_round
            && self.sign_power >= 1
            && !self.airborne
        {
            self.start_spell_declaration();
            return;
        }

        // 236D / 214D use the declared spell.
        if input.pressed(button::D) && self.declared.is_some() && !self.airborne {
            let first = self
                .commands
                .motion_completed(crate::characters::Motion::QuarterForward, frame);
            let second = self
                .commands
                .motion_completed(crate::characters::Motion::QuarterBack, frame);
            if first || second {
                self.use_spell(first);
                return;
            }
        }

        // 22C spends a bomb.
        if input.pressed(button::C) && self.commands.double_tap_any(2, frame) && self.bombs > 0 {
            if let Some(def) = moves::move_def(self.character, MoveId::Bomb) {
                self.bombs -= 1;
                self.start_move(MoveId::Bomb, def);
                return;
            }
        }

        // Specials: motion plus A, B or C.
        let profile = self.profile();
        let motions = [
            profile.specials[0].motion,
            profile.specials[1].motion,
            profile.specials[2].motion,
        ];
        if let Some((index, strength)) =
            self.commands
                .special_input(frame, input.pressed_mask(), &motions)
        {
            let special = profile.specials[index];
            if let Some(mut def) = moves::move_def(self.character, MoveId::Special(index as u8)) {
                def.damage = special.damage_for(strength);
                if !self.spirit_drained
                    && self.spirit + 1.0e-6 >= def.spirit_cost
                    && !self.airborne
                {
                    self.spend_spirit(def.spirit_cost);
                    self.start_move(MoveId::Special(index as u8), def);
                    return;
                }
            }
        }

        // Dashes: a double tap, or D plus a horizontal direction.
        let forward_digit: u8 = if self.facing > 0 { 6 } else { 4 };
        let back_digit: u8 = if self.facing > 0 { 4 } else { 6 };
        let horizontal = input.held(button::LEFT | button::RIGHT);
        let d_dash = input.pressed(button::D) && horizontal;
        if !self.airborne {
            if (self.commands.double_tap(forward_digit, frame) || d_dash) && horizontal {
                let direction = if input.held(button::RIGHT) { 1.0 } else { -1.0 };
                self.start_dash(direction);
                return;
            }
            if self.commands.double_tap(back_digit, frame) {
                let direction = if input.held(button::RIGHT) { 1.0 } else { -1.0 };
                self.start_dash(direction);
                return;
            }
        } else if self.air_dashes_left > 0 && (d_dash || self.commands.double_tap(forward_digit, frame) || self.commands.double_tap(back_digit, frame)) && horizontal {
            self.air_dashes_left -= 1;
            self.state = State::AirDash;
            self.state_frames = 0;
            self.graze_frames = 12;
            self.vx = if input.held(button::RIGHT) { 7.5 } else { -7.5 };
            self.vy = -1.2;
            return;
        }

        // Jumping.
        if input.pressed(button::UP) && !self.airborne {
            let super_jump = self.commands.double_tap_any(8, frame)
                || self.commands.double_tap_any(9, frame)
                || self.commands.double_tap_any(7, frame);
            self.state = State::JumpSquat;
            self.airborne = true;
            self.state_frames = 0;
            self.vy = self.profile().jump_velocity * if super_jump { 1.12 } else { 1.0 };
            self.vx = if input.held(button::LEFT) {
                -4.6
            } else if input.held(button::RIGHT) {
                4.6
            } else {
                0.0
            };
            self.jumps_left = self.jumps_left.saturating_sub(1);
            if super_jump {
                self.graze_frames = 16;
            }
            return;
        }
        if input.pressed(button::UP) && self.airborne && self.jumps_left > 0 {
            self.vy = self.profile().jump_velocity * 0.88;
            self.jumps_left -= 1;
            return;
        }

        // Attacks.
        if let Some((id, def)) = self.pick_attack(frame, input, opponent_x) {
            if !self.spirit_drained && self.spirit + 1.0e-6 >= def.spirit_cost {
                self.spend_spirit(def.spirit_cost);
                self.start_move(id, def);
            }
            return;
        }

        // Movement.
        if !self.airborne {
            if input.held(button::DOWN) {
                self.state = State::Crouch;
                self.crouching = true;
                self.vx *= 0.6;
            } else if horizontal {
                let direction = if input.held(button::RIGHT) { 1.0 } else { -1.0 };
                let forward = direction * self.facing as f32 > 0.0;
                self.state = State::Walk;
                self.vx = if forward {
                    direction * self.profile().walk_speed
                } else {
                    direction * self.profile().back_speed
                };
            } else {
                self.state = State::Idle;
                self.vx *= 0.6;
            }
        }
        self.apply_physics();
    }

    /// The dash attack a button press selects, if any.
    fn dash_attack(&self, input: &InputState) -> Option<(MoveId, MoveDef)> {
        let down = input.held(button::DOWN);
        let id = if input.pressed(button::A) {
            if down { MoveId::DashTwoA } else { MoveId::DashA }
        } else if input.pressed(button::B) {
            if down { MoveId::DashTwoB } else { MoveId::DashB }
        } else {
            return None;
        };
        moves::move_def(self.character, id).map(|def| (id, def))
    }

    /// Chooses the attack a button press maps to, honouring the close/far split.
    fn pick_attack(&self, frame: u64, input: &InputState, opponent_x: f32) -> Option<(MoveId, MoveDef)> {
        let distance = (opponent_x - self.x).abs();
        let close = distance < 100.0;
        let holding_forward = (input.held(button::RIGHT) && self.facing > 0)
            || (input.held(button::LEFT) && self.facing < 0);
        let down = input.held(button::DOWN);
        let guard_crush = self.commands.double_tap_any(2, frame);

        let choice = if input.pressed(button::A) {
            if self.airborne {
                if down && moves::has_air_down_fa(self.character) {
                    Some(MoveId::AirDownA)
                } else {
                    Some(MoveId::AirA)
                }
            } else if guard_crush {
                Some(MoveId::GuardCrushA)
            } else if close {
                Some(if down {
                    MoveId::TwoA
                } else if holding_forward {
                    MoveId::SixA
                } else {
                    MoveId::A
                })
            } else {
                Some(self.far_variant(MoveId::FarA, down, holding_forward))
            }
        } else if input.pressed(button::B) {
            if self.airborne {
                Some(if down && moves::has_air_down_fb(self.character) {
                    MoveId::AirDownB
                } else {
                    MoveId::AirB
                })
            } else if guard_crush {
                Some(MoveId::GuardCrushB)
            } else if close {
                Some(if down {
                    MoveId::TwoB
                } else if holding_forward {
                    MoveId::SixB
                } else {
                    MoveId::B
                })
            } else {
                Some(self.far_variant(MoveId::FarB, down, holding_forward))
            }
        } else if input.pressed(button::C) {
            if self.airborne {
                Some(MoveId::FarAirC)
            } else if down {
                Some(MoveId::FarTwoC)
            } else if holding_forward && moves::has_six_c(self.character) {
                Some(MoveId::FarSixC)
            } else {
                Some(MoveId::FarC)
            }
        } else {
            None
        };
        let id = choice?;
        moves::move_def(self.character, id).map(|def| (id, def))
    }

    fn far_variant(&self, base: MoveId, down: bool, forward: bool) -> MoveId {
        let (angled, fallback) = match (base, down, forward) {
            (MoveId::FarA, true, _) => (MoveId::FarTwoA, MoveId::FarA),
            (MoveId::FarA, false, true) => (MoveId::FarSixA, MoveId::FarA),
            (MoveId::FarB, true, _) => (MoveId::FarTwoB, MoveId::FarB),
            (MoveId::FarB, false, true) => (MoveId::FarSixB, MoveId::FarB),
            _ => (base, base),
        };
        if moves::move_def(self.character, angled).is_some() {
            angled
        } else {
            fallback
        }
    }

    /// Applies one frame of passive regeneration: spirit and declaration timers.
    fn regenerate(&mut self) {
        self.invuln = self.invuln.saturating_sub(1);
        self.graze_frames = self.graze_frames.saturating_sub(1);
        self.spirit_idle_frames = self.spirit_idle_frames.saturating_add(1);
        if self.spirit_idle_frames > SPIRIT_IDLE_FRAMES {
            self.spirit = (self.spirit + SPIRIT_REFILL_PER_FRAME).min(SPIRIT_MAX);
            if self.spirit_drained && self.spirit >= SPIRIT_MAX - 1.0e-4 {
                self.spirit_drained = false;
            }
        }
        if let Some(mut declared) = self.declared {
            declared.timer = declared.timer.saturating_sub(1);
            if declared.timer == 0 {
                self.declared = None;
            } else {
                self.declared = Some(declared);
            }
        }
    }
}

/// The move a cancel buffer targets, given the buttons pressed this frame.
fn cancel_target(input: &InputState, cancels: &[MoveId]) -> Option<MoveId> {
    for candidate in cancels {
        let wanted = match candidate {
            MoveId::A => button::A,
            MoveId::B => button::B,
            MoveId::FarC => button::C,
            MoveId::SixA => button::A,
            MoveId::SixB => button::B,
            MoveId::TwoA => button::A,
            MoveId::TwoB => button::B,
            _ => button::A | button::B | button::C,
        };
        if input.pressed(wanted) {
            return Some(*candidate);
        }
    }
    None
}

// ── Projectiles, items and effects ─────────────────────────────────────────────

/// A projectile in flight.
#[derive(Clone, Copy, Debug)]
pub struct Projectile {
    pub owner: usize,
    pub style: ProjectileStyle,
    pub position: Vec2,
    pub velocity: Vec2,
    pub radius: f32,
    pub damage: i32,
    pub chip_damage: i32,
    pub hitstun: u32,
    pub blockstun: u32,
    pub lifetime: u32,
    pub grazable: bool,
    pub pierce: bool,
    pub homing: f32,
    pub color: u32,
    pub hitstop: u32,
    pub alive: bool,
}

/// A collectable dropped by a hit.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ItemKind {
    Spirit,
    Bomb,
}

#[derive(Clone, Copy, Debug)]
pub struct Item {
    pub kind: ItemKind,
    pub position: Vec2,
    pub velocity: Vec2,
    pub lifetime: u32,
    pub owner: Option<usize>,
}

/// A short-lived visual effect.
#[derive(Clone, Copy, Debug)]
pub struct Effect {
    pub kind: EffectKind,
    pub position: Vec2,
    pub frames: u32,
    pub life: u32,
    pub color: u32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum EffectKind {
    Spark,
    Block,
    Graze,
    SpellAura,
    Dust,
    Bomb,
    GuardCrush,
}

/// What the battle reports to the engine each frame.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum BattleEvent {
    Hit {
        attacker: usize,
        damage: i32,
        blocked: bool,
    },
    Graze {
        defender: usize,
    },
    ProjectileFired {
        owner: usize,
        sound: MoveSound,
    },
    MoveStarted {
        owner: usize,
        sound: MoveSound,
    },
    SpellDeclared {
        owner: usize,
    },
    SpellUsed {
        owner: usize,
    },
    BombUsed {
        owner: usize,
    },
    Knockdown {
        victim: usize,
    },
    ItemCollected {
        owner: usize,
        kind: ItemKind,
    },
    RoundEnded {
        winner: Option<usize>,
    },
    MatchEnded {
        winner: usize,
    },
}

/// Which phase the battle is in.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Phase {
    Intro { frames: u32 },
    Fight,
    RoundOver { winner: Option<usize>, frames: u32 },
    MatchOver { winner: usize, frames: u32 },
}

/// Difficulty, shared by the CPU and story mode.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Difficulty {
    Easy,
    Normal,
    Hard,
    Lunatic,
}

impl Difficulty {
    pub fn label(self) -> &'static str {
        match self {
            Difficulty::Easy => "EASY",
            Difficulty::Normal => "NORMAL",
            Difficulty::Hard => "HARD",
            Difficulty::Lunatic => "LUNATIC",
        }
    }

    pub fn index(self) -> usize {
        match self {
            Difficulty::Easy => 0,
            Difficulty::Normal => 1,
            Difficulty::Hard => 2,
            Difficulty::Lunatic => 3,
        }
    }

    pub fn from_index(index: usize) -> Difficulty {
        match index % 4 {
            0 => Difficulty::Easy,
            1 => Difficulty::Normal,
            2 => Difficulty::Hard,
            _ => Difficulty::Lunatic,
        }
    }

    pub fn reaction_frames(self) -> u32 {
        match self {
            Difficulty::Easy => 22,
            Difficulty::Normal => 14,
            Difficulty::Hard => 8,
            Difficulty::Lunatic => 4,
        }
    }

    pub fn block_chance(self) -> f32 {
        match self {
            Difficulty::Easy => 0.25,
            Difficulty::Normal => 0.55,
            Difficulty::Hard => 0.8,
            Difficulty::Lunatic => 0.95,
        }
    }

    pub fn cpu_damage_scale(self) -> f32 {
        match self {
            Difficulty::Easy => 0.75,
            Difficulty::Normal => 1.0,
            Difficulty::Hard => 1.15,
            Difficulty::Lunatic => 1.3,
        }
    }
}

/// Per-fighter index helper.
pub fn other(index: usize) -> usize {
    1 - index
}

/// The whole fight.
pub struct Battle {
    pub fighters: [Fighter; 2],
    pub projectiles: Vec<Projectile>,
    pub items: Vec<Item>,
    pub effects: Vec<Effect>,
    pub phase: Phase,
    pub timer: u32,
    pub round_number: u8,
    pub difficulty: Difficulty,
    pub rng: Rng,
    pub camera_x: f32,
    pub shake: f32,
    pub events: Vec<BattleEvent>,
    pub hitstop: u32,
    pub match_winner: Option<usize>,
    /// Frames elapsed in this round; the command buffers are indexed by it.
    pub frames: u64,
    /// Damage multiplier applied to player two in single-player modes.
    pub cpu_damage_scale: f32,
}

impl Battle {
    pub fn new(left: CharacterId, right: CharacterId, lives: u8, seed: u64) -> Battle {
        let mut battle = Battle {
            fighters: [Fighter::new(0, left, lives), Fighter::new(1, right, lives)],
            projectiles: Vec::with_capacity(64),
            items: Vec::with_capacity(32),
            effects: Vec::with_capacity(32),
            phase: Phase::Intro {
                frames: INTRO_FRAMES,
            },
            timer: ROUND_FRAMES,
            round_number: 1,
            difficulty: Difficulty::Normal,
            rng: Rng::new(seed),
            camera_x: 0.0,
            shake: 0.0,
            events: Vec::with_capacity(24),
            hitstop: 0,
            match_winner: None,
            frames: 0,
            cpu_damage_scale: 1.0,
        };
        battle.place_fighters();
        battle.camera_x = battle.target_camera();
        battle.fighters[0].state = State::Intro;
        battle.fighters[1].state = State::Intro;
        battle
    }

    /// Puts both fighters back at their starting positions for a round.
    pub fn place_fighters(&mut self) {
        for fighter in self.fighters.iter_mut() {
            fighter.begin_round();
            fighter.facing = if fighter.slot == 0 { 1 } else { -1 };
            fighter.x = if fighter.slot == 0 { 300.0 } else { WORLD_WIDTH - 300.0 };
            fighter.y = GROUND_Y;
        }
    }

    pub fn target_camera(&self) -> f32 {
        let midpoint = (self.fighters[0].x + self.fighters[1].x) * 0.5;
        (midpoint - VIEW_WIDTH as f32 * 0.5).clamp(0.0, (WORLD_WIDTH - VIEW_WIDTH as f32).max(0.0))
    }

    /// Advances the fight one frame and returns what happened.
    pub fn step(&mut self, inputs: &[InputState; 2]) -> &[BattleEvent] {
        self.events.clear();
        self.frames = self.frames.saturating_add(1);

        let mut any_hitstop = false;
        for fighter in self.fighters.iter_mut() {
            if fighter.hitstop > 0 {
                fighter.hitstop -= 1;
            }
            if fighter.hitstop > 0 {
                any_hitstop = true;
            }
            fighter.regenerate();
        }
        if self.hitstop > 0 {
            self.hitstop -= 1;
            any_hitstop = true;
        }
        if any_hitstop {
            self.advance_effects();
            return &self.events;
        }

        match self.phase {
            Phase::Intro { frames } => {
                let remaining = frames.saturating_sub(1);
                self.phase = if remaining == 0 {
                    for fighter in self.fighters.iter_mut() {
                        fighter.state = State::Idle;
                        fighter.state_frames = 0;
                    }
                    Phase::Fight
                } else {
                    Phase::Intro { frames: remaining }
                };
                self.fighters[0].apply_physics();
                self.fighters[1].apply_physics();
                self.advance_effects();
                return &self.events;
            }
            Phase::Fight => {}
            Phase::RoundOver { winner, frames } => {
                let remaining = frames.saturating_sub(1);
                if remaining == 0 {
                    self.start_next_round();
                } else {
                    self.phase = Phase::RoundOver {
                        winner,
                        frames: remaining,
                    };
                }
                self.advance_effects();
                return &self.events;
            }
            Phase::MatchOver { winner, frames } => {
                self.phase = Phase::MatchOver {
                    winner,
                    frames: frames.saturating_add(1),
                };
                self.advance_effects();
                return &self.events;
            }
        }

        self.timer = self.timer.saturating_sub(1);

        for index in 0..2 {
            let opponent_x = self.fighters[other(index)].x;
            let input = inputs[index];
            {
                let fighter = &mut self.fighters[index];
                fighter.step(self.frames, &input, opponent_x);
            }
            self.drain_fighter_signals(index);
        }
        self.separate_fighters();
        self.update_projectiles();
        self.resolve_melee_hits();
        self.update_items();
        self.advance_effects();
        self.update_camera();

        if self.timer == 0 {
            self.time_out();
        } else {
            self.check_knockouts();
        }
        &self.events
    }

    /// Turns the signals a fighter raised while stepping into projectiles, sounds and
    /// events.
    fn drain_fighter_signals(&mut self, index: usize) {
        let (sound, projectile, spell_event) = {
            let fighter = &mut self.fighters[index];
            (
                fighter.pending_sound.take(),
                fighter.pending_projectile.take(),
                fighter.pending_spell_event.take(),
            )
        };
        if let Some(sound) = sound {
            let event = if sound == MoveSound::Bomb {
                BattleEvent::BombUsed { owner: index }
            } else {
                BattleEvent::MoveStarted {
                    owner: index,
                    sound,
                }
            };
            self.push_event(event);
        }
        if let Some((def, spec)) = projectile {
            self.spawn_projectile(index, &def, spec);
        }
        match spell_event {
            Some(SpellEventKind::Declared) => self.push_event(BattleEvent::SpellDeclared { owner: index }),
            Some(SpellEventKind::Used) => self.push_event(BattleEvent::SpellUsed { owner: index }),
            None => {}
        }
    }

    fn push_event(&mut self, event: BattleEvent) {
        if self.events.len() < 32 {
            self.events.push(event);
        }
    }

    fn spawn_effect(&mut self, kind: EffectKind, position: Vec2, life: u32, color: u32) {
        if self.effects.len() >= 48 {
            self.effects.remove(0);
        }
        self.effects.push(Effect {
            kind,
            position,
            frames: 0,
            life,
            color,
        });
    }

    fn advance_effects(&mut self) {
        for effect in self.effects.iter_mut() {
            effect.frames = effect.frames.saturating_add(1);
        }
        self.effects.retain(|effect| effect.frames < effect.life);
        self.shake = (self.shake - 1.5).max(0.0);
        for item in self.items.iter_mut() {
            item.lifetime = item.lifetime.saturating_sub(1);
        }
        self.items.retain(|item| item.lifetime > 0);
    }

    fn update_camera(&mut self) {
        let target = self.target_camera();
        self.camera_x += (target - self.camera_x) * 0.12;
        self.camera_x = self
            .camera_x
            .clamp(0.0, (WORLD_WIDTH - VIEW_WIDTH as f32).max(0.0));
    }

    fn separate_fighters(&mut self) {
        let left = self.fighters[0].x;
        let right = self.fighters[1].x;
        let distance = (right - left).abs();
        let minimum = BODY_HALF_WIDTH * 2.0;
        if distance >= minimum || distance < 1.0e-3 {
            return;
        }
        let push = (minimum - distance) * 0.5;
        let direction = if right >= left { 1.0 } else { -1.0 };
        self.fighters[0].x = (self.fighters[0].x - push * direction).clamp(STAGE_LEFT, STAGE_RIGHT);
        self.fighters[1].x = (self.fighters[1].x + push * direction).clamp(STAGE_LEFT, STAGE_RIGHT);
    }

    // ── Projectiles ───────────────────────────────────────────────────────────

    pub fn spawn_projectile(&mut self, owner: usize, def: &MoveDef, spec: ProjectileSpec) {
        let (origin_x, origin_y, facing, accent) = {
            let fighter = &self.fighters[owner];
            (
                fighter.x + fighter.facing as f32 * 30.0,
                fighter.y - 58.0,
                fighter.facing,
                fighter.profile().accent,
            )
        };
        let count = spec.count.max(1) as i32;
        for shot in 0..count {
            if self.projectiles.len() >= 96 {
                break;
            }
            let offset_index = shot as f32 - (count as f32 - 1.0) * 0.5;
            let angle_deg = spec.angle_deg + offset_index * spec.spread_deg;
            let angle = if facing > 0 {
                angle_deg.to_radians()
            } else {
                (180.0 - angle_deg).to_radians()
            };
            self.projectiles.push(Projectile {
                owner,
                style: spec.style,
                position: Vec2::new(origin_x, origin_y + offset_index * 10.0),
                velocity: Vec2::from_angle(angle, spec.speed),
                radius: spec.radius,
                damage: def.damage,
                chip_damage: def.chip_damage,
                hitstun: def.hitstun,
                blockstun: def.blockstun,
                lifetime: spec.lifetime,
                grazable: spec.grazable,
                pierce: spec.pierce,
                homing: spec.homing,
                color: accent,
                hitstop: def.hitstop,
                alive: true,
            });
        }
        self.push_event(BattleEvent::ProjectileFired {
            owner,
            sound: MoveSound::Projectile,
        });
    }

    fn update_projectiles(&mut self) {
        let mut hits: Vec<(usize, usize, Projectile, Vec2)> = Vec::new();
        let mut grazes: Vec<(usize, Vec2)> = Vec::new();
        let count = self.projectiles.len();
        for index in 0..count {
            if !self.projectiles[index].alive {
                continue;
            }
            let owner = self.projectiles[index].owner;
            let defender_index = other(owner);
            let homing = self.projectiles[index].homing;
            if homing > 0.0 {
                let target_x = self.fighters[defender_index].x;
                let mut velocity = self.projectiles[index].velocity;
                let heading = if target_x > self.projectiles[index].position.x {
                    1.0
                } else {
                    -1.0
                };
                let speed = velocity.length().max(1.0);
                velocity.x += heading * homing;
                self.projectiles[index].velocity = velocity.clamped_length(speed.max(1.0) * 1.25);
            }
            let velocity = self.projectiles[index].velocity;
            let position = self.projectiles[index].position + velocity;
            self.projectiles[index].position = position;
            self.projectiles[index].lifetime = self.projectiles[index].lifetime.saturating_sub(1);
            if self.projectiles[index].lifetime == 0
                || position.x < -80.0
                || position.x > WORLD_WIDTH + 80.0
                || position.y < -80.0
                || position.y > GROUND_Y + 40.0
            {
                self.projectiles[index].alive = false;
                continue;
            }

            let defender = &self.fighters[defender_index];
            if defender.is_invulnerable() {
                continue;
            }
            let body = Vec2::new(defender.x, defender.y - 50.0);
            let touched = defender.hurtbox().contains(position)
                || circles_overlap(position, self.projectiles[index].radius, body, 22.0);
            if !touched {
                continue;
            }
            if self.projectiles[index].grazable && defender.is_grazing() && !defender.airborne {
                self.projectiles[index].alive = false;
                grazes.push((defender_index, position));
                continue;
            }
            let projectile = self.projectiles[index];
            if !projectile.pierce {
                self.projectiles[index].alive = false;
            }
            hits.push((owner, defender_index, projectile, position));
        }

        for (defender, position) in grazes {
            self.fighters[defender].add_spirit(0.06);
            self.fighters[defender].add_sign(0.04);
            self.spawn_effect(EffectKind::Graze, position, 14, 0xFFF0_E0A0);
            self.push_event(BattleEvent::Graze { defender });
        }
        for (owner, defender, projectile, position) in hits {
            let guard = GuardKind::Mid;
            let outcome = self.classify_hit(defender, guard);
            let def = projectile_def(&projectile);
            self.apply_hit(owner, defender, &def, outcome, position);
        }
        self.projectiles.retain(|projectile| projectile.alive);
    }

    // ── Melee ─────────────────────────────────────────────────────────────────

    fn resolve_melee_hits(&mut self) {
        let mut pending: Vec<(usize, usize, MoveDef, Vec2)> = Vec::new();
        for attacker_index in 0..2 {
            let defender_index = other(attacker_index);
            let (hitbox, def) = {
                let fighter = &self.fighters[attacker_index];
                let active = match fighter.move_state {
                    Some(active) => active,
                    None => continue,
                };
                if active.connected
                    || active.def.hitbox.w <= 0.0
                    || active.def.projectile.is_some()
                    || !active.def.is_active_frame(active.frame)
                {
                    continue;
                }
                let hitbox = if fighter.facing > 0 {
                    active.def.hitbox.translated(Vec2::new(fighter.x, fighter.y))
                } else {
                    active
                        .def
                        .hitbox
                        .mirrored_x(0.0)
                        .translated(Vec2::new(fighter.x, fighter.y))
                };
                (hitbox, active.def)
            };
            let defender = &self.fighters[defender_index];
            if defender.is_invulnerable() || !hitbox.intersects(&defender.hurtbox()) {
                continue;
            }
            let contact = Vec2::new(hitbox.center().x, hitbox.center().y);
            pending.push((attacker_index, defender_index, def, contact));
        }
        for (attacker, defender, def, contact) in pending {
            if let Some(active) = self.fighters[attacker].move_state.as_mut() {
                active.connected = true;
            }
            let outcome = self.classify_hit(defender, def.guard_kind);
            self.apply_hit(attacker, defender, &def, outcome, contact);
        }
    }

    /// Decides whether the defender blocks, and how well.
    fn classify_hit(&self, defender_index: usize, guard_kind: GuardKind) -> HitOutcome {
        let defender = &self.fighters[defender_index];
        if guard_kind == GuardKind::Unblockable || defender.state == State::GuardCrushed {
            return HitOutcome::Clean;
        }
        if !defender.blocking {
            return HitOutcome::Clean;
        }
        if defender.airborne && defender.spirit <= 0.05 {
            return HitOutcome::Clean;
        }
        let matches_guard = match guard_kind {
            GuardKind::Mid => true,
            GuardKind::Low => defender.guard_crouching,
            GuardKind::Overhead => !defender.guard_crouching,
            GuardKind::Unblockable => false,
        };
        if matches_guard {
            HitOutcome::Blocked
        } else {
            HitOutcome::WrongBlock
        }
    }

    fn apply_hit(
        &mut self,
        attacker_index: usize,
        defender_index: usize,
        def: &MoveDef,
        outcome: HitOutcome,
        contact: Vec2,
    ) {
        let attacker_facing = self.fighters[attacker_index].facing;
        let weight = self.fighters[defender_index].profile().weight.max(0.5);
        let combo_scale = {
            let combo = self.fighters[defender_index].combos_taken as f32;
            (1.0 - 0.06 * combo).max(0.25)
        };
        let cpu_scale = if defender_index == 1 {
            self.cpu_damage_scale.max(0.1)
        } else {
            1.0
        };

        match outcome {
            HitOutcome::Clean => {
                let scaled = (def.damage as f32 * combo_scale * cpu_scale).round() as i32;
                let applied = self.fighters[defender_index].apply_damage(scaled);
                {
                    let defender = &mut self.fighters[defender_index];
                    defender.combos_taken = defender.combos_taken.saturating_add(1).min(99);
                    defender.add_sign(applied as f32 / MAX_HEALTH as f32 * 0.5);
                }
                {
                    let attacker = &mut self.fighters[attacker_index];
                    attacker.damage_dealt += applied;
                    attacker.add_sign(applied as f32 / MAX_HEALTH as f32 * 0.4);
                    attacker.add_spirit(def.spirit_gain);
                }
                if def.effect == HitEffect::SpiritBreak {
                    self.fighters[defender_index].spirit = 0.0;
                    self.fighters[defender_index].spirit_drained = true;
                }
                {
                    let defender = &mut self.fighters[defender_index];
                    defender.enter(State::Hitstun);
                    defender.hitstun = def.hitstun;
                    let knockback = def.knockback_x / weight;
                    defender.vx = -(attacker_facing as f32) * knockback;
                    match def.effect {
                        HitEffect::Knockdown => {
                            defender.vy = -6.5;
                            defender.airborne = true;
                            defender.hitstun = def.hitstun + 12;
                            defender.combos_taken = 0;
                        }
                        HitEffect::Launch => {
                            defender.vy = -9.0;
                            defender.airborne = true;
                        }
                        HitEffect::Pull => {
                            defender.vx = attacker_facing as f32 * 2.0;
                        }
                        _ => {
                            if def.knockback_y < -0.5 {
                                defender.vy = def.knockback_y;
                                defender.airborne = true;
                            }
                        }
                    }
                }
                if def.effect == HitEffect::Knockdown {
                    self.push_event(BattleEvent::Knockdown {
                        victim: defender_index,
                    });
                }
                self.hitstop = def.hitstop;
                self.fighters[attacker_index].hitstop = def.hitstop;
                self.fighters[defender_index].hitstop = def.hitstop;
                self.shake = (self.shake + 6.0).min(14.0);
                self.spawn_effect(EffectKind::Spark, contact, 12, 0xFFFF_E080);
                self.spawn_effect(EffectKind::Spark, contact, 18, 0xFFFF_FFFF);
                self.push_event(BattleEvent::Hit {
                    attacker: attacker_index,
                    damage: applied,
                    blocked: false,
                });
                self.turn_projectiles_into_items(defender_index, attacker_index);
            }
            HitOutcome::Blocked => {
                let chip = def.chip_damage;
                self.fighters[defender_index].apply_damage(chip);
                let spirit_cost = if self.fighters[defender_index].airborne {
                    AIR_BLOCK_SPIRIT_COST
                } else {
                    BLOCK_SPIRIT_COST
                };
                let spent = self.fighters[defender_index].spend_spirit(spirit_cost);
                {
                    let defender = &mut self.fighters[defender_index];
                    if spent {
                        defender.enter(State::Blockstun);
                        defender.blockstun = def.blockstun;
                    } else {
                        defender.enter(State::GuardCrushed);
                        defender.crash_stun = 60;
                    }
                    defender.vx = -(attacker_facing as f32) * 1.4;
                }
                {
                    let attacker = &mut self.fighters[attacker_index];
                    attacker.add_sign(0.02);
                }
                self.hitstop = (def.hitstop / 2).max(1);
                self.fighters[attacker_index].hitstop = self.hitstop;
                self.fighters[defender_index].hitstop = self.hitstop;
                if spent {
                    self.spawn_effect(EffectKind::Block, contact, 12, 0xFF80_C0FF);
                } else {
                    self.spawn_effect(EffectKind::GuardCrush, contact, 24, 0xFF60_80FF);
                }
                self.push_event(BattleEvent::Hit {
                    attacker: attacker_index,
                    damage: chip,
                    blocked: true,
                });
            }
            HitOutcome::WrongBlock => {
                let scaled = (def.damage as f32 * 0.45 * combo_scale).round() as i32;
                let applied = self.fighters[defender_index].apply_damage(scaled);
                let spent = self.fighters[defender_index].spend_spirit(WRONG_BLOCK_SPIRIT_COST);
                self.fighters[defender_index].add_sign(0.03);
                {
                    let defender = &mut self.fighters[defender_index];
                    if spent {
                        defender.enter(State::Blockstun);
                        defender.blockstun = (def.blockstun / 2).max(4);
                    } else {
                        defender.enter(State::GuardCrushed);
                        defender.crash_stun = 90;
                    }
                }
                self.spawn_effect(EffectKind::GuardCrush, contact, 18, 0xFF40_60FF);
                self.push_event(BattleEvent::Hit {
                    attacker: attacker_index,
                    damage: applied,
                    blocked: true,
                });
            }
        }
    }

    /// Converts the victim's live projectiles into items for the attacker.
    fn turn_projectiles_into_items(&mut self, victim: usize, collector: usize) {
        let mut drops: Vec<Item> = Vec::new();
        for projectile in self.projectiles.iter() {
            if projectile.owner != victim || !projectile.alive {
                continue;
            }
            if drops.len() >= 12 {
                break;
            }
            let kind = if self.rng.chance(0.12) {
                ItemKind::Bomb
            } else {
                ItemKind::Spirit
            };
            drops.push(Item {
                kind,
                position: projectile.position,
                velocity: Vec2::new(0.0, -1.2),
                lifetime: 150,
                owner: Some(collector),
            });
        }
        if drops.is_empty() {
            return;
        }
        self.projectiles.retain(|projectile| projectile.owner != victim);
        for item in drops {
            if self.items.len() < 48 {
                self.items.push(item);
            }
        }
    }

    fn update_items(&mut self) {
        let mut collected: Vec<(usize, ItemKind, Vec2)> = Vec::new();
        for item in self.items.iter_mut() {
            item.velocity.y += 0.18;
            item.position += item.velocity;
            if item.position.y > GROUND_Y - 6.0 {
                item.position.y = GROUND_Y - 6.0;
                item.velocity = Vec2::ZERO;
            }
            if let Some(owner) = item.owner {
                let target = Vec2::new(self.fighters[owner].x, self.fighters[owner].y - 40.0);
                let delta = target - item.position;
                if delta.length() < 26.0 {
                    collected.push((owner, item.kind, item.position));
                    item.lifetime = 0;
                } else if delta.length() < 140.0 {
                    item.position += delta.normalized() * 4.5;
                }
            }
        }
        for (owner, kind, position) in collected {
            match kind {
                ItemKind::Spirit => {
                    self.fighters[owner].add_spirit(0.25);
                    self.spawn_effect(EffectKind::Graze, position, 10, 0xFFA0_C0FF);
                }
                ItemKind::Bomb => {
                    self.fighters[owner].bombs = (self.fighters[owner].bombs + 1).min(2);
                    self.spawn_effect(EffectKind::Graze, position, 14, 0xFF60_FF80);
                }
            }
            self.push_event(BattleEvent::ItemCollected { owner, kind });
        }
        self.items.retain(|item| item.lifetime > 0);
    }

    // ── Rounds ────────────────────────────────────────────────────────────────

    fn check_knockouts(&mut self) {
        for index in 0..2 {
            if self.fighters[index].health <= 0 {
                self.end_round(Some(other(index)));
                return;
            }
        }
    }

    fn time_out(&mut self) {
        let left = self.fighters[0].health;
        let right = self.fighters[1].health;
        let winner = if left > right {
            Some(0)
        } else if right > left {
            Some(1)
        } else {
            None
        };
        self.end_round(winner);
    }

    /// Ends the round, spending the loser's bar (or life).
    fn end_round(&mut self, winner: Option<usize>) {
        if !matches!(self.phase, Phase::Fight) {
            return;
        }
        match winner {
            Some(winner) => {
                let loser = other(winner);
                self.fighters[winner].state = State::RoundWin;
                self.fighters[loser].state = State::Defeated;
                self.fighters[loser].move_state = None;
                if self.fighters[loser].bars > 0 {
                    self.fighters[loser].bars -= 1;
                }
                if self.fighters[loser].bars == 0 {
                    self.fighters[loser].lives = self.fighters[loser].lives.saturating_sub(1);
                    self.fighters[loser].bars = BARS_PER_LIFE;
                }
                if self.fighters[loser].lives == 0 {
                    self.match_winner = Some(winner);
                    self.phase = Phase::MatchOver { winner, frames: 0 };
                    self.push_event(BattleEvent::MatchEnded { winner });
                    return;
                }
                self.phase = Phase::RoundOver {
                    winner: Some(winner),
                    frames: ROUND_BANNER_FRAMES,
                };
                self.push_event(BattleEvent::RoundEnded {
                    winner: Some(winner),
                });
            }
            None => {
                // A timeout with equal health costs both players a bar.
                let mut loser_lives = [self.fighters[0].lives, self.fighters[1].lives];
                let mut bars = [self.fighters[0].bars, self.fighters[1].bars];
                for index in 0..2 {
                    if bars[index] > 0 {
                        bars[index] -= 1;
                    }
                    if bars[index] == 0 {
                        loser_lives[index] = loser_lives[index].saturating_sub(1);
                        bars[index] = BARS_PER_LIFE;
                    }
                }
                for index in 0..2 {
                    self.fighters[index].bars = bars[index];
                    self.fighters[index].lives = loser_lives[index];
                }
                if loser_lives[0] == 0 || loser_lives[1] == 0 {
                    let winner = if loser_lives[0] == 0 { 1 } else { 0 };
                    self.match_winner = Some(winner);
                    self.phase = Phase::MatchOver { winner, frames: 0 };
                    self.push_event(BattleEvent::MatchEnded { winner });
                    return;
                }
                self.phase = Phase::RoundOver {
                    winner: None,
                    frames: ROUND_BANNER_FRAMES,
                };
                self.push_event(BattleEvent::RoundEnded { winner: None });
            }
        }
    }

    fn start_next_round(&mut self) {
        self.round_number = self.round_number.saturating_add(1);
        self.timer = ROUND_FRAMES;
        self.frames = 0;
        self.projectiles.clear();
        self.items.clear();
        self.effects.clear();
        self.hitstop = 0;
        self.place_fighters();
        self.phase = Phase::Intro {
            frames: INTRO_FRAMES,
        };
    }

    /// The fighter's declared spell, if any.
    pub fn declared_spell(&self, slot: usize) -> Option<DeclaredSpell> {
        self.fighters[slot].declared
    }
}

/// Result of asking "would this hit be blocked?".
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum HitOutcome {
    Clean,
    Blocked,
    WrongBlock,
}

/// Builds a `MoveDef` describing a projectile so one hit pipeline serves both.
fn projectile_def(projectile: &Projectile) -> MoveDef {
    MoveDef {
        id: MoveId::FarC,
        startup: 0,
        active: 1,
        recovery: 0,
        damage: projectile.damage,
        chip_damage: projectile.chip_damage,
        hitstun: projectile.hitstun,
        blockstun: projectile.blockstun,
        knockback_x: 1.2,
        knockback_y: 0.0,
        hitbox: Rect::new(0.0, 0.0, 0.0, 0.0),
        spirit_cost: 0.0,
        projectile: None,
        guard_kind: GuardKind::Mid,
        effect: HitEffect::None,
        spirit_gain: 0.01,
        cancels: &[],
        sound: MoveSound::Projectile,
        invuln: 0,
        hitstop: projectile.hitstop,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn idle() -> InputState {
        let mut input = InputState::default();
        input.update(0, 0.0, 0.0, 0.1);
        input
    }

    fn held(bits: u32) -> InputState {
        let mut input = InputState::default();
        input.update(bits, 0.0, 0.0, 0.1);
        input
    }

    fn fighting() -> Battle {
        let mut battle = Battle::new(CharacterId::Reimu, CharacterId::Marisa, DEFAULT_LIVES, 1234);
        battle.phase = Phase::Fight;
        battle.fighters[0].state = State::Idle;
        battle.fighters[1].state = State::Idle;
        battle
    }

    fn hit_with(battle: &mut Battle, move_id: MoveId, outcome: HitOutcome) {
        let def = moves::move_def(CharacterId::Reimu, move_id).unwrap();
        battle.apply_hit(0, 1, &def, outcome, Vec2::ZERO);
    }

    #[test]
    fn fighters_start_full_and_facing_each_other() {
        let battle = Battle::new(CharacterId::Reimu, CharacterId::Marisa, 2, 7);
        assert_eq!(battle.fighters[0].health, MAX_HEALTH);
        assert_eq!(battle.fighters[1].bars, BARS_PER_LIFE);
        assert_eq!(battle.fighters[0].facing, 1);
        assert_eq!(battle.fighters[1].facing, -1);
        assert!(battle.fighters[0].x < battle.fighters[1].x);
    }

    #[test]
    fn intro_hands_control_over() {
        let mut battle = Battle::new(CharacterId::Reimu, CharacterId::Marisa, 2, 7);
        let inputs = [idle(), idle()];
        for _ in 0..INTRO_FRAMES {
            battle.step(&inputs);
        }
        assert_eq!(battle.phase, Phase::Fight);
        assert_eq!(battle.fighters[0].state, State::Idle);
    }

    #[test]
    fn walking_moves_and_clamps_at_the_stage_edge() {
        let mut battle = fighting();
        let inputs = [held(button::RIGHT), idle()];
        let start = battle.fighters[0].x;
        for _ in 0..30 {
            battle.step(&inputs);
        }
        assert!(battle.fighters[0].x > start);
        for _ in 0..700 {
            battle.step(&inputs);
        }
        assert!(battle.fighters[0].x <= STAGE_RIGHT);
    }

    #[test]
    fn clean_hits_hurt_more_than_blocked_ones() {
        let mut clean = fighting();
        hit_with(&mut clean, MoveId::B, HitOutcome::Clean);
        let clean_damage = MAX_HEALTH - clean.fighters[1].health;

        let mut blocked = fighting();
        blocked.fighters[1].blocking = true;
        hit_with(&mut blocked, MoveId::B, HitOutcome::Blocked);
        let blocked_damage = MAX_HEALTH - blocked.fighters[1].health;
        assert!(blocked_damage < clean_damage);
        assert!(blocked.fighters[1].spirit < SPIRIT_MAX);
    }

    #[test]
    fn wrong_guard_burns_a_lot_of_spirit() {
        let mut battle = fighting();
        battle.fighters[1].blocking = true;
        battle.fighters[1].guard_crouching = true;
        hit_with(&mut battle, MoveId::GuardCrushA, HitOutcome::WrongBlock);
        assert!(battle.fighters[1].spirit < SPIRIT_MAX - 0.3);
    }

    #[test]
    fn hitstun_ends_and_the_fighter_recovers() {
        let mut battle = fighting();
        hit_with(&mut battle, MoveId::A, HitOutcome::Clean);
        assert_eq!(battle.fighters[1].state, State::Hitstun);
        let inputs = [idle(), idle()];
        for _ in 0..80 {
            battle.step(&inputs);
        }
        assert_ne!(battle.fighters[1].state, State::Hitstun);
    }

    #[test]
    fn spirit_can_be_drained_and_locks_until_full() {
        let mut fighter = Fighter::new(0, CharacterId::Reimu, 2);
        assert!(!fighter.spend_spirit(1.5));
        assert!(fighter.spend_spirit(SPIRIT_MAX));
        assert!(fighter.spirit_drained);
        assert!(!fighter.spend_spirit(0.1));
        fighter.add_spirit(SPIRIT_MAX);
        assert!(!fighter.spirit_drained);
        assert!(fighter.spend_spirit(0.1));
    }

    #[test]
    fn spirit_refills_after_a_pause() {
        let mut fighter = Fighter::new(0, CharacterId::Reimu, 2);
        fighter.spirit = 0.2;
        fighter.spirit_idle_frames = SPIRIT_IDLE_FRAMES;
        fighter.regenerate();
        assert!(fighter.spirit > 0.2);
    }

    #[test]
    fn sign_power_caps_and_declaration_heals_red_health() {
        let mut fighter = Fighter::new(0, CharacterId::Marisa, 2);
        fighter.add_sign(20.0);
        assert_eq!(fighter.sign_power, 9);
        fighter.health = 5_000;
        fighter.red_health = 2_000;
        fighter.start_spell_declaration();
        assert_eq!(fighter.health, 7_000);
        assert_eq!(fighter.red_health, 0);
        assert!(fighter.declared.is_some());
        assert!(fighter.declared_this_round);
        assert_eq!(fighter.state, State::SpellDeclare);
    }

    #[test]
    fn a_second_declaration_is_refused_in_the_same_round() {
        let mut fighter = Fighter::new(0, CharacterId::Youmu, 2);
        fighter.add_sign(3.0);
        fighter.start_spell_declaration();
        fighter.declared = None;
        let input = idle();
        let mut battle = fighting();
        battle.fighters[0] = fighter;
        battle.step(&[held(button::D), input]);
        assert!(battle.fighters[0].declared_this_round);
        assert!(battle.fighters[0].declared.is_none());
    }

    #[test]
    fn a_knockout_costs_a_bar_and_ends_the_round() {
        let mut battle = fighting();
        battle.fighters[1].health = 1;
        hit_with(&mut battle, MoveId::B, HitOutcome::Clean);
        battle.check_knockouts();
        assert!(matches!(battle.phase, Phase::RoundOver { .. }));
        assert_eq!(battle.fighters[1].bars, BARS_PER_LIFE - 1);
        assert_eq!(battle.fighters[1].lives, DEFAULT_LIVES);
    }

    #[test]
    fn losing_both_bars_costs_a_life() {
        let mut battle = fighting();
        battle.fighters[1].bars = 1;
        battle.fighters[1].health = 1;
        hit_with(&mut battle, MoveId::B, HitOutcome::Clean);
        battle.check_knockouts();
        assert_eq!(battle.fighters[1].lives, DEFAULT_LIVES - 1);
        assert_eq!(battle.fighters[1].bars, BARS_PER_LIFE);
    }

    #[test]
    fn the_match_ends_when_lives_run_out() {
        let mut battle = fighting();
        battle.fighters[1].lives = 1;
        battle.fighters[1].bars = 1;
        battle.fighters[1].health = 1;
        hit_with(&mut battle, MoveId::B, HitOutcome::Clean);
        battle.check_knockouts();
        assert_eq!(battle.match_winner, Some(0));
        assert!(matches!(battle.phase, Phase::MatchOver { winner: 0, .. }));
    }

    #[test]
    fn a_timeout_gives_the_round_to_the_healthier_fighter() {
        let mut battle = fighting();
        battle.fighters[0].health = 8_000;
        battle.fighters[1].health = 6_000;
        battle.timer = 1;
        battle.step(&[idle(), idle()]);
        assert!(matches!(battle.phase, Phase::RoundOver { winner: Some(0), .. }));
    }

    #[test]
    fn rounds_reset_health_positions_and_the_timer() {
        let mut battle = fighting();
        battle.fighters[0].x = 700.0;
        battle.fighters[0].health = 100;
        battle.end_round(Some(1));
        let inputs = [idle(), idle()];
        for _ in 0..(ROUND_BANNER_FRAMES + 2) {
            battle.step(&inputs);
        }
        assert_eq!(battle.fighters[0].health, MAX_HEALTH);
        assert_eq!(battle.fighters[0].x, 300.0);
        assert_eq!(battle.round_number, 2);
        assert_eq!(battle.timer, ROUND_FRAMES);
    }

    #[test]
    fn projectiles_travel_and_can_connect() {
        let mut battle = fighting();
        let def = moves::move_def(CharacterId::Reimu, MoveId::FarA).unwrap();
        battle.spawn_projectile(0, &def, def.projectile.unwrap());
        assert_eq!(battle.projectiles.len(), 1);
        let inputs = [idle(), idle()];
        for _ in 0..120 {
            battle.step(&inputs);
        }
        assert!(battle.fighters[1].health < MAX_HEALTH);
    }

    #[test]
    fn dashing_grazes_projectiles() {
        let mut battle = fighting();
        battle.fighters[1].x = battle.fighters[0].x + 120.0;
        battle.fighters[1].state = State::Dash;
        battle.fighters[1].graze_frames = 60;
        let def = moves::move_def(CharacterId::Reimu, MoveId::FarA).unwrap();
        battle.spawn_projectile(0, &def, def.projectile.unwrap());
        let health = battle.fighters[1].health;
        let inputs = [idle(), idle()];
        for _ in 0..60 {
            battle.step(&inputs);
        }
        assert_eq!(battle.fighters[1].health, health);
    }

    #[test]
    fn items_are_collected_and_restore_spirit() {
        let mut battle = fighting();
        battle.fighters[0].spirit = 0.1;
        battle.items.push(Item {
            kind: ItemKind::Spirit,
            position: Vec2::new(battle.fighters[0].x, battle.fighters[0].y - 40.0),
            velocity: Vec2::ZERO,
            lifetime: 100,
            owner: Some(0),
        });
        let inputs = [idle(), idle()];
        for _ in 0..10 {
            battle.step(&inputs);
        }
        assert!(battle.fighters[0].spirit > 0.1);
        assert!(battle.items.is_empty());
    }

    #[test]
    fn hitting_a_fighter_turns_its_projectiles_into_items() {
        let mut battle = fighting();
        let def = moves::move_def(CharacterId::Marisa, MoveId::FarA).unwrap();
        battle.spawn_projectile(1, &def, def.projectile.unwrap());
        hit_with(&mut battle, MoveId::A, HitOutcome::Clean);
        assert!(battle.projectiles.is_empty());
        assert!(!battle.items.is_empty());
        assert_eq!(battle.items[0].owner, Some(0));
    }

    #[test]
    fn camera_stays_inside_the_stage() {
        let mut battle = fighting();
        battle.fighters[0].x = STAGE_LEFT;
        battle.fighters[1].x = STAGE_LEFT + 30.0;
        for _ in 0..120 {
            battle.update_camera();
        }
        assert!(battle.camera_x >= 0.0);
        assert!(battle.camera_x <= WORLD_WIDTH - VIEW_WIDTH as f32 + 0.01);
    }

    #[test]
    fn melee_hitbox_mirrors_with_facing() {
        let mut battle = fighting();
        battle.fighters[0].facing = -1;
        battle.fighters[1].x = battle.fighters[0].x - 56.0;
        battle.fighters[0].start_move(
            MoveId::A,
            moves::move_def(CharacterId::Reimu, MoveId::A).unwrap(),
        );
        if let Some(active) = battle.fighters[0].move_state.as_mut() {
            active.frame = active.def.startup;
        }
        battle.resolve_melee_hits();
        assert!(battle.fighters[1].health < MAX_HEALTH);
    }

    #[test]
    fn dash_keeps_its_momentum_for_its_frames() {
        let mut battle = fighting();
        battle.fighters[0].start_dash(1.0);
        let start = battle.fighters[0].x;
        let inputs = [held(button::RIGHT), idle()];
        for _ in 0..6 {
            battle.step(&inputs);
        }
        assert!(battle.fighters[0].x > start + 20.0);
        for _ in 0..40 {
            battle.step(&inputs);
        }
        assert_ne!(battle.fighters[0].state, State::Dash);
    }

    #[test]
    fn difficulty_scales_the_cpu_and_its_patience() {
        assert!(Difficulty::Lunatic.block_chance() > Difficulty::Easy.block_chance());
        assert!(Difficulty::Lunatic.reaction_frames() < Difficulty::Easy.reaction_frames());
        assert!(Difficulty::Lunatic.cpu_damage_scale() > Difficulty::Easy.cpu_damage_scale());
        assert_eq!(Difficulty::from_index(4), Difficulty::Easy);
        assert_eq!(Difficulty::Normal.label(), "NORMAL");
    }
}
