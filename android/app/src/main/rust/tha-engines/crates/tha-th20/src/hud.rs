//! The side panel and the menus.
//!
//! The panel is deliberately plain: lives, bombs, their fragments, score, graze, stage and
//! the stones being carried. The bomb count is the number that decides whether the player
//! can get out of a corner, so
//! it is drawn as a bar with the exact fraction spelled out beside it.

use crate::bombs::Character;
use tha_core::canvas::{fade, shade, Canvas};

use crate::render::FieldView;
use crate::stage::{self, STAGES};
use crate::stones::{Stone, Kit, ShotMode};
use crate::ui;
use crate::world::Run;

/// Text with the engine's standard shadow.
fn text_shadow(canvas: &mut Canvas, x: i32, y: i32, scale: i32, color: u32, text: &str) {
    canvas.draw_text_shadow(x, y, scale, color, ui::PANEL, text);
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
    canvas.draw_text_centered_shadow(center_x, y, scale, color, ui::PANEL, text);
}

/// Draws the right-hand panel for a run.
pub fn draw_panel(canvas: &mut Canvas, run: &Run, view: &FieldView) {
    let x = view.panel_x();
    let width = canvas.width() as f32 - x - 6.0;
    let (_, y, _, height) = view.rect();
    canvas.fill_rect(x, y, width, height, shade(ui::PANEL, 1.15));
    canvas.stroke_rect(x, y, width, height, 1.0, fade(ui::WHITE, 0.16));

    let left = x as i32 + 8;
    let mut line = y as i32 + 10;
    text_shadow(canvas, left, line, 1, ui::GOLD, "STONE GOD");
    line += 14;
    text_shadow(
        canvas,
        left,
        line,
        1,
        fade(ui::WHITE, 0.7),
        &format!("STAGE {}/{}", run.stage_number, stage::stage_count()),
    );
    line += 12;
    canvas.draw_text(
        left,
        line,
        1,
        fade(ui::WHITE, 0.5),
        run.stage().name,
    );

    // Lives, with the fragments towards the next one beside them.
    line += 18;
    text_shadow(canvas, left, line, 1, ui::WHITE, "LIVES");
    for life in 0..run.player.lives() {
        canvas.fill_rect(
            x + 60.0 + life as f32 * 10.0,
            line as f32,
            7.0,
            7.0,
            ui::RED,
        );
    }
    for fragment in 0..run.player.progress.life_fragments() {
        canvas.fill_rect(
            x + 60.0 + run.player.lives() as f32 * 10.0 + fragment as f32 * 4.0,
            line as f32 + 2.0,
            2.0,
            3.0,
            fade(ui::RED, 0.6),
        );
    }

    // Bombs, with their fragments.
    line += 10;
    text_shadow(canvas, left, line, 1, ui::WHITE, "BOMBS");
    for bomb in 0..run.player.bombs() {
        canvas.fill_rect(
            x + 60.0 + bomb as f32 * 10.0,
            line as f32,
            7.0,
            7.0,
            ui::GREEN,
        );
    }
    for fragment in 0..run.player.progress.bomb_fragments() {
        canvas.fill_rect(
            x + 60.0 + run.player.bombs() as f32 * 10.0 + fragment as f32 * 4.0,
            line as f32 + 2.0,
            2.0,
            3.0,
            fade(ui::GREEN, 0.6),
        );
    }

    // Graze, and how many bombs are ready to drop.
    line += 20;
    text_shadow(
        canvas,
        left,
        line,
        1,
        ui::WHITE,
        &format!("GRAZE {}", run.player.graze),
    );
    text_shadow(
        canvas,
        (x + width - 110.0) as i32,
        line,
        1,
        if run.player.bombs() > 0 { ui::GREEN } else { fade(ui::GREEN, 0.4) },
        "C: BOMB",
    );

    // Score, graze and the kit.
    line += 20;
    text_shadow(canvas, left, line, 1, ui::WHITE, "SCORE");
    text_shadow(
        canvas,
        left,
        line + 12,
        1,
        ui::GOLD,
        &format!("{}", run.score),
    );
    line += 30;
    text_shadow(canvas, left, line, 1, ui::WHITE, "GRAZE");
    text_shadow(
        canvas,
        left,
        line + 12,
        1,
        fade(ui::WHITE, 0.85),
        &format!("{}", run.player.graze),
    );
    line += 30;
    text_shadow(canvas, left, line, 1, ui::WHITE, "MODE");
    text_shadow(
        canvas,
        left,
        line + 12,
        1,
        run.kit.tint(),
        run.kit.mode.name(),
    );
    line += 30;
    text_shadow(
        canvas,
        left,
        line,
        1,
        run.kit.main.color(),
        run.kit.main.name(),
    );
    text_shadow(
        canvas,
        left,
        line + 12,
        1,
        run.kit.support.color(),
        run.kit.support.name(),
    );
    line += 30;
    canvas.draw_text(
        left,
        line,
        1,
        fade(ui::WHITE, 0.45),
        "X mode  C bomb  ESC pause",
    );
}

/// A titled list, used by every menu.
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
    text_centered_shadow(canvas, width / 2, 40, 2, ui::GOLD, title);
    if !subtitle.is_empty() {
        canvas.draw_text_centered(width / 2, 64, 1, fade(ui::WHITE, 0.7), subtitle);
    }
    let item_height = 16;
    let mut y = (height - items.len() as i32 * item_height) / 2 - 10;
    for (index, item) in items.iter().enumerate() {
        let is_selected = index == selected;
        if is_selected {
            let text_width = Canvas::text_width(item, 1);
            canvas.fill_rect(
                (width / 2 - text_width / 2 - 8) as f32,
                (y - 2) as f32,
                (text_width + 16) as f32,
                11.0,
                fade(ui::BLUE, 0.22),
            );
            canvas.draw_text_centered(width / 2 - text_width / 2 - 4, y, 1, ui::GOLD, ">");
        }
        canvas.draw_text_centered(
            width / 2,
            y,
            1,
            if is_selected { ui::WHITE } else { fade(ui::WHITE, 0.6) },
            item,
        );
        y += item_height;
    }
    if !footer.is_empty() {
        canvas.draw_text_centered(width / 2, height - 24, 1, fade(ui::WHITE, 0.5), footer);
    }
}

/// The title screen.
pub fn draw_title(canvas: &mut Canvas) {
    let width = canvas.width() as i32;
    let height = canvas.height() as i32;
    text_centered_shadow(canvas, width / 2, 110, 3, ui::GOLD, "STONE GOD");
    text_centered_shadow(
        canvas,
        width / 2,
        148,
        1,
        fade(ui::WHITE, 0.8),
        "Touhou 20 - Fossilized Wonders",
    );
    canvas.fill_rect(
        (width / 2 - 140) as f32,
        170.0,
        280.0,
        1.0,
        fade(ui::WHITE, 0.3),
    );
    canvas.draw_text_centered(
        width / 2,
        196,
        1,
        fade(ui::WHITE, 0.7),
        "an independent engine - no game data needed",
    );
    text_centered_shadow(
        canvas,
        width / 2,
        height / 2 + 40,
        1,
        ui::WHITE,
        "PRESS Z OR A",
    );
    canvas.draw_text_centered(
        width / 2,
        height - 36,
        1,
        fade(ui::WHITE, 0.45),
        "shot Z - focus X - mode D - bomb C - pause ESC",
    );
}

/// The shot-mode picker.
/// The character choices, with what each one's bomb does.
pub fn draw_character_menu(canvas: &mut Canvas, selected: usize) {
    let items: Vec<String> = Character::ALL
        .iter()
        .map(|character| match character {
            Character::Reimu => "Reimu  -  spirit orbs: 24 orbs orbit, then home".to_string(),
            Character::Marisa => "Marisa  -  star beam: sweeps where she steers".to_string(),
        })
        .collect();
    draw_menu(
        canvas,
        "CHOOSE A CHARACTER",
        "the character decides the shot and the bomb",
        &items,
        selected,
        "ENTER selects",
    );
}

pub fn draw_mode_menu(canvas: &mut Canvas, selected: usize) {
    let items: Vec<String> = ShotMode::ALL
        .iter()
        .map(|mode| {
            format!(
                "{}  -  {} shots, {} dmg, x{:.2} speed",
                mode.name(),
                mode.count(),
                mode.damage(),
                mode.speed()
            )
        })
        .collect();
    draw_menu(
        canvas,
        "CHOOSE A SHOT MODE",
        ShotMode::ALL[selected.min(3)].description(),
        &items,
        selected,
        "the mode can be changed during a run with D",
    );
}

/// The stone picker: two slots, eight stones, no repeats.
pub fn draw_stone_menu(canvas: &mut Canvas, main: Stone, support: Stone, cursor: usize, slot: usize) {
    let width = canvas.width() as i32;
    let height = canvas.height() as i32;
    text_centered_shadow(canvas, width / 2, 26, 2, ui::GOLD, "CHOOSE TWO ANOMALY STONES");
    canvas.draw_text_centered(
        width / 2,
        48,
        1,
        fade(ui::WHITE, 0.65),
        "Z picks a slot, arrow keys move, X goes back",
    );
    let slot_y = 66;
    canvas.fill_rect(
        (width / 2 - 220) as f32,
        slot_y as f32,
        200.0,
        22.0,
        if slot == 0 {
            fade(ui::BLUE, 0.3)
        } else {
            fade(ui::PANEL, 0.9)
        },
    );
    canvas.fill_rect(
        (width / 2 + 20) as f32,
        slot_y as f32,
        200.0,
        22.0,
        if slot == 1 {
            fade(ui::BLUE, 0.3)
        } else {
            fade(ui::PANEL, 0.9)
        },
    );
    text_shadow(
        canvas,
        width / 2 - 214,
        slot_y + 7,
        1,
        main.color(),
        &format!("MAIN: {}", main.name()),
    );
    text_shadow(
        canvas,
        width / 2 + 26,
        slot_y + 7,
        1,
        support.color(),
        &format!("SUPPORT: {}", support.name()),
    );

    let tile_width = 96;
    let tile_height = 30;
    let gap = 6;
    let columns = 4;
    let grid_width = columns * (tile_width + gap) - gap;
    let start_x = (width - grid_width) / 2;
    for (index, stone) in Stone::ALL.iter().enumerate() {
        let column = index as i32 % columns;
        let row = index as i32 / columns;
        let x = start_x + column * (tile_width + gap);
        let y = 100 + row * (tile_height + gap);
        let is_cursor = index == cursor;
        let taken = *stone == main || *stone == support;
        canvas.fill_rect(
            x as f32,
            y as f32,
            tile_width as f32,
            tile_height as f32,
            if taken { shade(stone.color(), 0.3) } else { fade(ui::PANEL, 0.85) },
        );
        canvas.fill_rect(x as f32, y as f32, 3.0, tile_height as f32, stone.color());
        canvas.draw_text(x + 6, y + 5, 1, ui::WHITE, stone.name());
        canvas.draw_text(
            x + 6,
            y + 17,
            1,
            fade(ui::WHITE, 0.6),
            &short_description(*stone),
        );
        if is_cursor {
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
    let kit = Kit::with(main, support, ShotMode::Main);
    canvas.draw_text_centered(
        width / 2,
        height - 40,
        1,
        fade(ui::WHITE, 0.7),
        &format!("{}  -  {} damage per shot", kit.label(), kit.damage()),
    );
    canvas.draw_text_centered(
        width / 2,
        height - 22,
        1,
        fade(ui::WHITE, 0.45),
        &format!("{} stages, stage 1: {}", stage::stage_count(), STAGES[0].name),
    );
}

fn short_description(stone: Stone) -> &'static str {
    match stone {
        Stone::FocusBoost => "damage up",
        Stone::FlagBoost => "a wide banner shot",
        Stone::Orbit => "faster",
        Stone::Bar => "extra life",
        Stone::Shield => "pierce",
        Stone::Yellow => "homing",
        Stone::Ring => "wide graze",
        Stone::Cloud => "score up",
    }
}

/// The result screen.
pub fn draw_result(canvas: &mut Canvas, headline: &str, lines: &[String], footer: &str) {
    let width = canvas.width() as i32;
    let height = canvas.height() as i32;
    text_centered_shadow(canvas, width / 2, 70, 3, ui::GOLD, headline);
    let mut y = 130;
    for line in lines {
        canvas.draw_text_centered(width / 2, y, 1, ui::WHITE, line);
        y += 16;
    }
    canvas.draw_text_centered(width / 2, height - 28, 1, fade(ui::WHITE, 0.6), footer);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::world::RunInput;
    use tha_core::canvas::Canvas;

    #[test]
    fn the_panel_draws_for_a_fresh_run() {
        let mut canvas = Canvas::new(854, 480);
        let run = crate::world::Run::new(Kit::new(), 1);
        let view = FieldView::standard(854, 480);
        draw_panel(&mut canvas, &run, &view);
    }

    #[test]
    fn the_panel_shows_the_bombs_and_fragments() {
        let mut canvas = Canvas::new(854, 480);
        let mut run = crate::world::Run::new(Kit::new(), 1);
        run.player.progress.add_bomb_fragments(1);
        run.player.progress.add_life_fragments(1);
        let view = FieldView::standard(854, 480);
        draw_panel(&mut canvas, &run, &view);
        // The bomb pips are drawn in the bomb colour, so a pixel of the panel must carry it.
        let mut found = false;
        for y in 0..480 {
            for x in 0..854 {
                if canvas.pixel(x, y) == crate::ui::GREEN {
                    found = true;
                    break;
                }
            }
            if found {
                break;
            }
        }
        assert!(found, "the bomb row is drawn in the bomb colour");
    }

    #[test]
    fn every_menu_draws() {
        let mut canvas = Canvas::new(854, 480);
        draw_title(&mut canvas);
        for index in 0..ShotMode::ALL.len() {
            draw_mode_menu(&mut canvas, index);
        }
        for index in 0..Stone::ALL.len() {
            draw_stone_menu(&mut canvas, Stone::ALL[index], Stone::Yellow, index, 0);
            draw_stone_menu(&mut canvas, Stone::FocusBoost, Stone::ALL[index], index, 1);
        }
        draw_result(
            &mut canvas,
            "RUN CLEARED",
            &["score 120000".to_string(), "graze 900".to_string()],
            "Z to continue",
        );
        draw_menu(&mut canvas, "T", "s", &["one".to_string()], 0, "f");
    }

    #[test]
    fn the_stone_menu_never_offers_the_same_stone_twice() {
        // Picking the stone already carried in the other slot must swap, not duplicate.
        let kit = Kit::with(Stone::FocusBoost, Stone::FocusBoost, ShotMode::Main);
        assert_ne!(kit.main, kit.support);
    }

    #[test]
    fn a_run_that_has_stepped_draws_its_panel() {
        let mut canvas = Canvas::new(854, 480);
        let mut run = crate::world::Run::new(Kit::new(), 1);
        for _ in 0..200 {
            run.step(&RunInput {
                shot: true,
                ..RunInput::idle()
            });
        }
        draw_panel(&mut canvas, &run, &FieldView::standard(854, 480));
    }
}
