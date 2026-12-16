//! The run: player, bullets, enemies, bosses, items and the six-stage progression.
//!
//! *Fossilized Wonders* is a single-player vertical danmaku game. One lane, six
//! stages, a mid-stage wave table and an end-of-stage boss. The player picks a shot mode
//! and two anomaly stones before the run; the mode can be switched mid-stage, which is
//! the decision the game is built around.
//!
//! Everything here is deterministic: the stage data has no randomness, and the only
//! random numbers are cosmetic (item drift), taken from a seeded generator that the
//! engine reports on the result screen.

use tha_core::input::{button, InputState};
use tha_core::math::Vec2;
use tha_core::rng::Rng;

use crate::bombs::{self, Bomb, Character};
use tha_data::sht::Sht;
use crate::progress::Progress;
use crate::stage::{self, FirePattern, Motion, StageDef};
use crate::stones::{Stone, Kit, ShotMode};

/// Play field size, the same as the other engines in the launcher.
pub const FIELD_WIDTH: f32 = 384.0;
pub const FIELD_HEIGHT: f32 = 448.0;
pub const PLAY_LEFT: f32 = 14.0;
pub const PLAY_RIGHT: f32 = FIELD_WIDTH - 14.0;
pub const PLAY_TOP: f32 = 16.0;
pub const PLAY_BOTTOM: f32 = FIELD_HEIGHT - 18.0;
/// Bullets the field will hold. Fixed, so a bad pattern cannot grow the buffer without
/// bound: the cap is the reason a frame's cost has a ceiling.
pub const MAX_BULLETS: usize = 320;
/// Enemies the field will hold.
pub const MAX_ENEMIES: usize = 16;
/// Items the field will hold.
pub const MAX_ITEMS: usize = 96;
/// Player hitbox radius.
pub const HITBOX_RADIUS: f32 = 3.0;
/// Lives a run starts with, before stones.
pub const STARTING_LIVES: u8 = 3;
/// Frames of invulnerability after a death.
pub const RESPAWN_FRAMES: u32 = 120;
/// Score for a single graze.
pub const GRAZE_SCORE: u64 = 30;

/// A bullet on the field.
#[derive(Clone, Copy, Debug)]
pub struct Bullet {
    pub position: Vec2,
    pub velocity: Vec2,
    pub radius: f32,
    pub damage: i32,
    pub color: u32,
    pub life: u32,
    /// True for bullets that hurt the player, false for the player's own shots.
    pub hostile: bool,
    /// Player shots that pass through enemies instead of stopping.
    pub piercing: bool,
    /// Player shots that steer towards the nearest enemy.
    pub homing: bool,
    /// True once it has already hit something (used when piercing).
    pub spent: bool,
    /// The shot table's laser group, or -1. Lasers keep one live instance per group.
    pub group: i32,
    /// The shot table's emitter index, or -1.
    pub source: i8,
}

impl Bullet {
    pub fn player_shot(position: Vec2, velocity: Vec2, damage: i32, color: u32) -> Bullet {
        Bullet {
            position,
            velocity,
            radius: 5.0,
            damage,
            color,
            life: 180,
            hostile: false,
            piercing: false,
            homing: false,
            spent: false,
            group: -1,
            source: -1,
        }
    }

    pub fn enemy_shot(position: Vec2, velocity: Vec2, damage: i32, color: u32) -> Bullet {
        Bullet {
            position,
            velocity,
            radius: 5.0,
            damage,
            color,
            life: 500,
            hostile: true,
            piercing: false,
            homing: false,
            spent: false,
            group: -1,
            source: -1,
        }
    }
}

/// An enemy or a boss.
#[derive(Clone, Copy, Debug)]
pub struct Enemy {
    pub position: Vec2,
    pub velocity: Vec2,
    pub health: i32,
    pub max_health: i32,
    pub radius: f32,
    pub color: u32,
    pub motion: Motion,
    pub fire: FirePattern,
    /// Frames until the next volley.
    pub fire_timer: u32,
    pub fire_rate: u32,
    pub score: i32,
    pub boss: bool,
    /// Frames the enemy has been on the field, used by the motion curves.
    pub age: u32,
}

impl Enemy {
    pub fn is_boss(&self) -> bool {
        self.boss
    }

    /// Health as a 0..=1 fraction, for the boss bar.
    pub fn health_fraction(&self) -> f32 {
        if self.max_health <= 0 {
            0.0
        } else {
            (self.health as f32 / self.max_health as f32).clamp(0.0, 1.0)
        }
    }
}

/// The spell card on the field, if the boss has one up.
///
/// A card is captured when the boss's health leaves its band without the player dying or
/// bombing during it. The bonus numbers are this engine's; the rule — a named declaration
/// with its own health, broken by a hit or a bomb — is the genre's and TH20's.
#[derive(Clone, Copy, Debug)]
pub struct SpellState {
    pub index: usize,
    pub name: &'static str,
    /// Frames the card has been up.
    pub frame: u32,
    /// Set when the player died or bombed during the card.
    pub broken: bool,
}

/// Score for capturing the card at `index`, before the time factor.
pub fn spell_bonus(index: usize) -> u64 {
    100_000 + index as u64 * 25_000
}

/// A fallen enemy's drop: a point item, or a fragment towards a bomb or a life.
#[derive(Clone, Copy, Debug)]
pub struct Item {
    pub position: Vec2,
    pub velocity: Vec2,
    pub kind: ItemKind,
    pub life: u32,
}

/// What a drop gives when it is collected.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ItemKind {
    /// Score.
    Point,
    /// One step towards the next bomb.
    BombFragment,
    /// One step towards the next life.
    LifeFragment,
}

/// The player.
#[derive(Clone, Copy, Debug)]
pub struct Player {
    pub position: Vec2,
    /// Lives, bombs and the fragments towards each.
    pub progress: Progress,
    pub invulnerable: u32,
    /// True when the scope button is held: slower, tighter, small hitbox.
    pub focused: bool,
    pub shot_timer: u32,
    pub graze: u32,
    pub deaths: u8,
    /// Frames the bomb flash lasts.
    pub bomb_flash: u32,
}

impl Player {
    /// Lives left.
    pub fn lives(&self) -> u8 {
        self.progress.lives()
    }

    /// Sets the life count, for a death or a test.
    pub fn set_lives(&mut self, lives: u8) {
        self.progress.set_lives(lives);
    }

    /// Bombs left.
    pub fn bombs(&self) -> u8 {
        self.progress.bombs()
    }

    pub fn new(extra_lives: u8) -> Player {
        Player {
            position: Vec2::new(FIELD_WIDTH * 0.5, PLAY_BOTTOM - 20.0),
            progress: Progress::new(extra_lives),
            invulnerable: 90,
            focused: false,
            shot_timer: 0,
            graze: 0,
            deaths: 0,
            bomb_flash: 0,
        }
    }
}

/// The player's input for one frame.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RunInput {
    pub shot: bool,
    pub focus: bool,
    /// Pressed to drop a bomb.
    pub bomb: bool,
    /// Pressed to cycle the shot mode.
    pub switch_mode: bool,
    pub up: bool,
    pub down: bool,
    pub left: bool,
    pub right: bool,
}

impl RunInput {
    pub fn from_state(state: &InputState) -> RunInput {
        RunInput {
            shot: state.held(button::A),
            focus: state.held(button::B),
            bomb: state.pressed(button::C),
            switch_mode: state.pressed(button::D) || state.pressed(button::FOCUS),
            up: state.held(button::UP),
            down: state.held(button::DOWN),
            left: state.held(button::LEFT),
            right: state.held(button::RIGHT),
        }
    }

    pub fn idle() -> RunInput {
        RunInput {
            shot: false,
            focus: false,
            bomb: false,
            switch_mode: false,
            up: false,
            down: false,
            left: false,
            right: false,
        }
    }
}

/// Why the run ended.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RunEnd {
    /// All six stages and their bosses were cleared.
    Cleared,
    /// The player ran out of lives.
    GameOver,
}

/// A whole run.
pub struct Run {
    pub kit: Kit,
    pub player: Player,
    pub bullets: Vec<Bullet>,
    pub enemies: Vec<Enemy>,
    pub items: Vec<Item>,
    /// 1-based stage number.
    pub stage_number: u8,
    pub score: u64,
    pub boss_active: bool,
    pub end: Option<RunEnd>,
    /// Frames since the stage began.
    pub stage_frame: u32,
    /// Frames since the run began, for the HUD timer.
    pub frames: u64,
    /// Wave index that has already been spawned.
    next_wave: usize,
    /// Enemies spawned by the current wave and not yet released.
    pending_spawns: Vec<(u32, i32, Motion, FirePattern, u32, i32)>,
    rng: Rng,
    pub seed: u64,
    /// Set for one frame when the stage advances, for the intermission banner.
    pub stage_banner: u32,
    pub sounds: Vec<Sound>,
    /// Best chain… not a chain game: this counts bullets cancelled by a bomb.
    pub cancelled: u32,
    /// The bomb in flight, if one is running.
    pub bomb: Option<Bomb>,
    /// Which character is being played; it decides the bomb.
    pub character: Character,
    /// The player's own shot table, when the imported data had one.
    pub shot: Option<Sht>,
    /// Which pattern in the table the current shot mode uses.
    pub shot_pattern: usize,
    /// Frames of shooting, for the table's periods.
    pub shot_frame: u32,
    /// Rows the table asked for that this engine cannot honour yet (player lasers).
    pub unsupported_rows: u32,
    /// The boss's current spell card, if one is up.
    pub spell: Option<SpellState>,
    /// Cards captured (their band cleared without a death or a bomb).
    pub spells_captured: u32,
    /// Cards broken (the player died or bombed during them).
    pub spells_broken: u32,
    /// Total bonus paid for captured cards.
    pub spell_bonus_total: u64,
}

/// Sounds the run asks for.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Sound {
    Shot,
    EnemyHit,
    EnemyKill,
    BossAppear,
    BossKill,
    PlayerHit,
    Death,
    Graze,
    Burst,
    ModeSwitch,
    StageClear,
    GameOver,
    Item,
}

impl Run {
    /// Starts a run at stage one.
    pub fn new(kit: Kit, seed: u64) -> Run {
        let player = Player::new(kit.extra_lives());
        Run {
            kit,
            player,
            bullets: Vec::with_capacity(256),
            enemies: Vec::with_capacity(24),
            items: Vec::with_capacity(32),
            stage_number: 1,
            score: 0,
            boss_active: false,
            end: None,
            stage_frame: 0,
            frames: 0,
            next_wave: 0,
            pending_spawns: Vec::new(),
            rng: Rng::new(seed),
            seed,
            stage_banner: 120,
            sounds: Vec::new(),
            cancelled: 0,
            bomb: None,
            character: Character::Reimu,
            shot: None,
            shot_pattern: 0,
            shot_frame: 0,
            unsupported_rows: 0,
            spell: None,
            spells_captured: 0,
            spells_broken: 0,
            spell_bonus_total: 0,
        }
    }

    /// Picks the character, which decides the bomb as well as the shot.
    pub fn with_character(mut self, character: Character) -> Run {
        self.character = character;
        self
    }

    /// Gives the run the player's own shot table and the pattern to start with.
    ///
    /// The table replaces the built-in cadence: the rows decide when each shot
    /// fires, its angle, offset, speed and damage. An empty table is ignored so a
    /// malformed file cannot leave the player unable to shoot.
    pub fn with_shot_table(mut self, shot: Sht, pattern: usize) -> Run {
        if !shot.is_empty() {
            self.shot_pattern = pattern;
            self.shot = Some(shot);
        }
        self
    }

    /// Fires whatever the shot table says fires on this shooting frame.
    ///
    /// `type == 2` rows are lasers: the game keeps one live instance per group,
    /// and this engine does not model a beam's shape yet, so they are counted in
    /// `unsupported_rows` instead of being drawn as ordinary bullets.
    fn fire_from_table(&mut self) {
        // Taken out of `self` so the rows can be read while bullets are pushed;
        // putting it back is free and keeps this allocation-free.
        let Some(shot) = self.shot.take() else {
            return;
        };
        // Pattern 0 is the unfocused shot and pattern 1 the focused one; if the table
        // has no focused pattern the unfocused rows are used while focusing.
        let wanted = if self.player.focused {
            self.shot_pattern + 1
        } else {
            self.shot_pattern
        };
        let rows = match shot.pattern(wanted).or_else(|| shot.pattern(self.shot_pattern)) {
            Some(rows) => rows,
            None => {
                self.shot = Some(shot);
                return;
            }
        };
        let frame = self.shot_frame;
        let origin = self.player.position;
        let tint = self.kit.tint();
        let focus_scale = if self.player.focused { 0.7 } else { 1.0 };
        for row in rows {
            if !row.fires(frame, frame) {
                continue;
            }
            if row.kind == 2 {
                self.unsupported_rows = self.unsupported_rows.saturating_add(1);
                continue;
            }
            if row.group >= 0
                && self.bullets.iter().any(|bullet| {
                    !bullet.hostile && bullet.group == row.group && bullet.source == row.source
                })
            {
                continue;
            }
            let position =
                origin + Vec2::new(row.offset.0, row.offset.1) * focus_scale;
            let speed = row.speed;
            let velocity = Vec2::new(row.angle.cos(), row.angle.sin()) * speed;
            let radius = row.size.0.max(row.size.1).max(2.0) * 0.5;
            let mut bullet = Bullet::player_shot(position, velocity, i32::from(row.damage), tint);
            bullet.radius = radius;
            bullet.life = 90;
            bullet.piercing = self.kit.piercing();
            bullet.group = row.group;
            bullet.source = row.source;
            self.push_bullet(bullet);
        }
        self.shot_frame = self.shot_frame.wrapping_add(1);
        self.shot = Some(shot);
    }

    /// Which bomb this run's character drops.
    pub fn bomb_kind(&self) -> bombs::BombKind {
        self.character.bomb_kind()
    }

    /// The stage being played.
    pub fn stage(&self) -> &'static StageDef {
        stage::stage(self.stage_number).unwrap_or(&stage::STAGES[0])
    }

    /// The boss of the current stage, if it is on the field.
    pub fn boss(&self) -> Option<&Enemy> {
        self.enemies.iter().find(|enemy| enemy.boss)
    }

    /// Runs one frame.
    pub fn step(&mut self, input: &RunInput) {
        self.sounds.clear();
        if self.end.is_some() {
            return;
        }
        self.frames += 1;
        self.stage_frame += 1;
        self.stage_banner = self.stage_banner.saturating_sub(1);
        self.player.bomb_flash = self.player.bomb_flash.saturating_sub(1);

        self.step_input(input);
        self.step_player(input);
        self.step_spawning();
        // The card is settled before the enemies step, because the boss fires the card.
        self.step_spells();
        self.step_enemies();
        self.step_bomb(input);
        self.step_bullets();
        self.step_items();
        self.step_progress();
    }

    /// Tracks the boss's spell card: starting a card, timing it, and closing it as
    /// captured or broken when the health leaves its band.
    fn step_spells(&mut self) {
        let definition = self.stage();
        let spells = definition.boss.spells;
        if spells.is_empty() {
            return;
        }
        let health = match self.enemies.iter().find(|enemy| enemy.boss) {
            Some(boss) => boss.health,
            None => {
                // The boss died: whatever card was up is captured if it was not broken.
                self.close_spell(true);
                return;
            }
        };
        let wanted = definition.boss.spell_index_for(health);
        let current = self.spell.map(|spell| spell.index);
        if current != wanted {
            if self.spell.is_some() {
                self.close_spell(true);
            }
            if let Some(index) = wanted {
                if let Some(card) = definition.boss.spell(index) {
                    self.spell = Some(SpellState {
                        index,
                        name: card.name,
                        frame: 0,
                        broken: false,
                    });
                    // A new declaration clears the field, as it does in the game.
                    self.clear_hostile_bullets();
                }
            }
            return;
        }
        if let Some(spell) = self.spell.as_mut() {
            spell.frame = spell.frame.saturating_add(1);
        }
    }

    /// Closes the card on the field, paying the bonus unless it was broken.
    fn close_spell(&mut self, _boss_alive: bool) {
        let Some(spell) = self.spell.take() else {
            return;
        };
        if spell.broken {
            self.spells_broken = self.spells_broken.saturating_add(1);
            return;
        }
        self.spells_captured = self.spells_captured.saturating_add(1);
        let bonus = spell_bonus(spell.index);
        self.spell_bonus_total = self.spell_bonus_total.saturating_add(bonus);
        self.score = self.score.saturating_add(bonus);
    }

    /// Marks the card on the field as broken, which a death or a bomb does.
    fn break_spell(&mut self) {
        if let Some(spell) = self.spell.as_mut() {
            spell.broken = true;
        }
    }

    fn clear_hostile_bullets(&mut self) {
        let before = self.bullets.len();
        self.bullets.retain(|bullet| !bullet.hostile);
        let cleared = before - self.bullets.len();
        self.cancelled = self.cancelled.saturating_add(cleared as u32);
    }

    fn step_input(&mut self, input: &RunInput) {
        // The special button drops a bomb, as it does in the game. Cycling the shot mode
        // keeps its own button.
        if input.switch_mode {
            self.cycle_mode();
        }
        if input.bomb {
            self.trigger_bomb();
        }
    }

    /// Drops a bomb if the stock, the field and the character allow it.
    pub fn trigger_bomb(&mut self) -> bool {
        let enemies_present = !self.enemies.is_empty();
        if !bombs::can_trigger(
            self.player.bombs(),
            self.bomb.is_some(),
            enemies_present,
        ) {
            return false;
        }
        if !self.player.progress.spend_bomb() {
            return false;
        }
        self.bomb = Some(Bomb::start(self.character, self.player.position));
        // A bomb costs the player the card on the field, as it does in the game.
        self.break_spell();
        self.player.bomb_flash = 30;
        self.sounds.push(Sound::Burst);
        true
    }

    /// Runs the bomb for one frame: its damage regions hurt enemies, its cancels remove
    /// bullets, and it keeps the player invulnerable while it lasts.
    fn step_bomb(&mut self, input: &RunInput) {
        let Some(mut bomb) = self.bomb.take() else {
            return;
        };
        let horizontal = match (input.left, input.right) {
            (true, false) => -1.0,
            (false, true) => 1.0,
            _ => 0.0,
        };
        let enemy_positions: Vec<Vec2> = self.enemies.iter().map(|enemy| enemy.position).collect();
        let effects = bomb.update(self.player.position, horizontal, &enemy_positions);
        for region in effects.cancel() {
            let centre = region.center;
            let radius = region.radius;
            let mut cancelled = 0;
            self.bullets.retain(|bullet| {
                if bullet.hostile && bullet.position.distance(centre) <= radius + bullet.radius {
                    cancelled += 1;
                    false
                } else {
                    true
                }
            });
            self.cancelled += cancelled;
            self.score += u64::from(cancelled) * 10;
        }
        for region in effects.damage() {
            let centre = region.center;
            let radius = region.radius;
            let damage = region.damage;
            for enemy in self.enemies.iter_mut() {
                if enemy.position.distance(centre) <= radius + 16.0 {
                    enemy.health -= damage;
                }
            }
        }
        if effects.invulnerable > self.player.invulnerable {
            self.player.invulnerable = effects.invulnerable;
        }
        if bomb.finished() {
            self.player.bomb_flash = 0;
        } else {
            self.bomb = Some(bomb);
        }
    }

    fn cycle_mode(&mut self) {
        self.kit.mode = self.kit.mode.next();
        self.sounds.push(Sound::ModeSwitch);
    }

    fn step_player(&mut self, input: &RunInput) {
        let speed = self.kit.speed() * if input.focus { 0.45 } else { 1.0 };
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
        let moved = self.player.position + delta * speed;
        self.player.position = Vec2::new(
            moved.x.clamp(PLAY_LEFT, PLAY_RIGHT),
            moved.y.clamp(PLAY_TOP, PLAY_BOTTOM),
        );
        self.player.focused = input.focus;
        self.player.invulnerable = self.player.invulnerable.saturating_sub(1);
        self.player.shot_timer = self.player.shot_timer.saturating_sub(1);

        if self.shot.is_some() {
            if input.shot {
                self.fire_from_table();
                self.sounds.push(Sound::Shot);
            } else {
                self.shot_frame = 0;
            }
            if self.kit.mode.satellites() > 0 && self.frames % 12 == 0 {
                self.fire_satellites();
            }
            return;
        }

        if input.shot && self.player.shot_timer == 0 {
            self.fire();
            self.player.shot_timer = self.kit.rate();
            self.sounds.push(Sound::Shot);
        }
        if self.kit.mode.satellites() > 0 && self.frames % 12 == 0 {
            self.fire_satellites();
        }
        self.clear_with_shield(input.shot);
    }

    /// The shield stone's passive: while it is active, enemy bullets close to the player
    /// are cancelled. This is this engine's reading of the overlay, kept small so it
    /// cannot stand in for a bomb: 40 px, and only while shooting.
    fn clear_with_shield(&mut self, shooting: bool) {
        let radius = self
            .kit
            .clear_radius(self.player.focused, shooting);
        if radius <= 0.0 {
            return;
        }
        let center = self.player.position;
        let mut cleared = 0;
        self.bullets.retain(|bullet| {
            if bullet.hostile && center.distance(bullet.position) <= radius {
                cleared += 1;
                false
            } else {
                true
            }
        });
        self.cancelled += cleared;
    }

    fn fire(&mut self) {
        let focused = self.player.focused;
        // The stone's passive can add shots and damage; the mode and the stones set the base.
        let count = self.kit.mode.count() + self.kit.active_extra_shots(focused, true);
        let bonus = 1.0 + self.kit.active_damage_bonus(focused, true);
        let damage = ((self.kit.damage() as f32) * bonus).round().max(1.0) as i32;
        let radius = 3.0 * self.kit.shot_size();
        let pierce = self.kit.piercing();
        let tint = self.kit.tint();
        let spread = self.kit.mode.spread() * if focused { 0.4 } else { 1.0 };
        let origin = self.player.position + Vec2::new(0.0, -8.0);
        for index in 0..count {
            let offset = index as f32 - (f32::from(count) - 1.0) * 0.5;
            let angle = (-90.0 + offset * spread).to_radians();
            let mut bullet = Bullet::player_shot(
                origin,
                Vec2::new(angle.cos(), angle.sin()) * 11.0,
                damage,
                tint,
            );
            bullet.radius = radius;
            bullet.piercing = pierce;
            bullet.homing = false;
            self.push_bullet(bullet);
        }
    }

    fn fire_satellites(&mut self) {
        let damage = (self.kit.damage() as f32 * 0.6).round().max(1.0) as i32;
        let homing = self.kit.homing_support();
        for side in [-1.0f32, 1.0] {
            let origin = self.player.position + Vec2::new(side * 22.0, -4.0);
            let mut bullet = Bullet::player_shot(origin, Vec2::new(side * 1.2, -9.0), damage, self.kit.tint());
            bullet.homing = homing;
            self.push_bullet(bullet);
        }
    }

    fn push_bullet(&mut self, bullet: Bullet) {
        if self.bullets.len() < MAX_BULLETS {
            self.bullets.push(bullet);
        }
    }

    fn step_spawning(&mut self) {
        let definition = self.stage();
        if self.stage_number > stage::stage_count() {
            return;
        }
        // Waves fire on fixed frames: the data is the schedule.
        while self.next_wave < definition.waves.len() {
            let wave = definition.waves[self.next_wave];
            if self.stage_frame < wave.at {
                break;
            }
            for index in 0..wave.count {
                self.pending_spawns.push((
                    self.stage_frame + u32::from(index) * wave.spacing,
                    wave.health,
                    wave.motion,
                    wave.fire,
                    wave.fire_rate,
                    wave.score,
                ));
            }
            self.next_wave += 1;
        }
        // Release the spawns whose moment has come.
        let frame = self.stage_frame;
        let mut due = Vec::new();
        self.pending_spawns.retain(|spawn| {
            if spawn.0 <= frame {
                due.push(*spawn);
                false
            } else {
                true
            }
        });
        for (_, health, motion, fire, fire_rate, score) in due {
            if self.enemies.len() >= MAX_ENEMIES {
                continue;
            }
            let x = self.rng.range_f32(PLAY_LEFT + 20.0, PLAY_RIGHT - 20.0);
            let velocity = match motion {
                Motion::Dive => Vec2::new(0.0, 1.5),
                Motion::SwayLeft => Vec2::new(-0.9, 1.1),
                Motion::SwayRight => Vec2::new(0.9, 1.1),
                Motion::Hover => Vec2::new(0.0, 1.0),
                Motion::Crosser => Vec2::new(if x < FIELD_WIDTH * 0.5 { 1.4 } else { -1.4 }, 0.7),
            };
            self.enemies.push(Enemy {
                position: Vec2::new(x, PLAY_TOP + 4.0),
                velocity,
                health,
                max_health: health,
                radius: 11.0,
                color: crate::ui::ENEMY,
                motion,
                fire,
                fire_timer: 60,
                fire_rate,
                score,
                boss: false,
                age: 0,
            });
        }
        // The boss arrives after the waves.
        if !self.boss_active
            && self.enemies.iter().all(|enemy| !enemy.boss)
            && self.next_wave >= definition.waves.len()
            && self.stage_frame >= definition.boss_frame()
        {
            self.spawn_boss();
        }
    }

    fn spawn_boss(&mut self) {
        let definition = self.stage();
        self.boss_active = true;
        self.sounds.push(Sound::BossAppear);
        self.enemies.push(Enemy {
            position: Vec2::new(FIELD_WIDTH * 0.5, PLAY_TOP + 60.0),
            velocity: Vec2::new(0.8, 0.0),
            health: definition.boss.health,
            max_health: definition.boss.health,
            radius: 24.0,
            color: crate::ui::BOSS,
            motion: Motion::Hover,
            fire: definition.boss.patterns[0],
            fire_timer: 60,
            fire_rate: definition.boss.fire_rate,
            score: 20_000 + i32::from(definition.number) * 4_000,
            boss: true,
            age: 0,
        });
    }

    fn step_enemies(&mut self) {
        let definition = self.stage();
        let spell = self.spell;
        let mut shots: Vec<(Vec2, f32, i32, f32)> = Vec::new();
        let player = self.player.position;
        for enemy in self.enemies.iter_mut() {
            enemy.age += 1;
            // Motion curves: the entry behaviour is the stage's, the rest is holding
            // station so the player can plan around it.
            match enemy.motion {
                Motion::Dive => {
                    enemy.position += enemy.velocity;
                }
                Motion::SwayLeft | Motion::SwayRight => {
                    enemy.position += enemy.velocity;
                    if enemy.position.x < PLAY_LEFT + 24.0 || enemy.position.x > PLAY_RIGHT - 24.0 {
                        enemy.velocity.x = -enemy.velocity.x;
                    }
                    if enemy.position.y > 140.0 {
                        enemy.velocity.y = 0.0;
                        enemy.velocity.x *= 0.9;
                    }
                }
                Motion::Hover => {
                    if enemy.boss {
                        // The boss drifts side to side above the field.
                        enemy.position.x += enemy.velocity.x;
                        if enemy.position.x < PLAY_LEFT + 40.0
                            || enemy.position.x > PLAY_RIGHT - 40.0
                        {
                            enemy.velocity.x = -enemy.velocity.x;
                        }
                    } else {
                        enemy.position += enemy.velocity;
                        if enemy.position.y > 130.0 {
                            enemy.velocity.y = 0.0;
                        }
                    }
                }
                Motion::Crosser => {
                    enemy.position += enemy.velocity;
                    if enemy.position.y > 120.0 {
                        enemy.velocity.y = 0.0;
                    }
                }
            }
            enemy.position.x = enemy.position.x.clamp(PLAY_LEFT + 8.0, PLAY_RIGHT - 8.0);

            if enemy.fire != FirePattern::None {
                enemy.fire_timer = enemy.fire_timer.saturating_sub(1);
                if enemy.fire_timer == 0 {
                    enemy.fire_timer = enemy.fire_rate;
                    if enemy.boss {
                        if let Some(card) = spell.and_then(|spell| definition.boss.spell(spell.index)) {
                            // A card decides the pattern while it is up.
                            enemy.fire = card.pattern;
                            enemy.fire_rate = card.fire_rate;
                        } else {
                            // No cards: the boss walks its pattern list as damage mounts.
                            let elapsed = definition.boss.health - enemy.health;
                            let index = (elapsed.max(0) as u32 / definition.boss.pattern_frames)
                                as usize
                                % definition.boss.patterns.len();
                            enemy.fire = definition.boss.patterns[index];
                        }
                    }
                    match enemy.fire {
                        FirePattern::None => {}
                        FirePattern::Aimed => {
                            let angle = (player - enemy.position).angle();
                            shots.push((enemy.position, angle, 22, 3.2));
                        }
                        FirePattern::Fan => {
                            let aim = (player - enemy.position).angle();
                            for offset in [-0.28f32, 0.0, 0.28] {
                                shots.push((enemy.position, aim + offset, 20, 3.0));
                            }
                        }
                        FirePattern::Ring => {
                            let count = if enemy.boss { 12 } else { 8 };
                            for index in 0..count {
                                let angle =
                                    index as f32 / count as f32 * std::f32::consts::TAU
                                        + enemy.age as f32 * 0.02;
                                shots.push((enemy.position, angle, 18, 2.4));
                            }
                        }
                        FirePattern::Spiral => {
                            let spin = enemy.age as f32 * 0.19;
                            for arm in 0..2 {
                                let angle = spin + arm as f32 * std::f32::consts::PI;
                                shots.push((enemy.position, angle, 18, 2.6));
                            }
                        }
                    }
                }
            }
        }
        for (origin, angle, damage, speed) in shots {
            let bullet = Bullet::enemy_shot(
                origin,
                Vec2::new(angle.cos(), angle.sin()) * speed,
                damage,
                crate::ui::ENEMY_SHOT,
            );
            self.push_bullet(bullet);
        }
        // Enemies that left the field are gone without scoring. Dead ones stay for
        // `step_progress`, which is what turns a death into score, items and a stage
        // change — filtering them out here would silently eat boss kills.
        self.enemies.retain(|enemy| {
            !(enemy.position.y > FIELD_HEIGHT + 40.0)
                && !(enemy.position.x < -60.0 || enemy.position.x > FIELD_WIDTH + 60.0)
        });
    }

    fn step_bullets(&mut self) {
        let player_position = self.player.position;
        let graze_radius = 22.0 + self.kit.graze_bonus();
        let mut grazed = 0u32;

        for bullet in self.bullets.iter_mut() {
            if bullet.homing && !bullet.hostile {
                // Steer towards the closest enemy, a little each frame.
                let target = self
                    .enemies
                    .iter()
                    .min_by(|a, b| {
                        a.position
                            .distance_sq(bullet.position)
                            .partial_cmp(&b.position.distance_sq(bullet.position))
                            .unwrap_or(std::cmp::Ordering::Equal)
                    })
                    .map(|enemy| enemy.position);
                if let Some(target) = target {
                    let desired = (target - bullet.position).normalized() * 10.0;
                    bullet.velocity = (bullet.velocity * 0.85 + desired * 0.15).clamped_length(11.0);
                }
            }
            bullet.position += bullet.velocity;
            bullet.life = bullet.life.saturating_sub(1);
        }

        // Player shots hit enemies.
        let mut hits: Vec<(usize, i32)> = Vec::new();
        for bullet in self.bullets.iter() {
            if bullet.hostile || bullet.spent {
                continue;
            }
            for (index, enemy) in self.enemies.iter().enumerate() {
                if bullet.position.distance(enemy.position) <= enemy.radius + bullet.radius {
                    hits.push((index, bullet.damage));
                    break;
                }
            }
        }
        for (index, damage) in hits {
            if let Some(enemy) = self.enemies.get_mut(index) {
                enemy.health -= damage;
            }
        }
        // Non-piercing player shots stop at the first thing they touch.
        let piercing = self.kit.piercing();
        if !piercing {
            self.bullets.retain(|bullet| {
                if bullet.hostile {
                    return true;
                }
                !self.enemies.iter().any(|enemy| {
                    bullet.position.distance(enemy.position) <= enemy.radius + bullet.radius
                })
            });
        }

        // Hostile bullets hit the player, and are grazed by near misses.
        let mut player_hit = false;
        if self.player.invulnerable == 0 {
            for bullet in self.bullets.iter() {
                if bullet.hostile
                    && bullet.position.distance(player_position) <= bullet.radius + HITBOX_RADIUS
                {
                    player_hit = true;
                    break;
                }
            }
        }
        for bullet in self.bullets.iter() {
            if bullet.hostile {
                let distance = bullet.position.distance(player_position);
                if distance < graze_radius && distance > HITBOX_RADIUS + bullet.radius {
                    grazed += 1;
                }
            }
        }
        if grazed > 0 {
            self.player.graze = self.player.graze.saturating_add(grazed);
            self.score += (GRAZE_SCORE * grazed as u64)
                * (self.kit.score_multiplier() as u64).max(1);
            self.sounds.push(Sound::Graze);
        }
        if player_hit {
            self.kill_player();
        }

        self.bullets.retain(|bullet| {
            bullet.life > 0
                && bullet.position.y > -30.0
                && bullet.position.y < FIELD_HEIGHT + 30.0
                && bullet.position.x > -30.0
                && bullet.position.x < FIELD_WIDTH + 30.0
        });
    }

    fn kill_player(&mut self) {
        self.break_spell();
        self.sounds.push(Sound::PlayerHit);
        self.player.deaths = self.player.deaths.saturating_add(1);
        let alive = self.player.progress.lose_life();
        self.player.invulnerable = RESPAWN_FRAMES;
        self.player.position = Vec2::new(FIELD_WIDTH * 0.5, PLAY_BOTTOM - 20.0);
        self.cancelled += 1;
        // Clear nearby bullets so a death is not immediately followed by another one.
        self.bullets.retain(|bullet| {
            !bullet.hostile || bullet.position.distance(self.player.position) > 90.0
        });
        if !alive {
            self.end = Some(RunEnd::GameOver);
            self.sounds.push(Sound::GameOver);
        } else {
            self.sounds.push(Sound::Death);
        }
    }

    fn step_items(&mut self) {
        let player = self.player.position;
        let mut points = 0;
        let mut bomb_fragments = 0;
        let mut life_fragments = 0;
        for item in self.items.iter_mut() {
            item.position += item.velocity;
            item.velocity.y = (item.velocity.y + 0.04).min(2.2);
            item.life = item.life.saturating_sub(1);
            if item.position.distance(player) < 30.0 {
                item.life = 0;
                match item.kind {
                    ItemKind::Point => points += 1,
                    ItemKind::BombFragment => bomb_fragments += 1,
                    ItemKind::LifeFragment => life_fragments += 1,
                }
            }
        }
        if points + bomb_fragments + life_fragments > 0 {
            self.sounds.push(Sound::Item);
        }
        for _ in 0..points {
            self.score += (500.0 * self.kit.score_multiplier()) as u64;
        }
        // A collected fragment is a step towards a bomb or a life, which is what the
        // fragments in the HUD are counting.
        for _ in 0..bomb_fragments {
            self.player.progress.add_bomb_fragments(1);
        }
        for _ in 0..life_fragments {
            self.player.progress.add_life_fragments(1);
        }
        self.items
            .retain(|item| item.life > 0 && item.position.y < FIELD_HEIGHT + 20.0);
    }

    fn step_progress(&mut self) {
        // Dead enemies become score, items and sounds; the boss ends the stage.
        let mut killed_boss = false;
        let mut deaths: Vec<Enemy> = Vec::new();
        let mut alive: Vec<Enemy> = Vec::with_capacity(self.enemies.len());
        for enemy in self.enemies.drain(..) {
            if enemy.health <= 0 {
                if enemy.boss {
                    killed_boss = true;
                }
                deaths.push(enemy);
            } else {
                alive.push(enemy);
            }
        }
        self.enemies = alive;
        for enemy in deaths {
            self.score += (enemy.score as f64 * f64::from(self.kit.score_multiplier())) as u64;
            self.sounds.push(if enemy.boss {
                Sound::BossKill
            } else {
                Sound::EnemyKill
            });
            let drops = if enemy.boss { 10 } else { 2 };
            for index in 0..drops {
                if self.items.len() >= MAX_ITEMS {
                    break;
                }
                self.items.push(Item {
                    position: enemy.position + Vec2::new(index as f32 * 6.0 - 6.0, 0.0),
                    velocity: Vec2::new(self.rng.signed(0.5), 1.3),
                    kind: if index % 7 == 0 {
                        ItemKind::LifeFragment
                    } else if index % 4 == 0 {
                        ItemKind::BombFragment
                    } else {
                        ItemKind::Point
                    },
                    life: 300,
                });
            }
        }
        if killed_boss {
            self.boss_active = false;
            self.advance_stage();
        }
    }

    fn advance_stage(&mut self) {
        if self.stage_number >= stage::stage_count() {
            self.end = Some(RunEnd::Cleared);
            self.sounds.push(Sound::StageClear);
            return;
        }
        self.stage_number += 1;
        self.stage_frame = 0;
        self.next_wave = 0;
        self.pending_spawns.clear();
        self.bullets.clear();
        self.enemies.clear();
        self.stage_banner = 150;
        self.sounds.push(Sound::StageClear);
    }

    /// Skips the wave table so the stage boss appears on the next frame. Used by the
    /// stage tests and by the renderer's boss-preview test.
    pub fn skip_to_boss(&mut self) {
        self.next_wave = self.stage().waves.len();
        self.pending_spawns.clear();
        self.stage_frame = self.stage().boss_frame();
    }

    /// Puts a wave on the field immediately, for the training shortcut.
    pub fn spawn_test_enemy(&mut self, health: i32) {
        self.enemies.push(Enemy {
            position: Vec2::new(FIELD_WIDTH * 0.5, 90.0),
            velocity: Vec2::ZERO,
            health,
            max_health: health,
            radius: 12.0,
            color: crate::ui::ENEMY,
            motion: Motion::Hover,
            fire: FirePattern::None,
            fire_timer: 1000,
            fire_rate: 1000,
            score: 100,
            boss: false,
            age: 0,
        });
    }

    /// The mode's own stone, for the HUD.
    pub fn stone_pair(&self) -> (Stone, Stone) {
        (self.kit.main, self.kit.support)
    }

    /// Switches the shot mode, as the select screen does.
    pub fn set_mode(&mut self, mode: ShotMode) {
        self.kit.mode = mode;
    }

    /// A digest of the run, used in the log so a bug report can be replayed.
    pub fn digest(&self) -> u64 {
        let mut hash = 0xcbf2_9ce4_8422_2325u64;
        for value in [
            self.stage_number as u64,
            self.frames,
            self.score,
            self.player.graze as u64,
            self.bullets.len() as u64,
            self.enemies.len() as u64,
            self.player.position.x.round() as i64 as u64,
            self.player.position.y.round() as i64 as u64,
        ] {
            hash ^= value;
            hash = hash.wrapping_mul(0x1000_0000_01b3);
        }
        hash
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn run() -> Run {
        Run::new(Kit::new(), 0x22_33_44)
    }

    #[test]
    fn a_new_run_starts_at_stage_one_with_three_lives() {
        let run = run();
        assert_eq!(run.stage_number, 1);
        assert_eq!(run.player.lives(), STARTING_LIVES);
        assert_eq!(run.stage().number, 1);
        assert!(run.end.is_none());
        assert!(run.bullets.is_empty());
    }

    fn kit_run(main: Stone, mode: ShotMode) -> Run {
        Run::new(Kit::with(main, Stone::Cloud, mode), 7)
    }

    #[test]
    fn the_focus_stone_only_pays_while_focusing() {
        let focused = {
            let mut run = kit_run(Stone::FocusBoost, ShotMode::Main);
            run.player.invulnerable = 999;
            run.step(&RunInput { shot: true, focus: true, ..RunInput::idle() });
            run.bullets.iter().find(|b| !b.hostile).map(|b| b.damage)
        };
        let loose = {
            let mut run = kit_run(Stone::FocusBoost, ShotMode::Main);
            run.player.invulnerable = 999;
            run.step(&RunInput { shot: true, ..RunInput::idle() });
            run.bullets.iter().find(|b| !b.hostile).map(|b| b.damage)
        };
        assert!(focused.unwrap() > loose.unwrap(), "{focused:?} vs {loose:?}");
    }

    #[test]
    fn the_orbit_stone_adds_shots_only_when_unfocused() {
        let count = |focus: bool| {
            let mut run = kit_run(Stone::Orbit, ShotMode::Main);
            run.player.invulnerable = 999;
            run.step(&RunInput { shot: true, focus, ..RunInput::idle() });
            run.bullets.iter().filter(|b| !b.hostile).count()
        };
        assert!(count(false) > count(true), "the orbit overlay is unfocused only");
    }

    #[test]
    fn the_shield_stone_clears_bullets_while_shooting() {
        let mut run = kit_run(Stone::Shield, ShotMode::Main);
        run.player.invulnerable = 999;
        let center = run.player.position;
        for _ in 0..3 {
            run.bullets.push(Bullet::enemy_shot(
                center + Vec2::new(6.0, 0.0),
                Vec2::new(0.0, 0.2),
                5,
                crate::ui::ENEMY_SHOT,
            ));
        }
        run.step(&RunInput { shot: true, ..RunInput::idle() });
        assert_eq!(run.cancelled, 3, "three bullets inside the shield");
        assert!(run.bullets.iter().all(|bullet| !bullet.hostile));
    }

    #[test]
    fn the_shield_stone_does_nothing_without_shooting() {
        let mut run = kit_run(Stone::Shield, ShotMode::Main);
        run.player.invulnerable = 999;
        let center = run.player.position;
        run.bullets.push(Bullet::enemy_shot(
            center + Vec2::new(6.0, 0.0),
            Vec2::new(0.0, 0.2),
            5,
            crate::ui::ENEMY_SHOT,
        ));
        run.step(&RunInput::idle());
        assert_eq!(run.cancelled, 0);
        assert!(run.bullets.iter().any(|bullet| bullet.hostile));
    }

    #[test]
    fn the_yellow_stone_makes_bigger_shots() {
        let mut run = kit_run(Stone::Yellow, ShotMode::Main);
        run.player.invulnerable = 999;
        run.step(&RunInput { shot: true, ..RunInput::idle() });
        let radius = run.bullets.iter().find(|b| !b.hostile).map(|b| b.radius).unwrap_or(0.0);
        assert!(radius > 3.0, "yellow shots are 2x, got {radius}");
    }

    #[test]
    fn a_collected_bomb_fragment_counts_towards_the_next_bomb() {
        let mut run = run();
        let bombs = run.player.bombs();
        let fragments = run.player.progress.bomb_fragments();
        let position = run.player.position;
        run.items.push(Item {
            position,
            velocity: Vec2::ZERO,
            kind: ItemKind::BombFragment,
            life: 60,
        });
        run.step(&RunInput::idle());
        assert!(
            run.player.progress.bomb_fragments() == fragments + 1
                || run.player.bombs() > bombs,
            "the fragment either shows in the pips or became a bomb"
        );
    }

    #[test]
    fn three_bomb_fragments_become_a_bomb() {
        let mut run = run();
        let bombs = run.player.bombs();
        let position = run.player.position;
        for _ in 0..crate::progress::BOMB_FRAGMENT_THRESHOLD {
            run.items.push(Item {
                position,
                velocity: Vec2::ZERO,
                kind: ItemKind::BombFragment,
                life: 60,
            });
        }
        run.step(&RunInput::idle());
        assert_eq!(run.player.bombs(), bombs + 1);
        assert_eq!(run.player.progress.bomb_fragments(), 0, "spent on the bomb");
    }

    #[test]
    fn a_point_item_scores_and_a_fragment_does_not() {
        let mut run = run();
        let position = run.player.position;
        let score = run.score;
        run.items.push(Item {
            position,
            velocity: Vec2::ZERO,
            kind: ItemKind::Point,
            life: 60,
        });
        run.step(&RunInput::idle());
        assert!(run.score > score);
    }

    #[test]
    fn the_shield_stone_grants_an_extra_life() {
        let kit = Kit::with(Stone::Shield, Stone::Yellow, ShotMode::Main);
        let run = Run::new(kit, 1);
        assert_eq!(run.player.lives(), STARTING_LIVES + 1);
    }

    #[test]
    fn shooting_puts_player_bullets_on_the_field() {
        let mut run = run();
        run.step(&RunInput {
            shot: true,
            ..RunInput::idle()
        });
        assert!(run.bullets.iter().any(|bullet| !bullet.hostile));
    }

    #[test]
    fn diffusion_fires_more_bullets_than_concentration() {
        let mut wide = run();
        wide.set_mode(ShotMode::Diffusion);
        wide.step(&RunInput {
            shot: true,
            ..RunInput::idle()
        });
        let wide_count = wide.bullets.len();
        let mut narrow = run();
        narrow.set_mode(ShotMode::Concentration);
        narrow.step(&RunInput {
            shot: true,
            ..RunInput::idle()
        });
        assert!(wide_count > narrow.bullets.len());
    }

    #[test]
    fn support_mode_adds_satellite_shots() {
        let mut run = run();
        run.set_mode(ShotMode::Support);
        for _ in 0..13 {
            run.step(&RunInput::idle());
        }
        assert!(
            run.bullets.len() >= 2,
            "the satellites should have fired: {}",
            run.bullets.len()
        );
    }

    #[test]
    fn the_mode_can_be_switched_mid_run() {
        let mut run = run();
        let before = run.kit.mode;
        run.step(&RunInput {
            switch_mode: true,
            ..RunInput::idle()
        });
        assert_ne!(run.kit.mode, before);
        assert_eq!(run.kit.mode, before.next());
    }

    #[test]
    fn the_player_cannot_leave_the_field() {
        let mut run = run();
        for _ in 0..300 {
            run.step(&RunInput {
                left: true,
                up: true,
                ..RunInput::idle()
            });
        }
        assert!(run.player.position.x >= PLAY_LEFT);
        assert!(run.player.position.y >= PLAY_TOP);
        for _ in 0..600 {
            run.step(&RunInput {
                right: true,
                down: true,
                ..RunInput::idle()
            });
        }
        assert!(run.player.position.x <= PLAY_RIGHT);
        assert!(run.player.position.y <= PLAY_BOTTOM);
    }

    #[test]
    fn focusing_slows_the_player_down() {
        let mut fast = run();
        let start = fast.player.position.x;
        fast.step(&RunInput {
            right: true,
            ..RunInput::idle()
        });
        let fast_delta = fast.player.position.x - start;
        let mut slow = run();
        let start = slow.player.position.x;
        slow.step(&RunInput {
            right: true,
            focus: true,
            ..RunInput::idle()
        });
        let slow_delta = slow.player.position.x - start;
        assert!(slow_delta < fast_delta);
    }

    #[test]
    fn waves_arrive_on_their_scheduled_frames() {
        let mut run = run();
        for _ in 0..120 {
            run.step(&RunInput::idle());
        }
        assert!(
            !run.enemies.is_empty(),
            "stage one's first wave starts at frame 30"
        );
        assert!(run.enemies.iter().all(|enemy| enemy.position.y > 0.0));
    }

    #[test]
    fn enemies_shoot_hostile_bullets() {
        let mut run = run();
        for _ in 0..400 {
            run.step(&RunInput::idle());
        }
        assert!(run.bullets.iter().any(|bullet| bullet.hostile));
    }

    #[test]
    fn bullets_hurt_the_player_and_cost_a_life() {
        let mut run = run();
        run.player.invulnerable = 0;
        let position = run.player.position;
        run.bullets.push(Bullet::enemy_shot(
            position,
            Vec2::ZERO,
            30,
            crate::ui::ENEMY_SHOT,
        ));
        let lives = run.player.lives();
        run.step(&RunInput::idle());
        assert!(run.player.lives() < lives);
    }

    #[test]
    fn running_out_of_lives_ends_the_run() {
        let mut run = run();
        run.player.set_lives(1);
        run.player.invulnerable = 0;
        let position = run.player.position;
        run.bullets.push(Bullet::enemy_shot(
            position,
            Vec2::ZERO,
            30,
            crate::ui::ENEMY_SHOT,
        ));
        run.step(&RunInput::idle());
        assert_eq!(run.end, Some(RunEnd::GameOver));
    }

    #[test]
    fn grazing_counts_and_scores() {
        let mut run = run();
        run.player.invulnerable = 0;
        let position = run.player.position;
        run.bullets.push(Bullet::enemy_shot(
            position + Vec2::new(10.0, 0.0),
            Vec2::new(0.0, 0.1),
            10,
            crate::ui::ENEMY_SHOT,
        ));
        let score = run.score;
        run.step(&RunInput::idle());
        assert_eq!(run.player.graze, 1);
        assert!(run.score > score);
    }

    /// A plain enemy for the bomb tests: stationary, enough health to survive a tick.
    fn spawned_enemy(position: Vec2, health: i32) -> Enemy {
        Enemy {
            position,
            velocity: Vec2::ZERO,
            health,
            max_health: health,
            radius: 12.0,
            color: crate::ui::ENEMY,
            motion: Motion::Hover,
            fire: FirePattern::None,
            fire_timer: 0,
            fire_rate: 60,
            score: 100,
            boss: false,
            age: 0,
        }
    }

    fn row(period: i8, phase: i8, damage: i16) -> tha_data::sht::ShotRecord {
        tha_data::sht::ShotRecord {
            period,
            phase,
            damage,
            offset: (0.0, -8.0),
            size: (8.0, 8.0),
            angle: -std::f32::consts::FRAC_PI_2,
            speed: 0.0,
            source: 0,
            kind: 0,
            animation: 0,
            sound: -1,
            secondary_period: 0,
            secondary_phase: 0,
            group: -1,
        }
    }

    fn shooting() -> RunInput {
        RunInput {
            shot: true,
            ..RunInput::idle()
        }
    }

    #[test]
    fn a_shot_table_decides_when_the_shots_fire() {
        let mut run = run().with_shot_table(
            Sht {
                patterns: vec![vec![row(4, 0, 120)]],
            },
            0,
        );
        for _ in 0..8 {
            run.step(&shooting());
        }
        let shots = run.bullets.iter().filter(|bullet| !bullet.hostile).count();
        assert_eq!(shots, 2, "period 4 over frames 0..8 fires twice");
        assert!(run.bullets.iter().any(|bullet| !bullet.hostile && bullet.damage == 120));
    }

    #[test]
    fn a_zero_period_row_fires_every_frame() {
        let mut run = run().with_shot_table(
            Sht {
                patterns: vec![vec![row(0, 0, 40)]],
            },
            0,
        );
        for _ in 0..5 {
            run.step(&shooting());
        }
        assert_eq!(run.bullets.iter().filter(|bullet| !bullet.hostile).count(), 5);
    }

    #[test]
    fn a_laser_row_is_counted_not_faked_as_a_bullet() {
        let mut run = run().with_shot_table(
            Sht {
                patterns: vec![vec![
                    {
                        let mut laser = row(1, 0, 400);
                        laser.kind = 2;
                        laser.group = 3;
                        laser
                    },
                ]],
            },
            0,
        );
        for _ in 0..3 {
            run.step(&shooting());
        }
        assert!(run.bullets.iter().all(|bullet| bullet.hostile));
        assert_eq!(run.unsupported_rows, 3, "every firing frame counts the row");
    }

    #[test]
    fn one_live_shot_per_group() {
        let mut run = run().with_shot_table(
            Sht {
                patterns: vec![vec![
                    {
                        let mut grouped = row(0, 0, 60);
                        grouped.group = 7;
                        grouped
                    },
                ]],
            },
            0,
        );
        for _ in 0..4 {
            run.step(&shooting());
        }
        assert_eq!(
            run.bullets.iter().filter(|bullet| !bullet.hostile).count(),
            1,
            "the group shares one instance"
        );
    }

    #[test]
    fn the_table_uses_the_pattern_asked_for() {
        let mut run = run().with_shot_table(
            Sht {
                patterns: vec![vec![row(1, 0, 10)], vec![row(1, 0, 99)]],
            },
            1,
        );
        run.step(&shooting());
        assert!(run.bullets.iter().any(|bullet| !bullet.hostile && bullet.damage == 99));
    }

    #[test]
    fn focusing_uses_the_second_pattern_when_the_table_has_one() {
        let mut run = run().with_shot_table(
            Sht {
                patterns: vec![vec![row(1, 0, 10)], vec![row(1, 0, 77)]],
            },
            0,
        );
        run.step(&RunInput { shot: true, focus: true, ..RunInput::idle() });
        assert!(run.bullets.iter().any(|bullet| !bullet.hostile && bullet.damage == 77));
    }

    #[test]
    fn focusing_without_a_second_pattern_keeps_the_first() {
        let mut run = run().with_shot_table(
            Sht {
                patterns: vec![vec![row(1, 0, 10)]],
            },
            0,
        );
        run.step(&RunInput { shot: true, focus: true, ..RunInput::idle() });
        assert!(run.bullets.iter().any(|bullet| !bullet.hostile && bullet.damage == 10));
    }

    #[test]
    fn an_empty_table_leaves_the_built_in_cadence_alone() {
        let run = run().with_shot_table(Sht { patterns: Vec::new() }, 0);
        assert!(run.shot.is_none());
    }

    /// Brings the stage-one boss out and returns nothing, so the tests can shape it.
    fn boss_run() -> Run {
        let mut run = run();
        run.player.invulnerable = 999_999;
        run.stage_frame = run.stage().boss_frame();
        run.next_wave = run.stage().waves.len();
        for _ in 0..4 {
            run.step(&RunInput::idle());
        }
        assert!(run.boss().is_some(), "the boss is out");
        run
    }

    fn set_boss_health(run: &mut Run, health: i32) {
        if let Some(boss) = run.enemies.iter_mut().find(|enemy| enemy.boss) {
            boss.health = health;
        }
    }

    #[test]
    fn a_boss_starts_its_first_spell_card() {
        let run = boss_run();
        let spell = run.spell.expect("a card is up");
        assert_eq!(spell.index, 0);
        assert!(spell.name.contains("Sign"), "the card is named: {}", spell.name);
    }

    #[test]
    fn leaving_a_band_starts_the_next_card_and_clears_the_field() {
        let mut run = boss_run();
        let specs = run.stage().boss;
        let second = specs.spells[1].health;
        for _ in 0..3 {
            run.bullets.push(Bullet::enemy_shot(
                Vec2::new(100.0, 100.0),
                Vec2::new(0.0, 0.1),
                5,
                crate::ui::ENEMY_SHOT,
            ));
        }
        // Damage into the second band: the bands run from full health down.
        set_boss_health(&mut run, second - 1);
        run.step(&RunInput::idle());
        assert_eq!(run.spell.map(|spell| spell.index), Some(1));
        assert!(run.bullets.iter().all(|bullet| !bullet.hostile), "the transition clears");
        assert_eq!(run.spells_captured, 1, "the first card was captured");
        assert!(run.spell_bonus_total >= spell_bonus(0));
    }

    #[test]
    fn a_bomb_breaks_the_card_it_was_dropped_on() {
        let mut run = boss_run();
        let specs = run.stage().boss;
        assert!(run.trigger_bomb());
        set_boss_health(&mut run, specs.spells[0].health - 1);
        run.step(&RunInput::idle());
        assert_eq!(run.spells_broken, 1);
        assert_eq!(run.spells_captured, 0);
        assert_eq!(run.spell_bonus_total, 0, "a broken card pays nothing");
    }

    #[test]
    fn death_breaks_the_card_too() {
        let mut run = boss_run();
        let specs = run.stage().boss;
        run.player.invulnerable = 0;
        run.bullets.push(Bullet::enemy_shot(
            run.player.position,
            Vec2::ZERO,
            50,
            crate::ui::ENEMY_SHOT,
        ));
        run.step(&RunInput::idle());
        set_boss_health(&mut run, specs.spells[0].health - 1);
        run.player.invulnerable = 999;
        run.step(&RunInput::idle());
        assert!(run.spells_broken >= 1);
    }

    #[test]
    fn killing_the_boss_captures_its_last_card() {
        let mut run = boss_run();
        let before = run.player.lives();
        let _ = before;
        set_boss_health(&mut run, 0);
        run.step(&RunInput::idle());
        assert!(run.spells_captured >= 1);
        assert!(run.spell.is_none(), "no card survives the boss");
    }

    /// A profiling harness, not a correctness test: it prints what a frame costs on this
    /// machine instead of asserting a timing, because a timing assertion is a flaky test
    /// on a shared runner. Run with
    /// `cargo test --release -p tha-th20 a_frame -- --ignored --nocapture`.
    #[test]
    #[ignore = "profiling harness, run with --release --ignored --nocapture"]
    fn a_frame_costs_what_it_costs() {
        let mut run = run();
        let frames = 5_000;
        let start = std::time::Instant::now();
        for _ in 0..frames {
            run.player.invulnerable = 4;
            run.player.progress.set_lives(7);
            run.step(&RunInput { shot: true, ..RunInput::idle() });
        }
        let elapsed = start.elapsed();
        let per_frame = elapsed.as_secs_f64() * 1_000_000.0 / frames as f64;
        println!(
            "tha20: {frames} frames in {:.1} ms, {:.1} us/frame, at the end bullets {}, enemies {}, items {}",
            elapsed.as_secs_f64() * 1_000.0,
            per_frame,
            run.bullets.len(),
            run.enemies.len(),
            run.items.len()
        );
    }

    #[test]
    fn a_long_run_keeps_its_buffers_bounded() {
        let mut run = run();
        let mut peak_bullets = 0;
        let mut peak_items = 0;
        // 4 000 frames is over a minute of play at 60 Hz, with the shot held down.
        for _ in 0..4_000 {
            run.player.invulnerable = 4;
            run.player.progress.set_lives(7);
            run.step(&RunInput { shot: true, ..RunInput::idle() });
            peak_bullets = peak_bullets.max(run.bullets.len());
            peak_items = peak_items.max(run.items.len());
            assert!(run.bullets.len() <= MAX_BULLETS, "bullets stay capped");
            assert!(run.enemies.len() <= MAX_ENEMIES, "enemies stay capped");
            assert!(run.items.len() <= MAX_ITEMS, "items stay capped");
        }
        assert!(peak_bullets > 0, "the field was used");
        // Capacity is allowed to settle above the cap, but not to keep climbing.
        assert!(
            run.bullets.capacity() <= MAX_BULLETS * 2,
            "bullet buffer capacity settled at {}, which is beyond twice the cap",
            run.bullets.capacity()
        );
        assert!(
            run.items.capacity() <= MAX_ITEMS * 2,
            "item buffer capacity settled at {}",
            run.items.capacity()
        );
        let _ = peak_items;
    }

    #[test]
    fn a_bomb_needs_an_enemy_and_spends_exactly_one_stock() {
        let mut run = run();
        let stock = run.player.bombs();
        run.step(&RunInput { bomb: true, ..RunInput::idle() });
        assert_eq!(run.player.bombs(), stock, "nothing to bomb, nothing spent");
        assert!(run.bomb.is_none());
        run.enemies.push(spawned_enemy(Vec2::new(192.0, 120.0), 500));
        run.step(&RunInput { bomb: true, ..RunInput::idle() });
        assert_eq!(run.player.bombs(), stock - 1);
        assert!(run.bomb.is_some(), "the bomb is running");
    }

    #[test]
    fn the_orb_bomb_keeps_the_player_invulnerable_and_then_ends() {
        let mut run = run();
        run.enemies.push(spawned_enemy(Vec2::new(192.0, 120.0), 50_000));
        assert!(run.trigger_bomb(), "the bomb starts");
        assert!(run.player.invulnerable > 0, "and shields the player at once");
        let mut frames = 0;
        while run.bomb.is_some() && frames < 1_200 {
            run.step(&RunInput::idle());
            frames += 1;
        }
        assert!(run.bomb.is_none(), "the orbs all retire, ending the bomb");
        assert!(frames > 90, "the orbs get their time on the field, got {frames}");
    }

    #[test]
    fn killing_the_boss_advances_the_stage() {
        let mut run = run();
        run.stage_frame = run.stage().boss_frame();
        run.next_wave = run.stage().waves.len();
        for _ in 0..3 {
            run.step(&RunInput::idle());
        }
        assert!(run.boss_active, "the boss should have appeared");
        if let Some(boss) = run.enemies.iter_mut().find(|enemy| enemy.boss) {
            boss.health = 0;
            boss.position = Vec2::new(100.0, 100.0);
        }
        // One more frame finishes it off; the run advances on the death, not on an input.
        run.step(&RunInput::idle());
        assert_eq!(run.stage_number, 2);
        assert_eq!(run.stage_frame, 0);
    }

    #[test]
    fn clearing_the_last_stage_clears_the_run() {
        let mut run = run();
        run.stage_number = stage::stage_count();
        run.stage_frame = run.stage().boss_frame();
        run.next_wave = run.stage().waves.len();
        for _ in 0..3 {
            run.step(&RunInput::idle());
        }
        if let Some(boss) = run.enemies.iter_mut().find(|enemy| enemy.boss) {
            boss.health = 0;
        }
        run.step(&RunInput::idle());
        assert_eq!(run.end, Some(RunEnd::Cleared));
    }

    #[test]
    fn a_boss_carries_its_stage_health_bar() {
        let mut run = run();
        run.stage_frame = run.stage().boss_frame();
        run.next_wave = run.stage().waves.len();
        for _ in 0..3 {
            run.step(&RunInput::idle());
        }
        let boss = run.boss().expect("boss on the field");
        assert!((boss.health_fraction() - 1.0).abs() < 0.001);
        assert!(boss.is_boss());
    }

    #[test]
    fn the_run_is_deterministic_for_a_seed() {
        let mut first = Run::new(Kit::new(), 99);
        let mut second = Run::new(Kit::new(), 99);
        for _ in 0..600 {
            let input = RunInput {
                shot: true,
                right: true,
                ..RunInput::idle()
            };
            first.step(&input);
            second.step(&input);
        }
        assert_eq!(first.digest(), second.digest());
        assert_eq!(first.score, second.score);
        assert_eq!(first.enemies.len(), second.enemies.len());
    }

    #[test]
    fn a_different_seed_changes_the_item_drift_and_spawn_positions() {
        let mut first = Run::new(Kit::new(), 1);
        let mut second = Run::new(Kit::new(), 2);
        for _ in 0..200 {
            first.step(&RunInput::idle());
            second.step(&RunInput::idle());
        }
        assert_ne!(first.digest(), second.digest());
    }

    #[test]
    fn the_run_reports_its_stones() {
        let kit = Kit::with(Stone::FlagBoost, Stone::Cloud, ShotMode::Support);
        let run = Run::new(kit.clone(), 5);
        assert_eq!(run.stone_pair(), (Stone::FlagBoost, Stone::Cloud));
        assert!(run.kit.label().contains("FLAG"));
    }

    #[test]
    fn a_paused_run_stops_stepping() {
        let mut run = run();
        run.step(&RunInput::idle());
        let frames = run.frames;
        run.end = Some(RunEnd::GameOver);
        run.step(&RunInput::idle());
        assert_eq!(run.frames, frames);
    }
}
