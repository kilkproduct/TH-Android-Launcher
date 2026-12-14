//! Deterministic pseudo-random numbers.
//!
//! xoshiro128** with 32-bit state, chosen because it is tiny, allocation-free and
//! bit-identical on ARM64 and ARMv7 (only integer operations). Every engine owns its
//! own [`Rng`] and seeds it from its save slot, so a recorded input trace replays to
//! the same run — the same property TH19's netplay relies on to keep two devices in
//! lockstep.

/// Deterministic 32-bit generator (xoshiro128**).
#[derive(Clone, Debug)]
pub struct Rng {
    state: [u32; 4],
}

impl Rng {
    /// Creates a generator from a 64-bit seed. All-zero state is rejected because
    /// xoshiro cannot leave it.
    pub fn new(seed: u64) -> Rng {
        let mut rng = Rng {
            state: [
                seed as u32,
                (seed >> 32) as u32,
                0x9E37_79B9,
                0x243F_6A88,
            ],
        };
        if rng.state.iter().all(|&word| word == 0) {
            rng.state = [0x1234_5678, 0x9ABC_DEF0, 0x0FED_CBA9, 0x8765_4321];
        }
        // Warm up so close seeds diverge immediately.
        for _ in 0..8 {
            rng.next_u32();
        }
        rng
    }

    /// Seed used when a save file carries no seed (first launch).
    pub fn seed_from_time(nanos: u128) -> u64 {
        let low = nanos as u64;
        let high = (nanos >> 64) as u64;
        low ^ high.rotate_left(17) ^ 0xA5A5_5A5A_D3C1_B2E4
    }

    #[inline]
    pub fn next_u32(&mut self) -> u32 {
        let result = self.state[1].wrapping_mul(5).rotate_left(7).wrapping_mul(9);
        let t = self.state[1] << 9;
        self.state[2] ^= self.state[0];
        self.state[3] ^= self.state[1];
        self.state[1] ^= self.state[2];
        self.state[0] ^= self.state[3];
        self.state[2] ^= t;
        self.state[3] = self.state[3].rotate_left(11);
        result
    }

    /// Uniform float in `[0, 1)`.
    #[inline]
    pub fn next_f32(&mut self) -> f32 {
        let bits = self.next_u32() >> 8;
        (bits as f32) * (1.0 / 16_777_216.0)
    }

    /// Uniform float in `[min, max)`.
    #[inline]
    pub fn range_f32(&mut self, min: f32, max: f32) -> f32 {
        min + (max - min) * self.next_f32()
    }

    /// Uniform integer in `[min, max]` inclusive.
    #[inline]
    pub fn range_i32(&mut self, min: i32, max: i32) -> i32 {
        if max <= min {
            return min;
        }
        let span = (max - min + 1) as u32;
        min + (self.next_u32() % span) as i32
    }

    /// True with probability `chance` (clamped to `[0, 1]`).
    #[inline]
    pub fn chance(&mut self, chance: f32) -> bool {
        if chance <= 0.0 {
            false
        } else if chance >= 1.0 {
            true
        } else {
            self.next_f32() < chance
        }
    }

    /// Symmetric noise in `[-amount, amount]`.
    #[inline]
    pub fn signed(&mut self, amount: f32) -> f32 {
        self.range_f32(-amount, amount)
    }

    /// Picks an index in `[0, len)`; returns 0 for an empty slice.
    #[inline]
    pub fn index(&mut self, len: usize) -> usize {
        if len == 0 {
            0
        } else {
            (self.next_u32() as usize) % len
        }
    }

    /// The current 128-bit state, for save files and desync dumps.
    pub fn state(&self) -> [u32; 4] {
        self.state
    }

    /// Restores a previously saved state. All-zero states are rejected (and
    /// replaced by the default seed) so a corrupted save cannot freeze the game.
    pub fn restore(&mut self, state: [u32; 4]) {
        if state.iter().all(|&word| word == 0) {
            *self = Rng::new(0x5EED_1234_ABCD_0001);
        } else {
            self.state = state;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn same_seed_same_sequence() {
        let mut a = Rng::new(42);
        let mut b = Rng::new(42);
        for _ in 0..1000 {
            assert_eq!(a.next_u32(), b.next_u32());
        }
    }

    #[test]
    fn different_seeds_diverge() {
        let mut a = Rng::new(1);
        let mut b = Rng::new(2);
        let mut equal = 0;
        for _ in 0..100 {
            if a.next_u32() == b.next_u32() {
                equal += 1;
            }
        }
        assert_eq!(equal, 0);
    }

    #[test]
    fn floats_stay_in_range() {
        let mut rng = Rng::new(7);
        for _ in 0..10_000 {
            let v = rng.next_f32();
            assert!((0.0..1.0).contains(&v));
        }
    }

    #[test]
    fn integer_range_is_inclusive() {
        let mut rng = Rng::new(9);
        let mut seen_min = false;
        let mut seen_max = false;
        for _ in 0..5000 {
            let v = rng.range_i32(3, 5);
            assert!((3..=5).contains(&v));
            seen_min |= v == 3;
            seen_max |= v == 5;
        }
        assert!(seen_min && seen_max);
    }

    #[test]
    fn chance_extremes() {
        let mut rng = Rng::new(11);
        assert!(!rng.chance(0.0));
        assert!(rng.chance(1.0));
    }

    #[test]
    fn zero_seed_does_not_produce_zero_state() {
        let mut rng = Rng::new(0);
        let mut any_nonzero = false;
        for _ in 0..16 {
            any_nonzero |= rng.next_u32() != 0;
        }
        assert!(any_nonzero);
    }

    #[test]
    fn restore_zero_state_falls_back() {
        let mut rng = Rng::new(1);
        rng.restore([0, 0, 0, 0]);
        assert_ne!(rng.state(), [0, 0, 0, 0]);
    }
}
