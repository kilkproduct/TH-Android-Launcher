//! The Touhou 07.5 engine: modes, menus, the fight loop and the `Game` contract.
//!
//! Screen flow:
//!
//! ```text
//! Title ──▶ Mode ──▶ Character ──▶ Stage ──▶ Fight ──▶ Result ──▶ Mode
//!                                       ▲         │
//!                                       └── pause ┘ (resume / options / quit)
//! ```
//!
//! Modes:
//!
//! * **Arcade** — the player fights a five-opponent ladder on one life set each; a loss
//!   ends the run.
//! * **Versus** — two players on one device (second keyboard mapping, second controller,
//!   or the on-screen board's player-two side).
//! * **Training** — infinite health, a frozen timer and a passive opponent, for learning
//!   command inputs and cancels.
//!
//! The engine never touches the file system except through [`EnginePaths`], and never
//! modifies the player's data without writing a complete file first (config saves are
//! atomic, see `tha_core::config`).

use crate::ai::CpuBrain;
use crate::characters::CharacterId;
use crate::combat::{
    Battle, BattleEvent, Difficulty, Phase, DEFAULT_LIVES, MAX_HEALTH, ROUND_FRAMES,
    VIEW_HEIGHT, VIEW_WIDTH,
};
use crate::hud::{self, HudOptions};
use crate::moves;
use crate::render::{self, Stage};
use tha_core::audio::{Mixer, ToneSpec, Wave};
use tha_core::canvas::{self, Canvas};
use tha_core::config::Config;
use tha_core::game::{EnginePaths, Game, StepResult};
use tha_core::input::{button, InputSet, KeyMap, MenuFrame, MenuInput, STICK_DEADZONE};
use tha_core::{engine_error, engine_log, FRAME_DT};
use tha_platform::music::ImportedSoundtrack;

/// Which game mode a fight belongs to.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mode {
    Arcade,
    Versus,
    Training,
}

impl Mode {
    pub fn label(self) -> &'static str {
        match self {
            Mode::Arcade => "ARCADE",
            Mode::Versus => "VERSUS",
            Mode::Training => "TRAINING",
        }
    }
}

/// The five opponents of an arcade run, ending with the shrine maiden's rival.
pub const ARCADE_LADDER: [CharacterId; 5] = [
    CharacterId::Marisa,
    CharacterId::Sakuya,
    CharacterId::Youmu,
    CharacterId::Remilia,
    CharacterId::Suika,
];

/// The screen the engine is showing.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Screen {
    Title,
    Mode,
    Character {
        choosing: usize,
    },
    Stage,
    Fight,
    Pause {
        selection: usize,
    },
    Result,
    Options {
        selection: usize,
    },
    MoveList {
        character: usize,
        scroll: usize,
    },
}

/// The menu entries of the mode screen.
const MODE_ITEMS: [&str; 5] = ["ARCADE", "VERSUS", "TRAINING", "OPTIONS", "MOVE LIST"];
/// The menu entries of the options screen.
const OPTION_ITEMS: [&str; 7] = [
    "DIFFICULTY",
    "STAGE",
    "MASTER VOLUME",
    "EFFECTS VOLUME",
    "MUSIC VOLUME",
    "SHOW HITBOXES",
    "BACK",
];
/// The menu entries of the pause screen.
const PAUSE_ITEMS: [&str; 3] = ["RESUME", "OPTIONS", "QUIT TO MODE"];

/// What the result screen reports.
#[derive(Clone, Copy, Debug)]
pub struct MatchSummary {
    pub player_won: bool,
    pub arcade_cleared: bool,
    pub opponent: CharacterId,
    pub damage_dealt: i32,
    pub hits_landed: u32,
    pub round: u8,
    pub difficulty: Difficulty,
}

/// One engine instance.
pub struct Engine {
    pub screen: Screen,
    pub battle: Option<Battle>,
    pub summary: Option<MatchSummary>,
    pub stage: Stage,
    pub difficulty: Difficulty,
    pub mode: Mode,
    pub p1_character: CharacterId,
    pub p2_character: CharacterId,
    pub ladder_position: usize,
    pub hud: HudOptions,
    pub frame: u64,
    pub canvas_size: (u32, u32),
    /// Cursor on the mode menu, kept out of `Screen` so it stays `Copy`.
    pub mode_cursor: u8,

    cpu: Option<CpuBrain>,
    mixer: Mixer,
    config: Config,
    config_path: Option<std::path::PathBuf>,
    config_warnings: Vec<String>,
    keys1: KeyMap,
    keys2: KeyMap,
    menu: MenuInput,
    menu2: MenuInput,
    /// Set while the host has paused us for the background; the simulation freezes.
    suspended: bool,
    music_stage: Option<Stage>,
    /// The player's own soundtrack, once the host has opened it. `None` means the music
    /// was not imported (or this is a test), and the engine runs silently.
    music: Option<ImportedSoundtrack>,
    /// Seed for the deterministic generator; recorded so a run can be reproduced.
    pub seed: u64,
}

impl Engine {
    /// Builds the engine, loading configuration from the save directory.
    pub fn new(paths: &EnginePaths, seed: u64) -> Engine {
        let mut config = match Config::load(paths.config_file()) {
            Ok(config) => config,
            Err(error) => {
                engine_log!("no usable config, using defaults: {}", error.headline());
                let mut config = Config::new();
                config.set_path(paths.config_file());
                config
            }
        };
        let mut keys1 = KeyMap::new();
        let mut keys2 = KeyMap::new();
        if !keys1.read_config(&mut config, "p1") {
            keys1 = KeyMap::fighting_default();
        }
        if !keys2.read_config(&mut config, "p2") {
            keys2 = KeyMap::fighting_default_player2();
        }
        let difficulty = Difficulty::from_index(config.get_i32_clamped("game.difficulty", 1, 0, 3) as usize);
        let stage_index = config.get_i32_clamped("game.stage", 0, 0, 3) as usize;
        let hud = HudOptions {
            show_hitboxes: config.get_bool("game.hitboxes", false),
            show_debug: config.get_bool("game.debug", false),
        };
        let warnings = config.warnings().to_vec();

        let mut mixer = Mixer::new();
        mixer.set_master_volume(config.get_f32_clamped("audio.master", 0.8, 0.0, 1.0));
        mixer.set_sfx_volume(config.get_f32_clamped("audio.sfx", 0.8, 0.0, 1.0));
        mixer.set_music_volume(config.get_f32_clamped("audio.music", 0.55, 0.0, 1.0));

        let mut engine = Engine {
            screen: Screen::Title,
            battle: None,
            summary: None,
            stage: Stage::ALL[stage_index.min(Stage::ALL.len() - 1)],
            difficulty,
            mode: Mode::Arcade,
            p1_character: CharacterId::Reimu,
            p2_character: CharacterId::Marisa,
            ladder_position: 0,
            hud,
            frame: 0,
            canvas_size: (VIEW_WIDTH, VIEW_HEIGHT),
            mode_cursor: 0,
            cpu: None,
            mixer,
            config,
            config_path: Some(paths.config_file()),
            config_warnings: warnings,
            keys1,
            keys2,
            menu: MenuInput::new(),
            menu2: MenuInput::new(),
            suspended: false,
            music_stage: None,
            music: None,
            seed,
        };
        engine.start_menu_music();
        engine
    }

    /// Builds an engine with no configuration file, for tests and the host's
    /// `--nogame` smoke check.
    pub fn headless(seed: u64) -> Engine {
        let root = std::env::temp_dir().join(format!("tha075-headless-{}", std::process::id()));
        let paths = EnginePaths::from_internal_storage(root, "tha075");
        let mut engine = Engine::new(&paths, seed);
        engine.config_path = None;
        engine
    }

    // ── Music and sound ────────────────────────────────────────────────────────

    /// Hands the engine the player's own soundtrack and starts it.
    ///
    /// The host opens the track from the imported game directory; an engine with no
    /// soundtrack runs silently, which is the honest behaviour when the music was not
    /// imported, and what the tests exercise.
    pub fn use_imported_music(&mut self, music: Option<ImportedSoundtrack>) {
        self.music = music;
        self.start_menu_music();
    }

    /// Restarts the imported soundtrack from its beginning, if there is one.
    pub fn start_music(&mut self) {
        let Some(music) = self.music.as_ref() else {
            return;
        };
        let name = music.name().to_string();
        if music.restart(&mut self.mixer) {
            engine_log!("tha075: music {} restarted", name);
        } else {
            engine_error!("tha075: could not reopen music {}", name);
        }
    }

    fn start_menu_music(&mut self) {
        self.start_music();
        self.music_stage = None;
    }

    fn start_stage_music(&mut self) {
        let stage = self.stage;
        if self.music_stage != Some(stage) {
            self.start_music();
            self.music_stage = Some(stage);
        }
    }

    /// One frame of sound effects for the events a battle produced.
    fn play_battle_sounds(&mut self, events: &[Option<BattleEvent>]) {
        for event in events.iter().flatten() {
            let spec: Option<ToneSpec> = match event {
                BattleEvent::Hit { damage, blocked, .. } => Some(if *blocked {
                    ToneSpec::new(Wave::Noise, 900.0, 0.05).with_volume(0.18).with_sweep(420.0)
                } else {
                    let weight = (*damage as f32 / 1_200.0).clamp(0.2, 1.0);
                    ToneSpec::new(Wave::Square, 220.0 + 260.0 * weight, 0.07)
                        .with_volume(0.28)
                        .with_sweep(120.0)
                }),
                BattleEvent::Graze { .. } => {
                    Some(ToneSpec::new(Wave::Sine, 1_400.0, 0.04).with_volume(0.12))
                }
                BattleEvent::MoveStarted { sound, .. } => Some(match sound {
                    crate::moves::MoveSound::Swing => ToneSpec::new(Wave::Noise, 700.0, 0.05).with_volume(0.1),
                    crate::moves::MoveSound::HeavySwing => ToneSpec::new(Wave::Noise, 420.0, 0.09).with_volume(0.16),
                    crate::moves::MoveSound::Projectile => {
                        ToneSpec::new(Wave::Triangle, 880.0, 0.07).with_volume(0.14).with_sweep(1_320.0)
                    }
                    crate::moves::MoveSound::HeavyProjectile => {
                        ToneSpec::new(Wave::Saw, 520.0, 0.12).with_volume(0.16).with_sweep(900.0)
                    }
                    crate::moves::MoveSound::Spell => {
                        ToneSpec::new(Wave::Saw, 320.0, 0.35).with_volume(0.22).with_sweep(1_600.0)
                    }
                    crate::moves::MoveSound::Bomb => {
                        ToneSpec::new(Wave::Noise, 240.0, 0.4).with_volume(0.28).with_sweep(60.0)
                    }
                }),
                BattleEvent::ProjectileFired { .. } => None,
                BattleEvent::SpellDeclared { .. } => {
                    Some(ToneSpec::new(Wave::Triangle, 660.0, 0.5).with_volume(0.24).with_sweep(1_760.0))
                }
                BattleEvent::SpellUsed { .. } => None,
                BattleEvent::BombUsed { .. } => None,
                BattleEvent::Knockdown { .. } => {
                    Some(ToneSpec::new(Wave::Noise, 160.0, 0.18).with_volume(0.24))
                }
                BattleEvent::ItemCollected { kind, .. } => Some(match kind {
                    crate::combat::ItemKind::Spirit => {
                        ToneSpec::new(Wave::Sine, 1_200.0, 0.05).with_volume(0.1)
                    }
                    crate::combat::ItemKind::Bomb => {
                        ToneSpec::new(Wave::Sine, 1_600.0, 0.09).with_volume(0.12)
                    }
                }),
                BattleEvent::RoundEnded { .. } => {
                    Some(ToneSpec::new(Wave::Square, 440.0, 0.5).with_volume(0.2).with_sweep(220.0))
                }
                BattleEvent::MatchEnded { .. } => {
                    Some(ToneSpec::new(Wave::Triangle, 330.0, 0.8).with_volume(0.22).with_sweep(660.0))
                }
            };
            if let Some(spec) = spec {
                self.mixer.play(spec);
            }
        }
    }

    fn play_menu_move(&mut self) {
        self.mixer.play(ToneSpec::new(Wave::Square, 660.0, 0.03).with_volume(0.1));
    }

    fn play_menu_confirm(&mut self) {
        self.mixer
            .play(ToneSpec::new(Wave::Triangle, 520.0, 0.09).with_volume(0.16).with_sweep(880.0));
    }

    fn play_menu_cancel(&mut self) {
        self.mixer.play(ToneSpec::new(Wave::Square, 300.0, 0.06).with_volume(0.12));
    }

    // ── Match lifecycle ────────────────────────────────────────────────────────

    /// Starts a fight with the configured characters and mode.
    pub fn start_fight(&mut self) {
        let p2 = match self.mode {
            Mode::Arcade => ARCADE_LADDER[self.ladder_position.min(ARCADE_LADDER.len() - 1)],
            _ => self.p2_character,
        };
        let lives = match self.mode {
            Mode::Training => 1,
            _ => DEFAULT_LIVES,
        };
        let mut battle = Battle::new(self.p1_character, p2, lives, self.seed ^ (self.frame << 8));
        battle.difficulty = self.difficulty;
        battle.cpu_damage_scale = match self.mode {
            Mode::Arcade => self.difficulty.cpu_damage_scale(),
            _ => 1.0,
        };
        if self.mode == Mode::Training {
            battle.fighters[1].health = MAX_HEALTH;
            battle.timer = ROUND_FRAMES;
        }
        self.battle = Some(battle);
        self.summary = None;
        self.cpu = match self.mode {
            Mode::Arcade => Some(CpuBrain::new(self.difficulty, self.seed ^ 0x9E37)),
            _ => None,
        };
        self.p2_character = p2;
        self.screen = Screen::Fight;
        self.start_stage_music();
        engine_log!(
            "fight: {} vs {} ({}) on {} at {}",
            self.p1_character.name(),
            p2.name(),
            self.mode.label(),
            self.stage.name(),
            self.difficulty.label()
        );
    }

    /// Ends the current match and shows the result screen.
    fn finish_match(&mut self, winner: usize) {
        let (opponent, damage, hits, round) = match self.battle.as_ref() {
            Some(battle) => (
                battle.fighters[1].character,
                battle.fighters[0].damage_dealt,
                battle.fighters[0].hits_taken,
                battle.round_number,
            ),
            None => (self.p2_character, 0, 0, 1),
        };
        let player_won = winner == 0;
        let arcade_cleared = player_won
            && self.mode == Mode::Arcade
            && self.ladder_position + 1 >= ARCADE_LADDER.len();
        self.summary = Some(MatchSummary {
            player_won,
            arcade_cleared,
            opponent,
            damage_dealt: damage,
            hits_landed: hits,
            round,
            difficulty: self.difficulty,
        });
        if player_won && self.mode == Mode::Arcade && !arcade_cleared {
            self.ladder_position += 1;
        }
        self.screen = Screen::Result;
        self.battle = None;
        self.cpu = None;
        self.start_menu_music();
    }

    // ── Step ──────────────────────────────────────────────────────────────────

    /// Steps the engine one frame.
    pub fn step(&mut self, inputs: &InputSet) -> StepResult {
        self.frame = self.frame.saturating_add(1);
        if self.suspended {
            return StepResult::Continue;
        }
        let menu = self.menu.update(&inputs.p1);
        let menu2 = self.menu2.update(&inputs.p2);
        match self.screen {
            Screen::Title => self.step_title(inputs),
            Screen::Mode => self.step_mode(&menu),
            Screen::Character { choosing } => self.step_character(&menu, &menu2, choosing),
            Screen::Stage => self.step_stage(&menu),
            Screen::Fight => self.step_fight(inputs),
            Screen::Pause { selection } => self.step_pause(&menu, selection),
            Screen::Result => self.step_result(&menu),
            Screen::Options { selection } => self.step_options(&menu, selection),
            Screen::MoveList { character, scroll } => self.step_move_list(&menu, character, scroll),
        }
    }

    fn step_title(&mut self, inputs: &InputSet) -> StepResult {
        if inputs.p1.pressed(button::START | button::A | button::B | button::C | button::D) {
            self.play_menu_confirm();
            self.screen = Screen::Mode;
            self.menu.reset();
            self.menu2.reset();
        }
        if inputs.p1.pressed(button::PAUSE) {
            return StepResult::Quit;
        }
        StepResult::Continue
    }

    fn step_mode(&mut self, menu: &MenuFrame) -> StepResult {
        let mut selection = self.mode_selection();
        if menu.up {
            selection = (selection + MODE_ITEMS.len() - 1) % MODE_ITEMS.len();
            self.play_menu_move();
        }
        if menu.down {
            selection = (selection + 1) % MODE_ITEMS.len();
            self.play_menu_move();
        }
        self.set_mode_selection(selection);
        if menu.cancel {
            self.play_menu_cancel();
            self.screen = Screen::Title;
            return StepResult::Continue;
        }
        if menu.confirm {
            self.play_menu_confirm();
            match selection {
                0 => {
                    self.mode = Mode::Arcade;
                    self.ladder_position = 0;
                    self.screen = Screen::Character { choosing: 0 };
                }
                1 => {
                    self.mode = Mode::Versus;
                    self.screen = Screen::Character { choosing: 0 };
                }
                2 => {
                    self.mode = Mode::Training;
                    self.screen = Screen::Character { choosing: 0 };
                }
                3 => self.screen = Screen::Options { selection: 0 },
                _ => {
                    self.screen = Screen::MoveList {
                        character: self.p1_character.index(),
                        scroll: 0,
                    }
                }
            }
            self.menu.reset();
            self.menu2.reset();
        }
        StepResult::Continue
    }

    /// The mode menu keeps its cursor in a tiny field so the screen enum stays `Copy`.
    fn mode_selection(&self) -> usize {
        (self.mode_cursor as usize).min(MODE_ITEMS.len() - 1)
    }

    fn set_mode_selection(&mut self, selection: usize) {
        self.mode_cursor = (selection % MODE_ITEMS.len()) as u8;
    }

    fn step_character(&mut self, menu: &MenuFrame, menu2: &MenuFrame, choosing: usize) -> StepResult {
        let roster = CharacterId::roster();
        let mut cursor = if choosing == 0 {
            self.p1_character.index()
        } else {
            self.p2_character.index()
        };
        let frame = if choosing == 0 { menu } else { menu2 };
        if frame.left {
            cursor = (cursor + roster.len() - 1) % roster.len();
            self.play_menu_move();
        }
        if frame.right {
            cursor = (cursor + 1) % roster.len();
            self.play_menu_move();
        }
        if frame.up {
            cursor = (cursor + roster.len() - 4).max(0) % roster.len();
            self.play_menu_move();
        }
        if frame.down {
            cursor = (cursor + 4) % roster.len();
            self.play_menu_move();
        }
        if choosing == 0 {
            self.p1_character = roster[cursor.min(roster.len() - 1)];
        } else {
            self.p2_character = roster[cursor.min(roster.len() - 1)];
        }
        if frame.cancel {
            self.play_menu_cancel();
            self.screen = Screen::Mode;
            self.menu.reset();
            self.menu2.reset();
            return StepResult::Continue;
        }
        if frame.confirm {
            self.play_menu_confirm();
            if choosing == 0 && self.mode == Mode::Versus {
                self.screen = Screen::Character { choosing: 1 };
                self.menu2.reset();
            } else {
                if self.mode != Mode::Versus {
                    // Single player: the CPU plays the ladder's next opponent, or the
                    // character the player picked against in training.
                    self.p2_character = match self.mode {
                        Mode::Arcade => ARCADE_LADDER[self.ladder_position.min(ARCADE_LADDER.len() - 1)],
                        _ => CharacterId::Marisa,
                    };
                }
                self.screen = Screen::Stage;
            }
        }
        StepResult::Continue
    }

    fn step_stage(&mut self, menu: &MenuFrame) -> StepResult {
        let stages = Stage::ALL;
        let mut index = stages.iter().position(|stage| *stage == self.stage).unwrap_or(0);
        if menu.left {
            index = (index + stages.len() - 1) % stages.len();
            self.play_menu_move();
        }
        if menu.right {
            index = (index + 1) % stages.len();
            self.play_menu_move();
        }
        self.stage = stages[index];
        if menu.cancel {
            self.play_menu_cancel();
            self.screen = Screen::Character { choosing: 0 };
            return StepResult::Continue;
        }
        if menu.confirm {
            self.play_menu_confirm();
            self.start_fight();
        }
        StepResult::Continue
    }

    fn step_fight(&mut self, inputs: &InputSet) -> StepResult {
        if inputs.p1.pressed(button::PAUSE) {
            self.play_menu_confirm();
            self.screen = Screen::Pause { selection: 0 };
            self.menu.reset();
            return StepResult::Continue;
        }

        let versus = self.mode == Mode::Versus;
        let training = self.mode == Mode::Training;
        let mut p2 = inputs.p2;
        let p1 = inputs.p1;
        let mut finished: Option<usize> = None;
        let mut events = [None; 24];

        {
            let battle = match self.battle.as_mut() {
                Some(battle) => battle,
                None => return StepResult::Continue,
            };
            if training {
                // A training dummy: guards when it is not being hit but never attacks.
                let dummy = if battle.fighters[1].health > MAX_HEALTH / 2 { button::LEFT } else { 0 };
                p2.update(dummy, 0.0, 0.0, STICK_DEADZONE);
                battle.timer = ROUND_FRAMES;
            } else if !versus {
                if let Some(cpu) = self.cpu.as_mut() {
                    let held = cpu.think(battle, 1);
                    p2.update(held, 0.0, 0.0, STICK_DEADZONE);
                }
            }

            battle.step(&[p1, p2]);

            if training {
                // Training never ends: refill both fighters, keep the round alive.
                for fighter in battle.fighters.iter_mut() {
                    fighter.health = MAX_HEALTH;
                    fighter.red_health = 0;
                    fighter.lives = 1;
                    fighter.bars = crate::combat::BARS_PER_LIFE;
                }
                battle.timer = ROUND_FRAMES;
                if matches!(battle.phase, Phase::MatchOver { winner: 0, .. }) {
                    battle.phase = Phase::Fight;
                }
            }

            for (index, event) in battle.events.iter().take(events.len()).enumerate() {
                events[index] = Some(*event);
            }
            if let Phase::MatchOver { winner, frames } = battle.phase {
                if frames > 90 {
                    finished = Some(winner);
                }
            }
        }

        self.play_battle_sounds(&events);
        if let Some(winner) = finished {
            self.finish_match(winner);
        }
        StepResult::Continue
    }

    fn step_pause(&mut self, menu: &MenuFrame, selection: usize) -> StepResult {
        let mut selection = selection.min(PAUSE_ITEMS.len() - 1);
        if menu.up {
            selection = (selection + PAUSE_ITEMS.len() - 1) % PAUSE_ITEMS.len();
            self.play_menu_move();
        }
        if menu.down {
            selection = (selection + 1) % PAUSE_ITEMS.len();
            self.play_menu_move();
        }
        self.screen = Screen::Pause { selection };
        if menu.cancel {
            self.play_menu_cancel();
            self.screen = Screen::Fight;
            return StepResult::Continue;
        }
        if menu.confirm {
            self.play_menu_confirm();
            match selection {
                0 => self.screen = Screen::Fight,
                1 => self.screen = Screen::Options { selection: 0 },
                _ => {
                    self.battle = None;
                    self.cpu = None;
                    self.screen = Screen::Mode;
                    self.start_menu_music();
                }
            }
        }
        StepResult::Continue
    }

    fn step_result(&mut self, menu: &MenuFrame) -> StepResult {
        if menu.confirm || menu.cancel {
            self.play_menu_confirm();
            self.ladder_position = 0;
            self.screen = Screen::Mode;
            self.menu.reset();
            self.menu2.reset();
        }
        StepResult::Continue
    }

    fn step_options(&mut self, menu: &MenuFrame, selection: usize) -> StepResult {
        let mut selection = selection.min(OPTION_ITEMS.len() - 1);
        if menu.up {
            selection = (selection + OPTION_ITEMS.len() - 1) % OPTION_ITEMS.len();
            self.play_menu_move();
        }
        if menu.down {
            selection = (selection + 1) % OPTION_ITEMS.len();
            self.play_menu_move();
        }
        self.screen = Screen::Options { selection };
        let direction = if menu.left {
            -1
        } else if menu.right {
            1
        } else {
            0
        };
        if direction != 0 {
            self.play_menu_move();
            match selection {
                0 => {
                    let index = (self.difficulty.index() as i32 + direction).rem_euclid(4) as usize;
                    self.difficulty = Difficulty::from_index(index);
                }
                1 => {
                    let current = Stage::ALL.iter().position(|stage| *stage == self.stage).unwrap_or(0) as i32;
                    let index = (current + direction).rem_euclid(Stage::ALL.len() as i32) as usize;
                    self.stage = Stage::ALL[index];
                }
                2 => {
                    let volume = (self.mixer.master_volume() + direction as f32 * 0.1).clamp(0.0, 1.0);
                    self.mixer.set_master_volume(volume);
                }
                3 => {
                    let volume = (self.config.get_f32("audio.sfx", 0.8) + direction as f32 * 0.1).clamp(0.0, 1.0);
                    self.mixer.set_sfx_volume(volume);
                    self.config.set("audio.sfx", format!("{:.2}", volume));
                }
                4 => {
                    let volume = (self.config.get_f32("audio.music", 0.55) + direction as f32 * 0.1).clamp(0.0, 1.0);
                    self.mixer.set_music_volume(volume);
                    self.config.set("audio.music", format!("{:.2}", volume));
                }
                5 => {
                    self.hud.show_hitboxes = !self.hud.show_hitboxes;
                    self.config.set("game.hitboxes", if self.hud.show_hitboxes { "true" } else { "false" });
                }
                _ => {}
            }
        }
        if menu.cancel {
            self.play_menu_cancel();
            self.persist();
            self.screen = Screen::Mode;
            return StepResult::Continue;
        }
        if menu.confirm && selection == OPTION_ITEMS.len() - 1 {
            self.play_menu_confirm();
            self.persist();
            self.screen = Screen::Mode;
        }
        StepResult::Continue
    }

    fn step_move_list(&mut self, menu: &MenuFrame, character: usize, scroll: usize) -> StepResult {
        let roster = CharacterId::roster();
        let mut character = character.min(roster.len() - 1);
        let mut scroll = scroll;
        let list_len = moves::move_list(roster[character]).len();
        if menu.left {
            character = (character + roster.len() - 1) % roster.len();
            scroll = 0;
            self.play_menu_move();
        }
        if menu.right {
            character = (character + 1) % roster.len();
            scroll = 0;
            self.play_menu_move();
        }
        if menu.up && scroll > 0 {
            scroll -= 1;
        }
        if menu.down && scroll + 1 < list_len {
            scroll += 1;
        }
        self.screen = Screen::MoveList { character, scroll };
        if menu.cancel || menu.confirm {
            self.play_menu_cancel();
            self.screen = Screen::Mode;
        }
        StepResult::Continue
    }

    /// Writes the configuration back, preserving everything it did not touch.
    pub fn persist(&mut self) {
        self.config
            .set("game.difficulty", self.difficulty.index().to_string());
        let stage_index = Stage::ALL.iter().position(|stage| *stage == self.stage).unwrap_or(0);
        self.config.set("game.stage", stage_index.to_string());
        self.config
            .set("audio.master", format!("{:.2}", self.mixer.master_volume()));
        self.config.set(
            "game.hitboxes",
            if self.hud.show_hitboxes { "true" } else { "false" },
        );
        self.config.set("game.debug", if self.hud.show_debug { "true" } else { "false" });
        self.keys1.write_config(&mut self.config, "p1");
        self.keys2.write_config(&mut self.config, "p2");
        let path = self.config_path.clone();
        if let Err(error) = self.config.save(path.as_deref()) {
            engine_log!("could not save config: {}", error.headline());
        }
    }

    // ── Render ────────────────────────────────────────────────────────────────

    /// Draws one frame into `canvas`.
    pub fn draw(&mut self, canvas: &mut Canvas) {
        canvas.clear(canvas::rgb(10, 8, 16));
        match self.screen {
            Screen::Title => self.draw_title(canvas),
            Screen::Mode => self.draw_mode(canvas),
            Screen::Character { choosing } => self.draw_character(canvas, choosing),
            Screen::Stage => self.draw_stage(canvas),
            Screen::Fight => self.draw_fight(canvas),
            Screen::Pause { selection } => {
                self.draw_fight(canvas);
                hud::draw_pause(canvas, selection, &PAUSE_ITEMS);
            }
            Screen::Result => self.draw_result(canvas),
            Screen::Options { selection } => self.draw_options(canvas, selection),
            Screen::MoveList { character, scroll } => self.draw_move_list(canvas, character, scroll),
        }
    }

    fn draw_fight(&mut self, canvas: &mut Canvas) {
        let battle = match self.battle.as_ref() {
            Some(battle) => battle,
            None => return,
        };
        render::draw_field(canvas, battle, self.stage, self.frame);
        // The HUD borrows the battle immutably while `self` is borrowed; copy the
        // option flags out first.
        let options = self.hud.clone();
        hud::draw(canvas, battle, self.stage, self.frame, &options);

        if self.mode == Mode::Training {
            canvas.draw_text_shadow(8, 8, 1, canvas::rgb(200, 255, 210), canvas::rgb(8, 8, 12), "TRAINING");
            let hint = format!(
                "{} SPIRIT {:.0}%  SIGN {}  BOMBS {}",
                self.p1_character.name(),
                self.battle.as_ref().map(|b| b.fighters[0].spirit * 100.0).unwrap_or(0.0),
                self.battle.as_ref().map(|b| b.fighters[0].sign_power).unwrap_or(0),
                self.battle.as_ref().map(|b| b.fighters[0].bombs).unwrap_or(0)
            );
            canvas.draw_text_shadow(8, 20, 1, canvas::rgb(190, 210, 240), canvas::rgb(8, 8, 12), &hint);
        }
    }

    fn draw_title(&mut self, canvas: &mut Canvas) {
        let width = canvas.width() as i32;
        canvas.vertical_gradient(0.0, canvas.height() as f32, canvas::rgb(20, 16, 40), canvas::rgb(60, 24, 64));
        // A ring of drifting spirits, drawn from primitives.
        for index in 0..26 {
            let phase = self.frame as f32 * 0.004 + index as f32 * 0.24;
            let x = width as f32 * 0.5 + phase.sin() * (120.0 + index as f32 * 3.0);
            let y = 230.0 + phase.cos() * (40.0 + (index % 5) as f32 * 9.0) - index as f32 * 2.0;
            canvas.fill_circle(x, y, 2.0 + (index % 3) as f32, canvas::rgba(180, 200, 255, 120));
        }
        canvas.draw_text_centered_shadow(width / 2, 96, 2, canvas::rgb(220, 214, 246), canvas::rgb(30, 20, 40), "TOUHOU 07.5");
        canvas.draw_text_centered_shadow(
            width / 2,
            124,
            3,
            canvas::rgb(255, 224, 160),
            canvas::rgb(50, 24, 30),
            "IMMATERIAL AND MISSING POWER",
        );
        canvas.draw_text_centered(width / 2, 170, 1, canvas::rgb(200, 196, 220), "INDEPENDENT RUST ENGINE");
        if (self.frame / 30) % 2 == 0 {
            canvas.draw_text_centered_shadow(width / 2, 300, 2, canvas::rgb(255, 250, 230), canvas::rgb(30, 20, 40), "PRESS ENTER");
        }
        canvas.draw_text_centered(
            width / 2,
            canvas.height() as i32 - 44,
            1,
            canvas::rgb(160, 156, 180),
            "A FAN GAME ENGINE. TOUHOU PROJECT (C) TEAM SHANGHAI ALICE / ZUN",
        );
        canvas.draw_text_centered(
            width / 2,
            canvas.height() as i32 - 28,
            1,
            canvas::rgb(140, 136, 160),
            "NO ORIGINAL ASSETS ARE USED OR DISTRIBUTED",
        );
    }

    fn draw_menu_panel(canvas: &mut Canvas, title: &str, items: &[&str], selection: usize, extra: Option<&str>) {
        let width = canvas.width() as i32;
        let height = canvas.height() as i32;
        canvas.vertical_gradient(0.0, height as f32, canvas::rgb(18, 14, 32), canvas::rgb(40, 20, 48));
        canvas.draw_text_centered_shadow(width / 2, 60, 3, canvas::rgb(255, 226, 170), canvas::rgb(40, 20, 26), title);
        let start_y = 140;
        for (index, item) in items.iter().enumerate() {
            let selected = index == selection;
            let color = if selected {
                canvas::rgb(255, 240, 190)
            } else {
                canvas::rgb(190, 186, 210)
            };
            let y = start_y + index as i32 * 26;
            canvas.draw_text_centered(width / 2, y, 2, color, item);
            if selected {
                canvas.draw_text(width / 2 - 120, y, 2, canvas::rgb(255, 240, 190), ">");
            }
        }
        if let Some(extra) = extra {
            canvas.draw_text_centered(width / 2, height - 60, 1, canvas::rgb(180, 176, 200), extra);
        }
    }

    fn draw_mode(&mut self, canvas: &mut Canvas) {
        let selection = self.mode_selection();
        Self::draw_menu_panel(
            canvas,
            "MODE SELECT",
            &MODE_ITEMS,
            selection,
            Some("Z / ENTER CONFIRM    X / ESC BACK"),
        );
        let mode = match selection {
            0 => "FIVE OPPONENTS, ONE LIFE SET. A LOSS ENDS THE RUN.",
            1 => "TWO PLAYERS ON ONE DEVICE.",
            2 => "INFINITE HEALTH, NO TIMER, PASSIVE OPPONENT.",
            3 => "DIFFICULTY, STAGE, VOLUME, HITBOXES.",
            _ => "EVERY MOVE WITH ITS FRAME DATA.",
        };
        canvas.draw_text_centered(
            canvas.width() as i32 / 2,
            300,
            1,
            canvas::rgb(210, 206, 230),
            mode,
        );
    }

    fn draw_character(&mut self, canvas: &mut Canvas, choosing: usize) {
        let width = canvas.width() as i32;
        canvas.vertical_gradient(0.0, canvas.height() as f32, canvas::rgb(16, 14, 30), canvas::rgb(44, 22, 52));
        canvas.draw_text_centered_shadow(width / 2, 24, 2, canvas::rgb(255, 226, 170), canvas::rgb(40, 20, 26), "CHARACTER SELECT");
        let roster = CharacterId::roster();
        let cursor = if choosing == 0 {
            self.p1_character.index()
        } else {
            self.p2_character.index()
        };
        let columns = 6;
        let cell = 60.0;
        let origin_x = (width as f32 - cell * columns as f32) * 0.5;
        for (index, character) in roster.iter().enumerate() {
            let column = (index % columns) as f32;
            let row = (index / columns) as f32;
            let x = origin_x + column * cell;
            let y = 70.0 + row * (cell + 14.0);
            render::draw_portrait(canvas, *character, x + 8.0, y, 44.0, choosing == 1);
            if index == cursor {
                canvas.stroke_rect(x + 4.0, y - 4.0, 52.0, 52.0, 2.0, canvas::rgb(255, 236, 150));
            }
        }
        let selected = roster[cursor.min(roster.len() - 1)];
        let profile = selected.profile();
        canvas.draw_text_centered_shadow(width / 2, 250, 3, profile.accent, canvas::rgb(20, 16, 24), profile.name);
        canvas.draw_text_centered(width / 2, 284, 1, canvas::rgb(210, 206, 230), profile.title);
        canvas.draw_text_centered(width / 2, 304, 1, canvas::rgb(180, 220, 200), profile.ability);
        let stats = format!(
            "WALK {:.1}  DASH {:.1}  WEIGHT {:.2}  SPEED {:.2}  POWER {:.2}",
            profile.walk_speed, profile.dash_speed, profile.weight, profile.melee_speed, profile.melee_power
        );
        canvas.draw_text_centered(width / 2, 324, 1, canvas::rgb(190, 186, 210), &stats);
        let spell_line = format!("SPELLS: {} / {}", profile.spells[0].name, profile.spells[1].name);
        canvas.draw_text_centered(width / 2, 344, 1, canvas::rgb(255, 214, 160), &spell_line);
        let hint = if choosing == 1 {
            "PLAYER 2: ARROWS OR STICK, T/Y/U/1"
        } else {
            "ARROWS MOVE CURSOR. Z CONFIRM. X BACK."
        };
        canvas.draw_text_centered(width / 2, canvas.height() as i32 - 40, 1, canvas::rgb(180, 176, 200), hint);
    }

    fn draw_stage(&mut self, canvas: &mut Canvas) {
        let width = canvas.width() as i32;
        canvas.vertical_gradient(0.0, canvas.height() as f32, canvas::rgb(16, 14, 30), canvas::rgb(40, 22, 44));
        canvas.draw_text_centered_shadow(width / 2, 40, 2, canvas::rgb(255, 226, 170), canvas::rgb(40, 20, 26), "STAGE SELECT");
        // Preview strip: each stage painted as a small sky/floor swatch.
        for (index, stage) in Stage::ALL.iter().enumerate() {
            let x = 60.0 + index as f32 * 136.0;
            let y = 110.0;
            canvas.fill_rect(x, y, 116.0, 78.0, canvas::rgb(24, 20, 34));
            canvas.fill_rect(x + 2.0, y + 2.0, 112.0, 50.0, stage.preview_color());
            canvas.fill_rect(x + 2.0, y + 52.0, 112.0, 24.0, canvas::rgb(70, 56, 48));
            let label = stage.name();
            canvas.draw_text_centered((x + 58.0) as i32, (y + 86.0) as i32, 1, canvas::rgb(220, 216, 236), label);
            if *stage == self.stage {
                canvas.stroke_rect(x, y, 116.0, 78.0, 2.0, canvas::rgb(255, 236, 150));
            }
        }
        canvas.draw_text_centered(width / 2, 250, 2, canvas::rgb(240, 236, 250), self.stage.name());
        canvas.draw_text_centered(width / 2, 280, 1, canvas::rgb(200, 196, 220), self.difficulty.label());
        canvas.draw_text_centered(
            width / 2,
            canvas.height() as i32 - 50,
            1,
            canvas::rgb(180, 176, 200),
            "LEFT/RIGHT CHANGE STAGE. Z FIGHT. X BACK.",
        );
    }

    fn draw_result(&mut self, canvas: &mut Canvas) {
        let width = canvas.width() as i32;
        canvas.vertical_gradient(0.0, canvas.height() as f32, canvas::rgb(16, 14, 30), canvas::rgb(36, 20, 40));
        let summary = self.summary;
        let (headline, color, note) = match summary {
            Some(summary) if summary.arcade_cleared => (
                "ALL CLEAR",
                canvas::rgb(255, 232, 160),
                "THE SHRINE MAIDEN'S WORK IS DONE",
            ),
            Some(summary) if summary.player_won => ("YOU WIN", canvas::rgb(180, 250, 200), "PRESS Z TO CONTINUE"),
            _ => ("YOU LOSE", canvas::rgb(255, 160, 160), "PRESS Z TO CONTINUE"),
        };
        canvas.draw_text_centered_shadow(width / 2, 110, 4, color, canvas::rgb(30, 18, 26), headline);
        canvas.draw_text_centered(width / 2, 160, 1, canvas::rgb(210, 206, 230), note);
        if let Some(summary) = summary {
            let lines = [
                format!("OPPONENT    {}", summary.opponent.name()),
                format!("DAMAGE      {}", summary.damage_dealt),
                format!("HITS TAKEN  {}", summary.hits_landed),
                format!("ROUNDS      {}", summary.round),
                format!("DIFFICULTY  {}", summary.difficulty.label()),
                format!("MODE        {}", self.mode.label()),
            ];
            for (index, line) in lines.iter().enumerate() {
                canvas.draw_text_centered(width / 2, 200 + index as i32 * 18, 1, canvas::rgb(210, 230, 220), line);
            }
        }
        if (self.frame / 30) % 2 == 0 {
            canvas.draw_text_centered(width / 2, canvas.height() as i32 - 50, 1, canvas::rgb(255, 250, 230), "PRESS Z");
        }
    }

    fn draw_options(&mut self, canvas: &mut Canvas, selection: usize) {
        let width = canvas.width() as i32;
        canvas.vertical_gradient(0.0, canvas.height() as f32, canvas::rgb(16, 14, 30), canvas::rgb(38, 20, 44));
        canvas.draw_text_centered_shadow(width / 2, 40, 2, canvas::rgb(255, 226, 170), canvas::rgb(40, 20, 26), "OPTIONS");
        let values = [
            self.difficulty.label().to_string(),
            self.stage.name().to_string(),
            format!("{:.0}%", self.mixer.master_volume() * 100.0),
            format!("{:.0}%", self.config.get_f32("audio.sfx", 0.8) * 100.0),
            format!("{:.0}%", self.config.get_f32("audio.music", 0.55) * 100.0),
            if self.hud.show_hitboxes { "ON".to_string() } else { "OFF".to_string() },
            String::new(),
        ];
        for (index, item) in OPTION_ITEMS.iter().enumerate() {
            let y = 110 + index as i32 * 26;
            let selected = index == selection;
            let color = if selected {
                canvas::rgb(255, 240, 190)
            } else {
                canvas::rgb(190, 186, 210)
            };
            if selected {
                canvas.draw_text(width / 2 - 170, y, 2, color, ">");
            }
            canvas.draw_text(width / 2 - 156, y, 2, color, item);
            if !values[index].is_empty() {
                let width_of = Canvas::text_width(&values[index], 2);
                canvas.draw_text(width / 2 + 156 - width_of, y, 2, canvas::rgb(200, 230, 210), &values[index]);
            }
        }
        canvas.draw_text_centered(
            width / 2,
            canvas.height() as i32 - 50,
            1,
            canvas::rgb(180, 176, 200),
            "LEFT/RIGHT CHANGE. X SAVES AND RETURNS.",
        );
    }

    fn draw_move_list(&mut self, canvas: &mut Canvas, character_index: usize, scroll: usize) {
        let roster = CharacterId::roster();
        let character = roster[character_index.min(roster.len() - 1)];
        let width = canvas.width() as i32;
        canvas.vertical_gradient(0.0, canvas.height() as f32, canvas::rgb(14, 12, 26), canvas::rgb(34, 18, 40));
        canvas.draw_text_centered_shadow(width / 2, 20, 2, canvas::rgb(255, 226, 170), canvas::rgb(40, 20, 26), "MOVE LIST");
        canvas.draw_text_centered(width / 2, 46, 2, character.profile().accent, character.name());
        let list = moves::move_list(character);
        let visible = 18;
        for row in 0..visible {
            let index = scroll + row;
            if index >= list.len() {
                break;
            }
            let def = match moves::move_def(character, list[index]) {
                Some(def) => def,
                None => continue,
            };
            let y = 72 + row as i32 * 20;
            let selected = row == 0;
            let color = if selected {
                canvas::rgb(255, 240, 190)
            } else {
                canvas::rgb(200, 198, 216)
            };
            canvas.draw_text(24, y, 2, color, def.id.label());
            let frames = format!("S{} A{} R{}", def.startup, def.active, def.recovery);
            canvas.draw_text(150, y, 1, canvas::rgb(180, 220, 240), &frames);
            let damage = format!("DMG {}", def.damage);
            canvas.draw_text(230, y, 1, canvas::rgb(250, 200, 180), &damage);
            let spirit = format!("SP {:.2}", def.spirit_cost);
            canvas.draw_text(300, y, 1, canvas::rgb(170, 190, 250), &spirit);
            if def.projectile.is_some() {
                canvas.draw_text(370, y, 1, canvas::rgb(200, 250, 200), "PROJECTILE");
            }
            if def.invuln > 0 {
                canvas.draw_text(460, y, 1, canvas::rgb(250, 240, 160), "INVULN");
            }
        }
        let hint = format!(
            "{} MOVES   UP/DOWN SCROLL   LEFT/RIGHT CHARACTER   X BACK",
            list.len()
        );
        canvas.draw_text_centered(width / 2, canvas.height() as i32 - 26, 1, canvas::rgb(180, 176, 200), &hint);
    }
}

impl Game for Engine {
    fn step(&mut self, inputs: &InputSet) -> StepResult {
        Engine::step(self, inputs)
    }

    fn render(&mut self, canvas: &mut Canvas) {
        self.draw(canvas);
    }

    fn audio(&mut self) -> &mut Mixer {
        &mut self.mixer
    }

    fn canvas_size(&self) -> (u32, u32) {
        self.canvas_size
    }

    fn key_maps(&self) -> (&KeyMap, &KeyMap) {
        (&self.keys1, &self.keys2)
    }

    fn on_pause(&mut self) {
        self.suspended = true;
        self.mixer.silence();
    }

    fn on_resume(&mut self) {
        self.suspended = false;
        self.menu.reset();
        self.menu2.reset();
        if self.music_stage.is_some() {
            // Restart the stage track; the mixer's queue was flushed on pause.
            self.start_music();
        } else {
            self.start_menu_music();
        }
    }

    fn shutdown(&mut self) {
        self.persist();
    }

    fn take_config_warnings(&mut self) -> Option<Vec<String>> {
        if self.config_warnings.is_empty() {
            None
        } else {
            Some(std::mem::take(&mut self.config_warnings))
        }
    }
}

/// Seconds per rendered frame, exposed for the host's frame-time readout.
pub const FRAME_SECONDS: f32 = FRAME_DT;

#[cfg(test)]
mod tests {
    use super::*;

    fn engine() -> Engine {
        Engine::headless(1234)
    }

    fn press(key: u32) -> InputSet {
        let mut set = InputSet::new();
        set.p1.update(key, 0.0, 0.0, STICK_DEADZONE);
        set
    }

    fn idle() -> InputSet {
        let mut set = InputSet::new();
        set.p1.update(0, 0.0, 0.0, STICK_DEADZONE);
        set
    }

    #[test]
    fn the_engine_starts_on_the_title_screen() {
        let engine = engine();
        assert_eq!(engine.screen, Screen::Title);
        assert_eq!(engine.canvas_size(), (VIEW_WIDTH, VIEW_HEIGHT));
    }

    #[test]
    fn title_confirm_opens_mode_select() {
        let mut engine = engine();
        engine.step(&press(button::START));
        assert_eq!(engine.screen, Screen::Mode);
    }

    #[test]
    fn arcade_mode_leads_to_character_stage_and_fight() {
        let mut engine = engine();
        engine.step(&press(button::START));
        engine.step(&press(button::A));
        assert!(matches!(engine.screen, Screen::Character { .. }));
        engine.step(&idle());
        engine.step(&press(button::A));
        assert_eq!(engine.screen, Screen::Stage);
        engine.step(&idle());
        engine.step(&press(button::A));
        assert_eq!(engine.screen, Screen::Fight);
        let battle = engine.battle.as_ref().unwrap();
        assert_eq!(battle.fighters[0].character, CharacterId::Reimu);
        assert_eq!(battle.fighters[1].character, ARCADE_LADDER[0]);
    }

    #[test]
    fn the_cpu_opponent_is_created_only_in_arcade() {
        let mut engine = engine();
        engine.mode = Mode::Arcade;
        engine.start_fight();
        assert!(engine.cpu.is_some());
        engine.mode = Mode::Versus;
        engine.start_fight();
        assert!(engine.cpu.is_none());
    }

    #[test]
    fn versus_asks_both_players_to_pick() {
        let mut engine = engine();
        engine.step(&press(button::START));
        engine.step(&press(button::DOWN));
        engine.step(&press(button::A));
        assert_eq!(engine.mode, Mode::Versus);
        engine.step(&idle());
        engine.step(&press(button::A));
        assert_eq!(engine.screen, Screen::Character { choosing: 1 });
    }

    #[test]
    fn pause_freezes_and_resumes_the_fight() {
        let mut engine = engine();
        engine.mode = Mode::Arcade;
        engine.start_fight();
        engine.step(&press(button::PAUSE));
        assert!(matches!(engine.screen, Screen::Pause { .. }));
        let frame_before = engine.battle.as_ref().unwrap().frames;
        engine.step(&idle());
        engine.step(&idle());
        assert_eq!(engine.battle.as_ref().unwrap().frames, frame_before);
        engine.step(&press(button::B));
        assert_eq!(engine.screen, Screen::Fight);
    }

    #[test]
    fn training_mode_is_endless() {
        let mut engine = engine();
        engine.mode = Mode::Training;
        engine.start_fight();
        for _ in 0..600 {
            engine.step(&idle());
        }
        let battle = engine.battle.as_ref().unwrap();
        assert_eq!(battle.timer, ROUND_FRAMES);
        assert_eq!(battle.fighters[0].health, MAX_HEALTH);
        assert_eq!(engine.screen, Screen::Fight);
    }

    #[test]
    fn a_finished_match_opens_the_result_screen() {
        let mut engine = engine();
        engine.mode = Mode::Versus;
        engine.start_fight();
        {
            let battle = engine.battle.as_mut().unwrap();
            battle.phase = Phase::MatchOver { winner: 0, frames: 100 };
        }
        engine.step(&idle());
        assert_eq!(engine.screen, Screen::Result);
        assert!(engine.summary.unwrap().player_won);
    }

    #[test]
    fn cleaning_an_arcade_run_advances_the_ladder() {
        let mut engine = engine();
        engine.mode = Mode::Arcade;
        engine.ladder_position = 0;
        engine.start_fight();
        engine.finish_match(0);
        assert_eq!(engine.ladder_position, 1);
        assert!(!engine.summary.unwrap().arcade_cleared);
    }

    #[test]
    fn the_last_ladder_opponent_clears_the_run() {
        let mut engine = engine();
        engine.mode = Mode::Arcade;
        engine.ladder_position = ARCADE_LADDER.len() - 1;
        engine.start_fight();
        engine.finish_match(0);
        assert!(engine.summary.unwrap().arcade_cleared);
    }

    #[test]
    fn losing_does_not_advance_the_ladder() {
        let mut engine = engine();
        engine.mode = Mode::Arcade;
        engine.start_fight();
        engine.finish_match(1);
        assert_eq!(engine.ladder_position, 0);
        assert!(!engine.summary.unwrap().player_won);
    }

    #[test]
    fn options_change_difficulty_and_persist_the_choice() {
        let mut engine = engine();
        engine.screen = Screen::Options { selection: 0 };
        let before = engine.difficulty;
        engine.step(&press(button::RIGHT));
        assert_ne!(engine.difficulty, before);
        engine.persist();
        assert_eq!(
            engine.config.get_i32("game.difficulty", 0),
            engine.difficulty.index() as i32
        );
    }

    #[test]
    fn the_move_list_can_be_browsed_for_the_whole_roster() {
        let mut engine = engine();
        engine.screen = Screen::MoveList { character: 0, scroll: 0 };
        for _ in 0..CharacterId::roster().len() {
            engine.step(&idle());
            engine.step(&press(button::RIGHT));
        }
        assert!(matches!(engine.screen, Screen::MoveList { .. }));
    }

    #[test]
    fn every_screen_draws_a_frame() {
        let mut engine = engine();
        let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
        let screens = [
            Screen::Title,
            Screen::Mode,
            Screen::Character { choosing: 0 },
            Screen::Stage,
            Screen::Options { selection: 0 },
            Screen::MoveList { character: 3, scroll: 2 },
            Screen::Result,
        ];
        for screen in screens {
            engine.screen = screen;
            engine.draw(&mut canvas);
            assert!(canvas.pixels().iter().any(|pixel| *pixel != 0), "{:?} drew nothing", screen);
        }
    }

    #[test]
    fn the_fight_screen_and_its_pause_overlay_draw() {
        let mut engine = engine();
        engine.mode = Mode::Arcade;
        engine.start_fight();
        let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
        engine.draw(&mut canvas);
        engine.screen = Screen::Pause { selection: 1 };
        engine.draw(&mut canvas);
    }

    #[test]
    fn pausing_silences_audio_and_resuming_keeps_running_silently_without_a_soundtrack() {
        let mut engine = engine();
        engine.on_pause();
        assert!(!engine.mixer.music_playing());
        engine.on_resume();
        // No soundtrack was imported for this engine, so resuming must not invent one;
        // it restarts the menu bookkeeping only.
        assert!(!engine.mixer.music_playing());
        assert!(!engine.mixer.music_is_imported());
        assert!(engine.music_stage.is_none());
    }

    #[test]
    fn the_audio_mixer_is_reachable_through_the_game_trait() {
        let mut engine = engine();
        let game: &mut dyn Game = &mut engine;
        game.audio().play(ToneSpec::new(Wave::Sine, 440.0, 0.05));
        assert!(game.audio().active_voices() > 0);
    }
}
