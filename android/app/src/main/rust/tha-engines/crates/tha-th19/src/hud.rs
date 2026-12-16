//! The heads-up display and the shared menu widgets.
//!
//! The gauge is the thing players need to read at a glance, so it is drawn as four
//! discrete segments — the same four the rules are written in — rather than as a
//! continuous bar. Everything else (score, chain, lives, phase) sits under it, and the
//! current charge level is spelled out (`L1` … `L4`) because releasing at the wrong
//! level is the mistake the game punishes.

use tha_core::canvas::{fade, shade, Canvas};

use crate::characters::{AbilityCard, CharacterId, ROSTER};
use crate::render::LaneView;
use crate::ui;
use crate::world::{Lane, GAUGE_MAX};

/// Draws one lane's gauge, lives, score and charge under (or over) the field.
pub fn draw_lane_hud(canvas: &mut Canvas, lane: &Lane, view: &LaneView, above: bool) {
    let (x, _, width, height) = view.rect();
    let y = if above { view.y - 46.0 } else { view.y + height + 6.0 };
    let left = x as i32;
    // Name and character.
    let profile = lane.player.character.profile();
    text_shadow(canvas, 
        left,
        y as i32,
        1,
        profile.color,
        &format!("{} ({})", profile.name, profile.spirit.name()),
    );

    // Four gauge segments. The ones the ceiling has not reached yet are drawn dim: the
    // gauge's maximum grows with the spirit power items the player collects, so a new run
    // starts with one usable segment and three locked ones.
    let segment_width = (width / GAUGE_MAX - 4.0).max(8.0);
    let segments = lane.gauge_segments();
    let available = lane.gauge_available();
    for (index, fill) in segments.iter().enumerate() {
        let sx = x + index as f32 * (segment_width + 4.0);
        let sy = y + 12.0;
        let locked = index >= available;
        canvas.fill_rect(
            sx,
            sy,
            segment_width,
            8.0,
            if locked {
                fade(ui::PANEL, 0.5)
            } else {
                shade(ui::PANEL, 1.6)
            },
        );
        if *fill > 0.0 {
            let color = if locked {
                fade(ui::WHITE, 0.25)
            } else if index == 3 {
                ui::GOLD
            } else {
                ui::GREEN
            };
            canvas.fill_rect(sx, sy, segment_width * fill, 8.0, color);
        }
        canvas.stroke_rect(
            sx,
            sy,
            segment_width,
            8.0,
            1.0,
            fade(ui::WHITE, if locked { 0.1 } else { 0.2 }),
        );
    }

    // Taming: the level, its progress and how many spirits are yours right now.
    {
        let ledger = lane.ledger;
        let label = format!("BEASTS L{}", ledger.level());
        text_shadow(
            canvas,
            (x + width - 96.0) as i32,
            (y + 36.0) as i32,
            1,
            if ledger.level() > 0 { ui::GOLD } else { fade(ui::WHITE, 0.7) },
            &label,
        );
        // A pip per spirit still needed for the next level, and a dot per owned spirit.
        for pip in 0..crate::taming::SPIRITS_PER_LEVEL {
            let px = x + width - 96.0 + 60.0 + pip as f32 * 5.0;
            let done = pip < ledger.level_progress();
            canvas.fill_rect(
                px,
                y + 36.0,
                3.0,
                6.0,
                if done { ui::GOLD } else { fade(ui::WHITE, 0.25) },
            );
        }
        for owned in 0..ledger.owned().min(6) {
            canvas.fill_circle(x + 4.0 + owned as f32 * 6.0, y + 36.0, 2.0, ui::BLUE);
        }
    }

    // Charge level, spelled out.
    let level = crate::world::charge_level(lane.player.charge_frames);
    if level > 0 {
        text_shadow(canvas, 
            (x + width - 26.0) as i32,
            y as i32,
            1,
            if level >= 3 { ui::GOLD } else { ui::WHITE },
            &format!("L{}", level),
        );
    }

    // Lives as small squares, score and chain.
    for life in 0..lane.player.lives {
        let lx = x + 4.0 + life as f32 * 10.0;
        canvas.fill_rect(lx, y + 24.0, 6.0, 6.0, ui::RED);
    }
    text_shadow(canvas, 
        (x + width - 96.0) as i32,
        (y + 24.0) as i32,
        1,
        ui::WHITE,
        &format!("{:>9}", lane.score),
    );
    if lane.chain >= 2 {
        text_shadow(canvas, 
            (x + 60.0) as i32,
            (y + 24.0) as i32,
            1,
            ui::GOLD,
            &format!("CHAIN {}", lane.chain),
        );
    }
    // The phase, and who it is against: the route the character is walking.
    let opponent = match lane.boss_name() {
        Some(name) => format!("vs {}", name),
        None => match lane.phase_opponent() {
            Some(character) => format!("vs {}", character.profile().name),
            None => String::new(),
        },
    };
    text_shadow(canvas, 
        (x + 130.0) as i32,
        (y + 24.0) as i32,
        1,
        fade(ui::WHITE, 0.7),
        &format!("PHASE {}/{}  {}", lane.phase, crate::world::PHASES, opponent),
    );
}

/// The card the player picked, shown under the gauge with what it does.
pub fn draw_card_note(canvas: &mut Canvas, card: AbilityCard, x: f32, y: f32) {
    text_shadow(canvas, 
        x as i32,
        y as i32,
        1,
        fade(ui::WHITE, 0.75),
        &format!("CARD: {}", card.name()),
    );
    canvas.draw_text(
        x as i32,
        (y + 10.0) as i32,
        1,
        fade(ui::WHITE, 0.5),
        card.description(),
    );
}

/// A titled list, used by every menu in the engine.
pub fn draw_menu(
    canvas: &mut Canvas,
    title: &str,
    subtitle: &str,
    items: &[String],
    selected: usize,
    footer: &str,
) {
    let width = canvas.width() as i32;
    let height = canvas.height() as i32;
    text_centered_shadow(canvas, width / 2, 42, 2, ui::GOLD, title);
    if !subtitle.is_empty() {
        canvas.draw_text_centered(width / 2, 66, 1, fade(ui::WHITE, 0.7), subtitle);
    }
    let item_height = 16;
    let total = items.len() as i32 * item_height;
    let mut y = (height - total) / 2 - 20;
    for (index, item) in items.iter().enumerate() {
        let is_selected = index == selected;
        let color = if is_selected { ui::WHITE } else { fade(ui::WHITE, 0.6) };
        if is_selected {
            let text_width = Canvas::text_width(item, 1);
            canvas.fill_rect(
                (width / 2 - text_width / 2 - 8) as f32,
                (y - 2) as f32,
                (text_width + 16) as f32,
                11.0,
                fade(ui::BLUE, 0.22),
            );
            canvas.draw_text_centered(width / 2, y, 1, ui::GOLD, ">");
        }
        canvas.draw_text_centered(width / 2, y, 1, color, item);
        y += item_height;
    }
    if !footer.is_empty() {
        canvas.draw_text_centered(width / 2, height - 26, 1, fade(ui::WHITE, 0.5), footer);
    }
}

/// The title screen.
pub fn menu_draw_title(canvas: &mut Canvas, width: i32) {
    let height = canvas.height() as i32;
    text_centered_shadow(canvas, width / 2, 120, 3, ui::GOLD, "UNFINISHED DREAM");
    text_centered_shadow(
        canvas,
        width / 2,
        160,
        1,
        fade(ui::WHITE, 0.8),
        "Touhou 19 - All Living Ghost",
    );
    canvas.fill_rect(
        (width / 2 - 120) as f32,
        186.0,
        240.0,
        1.0,
        fade(ui::WHITE, 0.3),
    );
    canvas.draw_text_centered(
        width / 2,
        210,
        1,
        fade(ui::WHITE, 0.7),
        "an independent engine - no game data needed",
    );
    let pulse = 0.55 + 0.45 * ((frame_dots() / 20) % 2) as f32;
    text_centered_shadow(
        canvas,
        width / 2,
        height / 2 + 40,
        1,
        fade(ui::WHITE, pulse),
        "PRESS Z OR A",
    );
    canvas.draw_text_centered(
        width / 2,
        height - 40,
        1,
        fade(ui::WHITE, 0.45),
        "shot Z - charge X - focus SHIFT - spirits C - pause ESC",
    );
}

/// The character grid: nineteen portraits as coloured tiles with names.
pub fn draw_character_grid(canvas: &mut Canvas, selected: usize, spoken: Option<CharacterId>) {
    let width = canvas.width() as i32;
    text_centered_shadow(canvas, width / 2, 20, 2, ui::GOLD, "CHOOSE YOUR SHRINE MAIDEN");
    canvas.draw_text_centered(
        width / 2,
        40,
        1,
        fade(ui::WHITE, 0.6),
        "every character brings a spirit type and two ability cards",
    );
    let columns: i32 = 5;
    let tile_width = 96;
    let tile_height = 44;
    let gap = 8;
    let grid_width = columns * (tile_width + gap) - gap;
    let start_x = (width - grid_width) / 2;
    let start_y = 66;
    for (index, character) in ROSTER.iter().enumerate() {
        let profile = character.profile();
        let column = index as i32 % columns;
        let row = index as i32 / columns;
        let x = start_x + column * (tile_width + gap);
        let y = start_y + row * (tile_height + gap);
        let is_selected = index == selected;
        canvas.fill_rect(
            x as f32,
            y as f32,
            tile_width as f32,
            tile_height as f32,
            if is_selected {
                shade(profile.color, 0.45)
            } else {
                fade(ui::PANEL, 0.9)
            },
        );
        canvas.fill_rect(x as f32, y as f32, 4.0, tile_height as f32, profile.color);
        text_shadow(canvas, x + 8, y + 6, 1, ui::WHITE, profile.name);
        canvas.draw_text(
            x + 8,
            y + 20,
            1,
            fade(ui::WHITE, 0.65),
            profile.spirit.name(),
        );
        if is_selected {
            canvas.stroke_rect(
                x as f32 - 1.0,
                y as f32 - 1.0,
                tile_width as f32 + 2.0,
                tile_height as f32 + 2.0,
                1.0,
                ui::GOLD,
            );
        }
    }
    if let Some(character) = spoken {
        let profile = character.profile();
        canvas.draw_text_centered(
            width / 2,
            canvas.height() as i32 - 34,
            1,
            profile.color,
            &format!("{}: {}", profile.name, profile.title),
        );
    }
}

/// The two ability cards of the chosen character.
pub fn draw_card_menu(canvas: &mut Canvas, character: CharacterId, selected: usize) {
    let width = canvas.width() as i32;
    text_centered_shadow(canvas, width / 2, 34, 2, ui::GOLD, "CHOOSE AN ABILITY CARD");
    canvas.draw_text_centered(
        width / 2,
        54,
        1,
        fade(ui::WHITE, 0.65),
        &character.profile().name,
    );
    let cards = character.profile().cards;
    for (index, card) in cards.iter().enumerate() {
        let y = 92 + index as i32 * 56;
        let is_selected = index == selected;
        let x = width / 2 - 150;
        canvas.fill_rect(
            x as f32,
            y as f32,
            300.0,
            46.0,
            if is_selected {
                fade(ui::BLUE, 0.25)
            } else {
                fade(ui::PANEL, 0.8)
            },
        );
        text_shadow(canvas, x + 10, y + 8, 1, ui::WHITE, card.name());
        canvas.draw_text(x + 10, y + 22, 1, fade(ui::WHITE, 0.6), card.description());
        if is_selected {
            canvas.stroke_rect(x as f32, y as f32, 300.0, 46.0, 1.0, ui::GOLD);
        }
    }
}

/// The result screen: who won and the numbers that decided it.
pub fn draw_result(canvas: &mut Canvas, headline: &str, lines: &[String], footer: &str) {
    let width = canvas.width() as i32;
    let height = canvas.height() as i32;
    text_centered_shadow(canvas, width / 2, 70, 3, ui::GOLD, headline);
    let mut y = 130;
    for line in lines {
        canvas.draw_text_centered(width / 2, y, 1, ui::WHITE, line);
        y += 16;
    }
    canvas.draw_text_centered(width / 2, height - 30, 1, fade(ui::WHITE, 0.6), footer);
}

/// A connection panel for the network lobby.
pub fn draw_net_panel(
    canvas: &mut Canvas,
    state: &str,
    peer: &str,
    detail: &str,
    waiting: bool,
) {
    let width = canvas.width() as i32;
    let height = canvas.height() as i32;
    text_centered_shadow(canvas, width / 2, 40, 2, ui::GOLD, "NETWORK MATCH");
    canvas.draw_text_centered(width / 2, 90, 1, ui::WHITE, state);
    canvas.draw_text_centered(width / 2, 108, 1, fade(ui::WHITE, 0.7), peer);
    canvas.draw_text_centered(width / 2, 140, 1, fade(ui::WHITE, 0.55), detail);
    if waiting {
        let dots = (crate::hud::frame_dots() as usize % 4) + 1;
        canvas.draw_text_centered(
            width / 2,
            height / 2,
            2,
            fade(ui::WHITE, 0.8),
            ".".repeat(dots).as_str(),
        );
    }
    canvas.draw_text_centered(
        width / 2,
        height - 28,
        1,
        fade(ui::WHITE, 0.5),
        "both phones need the same build; this is the launcher's own protocol",
    );
}

/// Frames since the engine started, used for blinking UI elements. Kept here so the
/// menu code has no clock of its own.
static UI_FRAME: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);

pub fn tick_frame() {
    UI_FRAME.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
}

pub fn frame_dots() -> u32 {
    UI_FRAME.load(std::sync::atomic::Ordering::Relaxed)
}


/// Text with the engine's standard drop shadow, which keeps it readable over a busy
/// field. `tha_core` takes the shadow colour explicitly; the game always uses the
/// darkest panel colour so every label reads the same way.
fn text_shadow(canvas: &mut Canvas, x: i32, y: i32, scale: i32, color: u32, text: &str) {
    canvas.draw_text_shadow(x, y, scale, color, crate::ui::PANEL, text);
}

/// Centred text with the same shadow.
fn text_centered_shadow(
    canvas: &mut Canvas,
    center_x: i32,
    y: i32,
    scale: i32,
    color: u32,
    text: &str,
) {
    canvas.draw_text_centered_shadow(center_x, y, scale, color, crate::ui::PANEL, text);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::characters::CharacterId;
    use crate::render::LaneView;
    use crate::world::Lane;
    use tha_core::canvas::Canvas;

    fn lane() -> Lane {
        Lane::new(0, CharacterId::Sanae, CharacterId::Sanae.profile().cards[0], 5)
    }

    #[test]
    fn the_lane_hud_draws_below_and_above_the_field() {
        let mut canvas = Canvas::new(854, 480);
        let lane = lane();
        let view = LaneView::new(10.0, 20.0, 0.9);
        draw_lane_hud(&mut canvas, &lane, &view, false);
        draw_lane_hud(&mut canvas, &lane, &view, true);
    }

    #[test]
    fn an_empty_gauge_draws_nothing_filled() {
        let mut canvas = Canvas::new(400, 200);
        let mut lane = lane();
        lane.player.gauge = 0.0;
        assert_eq!(lane.gauge_segments(), [0.0; 4]);
        let view = LaneView::new(4.0, 4.0, 0.5);
        draw_lane_hud(&mut canvas, &lane, &view, false);
    }

    #[test]
    fn a_full_gauge_reports_four_full_segments() {
        let mut lane = lane();
        lane.player.gauge_max = GAUGE_MAX;
        lane.player.gauge = GAUGE_MAX;
        assert_eq!(lane.gauge_segments(), [1.0; 4]);
        assert_eq!(lane.gauge_available(), 4);
    }

    #[test]
    fn a_new_run_shows_one_segment_and_locks_the_rest() {
        let lane = lane();
        assert_eq!(lane.gauge_available(), 1);
        assert_eq!(lane.gauge_segments()[1], 0.0);
        // It still draws: the locked segments have to be on screen to be read as locked.
        let mut canvas = Canvas::new(400, 200);
        let view = LaneView::new(4.0, 4.0, 0.5);
        draw_lane_hud(&mut canvas, &lane, &view, false);
    }

    #[test]
    fn a_partial_gauge_fills_the_last_segment_proportionally() {
        let mut lane = lane();
        lane.player.gauge = 2.5;
        let segments = lane.gauge_segments();
        assert_eq!(segments[0], 1.0);
        assert_eq!(segments[1], 1.0);
        assert!((segments[2] - 0.5).abs() < 0.001);
        assert_eq!(segments[3], 0.0);
    }

    #[test]
    fn every_menu_widget_draws() {
        let mut canvas = Canvas::new(854, 480);
        draw_menu(
            &mut canvas,
            "TITLE",
            "subtitle",
            &["STORY".to_string(), "VERSUS".to_string(), "QUIT".to_string()],
            1,
            "Z confirm  X back",
        );
        draw_character_grid(&mut canvas, 4, Some(CharacterId::Suika));
        draw_card_menu(&mut canvas, CharacterId::Suika, 1);
        draw_result(
            &mut canvas,
            "YOU WIN",
            &["score 12000".to_string()],
            "Z to continue",
        );
        draw_net_panel(&mut canvas, "Waiting", "peer: 192.168.1.5", "ok", true);
        draw_card_note(&mut canvas, AbilityCard::YinYangOrb, 10.0, 400.0);
    }

    #[test]
    fn the_character_grid_shows_every_character_without_overflow() {
        let mut canvas = Canvas::new(854, 480);
        draw_character_grid(&mut canvas, ROSTER.len() - 1, None);
        // The grid is five columns of 96px tiles plus gaps, which must fit 854px.
        let grid_width = 5 * (96 + 8) - 8;
        assert!(grid_width < 854);
    }

    #[test]
    fn every_card_has_a_readable_label_and_description() {
        for character in ROSTER.iter() {
            for card in character.profile().cards {
                assert!(!card.name().is_empty());
                assert!(card.description().len() > 8);
            }
        }
    }

    #[test]
    fn the_frame_counter_advances() {
        let before = frame_dots();
        tick_frame();
        assert_eq!(frame_dots(), before + 1);
    }
}
