//! The computer opponent.
//!
//! The CPU plays with the same buttons a person has: it returns a [`LaneInput`], so it
//! can do nothing a player could not do. It aims at the enemy that matters, keeps its
//! distance from the bullets that are about to hit it, charges when it is safe, and
//! spends gauge on spirits instead of hoarding it. Difficulty changes how late it
//! reacts, not how much damage it deals — the same rule the launcher's other engines
//! follow, so a harder opponent never feels like it is cheating.

use crate::characters::AbilityCard;
use crate::world::{Lane, LaneInput, HITBOX_RADIUS};
use tha_core::math::Vec2;

/// How sharp the computer opponent is.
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

    pub fn from_index(index: usize) -> Difficulty {
        match index % 4 {
            0 => Difficulty::Easy,
            1 => Difficulty::Normal,
            2 => Difficulty::Hard,
            _ => Difficulty::Lunatic,
        }
    }

    /// How far ahead the opponent looks for a bullet that will hit it.
    pub fn reaction_frames(self) -> u32 {
        match self {
            Difficulty::Easy => 6,
            Difficulty::Normal => 12,
            Difficulty::Hard => 20,
            Difficulty::Lunatic => 30,
        }
    }

    /// How close a bullet has to come before it is worth moving.
    pub fn danger_radius(self) -> f32 {
        match self {
            Difficulty::Easy => 34.0,
            Difficulty::Normal => 52.0,
            Difficulty::Hard => 66.0,
            Difficulty::Lunatic => 80.0,
        }
    }

    /// Frames between decisions; a lower number is a twitchier opponent.
    pub fn decision_interval(self) -> u32 {
        match self {
            Difficulty::Easy => 8,
            Difficulty::Normal => 5,
            Difficulty::Hard => 3,
            Difficulty::Lunatic => 2,
        }
    }
}

/// The computer opponent's brain.
pub struct CpuBrain {
    pub difficulty: Difficulty,
    /// Cached input, regenerated every [`Difficulty::decision_interval`] frames.
    cached: LaneInput,
    /// Frames until the next decision.
    cooldown: u32,
    /// A deliberately held scope decision, so it does not flicker.
    scope_hold: u32,
    /// Frames spent charging, so it does not release at a level it did not mean to.
    charge_intent: u32,
}

impl CpuBrain {
    pub fn new(difficulty: Difficulty) -> CpuBrain {
        CpuBrain {
            difficulty,
            cached: LaneInput::idle(),
            cooldown: 0,
            scope_hold: 0,
            charge_intent: 0,
        }
    }

    /// The input for this frame.
    pub fn input(&mut self, lane: &Lane) -> LaneInput {
        if self.cooldown > 0 {
            self.cooldown -= 1;
            // Movement stays live between decisions so the opponent does not stutter, and
            // so does the charge: it is held until the level it was started for and then
            // let go.
            if self.cached.charge {
                self.cached.charge =
                    crate::world::charge_level(lane.player.charge_frames) < self.target_charge(lane);
                self.cached.shot = !self.cached.charge && lane.player.charge_recovery == 0;
            }
            return self.cached;
        }
        self.cooldown = self.difficulty.decision_interval();
        let input = self.decide(lane);
        self.cached = input;
        input
    }

    /// The charge level the opponent is working towards: high when the field is calm.
    fn target_charge(&self, lane: &Lane) -> u8 {
        let threats = self.threat_count(lane);
        match threats {
            0 => 4,
            1..=2 => 3,
            3..=5 => 2,
            _ => 1,
        }
    }

    fn decide(&mut self, lane: &Lane) -> LaneInput {
        let player = lane.player.position;
        let mut input = LaneInput::idle();

        // ── Where to stand ───────────────────────────────────────────────────
        let target = self.pick_target(lane);
        let desired_x = match target {
            Some(enemy) => enemy.0,
            None => crate::world::LANE_WIDTH * 0.5,
        };
        let danger = self.nearest_threat(lane);
        let dodge = self.dodge_vector(lane, danger);

        let mut move_x = if (desired_x - player.x).abs() > 10.0 {
            (desired_x - player.x).signum()
        } else {
            0.0
        };
        let mut move_y = 0.0;
        // Keep near the bottom third of the field unless a bullet forces a step.
        if player.y < crate::world::FIELD_BOTTOM - 90.0 {
            move_y += 0.6;
        } else if player.y > crate::world::FIELD_BOTTOM - 20.0 {
            move_y -= 0.4;
        }
        if dodge.length_sq() > 0.0 {
            move_x = dodge.x;
            move_y = dodge.y;
        }
        input.left = move_x < -0.25;
        input.right = move_x > 0.25;
        input.up = move_y < -0.25;
        input.down = move_y > 0.25;

        // ── Focus ────────────────────────────────────────────────────────────
        if danger.is_some_and(|distance| distance < self.difficulty.danger_radius()) {
            self.scope_hold = 20;
        }
        self.scope_hold = self.scope_hold.saturating_sub(1);
        input.focus = self.scope_hold > 0;

        // ── Shooting and charging ────────────────────────────────────────────
        // The shot and the aura are one decision: no shot comes out while the aura is up,
        // so the opponent charges only when it means to, holds the level it started for,
        // and shoots the rest of the time.
        let has_target = !lane.enemies.is_empty();
        let wanted = self.target_charge(lane);
        let charged = crate::world::charge_level(lane.player.charge_frames);
        if lane.player.charge_recovery > 0 {
            input.charge = false;
            input.shot = false;
        } else if lane.player.charge_frames > 0 {
            // Keep holding until the level is reached, then let go so it fires.
            input.charge = charged < wanted;
            self.charge_intent = self.charge_intent.saturating_add(1);
            input.shot = !input.charge;
        } else if has_target && wanted >= 2 && lane.player.gauge >= 1.0 {
            // Start a charge it can pay for: a level it cannot afford would be wasted.
            input.charge = true;
            self.charge_intent = 1;
            input.shot = false;
        } else {
            input.shot = has_target;
            self.charge_intent = 0;
        }

        // ── Spirits ──────────────────────────────────────────────────────────
        // Spend a segment when the field is busy and a segment is spare, because a
        // spirit kill is what puts an EX attack on the other player's field.
        let card_scale = if lane.player.card == AbilityCard::SpiritHaste { 2.0 } else { 1.0 };
        input.spirit = lane.player.gauge >= 2.0 * card_scale
            && lane.player.spirit_cooldown == 0
            && lane.enemies.len() + (lane.phase as usize) >= 3;

        input
    }

    fn pick_target(&self, lane: &Lane) -> Option<(f32, f32)> {
        let player = lane.player.position;
        let mut best: Option<(f32, f32, f32)> = None;
        for enemy in lane.enemies.iter() {
            // Aim at what is closest to the player, weighting bosses so the phase ends.
            let distance = enemy.position.distance(player)
                - if enemy.boss { 60.0 } else { 0.0 };
            if best.map_or(true, |(_, _, current)| distance < current) {
                best = Some((enemy.position.x, enemy.position.y, distance));
            }
        }
        best.map(|(x, y, _)| (x, y))
    }

    fn threat_count(&self, lane: &Lane) -> u32 {
        let player = lane.player.position;
        let radius = self.difficulty.danger_radius();
        lane.bullets
            .iter()
            .filter(|bullet| bullet.hostile && bullet.position.distance(player) < radius)
            .count() as u32
    }

    /// The distance to the bullet that is closest to hitting the player.
    fn nearest_threat(&self, lane: &Lane) -> Option<f32> {
        let player = lane.player.position;
        let lookahead = self.difficulty.reaction_frames() as f32;
        let mut best: Option<f32> = None;
        for bullet in lane.bullets.iter() {
            if !bullet.hostile {
                continue;
            }
            // Where the bullet will be when the player would arrive there.
            let future = bullet.position + bullet.velocity * lookahead;
            let distance = future.distance(player);
            if distance < self.difficulty.danger_radius()
                && best.map_or(true, |current| distance < current)
            {
                best = Some(distance);
            }
        }
        best
    }

    /// A direction that moves away from the bullets that are closing in.
    fn dodge_vector(&self, lane: &Lane, nearest: Option<f32>) -> Vec2 {
        if nearest.is_none() {
            return Vec2::ZERO;
        }
        let player = lane.player.position;
        let lookahead = self.difficulty.reaction_frames() as f32;
        let mut push = Vec2::ZERO;
        for bullet in lane.bullets.iter() {
            if !bullet.hostile {
                continue;
            }
            let future = bullet.position + bullet.velocity * lookahead;
            let offset = player - future;
            let distance = offset.length();
            if distance < self.difficulty.danger_radius() && distance > 0.001 {
                // Closer bullets push harder.
                let weight = 1.0 - distance / self.difficulty.danger_radius();
                push += offset.normalized() * weight;
            }
        }
        if push.length() < 0.01 {
            return Vec2::ZERO;
        }
        let push = push.normalized();
        // A bullet coming straight down is answered sideways: the bottom of the field
        // is a wall, not an escape route.
        let mut x = if push.x.abs() < 0.35 {
            if player.x < crate::world::LANE_WIDTH * 0.5 {
                1.0
            } else {
                -1.0
            }
        } else {
            push.x
        };
        // Never dodge into the wall: prefer the horizontal component near the edges.
        let margin = 40.0;
        if player.x < crate::world::FIELD_LEFT + margin && x < 0.0 {
            x = 0.6;
        }
        if player.x > crate::world::FIELD_RIGHT - margin && x > 0.0 {
            x = -0.6;
        }
        let y = if player.y > crate::world::FIELD_BOTTOM - 36.0 {
            -0.5
        } else {
            push.y
        };
        Vec2::new(x, y)
    }
}

/// The lane's own hitbox, exposed so the opponent's dodge margin matches the player's.
pub const CPU_HITBOX: f32 = HITBOX_RADIUS;

#[cfg(test)]
mod tests {
    use super::*;
    use crate::characters::CharacterId;
    use crate::world::{Bullet, Enemy, Lane, PendingKindPublic};
    use tha_core::math::Vec2;

    fn lane() -> Lane {
        Lane::new(1, CharacterId::Marisa, CharacterId::Marisa.profile().cards[0], 7)
    }

    fn enemy_at(x: f32, y: f32) -> Enemy {
        Enemy {
            position: Vec2::new(x, y),
            velocity: Vec2::ZERO,
            health: 200,
            radius: 12.0,
            color: 0,
            fire_timer: 0,
            fire_rate: 0,
            score: 100,
            boss: false,
            killed_by_spirit: false,
        }
    }

    #[test]
    fn difficulty_labels_and_indices_wrap() {
        assert_eq!(Difficulty::from_index(0), Difficulty::Easy);
        assert_eq!(Difficulty::from_index(3), Difficulty::Lunatic);
        assert_eq!(Difficulty::from_index(4), Difficulty::Easy);
        assert_eq!(Difficulty::Lunatic.label(), "LUNATIC");
    }

    #[test]
    fn a_harder_opponent_reacts_earlier_and_further() {
        assert!(Difficulty::Lunatic.reaction_frames() > Difficulty::Easy.reaction_frames());
        assert!(Difficulty::Lunatic.danger_radius() > Difficulty::Easy.danger_radius());
    }

    #[test]
    fn the_opponent_fires_when_there_is_something_to_shoot() {
        let mut lane = lane();
        lane.enemies.push(enemy_at(190.0, 100.0));
        // Without the gauge to pay for a charged attack, the answer is the shot.
        lane.player.gauge = 0.0;
        let mut brain = CpuBrain::new(Difficulty::Normal);
        let input = brain.input(&lane);
        assert!(input.shot, "the CPU must shoot at an enemy");
        assert!(!input.charge, "it must not charge what it cannot pay for");
    }

    #[test]
    fn the_opponent_charges_when_it_can_pay_for_the_attack() {
        let mut lane = lane();
        lane.enemies.push(enemy_at(190.0, 100.0));
        lane.player.gauge = 3.0;
        let mut brain = CpuBrain::new(Difficulty::Normal);
        let input = brain.input(&lane);
        assert!(input.charge, "with gauge in hand the CPU charges a sent attack");
        assert!(!input.shot, "and the shot is silent while it does");
    }

    #[test]
    fn the_opponent_holds_fire_when_the_field_is_empty() {
        let lane = lane();
        let mut brain = CpuBrain::new(Difficulty::Normal);
        let input = brain.input(&lane);
        assert!(!input.shot);
    }

    #[test]
    fn the_opponent_lines_up_with_its_target() {
        let mut lane = lane();
        lane.player.position = Vec2::new(60.0, 380.0);
        lane.enemies.push(enemy_at(320.0, 90.0));
        let mut brain = CpuBrain::new(Difficulty::Normal);
        let input = brain.input(&lane);
        assert!(input.right, "the CPU should move towards the enemy it is aiming at");
        assert!(!input.left);
    }

    #[test]
    fn the_opponent_moves_away_from_a_bullet_about_to_hit_it() {
        let mut lane = lane();
        lane.player.position = Vec2::new(192.0, 380.0);
        // A bullet coming straight down at the player.
        lane.bullets.push(
            Bullet::new(Vec2::new(192.0, 330.0), Vec2::new(0.0, 4.0), 20)
                .with_radius(6.0)
                .hostile(),
        );
        let mut brain = CpuBrain::new(Difficulty::Lunatic);
        let mut moved_horizontally = false;
        for _ in 0..4 {
            let input = brain.input(&lane);
            if input.left || input.right {
                moved_horizontally = true;
            }
        }
        assert!(moved_horizontally, "the CPU should step out of the way");
    }

    #[test]
    fn the_opponent_scopes_when_a_bullet_comes_close() {
        let mut lane = lane();
        lane.player.position = Vec2::new(192.0, 380.0);
        lane.bullets.push(
            Bullet::new(Vec2::new(192.0, 360.0), Vec2::new(0.0, 1.0), 20)
                .with_radius(5.0)
                .hostile(),
        );
        let mut brain = CpuBrain::new(Difficulty::Hard);
        let input = brain.input(&lane);
        assert!(input.focus, "a close bullet should make the CPU focus");
    }

    #[test]
    fn the_opponent_spends_gauge_on_spirits_when_the_field_is_busy() {
        let mut lane = lane();
        lane.player.gauge = 3.5;
        for index in 0..3 {
            lane.enemies.push(enemy_at(100.0 + index as f32 * 60.0, 80.0));
        }
        let mut brain = CpuBrain::new(Difficulty::Normal);
        let input = brain.input(&lane);
        assert!(input.spirit, "with a full gauge and enemies, spirits are worth it");
    }

    #[test]
    fn the_opponent_keeps_its_gauge_when_alone() {
        let mut lane = lane();
        lane.player.gauge = 3.5;
        let mut brain = CpuBrain::new(Difficulty::Normal);
        let input = brain.input(&lane);
        assert!(!input.spirit);
    }

    #[test]
    fn the_opponent_never_walks_into_the_wall() {
        let mut lane = lane();
        lane.player.position = Vec2::new(crate::world::FIELD_LEFT + 2.0, 380.0);
        lane.bullets.push(
            Bullet::new(
                Vec2::new(crate::world::FIELD_LEFT - 6.0, 370.0),
                Vec2::new(6.0, 0.0),
                10,
            )
            .with_radius(5.0)
            .hostile(),
        );
        let mut brain = CpuBrain::new(Difficulty::Lunatic);
        let input = brain.input(&lane);
        assert!(!input.left, "there is no room to dodge further left");
        assert!(input.right, "the only way out of a left-wall bullet is to the right");
    }

    #[test]
    fn the_same_lane_gives_the_same_input() {
        let mut lane = lane();
        lane.enemies.push(enemy_at(140.0, 120.0));
        lane.player.position = Vec2::new(100.0, 380.0);
        let mut first = CpuBrain::new(Difficulty::Hard);
        let mut second = CpuBrain::new(Difficulty::Hard);
        for _ in 0..40 {
            let a = first.input(&lane);
            let b = second.input(&lane);
            assert_eq!(a.shot, b.shot);
            assert_eq!(a.left, b.left);
            assert_eq!(a.right, b.right);
            assert_eq!(a.spirit, b.spirit);
        }
    }

    #[test]
    fn the_opponent_survives_a_played_out_lane() {
        let mut lane = lane();
        lane.player.invulnerable = 0;
        let mut brain = CpuBrain::new(Difficulty::Normal);
        // Give the lane a real barrage and let the opponent play against it.
        lane.receive_attack(PendingKindPublic::Volley, 6, 20);
        let mut hits = 0;
        for _ in 0..300 {
            let input = brain.input(&lane);
            for event in lane.step(&input, Vec2::ZERO) {
                if matches!(event, crate::world::LaneEvent::PlayerHit { .. }) {
                    hits += 1;
                }
            }
            lane.player.invulnerable = 60;
        }
        // The point of the test is that it plays at all without panicking and that it is
        // not hit on every single frame, not that it is unbeatable.
        assert!(hits < 100, "the CPU took {hits} hits in 300 frames");
        assert!(lane.player.gauge.is_finite());
    }
}
