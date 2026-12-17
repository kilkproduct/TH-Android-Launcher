//! `thbgm.dat` + `thbgm.fmt`: the music of TH19 and TH20 (and every title since TH07).
//!
//! `thbgm.dat` is one flat file of PCM with no headers at all. `thbgm.fmt` is the index:
//! a table of 52-byte records, one per track, that says where the track starts, how many
//! bytes belong to its intro, how many to its looped section, and what the sample format
//! is. Without the `.fmt` the `.dat` is uninterpretable, which is why the launcher asks
//! for both.
//!
//! Record layout, from thtk's `thtypes/bgm_types.h`:
//!
//! ```text
//! char fn[16]               track file name, e.g. "th19_01" — NUL padded
//! u32  track_offset         byte offset into thbgm.dat
//! u32  preload_size         what the game allocated for preloading; not used to read
//! i32  intro_size           bytes of intro before the loop point
//! i32  track_size           bytes of the looping section
//! WAVEFORMATEX wfx          18 bytes: tag, channels, rate, avg bytes/s, align, bits, cbSize
//! u16  pad
//! ```
//!
//! A track whose name starts with a NUL ends the table.
//!
//! TH19 and TH20 add a prefix: their indexes are 1,265 and 1,005 bytes — 17 bytes over a
//! whole number of records either way, which is 24 and 19 tracks. So the table is found by
//! trying the offsets below one record, and a candidate is only accepted when its records
//! name tracks in text and their ranges fit the `thbgm.dat`; see [`record_starts`].
//!
//! Playback is intro-then-loop: the intro is played once and the looped section repeats
//! from its start forever. That is the behaviour the games have, and it is why nothing in
//! this module ever "plays a track once and stops".

use std::path::Path;

use crate::archive::{FileSource, Source};
use crate::{read_at, u16_at, u32_at, DataError, Result};

/// Size of one `thbgm.fmt` record.
pub const RECORD_LEN: usize = 52;

/// The `WAVEFORMATEX` fields of a track.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TrackFormat {
    /// 1 for PCM, which is what every track here is.
    pub format_tag: u16,
    /// 1 (mono) or 2 (stereo).
    pub channels: u16,
    /// Samples per second.
    pub sample_rate: u32,
    /// Bytes per second, as the file states it.
    pub avg_bytes_per_sec: u32,
    /// Bytes per sample frame.
    pub block_align: u16,
    /// Bits per sample: 16 in every release.
    pub bits_per_sample: u16,
}

impl TrackFormat {
    /// Bytes per sample frame, as the sample width and channel count imply.
    pub fn frame_bytes(&self) -> usize {
        usize::from(self.channels) * usize::from(self.bits_per_sample / 8)
    }
}

/// One entry of `thbgm.fmt`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Track {
    /// Position in the table; the games index music by this number.
    pub index: usize,
    /// The name the game uses, e.g. `th19_08`.
    pub name: String,
    /// Byte offset of the intro in `thbgm.dat`.
    pub offset: u64,
    /// Bytes of intro played once.
    pub intro_bytes: u32,
    /// Bytes of looped section.
    pub loop_bytes: u32,
    /// Sample format.
    pub format: TrackFormat,
}

impl Track {
    /// Total bytes the track occupies in `thbgm.dat`.
    pub fn total_bytes(&self) -> u64 {
        u64::from(self.intro_bytes) + u64::from(self.loop_bytes)
    }

    /// Sample frame where the loop begins.
    pub fn loop_frame(&self) -> u32 {
        let frame = self.format.frame_bytes();
        if frame == 0 {
            return 0;
        }
        self.intro_bytes / frame as u32
    }

    /// Number of sample frames in the looped section.
    pub fn loop_frames(&self) -> u32 {
        let frame = self.format.frame_bytes();
        if frame == 0 {
            return 0;
        }
        self.loop_bytes / frame as u32
    }

    /// Number of sample frames in the intro.
    pub fn intro_frames(&self) -> u32 {
        let frame = self.format.frame_bytes();
        if frame == 0 {
            return 0;
        }
        self.intro_bytes / frame as u32
    }
}

/// The byte offsets a `thbgm.fmt` record table could start at.
///
/// A file that is a whole number of records long starts at 0, which is the documented
/// layout and what TH10–TH18 write. TH19's index (1,265 bytes) and TH20's (1,005 bytes) are
/// both 17 bytes longer than a whole number of records — 24 and 19 of them — so their table
/// starts after a 17-byte prefix. That is read off the two files' sizes, not from a
/// description of the format, so it is not taken on faith: every offset below one record
/// that leaves a whole number of records is a candidate, and
/// [`BgmFmt::parse`] only accepts one whose records name tracks that fit the `thbgm.dat`.
fn record_starts(bytes: &[u8]) -> Vec<usize> {
    if bytes.len() % RECORD_LEN == 0 {
        return vec![0];
    }
    (1..RECORD_LEN.min(bytes.len()))
        .filter(|start| (bytes.len() - start) % RECORD_LEN == 0)
        .collect()
}

/// The parsed `thbgm.fmt`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BgmFmt {
    /// Every track, in table order.
    pub tracks: Vec<Track>,
}

impl BgmFmt {
    /// Parse `thbgm.fmt`.
    ///
    /// `data_length` is the size of the `thbgm.dat` it describes; every track has to fit
    /// inside it, so a mismatched pair is reported here rather than as silence later.
    pub fn parse(bytes: &[u8], data_length: u64) -> Result<Self> {
        if bytes.is_empty() {
            return Err(DataError::Truncated("thbgm.fmt"));
        }
        let starts = record_starts(bytes);
        let mut failures = Vec::new();
        for start in &starts {
            match BgmFmt::parse_from(bytes, *start, data_length) {
                Ok(fmt) => return Ok(fmt),
                // A file that is a whole number of records long has only one candidate, the
                // documented one, so its own error is the one that explains the file.
                Err(error) if *start == 0 => return Err(error),
                Err(error) => failures.push(error),
            }
        }
        let whole = bytes.len() / RECORD_LEN;
        let over = bytes.len() % RECORD_LEN;
        Err(DataError::Unsupported(format!(
            "thbgm.fmt is {} bytes: {whole} whole {RECORD_LEN}-byte records and {over} bytes \
             over, and no prefix of fewer than {RECORD_LEN} bytes leaves a table whose records \
             name tracks that fit the thbgm.dat{}",
            bytes.len(),
            match failures.first() {
                Some(error) => format!("; the first attempt said: {error}"),
                None => String::new(),
            }
        )))
    }

    /// Parses the table whose records start at `start`.
    fn parse_from(bytes: &[u8], start: usize, data_length: u64) -> Result<Self> {
        if start >= bytes.len() {
            return Err(DataError::Truncated("thbgm.fmt"));
        }
        let mut tracks = Vec::new();
        for index in 0..(bytes.len() - start) / RECORD_LEN {
            let base = (start + index * RECORD_LEN) as u64;
            let name_field = read_at(bytes, base, 16, "thbgm.fmt name")?;
            // A NUL first byte ends the table.
            if name_field[0] == 0 {
                break;
            }
            // A record read at the wrong offset holds whatever bytes happen to be there,
            // so a control byte in the name field means this is not the table. TH19's and
            // TH20's real names are Shift-JIS, which this keeps as its bytes rather than
            // refusing: demanding UTF-8 here rejected both titles' whole music index while
            // TH07.5's ASCII one parsed, which is exactly what the device reports showed.
            let name = crate::names::from_field(name_field).ok_or_else(|| {
                DataError::corrupt("thbgm.fmt holds a track name with control bytes in it")
            })?;
            let offset = u64::from(u32_at(bytes, base + 16, "thbgm.fmt offset")?);
            let intro = sample_bytes(bytes, base + 24, &name)?;
            let looped = sample_bytes(bytes, base + 28, &name)?;
            let format = TrackFormat {
                format_tag: u16_at(bytes, base + 32, "thbgm.fmt tag")?,
                channels: u16_at(bytes, base + 34, "thbgm.fmt channels")?,
                sample_rate: u32_at(bytes, base + 36, "thbgm.fmt rate")?,
                avg_bytes_per_sec: u32_at(bytes, base + 40, "thbgm.fmt rate")?,
                block_align: u16_at(bytes, base + 44, "thbgm.fmt align")?,
                bits_per_sample: u16_at(bytes, base + 46, "thbgm.fmt bits")?,
            };
            if format.format_tag != 1 {
                return Err(DataError::Unsupported(format!(
                    "{name}: sample format tag {} is not PCM",
                    format.format_tag
                )));
            }
            if format.block_align as usize != format.frame_bytes() || format.frame_bytes() == 0 {
                return Err(DataError::corrupt(format!(
                    "{name}: {} bytes per frame does not match {} channels of {} bits",
                    format.block_align, format.channels, format.bits_per_sample
                )));
            }
            let total = u64::from(intro) + u64::from(looped);
            if offset + total > data_length {
                return Err(DataError::corrupt(format!(
                    "{name}: occupies {offset}..{} of a {data_length}-byte thbgm.dat",
                    offset + total
                )));
            }
            tracks.push(Track { index, name, offset, intro_bytes: intro, loop_bytes: looped, format });
        }
        if tracks.is_empty() {
            return Err(DataError::corrupt("thbgm.fmt lists no tracks"));
        }
        Ok(Self { tracks })
    }

    /// Track by table position.
    pub fn track(&self, index: usize) -> Option<&Track> {
        self.tracks.get(index)
    }

    /// Track by its exact name, case-insensitively.
    pub fn track_named(&self, name: &str) -> Option<&Track> {
        self.tracks
            .iter()
            .find(|track| track.name.eq_ignore_ascii_case(name))
    }

    /// The first track whose name matches any of `candidates`, in the caller's order.
    ///
    /// Music selection is the game's decision, not this module's: a caller that wants the
    /// stage 3 theme asks for the names the original game uses, and gets an error when
    /// the imported `thbgm.dat` does not have them, rather than a substitute track.
    pub fn find(&self, candidates: &[&str]) -> Option<&Track> {
        candidates
            .iter()
            .find_map(|candidate| self.track_named(candidate))
    }
}

/// A `thbgm.dat` plus the `thbgm.fmt` that indexes it.
pub struct Bgm {
    fmt: BgmFmt,
    source: Box<dyn Source>,
}

impl std::fmt::Debug for Bgm {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Bgm")
            .field("tracks", &self.fmt.tracks.len())
            .finish_non_exhaustive()
    }
}

impl Bgm {
    /// Open a `thbgm.dat` and the `thbgm.fmt` beside it.
    pub fn open(dat: impl AsRef<Path>, fmt: impl AsRef<Path>) -> Result<Self> {
        let source = FileSource::open(dat.as_ref())?;
        let length = source.len();
        let fmt_bytes = std::fs::read(fmt.as_ref()).map_err(|error| {
            DataError::Io(format!("cannot read {}: {error}", fmt.as_ref().display()))
        })?;
        let fmt = BgmFmt::parse(&fmt_bytes, length)?;
        Ok(Self { fmt, source: Box::new(source) })
    }

    /// Open a `thbgm.dat` with an index found somewhere other than beside it.
    ///
    /// The releases keep `thbgm.fmt` both loose and inside the title's own archive, so an
    /// import can carry only the second form. That is still the game's own index, and both
    /// the player and the inspection read it rather than reporting the music absent.
    pub fn open_indexed(dat: impl AsRef<Path>, index: &[u8]) -> Result<Self> {
        let source = FileSource::open(dat.as_ref())?;
        let length = source.len();
        let fmt = BgmFmt::parse(index, length)?;
        Ok(Self { fmt, source: Box::new(source) })
    }

    /// Build from an in-memory `thbgm.dat` and `thbgm.fmt`. Used by the tests.
    pub fn from_parts(dat: Vec<u8>, fmt_bytes: &[u8]) -> Result<Self> {
        let fmt = BgmFmt::parse(fmt_bytes, dat.len() as u64)?;
        Ok(Self { fmt, source: Box::new(dat) })
    }

    /// The parsed index.
    pub fn fmt(&self) -> &BgmFmt {
        &self.fmt
    }

    /// Read one track's PCM into memory, ready to play.
    pub fn load(&mut self, index: usize) -> Result<Player> {
        let track = self
            .fmt
            .track(index)
            .ok_or_else(|| DataError::corrupt(format!("no music track {index}")))?
            .clone();
        let mut bytes = vec![
            0u8;
            usize::try_from(track.total_bytes()).map_err(|_| {
                DataError::corrupt(format!("{} is too large to load", track.name))
            })?
        ];
        self.source.read_exact_at(track.offset, &mut bytes)?;
        Player::from_bytes(&track, &bytes)
    }

    /// Read one track by name.
    pub fn load_named(&mut self, name: &str) -> Result<Player> {
        let index = self
            .fmt
            .track_named(name)
            .map(|track| track.index)
            .ok_or_else(|| {
                DataError::Io(format!(
                    "thbgm.fmt has no track named {name}; the import needs the game's \
                     own thbgm.dat and thbgm.fmt"
                ))
            })?;
        self.load(index)
    }
}

/// Read one of the sample-length fields, which the format declares signed.
///
/// The lengths are byte counts, so a negative value is a broken table rather than a
/// meaningful number, and is refused.
fn sample_bytes(bytes: &[u8], offset: u64, name: &str) -> Result<u32> {
    let field = i32::from_le_bytes(
        read_at(bytes, offset, 4, "thbgm.fmt length")?
            .try_into()
            .expect("read_at returned four bytes"),
    );
    u32::try_from(field).map_err(|_| {
        DataError::corrupt(format!("{name}: negative sample length {field}"))
    })
}

/// A track decoded to signed 16-bit samples, with its loop point.
///
/// Reading past the end of the looped section wraps to the loop start, which is what the
/// games do; there is no "end of track" state for BGM.
#[derive(Debug)]
pub struct Player {
    track: Track,
    /// Interleaved samples: intro followed by the looped section.
    samples: Vec<i16>,
    /// Sample frame where the loop begins.
    loop_frame: usize,
    /// Sample frame just past the loop's end.
    loop_end: usize,
    /// Next sample frame to emit.
    position: usize,
}

impl Player {
    /// Build a player from a track and the bytes it occupies.
    pub fn from_bytes(track: &Track, bytes: &[u8]) -> Result<Self> {
        if bytes.len() as u64 != track.total_bytes() {
            return Err(DataError::corrupt(format!(
                "{}: expected {} bytes, got {}",
                track.name,
                track.total_bytes(),
                bytes.len()
            )));
        }
        let sample_bytes = usize::from(track.format.bits_per_sample / 8);
        let samples: Vec<i16> = match track.format.bits_per_sample {
            16 => bytes
                .chunks_exact(2)
                .map(|pair| i16::from_le_bytes([pair[0], pair[1]]))
                .collect(),
            8 => {
                // thbgm.dat is 16-bit in every release this launcher targets; an 8-bit
                // track is widened rather than played as noise.
                bytes.iter().map(|byte| (i16::from(*byte) - 128) * 256).collect()
            }
            other => {
                return Err(DataError::Unsupported(format!(
                    "{}: {other}-bit PCM",
                    track.name
                )))
            }
        };
        let _ = sample_bytes;
        let loop_frame = track.intro_frames() as usize;
        let loop_end = loop_frame + track.loop_frames() as usize;
        let expected = (track.intro_frames() + track.loop_frames()) as usize
            * usize::from(track.format.channels);
        if samples.len() < expected {
            return Err(DataError::Truncated("music track samples"));
        }
        Ok(Self {
            track: track.clone(),
            samples,
            loop_frame,
            loop_end,
            position: 0,
        })
    }

    /// The track being played.
    pub fn track(&self) -> &Track {
        &self.track
    }

    /// Sample frame the loop restarts at.
    pub fn loop_frame(&self) -> usize {
        self.loop_frame
    }

    /// Sample frame where the loop section ends (exclusive).
    pub fn loop_end(&self) -> usize {
        self.loop_end
    }

    /// Where playback currently is, in sample frames.
    pub fn position(&self) -> usize {
        self.position
    }

    /// Rewind to the start of the intro.
    pub fn restart(&mut self) {
        self.position = 0;
    }

    /// Fill `out` with interleaved stereo frames, looping as needed.
    ///
    /// A mono track is duplicated to both channels, because the mixer downstream is
    /// stereo. Returns how many frames were written, which is `out.len() / 2` unless the
    /// requested buffer is odd-length.
    pub fn read_stereo(&mut self, out: &mut [i16]) -> Result<usize> {
        let frames = out.len() / 2;
        let channels = usize::from(self.track.format.channels);
        for frame in 0..frames {
            let source = self.position * channels;
            let (left, right) = if channels == 2 {
                (self.samples[source], self.samples[source + 1])
            } else {
                (self.samples[source], self.samples[source])
            };
            out[frame * 2] = left;
            out[frame * 2 + 1] = right;

            self.position += 1;
            // The intro is played once. Reaching its end jumps into the loop; reaching
            // the loop's end jumps back to the loop's start, forever.
            if self.position >= self.loop_end {
                self.position = self.loop_frame;
            }
        }
        Ok(frames)
    }

    /// Seconds of audio before the loop point, for the manifest and for tests.
    pub fn intro_seconds(&self) -> f32 {
        if self.track.format.sample_rate == 0 {
            return 0.0;
        }
        self.loop_frame as f32 / self.track.format.sample_rate as f32
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// Build a `thbgm.fmt` record.
    fn record(name: &str, offset: u32, intro: u32, looped: u32, channels: u16, rate: u32) -> Vec<u8> {
        let mut out = vec![0u8; RECORD_LEN];
        let bytes = name.as_bytes();
        assert!(bytes.len() < 16);
        out[..bytes.len()].copy_from_slice(bytes);
        out[16..20].copy_from_slice(&offset.to_le_bytes());
        out[20..24].copy_from_slice(&looped.to_le_bytes()); // preload size
        out[24..28].copy_from_slice(&intro.to_le_bytes());
        out[28..32].copy_from_slice(&looped.to_le_bytes());
        out[32..34].copy_from_slice(&1u16.to_le_bytes()); // PCM
        out[34..36].copy_from_slice(&channels.to_le_bytes());
        out[36..40].copy_from_slice(&rate.to_le_bytes());
        let frame = channels * 2;
        out[40..44].copy_from_slice(&(rate * u32::from(frame)).to_le_bytes());
        out[44..46].copy_from_slice(&frame.to_le_bytes());
        out[46..48].copy_from_slice(&16u16.to_le_bytes());
        out
    }

    /// A two-track `thbgm.dat`/`thbgm.fmt` pair with distinct, checkable samples.
    pub fn pair() -> (Vec<u8>, Vec<u8>) {
        // Track 0: 2 intro frames + 2 loop frames, stereo, at 1000 Hz.
        let intro = [1i16, 2, 3, 4];
        let looped = [5i16, 6, 7, 8];
        let mut dat = Vec::new();
        for sample in intro.iter().chain(looped.iter()) {
            dat.extend_from_slice(&sample.to_le_bytes());
        }
        // Track 1: mono, one intro frame and one loop frame.
        let second_offset = dat.len() as u32;
        for sample in [100i16, 200] {
            dat.extend_from_slice(&sample.to_le_bytes());
        }
        let mut fmt = record("th19_01", 0, 8, 8, 2, 1000);
        fmt.extend_from_slice(&record("th19_02", second_offset, 2, 2, 1, 1000));
        fmt.extend_from_slice(&[0u8; RECORD_LEN]); // terminator
        (dat, fmt)
    }

    #[test]
    fn the_index_reports_offsets_loops_and_formats() {
        let (dat, fmt) = pair();
        let index = BgmFmt::parse(&fmt, dat.len() as u64).unwrap();
        assert_eq!(index.tracks.len(), 2);
        let first = index.track(0).unwrap();
        assert_eq!(first.name, "th19_01");
        assert_eq!(first.offset, 0);
        assert_eq!(first.intro_bytes, 8);
        assert_eq!(first.loop_bytes, 8);
        assert_eq!(first.loop_frame(), 2);
        assert_eq!(first.loop_frames(), 2);
        assert_eq!(first.format.channels, 2);
        assert_eq!(index.track_named("TH19_02").unwrap().index, 1);
        assert!(index.find(&["th19_03", "th19_02"]).is_some());
        assert!(index.find(&["th19_09"]).is_none());
    }

    #[test]
    fn a_shift_jis_track_name_still_parses() {
        // TH19 and TH20 name their tracks in Shift-JIS. Demanding UTF-8 rejected both
        // whole indexes on device — "no prefix of fewer than 52 bytes leaves a table whose
        // records name tracks that fit the thbgm.dat" — while TH07.5's ASCII table parsed
        // its 34 tracks, so the names, not the tables, were the problem.
        let mut fmt = record("placeholder", 0, 4, 4, 1, 1000);
        let sjis = [0x82u8, 0xa0, 0x82, 0xa2]; // 「あい」 in Shift-JIS
        fmt[..sjis.len()].copy_from_slice(&sjis);
        for byte in fmt.iter_mut().take(16).skip(sjis.len()) {
            *byte = 0;
        }
        let index = BgmFmt::parse(&fmt, 64).expect("a Shift-JIS name is a name");
        assert_eq!(index.tracks[0].name, "sjis:82a082a2");
    }

    #[test]
    fn a_track_that_runs_past_the_end_of_the_dat_is_refused() {
        let (dat, mut fmt) = pair();
        fmt[28..32].copy_from_slice(&9_999u32.to_le_bytes()); // loop length
        assert!(matches!(
            BgmFmt::parse(&fmt, dat.len() as u64),
            Err(DataError::Corrupt(message)) if message.contains("occupies")
        ));
    }

    /// The shape of a TH19/TH20 index: a 17-byte prefix, then the records, no terminator.
    ///
    /// The device documents give the two sizes this is derived from: TH19's `thbgm.fmt` is
    /// 1,265 bytes and TH20's is 1,005 — 24 and 19 records of 52 bytes plus 17 either way.
    fn prefixed(fmt: &[u8]) -> Vec<u8> {
        let mut out = vec![0u8; 17];
        out[0..4].copy_from_slice(b"BGM\0");
        // The terminator record is what a prefix makes unnecessary.
        let records = fmt.len() / RECORD_LEN;
        out.extend_from_slice(&fmt[..records.saturating_sub(1) * RECORD_LEN]);
        out
    }

    #[test]
    fn a_th19_index_whose_table_starts_after_a_prefix_is_read() {
        let (dat, fmt) = pair();
        let bytes = prefixed(&fmt);
        // 17 bytes over a whole number of records is what the device files measure.
        assert_eq!(bytes.len() % RECORD_LEN, 17);
        let index = BgmFmt::parse(&bytes, dat.len() as u64).expect("the table after the prefix");
        assert_eq!(index.tracks.len(), 2);
        assert_eq!(index.tracks[0].name, "th19_01");
        assert_eq!(index.tracks[1].name, "th19_02", "positions are counted from the table");
        assert_eq!(index.tracks[1].offset, 16, "the second track starts after the first");
        assert_eq!(index.track_named("th19_02").unwrap().index, 1);
    }

    #[test]
    fn a_prefix_over_records_that_are_not_a_table_is_still_refused() {
        // Same shape, but the "records" are not records: no name, no format, no range.
        let mut bytes = vec![0u8; 17];
        bytes.extend(std::iter::repeat_n(0x7fu8, 2 * RECORD_LEN));
        let error = BgmFmt::parse(&bytes, 1024).unwrap_err().to_string();
        assert!(error.contains("whole 52-byte records"), "{error}");
    }

    #[test]
    fn a_fmt_that_is_not_a_whole_number_of_records_is_refused() {
        let (dat, mut fmt) = pair();
        fmt.push(0);
        assert!(matches!(
            BgmFmt::parse(&fmt, dat.len() as u64),
            Err(DataError::Unsupported(message)) if message.contains("records")
        ));
    }

    #[test]
    fn playback_plays_the_intro_once_then_loops_forever() {
        let (dat, fmt) = pair();
        let mut bgm = Bgm::from_parts(dat, &fmt).unwrap();
        let mut player = bgm.load(0).unwrap();
        // Frames: (1,2) (3,4) then the loop (5,6) (7,8) repeating.
        let mut out = vec![0i16; 2 * 6];
        player.read_stereo(&mut out).unwrap();
        assert_eq!(
            out,
            vec![1, 2, 3, 4, 5, 6, 7, 8, 5, 6, 7, 8],
            "the intro must not repeat and the loop must not stop"
        );
        assert_eq!(player.loop_frame(), 2);
        assert_eq!(player.intro_seconds(), 0.002);
    }

    #[test]
    fn a_mono_track_is_duplicated_to_both_channels() {
        let (dat, fmt) = pair();
        let mut bgm = Bgm::from_parts(dat, &fmt).unwrap();
        let mut player = bgm.load(1).unwrap();
        let mut out = vec![0i16; 2 * 3];
        player.read_stereo(&mut out).unwrap();
        // One intro frame (100) and a one-frame loop (200): after the intro the loop is
        // the only thing left, so it repeats 200 rather than returning to the intro.
        assert_eq!(out, vec![100, 100, 200, 200, 200, 200]);
    }

    #[test]
    fn loading_a_track_by_a_name_the_import_does_not_have_is_an_error() {
        let (dat, fmt) = pair();
        let mut bgm = Bgm::from_parts(dat, &fmt).unwrap();
        assert!(matches!(
            bgm.load_named("th19_42"),
            Err(DataError::Io(message)) if message.contains("thbgm.fmt has no track")
        ));
    }
}
