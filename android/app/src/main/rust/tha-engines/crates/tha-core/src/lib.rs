//! Shared infrastructure for the launcher's independent Rust engines.
//!
//! The three engines (`tha-th075`, `tha-th19`, `tha-th20`) are separate games with
//! separate rule sets; what they share is the plumbing every 2D game needs and
//! nothing about how they play:
//!
//! * [`math`] — vectors, rectangles, collision helpers.
//! * [`rng`] — the deterministic generator every engine seeds from its save file,
//!   so a replay of the same inputs produces the same run.
//! * [`input`] — button bit flags, per-frame press/release edges, keyboard maps.
//! * [`canvas`] — a software RGBA framebuffer with the primitives the engines draw
//!   with, plus a built-in 5x7 font so no font file is needed at runtime.
//! * [`audio`] — a small PCM synthesiser (voices, chips, a step sequencer) that
//!   produces the engines' sound effects and music from code.
//! * [`config`] / [`save`] — atomically written INI and checksummed save files.
//! * [`time`] — fixed-step frame clock.
//! * [`error`] / [`log_file`] — bounded, file-backed diagnostics.
//!
//! Design rules that keep this crate reviewable: plain data types, no traits with
//! more than one implementation, no global mutable state, and no allocation inside
//! per-frame drawing loops.

#![deny(clippy::float_cmp)]
#![allow(clippy::needless_range_loop)]

pub mod audio;
pub mod canvas;
pub mod config;
pub mod error;
pub mod font;
pub mod game;
pub mod input;
pub mod log_file;
pub mod math;
pub mod rng;
pub mod save;
pub mod time;

pub use canvas::Canvas;
pub use config::Config;
pub use error::{EngineError, Result};
pub use game::{EnginePaths, Game, StepResult};
pub use input::InputState;
pub use math::Vec2;
pub use rng::Rng;

/// One logical frame in all three engines. TH07.5 and TH19 run a 60 Hz
/// simulation; TH20 also runs at 60 Hz, matching the original titles' fixed
/// timestep rather than the display refresh rate.
pub const FRAME_HZ: u32 = 60;

/// Seconds per simulation frame.
pub const FRAME_DT: f32 = 1.0 / 60.0;

/// Milliseconds per simulation frame.
pub const FRAME_MS: f64 = 1000.0 / 60.0;

/// Clamp helper kept here so all engines clamp identically.
pub fn clamp(value: f32, min: f32, max: f32) -> f32 {
    if value < min {
        min
    } else if value > max {
        max
    } else {
        value
    }
}

/// Linear interpolation.
pub fn lerp(a: f32, b: f32, t: f32) -> f32 {
    a + (b - a) * t
}

/// Approaches `current` towards `target` by at most `max_delta`.
pub fn approach(current: f32, target: f32, max_delta: f32) -> f32 {
    if current < target {
        let next = current + max_delta;
        if next > target {
            target
        } else {
            next
        }
    } else {
        let next = current - max_delta;
        if next < target {
            target
        } else {
            next
        }
    }
}
