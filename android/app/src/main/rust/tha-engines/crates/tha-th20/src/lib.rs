//! Independent Rust engine for *Touhou 20 — Stone God Resurrection*.
//!
//! A six-stage vertical danmaku game. Before a run the player picks one of four shot
//! modes and two of the eight anomaly stones; the mode can be changed mid-stage, and
//! grazing fills a gauge that pays for a screen-clearing stone burst.
//!
//! The engine is written from the documented shape of the game (see
//! `docs/engines/TH20.md`) — six stages, four shot modes, eight stones — and not from
//! the original executable: no game data is read, every graphic is a primitive and
//! every sound is synthesised.

#![deny(clippy::float_cmp)]

pub mod android;
pub mod game;
pub mod hud;
pub mod render;
pub mod stage;
pub mod stones;
pub mod ui;
pub mod world;

pub use game::Engine;
pub use stones::{AnomalyStone, Kit, ShotMode};
pub use world::Run;

/// Save-directory name, matching the launcher's `saves/<id>` convention.
pub const ENGINE_ID: &str = "tha20";
/// Title shown in the Android recent-apps card.
pub const WINDOW_TITLE: &str = "Touhou 20 - Stone God Resurrection";
/// Version of this engine.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");
