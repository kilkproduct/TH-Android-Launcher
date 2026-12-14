//! Independent Rust engine for *Touhou 19 — Unfinished Dream of All Living Ghost*.
//!
//! This is a competitive versus danmaku game. Two players each clear a field of
//! enemies; the attacks one player charges up are sent across to the other, and the
//! winner is whoever finishes their phase progression first or outlasts the other.
//!
//! The engine is written from the documented mechanics (see `docs/engines/TH19.md`),
//! not from the original executable: no game data is read, every sprite is drawn from
//! primitives and every sound is synthesised. It also includes the launcher's own
//! launcher-to-launcher multiplayer, which is documented in `docs/engines/TH19_PROTOCOL.md`
//! and is deliberately **not** compatible with the original game's protocol.

#![deny(clippy::float_cmp)]

pub mod ai;
pub mod characters;
pub mod android;
pub mod game;
pub mod hud;
pub mod render;
pub mod net;
pub mod ui;
pub mod world;

pub use characters::{AbilityCard, CharacterId};
pub use game::{Engine, Mode};
pub use world::Lane;

/// Save-directory name, matching the launcher's `saves/<id>` convention.
pub const ENGINE_ID: &str = "tha19";
/// Title shown in the Android recent-apps card.
pub const WINDOW_TITLE: &str = "Touhou 19 - Unfinished Dream of All Living Ghost";
/// Version of this engine.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");
/// Version of the multiplayer protocol this build speaks.
pub const PROTOCOL_VERSION: u16 = 1;
