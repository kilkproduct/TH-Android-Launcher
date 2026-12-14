//! The run: player, bullets, enemies, bosses, items and the six-stage progression.
//!
//! *Stone God Resurrection* is a single-player vertical danmaku game. One lane, six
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

use crate::stage::{self, FirePattern, Motion, StageDef};
use crate::stones::{AnomalyStone, Kit, ShotMode};

/// Play field size, the same as the other engines in the launcher.
pub const FIELD_WIDTH: f32 = 384.0;
pub const FIELD_HEIGHT: f32 = 448.0;
pub const PLAY_LEFT: f32 = 14.0;
pub const PLAY_RIGHT: f32 = FIELD_WIDTH - 14.0;
pub const PLAY_TOP: f32 = 16.0;
pub const PLAY_BOTTOM: f32 = FIELD_HEIGHT - 18.0;
/// Player hitbox radius.
pub const HITBOX_RADIUS: f32 = 3.0;
/// Lives a run starts with, before stones.
pub const STARTING_LIVES: u8 = 3;
/// Frames of invulnerability after a death.
pub const RESPAWN_FRAMES: u32 = 120;
/// Gauge needed for a stone burst.
pub const BURST_GAUGE: f32 = 1.0;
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

/// A fallen enemy's point item or gauge item.
#[derive(Clone, Copy, Debug)]
pub struct Item {
    pub position: Vec2,
    pub velocity: Vec2,
    pub gauge: bool,
    pub life: u32,
}

/// The player.
#[derive(Clone, Copy, Debug)]
pub struct Player {
    pub position: Vec2,
    pub lives: u8,
    /// 0..=1; a full gauge pays for one stone burst.
    pub gauge: f32,
    pub invulnerable: u32,
    /// True when the scope button is held: slower, tighter, small hitbox.
    pub focused: bool,
    pub shot_timer: u32,
    pub graze: u32,
    pub deaths: u8,
    /// Frames the burst flash lasts.
    pub burst_flash: u32,
}

impl Player {
    pub fn new(extra_lives: u8) -> Player {
        Player {
            position: Vec2::new(FIELD_WIDTH * 0.5, PLAY_BOTTOM - 20.0),
            lives: STARTING_LIVES + extra_lives,
            gauge: 0.0,
            invulnerable: 90,
            focused: false,
            shot_timer: 0,
            graze: 0,
            deaths: 0,
            burst_flash: 0,
        }
    }
}

/// The player's input for one frame.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RunInput {
    pub shot: bool,
    pub focus: bool,
    /// Pressed to spend a full gauge on a stone burst.
    pub burst: bool,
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
            burst: state.pressed(button::C),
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
            burst: false,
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
    /// Best chain… not a chain game: this counts bullets cancelled by a burst.
    pub cancelled: u32,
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
        }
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
        self.player.burst_flash = self.player.burst_flash.saturating_sub(1);

        self.step_input(input);
        self.step_player(input);
        self.step_spawning();
        self.step_enemies();
        self.step_bullets();
        self.step_items();
        self.step_progress();
    }

    fn step_input(&mut self, input: &RunInput) {
        // On a phone there is one special button (labelled with the current stone), so it
        // does the thing that makes sense: spend a full gauge, and otherwise change the
        // shot mode. A keyboard keeps the two separate (D switches, C bursts).
        if input.switch_mode {
            self.cycle_mode();
        } else if input.burst {
            if self.player.gauge >= BURST_GAUGE {
                self.stone_burst();
            } else {
                self.cycle_mode();
            }
        }
    }

    fn cycle_mode(&mut self) {
        self.kit.mode = self.kit.mode.next();
        self.sounds.push(Sound::ModeSwitch);
    }

    fn stone_burst(&mut self) {
        self.player.gauge = 0.0;
        self.player.burst_flash = 30;
        self.sounds.push(Sound::Burst);
        let centre = self.player.position;
        // Every hostile bullet on the field turns into score; that is what a stone burst
        // is for, and it is why the gauge is worth grazing for.
        let mut cancelled = 0;
        self.bullets.retain(|bullet| {
            if bullet.hostile {
                cancelled += 1;
                false
            } else {
                true
            }
        });
        self.cancelled += cancelled;
        self.score += u64::from(cancelled) * (120.0 * self.kit.score_multiplier()) as u64;
        // Heavy damage to everything on the field, bosses included.
        let damage = (600.0 * self.kit.score_multiplier()) as i32;
        for enemy in self.enemies.iter_mut() {
            let distance = enemy.position.distance(centre);
            if distance < 260.0 {
                enemy.health -= (damage as f32 * (1.0 - distance / 300.0)) as i32;
            }
        }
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

        if input.shot && self.player.shot_timer == 0 {
            self.fire();
            self.player.shot_timer = self.kit.rate();
            self.sounds.push(Sound::Shot);
        }
        if self.kit.mode.satellites() > 0 && self.frames % 12 == 0 {
            self.fire_satellites();
        }
    }

    fn fire(&mut self) {
        let count = self.kit.mode.count();
        let damage = self.kit.damage();
        let spread = self.kit.mode.spread() * if self.player.focused { 0.4 } else { 1.0 };
        let origin = self.player.position + Vec2::new(0.0, -8.0);
        for index in 0..count {
            let offset = index as f32 - (f32::from(count) - 1.0) * 0.5;
            let angle = (-90.0 + offset * spread).to_radians();
            let mut bullet =
                Bullet::player_shot(origin, Vec2::new(angle.cos(), angle.sin()) * 11.0, damage, self.kit.tint());
            bullet.piercing = self.kit.piercing();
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
        if self.bullets.len() < 320 {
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
            if self.enemies.len() >= 16 {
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
                        // The boss walks its pattern list as the fight goes on.
                        let elapsed = definition.boss.health - enemy.health;
                        let index = (elapsed.max(0) as u32 / definition.boss.pattern_frames)
                            as usize
                            % definition.boss.patterns.len();
                        enemy.fire = definition.boss.patterns[index];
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
            let gain = self.kit.gauge_per_graze() * grazed as f32;
            self.player.gauge = (self.player.gauge + gain).min(BURST_GAUGE);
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
        self.sounds.push(Sound::PlayerHit);
        self.player.deaths = self.player.deaths.saturating_add(1);
        self.player.lives = self.player.lives.saturating_sub(1);
        self.player.invulnerable = RESPAWN_FRAMES;
        self.player.gauge = 0.0;
        self.player.position = Vec2::new(FIELD_WIDTH * 0.5, PLAY_BOTTOM - 20.0);
        self.cancelled += 1;
        // Clear nearby bullets so a death is not immediately followed by another one.
        self.bullets.retain(|bullet| {
            !bullet.hostile || bullet.position.distance(self.player.position) > 90.0
        });
        if self.player.lives == 0 {
            self.end = Some(RunEnd::GameOver);
            self.sounds.push(Sound::GameOver);
        } else {
            self.sounds.push(Sound::Death);
        }
    }

    fn step_items(&mut self) {
        let player = self.player.position;
        let mut points = 0;
        let mut gauge_items = 0;
        for item in self.items.iter_mut() {
            item.position += item.velocity;
            item.velocity.y = (item.velocity.y + 0.04).min(2.2);
            item.life = item.life.saturating_sub(1);
            if item.position.distance(player) < 30.0 {
                item.life = 0;
                if item.gauge {
                    gauge_items += 1;
                } else {
                    points += 1;
                }
            }
        }
        if points + gauge_items > 0 {
            self.sounds.push(Sound::Item);
        }
        for _ in 0..points {
            self.score += (500.0 * self.kit.score_multiplier()) as u64;
        }
        for _ in 0..gauge_items {
            self.player.gauge = (self.player.gauge + 0.12).min(BURST_GAUGE);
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
                self.items.push(Item {
                    position: enemy.position + Vec2::new(index as f32 * 6.0 - 6.0, 0.0),
                    velocity: Vec2::new(self.rng.signed(0.5), 1.3),
                    gauge: index % 4 == 0,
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
    pub fn stone_pair(&self) -> (AnomalyStone, AnomalyStone) {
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
        assert_eq!(run.player.lives, STARTING_LIVES);
        assert_eq!(run.stage().number, 1);
        assert!(run.end.is_none());
        assert!(run.bullets.is_empty());
    }

    #[test]
    fn the_earth_stone_grants_an_extra_life() {
        let kit = Kit::with(AnomalyStone::Earth, AnomalyStone::Moon, ShotMode::Main);
        let run = Run::new(kit, 1);
        assert_eq!(run.player.lives, STARTING_LIVES + 1);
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
        let lives = run.player.lives;
        run.step(&RunInput::idle());
        assert!(run.player.lives < lives);
    }

    #[test]
    fn running_out_of_lives_ends_the_run() {
        let mut run = run();
        run.player.lives = 1;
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
    fn grazing_fills_the_gauge_and_scores() {
        let mut run = run();
        run.player.invulnerable = 0;
        run.player.gauge = 0.0;
        let position = run.player.position;
        run.bullets.push(Bullet::enemy_shot(
            position + Vec2::new(10.0, 0.0),
            Vec2::new(0.0, 0.1),
            10,
            crate::ui::ENEMY_SHOT,
        ));
        let score = run.score;
        run.step(&RunInput::idle());
        assert!(run.player.gauge > 0.0);
        assert!(run.score > score);
    }

    #[test]
    fn a_full_gauge_can_be_spent_on_a_stone_burst() {
        let mut run = run();
        run.player.gauge = BURST_GAUGE;
        run.player.invulnerable = 999;
        for _ in 0..20 {
            run.bullets.push(Bullet::enemy_shot(
                Vec2::new(100.0, 200.0),
                Vec2::new(0.0, 0.2),
                10,
                crate::ui::ENEMY_SHOT,
            ));
        }
        run.step(&RunInput {
            burst: true,
            ..RunInput::idle()
        });
        assert!(run.player.gauge < BURST_GAUGE);
        assert!(
            !run.bullets.iter().any(|bullet| bullet.hostile),
            "a burst clears the field"
        );
        assert!(run.cancelled >= 20);
    }

    #[test]
    fn a_burst_without_gauge_cycles_the_shot_mode_instead() {
        let mut run = run();
        run.player.gauge = 0.3;
        let before = run.kit.mode;
        run.bullets.push(Bullet::enemy_shot(
            Vec2::new(100.0, 200.0),
            Vec2::new(0.0, 0.2),
            10,
            crate::ui::ENEMY_SHOT,
        ));
        run.step(&RunInput {
            burst: true,
            ..RunInput::idle()
        });
        // Nothing was cancelled, but the single special button still did something.
        assert!(run.bullets.iter().any(|bullet| bullet.hostile));
        assert_eq!(run.kit.mode, before.next());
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
            boss.health = 1;
            boss.position = Vec2::new(100.0, 100.0);
        }
        // A burst finishes it off.
        run.player.gauge = BURST_GAUGE;
        run.player.position = Vec2::new(100.0, 200.0);
        run.step(&RunInput {
            burst: true,
            ..RunInput::idle()
        });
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
            boss.health = 1;
        }
        run.player.gauge = BURST_GAUGE;
        run.player.position = Vec2::new(FIELD_WIDTH * 0.5, 200.0);
        run.step(&RunInput {
            burst: true,
            ..RunInput::idle()
        });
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
        let kit = Kit::with(AnomalyStone::Water, AnomalyStone::Star, ShotMode::Support);
        let run = Run::new(kit.clone(), 5);
        assert_eq!(run.stone_pair(), (AnomalyStone::Water, AnomalyStone::Star));
        assert!(run.kit.label().contains("WATER"));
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
