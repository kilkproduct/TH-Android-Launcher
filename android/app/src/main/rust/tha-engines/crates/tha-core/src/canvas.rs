//! Software RGBA framebuffer and the drawing primitives the engines use.
//!
//! Pixels are `u32` laid out as the bytes `R, G, B, A` in memory, which is what the
//! host hands to SDL as a streaming texture. `rgba(255, 0, 0, 255)` therefore looks
//! like `0xFF0000FF` on a little-endian device; use [`rgba`] rather than writing a
//! literal so the intent survives a reader switching endianness in their head.
//!
//! Every primitive clips. A hitbox that leaves the play field is normal in these
//! games (bullets spawn above the top edge), and the renderer must not panic or draw
//! outside its buffer because of it.
//!
//! The canvas is deliberately CPU-side: all three engines draw tens of thousands of
//! small shapes per second, and a full 640x480 RGBA blit is 1.2 MB per frame, which
//! is well within an ARM64 phone's bandwidth. Keeping rendering deterministic and
//! testable without a GL context is worth more here than a GPU sprite batcher.

use crate::font;

/// Packs RGBA bytes into a pixel value.
#[inline]
pub const fn rgba(red: u8, green: u8, blue: u8, alpha: u8) -> u32 {
    (red as u32) | ((green as u32) << 8) | ((blue as u32) << 16) | ((alpha as u32) << 24)
}

/// Packs an opaque colour.
#[inline]
pub const fn rgb(red: u8, green: u8, blue: u8) -> u32 {
    rgba(red, green, blue, 255)
}

/// Source-over blend of `src` onto `dst`, both in RGBA byte order.
#[inline]
pub fn blend(dst: u32, src: u32) -> u32 {
    let src_alpha = src >> 24;
    if src_alpha == 255 {
        return src;
    }
    if src_alpha == 0 {
        return dst;
    }
    let inv = 255 - src_alpha;
    let dst_alpha = dst >> 24;
    // Premultiplied-free approximation: blend the colour channels by source alpha and
    // keep the larger of the two alphas. The engines draw onto an opaque background,
    // so this is visually identical to full porter-duff and much cheaper.
    let blend_channel = |shift: u32| -> u32 {
        let s = (src >> shift) & 0xFF;
        let d = (dst >> shift) & 0xFF;
        ((s * src_alpha + d * inv) / 255) & 0xFF
    };
    let r = blend_channel(0);
    let g = blend_channel(8);
    let b = blend_channel(16);
    let a = core::cmp::max(src_alpha, dst_alpha);
    r | (g << 8) | (b << 16) | (a << 24)
}

/// Fades a colour towards transparent by `amount` (0..=1).
#[inline]
pub fn fade(color: u32, amount: f32) -> u32 {
    let amount = amount.clamp(0.0, 1.0);
    let alpha = ((color >> 24) & 0xFF) as f32 * (1.0 - amount);
    (color & 0x00FF_FFFF) | (((alpha as u32) & 0xFF) << 24)
}

/// Scales the colour channels of `color`, keeping alpha.
#[inline]
pub fn shade(color: u32, factor: f32) -> u32 {
    let factor = factor.clamp(0.0, 4.0);
    let scale = |shift: u32| -> u32 {
        let value = ((color >> shift) & 0xFF) as f32 * factor;
        (value.clamp(0.0, 255.0) as u32) & 0xFF
    };
    (color & 0xFF00_0000) | scale(0) | (scale(8) << 8) | (scale(16) << 16)
}

/// Colours used across the engines' menus so the three titles share one look for
/// chrome while their play fields stay distinct.
pub mod palette {
    pub const BLACK: u32 = 0xFF00_0000;
    pub const WHITE: u32 = 0xFFFF_FFFF;
    pub const INK: u32 = 0xFF10_1018;
    pub const PAPER: u32 = 0xFFF4_EFE2;
    pub const SHRINE_RED: u32 = 0xFF2B_1FA8;
    pub const GOLD: u32 = 0xFF3A_C8F0;
    pub const MUTED: u32 = 0xFF9A_9AA8;
}

/// An RGBA8 image as the game's files carry it, ready to be drawn from.
///
/// Kept apart from [`Canvas`] because it is read-only for a whole frame and may be large:
/// a texture page inside an ANM file is often 512x512 or bigger.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SpriteSheet {
    pub width: u32,
    pub height: u32,
    /// `width * height * 4` bytes of RGBA, top row first.
    pub rgba: Vec<u8>,
}

impl SpriteSheet {
    /// The colour of one pixel, or transparent black outside the sheet.
    pub fn pixel(&self, x: u32, y: u32) -> [u8; 4] {
        if x >= self.width || y >= self.height {
            return [0, 0, 0, 0];
        }
        let index = ((y as usize * self.width as usize) + x as usize) * 4;
        [
            self.rgba[index],
            self.rgba[index + 1],
            self.rgba[index + 2],
            self.rgba[index + 3],
        ]
    }
}

/// A CPU-side RGBA framebuffer.
#[derive(Clone, Debug)]
pub struct Canvas {
    width: u32,
    height: u32,
    pixels: Vec<u32>,
}

impl Canvas {
    /// Allocates an opaque black canvas.
    pub fn new(width: u32, height: u32) -> Canvas {
        let width = width.max(1);
        let height = height.max(1);
        Canvas {
            width,
            height,
            pixels: vec![palette::BLACK; (width as usize) * (height as usize)],
        }
    }

    pub fn width(&self) -> u32 {
        self.width
    }

    pub fn height(&self) -> u32 {
        self.height
    }

    pub fn pixels(&self) -> &[u32] {
        &self.pixels
    }

    /// Resizes to `width` x `height`, clearing to black. The host calls this when the
    /// display changes; engines keep their logical size and let the host letterbox, so
    /// this is only used at start-up.
    pub fn resize(&mut self, width: u32, height: u32) {
        let width = width.max(1);
        let height = height.max(1);
        if width == self.width && height == self.height {
            return;
        }
        self.width = width;
        self.height = height;
        self.pixels.resize((width as usize) * (height as usize), palette::BLACK);
        self.pixels.fill(palette::BLACK);
    }

    pub fn in_bounds(&self, x: i32, y: i32) -> bool {
        x >= 0 && y >= 0 && (x as u32) < self.width && (y as u32) < self.height
    }

    /// Raw pixel, or 0 outside the canvas.
    pub fn pixel(&self, x: i32, y: i32) -> u32 {
        if self.in_bounds(x, y) {
            self.pixels[(y as usize) * (self.width as usize) + (x as usize)]
        } else {
            0
        }
    }

    #[inline]
    fn index(&self, x: i32, y: i32) -> Option<usize> {
        if self.in_bounds(x, y) {
            Some((y as usize) * (self.width as usize) + (x as usize))
        } else {
            None
        }
    }

    /// Writes a pixel with alpha blending.
    #[inline]
    pub fn put(&mut self, x: i32, y: i32, color: u32) {
        if let Some(index) = self.index(x, y) {
            let alpha = color >> 24;
            if alpha == 255 {
                self.pixels[index] = color;
            } else if alpha > 0 {
                self.pixels[index] = blend(self.pixels[index], color);
            }
        }
    }

    /// Writes a pixel, replacing whatever was there.
    #[inline]
    pub fn set(&mut self, x: i32, y: i32, color: u32) {
        if let Some(index) = self.index(x, y) {
            self.pixels[index] = color;
        }
    }

    pub fn clear(&mut self, color: u32) {
        self.pixels.fill(color);
    }

    /// Fills the whole canvas with a vertical gradient from `top` to `bottom` between
    /// `y0` and `y1`; outside that range the nearest colour is used.
    pub fn vertical_gradient(&mut self, y0: f32, y1: f32, top: u32, bottom: u32) {
        let height = self.height as i32;
        let span = (y1 - y0).max(1.0);
        for y in 0..height {
            let t = ((y as f32 - y0) / span).clamp(0.0, 1.0);
            let color = lerp_color(top, bottom, t);
            let row = (y as usize) * (self.width as usize);
            let end = row + self.width as usize;
            self.pixels[row..end].fill(color);
        }
    }

    /// Fills a rectangle from its top-left corner.
    pub fn fill_rect(&mut self, x: f32, y: f32, w: f32, h: f32, color: u32) {
        self.fill_rect_i(
            x.round() as i32,
            y.round() as i32,
            w.round() as i32,
            h.round() as i32,
            color,
        );
    }

    /// Fills a rectangle given in whole pixels, clipping to the canvas.
    pub fn fill_rect_i(&mut self, x: i32, y: i32, w: i32, h: i32, color: u32) {
        if w <= 0 || h <= 0 {
            return;
        }
        let x0 = x.max(0);
        let y0 = y.max(0);
        let x1 = (x.saturating_add(w)).min(self.width as i32);
        let y1 = (y.saturating_add(h)).min(self.height as i32);
        if x0 >= x1 || y0 >= y1 {
            return;
        }
        let alpha = color >> 24;
        for row in y0..y1 {
            let base = (row as usize) * (self.width as usize);
            if alpha == 255 {
                let start = base + x0 as usize;
                let end = base + x1 as usize;
                self.pixels[start..end].fill(color);
            } else if alpha > 0 {
                for column in x0..x1 {
                    let index = base + column as usize;
                    self.pixels[index] = blend(self.pixels[index], color);
                }
            }
        }
    }

    /// Fills a rectangle centred on (`cx`, `cy`).
    pub fn fill_rect_centered(&mut self, cx: f32, cy: f32, w: f32, h: f32, color: u32) {
        self.fill_rect(cx - w * 0.5, cy - h * 0.5, w, h, color);
    }

    /// Draws a rectangle outline `thickness` pixels wide inside the given bounds.
    pub fn stroke_rect(&mut self, x: f32, y: f32, w: f32, h: f32, thickness: f32, color: u32) {
        let t = thickness.round().max(1.0) as i32;
        let xi = x.round() as i32;
        let yi = y.round() as i32;
        let wi = w.round() as i32;
        let hi = h.round() as i32;
        if wi <= 0 || hi <= 0 {
            return;
        }
        self.fill_rect_i(xi, yi, wi, t, color);
        self.fill_rect_i(xi, yi + hi - t, wi, t, color);
        self.fill_rect_i(xi, yi, t, hi, color);
        self.fill_rect_i(xi + wi - t, yi, t, hi, color);
    }

    /// Filled ellipse, used for bullets and body parts.
    pub fn fill_ellipse(&mut self, cx: f32, cy: f32, rx: f32, ry: f32, color: u32) {
        if rx <= 0.0 || ry <= 0.0 {
            return;
        }
        let min_y = (cy - ry).floor().max(0.0) as i32;
        let max_y = (cy + ry).ceil().min(self.height as f32 - 1.0) as i32;
        for y in min_y..=max_y {
            let dy = (y as f32 + 0.5 - cy) / ry;
            let inside = 1.0 - dy * dy;
            if inside <= 0.0 {
                continue;
            }
            let half = rx * inside.sqrt();
            let x0 = (cx - half).round() as i32;
            let x1 = (cx + half).round() as i32;
            if x1 >= x0 {
                self.fill_rect_i(x0, y, x1 - x0, 1, color);
            }
        }
    }

    #[inline]
    pub fn fill_circle(&mut self, cx: f32, cy: f32, radius: f32, color: u32) {
        self.fill_ellipse(cx, cy, radius, radius, color);
    }

    /// Circle outline, used for graze ranges, scopes and hit indicators.
    pub fn stroke_circle(&mut self, cx: f32, cy: f32, radius: f32, thickness: f32, color: u32) {
        if radius <= 0.0 {
            return;
        }
        let thickness = thickness.max(1.0);
        let inner = (radius - thickness).max(0.0);
        let min_y = (cy - radius).floor().max(0.0) as i32;
        let max_y = (cy + radius).ceil().min(self.height as f32 - 1.0) as i32;
        for y in min_y..=max_y {
            let dy = y as f32 + 0.5 - cy;
            let outer_sq = radius * radius - dy * dy;
            if outer_sq <= 0.0 {
                continue;
            }
            let outer = outer_sq.sqrt();
            let inner_sq = inner * inner - dy * dy;
            if inner_sq > 0.0 {
                let inner_half = inner_sq.sqrt();
                let left_end = (cx - outer).round() as i32;
                let left_start = (cx - inner_half).round() as i32;
                if left_start > left_end {
                    self.fill_rect_i(left_end, y, left_start - left_end, 1, color);
                }
                let right_start = (cx + inner_half).round() as i32;
                let right_end = (cx + outer).round() as i32;
                if right_end > right_start {
                    self.fill_rect_i(right_start, y, right_end - right_start, 1, color);
                }
            } else {
                let left = (cx - outer).round() as i32;
                let right = (cx + outer).round() as i32;
                if right >= left {
                    self.fill_rect_i(left, y, right - left, 1, color);
                }
            }
        }
    }

    /// Line with thickness, drawn with a Bresenham core plus a square brush so the
    /// result looks the same at any angle.
    pub fn draw_line(&mut self, x0: f32, y0: f32, x1: f32, y1: f32, thickness: f32, color: u32) {
        let mut x0i = x0.round() as i32;
        let mut y0i = y0.round() as i32;
        let x1i = x1.round() as i32;
        let y1i = y1.round() as i32;
        let thickness = thickness.round().max(1.0) as i32;
        let half = thickness / 2;
        let dx = (x1i - x0i).abs();
        let dy = (y1i - y0i).abs();
        let sx = if x0i < x1i { 1 } else { -1 };
        let sy = if y0i < y1i { 1 } else { -1 };
        let mut error = dx - dy;
        loop {
            self.fill_rect_i(x0i - half, y0i - half, thickness, thickness, color);
            if x0i == x1i && y0i == y1i {
                break;
            }
            let doubled = error * 2;
            if doubled > -dy {
                error -= dy;
                x0i += sx;
            }
            if doubled < dx {
                error += dx;
                y0i += sy;
            }
        }
    }

    /// Filled triangle by scanline, for arrowheads and crystal shapes.
    pub fn fill_triangle(&mut self, a: (f32, f32), b: (f32, f32), c: (f32, f32), color: u32) {
        let min_y = a.1.min(b.1).min(c.1).floor().max(0.0) as i32;
        let max_y = a
            .1
            .max(b.1)
            .max(c.1)
            .ceil()
            .min(self.height as f32 - 1.0) as i32;
        for y in min_y..=max_y {
            let scan = y as f32 + 0.5;
            let mut left = f32::MAX;
            let mut right = f32::MIN;
            let edges = [(a, b), (b, c), (c, a)];
            for (p0, p1) in edges {
                let (y0, y1) = (p0.1, p1.1);
                if (y0 <= scan && y1 >= scan) || (y1 <= scan && y0 >= scan) {
                    if (y1 - y0).abs() < 1.0e-6 {
                        let lo = p0.0.min(p1.0);
                        let hi = p0.0.max(p1.0);
                        left = left.min(lo);
                        right = right.max(hi);
                    } else {
                        let t = (scan - y0) / (y1 - y0);
                        let x = p0.0 + (p1.0 - p0.0) * t;
                        left = left.min(x);
                        right = right.max(x);
                    }
                }
            }
            if right > left {
                let x0 = left.round() as i32;
                let x1 = right.round() as i32;
                if x1 > x0 {
                    self.fill_rect_i(x0, y, x1 - x0, 1, color);
                }
            }
        }
    }

    /// Draws `text` with the built-in 5x7 font at `scale` (1 = 5x7 pixels).
    /// Draws one sprite out of a sheet, scaled and faded.
    ///
    /// The sheet is RGBA8 in the game's own byte order, top row first. `source` is
    /// `(x, y, width, height)` in sheet pixels and `target` is where its top-left corner
    /// lands. Scaling is nearest-neighbour on purpose: these are the game's pixel-art
    /// sprites and a filter would blur what the artist drew. `alpha` multiplies the
    /// sheet's own alpha, which is how ANM's `alpha` instruction fades a sprite; a
    /// negative scale flips that axis.
    pub fn draw_sprite(
        &mut self,
        sheet: &SpriteSheet,
        source: (f32, f32, f32, f32),
        target: (f32, f32),
        scale: (f32, f32),
        alpha: f32,
    ) {
        let (sx, sy, sw, sh) = source;
        let sw = sw.abs().round();
        let sh = sh.abs().round();
        let alpha = alpha.clamp(0.0, 1.0);
        if sw <= 0.0 || sh <= 0.0 || scale.0 == 0.0 || scale.1 == 0.0 || alpha == 0.0 {
            return;
        }
        let width = (sw * scale.0.abs()).round().max(1.0) as i32;
        let height = (sh * scale.1.abs()).round().max(1.0) as i32;
        let flip_x = scale.0 < 0.0;
        let flip_y = scale.1 < 0.0;
        let left = target.0.round() as i32;
        let top = target.1.round() as i32;
        let step_x = sw / width as f32;
        let step_y = sh / height as f32;
        let mut row_pixels = Vec::with_capacity(width as usize);
        for row in 0..height {
            let texel_y = if flip_y { height - 1 - row } else { row };
            let sheet_y = sy + (texel_y as f32 + 0.5) * step_y;
            row_pixels.clear();
            for column in 0..width {
                let texel_x = if flip_x { width - 1 - column } else { column };
                let sheet_x = sx + (texel_x as f32 + 0.5) * step_x;
                let [r, g, b, a] = sheet.pixel(sheet_x.max(0.0) as u32, sheet_y.max(0.0) as u32);
                if a == 0 {
                    continue;
                }
                let scaled = ((f32::from(a) * alpha) as u16) as u8;
                row_pixels.push((left + column, top + row, rgba(r, g, b, scaled)));
            }
            for (x, y, color) in row_pixels.drain(..) {
                if self.in_bounds(x, y) {
                    let existing = self.pixel(x, y);
                    self.set(x, y, blend(existing, color));
                }
            }
        }
    }

    pub fn draw_text(&mut self, x: i32, y: i32, scale: i32, color: u32, text: &str) {
        let scale = scale.max(1);
        let mut cursor = x;
        let mut first = true;
        for char in text.chars() {
            if !first {
                cursor += scale;
            }
            first = false;
            let glyph = font::glyph(char);
            for (row, bits) in glyph.iter().enumerate() {
                for column in 0..font::GLYPH_WIDTH {
                    let mask = 1u8 << (font::GLYPH_WIDTH - 1 - column);
                    if bits & mask != 0 {
                        self.fill_rect_i(
                            cursor + column as i32 * scale,
                            y + row as i32 * scale,
                            scale,
                            scale,
                            color,
                        );
                    }
                }
            }
            cursor += font::GLYPH_WIDTH as i32 * scale;
        }
    }

    /// Draws text with a one-pixel-offset shadow, which stays readable over a busy
    /// play field.
    pub fn draw_text_shadow(
        &mut self,
        x: i32,
        y: i32,
        scale: i32,
        color: u32,
        shadow: u32,
        text: &str,
    ) {
        let offset = scale.max(1);
        self.draw_text(x + offset, y + offset, scale, shadow, text);
        self.draw_text(x, y, scale, color, text);
    }

    /// Text centred horizontally in `[x, x + width]`.
    pub fn draw_text_centered(&mut self, center_x: i32, y: i32, scale: i32, color: u32, text: &str) {
        let width = Self::text_width(text, scale);
        self.draw_text(center_x - width / 2, y, scale, color, text);
    }

    pub fn draw_text_centered_shadow(
        &mut self,
        center_x: i32,
        y: i32,
        scale: i32,
        color: u32,
        shadow: u32,
        text: &str,
    ) {
        let width = Self::text_width(text, scale);
        self.draw_text_shadow(center_x - width / 2, y, scale, color, shadow, text);
    }

    /// Pixel width of `text` at `scale`.
    pub fn text_width(text: &str, scale: i32) -> i32 {
        let scale = scale.max(1);
        let characters = text.chars().count() as i32;
        if characters == 0 {
            0
        } else {
            font::text_width(text) as i32 * scale
        }
    }

    /// Draws a horizontal bar with an outline, used for gauges and health.
    pub fn draw_bar(
        &mut self,
        x: f32,
        y: f32,
        w: f32,
        h: f32,
        fill: f32,
        background: u32,
        foreground: u32,
        border: u32,
    ) {
        self.fill_rect(x, y, w, h, background);
        let clamped = fill.clamp(0.0, 1.0);
        if clamped > 0.0 {
            self.fill_rect(x, y, w * clamped, h, foreground);
        }
        self.stroke_rect(x, y, w, h, 1.0, border);
    }

    /// Adds a darkening vignette at the screen edges, used behind pause menus.
    pub fn dim(&mut self, amount: f32) {
        let amount = amount.clamp(0.0, 1.0);
        if amount <= 0.0 {
            return;
        }
        let alpha = (amount * 200.0) as u32;
        let overlay = alpha << 24;
        for pixel in self.pixels.iter_mut() {
            *pixel = blend(*pixel, overlay);
        }
    }
}

/// Linear interpolation between two colours, ignoring alpha differences.
pub fn lerp_color(a: u32, b: u32, t: f32) -> u32 {
    let t = t.clamp(0.0, 1.0);
    let channel = |shift: u32| -> u32 {
        let from = ((a >> shift) & 0xFF) as f32;
        let to = ((b >> shift) & 0xFF) as f32;
        ((from + (to - from) * t) as u32) & 0xFF
    };
    let alpha = if (a >> 24) > (b >> 24) { a >> 24 } else { b >> 24 };
    channel(0) | (channel(8) << 8) | (channel(16) << 16) | (alpha << 24)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pixel_round_trips_channel_order() {
        let mut canvas = Canvas::new(2, 2);
        canvas.put(0, 0, rgba(1, 2, 3, 255));
        let pixel = canvas.pixel(0, 0);
        assert_eq!(pixel & 0xFF, 1);
        assert_eq!((pixel >> 8) & 0xFF, 2);
        assert_eq!((pixel >> 16) & 0xFF, 3);
        assert_eq!(pixel >> 24, 255);
    }

    #[test]
    fn drawing_outside_the_canvas_is_clipped() {
        let mut canvas = Canvas::new(8, 8);
        canvas.fill_rect_i(-100, -100, 400, 400, palette::WHITE);
        assert_eq!(canvas.pixel(0, 0), palette::WHITE);
        canvas.fill_rect_i(-10, -10, 5, 5, palette::SHRINE_RED);
        assert_eq!(canvas.pixel(0, 0), palette::WHITE);
        canvas.put(-1, -1, palette::WHITE);
        canvas.put(1000, 1000, palette::WHITE);
        assert_eq!(canvas.pixel(-1, -1), 0);
    }

    #[test]
    fn transparent_pixels_leave_the_canvas_alone() {
        let mut canvas = Canvas::new(4, 4);
        canvas.clear(palette::BLACK);
        canvas.put(1, 1, rgba(255, 255, 255, 0));
        assert_eq!(canvas.pixel(1, 1), palette::BLACK);
    }

    #[test]
    fn half_transparent_white_brightens_black() {
        let mut canvas = Canvas::new(1, 1);
        canvas.clear(palette::BLACK);
        canvas.put(0, 0, rgba(255, 255, 255, 128));
        let pixel = canvas.pixel(0, 0);
        let value = pixel & 0xFF;
        assert!((100..=160).contains(&value), "blended to {}", value);
    }

    #[test]
    fn zero_size_rectangles_do_nothing() {
        let mut canvas = Canvas::new(4, 4);
        canvas.clear(palette::BLACK);
        canvas.fill_rect_i(1, 1, 0, 3, palette::WHITE);
        canvas.fill_rect_i(1, 1, 3, -2, palette::WHITE);
        assert!(canvas.pixels().iter().all(|pixel| *pixel == palette::BLACK));
    }

    #[test]
    fn circle_is_round_and_centred() {
        let mut canvas = Canvas::new(21, 21);
        canvas.clear(palette::BLACK);
        canvas.fill_circle(10.5, 10.5, 5.0, palette::WHITE);
        // Centre inked, and the disc is symmetric about the centre pixel pair.
        assert_eq!(canvas.pixel(10, 10), palette::WHITE);
        assert_eq!(canvas.pixel(10, 11), palette::WHITE);
        assert_eq!(canvas.pixel(6, 10), palette::WHITE);
        assert_eq!(canvas.pixel(15, 10), palette::WHITE);
        // One pixel outside the radius is not inked, in every direction.
        assert_eq!(canvas.pixel(5, 10), palette::BLACK);
        assert_eq!(canvas.pixel(16, 10), palette::BLACK);
        assert_eq!(canvas.pixel(10, 5), palette::BLACK);
        assert_eq!(canvas.pixel(10, 16), palette::BLACK);
        assert_eq!(canvas.pixel(3, 3), palette::BLACK);
    }

    #[test]
    fn stroke_circle_has_a_hole() {
        let mut canvas = Canvas::new(21, 21);
        canvas.clear(palette::BLACK);
        canvas.stroke_circle(10.5, 10.5, 6.0, 2.0, palette::WHITE);
        // Hollow inside, inked on the ring, empty outside it.
        assert_eq!(canvas.pixel(10, 10), palette::BLACK);
        assert_eq!(canvas.pixel(10, 5), palette::WHITE);
        assert_eq!(canvas.pixel(10, 15), palette::WHITE);
        assert_eq!(canvas.pixel(5, 10), palette::WHITE);
        assert_eq!(canvas.pixel(15, 10), palette::WHITE);
        assert_eq!(canvas.pixel(10, 2), palette::BLACK);
    }

    #[test]
    fn line_covers_both_endpoints() {
        let mut canvas = Canvas::new(10, 10);
        canvas.clear(palette::BLACK);
        canvas.draw_line(0.0, 0.0, 9.0, 9.0, 1.0, palette::WHITE);
        assert_eq!(canvas.pixel(0, 0), palette::WHITE);
        assert_eq!(canvas.pixel(9, 9), palette::WHITE);
        assert_eq!(canvas.pixel(5, 5), palette::WHITE);
    }

    #[test]
    fn triangle_fills_its_interior() {
        let mut canvas = Canvas::new(10, 10);
        canvas.clear(palette::BLACK);
        canvas.fill_triangle((0.0, 9.0), (9.0, 9.0), (4.5, 0.0), palette::WHITE);
        assert_eq!(canvas.pixel(4, 8), palette::WHITE);
        assert_eq!(canvas.pixel(0, 0), palette::BLACK);
    }

    #[test]
    fn text_draws_ink_and_advances() {
        let mut canvas = Canvas::new(40, 10);
        canvas.clear(palette::BLACK);
        canvas.draw_text(0, 0, 1, palette::WHITE, "A");
        assert_eq!(canvas.pixel(1, 0), palette::WHITE);
        assert_eq!(canvas.pixel(0, 0), palette::BLACK);
        assert_eq!(Canvas::text_width("AB", 2), (5 * 2 + 1) * 2);
        assert_eq!(Canvas::text_width("", 1), 0);
    }

    #[test]
    fn text_centred_is_symmetric() {
        let mut canvas = Canvas::new(64, 10);
        canvas.clear(palette::BLACK);
        canvas.draw_text_centered(32, 0, 1, palette::WHITE, "AB");
        let width = Canvas::text_width("AB", 1);
        let left = 32 - width / 2;
        // Ink appears, and none of it escapes the advance box the centring computed.
        let mut inked = 0;
        for x in 0..64 {
            let lit = canvas.pixel(x, 0) == palette::WHITE;
            if lit {
                inked += 1;
                assert!(
                    x >= left && x < left + width,
                    "ink at {} escaped the {}..{} box",
                    x,
                    left,
                    left + width
                );
            }
        }
        assert!(inked > 0, "the text drew nothing");
        // The two margins either side of the box are equal within the odd-pixel
        // remainder.
        assert!((left as i32 - (64 - (left + width)) as i32).abs() <= 1);
    }

    #[test]
    fn bars_clamp_their_fill() {
        let mut canvas = Canvas::new(20, 10);
        canvas.clear(palette::BLACK);
        canvas.draw_bar(0.0, 0.0, 20.0, 4.0, 2.0, palette::BLACK, palette::WHITE, palette::GOLD);
        assert_eq!(canvas.pixel(2, 2), palette::WHITE);
        assert_eq!(canvas.pixel(18, 2), palette::WHITE);
        canvas.clear(palette::BLACK);
        canvas.draw_bar(0.0, 0.0, 20.0, 4.0, -1.0, palette::BLACK, palette::WHITE, palette::GOLD);
        assert_eq!(canvas.pixel(2, 2), palette::BLACK);
    }

    #[test]
    fn gradient_interpolates_between_colours() {
        let mut canvas = Canvas::new(1, 10);
        canvas.vertical_gradient(0.0, 9.0, rgba(0, 0, 0, 255), rgba(255, 255, 255, 255));
        let top = canvas.pixel(0, 0) & 0xFF;
        let middle = canvas.pixel(0, 5) & 0xFF;
        let bottom = canvas.pixel(0, 9) & 0xFF;
        assert_eq!(top, 0);
        assert!(middle > 100 && middle < 160, "middle was {}", middle);
        assert_eq!(bottom, 255);
    }

    #[test]
    fn fade_and_shade_preserve_alpha_or_channels() {
        let color = rgba(200, 100, 50, 255);
        let faded = fade(color, 0.5);
        assert_eq!(faded >> 24, 127);
        assert_eq!(faded & 0xFF, 200);
        let darker = shade(color, 0.5);
        assert_eq!(darker & 0xFF, 100);
        assert_eq!((darker >> 8) & 0xFF, 50);
        assert_eq!(darker >> 24, 255);
    }

    #[test]
    fn dim_darkens_everything() {
        let mut canvas = Canvas::new(4, 4);
        canvas.clear(palette::WHITE);
        canvas.dim(1.0);
        let value = canvas.pixel(0, 0) & 0xFF;
        assert!(value < 120, "dimmed to {}", value);
    }

    #[test]
    fn resize_reallocates_and_clears() {
        let mut canvas = Canvas::new(4, 4);
        canvas.clear(palette::WHITE);
        canvas.resize(8, 6);
        assert_eq!(canvas.width(), 8);
        assert_eq!(canvas.height(), 6);
        assert!(canvas.pixels().iter().all(|pixel| *pixel == palette::BLACK));
    }

    #[test]
    fn lerp_color_moves_monotonically() {
        let a = rgb(0, 0, 0);
        let b = rgb(200, 100, 40);
        let quarter = lerp_color(a, b, 0.25);
        assert_eq!(quarter & 0xFF, 50);
        assert_eq!((quarter >> 8) & 0xFF, 25);
        assert_eq!((quarter >> 16) & 0xFF, 10);
    }

    #[test]
    fn a_sprite_is_drawn_from_its_sheet_at_its_own_size() {
        let sheet = SpriteSheet {
            width: 2,
            height: 1,
            rgba: vec![255, 0, 0, 255, 0, 0, 255, 255],
        };
        let mut canvas = Canvas::new(4, 2);
        canvas.draw_sprite(&sheet, (0.0, 0.0, 2.0, 1.0), (1.0, 0.0), (1.0, 1.0), 1.0);
        assert_eq!(canvas.pixel(1, 0) & 0xffffff, 0x0000ff, "first texel, red");
        assert_eq!(canvas.pixel(2, 0) & 0xffffff, 0xff0000, "second texel, blue");
        assert_eq!(canvas.pixel(0, 0), rgb(0, 0, 0), "nothing outside the sprite");
    }

    #[test]
    fn a_sprite_scales_up_and_down_by_whole_pixels() {
        let sheet = SpriteSheet { width: 2, height: 2, rgba: vec![255; 16] };
        let mut canvas = Canvas::new(8, 8);
        canvas.draw_sprite(&sheet, (0.0, 0.0, 2.0, 2.0), (0.0, 0.0), (2.0, 2.0), 1.0);
        assert_eq!(canvas.pixel(3, 3) & 0xff, 255, "a 2x2 sheet at x2 fills 4x4");
        assert_eq!(canvas.pixel(4, 4), rgb(0, 0, 0));
        canvas.draw_sprite(&sheet, (0.0, 0.0, 2.0, 2.0), (0.0, 4.0), (0.5, 0.5), 1.0);
        assert_eq!(canvas.pixel(0, 4) & 0xff, 255, "half scale still draws a pixel");
    }

    #[test]
    fn alpha_multiplies_the_sheets_own_alpha_and_a_negative_scale_flips() {
        let sheet = SpriteSheet {
            width: 2,
            height: 1,
            rgba: vec![255, 0, 0, 255, 0, 255, 0, 255],
        };
        let mut canvas = Canvas::new(4, 4);
        canvas.clear(rgb(0, 0, 0));
        canvas.draw_sprite(&sheet, (0.0, 0.0, 2.0, 1.0), (0.0, 0.0), (-1.0, 1.0), 0.5);
        // Flipped: the red texel lands at x = 1, blended at half alpha over black.
        let (r, _, _) = (canvas.pixel(1, 0) & 0xff, (canvas.pixel(1, 0) >> 8) & 0xff, (canvas.pixel(1, 0) >> 16) & 0xff);
        assert!((120..=135).contains(&r), "half alpha red, got {r}");
        let green = (canvas.pixel(0, 0) >> 8) & 0xff;
        assert!((120..=135).contains(&green), "green texel moved to x = 0, got {green}");
        assert_eq!((canvas.pixel(0, 0) >> 16) & 0xff, 0, "and it is green, not blue");
    }

    #[test]
    fn a_sprite_outside_the_canvas_is_clipped_rather_than_panicking() {
        let sheet = SpriteSheet { width: 2, height: 2, rgba: vec![255; 16] };
        let mut canvas = Canvas::new(2, 2);
        canvas.draw_sprite(&sheet, (0.0, 0.0, 2.0, 2.0), (-1.0, -1.0), (1.0, 1.0), 1.0);
        canvas.draw_sprite(&sheet, (0.0, 0.0, 2.0, 2.0), (5.0, 5.0), (1.0, 1.0), 1.0);
        canvas.draw_sprite(&sheet, (0.0, 0.0, 2.0, 2.0), (0.0, 0.0), (1.0, 1.0), 0.0);
    }
}
