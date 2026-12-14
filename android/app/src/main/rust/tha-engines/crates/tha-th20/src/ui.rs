//! Colours shared by the field, the HUD and the menus.

use tha_core::canvas::rgb;

pub const WHITE: u32 = rgb(242, 240, 250);
pub const RED: u32 = rgb(240, 96, 96);
pub const GREEN: u32 = rgb(120, 230, 140);
pub const BLUE: u32 = rgb(120, 175, 255);
pub const GOLD: u32 = rgb(255, 214, 130);
/// Wave enemies.
pub const ENEMY: u32 = rgb(230, 150, 110);
/// Their bullets.
pub const ENEMY_SHOT: u32 = rgb(240, 130, 190);
/// Bosses.
pub const BOSS: u32 = rgb(250, 110, 160);
/// Sky gradient.
pub const SKY_TOP: u32 = rgb(14, 16, 30);
pub const SKY_BOTTOM: u32 = rgb(38, 30, 52);
/// Panels and bars.
pub const PANEL: u32 = rgb(18, 18, 28);
pub const GAUGE: u32 = rgb(130, 220, 255);
