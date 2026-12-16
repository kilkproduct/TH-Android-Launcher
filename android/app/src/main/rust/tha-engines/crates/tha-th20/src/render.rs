//! Drawing the play field.
//!
//! The field is 384×448 logical pixels. The engine's canvas is 854×480, so the field
//! sits on the left and the HUD fills the right-hand panel — a wide layout is what a
//! phone in landscape gives us, and putting the numbers beside the field keeps them off
//! the bullets.

use tha_core::canvas::{fade, lerp_color, shade, Canvas};
use tha_core::math::Vec2;

use crate::ui;
use crate::world::{
    Bullet, Enemy, Item, Run, FIELD_HEIGHT, FIELD_WIDTH, HITBOX_RADIUS, PLAY_BOTTOM,
    PLAY_LEFT, PLAY_RIGHT, PLAY_TOP,
};

/// Where the field lands on the canvas.
#[derive(Clone, Copy, Debug)]
pub struct FieldView {
    pub x: f32,
    pub y: f32,
    pub scale: f32,
}

impl FieldView {
    /// The standard layout: the field on the left, the HUD panel on the right.
    pub fn standard(canvas_width: u32, canvas_height: u32) -> FieldView {
        let scale = (canvas_width as f32 - 220.0) / FIELD_WIDTH;
        let scale = scale.min((canvas_height as f32 - 12.0) / FIELD_HEIGHT).max(0.3);
        FieldView {
            x: 8.0,
            y: (canvas_height as f32 - FIELD_HEIGHT * scale) * 0.5,
            scale,
        }
    }

    /// A view that fills a rectangle, used by the tests and by narrow screens.
    pub fn fitted(x: f32, y: f32, width: f32, height: f32) -> FieldView {
        let scale = (width / FIELD_WIDTH).min(height / FIELD_HEIGHT).max(0.05);
        FieldView { x, y, scale }
    }

    pub fn px(&self, point: Vec2) -> (f32, f32) {
        (self.x + point.x * self.scale, self.y + point.y * self.scale)
    }

    pub fn len(&self, value: f32) -> f32 {
        value * self.scale
    }

    pub fn rect(&self) -> (f32, f32, f32, f32) {
        (self.x, self.y, FIELD_WIDTH * self.scale, FIELD_HEIGHT * self.scale)
    }

    /// The right edge of the field, where the HUD panel starts.
    pub fn panel_x(&self) -> f32 {
        self.x + FIELD_WIDTH * self.scale + 10.0
    }
}

/// Draws the field background.
pub fn draw_field(canvas: &mut Canvas, view: &FieldView, tint: u32) {
    let (x, y, width, height) = view.rect();
    let slices = 20;
    for slice in 0..slices {
        let t = slice as f32 / (slices - 1) as f32;
        let color = lerp_color(ui::SKY_TOP, shade(tint, 0.35), t);
        canvas.fill_rect(
            x,
            y + height * t,
            width,
            height / slices as f32 + 1.0,
            color,
        );
    }
    let (left, top) = view.px(Vec2::new(PLAY_LEFT, PLAY_TOP));
    canvas.stroke_rect(
        left,
        top,
        view.len(PLAY_RIGHT - PLAY_LEFT),
        view.len(PLAY_BOTTOM - PLAY_TOP),
        1.0,
        fade(ui::WHITE, 0.22),
    );
}

/// The player's own sprite, when the archive had one this engine could identify.
#[derive(Clone, Copy)]
pub struct PlayerArt<'a> {
    pub art: &'a tha_platform::art::ImportedArt,
    pub page: usize,
    pub sprite: usize,
}

/// Draws everything on the field for the current frame.
pub fn draw_run(canvas: &mut Canvas, run: &Run, view: &FieldView, player_art: Option<PlayerArt<'_>>) {
    for item in run.items.iter() {
        draw_item(canvas, item, view);
    }
    for enemy in run.enemies.iter() {
        draw_enemy(canvas, enemy, view);
    }
    for bullet in run.bullets.iter() {
        draw_bullet(canvas, bullet, view);
    }
    draw_player(canvas, run, view, player_art);
    if run.player.bomb_flash > 0 {
        let (x, y, width, height) = view.rect();
        canvas.fill_rect(x, y, width, height, fade(ui::GREEN, 0.16));
    }
}

fn draw_item(canvas: &mut Canvas, item: &Item, view: &FieldView) {
    let (x, y) = view.px(item.position);
    let size = view.len(5.0).max(2.0);
    let color = match item.kind {
        crate::world::ItemKind::Point => ui::GOLD,
        crate::world::ItemKind::BombFragment => ui::GREEN,
        crate::world::ItemKind::LifeFragment => ui::RED,
    };
    canvas.fill_rect(x - size * 0.5, y - size * 0.5, size, size, color);
}

fn draw_enemy(canvas: &mut Canvas, enemy: &Enemy, view: &FieldView) {
    let (x, y) = view.px(enemy.position);
    let radius = view.len(enemy.radius).max(2.0);
    canvas.fill_circle(x, y, radius, shade(enemy.color, 0.5));
    canvas.fill_circle(x, y, radius * 0.68, enemy.color);
    if enemy.boss {
        canvas.stroke_circle(x, y, radius + 3.0, 1.0, ui::GOLD);
        // A ring of pips shows how much of the fight is left.
        let fraction = enemy.health_fraction();
        let pips = 12;
        for index in 0..pips {
            let angle = index as f32 / pips as f32 * std::f32::consts::TAU;
            let lit = (index as f32 / pips as f32) < fraction;
            let (px, py) = (
                x + angle.cos() * (radius + 8.0),
                y + angle.sin() * (radius + 8.0),
            );
            canvas.fill_rect(
                px - 1.5,
                py - 1.5,
                3.0,
                3.0,
                if lit { ui::GOLD } else { fade(ui::WHITE, 0.2) },
            );
        }
    }
}

fn draw_bullet(canvas: &mut Canvas, bullet: &Bullet, view: &FieldView) {
    let (x, y) = view.px(bullet.position);
    let radius = view.len(bullet.radius).max(1.5);
    if bullet.hostile {
        canvas.fill_circle(x, y, radius, shade(bullet.color, 0.6));
        canvas.fill_circle(x, y, radius * 0.66, bullet.color);
    } else if bullet.homing {
        canvas.fill_circle(x, y, radius * 0.9, bullet.color);
        canvas.stroke_circle(x, y, radius * 1.5, 1.0, fade(ui::WHITE, 0.4));
    } else {
        canvas.fill_ellipse(x, y, radius * 0.5, radius * 1.4, bullet.color);
    }
}

fn draw_player(
    canvas: &mut Canvas,
    run: &Run,
    view: &FieldView,
    player_art: Option<PlayerArt<'_>>,
) {
    let player = &run.player;
    let (x, y) = view.px(player.position);
    let blink = player.invulnerable > 0 && (player.invulnerable / 4) % 2 == 0;
    // The player's own sprite when the imported archive had one: drawn over the marker so
    // the hitbox stays visible on top of it. The engine cannot know which sprite the ANM
    // script would have chosen, so the caller names one and the log says which.
    if let Some(art) = player_art {
        let scale = view.len(1.0).max(0.4);
        art.art.draw(
            art.page,
            art.sprite,
            canvas,
            (x, y - view.len(8.0)),
            (scale, scale),
            if blink { 0.4 } else { 1.0 },
        );
    }
    let color = if blink {
        fade(run.kit.tint(), 0.45)
    } else {
        run.kit.tint()
    };
    let size = view.len(6.0).max(2.0);
    canvas.fill_triangle(
        (x, y - size * 1.7),
        (x - size, y + size),
        (x + size, y + size),
        color,
    );
    canvas.fill_circle(
        x,
        y,
        view.len(HITBOX_RADIUS).max(1.5),
        if player.focused { ui::WHITE } else { fade(ui::WHITE, 0.6) },
    );
    // Satellites ride beside the player in support mode.
    let satellites = run.kit.mode.satellites();
    for index in 0..satellites {
        let side = if index % 2 == 0 { -1.0 } else { 1.0 };
        let offset = 18.0 + (index / 2) as f32 * 8.0;
        let (sx, sy) = view.px(player.position + Vec2::new(side * offset, -4.0));
        canvas.fill_circle(sx, sy, view.len(3.5).max(1.5), ui::GAUGE);
    }
}

/// The stage banner and the boss health bar.
pub fn draw_overlays(canvas: &mut Canvas, run: &Run, view: &FieldView) {
    let (x, y, width, _) = view.rect();
    if run.stage_banner > 0 {
        let alpha = (run.stage_banner as f32 / 90.0).min(1.0);
        canvas.draw_text_centered_shadow(
            (x + width * 0.5) as i32,
            (y + 70.0) as i32,
            2,
            fade(ui::GOLD, alpha),
            ui::PANEL,
            &format!("STAGE {}", run.stage_number),
        );
        canvas.draw_text_centered(
            (x + width * 0.5) as i32,
            (y + 92.0) as i32,
            1,
            fade(ui::WHITE, alpha * 0.8),
            run.stage().name,
        );
    }
    if let Some(boss) = run.boss() {
        let bar_width = width * 0.8;
        let bar_x = x + width * 0.1;
        let bar_y = y + 8.0;
        canvas.fill_rect(bar_x, bar_y, bar_width, 5.0, fade(ui::PANEL, 0.9));
        canvas.fill_rect(
            bar_x,
            bar_y,
            bar_width * boss.health_fraction(),
            5.0,
            ui::BOSS,
        );
        canvas.draw_text_centered(
            (x + width * 0.5) as i32,
            (bar_y + 8.0) as i32,
            1,
            fade(ui::WHITE, 0.75),
            run.stage().boss.name,
        );
        // The card on the field, its timer, and whether it is still capturable.
        if let Some(spell) = run.spell {
            let label = if spell.broken {
                format!("{}  (broken)", spell.name)
            } else {
                format!("{}  {:.1}s", spell.name, spell.frame as f32 / 60.0)
            };
            canvas.draw_text_centered_shadow(
                (x + width * 0.5) as i32,
                (y + 20.0) as i32,
                1,
                if spell.broken { fade(ui::WHITE, 0.5) } else { ui::GOLD },
                ui::PANEL,
                &label,
            );
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::stones::Kit;
    use crate::world::{Bullet, Run, RunInput};
    use tha_core::canvas::Canvas;

    /// One page with a 2x1 sheet: a red texel and a blue one, cut as two 1x1 sprites.
    fn art() -> tha_platform::art::ImportedArt {
        use tha_core::canvas::SpriteSheet;
        use tha_data::anm::SpriteRect;
        let rect = |x: f32| SpriteRect {
            id: 0,
            x,
            y: 0.0,
            width: 1.0,
            height: 1.0,
        };
        tha_platform::art::ImportedArt::from_pages(vec![tha_platform::art::ArtPage {
            name: "player_reimu.anm".to_string(),
            sheet: Some(SpriteSheet {
                width: 2,
                height: 1,
                rgba: vec![255, 0, 0, 255, 0, 0, 255, 255],
            }),
            sprites: vec![rect(0.0), rect(1.0)],
        }])
    }

    #[test]
    fn the_players_own_sprite_is_drawn_when_the_archive_had_one() {
        let run = Run::new(Kit::new(), 1);
        let imported = art();
        let mut with_art = Canvas::new(760, 640);
        let mut without_art = Canvas::new(760, 640);
        let view = view();
        draw_run(
            &mut with_art,
            &run,
            &view,
            Some(PlayerArt {
                art: &imported,
                page: 0,
                sprite: 0,
            }),
        );
        draw_run(&mut without_art, &run, &view, None);
        let (x, y) = view.px(run.player.position);
        let mut differs = false;
        for dy in -8..8i32 {
            for dx in -8..8i32 {
                if with_art.pixel(x as i32 + dx, y as i32 + dy)
                    != without_art.pixel(x as i32 + dx, y as i32 + dy)
                {
                    differs = true;
                }
            }
        }
        assert!(differs, "the imported sprite reaches the field");
    }

    fn view() -> FieldView {
        FieldView {
            x: 8.0,
            y: 6.0,
            scale: 1.0,
        }
    }

    #[test]
    fn the_standard_layout_leaves_room_for_the_panel() {
        let view = FieldView::standard(854, 480);
        let (x, _, width, height) = view.rect();
        assert_eq!(x, 8.0);
        assert!(view.scale > 0.5);
        assert!(view.panel_x() < 854.0);
        assert!(x + width < view.panel_x());
        assert!(height < 480.0);
    }

    #[test]
    fn drawing_a_run_changes_the_canvas() {
        let mut canvas = Canvas::new(600, 480);
        let blank = Canvas::new(600, 480);
        let mut run = Run::new(Kit::new(), 3);
        run.step(&RunInput {
            shot: true,
            ..RunInput::idle()
        });
        for _ in 0..40 {
            run.step(&RunInput::idle());
        }
        draw_field(&mut canvas, &view(), ui::GREEN);
        draw_run(&mut canvas, &run, &view(), None);
        draw_overlays(&mut canvas, &run, &view());
        assert_ne!(canvas.pixels(), blank.pixels());
    }

    #[test]
    fn a_boss_draws_with_its_bar_and_pips() {
        let mut canvas = Canvas::new(500, 480);
        let mut run = Run::new(Kit::new(), 3);
        run.stage_frame = run.stage().boss_frame();
        run.skip_to_boss();
        for _ in 0..3 {
            run.step(&RunInput::idle());
        }
        assert!(run.boss().is_some());
        draw_field(&mut canvas, &view(), ui::GOLD);
        draw_run(&mut canvas, &run, &view(), None);
        draw_overlays(&mut canvas, &run, &view());
    }

    #[test]
    fn homing_and_plain_shots_both_draw() {
        let mut canvas = Canvas::new(500, 480);
        let mut run = Run::new(Kit::new(), 3);
        run.bullets.push(Bullet::player_shot(
            Vec2::new(100.0, 300.0),
            Vec2::new(0.0, -8.0),
            10,
            ui::GAUGE,
        ));
        let mut homing = Bullet::player_shot(
            Vec2::new(120.0, 300.0),
            Vec2::new(1.0, -8.0),
            10,
            ui::GAUGE,
        );
        homing.homing = true;
        run.bullets.push(homing);
        draw_run(&mut canvas, &run, &view(), None);
    }

    #[test]
    fn every_shot_mode_draws_its_satellites() {
        let mut canvas = Canvas::new(500, 480);
        let mut run = Run::new(Kit::new(), 3);
        for mode in crate::stones::ShotMode::ALL {
            run.set_mode(mode);
            draw_run(&mut canvas, &run, &view(), None);
        }
    }

    #[test]
    fn a_tiny_canvas_still_renders() {
        let mut canvas = Canvas::new(64, 64);
        let run = Run::new(Kit::new(), 3);
        let view = FieldView::fitted(0.0, 0.0, 64.0, 64.0);
        draw_field(&mut canvas, &view, ui::BLUE);
        draw_run(&mut canvas, &run, &view, None);
        draw_overlays(&mut canvas, &run, &view);
    }
}
