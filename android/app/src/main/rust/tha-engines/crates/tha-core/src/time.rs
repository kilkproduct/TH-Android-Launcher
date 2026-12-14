//! Fixed-step frame clock.
//!
//! The engines simulate at exactly 60 Hz. The host asks the clock when the next tick
//! is due and how many ticks to run; if the device stalls (thermal throttling, a
//! long garbage collection in the Kotlin layer) the clock reports a bounded catch-up
//! count instead of letting the simulation run away.
//!
//! Wall-clock time comes from [`std::time::Instant`]. The simulation never reads the
//! wall clock itself — only this type does — which keeps a frame's result a pure
//! function of the frame's inputs and makes TH19's lockstep netcode possible.

use std::time::{Duration, Instant};

/// Ticks that may be simulated back-to-back after a stall. Anything beyond this is
/// dropped (the frame counter still advances) so a slow device slows down rather
/// than teleporting the player.
pub const MAX_CATCH_UP_STEPS: u32 = 4;

/// A counter that converts wall time into 60 Hz ticks.
#[derive(Clone, Debug)]
pub struct FrameClock {
    tick: Duration,
    last: Instant,
    accumulator: Duration,
    frame: u64,
    dropped: u64,
}

impl FrameClock {
    /// Clock for `hz` ticks per second, starting now.
    pub fn new(hz: u32) -> FrameClock {
        let hz = if hz == 0 { 60 } else { hz };
        FrameClock {
            tick: Duration::from_nanos(1_000_000_000 / hz as u64),
            last: Instant::now(),
            accumulator: Duration::ZERO,
            frame: 0,
            dropped: 0,
        }
    }

    /// Advances the clock by however much wall time has passed and returns the
    /// number of ticks to simulate (0..=[`MAX_CATCH_UP_STEPS`]).
    pub fn advance(&mut self) -> u32 {
        let now = Instant::now();
        let elapsed = now.saturating_duration_since(self.last);
        self.last = now;
        // A suspend/resume gap must not produce minutes of catch-up.
        self.accumulator = self
            .accumulator
            .saturating_add(elapsed.min(self.tick * 4));
        let mut steps = 0;
        while self.accumulator >= self.tick && steps < MAX_CATCH_UP_STEPS {
            self.accumulator -= self.tick;
            steps += 1;
            self.frame += 1;
        }
        if self.accumulator >= self.tick {
            // Still behind: drop the backlog rather than simulating it.
            let backlog = self.accumulator.as_nanos() / self.tick.as_nanos();
            self.dropped += backlog as u64;
            self.accumulator = Duration::ZERO;
        }
        steps
    }

    /// Sleeps for the rest of the current tick. Used after a tick that rendered, to
    /// keep a fast device from spinning at maximum speed and draining the battery.
    pub fn sleep_until_next_tick(&self) {
        let now = Instant::now();
        let next = self.last + self.tick;
        if next > now {
            std::thread::sleep(next - now);
        }
    }

    /// Total ticks issued so far.
    pub fn frame(&self) -> u64 {
        self.frame
    }

    /// Ticks that were dropped because the device fell too far behind.
    pub fn dropped(&self) -> u64 {
        self.dropped
    }

    /// Forgets accumulated time (after a pause) so resuming does not fast-forward.
    pub fn reset(&mut self) {
        self.last = Instant::now();
        self.accumulator = Duration::ZERO;
    }

    /// Simulated seconds per tick.
    pub fn step_seconds(&self) -> f32 {
        self.tick.as_secs_f32()
    }
}

/// Converts milliseconds into whole ticks at 60 Hz, rounding up. Used by enemy and
/// stage scripts, which are written in milliseconds in the engines' data tables.
pub fn ms_to_ticks(milliseconds: u32) -> u32 {
    (milliseconds * 60 + 999) / 1000
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::thread::sleep;

    #[test]
    fn ms_to_ticks_rounds_up() {
        assert_eq!(ms_to_ticks(0), 0);
        assert_eq!(ms_to_ticks(1), 1);
        assert_eq!(ms_to_ticks(16), 1);
        assert_eq!(ms_to_ticks(17), 2);
        assert_eq!(ms_to_ticks(1000), 60);
    }

    #[test]
    fn idle_clock_reports_no_ticks() {
        let mut clock = FrameClock::new(60);
        assert_eq!(clock.advance(), 0);
        assert_eq!(clock.frame(), 0);
    }

    #[test]
    fn clock_issues_ticks_after_waiting() {
        let mut clock = FrameClock::new(60);
        sleep(Duration::from_millis(40));
        let steps = clock.advance();
        assert!(steps >= 2, "expected at least two ticks, got {}", steps);
        assert!(steps <= MAX_CATCH_UP_STEPS);
    }

    #[test]
    fn reset_discards_backlog() {
        let mut clock = FrameClock::new(60);
        sleep(Duration::from_millis(30));
        clock.reset();
        // After a reset the accumulated time is gone; a fresh advance cannot
        // simulate the pre-reset gap.
        let steps = clock.advance();
        assert!(steps <= 1);
    }

    #[test]
    fn step_seconds_is_one_sixtieth() {
        let clock = FrameClock::new(60);
        assert!((clock.step_seconds() - 1.0 / 60.0).abs() < 1.0e-6);
    }
}
