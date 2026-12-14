//! Motion-input recognition.
//!
//! Touhou 07.5 uses the genre's numpad notation: `236A` means down, down-forward,
//! forward then the A button. On a keyboard those diagonals arrive as two keys held at
//! once, and on a touch screen they arrive as a stick direction, so the buffer records
//! *digits* (1-9) rather than keys, one entry per frame.
//!
//! The matcher is deliberately lenient in the ways that make a fighting game feel fair
//! and strict in the ways that matter:
//!
//! * extra directions between the required ones are allowed (`2, 3, 6, 3, 6` still
//!   contains `236`), because players overshoot;
//! * the whole motion must finish inside a per-motion window, and the last required
//!   direction must be recent when the button is pressed, so an old quarter-circle does
//!   not fire a special a second later;
//! * repeated or neutral frames are ignored, so holding a direction does not count as
//!   having pressed it twice — except for double-taps, which is what they are for.
//!
//! Everything here is pure and frame-based, so it is tested without a device.

use crate::characters::{ButtonStrength, Motion};
use tha_core::input::button;

/// Frames of history kept. A half-circle (five directions) has a 30-frame window, so
/// this is comfortably more than any input needs.
pub const HISTORY_FRAMES: u64 = 96;

/// One recorded frame.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
struct Sample {
    frame: u64,
    digit: u8,
    buttons: u32,
}

/// Rolling input history and the matchers that read it.
#[derive(Clone, Debug, Default)]
pub struct CommandBuffer {
    samples: Vec<Sample>,
}

impl CommandBuffer {
    pub fn new() -> CommandBuffer {
        CommandBuffer {
            samples: Vec::with_capacity(HISTORY_FRAMES as usize),
        }
    }

    /// Records one frame. Frames older than [`HISTORY_FRAMES`] are dropped.
    pub fn record(&mut self, frame: u64, digit: u8, buttons: u32) {
        self.samples.push(Sample {
            frame,
            digit: digit.clamp(1, 9),
            buttons,
        });
        while let Some(oldest) = self.samples.first() {
            // The newest sample counts as frame 0 of the history, so a full buffer holds
            // exactly `HISTORY_FRAMES` entries.
            if frame.saturating_sub(oldest.frame) >= HISTORY_FRAMES {
                self.samples.remove(0);
            } else {
                break;
            }
        }
    }

    pub fn clear(&mut self) {
        self.samples.clear();
    }

    pub fn len(&self) -> usize {
        self.samples.len()
    }

    pub fn is_empty(&self) -> bool {
        self.samples.is_empty()
    }

    /// The newest recorded digit, or 5 (neutral) when nothing is buffered.
    pub fn last_digit(&self) -> u8 {
        self.samples.last().map(|sample| sample.digit).unwrap_or(5)
    }

    /// Frames to allow for a motion of `steps` directions.
    pub fn window_for(steps: usize) -> u64 {
        10 + 4 * steps as u64
    }

    /// Compressed direction history inside `window`: neutral frames and repeats
    /// removed, oldest first.
    fn compressed(&self, frame: u64, window: u64) -> Vec<(u64, u8)> {
        let mut out: Vec<(u64, u8)> = Vec::with_capacity(self.samples.len());
        for sample in &self.samples {
            if sample.frame + window < frame {
                continue;
            }
            if sample.digit == 5 {
                continue;
            }
            match out.last() {
                Some((_, digit)) if *digit == sample.digit => {}
                _ => out.push((sample.frame, sample.digit)),
            }
        }
        out
    }

    /// Whether `motion` was completed ending at `frame`.
    pub fn motion_completed(&self, motion: Motion, frame: u64) -> bool {
        let sequence = motion.sequence();
        let window = Self::window_for(sequence.len());
        let history = self.compressed(frame, window);
        if history.is_empty() {
            return false;
        }
        // The last required direction has to be recent, or an old motion would fire
        // when a button is pressed much later.
        let (last_frame, last_digit) = history[history.len() - 1];
        if last_digit != sequence[sequence.len() - 1] || last_frame + 6 < frame {
            return false;
        }
        let mut needed = sequence.len() as isize - 2;
        for (_, digit) in history.iter().rev().skip(1) {
            if needed < 0 {
                return true;
            }
            if *digit == sequence[needed as usize] {
                needed -= 1;
            }
        }
        needed < 0
    }

    /// The first motion in `motions` completed this frame, with the strength of the
    /// button that was just pressed.
    pub fn special_input(
        &self,
        frame: u64,
        pressed: u32,
        motions: &[Motion],
    ) -> Option<(usize, ButtonStrength)> {
        let strength = if pressed & button::C != 0 {
            ButtonStrength::C
        } else if pressed & button::B != 0 {
            ButtonStrength::B
        } else if pressed & button::A != 0 {
            ButtonStrength::A
        } else {
            return None;
        };
        for (index, motion) in motions.iter().enumerate() {
            if self.motion_completed(*motion, frame) {
                return Some((index, strength));
            }
        }
        None
    }

    /// How many separate presses of `digit` fall inside the double-tap window ending
    /// at `frame`. Holding a direction counts once, because a press is a *transition*
    /// into the direction; neutral frames end a press, which is what makes `6, 5, 6`
    /// two taps rather than one hold.
    pub fn tap_count(&self, digit: u8, frame: u64) -> usize {
        let window = 16u64;
        let mut presses = 0;
        let mut previous: Option<u8> = None;
        for sample in &self.samples {
            if sample.frame + window < frame {
                // Outside the window: still tracked, so a hold that started earlier is
                // correctly seen as already pressed.
                previous = Some(sample.digit);
                continue;
            }
            if sample.digit == digit && previous != Some(digit) {
                presses += 1;
            }
            previous = Some(sample.digit);
        }
        presses
    }

    /// A forward or backward double tap ending at `frame` — the original's `66`/`44`
    /// dash input. `forward` is in the character's facing, so the caller passes the
    /// digit it wants (`6` or `4`).
    pub fn double_tap(&self, digit: u8, frame: u64) -> bool {
        if !matches!(digit, 4 | 6) {
            return false;
        }
        self.tap_count(digit, frame) >= 2
    }

    /// A double tap of any digit, used for `22` (down-down) inputs — guard crush,
    /// bombs and spell declarations — and for the `88`-style super jump tap.
    pub fn double_tap_any(&self, digit: u8, frame: u64) -> bool {
        self.tap_count(digit, frame) >= 2
    }

    /// Whether any button was pressed on exactly `frame`.
    pub fn pressed_on(&self, frame: u64, mask: u32) -> bool {
        self.samples
            .iter()
            .rev()
            .find(|sample| sample.frame == frame)
            .map(|sample| sample.buttons & mask != 0)
            .unwrap_or(false)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Records `digits` one per frame starting at `start`.
    fn record_sequence(buffer: &mut CommandBuffer, start: u64, digits: &[u8]) -> u64 {
        let mut frame = start;
        for digit in digits {
            buffer.record(frame, *digit, 0);
            frame += 1;
        }
        frame - 1
    }

    #[test]
    fn quarter_circle_forward_is_recognised() {
        let mut buffer = CommandBuffer::new();
        let last = record_sequence(&mut buffer, 0, &[5, 2, 3, 6]);
        assert!(buffer.motion_completed(Motion::QuarterForward, last));
        assert!(!buffer.motion_completed(Motion::QuarterBack, last));
    }

    #[test]
    fn dragon_punch_is_recognised_and_not_confused_with_quarter_circle() {
        let mut buffer = CommandBuffer::new();
        let last = record_sequence(&mut buffer, 0, &[6, 2, 3]);
        assert!(buffer.motion_completed(Motion::DragonPunch, last));
        assert!(!buffer.motion_completed(Motion::QuarterForward, last));
    }

    #[test]
    fn half_circle_needs_all_five_directions() {
        let mut buffer = CommandBuffer::new();
        let last = record_sequence(&mut buffer, 0, &[4, 1, 2, 3]);
        assert!(!buffer.motion_completed(Motion::HalfCircleForward, last));
        let last = record_sequence(&mut buffer, 10, &[6]);
        assert!(buffer.motion_completed(Motion::HalfCircleForward, last));
    }

    #[test]
    fn extra_directions_between_the_required_ones_are_tolerated() {
        let mut buffer = CommandBuffer::new();
        let last = record_sequence(&mut buffer, 0, &[2, 3, 6, 3, 6]);
        assert!(buffer.motion_completed(Motion::QuarterForward, last));
    }

    #[test]
    fn a_stale_motion_does_not_fire() {
        let mut buffer = CommandBuffer::new();
        record_sequence(&mut buffer, 0, &[2, 3, 6]);
        assert!(!buffer.motion_completed(Motion::QuarterForward, 20));
    }

    #[test]
    fn holding_a_direction_is_not_a_double_tap() {
        let mut buffer = CommandBuffer::new();
        for frame in 0..12 {
            buffer.record(frame, 6, 0);
        }
        assert!(!buffer.double_tap(6, 11));
    }

    #[test]
    fn tapping_twice_is_a_double_tap() {
        let mut buffer = CommandBuffer::new();
        for frame in 0..14u64 {
            let digit = if frame < 4 {
                5
            } else if frame < 8 {
                6
            } else {
                5
            };
            buffer.record(frame, digit, 0);
        }
        let mut frame = 14;
        for _ in 0..3 {
            buffer.record(frame, 6, 0);
            frame += 1;
        }
        assert!(buffer.double_tap(6, frame - 1));
        assert!(!buffer.double_tap(4, frame - 1));
    }

    #[test]
    fn special_input_reports_strength_by_button_priority() {
        let mut buffer = CommandBuffer::new();
        let last = record_sequence(&mut buffer, 0, &[2, 3, 6]);
        buffer.record(last + 1, 6, button::A);
        let motions = [Motion::QuarterForward, Motion::DragonPunch];
        let found = buffer.special_input(last + 1, button::A, &motions);
        assert_eq!(found, Some((0, ButtonStrength::A)));
        let found = buffer.special_input(last + 1, button::C, &motions);
        assert_eq!(found, Some((0, ButtonStrength::C)));
        let found = buffer.special_input(last + 1, button::B | button::C, &motions);
        assert_eq!(found, Some((0, ButtonStrength::C)));
    }

    #[test]
    fn special_input_needs_a_button() {
        let mut buffer = CommandBuffer::new();
        let last = record_sequence(&mut buffer, 0, &[2, 3, 6]);
        assert_eq!(
            buffer.special_input(last, 0, &[Motion::QuarterForward]),
            None
        );
    }

    #[test]
    fn history_is_bounded() {
        let mut buffer = CommandBuffer::new();
        for frame in 0..400u64 {
            buffer.record(frame, 5, 0);
        }
        assert!(buffer.len() <= HISTORY_FRAMES as usize);
        buffer.clear();
        assert!(buffer.is_empty());
    }

    #[test]
    fn neutral_frames_do_not_break_a_motion() {
        let mut buffer = CommandBuffer::new();
        let mut frame = 0;
        for digit in [5, 2, 5, 3, 5, 6] {
            buffer.record(frame, digit, 0);
            frame += 1;
        }
        assert!(buffer.motion_completed(Motion::QuarterForward, frame - 1));
    }
}
