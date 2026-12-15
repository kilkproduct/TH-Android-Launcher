//! Independent Rust engine for *Touhou 07.5 — Immaterial and Missing Power*.
//!
//! The engine is a 2D fighting game: two characters on a single plane, four attack
//! buttons, a spirit gauge that pays for offence and defence, throwable projectiles
//! that can be grazed, guard positions that matter, one spell-card declaration per
//! round and two bombs per round.
//!
//! Module map:
//!
//! | module | contents |
//! |---|---|
//! | [`characters`] | the eleven-character roster, per-character stats, specials and spell cards |
//! | [`moves`] | every attack's frame data, hitbox, guard kind and cancel routes |
//! | [`command`] | numpad motion recognition, double taps, button priority |
//! | [`combat`] | fighters, states, hit resolution, spirit, rounds, projectiles, items |
//! | [`ai`] | the CPU opponent: reaction delays, guarding, projectiles, spells |
//! | [`render`] | play-field drawing from primitives, stages, effects, hitbox debug |
//! | [`hud`] | health with recoverable damage, spirit, Sign Power, bombs, banners |
//! | [`game`] | modes, menus, the fight loop and the [`tha_core::Game`] contract |
//! | [`android`] | the `SDL_main` entry point the app's SDL2 Java glue calls |
//!
//! Two constraints shape the code:
//!
//! * no original game data is read, shipped or derived from. Characters are drawn from
//!   primitives, sound and music are synthesised, and the frame data is this engine's
//!   own tuning (documented in `docs/engines/TH075.md`);
//! * no crates outside `std`, so the build never depends on crates.io and the licence
//!   inventory stays at the Rust standard library plus the app's existing SDL2.

#![deny(clippy::float_cmp)]
#![allow(clippy::needless_range_loop)]

pub mod ai;
pub mod android;
pub mod characters;
pub mod combat;
pub mod command;
pub mod game;
pub mod hud;
pub mod moves;
pub mod render;

pub use characters::CharacterId;
pub use combat::{Battle, Difficulty};
pub use game::{Engine, Mode, Screen};

/// Save-directory name, matching the launcher's `saves/<id>` convention.
pub const ENGINE_ID: &str = "tha075";

/// The launcher's directory name for the *original* game this engine serves.
///
/// The importer writes `<filesDir>/games/th075`, `th19` and `th20`, so that is where the
/// game data is. The save directory stays [[`ENGINE_ID`]] — the engine's own files are
/// this engine's, not the game's.
pub const GAME_ID: &str = "th075";
/// Title shown in the Android recent-apps card.
pub const WINDOW_TITLE: &str = "Touhou 07.5 - Immaterial and Missing Power";
/// Version of this engine, reported in the log and on the title screen.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");
