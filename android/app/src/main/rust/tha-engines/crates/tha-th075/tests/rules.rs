//! Integration tests: the engine driven the way the Android host drives it.
//!
//! These feed button masks into [`Engine::step`] the same way the host feeds
//! [`tha_core::input::InputSet`], and check the invariants a fight must never break:
//! fighters stay inside the stage, health stays in range, the state machine keeps
//! making progress, and the same seed plus the same inputs produce the same fight.

use tha_core::canvas::Canvas;
use tha_core::game::Game;
use tha_core::input::{button, InputSet, STICK_DEADZONE};
use tha075::combat::{
    Fighter, Phase, GROUND_Y, MAX_HEALTH, STAGE_LEFT, STAGE_RIGHT, VIEW_HEIGHT, VIEW_WIDTH,
};
use tha075::game::{Engine, Mode, Screen};

/// A deterministic input script, so a failure is reproducible.
struct Script {
    state: u64,
    frame: u64,
}

impl Script {
    fn new(seed: u64) -> Script {
        Script { state: seed | 1, frame: 0 }
    }

    fn next(&mut self) -> InputSet {
        self.state = self
            .state
            .wrapping_mul(6_364_136_223_846_793_005)
            .wrapping_add(1_442_695_040_888_963_407);
        let roll = (self.state >> 33) as u32;
        self.frame += 1;
        // Mostly neutral, sometimes a direction, sometimes a button: enough to exercise
        // walking, dashing, guarding, jumping and attacks without spamming.
        let mut held = 0u32;
        match roll % 10 {
            0 => held |= button::RIGHT,
            1 => held |= button::LEFT,
            2 => held |= button::DOWN,
            3 => held |= button::UP,
            4 => held |= button::A,
            5 => held |= button::B,
            6 => held |= button::C,
            7 => held |= button::D,
            8 => held |= button::A | button::RIGHT,
            _ => {}
        }
        let mut set = InputSet::new();
        set.p1.update(held, 0.0, 0.0, STICK_DEADZONE);
        set.p2.update(0, 0.0, 0.0, STICK_DEADZONE);
        set
    }
}

fn start_arcade(seed: u64) -> Engine {
    let mut engine = Engine::headless(seed);
    engine.mode = Mode::Arcade;
    engine.start_fight();
    engine
}

fn snapshot(fighter: &Fighter) -> (i32, i32, i32, i32, bool) {
    (
        fighter.health,
        fighter.x.round() as i32,
        fighter.y.round() as i32,
        fighter.spirit.round() as i32,
        fighter.airborne,
    )
}

#[test]
fn a_fight_runs_for_thousands_of_frames_without_breaking_an_invariant() {
    let mut engine = start_arcade(11);
    let mut script = Script::new(11);
    let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
    for frame in 0..3_000 {
        let inputs = script.next();
        engine.step(&inputs);
        if frame % 60 == 0 {
            engine.render(&mut canvas);
        }
        let battle = match engine.battle.as_ref() {
            Some(battle) => battle,
            None => break,
        };
        for fighter in &battle.fighters {
            assert!(
                fighter.x >= STAGE_LEFT - 0.5 && fighter.x <= STAGE_RIGHT + 0.5,
                "fighter left the stage at x = {} on frame {}",
                fighter.x,
                frame
            );
            assert!(
                fighter.health >= 0 && fighter.health <= MAX_HEALTH,
                "health out of range: {} on frame {}",
                fighter.health,
                frame
            );
            assert!(
                fighter.spirit >= 0.0 && fighter.spirit <= 1.0 + 1.0e-4,
                "spirit out of range: {} on frame {}",
                fighter.spirit,
                frame
            );
            assert!(
                fighter.y <= GROUND_Y + 0.5,
                "fighter fell through the floor: y = {} on frame {}",
                fighter.y,
                frame
            );
        }
    }
    // The fight either ended (result screen) or is still running; it must never get stuck
    // in the intro.
    match engine.screen {
        Screen::Fight => {
            let battle = engine.battle.as_ref().unwrap();
            assert!(
                matches!(battle.phase, Phase::Fight | Phase::RoundOver { .. } | Phase::MatchOver { .. }),
                "still in the intro after 3000 frames: {:?}",
                battle.phase
            );
        }
        Screen::Result => assert!(engine.summary.is_some()),
        other => panic!("unexpected screen {:?}", other),
    }
}

#[test]
fn the_same_seed_and_inputs_produce_the_same_fight() {
    let mut first = start_arcade(99);
    let mut second = start_arcade(99);
    let mut script_a = Script::new(7);
    let mut script_b = Script::new(7);
    for _ in 0..900 {
        first.step(&script_a.next());
        second.step(&script_b.next());
    }
    let a = first.battle.as_ref().unwrap();
    let b = second.battle.as_ref().unwrap();
    for index in 0..2 {
        assert_eq!(snapshot(&a.fighters[index]), snapshot(&b.fighters[index]));
        assert_eq!(a.fighters[index].state, b.fighters[index].state);
        assert_eq!(a.fighters[index].combos_taken, b.fighters[index].combos_taken);
    }
    assert_eq!(a.timer, b.timer);
    assert_eq!(a.projectiles.len(), b.projectiles.len());
}

#[test]
fn the_hud_and_field_draw_every_sixty_frames_of_a_fight() {
    let mut engine = start_arcade(5);
    let mut script = Script::new(5);
    let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
    let mut drawn = 0;
    for frame in 0..600 {
        engine.step(&script.next());
        if frame % 60 == 0 {
            engine.render(&mut canvas);
            assert!(canvas.pixels().iter().any(|pixel| *pixel != 0), "blank frame at {}", frame);
            drawn += 1;
        }
    }
    assert_eq!(drawn, 10);
}

#[test]
fn a_versus_fight_takes_input_from_both_players() {
    let mut engine = Engine::headless(3);
    engine.mode = Mode::Versus;
    engine.start_fight();
    let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
    let start_right = engine.battle.as_ref().unwrap().fighters[1].x;
    for _ in 0..90 {
        let mut inputs = InputSet::new();
        inputs.p1.update(0, 0.0, 0.0, STICK_DEADZONE);
        // Player two's default mapping has RIGHT on board code 15; here we inject the
        // resolved button mask directly, which is what the host does after the key map.
        inputs.p2.update(button::RIGHT, 0.0, 0.0, STICK_DEADZONE);
        engine.step(&inputs);
        engine.render(&mut canvas);
    }
    let battle = engine.battle.as_ref().unwrap();
    assert!(
        battle.fighters[1].x > start_right + 4.0,
        "player two did not walk: {} -> {}",
        start_right,
        battle.fighters[1].x
    );
}
