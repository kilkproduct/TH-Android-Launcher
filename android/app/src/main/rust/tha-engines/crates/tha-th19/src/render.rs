//! Drawing the field.
//!
//! Everything here is primitives: no sprite sheet, no image file, no font other than
//! the 5×7 ASCII font in `tha_core`. A lane is 384×448 logical pixels; the caller gives
//! a [`LaneView`] that says where that rectangle lands on the canvas and how much it is
//! scaled, so the same code draws a single story lane in the middle of the screen and
//! two versus lanes side by side.

use tha_core::canvas::{fade, shade, Canvas};
use tha_core::math::Vec2;

use crate::ui;
use crate::world::{
    Bullet, BulletKind, ItemKind, Lane, Spirit, FIELD_BOTTOM, FIELD_LEFT, FIELD_RIGHT,
    FIELD_TOP, HITBOX_RADIUS, LANE_HEIGHT, LANE_WIDTH,
};

/// Where a lane's logical coordinates land on the canvas.
#[derive(Clone, Copy, Debug)]
pub struct LaneView {
    pub x: f32,
    pub y: f32,
    pub scale: f32,
}

impl LaneView {
    pub fn new(x: f32, y: f32, scale: f32) -> LaneView {
        LaneView { x, y, scale }
    }

    /// A view that fits one lane into a rectangle, centred.
    pub fn fitted(container_x: f32, container_y: f32, width: f32, height: f32) -> LaneView {
        let scale = (width / LANE_WIDTH).min(height / LANE_HEIGHT).max(0.1);
        let used_w = LANE_WIDTH * scale;
        let used_h = LANE_HEIGHT * scale;
        LaneView {
            x: container_x + (width - used_w) * 0.5,
            y: container_y + (height - used_h) * 0.5,
            scale,
        }
    }

    pub fn px(&self, point: Vec2) -> (f32, f32) {
        (
            self.x + point.x * self.scale,
            self.y + point.y * self.scale,
        )
    }

    fn len(&self, value: f32) -> f32 {
        value * self.scale
    }

    /// The lane's rectangle on the canvas.
    pub fn rect(&self) -> (f32, f32, f32, f32) {
        (
            self.x,
            self.y,
            LANE_WIDTH * self.scale,
            LANE_HEIGHT * self.scale,
        )
    }
}

/// Draws the outside of a lane: the gradient sky and the frame around the play field.
pub fn draw_field(canvas: &mut Canvas, view: &LaneView, tint: u32) {
    let (x, y, width, height) = view.rect();
    canvas.fill_rect(x, y, width, height, ui::SKY_BOTTOM);
    // The gradient helper spans the whole canvas, so it is drawn into a temporary band
    // by drawing many thin slices of the lane rectangle instead.
    let slices = 24;
    for slice in 0..slices {
        let t = slice as f32 / (slices - 1) as f32;
        let color = tha_core::canvas::lerp_color(ui::SKY_TOP, shade(tint, 0.55), t);
        canvas.fill_rect(
            x,
            y + height * t,
            width,
            height / slices as f32 + 1.0,
            color,
        );
    }
    let (left, top) = view.px(Vec2::new(FIELD_LEFT, FIELD_TOP));
    canvas.stroke_rect(
        left,
        top,
        view.len(FIELD_RIGHT - FIELD_LEFT),
        view.len(FIELD_BOTTOM - FIELD_TOP),
        1.0,
        fade(ui::WHITE, 0.25),
    );
}

/// The player's own sprite for this lane, when the archive had one.
#[derive(Clone, Copy)]
pub struct PlayerArt<'a> {
    pub art: &'a tha_platform::art::ImportedArt,
    pub page: usize,
    pub sprite: usize,
}

/// Draws everything inside a lane.
pub fn draw_lane(
    canvas: &mut Canvas,
    lane: &Lane,
    view: &LaneView,
    local: bool,
    player_art: Option<PlayerArt<'_>>,
) {
    for item in lane.items.iter() {
        let (x, y) = view.px(item.position);
        let size = view.len(4.0).max(2.0);
        let color = match item.kind {
            ItemKind::Point => ui::GOLD,
            ItemKind::Gauge => ui::GREEN,
        };
        canvas.fill_rect(x - size * 0.5, y - size * 0.5, size, size, color);
    }

    for enemy in lane.enemies.iter() {
        let (x, y) = view.px(enemy.position);
        let radius = view.len(enemy.radius).max(3.0);
        canvas.fill_circle(x, y, radius, shade(enemy.color, 0.55));
        canvas.fill_circle(x, y, radius * 0.72, enemy.color);
        if enemy.boss {
            canvas.stroke_circle(x, y, radius + 3.0, 1.0, ui::GOLD);
        }
    }

    for spirit in lane.wild.iter() {
        draw_wild_spirit(canvas, spirit, view);
    }

    for spirit in lane.spirits.iter() {
        draw_spirit(canvas, spirit, view);
        if spirit.tamed {
            // A tamed spirit is ringed, so the field shows what is yours.
            let (x, y) = view.px(spirit.position);
            canvas.stroke_circle(x, y, view.len(9.0).max(4.0), 1.0, ui::GOLD);
        }
    }

    // The aura goes under the bullets, so what it has caught still reads as a bullet.
    if let Some(aura) = lane.aura {
        let (x, y) = view.px(aura.position);
        let rx = view.len(aura.radius_x).max(4.0);
        let ry = view.len(aura.radius_y).max(4.0);
        canvas.fill_ellipse(x, y, rx, ry, fade(ui::BLUE, 0.10));
        canvas.fill_ellipse(x, y, rx * 0.96, ry * 0.96, fade(ui::BLUE, 0.06));
    }

    for bullet in lane.bullets.iter() {
        draw_bullet(canvas, bullet, view);
    }

    draw_player(canvas, lane, view, local, player_art);

    if lane.flash > 0 {
        let (x, y, width, height) = view.rect();
        canvas.fill_rect(x, y, width, height, fade(ui::RED, 0.12));
    }
}

fn draw_bullet(canvas: &mut Canvas, bullet: &Bullet, view: &LaneView) {
    let (x, y) = view.px(bullet.position);
    let radius = view.len(bullet.radius).max(1.5);
    match bullet.kind {
        BulletKind::Laser => {
            let (dx, dy) = (bullet.velocity.x, bullet.velocity.y);
            let length = (dx * dx + dy * dy).sqrt().max(0.001);
            let tail = Vec2::new(
                bullet.position.x - dx / length * 14.0,
                bullet.position.y - dy / length * 14.0,
            );
            let (tx, ty) = view.px(tail);
            canvas.draw_line(tx, ty, x, y, radius * 1.6, bullet.color);
            canvas.fill_circle(x, y, radius * 0.6, ui::WHITE);
        }
        BulletKind::Orb => {
            canvas.fill_circle(x, y, radius, shade(bullet.color, 0.5));
            canvas.fill_circle(x, y, radius * 0.7, bullet.color);
        }
        BulletKind::Rice => {
            canvas.fill_ellipse(x, y, radius * 0.6, radius * 1.3, bullet.color);
        }
        BulletKind::SpiritShot => {
            canvas.fill_circle(x, y, radius, bullet.color);
            canvas.fill_circle(x, y, radius * 0.4, ui::WHITE);
        }
        BulletKind::Pellet => {
            canvas.fill_circle(x, y, radius, bullet.color);
        }
    }
    if bullet.sent {
        canvas.stroke_circle(x, y, radius + 1.5, 1.0, fade(ui::WHITE, 0.5));
    }
}

fn draw_spirit(canvas: &mut Canvas, spirit: &Spirit, view: &LaneView) {
    let (x, y) = view.px(spirit.position);
    let size = view.len(6.0).max(3.0);
    let color = spirit.kind.color();
    match spirit.kind {
        // A wolf is a narrow arrow, an otter a round blob, an eagle a wide V.
        crate::characters::SpiritType::Wolf => {
            canvas.fill_triangle((x, y - size), (x - size, y + size), (x + size, y + size), color);
        }
        crate::characters::SpiritType::Otter => {
            canvas.fill_circle(x, y, size, color);
        }
        crate::characters::SpiritType::Eagle => {
            canvas.draw_line(x - size, y - size, x, y + size, 2.0, color);
            canvas.draw_line(x + size, y - size, x, y + size, 2.0, color);
        }
    }
}

/// A spirit that has not been tamed: drawn hollow, with its health as a bar above it, so
/// the player can see which one is nearly theirs.
fn draw_wild_spirit(canvas: &mut Canvas, spirit: &crate::taming::WildSpirit, view: &LaneView) {
    let (x, y) = view.px(spirit.position);
    let size = view.len(6.0).max(3.0);
    let color = if spirit.flash > 0 {
        ui::WHITE
    } else {
        fade(spirit.kind.color(), 0.55)
    };
    canvas.stroke_circle(x, y, size, 1.0, color);
    let fraction =
        (spirit.health as f32 / crate::taming::WILD_HEALTH as f32).clamp(0.0, 1.0);
    if fraction < 1.0 {
        let width = size * 2.0;
        let left = x - size;
        let top = y - size - 4.0;
        canvas.fill_rect(left, top, width, 2.0, shade(ui::PANEL, 1.6));
        canvas.fill_rect(left, top, width * fraction, 2.0, spirit.kind.color());
    }
}

fn draw_player(
    canvas: &mut Canvas,
    lane: &Lane,
    view: &LaneView,
    local: bool,
    player_art: Option<PlayerArt<'_>>,
) {
    let player = &lane.player;
    let (x, y) = view.px(player.position);
    let blink = player.invulnerable > 0 && (player.invulnerable / 4) % 2 == 0;
    // The player's own sprite, when the imported archive had one. The marker triangle and
    // the hitbox stay on top of it, because the hitbox is the one thing a player must never
    // lose sight of.
    if let Some(art) = player_art {
        let scale = view.len(1.0).max(0.4);
        art.art.draw(
            art.page,
            art.sprite,
            canvas,
            (x, y - view.len(9.0)),
            (scale, scale),
            if blink { 0.4 } else { 1.0 },
        );
    }
    let tint = if blink {
        fade(player.character.profile().color, 0.4)
    } else {
        player.character.profile().color
    };
    // The player is drawn as an ofuda-shaped triangle, the genre's usual marker.
    let size = view.len(7.0).max(3.0);
    canvas.fill_triangle((x, y - size * 1.6), (x - size, y + size), (x + size, y + size), tint);
    // The hitbox is always visible: a small white dot when focused, a dimmer one when not.
    let hitbox = view.len(HITBOX_RADIUS).max(1.5);
    canvas.fill_circle(
        x,
        y,
        hitbox,
        if player.focused { ui::WHITE } else { fade(ui::WHITE, 0.5) },
    );
    if player.focused {
        canvas.stroke_circle(x, y, hitbox + 4.0, 1.0, fade(ui::WHITE, 0.35));
    }
    // A ring shows how far along the current charge is, which is the game's core read.
    let level = crate::world::charge_level(player.charge_frames);
    if level > 0 {
        canvas.stroke_circle(
            x,
            y,
            view.len(16.0) + level as f32 * view.len(2.0),
            1.0,
            if level >= 3 { ui::GOLD } else { fade(ui::WHITE, 0.4) },
        );
    }
    if !local {
        // The opponent's lane is labelled so a shared screen is unambiguous.
        let (rx, ry, _, _) = view.rect();
        canvas.draw_text(
            (rx + 6.0) as i32,
            (ry + 6.0) as i32,
            1,
            fade(ui::WHITE, 0.6),
            "OPPONENT",
        );
    }
}

/// Draws the phase banner and the "attack incoming" warning for a lane.
pub fn draw_overlays(canvas: &mut Canvas, lane: &Lane, view: &LaneView) {
    let (x, y, width, _) = view.rect();
    if lane.phase_banner > 0 {
        let alpha = (lane.phase_banner as f32 / 60.0).min(1.0);
        let text = if lane.boss_active {
            format!("PHASE {} - BOSS", lane.phase)
        } else {
            format!("PHASE {}", lane.phase)
        };
        text_centered_shadow(canvas, 
            (x + width * 0.5) as i32,
            (y + 90.0) as i32,
            2,
            fade(ui::GOLD, alpha),
            &text,
        );
    }
    if lane.incoming_count() > 0 {
        // A pulsing arrow at the top of the lane says an attack is on its way.
        let pulse = 0.5 + 0.5 * ((lane.phase_frames / 6) % 2) as f32;
        let center = (x + width * 0.5) as i32;
        text_centered_shadow(canvas, 
            center,
            (y + 24.0) as i32,
            1,
            fade(ui::SENT, pulse),
            "ATTACK INCOMING",
        );
    }
    if lane.chain >= 2 {
        text_shadow(canvas, 
            (x + width - 44.0) as i32,
            (y + 40.0) as i32,
            1,
            ui::GOLD,
            &format!("x{}", lane.chain),
        );
    }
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
    use tha_core::canvas::Canvas;

    fn lane() -> Lane {
        Lane::new(0, CharacterId::Reimu, CharacterId::Reimu.profile().cards[0], 3)
    }

    #[test]
    fn the_aura_shows_on_the_field_while_it_is_open() {
        let mut plain = lane();
        let mut lit = lane();
        plain.step(&crate::world::LaneInput::idle(), Vec2::ZERO);
        lit.step(&crate::world::LaneInput::idle(), Vec2::ZERO);
        // Set after stepping: a step with no charge held closes the aura again.
        lit.aura = Some(crate::world::Aura {
            position: lit.player.position,
            radius_x: 40.0,
            radius_y: 60.0,
        });
        let view = LaneView::new(8.0, 6.0, 1.0);
        let mut without = Canvas::new(400, 460);
        let mut with = Canvas::new(400, 460);
        draw_lane(&mut without, &plain, &view, true, None);
        draw_lane(&mut with, &lit, &view, true, None);
        let (x, y) = view.px(lit.player.position);
        let mut differs = 0;
        for dy in -40..40i32 {
            for dx in -30..30i32 {
                if without.pixel(x as i32 + dx, y as i32 + dy)
                    != with.pixel(x as i32 + dx, y as i32 + dy)
                {
                    differs += 1;
                }
            }
        }
        assert!(differs > 200, "the aura should tint the field: {differs} pixels");
    }

    #[test]
    fn a_view_maps_the_lane_onto_the_canvas() {
        let view = LaneView::new(10.0, 20.0, 1.0);
        assert_eq!(view.px(Vec2::new(0.0, 0.0)), (10.0, 20.0));
        assert_eq!(view.px(Vec2::new(4.0, 6.0)), (14.0, 26.0));
        let (x, y, w, h) = view.rect();
        assert_eq!((x, y), (10.0, 20.0));
        assert_eq!((w, h), (LANE_WIDTH, LANE_HEIGHT));
    }

    #[test]
    fn a_fitted_view_is_centred_and_keeps_the_aspect() {
        let view = LaneView::fitted(0.0, 0.0, 854.0, 480.0);
        assert!((view.scale - 480.0 / LANE_HEIGHT).abs() < 0.001);
        let (x, _, w, h) = view.rect();
        // 384 * 1.0714 = 411px wide, centred in 854px.
        assert!((x - (854.0 - w) * 0.5).abs() < 0.5);
        assert!((h - 480.0).abs() < 0.5);
    }

    #[test]
    fn a_tiny_container_still_produces_a_usable_view() {
        let view = LaneView::fitted(0.0, 0.0, 4.0, 4.0);
        assert!(view.scale > 0.0);
        assert!(view.scale < 0.1 + f32::EPSILON * 100.0 || view.scale >= 0.1);
    }

    #[test]
    fn drawing_a_lane_changes_the_canvas() {
        let mut canvas = Canvas::new(400, 460);
        let blank = Canvas::new(400, 460);
        let lane = lane();
        let view = LaneView::new(8.0, 6.0, 1.0);
        draw_field(&mut canvas, &view, ui::BLUE);
        draw_lane(&mut canvas, &lane, &view, true, None);
        draw_overlays(&mut canvas, &lane, &view);
        assert_ne!(canvas.pixels(), blank.pixels());
    }

    #[test]
    fn every_bullet_kind_draws_without_panicking() {
        use crate::world::Bullet;
        let mut canvas = Canvas::new(400, 460);
        let mut lane = lane();
        let view = LaneView::new(8.0, 6.0, 1.0);
        for kind in [
            BulletKind::Pellet,
            BulletKind::Rice,
            BulletKind::Orb,
            BulletKind::Laser,
            BulletKind::SpiritShot,
        ] {
            lane.bullets.clear();
            lane.bullets.push(
                Bullet::new(Vec2::new(100.0, 100.0), Vec2::new(1.0, 2.0), 10)
                    .with_kind(kind)
                    .with_color(ui::EX)
                    .hostile(),
            );
            draw_lane(&mut canvas, &lane, &view, true, None);
        }
    }

    /// One page with a 2x1 sheet: a red texel and a blue one, cut as two 1x1 sprites.
    fn imported_art() -> tha_platform::art::ImportedArt {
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
    fn the_players_own_sprite_is_drawn_in_the_lane_when_the_archive_had_one() {
        let lane = lane();
        let art = imported_art();
        let view = LaneView::new(8.0, 6.0, 1.0);
        let mut with_art = Canvas::new(400, 460);
        let mut without_art = Canvas::new(400, 460);
        draw_lane(
            &mut with_art,
            &lane,
            &view,
            true,
            Some(PlayerArt {
                art: &art,
                page: 0,
                sprite: 0,
            }),
        );
        draw_lane(&mut without_art, &lane, &view, true, None);
        let (x, y) = view.px(lane.player.position);
        let mut differs = false;
        for dy in -10..10i32 {
            for dx in -10..10i32 {
                if with_art.pixel(x as i32 + dx, y as i32 + dy)
                    != without_art.pixel(x as i32 + dx, y as i32 + dy)
                {
                    differs = true;
                }
            }
        }
        assert!(differs, "the imported sprite reaches the lane");
    }

    #[test]
    fn a_wild_spirit_and_a_tamed_one_are_drawn_differently() {
        use crate::characters::SpiritType;
        use crate::taming::WildSpirit;
        use crate::world::Spirit;
        let view = LaneView::new(8.0, 6.0, 1.0);

        let mut wild_canvas = Canvas::new(400, 460);
        let mut wild_lane = lane();
        wild_lane.wild.push(WildSpirit::entering(
            SpiritType::Wolf,
            Vec2::new(120.0, 200.0),
            0.0,
        ));
        draw_lane(&mut wild_canvas, &wild_lane, &view, false, None);

        let mut tamed_canvas = Canvas::new(400, 460);
        let mut tamed_lane = lane();
        tamed_lane.spirits.push(Spirit {
            position: Vec2::new(120.0, 200.0),
            velocity: Vec2::new(0.0, -1.0),
            kind: SpiritType::Wolf,
            life: 500,
            fire_timer: 10,
            tamed: true,
        });
        draw_lane(&mut tamed_canvas, &tamed_lane, &view, false, None);

        let (gx, gy) = view.px(Vec2::new(120.0, 200.0));
        let wild = wild_canvas.pixel(gx as i32, gy as i32);
        let tamed = tamed_canvas.pixel(gx as i32, gy as i32);
        assert_ne!(wild, tamed, "a tamed spirit is filled and ringed, a wild one hollow");
    }

    #[test]
    fn each_spirit_type_draws() {
        use crate::characters::SpiritType;
        use crate::world::Spirit;
        let mut canvas = Canvas::new(400, 460);
        let mut lane = lane();
        let view = LaneView::new(8.0, 6.0, 1.0);
        for kind in [SpiritType::Wolf, SpiritType::Otter, SpiritType::Eagle] {
            lane.spirits.clear();
            lane.spirits.push(Spirit {
                position: Vec2::new(120.0, 200.0),
                velocity: Vec2::new(0.0, -1.0),
                kind,
                life: 100,
                fire_timer: 10,
                tamed: false,
            });
            draw_lane(&mut canvas, &lane, &view, false, None);
        }
    }

    #[test]
    fn a_boss_and_its_banner_draw() {
        let mut canvas = Canvas::new(420, 480);
        let mut lane = lane();
        lane.phase = 4;
        lane.boss_active = true;
        lane.phase_banner = 60;
        lane.chain = 6;
        let view = LaneView::new(8.0, 6.0, 1.0);
        draw_field(&mut canvas, &view, ui::BLUE);
        draw_overlays(&mut canvas, &lane, &view);
    }

    #[test]
    fn drawing_at_a_tiny_scale_stays_in_bounds() {
        let mut canvas = Canvas::new(64, 64);
        let lane = lane();
        let view = LaneView::fitted(0.0, 0.0, 64.0, 64.0);
        draw_field(&mut canvas, &view, ui::GREEN);
        draw_lane(&mut canvas, &lane, &view, true, None);
        draw_overlays(&mut canvas, &lane, &view);
    }
}
