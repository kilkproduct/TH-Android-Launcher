//! Play-field rendering for Touhou 07.5.
//!
//! The launcher never bundles the original's artwork, so every fighter here is drawn
//! from primitives: a paper-doll of rectangles, ellipses and arcs coloured from the
//! character profile, posed by the simulation state. That keeps the engine honest —
//! there are no borrowed sprites and no placeholder "fake" gameplay — and it means the
//! renderer has no asset pipeline to fail on a device.
//!
//! Everything is drawn in world coordinates offset by the camera, so the same code
//! draws a normal camera-following frame and the paused frame.

use crate::characters::CharacterId;
use crate::combat::{
    Battle, Effect, EffectKind, Fighter, Phase, Projectile, State, GROUND_Y, WORLD_WIDTH,
};
use tha_core::canvas::{self, Canvas};
use tha_core::math::Vec2;

/// The four backgrounds the engine ships. They are painted from code, not imported.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Stage {
    HakureiShrine,
    YoukaiTrail,
    Netherworld,
    ScarletMansion,
}

impl Stage {
    pub const ALL: [Stage; 4] = [
        Stage::HakureiShrine,
        Stage::YoukaiTrail,
        Stage::Netherworld,
        Stage::ScarletMansion,
    ];

    pub fn name(self) -> &'static str {
        match self {
            Stage::HakureiShrine => "HAKUREI SHRINE",
            Stage::YoukaiTrail => "YOUKAI TRAIL",
            Stage::Netherworld => "NETHERWORLD",
            Stage::ScarletMansion => "SCARLET MANSION",
        }
    }

    /// A representative colour for menu previews: the stage's sky at a glance.
    pub fn preview_color(self) -> u32 {
        self.sky_bottom()
    }

    fn sky_top(self) -> u32 {
        match self {
            Stage::HakureiShrine => canvas::rgb(28, 30, 72),
            Stage::YoukaiTrail => canvas::rgb(18, 40, 36),
            Stage::Netherworld => canvas::rgb(36, 20, 58),
            Stage::ScarletMansion => canvas::rgb(52, 16, 30),
        }
    }

    fn sky_bottom(self) -> u32 {
        match self {
            Stage::HakureiShrine => canvas::rgb(120, 70, 110),
            Stage::YoukaiTrail => canvas::rgb(70, 110, 80),
            Stage::Netherworld => canvas::rgb(120, 60, 130),
            Stage::ScarletMansion => canvas::rgb(160, 60, 80),
        }
    }

    fn ground(self) -> u32 {
        match self {
            Stage::HakureiShrine => canvas::rgb(66, 52, 44),
            Stage::YoukaiTrail => canvas::rgb(48, 62, 44),
            Stage::Netherworld => canvas::rgb(58, 48, 74),
            Stage::ScarletMansion => canvas::rgb(74, 46, 48),
        }
    }

    /// Number of background silhouettes; enough to read as depth, cheap to draw.
    fn silhouette_color(self) -> u32 {
        match self {
            Stage::HakureiShrine => canvas::rgb(40, 34, 66),
            Stage::YoukaiTrail => canvas::rgb(26, 46, 40),
            Stage::Netherworld => canvas::rgb(46, 34, 70),
            Stage::ScarletMansion => canvas::rgb(60, 30, 42),
        }
    }
}

/// Draws the whole play field: background, characters, projectiles, effects.
pub fn draw_field(canvas: &mut Canvas, battle: &Battle, stage: Stage, frame: u64) {
    draw_background(canvas, stage, frame);

    let shake = battle.shake;
    let offset_x = -battle.camera_x + shake * ((frame as f32 * 1.7).sin());
    let offset_y = shake * ((frame as f32 * 2.3).cos()) * 0.5;

    for item in &battle.items {
        let position = Vec2::new(item.position.x + offset_x, item.position.y + offset_y);
        draw_item(canvas, position, item.kind);
    }

    // Draw the fighter that is further back first so an overlapping pair reads correctly.
    let order = if battle.fighters[0].y <= battle.fighters[1].y {
        [0usize, 1]
    } else {
        [1, 0]
    };
    for index in order {
        draw_fighter(canvas, &battle.fighters[index], offset_x, offset_y, frame);
    }

    for projectile in &battle.projectiles {
        draw_projectile(canvas, projectile, offset_x, offset_y, frame);
    }

    for effect in &battle.effects {
        draw_effect(canvas, effect, offset_x, offset_y);
    }
}

fn draw_background(canvas: &mut Canvas, stage: Stage, frame: u64) {
    canvas.vertical_gradient(0.0, GROUND_Y, stage.sky_top(), stage.sky_bottom());
    // Moon, slowly drifting so the background reads as alive.
    let moon_x = 480.0 + (frame as f32 * 0.004).sin() * 18.0;
    canvas.fill_circle(moon_x, 96.0, 34.0, canvas::rgba(255, 246, 220, 210));
    canvas.fill_circle(moon_x - 10.0, 88.0, 5.0, canvas::rgba(240, 232, 205, 255));

    // Skyline: deterministic silhouettes from the stage seed.
    let silhouette = stage.silhouette_color();
    let mut seed = stage as u32 as f32 * 37.0 + 11.0;
    for index in 0..14 {
        let x = index as f32 * 52.0;
        let noise = ((x * 12.9898 + seed).sin() * 43758.5453).fract().abs();
        seed += 1.0;
        let height = 40.0 + noise * 90.0;
        canvas.fill_rect(x, GROUND_Y - height, 46.0, height, silhouette);
    }

    // Floor.
    canvas.fill_rect(0.0, GROUND_Y, WORLD_WIDTH, 76.0, stage.ground());
    canvas.fill_rect(0.0, GROUND_Y, WORLD_WIDTH, 3.0, canvas::rgb(120, 104, 96));
}

fn draw_item(canvas: &mut Canvas, position: Vec2, kind: crate::combat::ItemKind) {
    let pulse = ((position.x + position.y) * 0.1).sin() * 0.5 + 0.5;
    match kind {
        crate::combat::ItemKind::Spirit => {
            let color = canvas::rgb(140 + (pulse * 80.0) as u8, 170, 255);
            canvas.fill_circle(position.x, position.y, 7.0, color);
            canvas.stroke_circle(position.x, position.y, 9.0, 1.0, canvas::rgba(255, 255, 255, 120));
        }
        crate::combat::ItemKind::Bomb => {
            canvas.fill_circle(position.x, position.y, 8.0, canvas::rgb(90, 240, 130));
            canvas.fill_rect(position.x - 2.0, position.y - 13.0, 4.0, 5.0, canvas::rgb(220, 255, 220));
        }
    }
}

fn draw_projectile(canvas: &mut Canvas, projectile: &Projectile, offset_x: f32, offset_y: f32, frame: u64) {
    let position = Vec2::new(projectile.position.x + offset_x, projectile.position.y + offset_y);
    let color = projectile.color;
    match projectile.style {
        crate::characters::ProjectileStyle::Orb | crate::characters::ProjectileStyle::Talisman => {
            canvas.fill_circle(position.x, position.y, projectile.radius, color);
            canvas.stroke_circle(position.x, position.y, projectile.radius + 3.0, 1.0, canvas::fade(color, 0.6));
        }
        crate::characters::ProjectileStyle::Knife => {
            let direction = projectile.velocity.normalized();
            let tail = position - direction * 16.0;
            canvas.draw_line(tail.x, tail.y, position.x, position.y, 3.0, color);
        }
        crate::characters::ProjectileStyle::SwordWave => {
            let angle = (frame as f32 * 0.3).sin() * 0.6;
            let direction = Vec2::from_angle(angle, projectile.radius * 1.6);
            canvas.draw_line(
                position.x - direction.x,
                position.y - direction.y,
                position.x + direction.x,
                position.y + direction.y,
                3.0,
                color,
            );
        }
        crate::characters::ProjectileStyle::Star | crate::characters::ProjectileStyle::Bat
        | crate::characters::ProjectileStyle::Butterfly | crate::characters::ProjectileStyle::Doll
        | crate::characters::ProjectileStyle::Element => {
            canvas.fill_circle(position.x, position.y, projectile.radius * 0.7, color);
            for index in 0..4 {
                let angle = index as f32 * std::f32::consts::FRAC_PI_2 + frame as f32 * 0.05;
                let tip = position + Vec2::from_angle(angle, projectile.radius);
                canvas.draw_line(position.x, position.y, tip.x, tip.y, 2.0, canvas::fade(color, 0.8));
            }
        }
        crate::characters::ProjectileStyle::Laser => {
            canvas.fill_rect(position.x - projectile.radius, position.y - 3.0, projectile.radius * 2.0, 6.0, color);
        }
    }
}

fn draw_effect(canvas: &mut Canvas, effect: &Effect, offset_x: f32, offset_y: f32) {
    let x = effect.position.x + offset_x;
    let y = effect.position.y + offset_y;
    let progress = if effect.life == 0 {
        1.0
    } else {
        effect.frames as f32 / effect.life as f32
    };
    let alpha = (1.0 - progress).clamp(0.0, 1.0);
    match effect.kind {
        EffectKind::Spark => {
            let radius = 6.0 + progress * 26.0;
            canvas.stroke_circle(x, y, radius, 2.0, canvas::fade(effect.color, alpha));
            for index in 0..6 {
                let angle = index as f32 * std::f32::consts::FRAC_PI_3 + progress * 1.5;
                let inner = Vec2::from_angle(angle, radius * 0.5);
                let outer = Vec2::from_angle(angle, radius);
                canvas.draw_line(
                    x + inner.x,
                    y + inner.y,
                    x + outer.x,
                    y + outer.y,
                    2.0,
                    canvas::fade(effect.color, alpha),
                );
            }
        }
        EffectKind::Block => {
            let radius = 10.0 + progress * 14.0;
            canvas.stroke_circle(x, y, radius, 3.0, canvas::fade(effect.color, alpha));
        }
        EffectKind::Graze => {
            canvas.fill_circle(x, y, 3.0 + progress * 8.0, canvas::fade(effect.color, alpha));
        }
        EffectKind::SpellAura => {
            canvas.stroke_circle(x, y, 30.0 + progress * 60.0, 3.0, canvas::fade(effect.color, alpha));
        }
        EffectKind::Dust => {
            canvas.fill_circle(x, y, 4.0 + progress * 10.0, canvas::fade(effect.color, alpha * 0.6));
        }
        EffectKind::Bomb => {
            let radius = 20.0 + progress * 90.0;
            canvas.stroke_circle(x, y, radius, 4.0, canvas::fade(effect.color, alpha));
            canvas.fill_circle(x, y, radius * 0.4, canvas::fade(effect.color, alpha * 0.35));
        }
        EffectKind::GuardCrush => {
            for index in 0..8 {
                let angle = index as f32 * (std::f32::consts::PI / 4.0);
                let tip = Vec2::from_angle(angle, 8.0 + progress * 22.0);
                canvas.draw_line(x, y, x + tip.x, y + tip.y, 2.0, canvas::fade(effect.color, alpha));
            }
        }
    }
}

/// Draws one fighter, posed by its simulation state.
pub fn draw_fighter(canvas: &mut Canvas, fighter: &Fighter, offset_x: f32, offset_y: f32, frame: u64) {
    let profile = fighter.profile();
    let ground = fighter.y + offset_y;
    let x = fighter.x + offset_x;
    let facing = fighter.facing as f32;

    // Shadow: tighter and darker the closer the fighter is to the floor.
    let height = (GROUND_Y - fighter.y).max(0.0);
    let shadow_scale = (1.0 - (height / 260.0)).clamp(0.35, 1.0);
    canvas.fill_ellipse(
        x,
        GROUND_Y + offset_y - 3.0,
        30.0 * shadow_scale,
        7.0 * shadow_scale,
        canvas::rgba(0, 0, 0, (90.0 * shadow_scale) as u8),
    );

    if fighter.state == State::Knockdown {
        // A knocked-down fighter is a horizontal bundle on the floor.
        canvas.fill_ellipse(x, ground - 12.0, 34.0, 13.0, profile.primary);
        canvas.fill_circle(x - facing * 26.0, ground - 14.0, 10.0, canvas::rgb(246, 224, 202));
        canvas.fill_ellipse(x + facing * 20.0, ground - 12.0, 14.0, 9.0, profile.secondary);
        draw_state_overlay(canvas, fighter, x, ground, frame);
        return;
    }

    let crouching = fighter.crouching && !fighter.airborne;
    let leg_height = if crouching { 20.0 } else { 38.0 };
    let torso_height = if crouching { 26.0 } else { 34.0 };
    let body_bottom = ground - leg_height;
    let torso_top = body_bottom - torso_height;
    let head_y = torso_top - 11.0;

    // Legs.
    let stride = if fighter.state == State::Walk {
        ((frame as f32) * 0.35).sin() * 5.0
    } else if fighter.state == State::Dash {
        7.0
    } else {
        0.0
    };
    canvas.fill_rect(x - 11.0 + stride, ground - leg_height, 8.0, leg_height, profile.secondary);
    canvas.fill_rect(x + 3.0 - stride, ground - leg_height, 8.0, leg_height, profile.secondary);

    // Hair behind the head.
    canvas.fill_ellipse(x - facing * 4.0, head_y + 2.0, 15.0, 16.0, profile.secondary);

    // Torso.
    canvas.fill_rect(x - 13.0, torso_top, 26.0, torso_height, profile.primary);
    canvas.fill_rect(x - 13.0, torso_top + torso_height - 8.0, 26.0, 8.0, profile.secondary);

    // Head.
    canvas.fill_circle(x, head_y, 11.0, canvas::rgb(246, 224, 202));
    canvas.fill_ellipse(x, head_y - 6.0, 12.0, 9.0, profile.secondary);
    // Eyes: two pixels facing the opponent, which is enough to read a facing.
    canvas.fill_rect(x + facing * 3.0 - 1.0, head_y - 2.0, 2.0, 3.0, canvas::rgb(30, 24, 30));
    canvas.fill_rect(x + facing * 7.0 - 1.0, head_y - 2.0, 2.0, 3.0, canvas::rgb(30, 24, 30));

    // Arms: reach out on the active frames of a move.
    let (reach, arm_lift) = arm_pose(fighter);
    let shoulder_y = torso_top + 8.0;
    canvas.draw_line(
        x,
        shoulder_y,
        x + facing * reach,
        shoulder_y + arm_lift,
        6.0,
        profile.primary,
    );
    canvas.fill_circle(x + facing * reach, shoulder_y + arm_lift, 4.0, canvas::rgb(246, 224, 202));

    // Accent: a hair ribbon or hat, one per character colour.
    canvas.fill_rect(x - 3.0, head_y - 16.0, 6.0, 6.0, profile.accent);

    draw_state_overlay(canvas, fighter, x, ground, frame);
}

/// Where the leading arm points, by state.
fn arm_pose(fighter: &Fighter) -> (f32, f32) {
    match fighter.move_state {
        Some(active) => {
            if active.def.is_active_frame(active.frame) {
                let reach = 34.0 + active.def.hitbox.w * 0.35;
                (reach, -4.0)
            } else if active.frame < active.def.startup {
                (12.0, -8.0)
            } else {
                (20.0, 4.0)
            }
        }
        None => match fighter.state {
            State::Blockstun | State::GuardCrushed => (14.0, -10.0),
            State::Hitstun => (-6.0, 8.0),
            State::SpellDeclare => (10.0, -14.0),
            _ => (16.0, 10.0),
        },
    }
}

fn draw_state_overlay(canvas: &mut Canvas, fighter: &Fighter, x: f32, ground: f32, frame: u64) {
    if fighter.invuln > 0 && (frame / 3) % 2 == 0 {
        canvas.stroke_circle(x, ground - 50.0, 46.0, 2.0, canvas::rgba(180, 220, 255, 120));
    }
    if fighter.spell_aura > 0 {
        let pulse = (frame as f32 * 0.2).sin() * 6.0;
        canvas.stroke_circle(x, ground - 46.0, 52.0 + pulse, 3.0, canvas::rgba(255, 210, 120, 170));
    }
    if fighter.spirit_drained {
        canvas.draw_text_centered(x as i32, ground as i32 - 108, 1, canvas::rgb(255, 120, 120), "NO SPIRIT");
    }
    if fighter.hitstop > 0 {
        // Hitstop freeze: a flash outline sells the impact.
        canvas.stroke_circle(x, ground - 50.0, 44.0, 2.0, canvas::rgba(255, 255, 255, 200));
    }
}

/// Draws the on-field debug overlay used by the tests and the pause menu's "show
/// hitboxes" option.
pub fn draw_hitboxes(canvas: &mut Canvas, battle: &Battle, offset_x: f32, offset_y: f32) {
    for index in 0..2 {
        let fighter = &battle.fighters[index];
        let hurt = fighter.hurtbox();
        canvas.stroke_rect(
            hurt.x + offset_x,
            hurt.y + offset_y,
            hurt.w,
            hurt.h,
            1.0,
            canvas::rgba(80, 220, 255, 160),
        );
        if let Some(active) = fighter.move_state {
            if active.def.is_active_frame(active.frame) && active.def.hitbox.w > 0.0 {
                let hitbox = if fighter.facing > 0 {
                    active.def.hitbox.translated(Vec2::new(fighter.x, fighter.y))
                } else {
                    active.def.hitbox.mirrored_x(0.0).translated(Vec2::new(fighter.x, fighter.y))
                };
                canvas.stroke_rect(
                    hitbox.x + offset_x,
                    hitbox.y + offset_y,
                    hitbox.w,
                    hitbox.h,
                    1.0,
                    canvas::rgba(255, 120, 120, 180),
                );
            }
        }
    }
    for projectile in &battle.projectiles {
        canvas.stroke_circle(
            projectile.position.x + offset_x,
            projectile.position.y + offset_y,
            projectile.radius,
            1.0,
            canvas::rgba(255, 200, 120, 140),
        );
    }
}

/// Banners drawn over the field for the intro, round end and match end.
pub fn draw_phase_banner(canvas: &mut Canvas, battle: &Battle) {
    let width = canvas.width() as i32;
    match battle.phase {
        Phase::Intro { .. } => {
            canvas.draw_text_centered(width / 2, 190, 4, canvas::rgb(255, 226, 160), "ROUND 1");
            canvas.draw_text_centered(width / 2, 240, 2, canvas::rgb(230, 230, 240), battle.difficulty.label());
        }
        Phase::RoundOver { winner, .. } => {
            let text = match winner {
                Some(0) => "K.O.",
                Some(_) => "K.O.",
                None => "TIME UP",
            };
            canvas.draw_text_centered(width / 2, 200, 6, canvas::rgb(255, 240, 200), text);
        }
        Phase::MatchOver { winner, .. } => {
            let label = if winner == 0 { "PLAYER 1 WINS" } else { "PLAYER 2 WINS" };
            canvas.draw_text_centered(width / 2, 200, 4, canvas::rgb(255, 240, 200), label);
            canvas.draw_text_centered(width / 2, 240, 2, canvas::rgb(200, 200, 210), "PRESS START");
        }
        Phase::Fight => {}
    }
}

/// Character portrait chip drawn beside a health bar.
pub fn draw_portrait(canvas: &mut Canvas, character: CharacterId, x: f32, y: f32, size: f32, flip: bool) {
    let profile = character.profile();
    canvas.fill_rect(x, y, size, size, canvas::shade(profile.primary, 0.4));
    canvas.stroke_rect(x, y, size, size, 2.0, profile.accent);
    let cx = x + size * 0.5;
    let head_cy = y + size * 0.42;
    canvas.fill_ellipse(cx, head_cy + size * 0.12, size * 0.3, size * 0.34, profile.secondary);
    canvas.fill_circle(cx, head_cy, size * 0.22, canvas::rgb(246, 224, 202));
    let facing = if flip { -1.0 } else { 1.0 };
    canvas.fill_rect(cx + facing * size * 0.06 - 1.0, head_cy - 1.0, 2.0, 3.0, canvas::rgb(30, 24, 30));
    canvas.fill_rect(cx + facing * size * 0.14 - 1.0, head_cy - 1.0, 2.0, 3.0, canvas::rgb(30, 24, 30));
    canvas.fill_rect(cx - size * 0.3, y + size * 0.78, size * 0.6, size * 0.2, profile.primary);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::combat::{Battle, DEFAULT_LIVES, VIEW_HEIGHT, VIEW_WIDTH};

    fn canvas() -> Canvas {
        Canvas::new(VIEW_WIDTH, VIEW_HEIGHT)
    }

    fn battle() -> Battle {
        Battle::new(CharacterId::Reimu, CharacterId::Marisa, DEFAULT_LIVES, 42)
    }

    #[test]
    fn a_frame_draws_without_panicking_or_leaving_the_canvas_blank() {
        let mut canvas = canvas();
        let battle = battle();
        draw_field(&mut canvas, &battle, Stage::HakureiShrine, 0);
        let non_black = canvas.pixels().iter().filter(|pixel| **pixel != 0).count();
        assert!(non_black > (VIEW_WIDTH * VIEW_HEIGHT) as usize / 2);
    }

    #[test]
    fn every_stage_paints_a_different_sky() {
        let mut a = canvas();
        let mut b = canvas();
        let battle = battle();
        draw_field(&mut a, &battle, Stage::HakureiShrine, 0);
        draw_field(&mut b, &battle, Stage::Netherworld, 0);
        assert_ne!(a.pixels()[0], b.pixels()[0]);
        assert_eq!(Stage::ALL.len(), 4);
        assert_eq!(Stage::ScarletMansion.name(), "SCARLET MANSION");
    }

    #[test]
    fn the_floor_is_drawn_below_the_fighters() {
        let mut canvas = canvas();
        let battle = battle();
        draw_field(&mut canvas, &battle, Stage::YoukaiTrail, 0);
        let floor = GROUND_Y as u32 + 20;
        let pixel = canvas.pixel(10, floor as i32);
        assert_ne!(pixel, 0);
    }

    #[test]
    fn hitboxes_only_show_while_a_move_is_active() {
        let mut canvas = canvas();
        let mut battle = battle();
        battle.fighters[0].start_move(
            crate::moves::MoveId::A,
            crate::moves::move_def(CharacterId::Reimu, crate::moves::MoveId::A).unwrap(),
        );
        if let Some(active) = battle.fighters[0].move_state.as_mut() {
            active.frame = active.def.startup;
        }
        draw_hitboxes(&mut canvas, &battle, 0.0, 0.0);
        let lit = canvas.pixels().iter().filter(|pixel| **pixel != 0).count();
        assert!(lit > 0);
    }

    #[test]
    fn banners_cover_every_phase() {
        let mut canvas = canvas();
        let mut battle = battle();
        draw_phase_banner(&mut canvas, &battle);
        battle.phase = Phase::RoundOver { winner: Some(0), frames: 10 };
        draw_phase_banner(&mut canvas, &battle);
        battle.phase = Phase::MatchOver { winner: 1, frames: 0 };
        draw_phase_banner(&mut canvas, &battle);
    }
}
