//! Screens, the match loop, and the `Game` contract.
//!
//! Screen flow:
//!
//! ```text
//! Title ──▶ Mode ──▶ Character ──▶ Card ──┬─▶ Match ──▶ Result ──▶ Title
//!                              Lobby ◀────┘                 ▲
//!                                │                         │
//!                                └──▶ Match ────────────────┘
//! ```
//!
//! Modes:
//!
//! * **Story** — one lane and four phases against the stage itself. The last phase is a
//!   boss, and clearing it clears the run.
//! * **Versus** — the same rules against the computer opponent, with two lanes and the
//!   attack traffic between them, which is the mechanic the game is built around.
//! * **Network** — the same two-lane match against a person on another device, over the
//!   launcher's own protocol (see [`crate::net`]). The lobby reports exactly what it is
//!   doing, including when a connection fails.
//! * **Training** — one lane, an endless supply of gauge and no way to lose, for
//!   learning how the charge levels and the spirits behave.
//!
//! The two-lane matches are simulated as one deterministic pair: lane zero is always
//! stepped first and the opponent's attacks are handed over between the lanes, so two
//! peers running the same seed and the same inputs see the same fight.

use std::sync::mpsc;

use tha_core::audio::{Mixer, ToneSpec, Wave};
use tha_core::canvas::Canvas;
use tha_core::config::Config;
use tha_core::game::{EnginePaths, Game, StepResult};
use tha_core::input::{button, InputSet, KeyMap, MenuFrame, MenuInput};
use tha_core::{engine_log, engine_error};
use tha_platform::music::ImportedSoundtrack;

use crate::ai::{CpuBrain, Difficulty};
use crate::characters::{AbilityCard, CharacterId, ROSTER};
use crate::hud;
use crate::net::{Link, ResyncPlan, Role, Session, SessionState, TcpLink};
use crate::render::{self, LaneView};
use crate::ui;
use crate::world::{Lane, LaneEvent, LaneInput, PHASES};

/// The engine's framebuffer. Two lanes of 384×448 plus margins fit side by side.
pub const CANVAS_WIDTH: u32 = 854;
pub const CANVAS_HEIGHT: u32 = 480;
/// Frames per second the simulation runs at.
pub const FRAME_RATE: u32 = 60;
/// How wide the gap between the two lanes is in a versus match.
pub const LANE_GAP: f32 = 56.0;

/// Which mode a match belongs to.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mode {
    Story,
    Versus,
    Network,
    Training,
}

impl Mode {
    pub fn label(self) -> &'static str {
        match self {
            Mode::Story => "STORY",
            Mode::Versus => "VERSUS (CPU)",
            Mode::Network => "NETWORK",
            Mode::Training => "TRAINING",
        }
    }

    pub fn description(self) -> &'static str {
        match self {
            Mode::Story => "four phases, the last of them a boss",
            Mode::Versus => "two lanes, attacks cross between them",
            Mode::Network => "two devices on the same network",
            Mode::Training => "endless gauge, nothing to lose",
        }
    }

    pub fn has_opponent(self) -> bool {
        matches!(self, Mode::Versus | Mode::Network)
    }

    pub const ALL: [Mode; 4] = [Mode::Story, Mode::Versus, Mode::Network, Mode::Training];
}

/// Which screen the engine is showing.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Screen {
    Title,
    ModeSelect,
    Character,
    Card,
    Lobby,
    Match,
    Pause,
    Result,
}

/// The rules a match runs under. Exposed so a household can bend them: the launcher
/// keeps rules configurable rather than baking one difficulty in.
#[derive(Clone, Copy, Debug)]
pub struct Rules {
    /// Lives per player.
    pub lives: u8,
    /// Multiplier on attacks sent to the other lane, 0.0 disables them.
    pub sent_strength: f32,
    /// How sharp the computer opponent is.
    pub difficulty: Difficulty,
}

impl Default for Rules {
    fn default() -> Rules {
        Rules {
            lives: 3,
            sent_strength: 1.0,
            difficulty: Difficulty::Normal,
        }
    }
}

/// Who the second lane belongs to.
pub enum Opponent {
    /// Story and training: there is no second lane.
    Solo,
    /// A computer opponent on this device.
    Cpu(Box<CpuBrain>),
    /// A person on another device.
    Net,
}

/// How a match ended.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Outcome {
    /// The player cleared the run, or outlasted the opponent.
    Victory,
    /// The player lost all lives, or the opponent cleared first.
    Defeat,
    /// Both sides finished on the same frame.
    Draw,
    /// The two simulations disagreed and the match was stopped rather than lied about.
    Desync { frame: u64 },
    /// The link dropped and could not be brought back.
    LinkLost,
}

impl Outcome {
    pub fn headline(self) -> &'static str {
        match self {
            Outcome::Victory => "RUN CLEARED",
            Outcome::Defeat => "DEFEATED",
            Outcome::Draw => "DRAW",
            Outcome::Desync { .. } => "SYNC LOST",
            Outcome::LinkLost => "CONNECTION LOST",
        }
    }
}

/// Sounds the match asks the engine to play.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Sound {
    Shot,
    ChargeRelease(u8),
    Spirit,
    SpiritKill,
    EnemyKill,
    PlayerHit,
    PhaseAdvance,
    BossAppear,
    Clear,
    Lose,
    MenuMove,
    MenuConfirm,
    MenuBack,
    SentAttack,
}

/// A two-lane (or one-lane) match.
pub struct Match {
    pub lanes: Vec<Lane>,
    pub opponent: Opponent,
    pub session: Option<Session>,
    pub rules: Rules,
    pub frames: u64,
    pub outcome: Option<Outcome>,
    /// Sounds raised this frame, drained by the engine.
    pub sounds: Vec<Sound>,
    /// The seed both peers agreed on, for the result screen and bug reports.
    pub seed: u64,
    /// Which lane the person holding this device controls.
    pub local_lane: usize,
}

impl Match {
    /// A single-lane run: story or training.
    pub fn solo(mode: Mode, character: CharacterId, card: AbilityCard, seed: u64, rules: Rules) -> Match {
        let mut lane = Lane::new(0, character, card, seed);
        if mode == Mode::Training {
            lane.player.lives = 9;
        }
        Match {
            lanes: vec![lane],
            opponent: Opponent::Solo,
            session: None,
            rules,
            frames: 0,
            outcome: None,
            sounds: Vec::new(),
            seed,
            local_lane: 0,
        }
    }

    /// A two-lane match against the computer.
    pub fn against_cpu(
        character: CharacterId,
        card: AbilityCard,
        opponent: CharacterId,
        opponent_card: AbilityCard,
        seed: u64,
        rules: Rules,
    ) -> Match {
        let brain = CpuBrain::new(rules.difficulty);
        Match {
            lanes: vec![
                Lane::new(0, character, card, seed),
                Lane::new(1, opponent, opponent_card, seed),
            ],
            opponent: Opponent::Cpu(Box::new(brain)),
            session: None,
            rules,
            frames: 0,
            outcome: None,
            sounds: Vec::new(),
            seed,
            local_lane: 0,
        }
    }

    /// A networked match. The second lane is created when the handshake names the
    /// opponent, because until then nobody knows who they are playing.
    pub fn network(
        role: Role,
        character: CharacterId,
        card: AbilityCard,
        seed: u64,
        rules: Rules,
    ) -> Match {
        let mut session = Session::new(role);
        session.begin(character, card_index_of(character, card), 0);
        Match {
            lanes: vec![Lane::new(0, character, card, seed)],
            opponent: Opponent::Net,
            session: Some(session),
            rules,
            frames: 0,
            outcome: None,
            sounds: Vec::new(),
            seed,
            local_lane: 0,
        }
    }

    /// Adds the second lane once the peer's character is known.
    pub fn ensure_opponent_lane(&mut self) -> bool {
        if self.lanes.len() == 2 {
            return true;
        }
        let (character, card_index) = match self.session.as_ref().and_then(|s| s.peer_pick()) {
            Some(pick) => pick,
            None => return false,
        };
        let profile = character.profile();
        let card = profile.cards[usize::from(card_index).min(1)];
        let seed = self.session.as_ref().and_then(|s| s.seed()).unwrap_or(self.seed);
        self.seed = seed;
        self.lanes
            .push(Lane::new(1, character, card, seed));
        true
    }

    /// The lane the local player controls, if it exists.
    pub fn local(&self) -> &Lane {
        &self.lanes[self.local_lane]
    }

    pub fn opponent_lane(&self) -> Option<&Lane> {
        if self.lanes.len() < 2 {
            None
        } else {
            Some(&self.lanes[1 - self.local_lane])
        }
    }

    /// Runs one frame of the match.
    pub fn step(&mut self, input: &LaneInput) {
        self.sounds.clear();
        if self.outcome.is_some() {
            return;
        }
        self.frames += 1;

        // Network matches are lockstep: both peers must have the other's input for this
        // frame before either simulates it.
        let mut remote = LaneInput::idle();
        if let Some(session) = self.session.as_mut() {
            let mask = input.to_mask();
            match session.next_inputs(mask) {
                Some((_, remote_mask)) => {
                    remote = LaneInput::from_mask(remote_mask);
                }
                None => {
                    if session.state() == SessionState::Desynced {
                        let frame = session.desync.map(|(frame, _, _)| frame).unwrap_or(0);
                        self.outcome = Some(Outcome::Desync { frame });
                        self.sounds.push(Sound::Lose);
                    }
                    return;
                }
            }
        }

        // Lane zero is always stepped first and the opponent's lane second: the order is
        // part of the protocol, because both peers must simulate identically.
        let mut first = input;
        let mut second = LaneInput::idle();
        if let Some(brain) = match &mut self.opponent {
            Opponent::Cpu(brain) => Some(brain),
            _ => None,
        } {
            second = brain.input(&self.lanes[1]);
            first = input;
        }
        if self.session.is_some() {
            // Lane zero is always this device's own character; the peer's character is
            // lane one and takes the peer's input for the same frame.
            second = remote;
        }

        let events_first = self.step_lane(0, first);
        let events_second = if self.lanes.len() > 1 {
            self.step_lane(1, &second)
        } else {
            Vec::new()
        };
        self.route_events(0, &events_first);
        self.route_events(1, &events_second);
        self.check_outcome();
        self.flush_session();
    }

    fn step_lane(&mut self, index: usize, input: &LaneInput) -> Vec<LaneEvent> {
        let opponent_position = if self.lanes.len() > 1 {
            self.lanes[1 - index].player.position
        } else {
            tha_core::math::Vec2::ZERO
        };
        let training = self.lanes[index].player.lives >= 9;
        let events = self.lanes[index]
            .step(input, opponent_position)
            .to_vec();
        if training {
            // Training keeps the gauge topped up; it is a sandbox, not a scored run.
            let ceiling = self.lanes[index].player.gauge_max;
            self.lanes[index].player.gauge = ceiling;
        }
        for event in &events {
            match event {
                LaneEvent::SendAttack { level, .. } => self.sounds.push(Sound::ChargeRelease(*level)),
                LaneEvent::SendEx { .. } => self.sounds.push(Sound::SpiritKill),
                LaneEvent::SendBonus { .. } => self.sounds.push(Sound::EnemyKill),
                LaneEvent::PlayerHit { .. } => self.sounds.push(Sound::PlayerHit),
                LaneEvent::PhaseChanged { boss, .. } => {
                    self.sounds.push(if *boss { Sound::BossAppear } else { Sound::PhaseAdvance });
                }
                LaneEvent::Cleared => self.sounds.push(Sound::Clear),
                LaneEvent::GameOver => self.sounds.push(Sound::Lose),
                LaneEvent::SendBomb { .. } => self.sounds.push(Sound::SentAttack),
                LaneEvent::SendBoss { .. } => self.sounds.push(Sound::BossAppear),
            }
        }
        if input.spirit {
            self.sounds.push(Sound::Spirit);
        }
        if input.shot && self.lanes[index].player.shot_timer + 1 >= self.lanes[index].player.character.profile().shot.rate {
            self.sounds.push(Sound::Shot);
        }
        events
    }

    /// Hands the attacks one lane produced to the other lane.
    fn route_events(&mut self, from: usize, events: &[LaneEvent]) {
        if self.lanes.len() < 2 {
            return;
        }
        let strength = self.rules.sent_strength.max(0.0);
        for event in events {
            let (kind, count, damage) = match event {
                LaneEvent::SendAttack { count, damage, .. } => {
                    (crate::world::PendingKindPublic::Volley, *count, *damage)
                }
                LaneEvent::SendEx { damage } => {
                    (crate::world::PendingKindPublic::Ex, 4, *damage)
                }
                LaneEvent::SendBonus { damage } => {
                    (crate::world::PendingKindPublic::Volley, 6, *damage)
                }
                LaneEvent::SendBomb { damage } => {
                    (crate::world::PendingKindPublic::Bomb, 10, *damage)
                }
                LaneEvent::SendBoss { level } => {
                    (crate::world::PendingKindPublic::Boss, *level, 0)
                }
                _ => continue,
            };
            if strength <= 0.0 {
                continue;
            }
            let damage = (damage as f32 * strength).round() as i32;
            let target = 1 - from;
            self.lanes[target].receive_attack(kind, count, damage);
            self.sounds.push(Sound::SentAttack);
        }
    }

    fn check_outcome(&mut self) {
        if self.outcome.is_some() {
            return;
        }
        let local = &self.lanes[self.local_lane];
        if local.game_over {
            self.outcome = Some(Outcome::Defeat);
            return;
        }
        if let Some(opponent) = self.opponent_lane() {
            if local.cleared && opponent.cleared {
                self.outcome = Some(if local.score >= opponent.score {
                    Outcome::Victory
                } else {
                    Outcome::Defeat
                });
            } else if local.cleared {
                self.outcome = Some(Outcome::Victory);
            } else if opponent.cleared {
                self.outcome = Some(Outcome::Defeat);
            } else if opponent.game_over {
                self.outcome = Some(Outcome::Victory);
            }
        } else if local.cleared {
            self.outcome = Some(Outcome::Victory);
        }
    }

    /// Sends the frame's checksum and pumps the session's traffic. The transport is
    /// owned by the engine, so the match only reports what the session queued.
    fn flush_session(&mut self) {
        let Some(session) = self.session.as_mut() else {
            return;
        };
        let mut hash = self.lanes[0].checksum();
        if let Some(lane) = self.lanes.get(1) {
            hash ^= lane.checksum().rotate_left(7);
        }
        session.submit_checksum(self.frames, hash);
        if session.state() == SessionState::Desynced {
            let frame = session.desync.map(|(frame, _, _)| frame).unwrap_or(self.frames);
            self.outcome = Some(Outcome::Desync { frame });
        }
    }

    /// Feeds bytes from the link into the session.
    pub fn receive_net(&mut self, bytes: &[u8]) {
        if let Some(session) = self.session.as_mut() {
            session.receive(bytes);
        }
    }

    /// The messages the session wants written to the link.
    pub fn drain_net(&mut self) -> Vec<Vec<u8>> {
        let mut out = Vec::new();
        if let Some(session) = self.session.as_mut() {
            while let Some(bytes) = session.pop_outgoing() {
                out.push(bytes);
            }
        }
        out
    }

    /// Handles a dropped link: the session decides whether the match can continue.
    pub fn handle_disconnect(&mut self) {
        if let Some(session) = self.session.as_mut() {
            session.on_disconnect();
        }
    }

    pub fn handle_reconnect(&mut self, link_up: bool) -> ResyncPlan {
        match self.session.as_mut() {
            Some(session) => {
                let plan = session.on_reconnect(link_up);
                if plan == ResyncPlan::Restart {
                    // Both sides replay from the same seed, so a restart is still a fair
                    // fight rather than a fresh coin toss.
                    let seed = session.seed().unwrap_or(self.seed);
                    let characters: Vec<(CharacterId, AbilityCard)> = self
                        .lanes
                        .iter()
                        .map(|lane| (lane.player.character, lane.player.card))
                        .collect();
                    self.lanes.clear();
                    for (index, (character, card)) in characters.iter().enumerate() {
                        self.lanes.push(Lane::new(index, *character, *card, seed));
                    }
                    session.restart(0);
                    self.frames = 0;
                    self.outcome = None;
                }
                plan
            }
            None => ResyncPlan::Wait,
        }
    }
}

/// Finds the index of a card within its character's two cards.
pub fn card_index_of(character: CharacterId, card: AbilityCard) -> u8 {
    let cards = character.profile().cards;
    if cards[1] == card {
        1
    } else {
        0
    }
}

/// How a network lobby is getting on. The link itself lives in [`Engine::link`];
/// this only tracks the phase, so there is one owner for the socket.
enum Lobby {
    /// Waiting for the connection attempt to finish.
    Connecting(mpsc::Receiver<Result<TcpLink, String>>),
    /// The socket is up and the handshake is running.
    Handshaking,
    /// Something went wrong, with the reason on screen.
    Failed(String),
}

/// The engine.
pub struct Engine {
    paths: Option<EnginePaths>,
    seed: u64,
    screen: Screen,
    mode: Mode,
    mode_cursor: usize,
    character_cursor: usize,
    card_cursor: usize,
    menu: MenuInput,
    rules: Rules,
    match_state: Option<Match>,
    opponent_character: CharacterId,
    lobby: Option<Lobby>,
    /// The link, once the lobby has one.
    link: Option<Box<dyn Link>>,
    canvas: Canvas,
    /// The player's sprites, when the archive provided them.
    art: Option<tha_platform::art::ImportedArt>,
    /// One page/sprite choice per character in roster order.
    player_sprites: [Option<(usize, usize)>; 19],
    mixer: Mixer,
    key_map_p1: KeyMap,
    key_map_p2: KeyMap,
    warnings: Vec<String>,
    config: Option<Config>,
    config_path: Option<std::path::PathBuf>,
    /// The player's own soundtrack, once the host has opened it. `None` means the music
    /// was not imported (or this is a test), and the engine runs silently.
    music: Option<ImportedSoundtrack>,
    /// Last outcome, for the result screen.
    last_outcome: Option<Outcome>,
    paused: bool,
    quit_requested: bool,
    /// Net addresses supplied on the command line, if any.
    pub net_host: Option<u16>,
    pub net_join: Option<String>,
    frame: u64,
}

impl Engine {
    /// Builds an engine. `paths` may be `None` in tests, which keeps the file system out
    /// of the picture entirely.
    pub fn new(paths: Option<&EnginePaths>, seed: u64) -> Engine {
        let mut config = paths
            .and_then(|paths| match Config::load(paths.config_file()) {
                Ok(config) => Some(config),
                Err(_) => {
                    let mut config = Config::new();
                    config.set_path(paths.config_file());
                    Some(config)
                }
            });
        let mut warnings = Vec::new();
        if let Some(config) = config.as_mut() {
            for warning in config.warnings() {
                warnings.push(warning.to_string());
            }
        }
        let rules = Rules {
            lives: config
                .as_mut()
                .map(|config| config.get_i32_clamped("tha19.lives", 3, 1, 9) as u8)
                .unwrap_or(3),
            sent_strength: config
                .as_mut()
                .map(|config| config.get_f32_clamped("tha19.sent_strength", 1.0, 0.0, 2.0))
                .unwrap_or(1.0),
            difficulty: Difficulty::from_index(
                config
                    .as_mut()
                    .map(|config| config.get_i32_clamped("tha19.difficulty", 1, 0, 3) as usize)
                    .unwrap_or(1),
            ),
        };
        let character_index = config
            .as_mut()
            .map(|config| config.get_i32_clamped("tha19.character", 0, 0, ROSTER.len() as i32 - 1) as usize)
            .unwrap_or(0)
            .min(ROSTER.len() - 1);
        let card_cursor = config
            .as_mut()
            .map(|config| config.get_i32_clamped("tha19.card", 0, 0, 1) as usize)
            .unwrap_or(0);

        let mut mixer = Mixer::new();
        if let Some(config) = config.as_mut() {
            mixer.set_master_volume(config.get_f32_clamped("tha19.volume", 0.7, 0.0, 1.0));
        }
        Engine {
            paths: paths.cloned(),
            seed,
            screen: Screen::Title,
            mode: Mode::Story,
            mode_cursor: 0,
            character_cursor: character_index,
            card_cursor,
            menu: MenuInput::new(),
            rules,
            match_state: None,
            opponent_character: CharacterId::Marisa,
            lobby: None,
            link: None,
            canvas: Canvas::new(CANVAS_WIDTH, CANVAS_HEIGHT),
            art: None,
            player_sprites: [None; 19],
            mixer,
            key_map_p1: KeyMap::shooter_default(),
            key_map_p2: KeyMap::fighting_default_player2(),
            warnings,
            config,
            config_path: paths.map(|paths| paths.config_file()),
            music: None,
            last_outcome: None,
            paused: false,
            quit_requested: false,
            net_host: None,
            net_join: None,
            frame: 0,
        }
    }

    pub fn screen(&self) -> Screen {
        self.screen
    }

    pub fn mode(&self) -> Mode {
        self.mode
    }

    pub fn rules(&self) -> Rules {
        self.rules
    }

    pub fn match_state(&self) -> Option<&Match> {
        self.match_state.as_ref()
    }

    /// The character currently highlighted.
    pub fn highlighted_character(&self) -> CharacterId {
        ROSTER[self.character_cursor.min(ROSTER.len() - 1)]
    }

    /// The card currently highlighted for that character.
    pub fn highlighted_card(&self) -> AbilityCard {
        let cards = self.highlighted_character().profile().cards;
        cards[self.card_cursor.min(1)]
    }

    fn play(&mut self, sound: Sound) {
        let spec = match sound {
            Sound::Shot => ToneSpec::new(Wave::Square, 880.0, 0.035).with_volume(0.10),
            Sound::ChargeRelease(level) => ToneSpec::new(
                Wave::Saw,
                260.0 + f32::from(level) * 90.0,
                0.16,
            )
            .with_sweep(180.0 + f32::from(level) * 60.0)
            .with_volume(0.24),
            Sound::Spirit => ToneSpec::new(Wave::Triangle, 520.0, 0.18).with_sweep(780.0).with_volume(0.20),
            Sound::SpiritKill => ToneSpec::new(Wave::Noise, 420.0, 0.12).with_volume(0.18),
            Sound::EnemyKill => ToneSpec::new(Wave::Square, 300.0, 0.06).with_sweep(220.0).with_volume(0.12),
            Sound::PlayerHit => ToneSpec::new(Wave::Noise, 160.0, 0.32).with_volume(0.30),
            Sound::PhaseAdvance => ToneSpec::new(Wave::Triangle, 440.0, 0.22).with_sweep(660.0).with_volume(0.22),
            Sound::BossAppear => ToneSpec::new(Wave::Saw, 110.0, 0.60).with_sweep(220.0).with_volume(0.26),
            Sound::Clear => ToneSpec::new(Wave::Triangle, 523.0, 0.60).with_sweep(1046.0).with_volume(0.28),
            Sound::Lose => ToneSpec::new(Wave::Saw, 330.0, 0.70).with_sweep(110.0).with_volume(0.26),
            Sound::MenuMove => ToneSpec::new(Wave::Square, 660.0, 0.03).with_volume(0.08),
            Sound::MenuConfirm => ToneSpec::new(Wave::Square, 990.0, 0.06).with_volume(0.12),
            Sound::MenuBack => ToneSpec::new(Wave::Square, 440.0, 0.05).with_volume(0.10),
            Sound::SentAttack => ToneSpec::new(Wave::Saw, 700.0, 0.14).with_sweep(320.0).with_volume(0.18),
        };
        self.mixer.play(spec);
    }

    fn start_match(&mut self) -> bool {
        let character = self.highlighted_character();
        let card = self.highlighted_card();
        let (opponent_character, opponent_card) = self.pick_opponent(character);
        let match_state = match self.mode {
            Mode::Story | Mode::Training => {
                Match::solo(self.mode, character, card, self.seed, self.rules)
            }
            Mode::Versus => Match::against_cpu(
                character,
                card,
                opponent_character,
                opponent_card,
                self.seed,
                self.rules,
            ),
            // A network match is created by the lobby, which is where the peer's pick
            // and the agreed seed come from.
            Mode::Network => return false,
        };
        self.opponent_character = opponent_character;
        self.match_state = Some(match_state);
        self.screen = Screen::Match;
        self.start_music();
        true
    }

    /// The opponent's character: the next one along the roster, so a versus match never
    /// pits a character against itself and stays deterministic.
    fn pick_opponent(&self, character: CharacterId) -> (CharacterId, AbilityCard) {
        let index = (character.index() + 1) % ROSTER.len();
        let opponent = ROSTER[index];
        (opponent, opponent.profile().cards[1])
    }

    fn start_lobby(&mut self) {
        self.screen = Screen::Lobby;
        self.lobby = None;
        self.link = None;
        if let Some(port) = self.net_host {
            // Listening happens on a thread so the lobby keeps animating while a peer
            // arrives; a blocking accept on the game thread would freeze the screen.
            let (tx, rx) = mpsc::channel();
            std::thread::spawn(move || {
                let result = (|| -> Result<TcpLink, String> {
                    let listener = std::net::TcpListener::bind(("0.0.0.0", port))
                        .map_err(|error| format!("could not listen on port {port}: {error}"))?;
                    engine_log!("tha19: listening for a peer on port {}", port);
                    let (stream, peer) = listener
                        .accept()
                        .map_err(|error| format!("accept failed: {error}"))?;
                    engine_log!("tha19: peer connected from {}", peer);
                    TcpLink::from_accepted(stream).map_err(|error| error.to_string())
                })();
                let _ = tx.send(result);
            });
            self.lobby = Some(Lobby::Connecting(rx));
        } else if let Some(address) = self.net_join.clone() {
            let (tx, rx) = mpsc::channel();
            std::thread::spawn(move || {
                let result = TcpLink::connect(&address).map_err(|error| {
                    format!("could not reach {address}: {error}")
                });
                let _ = tx.send(result);
            });
            self.lobby = Some(Lobby::Connecting(rx));
        } else {
            self.lobby = Some(Lobby::Failed(
                "This build needs a network address: start the game from the launcher with\
                 host or join selected."
                    .to_string(),
            ));
        }
    }

    fn step_lobby(&mut self, menu: &MenuFrame) {
        if menu.cancel {
            self.play(Sound::MenuBack);
            self.screen = Screen::ModeSelect;
            self.lobby = None;
            self.link = None;
            self.match_state = None;
            return;
        }

        // 1. Has the connection attempt finished?
        if let Some(Lobby::Connecting(receiver)) = self.lobby.as_ref() {
            match receiver.try_recv() {
                Ok(Ok(link)) => {
                    self.link = Some(Box::new(link));
                    self.lobby = Some(Lobby::Handshaking);
                }
                Ok(Err(message)) => {
                    engine_error!("tha19: {}", message);
                    self.lobby = Some(Lobby::Failed(message));
                    return;
                }
                Err(mpsc::TryRecvError::Empty) => return,
                Err(mpsc::TryRecvError::Disconnected) => {
                    self.lobby = Some(Lobby::Failed("the connection attempt ended".to_string()));
                    return;
                }
            }
        }
        if matches!(self.lobby, Some(Lobby::Failed(_))) || self.link.is_none() {
            return;
        }

        // 2. Run the handshake through a match that already knows this side's pick.
        if self.match_state.is_none() {
            let role = if self.net_host.is_some() {
                Role::Host
            } else {
                Role::Guest
            };
            self.match_state = Some(Match::network(
                role,
                self.highlighted_character(),
                self.highlighted_card(),
                self.seed,
                self.rules,
            ));
        }
        let (Some(link), Some(match_state)) = (self.link.as_mut(), self.match_state.as_mut()) else {
            return;
        };
        for bytes in match_state.drain_net() {
            if link.send(&bytes).is_err() {
                match_state.handle_disconnect();
            }
        }
        match link.receive() {
            Ok(bytes) if !bytes.is_empty() => match_state.receive_net(&bytes),
            Ok(_) => {}
            Err(_) => {
                match_state.handle_disconnect();
                self.lobby = Some(Lobby::Failed(
                    "The other device closed the connection.".to_string(),
                ));
                return;
            }
        }

        // 3. Both sides ready and the peer's character known: the fight starts.
        let running = match_state
            .session
            .as_ref()
            .map(|session| session.state() == SessionState::Running)
            .unwrap_or(false);
        if running && match_state.ensure_opponent_lane() {
            self.screen = Screen::Match;
            self.start_music();
            self.play(Sound::MenuConfirm);
        }
    }

    fn step_match(&mut self, inputs: &InputSet) -> bool {
        if inputs.p1.pressed(button::PAUSE) {
            self.paused = true;
            self.screen = Screen::Pause;
            return false;
        }
        let lane_input = LaneInput::from_state(&inputs.p1);
        let (sounds, outcome) = match self.match_state.as_mut() {
            Some(match_state) => {
                match_state.step(&lane_input);
                (match_state.sounds.clone(), match_state.outcome)
            }
            None => (Vec::new(), None),
        };
        for sound in sounds {
            self.play(sound);
        }
        // Pump the network: send what the session queued, receive what arrived.
        if let (Some(match_state), Some(link)) = (self.match_state.as_mut(), self.link.as_mut()) {
            for bytes in match_state.drain_net() {
                if link.send(&bytes).is_err() {
                    match_state.handle_disconnect();
                }
            }
            match link.receive() {
                Ok(bytes) if !bytes.is_empty() => match_state.receive_net(&bytes),
                Ok(_) => {}
                Err(_) => match_state.handle_disconnect(),
            }
        }
        if let Some(outcome) = outcome {
            self.finish_match(outcome);
        }
        false
    }

    fn finish_match(&mut self, outcome: Outcome) {
        self.last_outcome = Some(outcome);
        self.paused = false;
        self.screen = Screen::Result;
        let sound = match outcome {
            Outcome::Victory => Sound::Clear,
            _ => Sound::Lose,
        };
        self.play(sound);
        self.mixer.stop_music();
        let beasts = self
            .match_state
            .as_ref()
            .map(|state| {
                let lane = state.local();
                (lane.ledger.tamed(), lane.ledger.level())
            })
            .unwrap_or((0, 0));
        engine_log!(
            "tha19: match finished with {:?} after {} frames ({} beast spirits tamed, level {})",
            outcome,
            self.frame,
            beasts.0,
            beasts.1
        );
    }

    fn save_config(&mut self) {
        let Some(config) = self.config.as_mut() else {
            return;
        };
        config.set("tha19.character", self.character_cursor.to_string());
        config.set("tha19.card", self.card_cursor.to_string());
        config.set("tha19.lives", self.rules.lives.to_string());
        config.set(
            "tha19.sent_strength",
            format!("{:.2}", self.rules.sent_strength),
        );
        config.set("tha19.difficulty", difficulty_index(self.rules.difficulty).to_string());
        config.set("tha19.volume", format!("{:.2}", self.mixer.master_volume()));
        let path = self.config_path.clone();
        if let Some(paths) = self.paths.as_ref() {
            engine_log!("tha19: settings at {}", paths.config_file().display());
        }
        if let Err(error) = config.save(path.as_deref()) {
            engine_error!("tha19: could not save settings: {}", error.headline());
        }
    }
}

fn difficulty_index(difficulty: Difficulty) -> i32 {
    match difficulty {
        Difficulty::Easy => 0,
        Difficulty::Normal => 1,
        Difficulty::Hard => 2,
        Difficulty::Lunatic => 3,
    }
}

/// The archive stems a character's page is named with.
///
/// TH19 does not name its animation pages after the character: the archive listing — which
/// the inspection document prints entry by entry — calls Reimu's page `pl00.anm` and
/// Marisa's `pl01.anm`, with `pl00b`/`pl01b` beside them. Searching the character's own name
/// found nothing, so the engine drew its markers over pages it had already decoded. Only
/// the two stems that listing confirms are used here: a character whose page this engine
/// cannot name is drawn as a marker rather than given another character's face.
fn archive_stems(key: &str) -> &'static [&'static str] {
    match key {
        "reimu" => &["pl00", "pl00b"],
        "marisa" => &["pl01", "pl01b"],
        _ => &[],
    }
}

impl Engine {
    /// Hands the engine the player's own sprites, decoded from the archive.
    pub fn use_imported_art(&mut self, art: tha_platform::art::ImportedArt) {
        engine_log!("tha19: art {}", art.describe());
        // Resolve every character's page once: the roster is fixed, so this is a one-off
        // scan rather than a per-frame search.
        self.player_sprites = ROSTER.map(|character| {
            let page = art.page_matching_any(archive_stems(character.profile().key))?;
            let sprite = art.character_sprite(page)?;
            Some((page, sprite))
        });
        // Which characters the archive could name, in one line: a player drawn from a page
        // is visible, a character silently left on the engine's shapes is not.
        let named: Vec<String> = ROSTER
            .iter()
            .filter_map(|character| {
                let (page, sprite) = self.player_sprites[character.index()]?;
                Some(format!(
                    "{} page {} sprite {} ({})",
                    character.profile().key,
                    page,
                    sprite,
                    art.page_name(page).unwrap_or("?")
                ))
            })
            .collect();
        let unnamed = ROSTER.len() - named.len();
        let listed = if named.is_empty() { String::from("none") } else { named.join(", ") };
        engine_log!(
            "tha19: {} of {} character(s) drawn from the archive: {}{}",
            named.len(),
            ROSTER.len(),
            listed,
            match unnamed {
                0 => String::new(),
                count => format!("; {count} with no page this engine can name, drawn as markers"),
            },
        );
        self.art = Some(art);
    }

    /// Which page and sprite this character is drawn from, if the archive had one.
    fn player_art(&self, character: CharacterId) -> Option<render::PlayerArt<'_>> {
        let art = self.art.as_ref()?;
        let (page, sprite) = self.player_sprites[character.index()]?;
        Some(render::PlayerArt { art, page, sprite })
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
            engine_log!("tha19: music {} restarted", name);
        } else {
            engine_error!("tha19: could not reopen music {}", name);
        }
    }
}

impl Game for Engine {
    fn step(&mut self, inputs: &InputSet) -> StepResult {
        self.frame += 1;
        hud::tick_frame();
        let menu = self.menu.update(&inputs.p1);
        match self.screen {
            Screen::Title => {
                if menu.any() {
                    self.play(Sound::MenuConfirm);
                    self.screen = Screen::ModeSelect;
                }
            }
            Screen::ModeSelect => {
                if menu.up {
                    self.mode_cursor = self.mode_cursor.saturating_sub(1);
                    self.play(Sound::MenuMove);
                }
                if menu.down && self.mode_cursor + 1 < Mode::ALL.len() {
                    self.mode_cursor += 1;
                    self.play(Sound::MenuMove);
                }
                self.mode = Mode::ALL[self.mode_cursor.min(Mode::ALL.len() - 1)];
                if menu.cancel {
                    self.screen = Screen::Title;
                    self.play(Sound::MenuBack);
                }
                if menu.confirm {
                    self.play(Sound::MenuConfirm);
                    if self.mode == Mode::Network {
                        self.start_lobby();
                    } else {
                        self.screen = Screen::Character;
                    }
                }
            }
            Screen::Character => {
                if let Some(next) = move_grid(self.character_cursor, &menu) {
                    self.character_cursor = next;
                    self.play(Sound::MenuMove);
                }
                if menu.cancel {
                    self.screen = Screen::ModeSelect;
                    self.play(Sound::MenuBack);
                }
                if menu.confirm {
                    self.screen = Screen::Card;
                    self.play(Sound::MenuConfirm);
                }
            }
            Screen::Card => {
                if menu.up || menu.down || menu.left || menu.right {
                    self.card_cursor = 1 - self.card_cursor.min(1);
                    self.play(Sound::MenuMove);
                }
                if menu.cancel {
                    self.screen = Screen::Character;
                    self.play(Sound::MenuBack);
                }
                if menu.confirm {
                    self.play(Sound::MenuConfirm);
                    if self.mode == Mode::Network {
                        self.start_lobby();
                    } else {
                        self.start_match();
                    }
                }
            }
            Screen::Lobby => self.step_lobby(&menu),
            Screen::Match => {
                self.step_match(inputs);
            }
            Screen::Pause => {
                if menu.cancel || menu.confirm {
                    self.paused = false;
                    self.screen = Screen::Match;
                    self.play(Sound::MenuConfirm);
                }
            }
            Screen::Result => {
                if menu.confirm || menu.cancel || menu.any() {
                    self.play(Sound::MenuConfirm);
                    self.match_state = None;
                    self.link = None;
                    self.lobby = None;
                    self.screen = Screen::Title;
                    self.start_music();
                }
            }
        }
        if self.quit_requested {
            StepResult::Quit
        } else {
            StepResult::Continue
        }
    }

    fn render(&mut self, canvas: &mut Canvas) {
        // The host's canvas is exactly `canvas_size()`, so drawing goes straight into it:
        // no copy, and no chance of the two buffers disagreeing.
        let target = canvas;
        target.clear(ui::SKY_TOP);
        match self.screen {
            Screen::Title => {
                target.vertical_gradient(
                    0.0,
                    CANVAS_HEIGHT as f32,
                    ui::SKY_TOP,
                    ui::SKY_BOTTOM,
                );
                let width = target.width() as i32;
                hud::menu_draw_title(target, width);
            }
            Screen::ModeSelect => {
                let items: Vec<String> = Mode::ALL.iter().map(|mode| mode.label().to_string()).collect();
                hud::draw_menu(
                    target,
                    "UNFINISHED DREAM",
                    "choose a way to fight",
                    &items,
                    self.mode_cursor,
                    Mode::ALL[self.mode_cursor.min(Mode::ALL.len() - 1)].description(),
                );
            }
            Screen::Character => {
                hud::draw_character_grid(
                    target,
                    self.character_cursor,
                    Some(self.highlighted_character()),
                );
            }
            Screen::Card => {
                hud::draw_card_menu(target, self.highlighted_character(), self.card_cursor);
            }
            Screen::Lobby => {
                let (state, peer, detail, waiting) = match &self.lobby {
                    Some(Lobby::Connecting(_)) => (
                        "Connecting".to_string(),
                        self.net_join
                            .clone()
                            .unwrap_or_else(|| format!("port {}", self.net_host.unwrap_or(0))),
                        "waiting for the other device".to_string(),
                        true,
                    ),
                    Some(Lobby::Handshaking) => (
                        "Handshake".to_string(),
                        self.link
                            .as_ref()
                            .map(|link| link.describe())
                            .unwrap_or_default(),
                        "checking that both builds match".to_string(),
                        true,
                    ),
                    Some(Lobby::Failed(message)) => (
                        "Could not connect".to_string(),
                        String::new(),
                        message.clone(),
                        false,
                    ),
                    None => ("Starting".to_string(), String::new(), String::new(), true),
                };
                hud::draw_net_panel(target, &state, &peer, &detail, waiting);
            }
            Screen::Match | Screen::Pause => {
                if let Some(match_state) = self.match_state.as_ref() {
                    if match_state.lanes.len() == 1 {
                        let view = LaneView::fitted(0.0, 40.0, CANVAS_WIDTH as f32, 400.0);
                        render::draw_field(target, &view, match_state.local().player.character.profile().color);
                        render::draw_lane(
                            target,
                            match_state.local(),
                            &view,
                            true,
                            self.player_art(match_state.local().player.character),
                        );
                        render::draw_overlays(target, match_state.local(), &view);
                        hud::draw_lane_hud(target, match_state.local(), &view, true);
                        hud::draw_card_note(
                            target,
                            match_state.local().player.card,
                            view.x,
                            view.y + 452.0,
                        );
                    } else {
                        let lane_width = (CANVAS_WIDTH as f32 - LANE_GAP - 24.0) * 0.5;
                        let left = LaneView::fitted(12.0, 16.0, lane_width, 420.0);
                        let right = LaneView::fitted(
                            12.0 + lane_width + LANE_GAP,
                            16.0,
                            lane_width,
                            420.0,
                        );
                        let (left_view, right_view) = if match_state.local_lane == 0 {
                            (left, right)
                        } else {
                            (right, left)
                        };
                        let local = match_state.local();
                        let opponent = match_state.opponent_lane();
                        render::draw_field(target, &left_view, local.player.character.profile().color);
                        render::draw_lane(
                            target,
                            local,
                            &left_view,
                            true,
                            self.player_art(local.player.character),
                        );
                        render::draw_overlays(target, local, &left_view);
                        hud::draw_lane_hud(target, local, &left_view, true);
                        if let Some(opponent) = opponent {
                            render::draw_field(
                                target,
                                &right_view,
                                opponent.player.character.profile().color,
                            );
                            render::draw_lane(
                                target,
                                opponent,
                                &right_view,
                                false,
                                self.player_art(opponent.player.character),
                            );
                            render::draw_overlays(target, opponent, &right_view);
                            hud::draw_lane_hud(target, opponent, &right_view, true);
                        }
                        // The middle strip says what the link is doing, if anything.
                        if let Some(session) = match_state.session.as_ref() {
                            let status = match session.state() {
                                SessionState::Running => "LINK OK",
                                SessionState::Connecting => "LINK: CONNECTING",
                                SessionState::Reconnecting => "LINK: RECONNECTING",
                                SessionState::Desynced => "LINK: OUT OF SYNC",
                                SessionState::Closed => "LINK: CLOSED",
                            };
                            target.draw_text_centered(
                                (CANVAS_WIDTH / 2) as i32,
                                6,
                                1,
                                ui::WHITE,
                                status,
                            );
                        }
                    }
                }
                if self.screen == Screen::Pause {
                    target.dim(0.5);
                    hud::draw_menu(
                        target,
                        "PAUSED",
                        "",
                        &["RESUME".to_string()],
                        0,
                        "Z resume  X resume",
                    );
                }
            }
            Screen::Result => {
                let mut lines = Vec::new();
                if let Some(match_state) = self.match_state.as_ref() {
                    let local = match_state.local();
                    lines.push(format!(
                        "{} - {}",
                        local.player.character.profile().name,
                        local.player.card.name()
                    ));
                    lines.push(format!("SCORE {}", local.score));
                    lines.push(format!("BEST CHAIN {}", local.best_chain));
                    lines.push(format!("GRAZE {}", local.graze_total));
                    lines.push(format!("PHASE {}/{}", local.phase, PHASES));
                    lines.push(format!("seed {}", match_state.seed));
                }
                if let Some(Outcome::Desync { frame }) = self.last_outcome {
                    lines.push(format!("diverged at frame {}", frame));
                }
                hud::draw_result(
                    target,
                    self.last_outcome.map(|outcome| outcome.headline()).unwrap_or("DONE"),
                    &lines,
                    "Z to return to the title",
                );
            }
        }
        let _ = &self.canvas;
    }

    fn audio(&mut self) -> &mut Mixer {
        &mut self.mixer
    }

    fn on_pause(&mut self) {
        if self.screen == Screen::Match {
            self.paused = true;
            self.screen = Screen::Pause;
        }
    }

    fn on_resume(&mut self) {
        // The simulation never runs while paused, so nothing needs to catch up.
    }

    fn shutdown(&mut self) {
        self.save_config();
        if let (Some(match_state), Some(link)) = (self.match_state.as_mut(), self.link.as_mut()) {
            match_state.close_net();
            for bytes in match_state.drain_net() {
                let _ = link.send(&bytes);
            }
        }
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

impl Match {
    /// Tells the peer the match is over.
    pub fn close_net(&mut self) {
        if let Some(session) = self.session.as_mut() {
            session.close();
        }
    }
}

/// Grid movement for the nineteen-character grid.
pub fn move_grid(cursor: usize, menu: &MenuFrame) -> Option<usize> {
    const COLUMNS: usize = 5;
    let mut next = cursor;
    if menu.left && cursor % COLUMNS > 0 {
        next -= 1;
    }
    if menu.right && cursor % COLUMNS + 1 < COLUMNS && cursor + 1 < ROSTER.len() {
        next += 1;
    }
    if menu.up && cursor >= COLUMNS {
        next -= COLUMNS;
    }
    if menu.down && cursor + COLUMNS < ROSTER.len() {
        next += COLUMNS;
    }
    if next != cursor {
        Some(next)
    } else {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tha_core::input::STICK_DEADZONE;
    use crate::net::{encode, Message};
    use crate::world::{LaneEvent, PendingKindPublic};

    fn engine() -> Engine {
        Engine::new(None, 0x1234_5678)
    }

    #[test]
    fn the_engine_starts_on_the_title_screen() {
        let engine = engine();
        assert_eq!(engine.screen(), Screen::Title);
        assert_eq!(engine.canvas_size(), (CANVAS_WIDTH, CANVAS_HEIGHT));
    }

    #[test]
    fn every_mode_has_a_label_and_a_description() {
        for mode in Mode::ALL {
            assert!(!mode.label().is_empty());
            assert!(mode.description().len() > 6);
        }
        assert!(Mode::Versus.has_opponent());
        assert!(!Mode::Story.has_opponent());
    }

    /// Presses the confirm button for one frame and releases it on the next, which is
    /// what a real thumb does; holding it down must not walk the whole menu at once.
    fn press(engine: &mut Engine, button_mask: u32) {
        let mut inputs = InputSet::new();
        inputs.p1.update(button_mask, 0.0, 0.0, STICK_DEADZONE);
        engine.step(&inputs);
        inputs.p1.clear_edges();
        inputs.p1.update(0, 0.0, 0.0, STICK_DEADZONE);
        engine.step(&inputs);
    }

    #[test]
    fn the_menu_walks_from_title_to_a_story_match() {
        let mut engine = engine();
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::ModeSelect);
        // Story is the first entry.
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::Character);
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::Card);
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::Match);
        assert!(engine.match_state().is_some());
    }

    #[test]
    fn cancel_walks_back_up_the_menus_without_starting_a_match() {
        let mut engine = engine();
        press(&mut engine, button::A);
        press(&mut engine, button::A);
        assert_eq!(engine.screen(), Screen::Character);
        press(&mut engine, button::B);
        assert_eq!(engine.screen(), Screen::ModeSelect);
        press(&mut engine, button::B);
        assert_eq!(engine.screen(), Screen::Title);
        assert!(engine.match_state().is_none());
    }

    #[test]
    fn the_character_grid_moves_and_stops_at_the_edges() {
        let mut menu = MenuFrame::default();
        menu.right = true;
        assert_eq!(move_grid(0, &menu), Some(1));
        menu.right = false;
        menu.left = true;
        assert_eq!(move_grid(0, &menu), None);
        menu.left = false;
        menu.up = true;
        assert_eq!(move_grid(0, &menu), None);
        menu.up = false;
        menu.down = true;
        assert_eq!(move_grid(0, &menu), Some(5));
        assert_eq!(move_grid(ROSTER.len() - 1, &menu), None);
    }

    #[test]
    fn a_story_match_runs_and_draws() {
        let mut engine = engine();
        engine.mode = Mode::Story;
        engine.start_match();
        let mut canvas = Canvas::new(CANVAS_WIDTH, CANVAS_HEIGHT);
        let mut inputs = InputSet::new();
        inputs.p1.update(button::A | button::LEFT, 0.0, 0.0, 0.0);
        for _ in 0..120 {
            engine.step(&inputs);
            engine.render(&mut canvas);
        }
        let state = engine.match_state().unwrap();
        assert_eq!(state.lanes.len(), 1);
        assert!(state.frames > 100);
    }

    #[test]
    fn a_versus_match_has_two_lanes_and_sends_attacks_between_them() {
        let mut engine = engine();
        engine.mode = Mode::Versus;
        engine.start_match();
        let mut match_state = engine.match_state.take().unwrap();
        // Charge the local player up to L3 and release it, from a gauge wide enough to
        // pay for the phase.
        match_state.lanes[0].player.gauge_max = crate::world::GAUGE_MAX;
        match_state.lanes[0].player.gauge = crate::world::GAUGE_MAX;
        let mut input = LaneInput {
            charge: true,
            ..LaneInput::idle()
        };
        for _ in 0..crate::world::CHARGE_L3 + 2 {
            match_state.step(&input);
        }
        input.charge = false;
        match_state.step(&input);
        assert!(
            match_state.lanes[1].incoming_count() > 0,
            "a level-3 release must land on the opponent's field"
        );
        // The opponent's lane also gets a chance to do the same thing to us.
        for _ in 0..300 {
            match_state.step(&LaneInput::idle());
        }
        assert!(match_state.frames >= 300);
    }

    #[test]
    fn training_never_lets_the_player_lose() {
        let mut engine = engine();
        engine.mode = Mode::Training;
        engine.start_match();
        let mut match_state = engine.match_state.take().unwrap();
        for _ in 0..600 {
            match_state.step(&LaneInput::idle());
        }
        assert!(match_state.outcome.is_none());
        assert_eq!(
            match_state.lanes[0].player.lives, 9,
            "training keeps nine lives"
        );
    }

    #[test]
    fn a_cleared_story_run_is_a_victory() {
        let mut engine = engine();
        engine.mode = Mode::Story;
        engine.start_match();
        let mut match_state = engine.match_state.take().unwrap();
        match_state.lanes[0].cleared = true;
        match_state.step(&LaneInput::idle());
        assert_eq!(match_state.outcome, Some(Outcome::Victory));
    }

    #[test]
    fn a_lost_player_is_a_defeat() {
        let mut engine = engine();
        engine.mode = Mode::Story;
        engine.start_match();
        let mut match_state = engine.match_state.take().unwrap();
        match_state.lanes[0].game_over = true;
        match_state.step(&LaneInput::idle());
        assert_eq!(match_state.outcome, Some(Outcome::Defeat));
    }

    #[test]
    fn the_result_screen_returns_to_the_title() {
        let mut engine = engine();
        engine.mode = Mode::Story;
        engine.start_match();
        if let Some(match_state) = engine.match_state.as_mut() {
            match_state.lanes[0].cleared = true;
        }
        let mut inputs = InputSet::new();
        inputs.p1.update(0, 0.0, 0.0, 0.0);
        engine.step(&inputs);
        assert_eq!(engine.screen(), Screen::Result);
        inputs.p1.clear_edges();
        inputs.p1.update(button::A, 0.0, 0.0, 0.0);
        engine.step(&inputs);
        assert_eq!(engine.screen(), Screen::Title);
    }

    #[test]
    fn pausing_when_the_app_goes_to_the_background() {
        let mut engine = engine();
        engine.mode = Mode::Story;
        engine.start_match();
        engine.on_pause();
        assert_eq!(engine.screen(), Screen::Pause);
        let mut inputs = InputSet::new();
        inputs.p1.update(button::B, 0.0, 0.0, 0.0);
        engine.step(&inputs);
        assert_eq!(engine.screen(), Screen::Match);
    }

    #[test]
    fn every_sound_can_be_played() {
        let mut engine = engine();
        for sound in [
            Sound::Shot,
            Sound::ChargeRelease(1),
            Sound::ChargeRelease(4),
            Sound::Spirit,
            Sound::SpiritKill,
            Sound::EnemyKill,
            Sound::PlayerHit,
            Sound::PhaseAdvance,
            Sound::BossAppear,
            Sound::Clear,
            Sound::Lose,
            Sound::MenuMove,
            Sound::MenuConfirm,
            Sound::MenuBack,
            Sound::SentAttack,
        ] {
            engine.play(sound);
        }
        assert!(engine.audio().active_voices() > 0);
    }

    #[test]
    fn lane_inputs_round_trip_through_the_network_mask() {
        let input = LaneInput {
            shot: true,
            charge: true,
            focus: true,
            spirit: false,
            up: true,
            down: false,
            left: false,
            right: true,
        };
        assert_eq!(LaneInput::from_mask(input.to_mask()), input);
    }

    #[test]
    fn the_network_match_waits_for_a_peer_lane() {
        let mut engine = engine();
        engine.mode = Mode::Network;
        let mut match_state = Match::network(
            Role::Host,
            CharacterId::Reimu,
            CharacterId::Reimu.profile().cards[0],
            7,
            Rules::default(),
        );
        assert_eq!(match_state.lanes.len(), 1);
        assert!(!match_state.ensure_opponent_lane());
        // A handshake with a peer gives the opponent's pick, and the lane appears.
        match_state.receive_net(&encode(&Message::Hello {
            version: crate::PROTOCOL_VERSION,
            character: CharacterId::Youmu,
            card: 1,
            mode: 0,
        }));
        assert!(match_state.ensure_opponent_lane());
        assert_eq!(match_state.lanes.len(), 2);
        assert_eq!(match_state.lanes[1].player.character, CharacterId::Youmu);
    }

    #[test]
    fn the_card_index_of_a_character_is_the_one_picked() {
        let cards = CharacterId::Marisa.profile().cards;
        assert_eq!(card_index_of(CharacterId::Marisa, cards[0]), 0);
        assert_eq!(card_index_of(CharacterId::Marisa, cards[1]), 1);
    }

    #[test]
    fn a_lesson_in_training_rules_is_configurable() {
        let mut engine = engine();
        engine.rules = Rules {
            lives: 1,
            sent_strength: 0.0,
            difficulty: Difficulty::Lunatic,
        };
        engine.mode = Mode::Versus;
        engine.start_match();
        let mut match_state = engine.match_state.take().unwrap();
        let mut input = LaneInput {
            shot: true,
            ..LaneInput::idle()
        };
        for _ in 0..crate::world::CHARGE_L4 + 2 {
            match_state.step(&input);
        }
        input.shot = false;
        match_state.step(&input);
        assert_eq!(
            match_state.lanes[1].incoming_count(),
            0,
            "sent strength 0 must disable attack traffic"
        );
    }

    #[test]
    fn routing_carries_every_attack_kind_across() {
        let mut match_state = Match::against_cpu(
            CharacterId::Reimu,
            CharacterId::Reimu.profile().cards[0],
            CharacterId::Marisa,
            CharacterId::Marisa.profile().cards[0],
            5,
            Rules::default(),
        );
        match_state.route_events(
            0,
            &[
                LaneEvent::SendAttack {
                    level: 4,
                    count: 6,
                    damage: 100,
                },
                LaneEvent::SendEx { damage: 90 },
                LaneEvent::SendBonus { damage: 40 },
                LaneEvent::SendBomb { damage: 60 },
            ],
        );
        assert_eq!(match_state.lanes[1].incoming_count(), 4);
        assert!(match_state
            .sounds
            .iter()
            .filter(|sound| **sound == Sound::SentAttack)
            .count()
            >= 4);
    }

    #[test]
    fn an_incoming_volley_really_reaches_the_other_lane() {
        let mut match_state = Match::against_cpu(
            CharacterId::Reimu,
            CharacterId::Reimu.profile().cards[0],
            CharacterId::Marisa,
            CharacterId::Marisa.profile().cards[0],
            5,
            Rules::default(),
        );
        match_state.lanes[1].receive_attack(PendingKindPublic::Volley, 4, 50);
        for _ in 0..90 {
            match_state.step(&LaneInput::idle());
        }
        assert!(match_state.lanes[1].bullets.iter().any(|bullet| bullet.sent));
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
    fn settings_survive_a_shutdown_and_reload() {
        let dir = std::env::temp_dir().join(format!("tha19-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let paths = EnginePaths::from_internal_storage(&dir, "tha19");
        paths.ensure_save_dir().unwrap();
        {
            let mut engine = Engine::new(Some(&paths), 1);
            engine.character_cursor = 6;
            engine.card_cursor = 1;
            engine.rules.lives = 5;
            engine.shutdown();
        }
        let reloaded = Engine::new(Some(&paths), 1);
        assert_eq!(reloaded.character_cursor, 6);
        assert_eq!(reloaded.card_cursor, 1);
        assert_eq!(reloaded.rules.lives, 5);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn an_engine_without_paths_writes_nothing() {
        let mut engine = engine();
        engine.shutdown();
        assert!(engine.config.is_none());
    }

    #[test]
    fn a_lobby_without_an_address_explains_itself() {
        let mut engine = engine();
        engine.mode = Mode::Network;
        engine.start_lobby();
        assert_eq!(engine.screen(), Screen::Lobby);
        match &engine.lobby {
            Some(Lobby::Failed(message)) => assert!(message.contains("network address")),
            _ => panic!("expected a failed lobby without an address"),
        }
    }

    #[test]
    fn a_lobby_can_be_left_with_cancel() {
        let mut engine = engine();
        engine.mode = Mode::Network;
        engine.start_lobby();
        let mut menu = MenuFrame::default();
        menu.cancel = true;
        engine.step_lobby(&menu);
        assert_eq!(engine.screen(), Screen::ModeSelect);
        assert!(engine.lobby.is_none());
    }

    #[test]
    fn the_renderer_copies_its_buffer_into_the_host_canvas() {
        let mut engine = engine();
        let mut canvas = Canvas::new(CANVAS_WIDTH, CANVAS_HEIGHT);
        engine.render(&mut canvas);
        let blank = Canvas::new(CANVAS_WIDTH, CANVAS_HEIGHT);
        assert_ne!(canvas.pixels(), blank.pixels());
    }
}
