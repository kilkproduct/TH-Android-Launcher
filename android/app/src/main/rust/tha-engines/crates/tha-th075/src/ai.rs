//! The CPU opponent.
//!
//! The original's AI is not documented, so this is deliberately a *heuristic* opponent
//! rather than an attempt to imitate it: it plays by exactly the same rules as a human
//! (it only produces button bits, never moves a fighter directly), and its strength is
//! tuned by four sampled parameters per difficulty — reaction time, guard chance,
//! aggression and how often it takes a risk.
//!
//! | difficulty | reaction | guard chance | damage taken scale |
//! |---|---|---|---|
//! | Easy | 22 frames | 25 % | 0.75× |
//! | Normal | 14 frames | 55 % | 1.00× |
//! | Hard | 8 frames | 80 % | 1.15× |
//! | Lunatic | 4 frames | 95 % | 1.30× |
//!
//! Behaviour it does implement, because the mechanics are documented:
//!
//! * walks and dashes in, keeps a distance it can attack from, and backs off when it
//!   has no spirit left;
//! * guards by holding back, crouch-guarding lows and stand-guarding jump-ins, which
//!   means it can be thrown off by a wrong-way guard like a player;
//! * fires projectiles when it has spirit and the opponent is far;
//! * declares a spell card (22D) once it has Sign Power and is hurt, then uses it
//!   (236D);
//! * spends a bomb (22C) when it is knocked down and the opponent is close.
//!
//! Everything is expressed as *button bits*, and the multi-frame inputs a fighting game
//! needs (double taps, quarter circles) are queued as short scripted bursts, so the
//! command matcher in `command.rs` sees the same input a player would produce.

use crate::combat::{other, Battle, Difficulty, Phase, State};
use crate::moves::MoveId;
use tha_core::input::button;
use tha_core::rng::Rng;

/// Frames a queued input script is allowed to be.
const SCRIPT_MAX: usize = 8;

/// What the CPU is trying to do right now.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Intent {
    Idle,
    Approach,
    Retreat,
    Guard,
    CrouchGuard,
    AttackLight,
    AttackHeavy,
    Projectile,
    DashIn,
    JumpIn,
    DeclareSpell,
    UseSpell,
    Bomb,
}

/// The CPU brain for one fighter slot.
pub struct CpuBrain {
    difficulty: Difficulty,
    rng: Rng,
    /// Frames of continuous threat seen, for the reaction-delay gate.
    threat_frames: u32,
    /// Frames left before the plan may change again.
    plan_frames: u32,
    intent: Intent,
    /// Pending scripted button presses, one mask per frame.
    script: [u32; SCRIPT_MAX],
    script_len: usize,
    script_pos: usize,
    /// Frames before another scripted action may start.
    cooldown: u32,
}

impl CpuBrain {
    pub fn new(difficulty: Difficulty, seed: u64) -> CpuBrain {
        CpuBrain {
            difficulty,
            rng: Rng::new(seed),
            threat_frames: 0,
            plan_frames: 0,
            intent: Intent::Idle,
            script: [0; SCRIPT_MAX],
            script_len: 0,
            script_pos: 0,
            cooldown: 0,
        }
    }

    pub fn intent(&self) -> Intent {
        self.intent
    }

    /// The buttons the CPU holds this frame.
    pub fn think(&mut self, battle: &Battle, slot: usize) -> u32 {
        if self.cooldown > 0 {
            self.cooldown -= 1;
        }
        if self.script_pos < self.script_len {
            let held = self.script[self.script_pos];
            self.script_pos += 1;
            if self.script_pos >= self.script_len {
                self.script_len = 0;
                self.script_pos = 0;
                self.cooldown = 12;
            }
            return held;
        }

        let me = &battle.fighters[slot];
        if !matches!(battle.phase, Phase::Fight)
            || matches!(me.state, State::Intro | State::Defeated | State::RoundWin)
        {
            self.intent = Intent::Idle;
            return 0;
        }
        let foe = &battle.fighters[other(slot)];
        let forward = if me.facing > 0 { button::RIGHT } else { button::LEFT };
        let backward = if me.facing > 0 { button::LEFT } else { button::RIGHT };
        let distance = (foe.x - me.x).abs();

        // Recovering from a hit means holding guard; the CPU cannot act during hitstun.
        if me.state == State::Hitstun {
            self.intent = Intent::Idle;
            return backward;
        }

        // Threat assessment: an opponent's move about to become active, or a projectile
        // closing in. The reaction gate is what makes Easy beatable.
        let threatened = self.is_threatened(battle, slot, distance);
        if threatened {
            self.threat_frames = self.threat_frames.saturating_add(1);
        } else {
            self.threat_frames = 0;
        }
        if threatened
            && self.threat_frames >= self.difficulty.reaction_frames()
            && self.script_len == 0
            && self.rng.chance(self.difficulty.block_chance())
        {
            let low = foe
                .move_state
                .map(|active| active.def.guard_kind == crate::moves::GuardKind::Low)
                .unwrap_or(false);
            self.intent = if low { Intent::CrouchGuard } else { Intent::Guard };
            // Attack-less guard: hold back, and down as well for a low.
            let mut held = backward;
            if low {
                held |= button::DOWN;
            }
            self.plan_frames = 6;
            return held;
        }

        if me.spirit_drained {
            // No spirit means no attacks: walk out of range until it refills.
            self.intent = Intent::Retreat;
            return if distance < 150.0 { backward } else { 0 };
        }

        // Spell cards: declare when hurt and holding Sign Power, use it when declared.
        if me.declared.is_some() && me.sign_power > 0 && distance < 200.0 && self.can_script() {
            if self.rng.chance(0.5) {
                self.begin_quarter_circle(button::D);
                self.intent = Intent::UseSpell;
                return self.script[0];
            }
        }
        if me.sign_power >= 2
            && !me.declared_this_round
            && me.health * 2 <= crate::combat::MAX_HEALTH
            && me.bombs > 0
            && self.can_script()
            && distance < 260.0
        {
            self.begin_double_down(button::D);
            self.intent = Intent::DeclareSpell;
            return self.script[0];
        }

        // Reversal bomb out of a knockdown, when the opponent is close.
        if me.state == State::Knockdown
            && me.bombs > 0
            && distance < 120.0
            && self.can_script()
            && self.rng.chance(0.35)
        {
            self.begin_double_down(button::C);
            self.intent = Intent::Bomb;
            return self.script[0];
        }

        if self.plan_frames > 0 {
            self.plan_frames -= 1;
            return self.hold_for_intent(battle, slot, distance, forward, backward);
        }
        self.choose_plan(battle, slot, distance, forward);
        self.hold_for_intent(battle, slot, distance, forward, backward)
    }

    /// True when the opponent is doing something that will hit soon.
    fn is_threatened(&self, battle: &Battle, slot: usize, distance: f32) -> bool {
        let foe = &battle.fighters[other(slot)];
        if let Some(active) = foe.move_state {
            let def = active.def;
            let about_to_start = def.startup.saturating_sub(active.frame) <= 4;
            let in_range = def.projectile.is_some() || distance < 130.0;
            if (def.is_active_frame(active.frame) || about_to_start) && in_range {
                return true;
            }
        }
        let me = &battle.fighters[slot];
        let my_position = tha_core::math::Vec2::new(me.x, me.y - 50.0);
        battle.projectiles.iter().any(|projectile| {
            projectile.owner == other(slot)
                && projectile.alive
                && (projectile.position - my_position).length() < 170.0
        })
    }

    fn can_script(&self) -> bool {
        self.cooldown == 0 && self.script_len == 0
    }

    fn choose_plan(&mut self, battle: &Battle, slot: usize, distance: f32, forward: u32) {
        let me = &battle.fighters[slot];
        let aggression = match self.difficulty {
            Difficulty::Easy => 0.35,
            Difficulty::Normal => 0.5,
            Difficulty::Hard => 0.65,
            Difficulty::Lunatic => 0.8,
        };
        let roll = self.rng.next_f32();

        if distance > 280.0 {
            // Far: close the gap, with the occasional projectile.
            if roll < 0.2 && me.spirit > 0.25 && self.can_script() {
                self.script = [button::C, 0, 0, 0, 0, 0, 0, 0];
                self.script_len = 2;
                self.script_pos = 0;
                self.intent = Intent::Projectile;
            } else if roll < 0.35 && me.spirit > 0.3 && self.can_script() {
                self.begin_dash(forward);
                self.intent = Intent::DashIn;
            } else {
                self.intent = Intent::Approach;
                self.plan_frames = self.difficulty.reaction_frames() + 6;
            }
        } else if distance > 140.0 {
            if roll < aggression * 0.5 && self.can_script() {
                self.begin_dash(forward);
                self.intent = Intent::DashIn;
            } else if roll < aggression && me.spirit > 0.2 && self.can_script() {
                self.script = [button::C, 0, 0, 0, 0, 0, 0, 0];
                self.script_len = 2;
                self.script_pos = 0;
                self.intent = Intent::Projectile;
            } else {
                self.intent = Intent::Approach;
                self.plan_frames = self.difficulty.reaction_frames() + 4;
            }
        } else {
            // Close: mix light and heavy buttons, and occasionally jump in.
            if roll < 0.12 && self.can_script() {
                self.script = [
                    button::UP,
                    button::UP | forward,
                    button::UP | forward | button::A,
                    0,
                    0,
                    0,
                    0,
                    0,
                ];
                self.script_len = 5;
                self.script_pos = 0;
                self.intent = Intent::JumpIn;
            } else if roll < 0.55 {
                self.script = [button::A, 0, 0, 0, 0, 0, 0, 0];
                self.script_len = 1;
                self.script_pos = 0;
                self.intent = Intent::AttackLight;
            } else if roll < 0.85 {
                self.script = [button::B, 0, 0, 0, 0, 0, 0, 0];
                self.script_len = 1;
                self.script_pos = 0;
                self.intent = Intent::AttackHeavy;
            } else {
                self.intent = Intent::Retreat;
                self.plan_frames = 10;
            }
        }
    }

    fn hold_for_intent(
        &self,
        battle: &Battle,
        slot: usize,
        distance: f32,
        forward: u32,
        backward: u32,
    ) -> u32 {
        let me = &battle.fighters[slot];
        match self.intent {
            Intent::Approach => {
                if distance < 90.0 {
                    0
                } else {
                    forward
                }
            }
            Intent::Retreat => {
                if distance > 220.0 {
                    0
                } else {
                    backward
                }
            }
            Intent::Guard | Intent::CrouchGuard => backward,
            Intent::DashIn => {
                // The dash started with a scripted double tap; keep running forward.
                forward
            }
            Intent::JumpIn => {
                if me.airborne {
                    forward
                } else {
                    0
                }
            }
            _ => 0,
        }
    }

    /// Queues `down, down, neutral, down + button`: the original's `22X` input.
    fn begin_double_down(&mut self, extra: u32) {
        self.script = [
            button::DOWN,
            button::DOWN,
            0,
            button::DOWN | extra,
            0,
            0,
            0,
            0,
        ];
        self.script_len = 5;
        self.script_pos = 0;
    }

    /// Queues a `66` dash: forward, forward, a neutral frame (which is what makes the
    /// buffer see two presses rather than one hold), then forward again.
    fn begin_dash(&mut self, forward: u32) {
        self.script = [forward, forward, 0, forward, 0, 0, 0, 0];
        self.script_len = 5;
        self.script_pos = 0;
    }

    /// Queues `236 + button`: the original's quarter-circle special input.
    fn begin_quarter_circle(&mut self, extra: u32) {
        self.script = [
            button::DOWN,
            button::DOWN | button::RIGHT,
            button::RIGHT,
            button::RIGHT,
            button::RIGHT | extra,
            0,
            0,
            0,
        ];
        self.script_len = 6;
        self.script_pos = 0;
    }
}

/// Convenience for the host: the move the CPU is aiming for, for the debug overlay.
pub fn trademark_move(intent: Intent) -> Option<MoveId> {
    match intent {
        Intent::AttackLight => Some(MoveId::A),
        Intent::AttackHeavy => Some(MoveId::B),
        Intent::Projectile => Some(MoveId::FarA),
        Intent::DeclareSpell => Some(MoveId::SpellFirst),
        Intent::UseSpell => Some(MoveId::SpellFirst),
        Intent::Bomb => Some(MoveId::Bomb),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::characters::CharacterId;
    use crate::combat::DEFAULT_LIVES;
    use tha_core::input::InputState;

    fn battle_at(distance: f32) -> Battle {
        let mut battle = Battle::new(CharacterId::Reimu, CharacterId::Marisa, DEFAULT_LIVES, 99);
        battle.phase = Phase::Fight;
        battle.fighters[0].state = State::Idle;
        battle.fighters[1].state = State::Idle;
        battle.fighters[1].x = battle.fighters[0].x + distance;
        battle
    }

    fn state_from(held: u32) -> InputState {
        let mut input = InputState::default();
        input.update(held, 0.0, 0.0, 0.1);
        input
    }

    #[test]
    fn a_distant_cpu_walks_towards_the_player() {
        let battle = battle_at(400.0);
        let mut brain = CpuBrain::new(Difficulty::Normal, 1);
        let mut saw_forward = false;
        for _ in 0..40 {
            let held = brain.think(&battle, 1);
            // Player two faces left, so advancing means pressing left.
            if held & button::LEFT != 0 {
                saw_forward = true;
            }
        }
        assert!(saw_forward, "the CPU never walked towards the player");
    }

    #[test]
    fn a_threatened_cpu_holds_back() {
        let mut battle = battle_at(70.0);
        // Give player one an active move so player two sees a threat.
        battle.fighters[0].start_move(
            MoveId::B,
            crate::moves::move_def(CharacterId::Reimu, MoveId::B).unwrap(),
        );
        if let Some(active) = battle.fighters[0].move_state.as_mut() {
            active.frame = active.def.startup;
        }
        // Lunatic guards almost always; give it enough frames to react.
        let mut brain = CpuBrain::new(Difficulty::Lunatic, 7);
        let mut guarded = false;
        for _ in 0..20 {
            let held = brain.think(&battle, 1);
            if held & button::RIGHT != 0 {
                guarded = true;
            }
        }
        assert!(guarded, "the CPU never guarded a live attack");
    }

    #[test]
    fn a_drained_cpu_does_not_attack() {
        let mut battle = battle_at(80.0);
        battle.fighters[1].spirit = 0.0;
        battle.fighters[1].spirit_drained = true;
        let mut brain = CpuBrain::new(Difficulty::Hard, 3);
        for _ in 0..120 {
            let held = brain.think(&battle, 1);
            assert_eq!(held & (button::A | button::B | button::C), 0);
        }
    }

    #[test]
    fn the_cpu_script_produces_a_real_double_tap() {
        let mut brain = CpuBrain::new(Difficulty::Lunatic, 5);
        brain.begin_double_down(button::C);
        // Feed the script through a command buffer the way the battle would.
        let mut buffer = crate::command::CommandBuffer::new();
        for frame in 0..6u64 {
            let held = if (frame as usize) < brain.script_len {
                brain.script[frame as usize]
            } else {
                0
            };
            buffer.record(frame, tha_core::input::numpad_direction(held), 0);
        }
        assert!(buffer.double_tap_any(2, 3));
        assert!(!buffer.double_tap_any(4, 3));
    }

    #[test]
    fn the_cpu_script_produces_a_real_dash_double_tap() {
        let mut brain = CpuBrain::new(Difficulty::Normal, 2);
        brain.begin_dash(button::LEFT);
        let mut buffer = crate::command::CommandBuffer::new();
        for frame in 0..5u64 {
            let held = brain.script[frame as usize];
            buffer.record(frame, tha_core::input::numpad_direction(held), 0);
        }
        assert!(buffer.double_tap(4, 4));
    }

    #[test]
    fn the_cpu_can_declare_and_use_a_spell() {
        let mut battle = battle_at(150.0);
        battle.fighters[1].sign_power = 4;
        battle.fighters[1].health = 2_000;
        let mut brain = CpuBrain::new(Difficulty::Hard, 11);
        let mut declared = false;
        for _ in 0..30 {
            let held = brain.think(&battle, 1);
            let input = state_from(held);
            let player = state_from(0);
            battle.step(&[player, input]);
            if battle.fighters[1].declared_this_round {
                declared = true;
                break;
            }
        }
        assert!(declared, "the CPU never declared its spell card");
    }

    #[test]
    fn intents_map_to_moves_for_the_debug_overlay() {
        assert_eq!(trademark_move(Intent::Bomb), Some(MoveId::Bomb));
        assert_eq!(trademark_move(Intent::Idle), None);
    }
}
