//! Two-dimensional maths used by the engines.
//!
//! Screens are pixel-space with the origin at the top-left and `+y` pointing down,
//! which matches both the framebuffer and the original games' coordinate systems.
//! Positions are `f32`: sub-pixel motion matters for grazing and hitbox feel, and
//! all three engines were designed around a fractional play field.
//!
//! Determinism note: nothing here branches on NaN or uses `f32::mul_add`, so a
//! given sequence of operations produces identical bits on ARM64 and ARMv7. The
//! engines avoid `sin`/`cos` for *simulation* state where they can; where an angle
//! is needed, [`Vec2::from_angle`] is used and both engines drive it from the same
//! lookup-free path.

use core::ops::{Add, AddAssign, Div, Mul, Neg, Sub, SubAssign};

/// A 2D vector / point.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Vec2 {
    pub x: f32,
    pub y: f32,
}

impl Vec2 {
    pub const ZERO: Vec2 = Vec2 { x: 0.0, y: 0.0 };

    #[inline]
    pub const fn new(x: f32, y: f32) -> Vec2 {
        Vec2 { x, y }
    }

    #[inline]
    pub fn splat(v: f32) -> Vec2 {
        Vec2 { x: v, y: v }
    }

    #[inline]
    pub fn length_sq(self) -> f32 {
        self.x * self.x + self.y * self.y
    }

    #[inline]
    pub fn length(self) -> f32 {
        self.length_sq().sqrt()
    }

    #[inline]
    pub fn normalized(self) -> Vec2 {
        let len = self.length();
        if len > 1.0e-6 {
            Vec2 {
                x: self.x / len,
                y: self.y / len,
            }
        } else {
            Vec2::ZERO
        }
    }

    #[inline]
    pub fn dot(self, other: Vec2) -> f32 {
        self.x * other.x + self.y * other.y
    }

    /// Rotates 90 degrees clockwise in screen space (y down).
    #[inline]
    pub fn perpendicular(self) -> Vec2 {
        Vec2 {
            x: -self.y,
            y: self.x,
        }
    }

    #[inline]
    pub fn distance(self, other: Vec2) -> f32 {
        (self - other).length()
    }

    #[inline]
    pub fn distance_sq(self, other: Vec2) -> f32 {
        (self - other).length_sq()
    }

    #[inline]
    pub fn lerp(self, other: Vec2, t: f32) -> Vec2 {
        Vec2 {
            x: self.x + (other.x - self.x) * t,
            y: self.y + (other.y - self.y) * t,
        }
    }

    /// Angle in radians measured from `+x`, y down.
    #[inline]
    pub fn angle(self) -> f32 {
        self.y.atan2(self.x)
    }

    #[inline]
    pub fn from_angle(angle: f32, length: f32) -> Vec2 {
        Vec2 {
            x: angle.cos() * length,
            y: angle.sin() * length,
        }
    }

    #[inline]
    pub fn rotated(self, angle: f32) -> Vec2 {
        let (s, c) = angle.sin_cos();
        Vec2 {
            x: self.x * c - self.y * s,
            y: self.x * s + self.y * c,
        }
    }

    #[inline]
    pub fn clamped_length(self, max: f32) -> Vec2 {
        let len_sq = self.length_sq();
        if len_sq > max * max && len_sq > 1.0e-9 {
            let scale = max / len_sq.sqrt();
            Vec2 {
                x: self.x * scale,
                y: self.y * scale,
            }
        } else {
            self
        }
    }

    /// Rounds both components to whole pixels, for drawing.
    #[inline]
    pub fn rounded(self) -> Vec2 {
        Vec2 {
            x: self.x.round(),
            y: self.y.round(),
        }
    }
}

impl Add for Vec2 {
    type Output = Vec2;
    #[inline]
    fn add(self, other: Vec2) -> Vec2 {
        Vec2 {
            x: self.x + other.x,
            y: self.y + other.y,
        }
    }
}

impl AddAssign for Vec2 {
    #[inline]
    fn add_assign(&mut self, other: Vec2) {
        self.x += other.x;
        self.y += other.y;
    }
}

impl Sub for Vec2 {
    type Output = Vec2;
    #[inline]
    fn sub(self, other: Vec2) -> Vec2 {
        Vec2 {
            x: self.x - other.x,
            y: self.y - other.y,
        }
    }
}

impl SubAssign for Vec2 {
    #[inline]
    fn sub_assign(&mut self, other: Vec2) {
        self.x -= other.x;
        self.y -= other.y;
    }
}

impl Mul<f32> for Vec2 {
    type Output = Vec2;
    #[inline]
    fn mul(self, scalar: f32) -> Vec2 {
        Vec2 {
            x: self.x * scalar,
            y: self.y * scalar,
        }
    }
}

impl Mul<Vec2> for f32 {
    type Output = Vec2;
    #[inline]
    fn mul(self, vector: Vec2) -> Vec2 {
        Vec2 {
            x: self * vector.x,
            y: self * vector.y,
        }
    }
}

impl Div<f32> for Vec2 {
    type Output = Vec2;
    #[inline]
    fn div(self, scalar: f32) -> Vec2 {
        Vec2 {
            x: self.x / scalar,
            y: self.y / scalar,
        }
    }
}

impl Neg for Vec2 {
    type Output = Vec2;
    #[inline]
    fn neg(self) -> Vec2 {
        Vec2 {
            x: -self.x,
            y: -self.y,
        }
    }
}

/// An axis-aligned rectangle.
///
/// Two conventions live in this codebase and both are explicit: [`Rect::new`] takes
/// a top-left corner, while [`Rect::from_center`] takes the center. Hitboxes are
/// written from the center because fighters mirror when they face left.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Rect {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
}

impl Rect {
    /// Rectangle from its top-left corner.
    #[inline]
    pub const fn new(x: f32, y: f32, w: f32, h: f32) -> Rect {
        Rect { x, y, w, h }
    }

    /// Rectangle from its center point and full size.
    #[inline]
    pub fn from_center(cx: f32, cy: f32, w: f32, h: f32) -> Rect {
        Rect {
            x: cx - w * 0.5,
            y: cy - h * 0.5,
            w,
            h,
        }
    }

    #[inline]
    pub fn center(&self) -> Vec2 {
        Vec2::new(self.x + self.w * 0.5, self.y + self.h * 0.5)
    }

    #[inline]
    pub fn right(&self) -> f32 {
        self.x + self.w
    }

    #[inline]
    pub fn bottom(&self) -> f32 {
        self.y + self.h
    }

    #[inline]
    pub fn contains(&self, point: Vec2) -> bool {
        point.x >= self.x && point.x <= self.right() && point.y >= self.y && point.y <= self.bottom()
    }

    #[inline]
    pub fn intersects(&self, other: &Rect) -> bool {
        self.x < other.right()
            && self.right() > other.x
            && self.y < other.bottom()
            && self.bottom() > other.y
    }

    /// Rectangle mirrored horizontally about `pivot` — used when a fighter faces
    /// left, where every authored hitbox offset is written facing right.
    #[inline]
    pub fn mirrored_x(&self, pivot: f32) -> Rect {
        Rect {
            x: pivot - (self.x - pivot) - self.w,
            y: self.y,
            w: self.w,
            h: self.h,
        }
    }

    #[inline]
    pub fn translated(&self, delta: Vec2) -> Rect {
        Rect {
            x: self.x + delta.x,
            y: self.y + delta.y,
            w: self.w,
            h: self.h,
        }
    }

    #[inline]
    pub fn inflated(&self, amount: f32) -> Rect {
        Rect {
            x: self.x - amount,
            y: self.y - amount,
            w: self.w + amount * 2.0,
            h: self.h + amount * 2.0,
        }
    }
}

/// Circle/circle overlap, squared to avoid a square root.
#[inline]
pub fn circles_overlap(a: Vec2, ra: f32, b: Vec2, rb: f32) -> bool {
    let radius = ra + rb;
    a.distance_sq(b) <= radius * radius
}

/// Circle/point overlap, used for bullet hits on the player's tiny hitbox.
#[inline]
pub fn circle_contains(circle: Vec2, radius: f32, point: Vec2) -> bool {
    circle.distance_sq(point) <= radius * radius
}

/// Circle/rectangle overlap, used for bullets against enemy hulls.
#[inline]
pub fn circle_overlaps_rect(circle: Vec2, radius: f32, rect: &Rect) -> bool {
    let closest_x = if circle.x < rect.x {
        rect.x
    } else if circle.x > rect.right() {
        rect.right()
    } else {
        circle.x
    };
    let closest_y = if circle.y < rect.y {
        rect.y
    } else if circle.y > rect.bottom() {
        rect.bottom()
    } else {
        circle.y
    };
    let dx = circle.x - closest_x;
    let dy = circle.y - closest_y;
    dx * dx + dy * dy <= radius * radius
}

/// Shortest signed difference between two angles, in radians.
#[inline]
pub fn angle_delta(from: f32, to: f32) -> f32 {
    use core::f32::consts::PI;
    let mut delta = to - from;
    while delta > PI {
        delta -= PI * 2.0;
    }
    while delta < -PI {
        delta += PI * 2.0;
    }
    delta
}

/// Wraps a value into `[0, span)`, tolerating negative inputs.
#[inline]
pub fn wrap(value: f32, span: f32) -> f32 {
    if span <= 0.0 {
        return 0.0;
    }
    let mut v = value % span;
    if v < 0.0 {
        v += span;
    }
    v
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vec_length_and_normalise() {
        let v = Vec2::new(3.0, 4.0);
        assert_eq!(v.length(), 5.0);
        let n = v.normalized();
        assert!((n.length() - 1.0).abs() < 1.0e-5);
    }

    #[test]
    fn zero_vector_normalises_to_zero() {
        assert_eq!(Vec2::ZERO.normalized(), Vec2::ZERO);
    }

    #[test]
    fn rect_intersection_is_strict_about_edges() {
        let a = Rect::new(0.0, 0.0, 10.0, 10.0);
        let touching = Rect::new(10.0, 0.0, 10.0, 10.0);
        let overlapping = Rect::new(9.0, 0.0, 10.0, 10.0);
        assert!(!a.intersects(&touching));
        assert!(a.intersects(&overlapping));
        assert!(a.intersects(&a));
    }

    #[test]
    fn mirrored_rect_flips_around_pivot() {
        let r = Rect::new(10.0, 0.0, 4.0, 4.0);
        let mirrored = r.mirrored_x(0.0);
        assert_eq!(mirrored.x, -14.0);
        assert_eq!(mirrored.w, 4.0);
    }

    #[test]
    fn circle_rect_contact_at_corner() {
        let rect = Rect::new(0.0, 0.0, 10.0, 10.0);
        assert!(circle_overlaps_rect(Vec2::new(11.0, 11.0), 2.0, &rect));
        assert!(!circle_overlaps_rect(Vec2::new(13.0, 13.0), 2.0, &rect));
    }

    #[test]
    fn angle_delta_wraps() {
        use core::f32::consts::PI;
        assert!((angle_delta(3.0, -3.0) - (2.0 * PI - 6.0)).abs() < 1.0e-4);
    }

    #[test]
    fn clamped_length_limits_magnitude() {
        let v = Vec2::new(10.0, 0.0).clamped_length(3.0);
        assert!((v.length() - 3.0).abs() < 1.0e-5);
    }
}
