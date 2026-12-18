//! SHT: the player shot table.
//!
//! TH20 does not hard-code what a player shot is. The archive carries a player SHT
//! resource holding a header, an offset table and one array of records per shot pattern;
//! the game walks a pattern every frame and spawns the shots whose period says so. This
//! module reads that table so the engine can fire the game's own shots instead of an
//! invented cadence.
//!
//! Layouts, in the order they are tried:
//!
//! ```text
//! documented  0x000 header, 0x5d4 bytes; u16 count at +2
//!             0x5d4 count * i32 offsets, relative to the file start
//!                   at each offset: ShotRecord rows, stride 0x78, ended by period < 0
//! short table 0x000 header, 12 bytes; u16 count at +2
//!             0x00c count * i32 offsets, then the rows
//! packed      0x000 header, 12 bytes; u16 count at +2
//!             0x00c the rows themselves, one pattern after another, each ended by
//!                   period < 0, with the file consumed exactly
//! ```
//!
//! Why three. The documented layout comes from `eagler-touhou`,
//! `ports/th20/src/player_entity/{shot_data,firing}.hpp`, which describes the strides the
//! game validates. TH20's own `pl00.sht` and `pl01.sht` on a device are 57,012 and 51,252
//! bytes, and **both are 12 bytes plus a whole number of 120-byte records** — 475 and 427
//! of them — which no 0x5d4-byte header can be. Read with the documented header, the first
//! offsets point into the middle of records and the last pattern runs off the end of the
//! file, which is exactly the `data ended while reading SHT shot record` the device
//! documents carry. So the reader treats the header size as something the file decides: a
//! layout is accepted only when every offset is inside the file, no pattern overlaps
//! another, and every pattern ends with its own terminator.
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
/// Bytes of the header TH20's own files show, where the documented one does not fit.
pub const SHORT_HEADER_LEN: usize = 12;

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

/// How a shot table's rows were located.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TableLayout {
    /// A 0x5d4-byte header, then an offset table, then the rows.
    Documented,
    /// A 12-byte header, then an offset table, then the rows.
    ShortHeader,
    /// A 12-byte header, then the rows back to back, each ended by its own terminator.
    Packed,
}

impl TableLayout {
    /// The name this layout is reported under.
    pub fn name(self) -> &'static str {
        match self {
            TableLayout::Documented => "0x5d4 header + offset table",
            TableLayout::ShortHeader => "12-byte header + offset table",
            TableLayout::Packed => "12-byte header + packed rows",
        }
    }

    /// Bytes before the offset table or the first row.
    pub fn header_len(self) -> usize {
        match self {
            TableLayout::Documented => HEADER_LEN,
            TableLayout::ShortHeader | TableLayout::Packed => SHORT_HEADER_LEN,
        }
    }
}

/// Every shot pattern the resource holds, in index order.
#[derive(Clone, Debug)]
pub struct Sht {
    pub patterns: Vec<Vec<ShotRecord>>,
    /// How the rows were found, so the document can say.
    pub layout: TableLayout,
}

impl Sht {
    /// Reads the table, working out which of the three layouts the file uses.
    ///
    /// The check is the same for all of them and it is the reason this can be tried rather
    /// than guessed: every pattern has to end with its own terminator before the next
    /// pattern starts, and the rows have to be inside the file. A layout that produces a
    /// pattern running past the end is not this file's layout.
    pub fn parse(bytes: &[u8]) -> Result<Sht> {
        if bytes.len() < SHORT_HEADER_LEN {
            return Err(DataError::Truncated("SHT header"));
        }
        let count = u16::from_le_bytes([bytes[2], bytes[3]]) as usize;
        let mut reasons: Vec<String> = Vec::new();

        // The documented layout keeps its first word, because a file built to it must read
        // the way its own description says; the two shorter layouts are what a file whose
        // size contradicts the 0x5d4 header has to be.
        for layout in [TableLayout::Documented, TableLayout::ShortHeader] {
            let header = layout.header_len();
            match parse_with_table(bytes, header, count) {
                Ok(patterns) => return Ok(Sht { patterns, layout }),
                Err(error) => reasons.push(format!("{}: {error}", layout.name())),
            }
        }
        match parse_packed(bytes, count) {
            Ok(patterns) => return Ok(Sht { patterns, layout: TableLayout::Packed }),
            Err(error) => reasons.push(format!("{}: {error}", TableLayout::Packed.name())),
        }
        Err(DataError::corrupt(format!(
            "SHT: no layout reads this {}-byte table of {count} patterns: {}. {}. First words: {}",
            bytes.len(),
            reasons.join("; "),
            shape(bytes, count),
            first_words(bytes),
        )))
    }

    /// A table assembled in code rather than read from a file.
    ///
    /// The layout is reported as packed, because that is the layout the TH20 tables the
    /// reader has to handle use; a table built by hand is not a file's table and its
    /// layout is only ever read back by tests.
    pub fn built(patterns: Vec<Vec<ShotRecord>>) -> Sht {
        Sht {
            patterns,
            layout: TableLayout::Packed,
        }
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

/// Reads a table that has an offset table at `header_len`: `count` i32 offsets, then rows.
fn parse_with_table(bytes: &[u8], header_len: usize, count: usize) -> Result<Vec<Vec<ShotRecord>>> {
    if count == 0 {
        return Err(DataError::corrupt("SHT lists no patterns"));
    }
    let table_end = header_len
        .checked_add(count * 4)
        .ok_or_else(|| DataError::corrupt("SHT offset table overflows"))?;
    if table_end > bytes.len() {
        return Err(DataError::Truncated("SHT offset table"));
    }
    // `None` is a pattern with nothing in it, which the games store as a negative offset.
    let mut offsets: Vec<Option<usize>> = Vec::with_capacity(count);
    for index in 0..count {
        let at = header_len + index * 4;
        let offset = i32::from_le_bytes([bytes[at], bytes[at + 1], bytes[at + 2], bytes[at + 3]]);
        if offset < 0 {
            offsets.push(None);
            continue;
        }
        let offset = offset as usize;
        if offset < table_end || offset + RECORD_LEN > bytes.len() {
            return Err(DataError::corrupt(format!(
                "offset {offset} of pattern {index} is outside the rows ({table_end}..{})",
                bytes.len()
            )));
        }
        if let Some(previous) = offsets.iter().rev().find_map(|value| *value) {
            if offset < previous {
                return Err(DataError::corrupt(format!(
                    "pattern {index} starts at {offset}, before the pattern before it"
                )));
            }
        }
        offsets.push(Some(offset));
    }
    let mut starts: Vec<usize> = offsets.iter().filter_map(|value| *value).collect();
    starts.sort_unstable();
    let mut patterns = Vec::with_capacity(count);
    let mut end = table_end;
    for (index, offset) in offsets.iter().enumerate() {
        let Some(offset) = *offset else {
            patterns.push(Vec::new());
            continue;
        };
        let limit = starts
            .iter()
            .find(|candidate| **candidate > offset)
            .copied()
            .unwrap_or(bytes.len());
        let rows = read_pattern(bytes, offset, limit)
            .map_err(|error| DataError::corrupt(format!("pattern {index}: {error}")))?;
        // The terminator is part of the pattern on disk.
        end = end.max(offset + (rows.len() + 1) * RECORD_LEN);
        patterns.push(rows);
    }
    // A table whose rows do not reach the end of the file is not this file's table: an
    // all-negative offset table, which records nothing, would otherwise read as a valid
    // one. One record of slack allows for padding.
    if bytes.len().saturating_sub(end) > RECORD_LEN {
        return Err(DataError::corrupt(format!(
            "the rows end at {end}, {} bytes before the end of the file",
            bytes.len() - end
        )));
    }
    Ok(patterns)
}

/// Reads a table whose rows follow a short header back to back, one pattern per terminator.
///
/// The count in the header is checked against the number of patterns the file actually
/// holds: a layout that gets that right on both counts is the file's layout.
fn parse_packed(bytes: &[u8], count: usize) -> Result<Vec<Vec<ShotRecord>>> {
    let mut patterns = Vec::new();
    let mut at = SHORT_HEADER_LEN;
    while at < bytes.len() {
        let rows = read_pattern(bytes, at, bytes.len())
            .map_err(|error| DataError::corrupt(format!("pattern {}: {error}", patterns.len())))?;
        // The terminator's own record is where the next pattern starts.
        let consumed = (rows.len() + 1) * RECORD_LEN;
        if consumed == 0 || at + consumed > bytes.len() {
            return Err(DataError::Truncated("SHT pattern list"));
        }
        patterns.push(rows);
        at += consumed;
        if patterns.len() > 1_024 {
            return Err(DataError::corrupt("SHT pattern list does not end"));
        }
    }
    if at != bytes.len() {
        return Err(DataError::Truncated("SHT pattern list"));
    }
    if count != 0 && count != patterns.len() {
        return Err(DataError::corrupt(format!(
            "the header says {count} patterns and the rows hold {}",
            patterns.len()
        )));
    }
    if patterns.is_empty() {
        return Err(DataError::corrupt("SHT holds no patterns"));
    }
    Ok(patterns)
}

/// The structural facts a refused table's message carries.
///
/// TH20's own `pl00.sht` and `pl01.sht` are 12 bytes plus a whole number of 120-byte
/// records, and the table at 0x5d4 holds 156 offsets that are in range and increasing
/// before the last few run off the end. Two layouts are nearly right and neither is, so
/// the message states the shape rather than leaving the next reader to guess which of the
/// two the file is: how many records fit, how many of them look like terminators, and how
/// many of the 0x5d4 offsets land exactly on a 120-byte row boundary.
fn shape(bytes: &[u8], count: usize) -> String {
    let after_short = bytes.len().saturating_sub(SHORT_HEADER_LEN);
    let records = after_short / RECORD_LEN;
    let slack = after_short % RECORD_LEN;
    let record = |index: usize| {
        let at = SHORT_HEADER_LEN + index * RECORD_LEN;
        &bytes[at..at + RECORD_LEN]
    };
    let negative = (0..records).filter(|index| record(*index)[0] & 0x80 != 0).count();
    let zero = (0..records)
        .filter(|index| record(*index).iter().all(|byte| *byte == 0))
        .count();
    let table_end = HEADER_LEN + count.saturating_mul(4);
    let offsets: Vec<usize> = (0..count)
        .filter_map(|index| {
            let at = HEADER_LEN + index * 4;
            let value = i32::from_le_bytes([
                *bytes.get(at)?,
                *bytes.get(at + 1)?,
                *bytes.get(at + 2)?,
                *bytes.get(at + 3)?,
            ]);
            (value >= 0).then_some(value as usize)
        })
        .collect();
    let aligned = offsets
        .iter()
        .filter(|offset| match offset.checked_sub(table_end) {
            Some(distance) => distance % RECORD_LEN == 0,
            None => false,
        })
        .count();
    let edge = |start: usize| -> String {
        offsets
            .iter()
            .skip(start)
            .take(3)
            .map(|offset| offset.to_string())
            .collect::<Vec<_>>()
            .join(", ")
    };
    format!(
        "shape: the short header leaves {records} records of {RECORD_LEN} bytes with {slack} \
         over, \
         {negative} of them starting with a negative byte and {zero} all zero; of {} offsets \
         at {HEADER_LEN}, {aligned} land on a row boundary (first {}, last {})",
        offsets.len(),
        edge(0),
        edge(offsets.len().saturating_sub(3)),
    )
}

/// The first eight words of a table, for the message a refused file carries.
fn first_words(bytes: &[u8]) -> String {
    (0..8)
        .map(|index| {
            let at = index * 4;
            match bytes.get(at..at + 4) {
                Some(chunk) => u32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]).to_string(),
                None => "?".to_string(),
            }
        })
        .collect::<Vec<_>>()
        .join(", ")
}

/// Reads one pattern's rows, stopping at its terminator and never past `limit`.
fn read_pattern(bytes: &[u8], start: usize, limit: usize) -> Result<Vec<ShotRecord>> {
    let mut rows = Vec::new();
    let mut at = start;
    let limit = limit.min(bytes.len());
    loop {
        if at + RECORD_LEN > limit {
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
    fn the_shape_a_th20_table_has_is_read_as_packed_rows() {
        // pl00.sht on a device is 57,012 bytes and pl01.sht 51,252: both are 12 bytes plus
        // a whole number of 120-byte records, 475 and 427 of them. A 0x5d4-byte header
        // cannot describe either file, and read that way the last pattern ran off the end —
        // the `data ended while reading SHT shot record` in the device documents.
        let mut rows = Vec::new();
        for _ in 0..3 {
            // Three patterns of two rows each, every one ended by its own terminator.
            rows.extend_from_slice(&record(4, 0, 10, 0.0, 6.0, 0));
            rows.extend_from_slice(&record(0, 2, 12, 0.1, 8.0, 2));
            rows.extend_from_slice(&record(-1, 0, 0, 0.0, 0.0, 0));
        }
        let mut bytes = vec![0u8; SHORT_HEADER_LEN];
        bytes[2..4].copy_from_slice(&3u16.to_le_bytes());
        bytes.extend_from_slice(&rows);
        assert_eq!((bytes.len() - SHORT_HEADER_LEN) % RECORD_LEN, 0);
        let sht = Sht::parse(&bytes).expect("packed rows are read");
        assert_eq!(sht.layout, TableLayout::Packed);
        assert_eq!(sht.len(), 3);
        assert_eq!(sht.pattern(0).unwrap().len(), 2);
        assert_eq!(sht.pattern(2).unwrap()[1].damage, 12);
    }

    #[test]
    fn a_table_that_is_twelve_bytes_and_an_offset_table_is_read_too() {
        // The other shape a short header could take, kept working so the choice is made by
        // the file rather than by whichever reader happened to be written first.
        let mut rows = record(3, 0, 9, 0.0, 5.0, 0);
        rows.extend_from_slice(&record(-1, 0, 0, 0.0, 0.0, 0));
        let base = SHORT_HEADER_LEN + 8;
        let mut bytes = vec![0u8; SHORT_HEADER_LEN];
        bytes[2..4].copy_from_slice(&2u16.to_le_bytes());
        bytes.extend_from_slice(&(base as i32).to_le_bytes());
        bytes.extend_from_slice(&((base + rows.len()) as i32).to_le_bytes());
        bytes.extend_from_slice(&rows);
        bytes.extend_from_slice(&rows);
        let sht = Sht::parse(&bytes).expect("a short header with a table is read");
        assert_eq!(sht.layout, TableLayout::ShortHeader);
        assert_eq!(sht.len(), 2);
        assert_eq!(sht.pattern(1).unwrap()[0].damage, 9);
    }

    #[test]
    fn a_table_no_layout_reads_says_what_it_holds() {
        let mut bytes = vec![0u8; SHORT_HEADER_LEN];
        bytes[2..4].copy_from_slice(&7u16.to_le_bytes());
        bytes.extend_from_slice(&[0xCD; 200]);
        let error = Sht::parse(&bytes).unwrap_err().to_string();
        assert!(error.contains("no layout reads"), "{error}");
        assert!(error.contains("First words"), "{error}");
        assert!(error.contains("0x5d4 header"), "each attempt is named: {error}");
        // The shape travels with the refusal: TH20's two shot tables are nearly the
        // 0x5d4 layout and nearly the 12-byte one, and the next document has to be able to
        // say which of the two it is without another guess.
        assert!(error.contains("records of 120 bytes"), "{error}");
        assert!(error.contains("land on a row boundary"), "{error}");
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
