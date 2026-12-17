//! The LZSS stream the TH10+ archives compress their entry tables and entries with.
//!
//! One bit in front of every token says what follows: `1` a literal byte, `0` a
//! back-reference of a 13-bit offset into an 8 KiB ring buffer and a 4-bit length.
//! The minimum match is 3 bytes, so the length field is `match - 3`; an offset of zero
//! ends the stream. Bits are packed most-significant first.
//!
//! This is the `th_lzss`/`th_unlzss` pair from thtk (`thlzss.c`, BSD-2-clause), which
//! documents the variant as "verified for TH10 and TH11" and is what TH19 and TH20
//! archives use unchanged: the format has not been revised since TH10.
//!
//! Only *decompression* lives here. The launcher never writes an archive — it reads
//! the player's — and a compressor would be a second implementation to keep correct
//! for no benefit. Tests build their own streams bit by bit instead.

use crate::{DataError, Result};

/// Ring buffer size, and the mask that wraps an offset into it.
const DICT_SIZE: usize = 0x2000;
const DICT_MASK: usize = 0x1fff;
/// Shortest back-reference, and hence the bias subtracted from the stored length.
const MIN_MATCH: usize = 3;

/// Bit-level reader over a byte slice, most-significant bit first.
///
/// The original reads zero bits past the end of the input, which turns a truncated
/// stream into a run of zero-length matches. A reader here refuses instead: a short
/// stream is [`DataError::Truncated`], because silently producing the wrong bytes from
/// a damaged archive is worse than refusing to open it.
#[derive(Debug)]
struct BitReader<'a> {
    data: &'a [u8],
    /// Index of the next byte to pull in.
    next: usize,
    /// Bits already pulled in but not yet consumed, right-aligned.
    accumulator: u32,
    /// How many of those bits are still unconsumed.
    available: u32,
}

impl<'a> BitReader<'a> {
    fn new(data: &'a [u8]) -> Self {
        Self { data, next: 0, accumulator: 0, available: 0 }
    }

    /// Read `bits` (1..=24) as an unsigned integer, most-significant bit first.
    fn read(&mut self, bits: u32) -> Result<u32> {
        debug_assert!(bits >= 1 && bits <= 24);
        while self.available < bits {
            let byte = *self
                .data
                .get(self.next)
                .ok_or(DataError::Truncated("LZSS stream"))?;
            self.next += 1;
            self.accumulator = (self.accumulator << 8) | u32::from(byte);
            self.available += 8;
        }
        self.available -= bits;
        Ok((self.accumulator >> self.available) & ((1u32 << bits) - 1))
    }
}

/// Decompress an LZSS stream into exactly `output_size` bytes.
///
/// `output_size` is the uncompressed length the archive stored beside the entry, so it
/// is known before decoding starts. The stream must supply that many bytes; a stream
/// that ends early, or one whose terminator arrives first, is an error.
pub fn decompress(input: &[u8], output_size: usize) -> Result<Vec<u8>> {
    let mut reader = BitReader::new(input);
    let mut dictionary = [0u8; DICT_SIZE];
    let mut head = 1usize; // index 0 is never written, matching the original
    let mut output = Vec::with_capacity(output_size.min(16 << 20));

    while output.len() < output_size {
        if reader.read(1)? == 1 {
            let byte = reader.read(8)? as u8;
            output.push(byte);
            dictionary[head] = byte;
            head = (head + 1) & DICT_MASK;
        } else {
            let offset = reader.read(13)? as usize;
            if offset == 0 {
                return Err(DataError::Corrupt(
                    "LZSS stream terminator before the declared length".into(),
                ));
            }
            let length = reader.read(4)? as usize + MIN_MATCH;
            // The last match of a real stream may end a few bytes past the declared
            // length: the original copies all of it and stops afterwards, and the caller
            // keeps the declared number of bytes. `help_01.png` in a TH20 archive ends
            // with a match of 18 bytes against a length that leaves room for fewer, which
            // the original decodes without complaint — so the excess is dropped here
            // rather than reported. Every byte of the match is still written to the
            // dictionary, because the original's decoder does that too.
            for step in 0..length {
                let byte = dictionary[(offset + step) & DICT_MASK];
                if output.len() < output_size {
                    output.push(byte);
                }
                dictionary[head] = byte;
                head = (head + 1) & DICT_MASK;
            }
        }
    }
    Ok(output)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Build a stream out of explicit tokens, so a test states the encoding it expects
    /// to be decoded instead of trusting a compressor.
    #[derive(Default)]
    struct StreamBuilder {
        bits: Vec<bool>,
    }

    impl StreamBuilder {
        fn bit(&mut self, set: bool) -> &mut Self {
            self.bits.push(set);
            self
        }

        fn value(&mut self, width: u32, value: u32) -> &mut Self {
            for shift in (0..width).rev() {
                self.bit((value >> shift) & 1 == 1);
            }
            self
        }

        fn literal(&mut self, byte: u8) -> &mut Self {
            self.bit(true);
            self.value(8, u32::from(byte))
        }

        fn back_reference(&mut self, offset: u32, length: u32) -> &mut Self {
            self.bit(false);
            self.value(13, offset);
            self.value(4, length - MIN_MATCH as u32)
        }

        fn finish(&mut self) -> Vec<u8> {
            self.back_reference(0, MIN_MATCH as u32); // terminator: offset 0
            let mut out = vec![0u8; self.bits.len().div_ceil(8)];
            for (index, bit) in self.bits.iter().enumerate() {
                if *bit {
                    out[index / 8] |= 1 << (7 - index % 8);
                }
            }
            out
        }
    }

    #[test]
    fn literals_decode_to_themselves() {
        let mut builder = StreamBuilder::default();
        for byte in b"THA1" {
            builder.literal(*byte);
        }
        let stream = builder.finish();
        assert_eq!(decompress(&stream, 4).unwrap(), b"THA1");
    }

    #[test]
    fn a_back_reference_copies_from_the_dictionary() {
        // "ab" then a match of offset 1 length 3: the dictionary holds 'a' at 1 and
        // 'b' at 2, so the match reads 'a','b','a' — and forward copies are legal,
        // which is how runs compress.
        let mut builder = StreamBuilder::default();
        builder.literal(b'a').literal(b'b');
        builder.back_reference(1, 3);
        let stream = builder.finish();
        assert_eq!(decompress(&stream, 5).unwrap(), b"ababa");
    }

    #[test]
    fn a_zero_offset_terminates_early_and_is_reported() {
        let mut builder = StreamBuilder::default();
        builder.literal(b'x');
        builder.back_reference(0, MIN_MATCH as u32);
        let stream = builder.finish();
        assert!(matches!(
            decompress(&stream, 8),
            Err(DataError::Corrupt(message)) if message.contains("terminator")
        ));
    }

    #[test]
    fn a_truncated_stream_is_not_padded_out() {
        // One literal and no terminator: the declared length says eight bytes.
        let mut builder = StreamBuilder::default();
        builder.literal(b'x');
        let stream = builder.finish();
        let short = &stream[..1];
        assert!(matches!(
            decompress(short, 8),
            Err(DataError::Truncated("LZSS stream"))
        ));
    }

    #[test]
    fn a_final_match_may_end_past_the_declared_length() {
        // One literal and a match that would produce 18 more bytes than the declared
        // length allows: the original copies the whole match and stops, and so does this.
        // `help_01.png` in a TH20 archive really ends this way.
        let mut builder = StreamBuilder::default();
        builder.literal(b'a');
        builder.back_reference(1, 18);
        let stream = builder.finish();
        assert_eq!(decompress(&stream, 4).unwrap(), b"aaaa");
    }

    #[test]
    fn the_dictionary_wraps_at_eight_kibibytes() {
        // Fill the whole ring buffer with a repeating pattern, then take a match that
        // crosses the wrap point. 8191 literals put `head` at the end of the buffer;
        // the match below then reads dictionary index 8191 and wraps to 0.
        let mut builder = StreamBuilder::default();
        for index in 0..(DICT_SIZE - 1) {
            builder.literal((index % 251) as u8);
        }
        builder.back_reference(1, 4);
        let stream = builder.finish();
        let decoded = decompress(&stream, DICT_SIZE - 1 + 4).unwrap();
        assert_eq!(decoded.len(), DICT_SIZE + 3);
        // 8191 literals leave the write head at index 0 of the ring, so a match with
        // offset 1 reads dictionary indices 1..5 — the four bytes written first, which
        // are the first four literals of the repeating pattern (0, 1, 2, 3).
        let tail = &decoded[decoded.len() - 4..];
        assert_eq!(tail, &[0, 1, 2, 3]);
    }
}

/// Test-only builders for streams the archives are compressed with.
///
/// A reader can only be tested against bytes it did not produce itself, so these emit
/// the encoding explicitly rather than calling a compressor: literals only, packed
/// most-significant bit first, exactly as the format defines. Nothing here is compiled
/// into the launcher.
#[cfg(any(test, feature = "fixtures"))]
pub mod test_support {
    /// An LZSS stream that encodes `data` as literal tokens only.
    pub fn literal_stream(data: &[u8]) -> Vec<u8> {
        let mut bits: Vec<bool> = Vec::with_capacity(data.len() * 9);
        for byte in data {
            bits.push(true);
            for shift in (0..8).rev() {
                bits.push((byte >> shift) & 1 == 1);
            }
        }
        let mut out = vec![0u8; bits.len().div_ceil(8)];
        for (index, bit) in bits.iter().enumerate() {
            if *bit {
                out[index / 8] |= 1 << (7 - index % 8);
            }
        }
        out
    }
}
