//! Colours shared by the field, the HUD and the menus.
//!
//! Kept in one place so the three spirit types keep their documented identity
//! (wolf red, otter green, eagle blue) everywhere they appear, and so a colourblind
//! palette can be swapped in later without touching drawing code.

use tha_core::canvas::rgb;

pub const WHITE: u32 = rgb(240, 240, 248);
pub const RED: u32 = rgb(240, 96, 96);
pub const GREEN: u32 = rgb(110, 230, 130);
pub const BLUE: u32 = rgb(110, 170, 255);
pub const GOLD: u32 = rgb(255, 214, 120);
/// Ordinary stage enemies.
pub const ENEMY: u32 = rgb(232, 160, 96);
/// Phase bosses.
pub const BOSS: u32 = rgb(236, 96, 150);
/// Bullets the other player sent.
pub const SENT: u32 = rgb(200, 130, 255);
/// EX attacks.
pub const EX: u32 = rgb(255, 140, 220);
/// Bomb bursts.
pub const BOMB: u32 = rgb(150, 255, 220);
/// Background gradient of a lane.
pub const SKY_TOP: u32 = rgb(16, 12, 32);
pub const SKY_BOTTOM: u32 = rgb(44, 22, 58);
/// The panel between the two lanes.
pub const PANEL: u32 = rgb(20, 18, 30);
