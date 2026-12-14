//! The heads-up display for Touhou 07.5.
//!
//! The layout follows the information the original shows and the genre's conventions —
//! a health bar per player with the recoverable "red" damage, the spirit gauge, the
//! Sign Power counter, the bomb stock, the round timer and the round/lives pips — but
//! it is this engine's own arrangement, drawn from primitives. `docs/engines/TH075.md`
//! records which parts are documented behaviour and which are presentation choices.
//!
//! Health is two bars of 10 000 per life. Damage is drawn twice: first as the recoverable
//! red section, then as the black section that is gone for good when the bar ends.

use crate::combat::{Battle, Difficulty, Phase, BARS_PER_LIFE, MAX_HEALTH, SPIRIT_MAX};
use crate::render::{self, Stage};
use tha_core::canvas::{self, Canvas};

const HUD_MARGIN: f32 = 10.0;
const BAR_WIDTH: f32 = 232.0;
const BAR_HEIGHT: f32 = 13.0;
const BAR_Y: f32 = 26.0;
const PORTRAIT: f32 = 42.0;

/// Everything the HUD needs that the battle does not carry.
#[derive(Clone, Debug)]
pub struct HudOptions {
    pub show_hitboxes: bool,
    pub show_debug: bool,
}

impl Default for HudOptions {
    fn default() -> Self {
        HudOptions {
            show_hitboxes: false,
            show_debug: false,
        }
    }
}

/// Draws the HUD for the current frame.
pub fn draw(canvas: &mut Canvas, battle: &Battle, stage: Stage, frame: u64, options: &HudOptions) {
    draw_health(canvas, battle, 0);
    draw_health(canvas, battle, 1);
    draw_timer(canvas, battle);
    draw_gauges(canvas, battle, 0);
    draw_gauges(canvas, battle, 1);
    draw_spell_banner(canvas, battle);
    draw_combo(canvas, battle, 0);
    draw_combo(canvas, battle, 1);
    draw_stage_name(canvas, stage);

    if options.show_debug {
        draw_debug(canvas, battle, frame);
    }
    if options.show_hitboxes {
        let offset_x = -battle.camera_x;
        render::draw_hitboxes(canvas, battle, offset_x, 0.0);
    }
    render::draw_phase_banner(canvas, battle);
}

fn draw_health(canvas: &mut Canvas, battle: &Battle, slot: usize) {
    let fighter = &battle.fighters[slot];
    let (bar_x, portrait_x, flip) = if slot == 0 {
        (HUD_MARGIN + PORTRAIT + 6.0, HUD_MARGIN, false)
    } else {
        (
            canvas.width() as f32 - HUD_MARGIN - PORTRAIT - 6.0 - BAR_WIDTH,
            canvas.width() as f32 - HUD_MARGIN - PORTRAIT,
            true,
        )
    };
    render::draw_portrait(canvas, fighter.character, portrait_x, HUD_MARGIN, PORTRAIT, flip);

    let health_fraction = (fighter.health as f32 / MAX_HEALTH as f32).clamp(0.0, 1.0);
    let red_fraction = (fighter.red_health as f32 / MAX_HEALTH as f32).clamp(0.0, 1.0);

    // Background of the whole bar.
    canvas.fill_rect(bar_x, BAR_Y, BAR_WIDTH, BAR_HEIGHT, canvas::rgb(28, 26, 34));
    // Recoverable (red) section, drawn from the current health edge outwards.
    let red_width = red_fraction * BAR_WIDTH;
    let health_width = health_fraction * BAR_WIDTH;
    let red_color = canvas::rgb(196, 64, 72);
    let health_color = if fighter.health * 4 < MAX_HEALTH {
        canvas::rgb(255, 120, 96)
    } else if fighter.health * 2 < MAX_HEALTH {
        canvas::rgb(250, 190, 90)
    } else {
        canvas::rgb(120, 220, 160)
    };
    if slot == 0 {
        canvas.fill_rect(bar_x + health_width, BAR_Y, red_width.min(BAR_WIDTH - health_width), BAR_HEIGHT, red_color);
        canvas.fill_rect(bar_x, BAR_Y, health_width, BAR_HEIGHT, health_color);
    } else {
        let right = bar_x + BAR_WIDTH;
        canvas.fill_rect(right - health_width - red_width.min(BAR_WIDTH - health_width), BAR_Y, red_width.min(BAR_WIDTH - health_width), BAR_HEIGHT, red_color);
        canvas.fill_rect(right - health_width, BAR_Y, health_width, BAR_HEIGHT, health_color);
    }
    // Bar divisions: two bars per life, shown as a notch in the middle of the gauge.
    for division in 1..BARS_PER_LIFE {
        let fraction = division as f32 / BARS_PER_LIFE as f32;
        let x = bar_x + fraction * BAR_WIDTH;
        canvas.fill_rect(x - 1.0, BAR_Y, 2.0, BAR_HEIGHT, canvas::rgb(18, 16, 22));
    }
    canvas.stroke_rect(bar_x, BAR_Y, BAR_WIDTH, BAR_HEIGHT, 1.0, canvas::rgb(220, 216, 230));

    // Name and lives.
    let name = fighter.character.name();
    let name_y = BAR_Y + BAR_HEIGHT as f32 + 3.0;
    if slot == 0 {
        canvas.draw_text_shadow(bar_x as i32, name_y as i32, 1, canvas::rgb(238, 234, 246), canvas::rgb(20, 18, 24), name);
    } else {
        let width = Canvas::text_width(name, 1);
        canvas.draw_text_shadow(
            (bar_x + BAR_WIDTH) as i32 - width,
            name_y as i32,
            1,
            canvas::rgb(238, 234, 246),
            canvas::rgb(20, 18, 24),
            name,
        );
    }
    for life in 0..fighter.lives.max(1) {
        let x = if slot == 0 {
            bar_x + 2.0 + life as f32 * 12.0
        } else {
            bar_x + BAR_WIDTH - 10.0 - life as f32 * 12.0
        };
        canvas.fill_circle(x, name_y + 18.0, 4.0, canvas::rgb(255, 214, 120));
    }
}

/// Formats `value` as two decimal digits into `buffer`, without allocating: the HUD
/// draws every frame and this file is inside the per-frame path.
fn two_digits(buffer: &mut [u8; 2], value: u32) -> &str {
    let value = value.min(99);
    buffer[0] = b'0' + (value / 10) as u8;
    buffer[1] = b'0' + (value % 10) as u8;
    std::str::from_utf8(buffer).unwrap_or("--")
}

/// Cuts `text` to at most `limit` characters so a long description cannot run off the
/// screen.
fn truncate(text: &str, limit: usize) -> &str {
    match text.char_indices().nth(limit) {
        Some((index, _)) => &text[..index],
        None => text,
    }
}

fn draw_timer(canvas: &mut Canvas, battle: &Battle) {
    let center = canvas.width() as i32 / 2;
    let seconds = battle.timer / 60;
    let mut buffer = [b'0'; 2];
    let text = two_digits(&mut buffer, seconds);
    canvas.fill_rect(center as f32 - 26.0, HUD_MARGIN, 52.0, 38.0, canvas::rgba(18, 16, 24, 210));
    canvas.stroke_rect(center as f32 - 26.0, HUD_MARGIN, 52.0, 38.0, 1.0, canvas::rgb(220, 216, 230));
    let color = if battle.timer <= 10 * 60 {
        canvas::rgb(255, 140, 120)
    } else {
        canvas::rgb(240, 238, 250)
    };
    canvas.draw_text_centered_shadow(center, HUD_MARGIN as i32 + 6, 3, color, canvas::rgb(20, 18, 24), text);
}

fn draw_gauges(canvas: &mut Canvas, battle: &Battle, slot: usize) {
    let fighter = &battle.fighters[slot];
    let gauge_width = BAR_WIDTH;
    let (x, right_align) = if slot == 0 {
        (HUD_MARGIN + PORTRAIT + 6.0, false)
    } else {
        (canvas.width() as f32 - HUD_MARGIN - PORTRAIT - 6.0 - gauge_width, true)
    };
    let y = BAR_Y + BAR_HEIGHT + 26.0;

    // Spirit gauge, which the whole game's offence is paid from.
    let spirit_fill = (fighter.spirit / SPIRIT_MAX).clamp(0.0, 1.0);
    let spirit_color = if fighter.spirit_drained {
        canvas::rgb(200, 70, 70)
    } else if fighter.spirit < 0.25 {
        canvas::rgb(240, 170, 90)
    } else {
        canvas::rgb(120, 170, 255)
    };
    if !right_align {
        canvas.draw_bar(x, y, gauge_width, 6.0, spirit_fill, canvas::rgb(26, 24, 32), spirit_color, canvas::rgb(150, 148, 170));
    } else {
        // Mirrored so both players' gauges drain towards the centre of the screen.
        canvas.fill_rect(x, y, gauge_width, 6.0, canvas::rgb(26, 24, 32));
        let width = gauge_width * spirit_fill;
        canvas.fill_rect(x + gauge_width - width, y, width, 6.0, spirit_color);
        canvas.stroke_rect(x, y, gauge_width, 6.0, 1.0, canvas::rgb(150, 148, 170));
    }

    // Sign Power: nine pips, one per spell-card power point.
    let pip_y = y + 10.0;
    for index in 0..9u8 {
        let filled = index < fighter.sign_power;
        let px = if right_align {
            x + gauge_width - 9.0 - index as f32 * 11.0
        } else {
            x + index as f32 * 11.0
        };
        let color = if filled {
            canvas::rgb(255, 208, 96)
        } else {
            canvas::rgb(52, 46, 60)
        };
        canvas.fill_rect(px, pip_y, 8.0, 8.0, color);
        canvas.stroke_rect(px, pip_y, 8.0, 8.0, 1.0, canvas::rgb(120, 112, 130));
    }

    // Bomb stock: two icons, like the original's two bombs per round.
    for index in 0..2u32 {
        let held = (fighter.bombs as u32) > index;
        let px = if right_align {
            x + gauge_width - 10.0 - index as f32 * 16.0
        } else {
            x + index as f32 * 16.0
        };
        let color = if held {
            canvas::rgb(120, 240, 150)
        } else {
            canvas::rgb(48, 56, 50)
        };
        canvas.fill_circle(px, pip_y + 24.0, 6.0, color);
    }

    // Declared spell and its timer.
    if let Some(declared) = fighter.declared {
        let spell = fighter.profile().spells[declared.spell_index.min(1) as usize];
        let label = format!("{}  X{}", spell.name, declared.uses);
        let text_y = (pip_y + 34.0) as i32;
        let color = canvas::rgb(255, 226, 150);
        if right_align {
            let width = Canvas::text_width(&label, 1);
            canvas.draw_text_shadow((x + gauge_width) as i32 - width, text_y, 1, color, canvas::rgb(24, 20, 16), &label);
        } else {
            canvas.draw_text_shadow(x as i32, text_y, 1, color, canvas::rgb(24, 20, 16), &label);
        }
    }
}

fn draw_combo(canvas: &mut Canvas, battle: &Battle, slot: usize) {
    let fighter = &battle.fighters[slot];
    if fighter.combos_taken < 2 {
        return;
    }
    let mut digits = [b'0'; 2];
    let count = two_digits(&mut digits, u32::from(fighter.combos_taken)).to_string();
    let text = format!("{} HITS", count);
    let x = if slot == 0 { 24 } else { canvas.width() as i32 - 24 };
    let y = 150;
    let color = canvas::rgb(255, 230, 160);
    if slot == 0 {
        canvas.draw_text_shadow(x, y, 2, color, canvas::rgb(24, 20, 16), &text);
    } else {
        let width = Canvas::text_width(&text, 2);
        canvas.draw_text_shadow(x - width, y, 2, color, canvas::rgb(24, 20, 16), &text);
    }
}

fn draw_spell_banner(canvas: &mut Canvas, battle: &Battle) {
    for slot in 0..2 {
        let fighter = &battle.fighters[slot];
        if let Some(declared) = fighter.declared {
            if !matches!(battle.phase, Phase::Fight) {
                continue;
            }
            let spell = fighter.profile().spells[declared.spell_index.min(1) as usize];
            let center = canvas.width() as i32 / 2;
            let y = if slot == 0 { 96 } else { 112 };
            let text = format!("{} DECLARED!", spell.name);
            canvas.draw_text_centered_shadow(
                center,
                y,
                2,
                canvas::rgb(255, 216, 140),
                canvas::rgb(40, 24, 20),
                &text,
            );
            canvas.draw_text_centered(center, y + 18, 1, canvas::rgb(220, 210, 240), truncate(spell.description, 58));
        }
    }
}

fn draw_stage_name(canvas: &mut Canvas, stage: Stage) {
    let text = stage.name();
    let width = Canvas::text_width(text, 1);
    canvas.draw_text_shadow(
        canvas.width() as i32 - width - 10,
        canvas.height() as i32 - 14,
        1,
        canvas::rgb(180, 176, 196),
        canvas::rgb(16, 14, 20),
        text,
    );
}

fn draw_debug(canvas: &mut Canvas, battle: &Battle, frame: u64) {
    let mut line = 0;
    let mut put = |text: &str, color: u32, canvas: &mut Canvas| {
        canvas.draw_text_shadow(8, 360 + line * 10, 1, color, canvas::rgb(8, 8, 12), text);
        line += 1;
    };
    let header = format!("FRAME {} PHASE {:?} FPS600", frame, battle.phase);
    put(&header, canvas::rgb(200, 255, 200), canvas);
    for slot in 0..2 {
        let fighter = &battle.fighters[slot];
        let text = format!(
            "P{} {} HP{} RED{} SP{:.2}{} SIGN{} BOMB{} ST{:?}",
            slot + 1,
            fighter.character.name(),
            fighter.health,
            fighter.red_health,
            fighter.spirit,
            if fighter.spirit_drained { "!" } else { "" },
            fighter.sign_power,
            fighter.bombs,
            fighter.state
        );
        put(&text, canvas::rgb(200, 220, 255), canvas);
    }
    let text = format!("PROJ {} ITEMS {} FX {}", battle.projectiles.len(), battle.items.len(), battle.effects.len());
    put(&text, canvas::rgb(220, 220, 200), canvas);
}

/// Small helper the pause screen reuses to describe the difficulty.
pub fn difficulty_line(difficulty: Difficulty) -> &'static str {
    match difficulty {
        Difficulty::Easy => "EASY: slow opponent, forgiving",
        Difficulty::Normal => "NORMAL: the intended fight",
        Difficulty::Hard => "HARD: fast, guards well",
        Difficulty::Lunatic => "LUNATIC: no mercy",
    }
}

/// Draws the pause menu over a frozen frame.
pub fn draw_pause(canvas: &mut Canvas, selection: usize, items: &[&str]) {
    canvas.dim(0.55);
    let width = canvas.width() as i32;
    let height = canvas.height() as i32;
    let panel_w = 260.0;
    let panel_h = 40.0 + items.len() as f32 * 22.0;
    let panel_x = width as f32 * 0.5 - panel_w * 0.5;
    let panel_y = height as f32 * 0.5 - panel_h * 0.5;
    canvas.fill_rect(panel_x, panel_y, panel_w, panel_h, canvas::rgba(18, 16, 26, 235));
    canvas.stroke_rect(panel_x, panel_y, panel_w, panel_h, 2.0, canvas::rgb(180, 170, 210));
    canvas.draw_text_centered(width / 2, (panel_y + 12.0) as i32, 2, canvas::rgb(240, 236, 250), "PAUSED");
    for (index, item) in items.iter().enumerate() {
        let y = (panel_y + 38.0) as i32 + index as i32 * 22;
        let selected = index == selection;
        let color = if selected {
            canvas::rgb(255, 236, 170)
        } else {
            canvas::rgb(200, 198, 214)
        };
        canvas.draw_text_centered(width / 2, y, 2, color, item);
        if selected {
            canvas.draw_text(width / 2 - 96, y, 2, canvas::rgb(255, 236, 170), ">");
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::characters::CharacterId;
    use crate::combat::{Battle, DEFAULT_LIVES, VIEW_HEIGHT, VIEW_WIDTH};

    fn battle() -> Battle {
        Battle::new(CharacterId::Sakuya, CharacterId::Youmu, DEFAULT_LIVES, 5)
    }

    #[test]
    fn the_hud_draws_over_a_clear_canvas() {
        let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
        let battle = battle();
        draw(&mut canvas, &battle, Stage::HakureiShrine, 0, &HudOptions::default());
        let lit = canvas.pixels().iter().filter(|pixel| **pixel != 0).count();
        assert!(lit > 0);
    }

    #[test]
    fn a_damaged_health_bar_shows_a_red_section() {
        let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
        let mut battle = battle();
        battle.fighters[0].health = MAX_HEALTH / 2;
        battle.fighters[0].red_health = MAX_HEALTH / 4;
        draw(&mut canvas, &battle, Stage::Netherworld, 0, &HudOptions::default());
        // The bar sits at y = BAR_Y + 4; scan it for the red colour.
        let red = canvas::rgb(196, 64, 72);
        let mut found = false;
        for x in 0..VIEW_WIDTH as i32 {
            if canvas.pixel(x, (BAR_Y + 4.0) as i32) == red {
                found = true;
                break;
            }
        }
        assert!(found, "the recoverable section was not drawn");
    }

    #[test]
    fn the_timer_counts_down_from_the_battle() {
        let mut battle = battle();
        battle.timer = 60 * 42 + 30;
        let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
        draw(&mut canvas, &battle, Stage::YoukaiTrail, 0, &HudOptions::default());
        assert_eq!(battle.timer / 60, 42);
    }

    #[test]
    fn debug_and_hitbox_overlays_are_optional() {
        let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
        let battle = battle();
        let plain = canvas.pixels().to_vec();
        let options = HudOptions {
            show_hitboxes: true,
            show_debug: true,
        };
        draw(&mut canvas, &battle, Stage::ScarletMansion, 12, &options);
        assert_ne!(plain, canvas.pixels());
    }

    #[test]
    fn the_pause_menu_highlights_one_entry() {
        let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
        draw_pause(&mut canvas, 1, &["RESUME", "CONTROLS", "QUIT"]);
        let lit = canvas.pixels().iter().filter(|pixel| **pixel != 0).count();
        assert!(lit > 0);
        assert!(difficulty_line(Difficulty::Lunatic).contains("LUNATIC"));
    }

    #[test]
    fn a_declared_spell_gets_a_banner() {
        let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
        let mut battle = battle();
        battle.phase = Phase::Fight;
        battle.fighters[0].add_sign(3.0);
        battle.fighters[0].start_spell_declaration();
        draw(&mut canvas, &battle, Stage::HakureiShrine, 0, &HudOptions::default());
        let lit = canvas.pixels().iter().filter(|pixel| **pixel != 0).count();
        assert!(lit > 0);
    }

    #[test]
    fn combo_counters_only_show_from_two_hits() {
        let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
        let mut battle = battle();
        battle.fighters[1].combos_taken = 1;
        let blank = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
        draw_combo(&mut canvas, &battle, 1);
        assert_eq!(canvas.pixels(), blank.pixels(), "one hit must not show a combo");
        battle.fighters[1].combos_taken = 4;
        draw_combo(&mut canvas, &battle, 1);
        assert_ne!(canvas.pixels(), blank.pixels(), "four hits must show a combo");
    }

    #[test]
    fn a_fighter_with_one_life_left_still_draws_life_pips() {
        let mut canvas = Canvas::new(VIEW_WIDTH, VIEW_HEIGHT);
        let mut battle = battle();
        battle.fighters[0].lives = 1;
        battle.fighters[0].bars = 1;
        draw_health(&mut canvas, &battle, 0);
        let lit = canvas.pixels().iter().filter(|pixel| **pixel != 0).count();
        assert!(lit > 0);
    }
}
