//! RIFF/WAVE decoding, including the `smpl` loop chunk.
//!
//! TH07.5's soundtrack is not a `thbgm.dat`/`thbgm.fmt` pair like the later games: every
//! track in `th075bgm.dat` is a complete RIFF file, and the loop points the game loops it
//! with live in a `smpl` chunk inside that file. Reading the WAV and *not* the loop chunk
//! yields a track that stops after its intro instead of repeating, which is why this
//! module reads both.
//!
//! Only what the games use is implemented: PCM (`wFormatTag` 1) at 8 or 16 bits, mono or
//! stereo, with the loop points a `smpl` chunk may carry. Compressed payloads are
//! reported as unsupported rather than decoded as noise.

use crate::{read_at, u16_at, u32_at, DataError, Result};

/// The `fmt ` chunk of a WAV, reduced to the fields playback needs.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct WaveFormat {
    /// `wFormatTag`: 1 is uncompressed PCM, which is all these games use.
    pub format_tag: u16,
    /// 1 for mono, 2 for stereo.
    pub channels: u16,
    /// Samples per second.
    pub sample_rate: u32,
    /// Bytes per sample frame (`channels * bits / 8`).
    pub block_align: u16,
    /// Bits per sample: 8 or 16.
    pub bits_per_sample: u16,
}

impl WaveFormat {
    /// How many sample *frames* a byte count holds.
    pub fn frames(&self, bytes: usize) -> usize {
        if self.block_align == 0 {
            return 0;
        }
        bytes / usize::from(self.block_align)
    }
}

/// A loop point from the `smpl` chunk.
///
/// The original games store the points the sampler should loop between; for a BGM track
/// that is where the intro ends and the repeat begins. Both values are sample frames, and
/// `end` is the last frame of the loop rather than one past it — the chunk format defines
/// it that way, and treating it as exclusive shortens every repeat by one frame.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LoopPoint {
    /// First sample frame of the looped section.
    pub start: u32,
    /// Last sample frame of the looped section, inclusive.
    pub end: u32,
    /// How many times to repeat: 0 means forever, which is what BGM uses.
    pub play_count: u32,
}

/// A parsed RIFF/WAVE file, borrowing its bytes.
#[derive(Debug)]
pub struct Wav<'a> {
    /// The decoded `fmt ` fields.
    pub format: WaveFormat,
    /// The `data` chunk's payload, still in the file's own byte order.
    pub data: &'a [u8],
    /// Where `data` starts in the file, for [`read_frames_of`].
    data_start: usize,
    /// Every loop the `smpl` chunk declares, in file order.
    pub loops: Vec<LoopPoint>,
}

impl<'a> Wav<'a> {
    /// Parse a complete RIFF file.
    ///
    /// The RIFF length field is deliberately ignored in favour of the actual slice
    /// length: files that were copied around, or that a user's archive stores with a
    /// stale size, would otherwise be truncated at an arbitrary point.
    pub fn parse(bytes: &'a [u8]) -> Result<Self> {
        if bytes.len() < 12 {
            return Err(DataError::Truncated("RIFF header"));
        }
        if &bytes[..4] != b"RIFF" {
            return Err(DataError::BadMagic {
                found: String::from_utf8_lossy(&bytes[..4]).into_owned(),
                expected: "RIFF",
            });
        }
        if &bytes[8..12] != b"WAVE" {
            return Err(DataError::BadMagic {
                found: String::from_utf8_lossy(&bytes[8..12]).into_owned(),
                expected: "WAVE",
            });
        }

        let mut format: Option<WaveFormat> = None;
        let mut data: Option<&[u8]> = None;
        let mut data_start = 0usize;
        let mut loops = Vec::new();

        let mut cursor = 12u64;
        while cursor + 8 <= bytes.len() as u64 {
            let id = read_at(bytes, cursor, 4, "WAV chunk id")?;
            let size = u32::from(u32_at(bytes, cursor + 4, "WAV chunk size")?) as u64;
            let body = cursor + 8;
            let available = (bytes.len() as u64).saturating_sub(body);
            // A truncated final chunk is common in extracted files; take what is there
            // for `data` and refuse a structural chunk that is short.
            let length = size.min(available);
            match id {
                b"fmt " => {
                    if length < 16 {
                        return Err(DataError::Truncated("WAV fmt chunk"));
                    }
                    format = Some(WaveFormat {
                        format_tag: u16_at(bytes, body, "fmt tag")?,
                        channels: u16_at(bytes, body + 2, "fmt channels")?,
                        sample_rate: u32_at(bytes, body + 4, "fmt sample rate")?,
                        block_align: u16_at(bytes, body + 12, "fmt block align")?,
                        bits_per_sample: u16_at(bytes, body + 14, "fmt bits")?,
                    });
                }
                b"data" => {
                    data = Some(read_at(bytes, body, length as usize, "WAV data")?);
                    data_start = body as usize;
                }
                b"smpl" => loops = parse_smpl(read_at(bytes, body, length as usize, "WAV smpl")?)?,
                _ => {}
            }
            // Chunks are word-aligned: an odd size is followed by a pad byte.
            cursor = body + size + (size & 1);
        }

        let format = format.ok_or_else(|| DataError::corrupt("the WAV has no fmt chunk"))?;
        let data = data.ok_or_else(|| DataError::corrupt("the WAV has no data chunk"))?;
        if format.format_tag != 1 {
            return Err(DataError::Unsupported(format!(
                "WAV format tag {} is not PCM",
                format.format_tag
            )));
        }
        if !matches!(format.bits_per_sample, 8 | 16) {
            return Err(DataError::Unsupported(format!(
                "WAV at {} bits per sample",
                format.bits_per_sample
            )));
        }
        if format.channels == 0 || !matches!(format.channels, 1 | 2) {
            return Err(DataError::Unsupported(format!(
                "WAV with {} channels",
                format.channels
            )));
        }
        if format.block_align as usize != usize::from(format.channels) * usize::from(format.bits_per_sample / 8)
        {
            return Err(DataError::corrupt(format!(
                "the WAV says {} bytes per frame, which is not {} channels of {} bits",
                format.block_align, format.channels, format.bits_per_sample
            )));
        }
        Ok(Self { format, data, data_start, loops })
    }

    /// What a player needs to read frames later, from an owned copy of the same file.
    ///
    /// A `Wav` borrows the file it was parsed from, which is right for validation and wrong
    /// for a track that outlives the read. This carries the fields across, so
    /// [`read_frames_of`] can read an owned `Vec<u8>` without copying the samples twice or
    /// leaking the file to keep a borrow alive.
    pub fn info(&self) -> WavInfo {
        WavInfo {
            format: self.format,
            loop_point: self.loop_point(),
            data_start: self.data_start,
            data_len: self.data.len(),
            frames: self.frame_count(),
        }
    }

    /// Number of sample frames in the file.
    pub fn frame_count(&self) -> usize {
        self.format.frames(self.data.len())
    }

    /// The loop to play this track with, if it declares one.
    ///
    /// A track may declare several loops (the chunk supports up to 32); BGM uses the
    /// first, which is also what the original games read.
    pub fn loop_point(&self) -> Option<LoopPoint> {
        self.loops.first().copied()
    }

    /// Copy `frames` sample frames into `out`, converting to signed 16-bit.
    ///
    /// `start_frame` and `frames` are in sample frames; `out` must hold
    /// `frames * channels` values. 8-bit PCM is unsigned in WAV, so it is centred here.
    pub fn read_frames(&self, start_frame: usize, frames: usize, out: &mut [i16]) -> Result<()> {
        read_frames_of(&self.info(), self.data, start_frame, frames, out)
    }
}

/// Everything about a WAV that outlives the borrow of the file it was parsed from.
#[derive(Debug, Clone, Copy)]
pub struct WavInfo {
    /// The `fmt ` fields.
    pub format: WaveFormat,
    /// The loop to play the track with, if the `smpl` chunk declares one.
    pub loop_point: Option<LoopPoint>,
    /// Offset of the `data` payload inside the file.
    pub data_start: usize,
    /// Length of the `data` payload.
    pub data_len: usize,
    /// Sample frames in the payload.
    pub frames: usize,
}

impl WavInfo {
    /// The `data` payload inside the file these were parsed from.
    pub fn data<'a>(&self, file: &'a [u8]) -> Result<&'a [u8]> {
        file.get(self.data_start..self.data_start + self.data_len)
            .ok_or_else(|| DataError::Truncated("WAV sample data"))
    }
}

/// Copy `frames` sample frames out of a `data` payload, converting to signed 16-bit.
///
/// The payload is passed separately from [`WavInfo`] so a caller holding an owned copy of
/// the file can read from it; [`Wav::read_frames`] is this function over its own slice.
pub fn read_frames_of(
    info: &WavInfo,
    data: &[u8],
    start_frame: usize,
    frames: usize,
    out: &mut [i16],
) -> Result<()> {
    let channels = usize::from(info.format.channels);
    let needed = frames * channels;
    if out.len() < needed {
        return Err(DataError::corrupt(format!(
            "read_frames needs {needed} values, got {}",
            out.len()
        )));
    }
    let bytes_per_sample = usize::from(info.format.bits_per_sample / 8);
    let frame_bytes = channels * bytes_per_sample;
    let start = start_frame
        .checked_mul(frame_bytes)
        .ok_or_else(|| DataError::corrupt("frame offset overflows"))?;
    let end = start
        .checked_add(needed * bytes_per_sample)
        .ok_or_else(|| DataError::corrupt("frame offset overflows"))?;
    let slice = data
        .get(start..end)
        .ok_or_else(|| DataError::Truncated("WAV sample data"))?;
    for (index, chunk) in slice.chunks_exact(bytes_per_sample).enumerate() {
        out[index] = match bytes_per_sample {
            1 => (i16::from(chunk[0]) - 128) * 256,
            _ => i16::from_le_bytes([chunk[0], chunk[1]]),
        };
    }
    Ok(())
}

/// Parse the body of a `smpl` chunk.
///
/// Layout: eight `u32` fields of preamble, then `num_sample_loops` records of six `u32`
/// fields (`cue_point_id`, `type`, `start`, `end`, `fraction`, `play_count`).
fn parse_smpl(body: &[u8]) -> Result<Vec<LoopPoint>> {
    if body.len() < 36 {
        return Err(DataError::Truncated("smpl chunk"));
    }
    let count = u32::from(u32_at(body, 28, "smpl loop count")?) as usize;
    // The preamble is followed by the loops themselves, then optional sampler data.
    let mut loops = Vec::with_capacity(count.min(32));
    for index in 0..count {
        let base = 36 + index * 24;
        if base + 24 > body.len() {
            return Err(DataError::Truncated("smpl loop record"));
        }
        let start = u32::from(u32_at(body, base as u64 + 8, "smpl loop start")?);
        let end = u32::from(u32_at(body, base as u64 + 12, "smpl loop end")?);
        let play_count = u32::from(u32_at(body, base as u64 + 20, "smpl loop play count")?);
        if end < start {
            return Err(DataError::corrupt(format!(
                "smpl loop {index} ends at {end} before it starts at {start}"
            )));
        }
        loops.push(LoopPoint { start, end, play_count });
    }
    Ok(loops)
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// Build a PCM WAV with an optional loop, the way the TH07.5 soundtrack stores one.
    pub fn build(channels: u16, sample_rate: u32, bits: u16, samples: &[i16], loop_point: Option<(u32, u32)>) -> Vec<u8> {
        let mut data = Vec::new();
        for sample in samples {
            if bits == 8 {
                data.push(((*sample >> 8) + 128) as u8);
            } else {
                data.extend_from_slice(&sample.to_le_bytes());
            }
        }
        let mut fmt = Vec::new();
        fmt.extend_from_slice(&1u16.to_le_bytes());
        fmt.extend_from_slice(&channels.to_le_bytes());
        fmt.extend_from_slice(&sample_rate.to_le_bytes());
        let block_align = channels * (bits / 8);
        fmt.extend_from_slice(&(sample_rate * u32::from(block_align)).to_le_bytes());
        fmt.extend_from_slice(&block_align.to_le_bytes());
        fmt.extend_from_slice(&bits.to_le_bytes());

        let mut body = Vec::new();
        body.extend_from_slice(b"WAVE");
        body.extend_from_slice(b"fmt ");
        body.extend_from_slice(&(fmt.len() as u32).to_le_bytes());
        body.extend_from_slice(&fmt);
        body.extend_from_slice(b"data");
        body.extend_from_slice(&(data.len() as u32).to_le_bytes());
        body.extend_from_slice(&data);
        if let Some((start, end)) = loop_point {
            let mut smpl = vec![0u8; 36];
            smpl[28..32].copy_from_slice(&1u32.to_le_bytes()); // one loop
            smpl.extend_from_slice(&0u32.to_le_bytes()); // cue point id
            smpl.extend_from_slice(&0u32.to_le_bytes()); // type: forward
            smpl.extend_from_slice(&start.to_le_bytes());
            smpl.extend_from_slice(&end.to_le_bytes());
            smpl.extend_from_slice(&0u32.to_le_bytes()); // fraction
            smpl.extend_from_slice(&0u32.to_le_bytes()); // play count: forever
            body.extend_from_slice(b"smpl");
            body.extend_from_slice(&(smpl.len() as u32).to_le_bytes());
            body.extend_from_slice(&smpl);
        }
        let mut file = Vec::new();
        file.extend_from_slice(b"RIFF");
        file.extend_from_slice(&(body.len() as u32).to_le_bytes());
        file.extend_from_slice(&body);
        file
    }

    #[test]
    fn a_stereo_wav_round_trips_its_samples() {
        let samples: Vec<i16> = (0..64).map(|index| (index * 97) as i16).collect();
        let file = build(2, 44_100, 16, &samples, None);
        let wav = Wav::parse(&file).unwrap();
        assert_eq!(wav.format.channels, 2);
        assert_eq!(wav.format.sample_rate, 44_100);
        assert_eq!(wav.frame_count(), 32);
        let mut out = vec![0i16; 16];
        wav.read_frames(4, 8, &mut out).unwrap();
        assert_eq!(&out[..], &samples[8..24]);
    }

    #[test]
    fn an_eight_bit_wav_is_centred_on_zero() {
        // 8-bit WAV is unsigned; 0x80 is silence and must come back as 0, not as -128.
        let samples = vec![0i16, -32768, 32512];
        let file = build(1, 22_050, 8, &samples, None);
        let wav = Wav::parse(&file).unwrap();
        let mut out = vec![0i16; 3];
        wav.read_frames(0, 3, &mut out).unwrap();
        assert_eq!(out[0], 0);
        assert_eq!(out[1], -32768);
        assert_eq!(out[2], 32512);
    }

    #[test]
    fn the_smpl_chunk_supplies_the_loop_points() {
        let file = build(2, 44_100, 16, &[0i16; 200], Some((64, 99)));
        let wav = Wav::parse(&file).unwrap();
        let loop_point = wav.loop_point().expect("a loop was declared");
        assert_eq!(loop_point.start, 64);
        assert_eq!(loop_point.end, 99);
        // Play count 0 means "repeat forever", which is what a BGM track wants.
        assert_eq!(loop_point.play_count, 0);
    }

    #[test]
    fn a_wav_without_a_smpl_chunk_reports_no_loop() {
        let file = build(1, 44_100, 16, &[0i16; 8], None);
        assert!(Wav::parse(&file).unwrap().loop_point().is_none());
    }

    #[test]
    fn an_odd_sized_chunk_is_word_aligned() {
        // A 3-byte chunk is followed by one pad byte; without the pad the next chunk id
        // is read from the wrong offset and the file appears to have no data chunk.
        let samples = vec![0i16; 8];
        let mut file = build(1, 44_100, 16, &samples, None);
        // Insert a "junk" chunk of length 3 right after the RIFF/WAVE header.
        let mut with_junk = Vec::new();
        with_junk.extend_from_slice(&file[..12]);
        with_junk.extend_from_slice(b"junk");
        with_junk.extend_from_slice(&3u32.to_le_bytes());
        with_junk.extend_from_slice(&[0xAA, 0xBB, 0xCC, 0x00]);
        with_junk.extend_from_slice(&file[12..]);
        let riff_len = (with_junk.len() - 8) as u32;
        with_junk[4..8].copy_from_slice(&riff_len.to_le_bytes());
        file = with_junk;
        let wav = Wav::parse(&file).unwrap();
        assert_eq!(wav.frame_count(), 8);
    }

    #[test]
    fn a_non_pcm_wav_is_reported_rather_than_played_as_noise() {
        let mut file = build(1, 44_100, 16, &[0i16; 8], None);
        // Rewrite the format tag to 2 (ADPCM).
        let fmt_offset = 12 + 8;
        file[fmt_offset] = 2;
        assert!(matches!(
            Wav::parse(&file),
            Err(DataError::Unsupported(message)) if message.contains("not PCM")
        ));
    }
}
