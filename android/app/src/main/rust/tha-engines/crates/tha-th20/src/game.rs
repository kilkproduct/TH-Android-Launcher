//! Screens, the run loop and the `Game` contract.
//!
//! ```text
//! Title ──▶ Shot mode ──▶ Stones ──▶ Play (six stages) ──▶ Result ──▶ Title
//!                                    ▲      │
//!                                    └ pause ┘
//! ```
//!
//! The run is a single player against six stages. Before it starts the player picks a
//! shot mode and two Incident Stones; during it, the mode can be changed and bombs can be
//! dropped. The best score is kept in the engine's config file,
//! which is written atomically by `tha_core::config`.

use crate::bombs::Character;
use crate::shot::LoadedShot;
use tha_core::audio::{Mixer, ToneSpec, Wave};
use tha_core::canvas::Canvas;
use tha_core::config::Config;
use tha_core::game::{EnginePaths, Game, StepResult};
use tha_core::input::{button, InputSet, KeyMap, MenuFrame, MenuInput};
use tha_core::{engine_log, engine_error};
use tha_platform::music::ImportedSoundtrack;

use crate::hud;
use crate::render::{self, FieldView};
use crate::stage;
use crate::stones::{Stone, Kit, ShotMode};
use crate::ui;
use crate::world::{Run, RunEnd, RunInput, Sound};

/// The name a character's animation resources carry, for picking their page.
/// The archive stems a character's page is named with, most specific first.
///
/// TH20 does not name its animation pages after the character: the archive listing calls
/// Reimu's page `pl00.anm` and Marisa's `pl01.anm`. A search for "marisa" therefore matched
/// nothing and the engine drew its own marker over a page it had decoded successfully —
/// which is why the log said "no animation page named after Marisa" beside "74 entries".
/// The character's own name stays in the list for an archive that does use it.
fn character_stems(character: Character) -> &'static [&'static str] {
    match character {
        Character::Reimu => &["pl00", "reimu"],
        Character::Marisa => &["pl01", "marisa"],
    }
}

/// The engine's framebuffer: a tall field plus a HUD panel.
pub const CANVAS_WIDTH: u32 = 760;
pub const CANVAS_HEIGHT: u32 = 480;
pub const FRAME_RATE: u32 = 60;

/// Which screen is showing.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Screen {
    Title,
    Character,
    ShotMode,
    Stones,
    Play,
    Pause,
    Result,
}

/// The engine.
pub struct Engine {
    seed: u64,
    screen: Screen,
    mode_cursor: usize,
    character_cursor: usize,
    stone_cursor: usize,
    /// 0 is the main slot, 1 the support slot.
    stone_slot: usize,
    main_stone: Stone,
    support_stone: Stone,
    run: Option<Run>,
    menu: MenuInput,
    /// The player's own shot tables, one per character, when the archive had them.
    shots: [Option<LoadedShot>; 2],
    /// Bombs dropped this run, for the log line at the end of it.
    bombs_used: u32,
    /// The player's sprites, when the archive provided them.
    art: Option<tha_platform::art::ImportedArt>,
    /// Which page and sprite the player is drawn from.
    player_sprite: Option<(usize, usize)>,
    mixer: Mixer,
    key_map_p1: KeyMap,
    key_map_p2: KeyMap,
    config: Option<Config>,
    config_path: Option<std::path::PathBuf>,
    /// The player's own soundtrack, once the host has opened it. `None` means the music
    /// was not imported (or this is a test), and the engine runs silently.
    music: Option<ImportedSoundtrack>,
    warnings: Vec<String>,
    best_score: u64,
    last_end: Option<RunEnd>,
    paused: bool,
    frame: u64,
}

impl Engine {
    /// Builds an engine; `paths` may be `None` in tests, which keeps the file system out
    /// of the picture.
    pub fn new(paths: Option<&EnginePaths>, seed: u64) -> Engine {
        let mut config = paths.and_then(|paths| match Config::load(paths.config_file()) {
            Ok(config) => Some(config),
            Err(_) => {
                let mut config = Config::new();
                config.set_path(paths.config_file());
                Some(config)
            }
        });
        let mut warnings = Vec::new();
        if let Some(config) = config.as_ref() {
            for warning in config.warnings() {
                warnings.push(warning.to_string());
            }
        }
        let mode_cursor = config
            .as_mut()
            .map(|config| config.get_i32_clamped("tha20.mode", 0, 0, 3) as usize)
            .unwrap_or(0)
            .min(ShotMode::ALL.len() - 1);
        let main_index = config
            .as_mut()
            .map(|config| config.get_i32_clamped("tha20.main_stone", 0, 0, 7) as usize)
            .unwrap_or(0)
            .min(Stone::ALL.len() - 1);
        let support_index = config
            .as_mut()
            .map(|config| config.get_i32_clamped("tha20.support_stone", 5, 0, 7) as usize)
            .unwrap_or(5)
            .min(Stone::ALL.len() - 1);
        let best_score = config
            .as_mut()
            .map(|config| config.get_i32_clamped("tha20.best_score", 0, 0, i32::MAX) as u64)
            .unwrap_or(0);
        let mut mixer = Mixer::new();
        if let Some(config) = config.as_mut() {
            mixer.set_master_volume(config.get_f32_clamped("tha20.volume", 0.7, 0.0, 1.0));
        }
        Engine {
            seed,
            screen: Screen::Title,
            mode_cursor,
            character_cursor: 0,
            stone_cursor: main_index,
            stone_slot: 0,
            main_stone: Stone::ALL[main_index],
            support_stone: Stone::ALL[support_index],
            run: None,
            menu: MenuInput::new(),
            shots: [None, None],
            bombs_used: 0,
            art: None,
            player_sprite: None,
            mixer,
            key_map_p1: KeyMap::shooter_default(),
            key_map_p2: KeyMap::fighting_default_player2(),
            config,
            config_path: paths.map(|paths| paths.config_file()),
            music: None,
            warnings,
            best_score,
            last_end: None,
            paused: false,
            frame: 0,
        }
    }

    pub fn screen(&self) -> Screen {
        self.screen
    }

    pub fn mode_cursor(&self) -> usize {
        self.mode_cursor
    }

    pub fn character_cursor(&self) -> usize {
        self.character_cursor
    }

    pub fn stones(&self) -> (Stone, Stone) {
        (self.main_stone, self.support_stone)
    }

    pub fn best_score(&self) -> u64 {
        self.best_score
    }

    pub fn run_state(&self) -> Option<&Run> {
        self.run.as_ref()
    }

    /// The kit the menus are building.
    pub fn kit(&self) -> Kit {
        Kit::with(
            self.main_stone,
            self.support_stone,
            ShotMode::ALL[self.mode_cursor.min(ShotMode::ALL.len() - 1)],
        )
    }

    fn play(&mut self, sound: Sound) {
        let spec = match sound {
            Sound::Shot => ToneSpec::new(Wave::Square, 1200.0, 0.03).with_volume(0.06),
            Sound::EnemyHit => ToneSpec::new(Wave::Square, 420.0, 0.03).with_volume(0.05),
            Sound::EnemyKill => ToneSpec::new(Wave::Triangle, 320.0, 0.08).with_sweep(200.0).with_volume(0.12),
            Sound::BossAppear => ToneSpec::new(Wave::Saw, 120.0, 0.6).with_sweep(260.0).with_volume(0.26),
            Sound::BossKill => ToneSpec::new(Wave::Saw, 240.0, 0.5).with_sweep(60.0).with_volume(0.26),
            Sound::PlayerHit => ToneSpec::new(Wave::Noise, 180.0, 0.3).with_volume(0.3),
            Sound::Death => ToneSpec::new(Wave::Saw, 300.0, 0.4).with_sweep(90.0).with_volume(0.24),
            Sound::Graze => ToneSpec::new(Wave::Sine, 1500.0, 0.02).with_volume(0.05),
            Sound::Burst => ToneSpec::new(Wave::Noise, 90.0, 0.5).with_sweep(40.0).with_volume(0.32),
            Sound::ModeSwitch => ToneSpec::new(Wave::Square, 700.0, 0.05).with_volume(0.1),
            Sound::StageClear => ToneSpec::new(Wave::Triangle, 523.0, 0.5).with_sweep(1046.0).with_volume(0.26),
            Sound::GameOver => ToneSpec::new(Wave::Saw, 220.0, 0.7).with_sweep(70.0).with_volume(0.26),
            Sound::Item => ToneSpec::new(Wave::Sine, 990.0, 0.03).with_volume(0.07),
        };
        self.mixer.play(spec);
    }

    fn start_run(&mut self) {
        let kit = self.kit();
        let character = Character::ALL[self.character_cursor.min(Character::ALL.len() - 1)];
        self.choose_player_sprite(character);
        let mut run = Run::new(kit, self.seed).with_character(character);
        let index = self.character_cursor.min(Character::ALL.len() - 1);
        if let Some(loaded) = self.shots[index].as_ref() {
            run = run.with_shot_table(loaded.table.clone(), 0);
        }
        engine_log!(
            "tha20: run started with {} playing {} on seed {} ({})",
            run.kit.label(),
            run.character.label(),
            self.seed,
            if run.shot.is_some() {
                "the game's own shots"
            } else {
                "the engine's cadence"
            }
        );
        self.run = Some(run);
        self.bombs_used = 0;
        self.screen = Screen::Play;
        self.start_music();
    }

    /// Hands the engine the player's own sprites, decoded from the archive.
    pub fn use_imported_art(&mut self, art: tha_platform::art::ImportedArt) {
        engine_log!("tha20: art {}", art.describe());
        self.art = Some(art);
    }

    /// Which page and sprite the player is drawn from, if the archive had one.
    fn player_art(&self) -> Option<render::PlayerArt<'_>> {
        let art = self.art.as_ref()?;
        let (page, sprite) = self.player_sprite?;
        Some(render::PlayerArt { art, page, sprite })
    }

    /// Picks the player's page by the character's resource name, and reports the choice.
    fn choose_player_sprite(&mut self, character: Character) {
        self.player_sprite = None;
        let Some(art) = self.art.as_ref() else {
            return;
        };
        let Some(page) = art.page_matching_any(character_stems(character)) else {
            engine_log!(
                "tha20: no page named {} or {} in the archive; drawing the engine's marker",
                character_stems(character).first().copied().unwrap_or("-"),
                character.label(),
            );
            return;
        };
        let Some(sprite) = art.character_sprite(page) else {
            return;
        };
        engine_log!(
            "tha20: {} drawn from sprite {} of page {} ({})",
            character.label(),
            sprite,
            page,
            art.page_name(page).unwrap_or("?"),
        );
        self.player_sprite = Some((page, sprite));
    }

    /// Hands the engine the shot table read out of the player's own archive.
    ///
    /// A game with no shot table keeps the engine's built-in cadence, and the log says
    /// which of the two the run is using.
    pub fn use_shot_table(&mut self, character: Character, shot: LoadedShot) {
        let index = Character::ALL
            .iter()
            .position(|candidate| *candidate == character)
            .unwrap_or(0);
        engine_log!("tha20: {} shot table: {}", character.label(), shot.describe());
        self.shots[index] = Some(shot);
    }

    /// Hands the engine the player's own soundtrack and starts it.
    ///
    /// The host opens the track from the imported game directory; an engine with no
    /// soundtrack runs silently, which is the honest behaviour when the music was not
    /// imported, and what the tests exercise.
    pub fn use_imported_music(&mut self, music: Option<ImportedSoundtrack>) {
        self.music = music;
        self.start_music();
    }

    /// Restarts the imported soundtrack from its beginning, if there is one.
    pub fn start_music(&mut self) {
        let Some(music) = self.music.as_ref() else {
            return;
        };
        let name = music.name().to_string();
        if music.restart(&mut self.mixer) {
            engine_log!("tha20: music {} restarted", name);
        } else {
            engine_error!("tha20: could not reopen music {}", name);
        }
    }

    fn finish_run(&mut self, end: RunEnd) {
        self.last_end = Some(end);
        let score = self.run.as_ref().map(|run| run.score).unwrap_or(0);
        if score > self.best_score {
            self.best_score = score;
            if let Some(config) = self.config.as_mut() {
                config.set("tha20.best_score", self.best_score.to_string());
            }
        }
        self.screen = Screen::Result;
        self.paused = false;
        self.play(match end {
            RunEnd::Cleared => Sound::StageClear,
            RunEnd::GameOver => Sound::GameOver,
        });
        self.mixer.stop_music();
        // What the run did, including the rows the engine could not honour: a player can
        // read this and know whether the game's lasers were among the shots they saw.
        engine_log!(
            "tha20: run ended with {:?} and score {} ({} bombs, {} grazes, {} cards captured, {} broken, {} laser rows not modelled)",
            end,
            score,
            self.bombs_used,
            self.run.as_ref().map(|run| run.player.graze).unwrap_or(0),
            self.run.as_ref().map(|run| run.spells_captured).unwrap_or(0),
            self.run.as_ref().map(|run| run.spells_broken).unwrap_or(0),
            self.run.as_ref().map(|run| run.unsupported_rows).unwrap_or(0),
        );
    }

    fn step_play(&mut self, inputs: &InputSet) {
        if inputs.p1.pressed(button::PAUSE) {
            self.paused = true;
            self.screen = Screen::Pause;
            return;
        }
        let input = RunInput::from_state(&inputs.p1);
        let mut sounds = Vec::new();
        let mut end = None;
        let mut next_stage = None;
        if let Some(run) = self.run.as_mut() {
            let before = run.stage_number;
            let bombing = run.bomb.is_some();
            run.step(&input);
            if !bombing && run.bomb.is_some() {
                self.bombs_used += 1;
            }
            sounds = run.sounds.clone();
            end = run.end;
            if run.stage_number != before && end.is_none() {
                next_stage = Some(run.stage_number);
            }
        }
        if next_stage.is_some() {
            // The soundtrack restarts for the next stage rather than carrying on.
            self.start_music();
        }
        for sound in sounds {
            self.play(sound);
        }
        if let Some(end) = end {
            self.finish_run(end);
        }
    }

    fn step_stones(&mut self, menu: &MenuFrame, was_confirm: bool) {
        // The grid is four columns wide, two rows deep.
        let columns = 4i32;
        let cursor = self.stone_cursor as i32;
        if menu.left && cursor % columns > 0 {
            self.stone_cursor = (cursor - 1) as usize;
        }
        if menu.right && cursor % columns + 1 < columns {
            self.stone_cursor = (cursor + 1) as usize;
        }
        if menu.up && cursor >= columns {
            self.stone_cursor = (cursor - columns) as usize;
        }
        if menu.down && cursor + columns < Stone::ALL.len() as i32 {
            self.stone_cursor = (cursor + columns) as usize;
        }
        self.stone_cursor = self.stone_cursor.min(Stone::ALL.len() - 1);
        if was_confirm {
            let stone = Stone::ALL[self.stone_cursor];
            if self.stone_slot == 0 {
                self.main_stone = stone;
                // Never carry the same stone twice: flip the other slot if it clashes.
                if self.support_stone == stone {
                    self.support_stone = Stone::ALL
                        .iter()
                        .copied()
                        .find(|candidate| *candidate != stone)
                        .unwrap_or(Stone::Yellow);
                }
                self.stone_slot = 1;
            } else {
                self.support_stone = stone;
                if self.main_stone == stone {
                    self.main_stone = Stone::ALL
                        .iter()
                        .copied()
                        .find(|candidate| *candidate != stone)
                        .unwrap_or(Stone::FocusBoost);
                }
                self.stone_slot = 0;
                self.start_run();
            }
        }
    }

    fn save_config(&mut self) {
        let Some(config) = self.config.as_mut() else {
            return;
        };
        config.set("tha20.mode", self.mode_cursor.to_string());
        config.set("tha20.main_stone", stone_index(self.main_stone).to_string());
        config.set(
            "tha20.support_stone",
            stone_index(self.support_stone).to_string(),
        );
        config.set("tha20.best_score", self.best_score.to_string());
        config.set("tha20.volume", format!("{:.2}", self.mixer.master_volume()));
        let path = self.config_path.clone();
        if let Err(error) = config.save(path.as_deref()) {
            engine_error!("tha20: could not save settings: {}", error.headline());
        }
    }
}

fn stone_index(stone: Stone) -> i32 {
    Stone::ALL
        .iter()
        .position(|candidate| *candidate == stone)
        .map(|index| index as i32)
        .unwrap_or(0)
}

impl Game for Engine {
    fn step(&mut self, inputs: &InputSet) -> StepResult {
        self.frame += 1;
        let menu = self.menu.update(&inputs.p1);
        match self.screen {
            Screen::Title => {
                if menu.any() {
                    self.screen = Screen::Character;
                }
            }
            Screen::Character => {
                if menu.up {
                    self.character_cursor = self.character_cursor.saturating_sub(1);
                }
                if menu.down && self.character_cursor + 1 < Character::ALL.len() {
                    self.character_cursor += 1;
                }
                if menu.cancel {
                    self.screen = Screen::Title;
                }
                if menu.confirm {
                    self.screen = Screen::ShotMode;
                }
            }
            Screen::ShotMode => {
                if menu.up {
                    self.mode_cursor = self.mode_cursor.saturating_sub(1);
                }
                if menu.down && self.mode_cursor + 1 < ShotMode::ALL.len() {
                    self.mode_cursor += 1;
                }
                if menu.cancel {
                    self.screen = Screen::Character;
                }
                if menu.confirm {
                    self.screen = Screen::Stones;
                    self.stone_slot = 0;
                    self.stone_cursor = stone_index(self.main_stone).max(0) as usize;
                }
            }
            Screen::Stones => {
                if menu.cancel {
                    self.screen = Screen::ShotMode;
                } else {
                    self.step_stones(&menu, menu.confirm);
                }
            }
            Screen::Play => self.step_play(inputs),
            Screen::Pause => {
                if menu.cancel || menu.confirm {
                    self.paused = false;
                    self.screen = Screen::Play;
                }
            }
            Screen::Result => {
                if menu.any() {
                    self.run = None;
                    self.screen = Screen::Title;
                    self.start_music();
                }
            }
        }
        StepResult::Continue
    }

    fn render(&mut self, canvas: &mut Canvas) {
        canvas.clear(ui::SKY_TOP);
        match self.screen {
            Screen::Title => hud::draw_title(canvas),
            Screen::Character => hud::draw_character_menu(canvas, self.character_cursor),
            Screen::ShotMode => hud::draw_mode_menu(canvas, self.mode_cursor),
            Screen::Stones => hud::draw_stone_menu(
                canvas,
                self.main_stone,
                self.support_stone,
                self.stone_cursor,
                self.stone_slot,
            ),
            Screen::Play | Screen::Pause => {
                if let Some(run) = self.run.as_ref() {
                    let view = FieldView::standard(canvas.width(), canvas.height());
                    render::draw_field(canvas, &view, run.stage().color);
                    render::draw_run(canvas, run, &view, self.player_art());
                    render::draw_overlays(canvas, run, &view);
                    hud::draw_panel(canvas, run, &view);
                    if self.screen == Screen::Pause {
                        canvas.dim(0.5);
                        hud::draw_menu(
                            canvas,
                            "PAUSED",
                            "the run is frozen, nothing is lost",
                            &["RESUME".to_string()],
                            0,
                            "Z or X to resume",
                        );
                    }
                }
            }
            Screen::Result => {
                let mut lines = Vec::new();
                if let Some(run) = self.run.as_ref() {
                    lines.push(format!("{}", run.kit.label()));
                    lines.push(format!("SCORE {}", run.score));
                    lines.push(format!(
                        "STAGE {}/{}",
                        run.stage_number,
                        stage::stage_count()
                    ));
                    lines.push(format!("GRAZE {}  CANCELLED {}", run.player.graze, run.cancelled));
                    lines.push(format!(
                        "CARDS {} CAPTURED  {} BROKEN  BONUS {}",
                        run.spells_captured, run.spells_broken, run.spell_bonus_total
                    ));
                    lines.push(format!("BEST {}", self.best_score.max(run.score)));
                    lines.push(format!("seed {}", run.seed));
                }
                hud::draw_result(
                    canvas,
                    match self.last_end {
                        Some(RunEnd::Cleared) => "RUN CLEARED",
                        _ => "GAME OVER",
                    },
                    &lines,
                    "Z to return to the title",
                );
            }
        }
        let _ = CANVAS_WIDTH;
    }

    fn audio(&mut self) -> &mut Mixer {
        &mut self.mixer
    }

    fn on_pause(&mut self) {
        if self.screen == Screen::Play {
            self.paused = true;
            self.screen = Screen::Pause;
        }
    }

    fn on_resume(&mut self) {
        // Nothing to catch up: the run only advances inside `step`.
    }

    fn shutdown(&mut self) {
        self.save_config();
    }

    fn canvas_size(&self) -> (u32, u32) {
        (CANVAS_WIDTH, CANVAS_HEIGHT)
    }

    fn key_maps(&self) -> (&KeyMap, &KeyMap) {
        (&self.key_map_p1, &self.key_map_p2)
    }

    fn take_config_warnings(&mut self) -> Option<Vec<String>> {
        if self.warnings.is_empty() {
            None
        } else {
            Some(std::mem::take(&mut self.warnings))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tha_core::input::STICK_DEADZONE;
    use tha_core::game::EnginePaths;

    fn engine() -> Engine {
        Engine::new(None, 0x20_2020)
    }

    /// Presses a button for one frame and releases it on the next.
    fn press(engine: &mut Engine, button_mask: u32) {
        let mut inputs = InputSet::new();
        inputs.p1.update(button_mask, 0.0, 0.0, STICK_DEADZONE);
        engine.step(&inputs);
        inputs.p1.clear_edges();
        inputs.p1.update(0, 0.0, 0.0, STICK_DEADZONE);
        engine.step(&inputs);
    }

    #[test]
    fn the_engine_starts_on_the_title_with_six_stages() {
        let engine = engine();
        assert_eq!(engine.screen(), Screen::Title);
        assert_eq!(engine.canvas_size(), (CANVAS_WIDTH, CANVAS_HEIGHT));
        assert_eq!(stage::stage_count(), 6);
    }

    #[test]
    fn the_menu_walks_from_the_title_into_a_run() {
        let mut engine = engine();
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::Character);
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::ShotMode);
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::Stones);
        // First confirm picks the main stone, second picks the support stone and starts.
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::Stones);
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::Play);
        assert!(engine.run_state().is_some());
    }

    #[test]
    fn the_character_chosen_reaches_the_run_and_its_bomb() {
        let mut engine = engine();
        engine.screen = Screen::Character;
        press(&mut engine, button::DOWN);
        assert_eq!(engine.character_cursor(), 1, "Marisa is second");
        engine.screen = Screen::Stones;
        engine.stone_slot = 1;
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::Play);
        let run = engine.run_state().expect("a run");
        assert_eq!(run.character, Character::Marisa);
        assert_eq!(run.bomb_kind(), crate::bombs::BombKind::Beam);
    }

    #[test]
    fn the_character_menu_does_not_wrap_past_the_roster() {
        let mut engine = engine();
        engine.screen = Screen::Character;
        for _ in 0..6 {
            press(&mut engine, button::DOWN);
        }
        assert_eq!(engine.character_cursor(), Character::ALL.len() - 1);
        press(&mut engine, button::B);
        assert_eq!(engine.screen(), Screen::Title, "cancel goes back to the title");
    }

    #[test]
    fn the_shot_mode_menu_moves_and_wraps_nowhere() {
        let mut engine = engine();
        engine.screen = Screen::ShotMode;
        assert_eq!(engine.mode_cursor(), 0);
        press(&mut engine, button::UP);
        assert_eq!(engine.mode_cursor(), 0, "the list does not wrap upwards");
        for _ in 0..6 {
            press(&mut engine, button::DOWN);
        }
        assert_eq!(engine.mode_cursor(), ShotMode::ALL.len() - 1);
    }

    #[test]
    fn the_stone_picker_never_duplicates_a_stone() {
        let mut engine = engine();
        engine.screen = Screen::Stones;
        engine.stone_slot = 0;
        engine.main_stone = Stone::FocusBoost;
        engine.support_stone = Stone::FocusBoost;
        engine.stone_cursor = stone_index(Stone::FocusBoost) as usize;
        press(&mut engine, button::A);
        let (main, support) = engine.stones();
        assert_ne!(main, support, "the same stone cannot fill both slots");
    }

    #[test]
    fn the_mode_cycle_takes_effect_during_a_run() {
        let mut engine = engine();
        engine.screen = Screen::Stones;
        press(&mut engine, button::A);
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::Play);
        let before = engine.run_state().unwrap().kit.mode;
        press(&mut engine, button::D);
        let after = engine.run_state().unwrap().kit.mode;
        assert_ne!(before, after);
        assert_eq!(after, before.next());
    }

    #[test]
    fn pausing_freezes_the_run_and_resumes() {
        let mut engine = engine();
        engine.screen = Screen::Stones;
        press(&mut engine, button::A);
        press(&mut engine, button::A);
        let frames = engine.run_state().unwrap().frames;
        press(&mut engine, button::PAUSE);
        assert_eq!(engine.screen(), Screen::Pause);
        assert_eq!(engine.run_state().unwrap().frames, frames);
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::Play);
    }

    #[test]
    fn a_background_switch_pauses_a_run() {
        let mut engine = engine();
        engine.screen = Screen::Stones;
        press(&mut engine, button::A);
        press(&mut engine, button::A);
        engine.on_pause();
        assert_eq!(engine.screen(), Screen::Pause);
    }

    #[test]
    fn a_lost_run_shows_the_result_and_returns_to_the_title() {
        let mut engine = engine();
        engine.screen = Screen::Stones;
        press(&mut engine, button::A);
        press(&mut engine, button::A);
        if let Some(run) = engine.run.as_mut() {
            run.player.set_lives(0);
            run.end = Some(RunEnd::GameOver);
        }
        press(&mut engine, button::LEFT);
        assert_eq!(engine.screen(), Screen::Result);
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::Title);
        assert!(engine.run.is_none());
    }

    #[test]
    fn the_best_score_is_kept_and_beaten() {
        let mut engine = engine();
        engine.best_score = 5_000;
        engine.screen = Screen::Stones;
        press(&mut engine, button::A);
        press(&mut engine, button::A);
        if let Some(run) = engine.run.as_mut() {
            run.score = 12_000;
            run.end = Some(RunEnd::Cleared);
        }
        press(&mut engine, button::LEFT);
        assert_eq!(engine.best_score, 12_000);
    }

    #[test]
    fn every_sound_can_be_played() {
        let mut engine = engine();
        for sound in [
            Sound::Shot,
            Sound::EnemyHit,
            Sound::EnemyKill,
            Sound::BossAppear,
            Sound::BossKill,
            Sound::PlayerHit,
            Sound::Death,
            Sound::Graze,
            Sound::Burst,
            Sound::ModeSwitch,
            Sound::StageClear,
            Sound::GameOver,
            Sound::Item,
        ] {
            engine.play(sound);
        }
        assert!(engine.audio().active_voices() > 0);
    }

    #[test]
    fn without_imported_music_the_engine_runs_silently_instead_of_inventing_a_theme() {
        let mut engine = Engine::new(None, 7);
        assert!(!engine.audio().music_playing(), "no soundtrack, no music");
        engine.use_imported_music(None);
        assert!(!engine.audio().music_playing());
        assert!(!engine.audio().music_is_imported());
        let mut canvas = Canvas::new(CANVAS_WIDTH, CANVAS_HEIGHT);
        engine.render(&mut canvas);
        assert!(canvas.pixels().iter().any(|value| *value != 0), "the title still draws");
    }

    #[test]
    fn settings_round_trip_through_the_config_file() {
        let dir = std::env::temp_dir().join(format!("tha20-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let paths = EnginePaths::from_internal_storage(&dir, "tha20");
        paths.ensure_save_dir().unwrap();
        {
            let mut engine = Engine::new(Some(&paths), 1);
            engine.mode_cursor = 2;
            engine.main_stone = Stone::FlagBoost;
            engine.support_stone = Stone::Cloud;
            engine.best_score = 4_242;
            engine.shutdown();
        }
        let reloaded = Engine::new(Some(&paths), 1);
        assert_eq!(reloaded.mode_cursor, 2);
        assert_eq!(reloaded.stones(), (Stone::FlagBoost, Stone::Cloud));
        assert_eq!(reloaded.best_score, 4_242);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn every_screen_renders() {
        let mut engine = engine();
        let mut canvas = Canvas::new(CANVAS_WIDTH, CANVAS_HEIGHT);
        engine.render(&mut canvas);
        engine.screen = Screen::ShotMode;
        engine.render(&mut canvas);
        engine.screen = Screen::Stones;
        engine.render(&mut canvas);
        engine.screen = Screen::Stones;
        press(&mut engine, button::A);
        press(&mut engine, button::A);
        // The run produced a drawable field and panel.
        engine.render(&mut canvas);
        let blank = Canvas::new(CANVAS_WIDTH, CANVAS_HEIGHT);
        assert_ne!(canvas.pixels(), blank.pixels());
        engine.screen = Screen::Pause;
        engine.render(&mut canvas);
        engine.screen = Screen::Result;
        engine.last_end = Some(RunEnd::GameOver);
        engine.render(&mut canvas);
    }

    #[test]
    fn a_run_can_be_played_for_a_thousand_frames_without_panicking() {
        let mut engine = engine();
        engine.screen = Screen::Stones;
        press(&mut engine, button::A);
        press(&mut engine, button::A);
        let mut canvas = Canvas::new(CANVAS_WIDTH, CANVAS_HEIGHT);
        let mut inputs = InputSet::new();
        inputs
            .p1
            .update(button::A | button::LEFT, 0.0, 0.0, STICK_DEADZONE);
        for frame in 0..1_000 {
            if frame % 300 == 0 {
                inputs.p1.clear_edges();
                inputs
                    .p1
                    .update(button::A | button::RIGHT, 0.0, 0.0, STICK_DEADZONE);
            }
            if engine.screen() == Screen::Play {
                engine.step(&inputs);
            }
            engine.render(&mut canvas);
        }
        // The run either survived the thousand frames or ended and moved to its result
        // screen; both are correct, so the test asserts one of them rather than one number.
        let played = engine.run_state().map(|run| run.frames).unwrap_or(0);
        assert!(
            played > 600 || engine.screen() == Screen::Result,
            "the run made no progress: {played} frames, screen {:?}",
            engine.screen()
        );
    }
}
