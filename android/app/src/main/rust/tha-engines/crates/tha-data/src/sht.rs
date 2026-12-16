//! SHT: the player shot table.
//!
//! TH20 does not hard-code what a player shot is. The archive carries a player SHT
//! resource holding a header, an offset table and one array of records per shot pattern;
//! the game walks a pattern every frame and spawns the shots whose period says so. This
//! module reads that table so the engine can fire the game's own shots instead of an
//! invented cadence.
//!
//! Layout (from `eagler-touhou`, `ports/th20/src/player_entity/{shot_data,firing}.hpp,
//! which documents the strides the game itself validates):
//!
//! ```text
//! 0x000  header, 0x5d4 bytes; u16 count at +2
//! 0x5d4  count * i32 offsets, each relative to the file start
//!        at each offset: ShotRecord rows, stride 0x78, terminated by period < 0
//! ```
//!
//! `ShotRecord` (120 bytes): `i8 period, i8 phase, i16 damage, Vec2 offset, Vec2 size,
//! f32 angle, f32 field_18, f32 speed, u32 fields_20[2], i8 source, i8 type,
//! i16 animation, i16 sound, u16 field_2e, u16 field_30, i8 secondary_period,
//! i8 secondary_phase, u32 field_34, i32 group, u32 fields_3c[3], callbacks[4],
//! fields_58[8]`. The callback words are function pointers at run time and carry nothing
//! in the file, so they are skipped rather than reported as data.

use crate::{DataError, Result};

/// Bytes of the SHT header, before the offset table.
pub const HEADER_LEN: usize = 0x5d4;
/// Bytes of one shot record.
pub const RECORD_LEN: usize = 0x78;

/// One row of a shot pattern.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ShotRecord {
    /// Fire every `period` frames; `0` fires every frame. Negative ends the pattern.
    pub period: i8,
    /// Frame offset within the period.
    pub phase: i8,
    pub damage: i16,
    /// Offset from the shooter, in pixels.
    pub offset: (f32, f32),
    /// Hit size.
    pub size: (f32, f32),
    /// Firing angle in radians; values near 999+ are relative to an option's own angle.
    pub angle: f32,
    pub speed: f32,
    /// Which option fires this row (`0` = the player, `n` = option `n`).
    pub source: i8,
    /// Shot shape: `2` is a laser that reuses one instance per group.
    pub kind: i8,
    /// Animation script index in the player's ANM.
    pub animation: i16,
    /// Sound index, or negative for none.
    pub sound: i16,
    /// Secondary (timer) firing period and phase, `0` for the frame counter.
    pub secondary_period: i8,
    pub secondary_phase: i8,
    /// Rows that share a group share one laser instance.
    pub group: i32,
}

impl ShotRecord {
    /// True when this row fires on `frame`.
    pub fn fires(&self, frame: u32, secondary: u32) -> bool {
        if self.period < 0 {
            return false;
        }
        if self.secondary_period > 0 {
            let period = self.secondary_period as u32;
            secondary % period == self.secondary_phase as u32
        } else if self.period == 0 {
            true
        } else {
            frame % self.period as u32 == self.phase as u32
        }
    }
}

/// Every shot pattern the resource holds, in index order.
#[derive(Clone, Debug)]
pub struct Sht {
    pub patterns: Vec<Vec<ShotRecord>>,
}

impl Sht {
    /// Reads the table.
    pub fn parse(bytes: &[u8]) -> Result<Sht> {
        if bytes.len() < HEADER_LEN {
            return Err(DataError::Truncated("SHT header"));
        }
        let count = u16::from_le_bytes([bytes[2], bytes[3]]) as usize;
        let table_end = HEADER_LEN
            .checked_add(count * 4)
            .ok_or_else(|| DataError::corrupt("SHT offset table overflows"))?;
        if table_end > bytes.len() {
            return Err(DataError::Truncated("SHT offset table"));
        }
        let mut patterns = Vec::with_capacity(count);
        for index in 0..count {
            let at = HEADER_LEN + index * 4;
            let offset = i32::from_le_bytes([bytes[at], bytes[at + 1], bytes[at + 2], bytes[at + 3]]);
            if offset < 0 {
                patterns.push(Vec::new());
                continue;
            }
            patterns.push(read_pattern(bytes, offset as usize)?);
        }
        Ok(Sht { patterns })
    }

    /// How many patterns there are.
    pub fn len(&self) -> usize {
        self.patterns.len()
    }

    pub fn is_empty(&self) -> bool {
        self.patterns.is_empty()
    }

    /// Pattern `index`, or `None` when it does not exist.
    pub fn pattern(&self, index: usize) -> Option<&[ShotRecord]> {
        self.patterns.get(index).map(|rows| rows.as_slice())
    }
}

fn read_pattern(bytes: &[u8], start: usize) -> Result<Vec<ShotRecord>> {
    let mut rows = Vec::new();
    let mut at = start;
    loop {
        if at + RECORD_LEN > bytes.len() {
            return Err(DataError::Truncated("SHT shot record"));
        }
        let record = &bytes[at..at + RECORD_LEN];
        let period = record[0] as i8;
        if period < 0 {
            return Ok(rows);
        }
        rows.push(ShotRecord {
            period,
            phase: record[1] as i8,
            damage: i16::from_le_bytes([record[2], record[3]]),
            offset: (f32_at(record, 4), f32_at(record, 8)),
            size: (f32_at(record, 12), f32_at(record, 16)),
            angle: f32_at(record, 20),
            speed: f32_at(record, 28),
            source: record[40] as i8,
            kind: record[41] as i8,
            animation: i16::from_le_bytes([record[42], record[43]]),
            sound: i16::from_le_bytes([record[44], record[45]]),
            secondary_period: record[50] as i8,
            secondary_phase: record[51] as i8,
            group: i32::from_le_bytes([record[56], record[57], record[58], record[59]]),
        });
        at += RECORD_LEN;
        if rows.len() > 1_024 {
            return Err(DataError::corrupt("SHT pattern has no terminator"));
        }
    }
}

fn f32_at(bytes: &[u8], offset: usize) -> f32 {
    f32::from_bits(u32::from_le_bytes([
        bytes[offset],
        bytes[offset + 1],
        bytes[offset + 2],
        bytes[offset + 3],
    ]))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn record(period: i8, phase: i8, damage: i16, angle: f32, speed: f32, source: i8) -> Vec<u8> {
        let mut out = vec![0u8; RECORD_LEN];
        out[0] = period as u8;
        out[1] = phase as u8;
        out[2..4].copy_from_slice(&damage.to_le_bytes());
        out[4..8].copy_from_slice(&1.0f32.to_le_bytes());
        out[8..12].copy_from_slice(&(-2.0f32).to_le_bytes());
        out[12..16].copy_from_slice(&8.0f32.to_le_bytes());
        out[16..20].copy_from_slice(&8.0f32.to_le_bytes());
        out[20..24].copy_from_slice(&angle.to_le_bytes());
        out[28..32].copy_from_slice(&speed.to_le_bytes());
        out[40] = source as u8;
        out
    }

    /// Builds a file by hand: a header, two patterns, terminators.
    fn build(patterns: &[Vec<u8>]) -> Vec<u8> {
        let mut out = vec![0u8; HEADER_LEN];
        out[2..4].copy_from_slice(&(patterns.len() as u16).to_le_bytes());
        let mut table = Vec::new();
        let mut body = Vec::new();
        let base = HEADER_LEN + patterns.len() * 4;
        for pattern in patterns {
            table.extend_from_slice(&((base + body.len()) as i32).to_le_bytes());
            body.extend_from_slice(pattern);
        }
        out.extend_from_slice(&table);
        out.extend_from_slice(&body);
        out
    }

    #[test]
    fn a_pattern_is_read_with_its_records_in_order() {
        let mut rows = record(4, 1, 20, 0.25, 12.0, 0);
        rows.extend_from_slice(&record(0, 0, 5, -0.5, 30.0, 2));
        rows.extend_from_slice(&record(-1, 0, 0, 0.0, 0.0, 0)); // terminator
        let sht = Sht::parse(&build(&[rows])).unwrap();
        assert_eq!(sht.len(), 1);
        let pattern = sht.pattern(0).unwrap();
        assert_eq!(pattern.len(), 2, "the terminator is not a record");
        assert_eq!(pattern[0].damage, 20);
        assert_eq!(pattern[0].period, 4);
        assert_eq!(pattern[0].offset, (1.0, -2.0));
        assert_eq!(pattern[0].size, (8.0, 8.0));
        assert_eq!(pattern[0].angle, 0.25);
        assert_eq!(pattern[0].speed, 12.0);
        assert_eq!(pattern[1].source, 2);
    }

    #[test]
    fn firing_periods_and_phases_select_the_right_frames() {
        let row = ShotRecord {
            period: 4,
            phase: 1,
            secondary_period: 0,
            secondary_phase: 0,
            ..Sht::parse(&build(&[{
                let mut rows = record(4, 1, 1, 0.0, 1.0, 0);
                rows.extend_from_slice(&record(-1, 0, 0, 0.0, 0.0, 0));
                rows
            }]))
            .unwrap()
            .patterns[0][0]
        };
        assert!(row.fires(1, 0));
        assert!(row.fires(5, 0));
        assert!(!row.fires(2, 0));
        let every_frame = ShotRecord { period: 0, ..row };
        assert!(every_frame.fires(3, 9));
        // A row with a secondary period watches the secondary counter instead.
        let secondary = ShotRecord { secondary_period: 3, secondary_phase: 2, ..row };
        assert!(!secondary.fires(1, 0));
        assert!(secondary.fires(4, 2));
    }

    #[test]
    fn a_negative_offset_row_is_a_pattern_with_no_shots() {
        let mut out = vec![0u8; HEADER_LEN];
        out[2..4].copy_from_slice(&2u16.to_le_bytes());
        out.extend_from_slice(&(-1i32).to_le_bytes());
        let mut rows = record(2, 0, 3, 0.0, 4.0, 0);
        rows.extend_from_slice(&record(-1, 0, 0, 0.0, 0.0, 0));
        let at = (out.len() + 4) as i32;
        out.extend_from_slice(&at.to_le_bytes());
        out.extend_from_slice(&rows);
        let sht = Sht::parse(&out).unwrap();
        assert_eq!(sht.len(), 2);
        assert!(sht.pattern(0).unwrap().is_empty());
        assert_eq!(sht.pattern(1).unwrap().len(), 1);
    }

    #[test]
    fn a_truncated_header_offset_table_or_record_is_refused() {
        assert!(Sht::parse(&[0u8; 16]).is_err());
        let mut short = vec![0u8; HEADER_LEN];
        short[2..4].copy_from_slice(&4u16.to_le_bytes());
        assert!(Sht::parse(&short).is_err(), "offset table runs past the end");
        let mut bad = vec![0u8; HEADER_LEN];
        bad[2..4].copy_from_slice(&1u16.to_le_bytes());
        bad.extend_from_slice(&(HEADER_LEN as i32 + 4).to_le_bytes());
        assert!(Sht::parse(&bad).is_err(), "record runs past the end");
    }

    #[test]
    fn a_pattern_that_never_terminates_is_refused() {
        let mut rows = Vec::new();
        for _ in 0..1_100 {
            rows.extend_from_slice(&record(0, 0, 1, 0.0, 1.0, 0));
        }
        let error = format!("{}", Sht::parse(&build(&[rows])).unwrap_err());
        assert!(error.contains("terminator"), "{error}");
    }
}
