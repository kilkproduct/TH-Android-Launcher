//! A second DEFLATE decoder, written independently of [`crate::inflate`].
//!
//! Why a second one. A device report on 2026-12-18 listed thirteen sprite sheets whose PNG
//! image data produced the wrong Adler-32, and whose decoded length was a few bytes or a few
//! hundred bytes away from what the page's own header states — `pl15` and `pl06` by +1639 and
//! +146, `pl13b` by −8, `pl08f` by −144, `pl00f` by +900. A length that is wrong in both
//! directions is not a checksum disagreement; it is a decoder that read the bits differently.
//! Comparing the first decoder with zlib over hundreds of streams zlib encoded does not
//! settle it, because every one of those streams agrees: whatever goes wrong needs the data
//! the device holds, and that data is not in this repository.
//!
//! So this exists: a decoder that shares no code with the first one — a bit index instead of
//! an accumulator, a plain walk instead of a lookup table, its own copy of the RFC's tables —
//! so that the two disagreeing is evidence about *which* one is wrong, and the two agreeing is
//! evidence about the stream. [`crate::inflate::zlib_decompress_sized`] runs it only when the
//! first decoder's answer does not match the trailer the encoder wrote, and accepts the second
//! answer only when *that* answer matches it: a decode that reproduces the encoder's own
//! checksum is not a guess, whatever went wrong the first time.
//!
//! The walk is the one RFC 1951 describes and `puff.c` demonstrates: compare the code read so
//! far against the number of codes of each length.

use crate::{DataError, Result};

/// Largest output this decoder will produce for one call, as in [`crate::inflate`].
const MAX_OUTPUT: usize = 256 << 20;

/// Length codes: the base length and how many extra bits follow, RFC 1951 §3.2.5.
const LENGTH_BASE: [u16; 29] = [
    3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115,
    131, 163, 195, 227, 258,
];
const LENGTH_EXTRA: [u8; 29] = [
    0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0,
];

/// Distance codes, likewise.
const DISTANCE_BASE: [u16; 30] = [
    1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537,
    2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577,
];
const DISTANCE_EXTRA: [u8; 30] = [
    0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13,
    13,
];

/// Bits, read one at a time from a bit index.
///
/// There is no accumulator and no read-ahead, so `used` is the position the decoder actually
/// reached, not a position reconstructed from what it happened to have buffered. That is the
/// whole point of a second implementation: the first one keeps a 32-bit window, and a mistake
/// in how many of those bits it had consumed would make the trailer look like the wrong four
/// bytes.
struct Bits<'a> {
    data: &'a [u8],
    /// How many bits have been read.
    bit: usize,
}

impl<'a> Bits<'a> {
    fn new(data: &'a [u8]) -> Self {
        Self { data, bit: 0 }
    }

    fn bit(&mut self) -> Result<u32> {
        let byte = self.bit / 8;
        let shift = self.bit % 8;
        let value = self
            .data
            .get(byte)
            .copied()
            .ok_or(DataError::Truncated("DEFLATE stream"))?;
        self.bit += 1;
        Ok(u32::from((value >> shift) & 1))
    }

    fn bits(&mut self, count: u32) -> Result<u32> {
        let mut value = 0u32;
        for index in 0..count {
            value |= self.bit()? << index;
        }
        Ok(value)
    }

    /// Skip to the next byte boundary, as a stored block requires.
    fn align(&mut self) {
        self.bit = (self.bit + 7) & !7;
    }

    /// Read `count` whole bytes, for a stored block.
    fn take_bytes(&mut self, count: usize) -> Result<&'a [u8]> {
        self.align();
        let start = self.bit / 8;
        let end = start
            .checked_add(count)
            .ok_or_else(|| DataError::corrupt("a stored block's length overflows"))?;
        let slice = self
            .data
            .get(start..end)
            .ok_or(DataError::Truncated("DEFLATE stored block"))?;
        self.bit = end * 8;
        Ok(slice)
    }

    /// How many bytes the stream used, rounded up: whatever follows starts on a boundary.
    fn used(&self) -> usize {
        (self.bit + 7) / 8
    }
}

/// A canonical Huffman table: how many codes of each length, and the symbols in code order.
struct Codes {
    counts: [u16; 16],
    symbols: Vec<u16>,
}

impl Codes {
    fn new(lengths: &[u8]) -> Result<Self> {
        let mut counts = [0u16; 16];
        for length in lengths {
            if *length > 15 {
                return Err(DataError::corrupt("a Huffman code is longer than 15 bits"));
            }
            counts[usize::from(*length)] += 1;
        }
        // A length of zero means "no code", not a code of no bits.
        counts[0] = 0;
        let mut offsets = [0u16; 16];
        for length in 1..16 {
            offsets[length] = offsets[length - 1] + counts[length - 1];
        }
        let mut symbols = vec![0u16; lengths.len()];
        for (symbol, length) in lengths.iter().enumerate() {
            if *length != 0 {
                let at = offsets[usize::from(*length)] as usize;
                symbols[at] = symbol as u16;
                offsets[usize::from(*length)] += 1;
            }
        }
        Ok(Self { counts, symbols })
    }

    fn decode(&self, bits: &mut Bits<'_>) -> Result<u16> {
        let mut code = 0i32;
        let mut first = 0i32;
        let mut index = 0usize;
        for length in 1..16 {
            code |= bits.bit()? as i32;
            let count = i32::from(self.counts[length]);
            if code - first < count {
                return self
                    .symbols
                    .get((index + (code - first) as usize) as usize)
                    .copied()
                    .ok_or_else(|| DataError::corrupt("a Huffman symbol is out of range"));
            }
            index += count as usize;
            first = (first + count) << 1;
            code <<= 1;
        }
        Err(DataError::corrupt("invalid Huffman code"))
    }
}

/// Decompress a raw DEFLATE stream, and say how many input bytes it used.
///
/// The caller decides whether the trailer that follows is where it expected one; this
/// decoder only reports where it stopped.
pub fn inflate(input: &[u8]) -> Result<(Vec<u8>, usize)> {
    let mut bits = Bits::new(input);
    let mut output = Vec::new();
    loop {
        let last = bits.bit()? == 1;
        match bits.bits(2)? {
            0 => stored(&mut bits, &mut output)?,
            1 => {
                let (literals, distances) = fixed()?;
                block(&mut bits, &mut output, &literals, &distances)?;
            }
            2 => {
                let (literals, distances) = dynamic(&mut bits)?;
                block(&mut bits, &mut output, &literals, &distances)?;
            }
            other => {
                return Err(DataError::corrupt(format!(
                    "DEFLATE block type {other} is reserved"
                )))
            }
        }
        if output.len() > MAX_OUTPUT {
            return Err(DataError::corrupt("decompressed data exceeds the size limit"));
        }
        if last {
            return Ok((output, bits.used()));
        }
    }
}

fn stored(bits: &mut Bits<'_>, output: &mut Vec<u8>) -> Result<()> {
    bits.align();
    let length = bits.bits(16)? as usize;
    let complement = bits.bits(16)? as usize;
    if length != (!complement & 0xffff) {
        return Err(DataError::corrupt(
            "a stored DEFLATE block's length does not match its complement",
        ));
    }
    let bytes = bits.take_bytes(length)?;
    if output.len() + bytes.len() > MAX_OUTPUT {
        return Err(DataError::corrupt("decompressed data exceeds the size limit"));
    }
    output.extend_from_slice(bytes);
    Ok(())
}

/// The fixed tables of RFC 1951 §3.2.6, built for this call: the fallback path is not hot, and
/// building them keeps this decoder free of shared state as well as of shared code.
fn fixed() -> Result<(Codes, Codes)> {
    let mut literal_lengths = [0u8; 288];
    for (symbol, length) in literal_lengths.iter_mut().enumerate() {
        *length = match symbol {
            0..=143 => 8,
            144..=255 => 9,
            256..=279 => 7,
            _ => 8,
        };
    }
    let distance_lengths = [5u8; 30];
    Ok((
        Codes::new(&literal_lengths)?,
        Codes::new(&distance_lengths)?,
    ))
}

fn dynamic(bits: &mut Bits<'_>) -> Result<(Codes, Codes)> {
    const ORDER: [usize; 19] = [
        16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15,
    ];
    let literal_count = bits.bits(5)? as usize + 257;
    let distance_count = bits.bits(5)? as usize + 1;
    let code_count = bits.bits(4)? as usize + 4;
    if literal_count > 286 || distance_count > 30 {
        return Err(DataError::corrupt(format!(
            "a dynamic block declares {literal_count} literal and {distance_count} distance codes"
        )));
    }
    let mut code_lengths = [0u8; 19];
    for index in 0..code_count {
        code_lengths[ORDER[index]] = bits.bits(3)? as u8;
    }
    let code_table = Codes::new(&code_lengths)?;

    let total = literal_count + distance_count;
    let mut lengths = Vec::with_capacity(total);
    while lengths.len() < total {
        let symbol = code_table.decode(bits)?;
        match symbol {
            0..=15 => lengths.push(symbol as u8),
            16 => {
                let previous = *lengths.last().ok_or_else(|| {
                    DataError::corrupt("a repeat code has nothing to repeat")
                })?;
                let repeat = 3 + bits.bits(2)?;
                for _ in 0..repeat {
                    lengths.push(previous);
                }
            }
            17 => {
                let repeat = 3 + bits.bits(3)?;
                for _ in 0..repeat {
                    lengths.push(0);
                }
            }
            18 => {
                let repeat = 11 + bits.bits(7)?;
                for _ in 0..repeat {
                    lengths.push(0);
                }
            }
            other => {
                return Err(DataError::corrupt(format!(
                    "code-length symbol {other} is not defined"
                )))
            }
        }
        if lengths.len() > total {
            return Err(DataError::corrupt(
                "a repeat code overruns the declared code counts",
            ));
        }
    }
    Ok((
        Codes::new(&lengths[..literal_count])?,
        Codes::new(&lengths[literal_count..])?,
    ))
}

fn block(
    bits: &mut Bits<'_>,
    output: &mut Vec<u8>,
    literals: &Codes,
    distances: &Codes,
) -> Result<()> {
    loop {
        let symbol = literals.decode(bits)?;
        match symbol {
            0..=255 => {
                if output.len() >= MAX_OUTPUT {
                    return Err(DataError::corrupt("decompressed data exceeds the size limit"));
                }
                output.push(symbol as u8);
            }
            256 => return Ok(()),
            257..=285 => {
                let index = usize::from(symbol - 257);
                let length = u32::from(LENGTH_BASE[index])
                    + bits.bits(u32::from(LENGTH_EXTRA[index]))?;
                let distance_symbol = distances.decode(bits)?;
                if distance_symbol >= 30 {
                    return Err(DataError::corrupt(format!(
                        "distance symbol {distance_symbol} is not defined"
                    )));
                }
                let distance_index = usize::from(distance_symbol);
                let distance = u32::from(DISTANCE_BASE[distance_index])
                    + bits.bits(u32::from(DISTANCE_EXTRA[distance_index]))?;
                if distance == 0 || distance as usize > output.len() {
                    return Err(DataError::corrupt(format!(
                        "a back-reference points {distance} bytes back, before the start"
                    )));
                }
                if output.len() + length as usize > MAX_OUTPUT {
                    return Err(DataError::corrupt("decompressed data exceeds the size limit"));
                }
                let start = output.len() - distance as usize;
                for step in 0..length as usize {
                    let byte = output[start + step];
                    output.push(byte);
                }
            }
            other => {
                return Err(DataError::corrupt(format!(
                    "literal/length symbol {other} is not defined"
                )))
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Streams zlib itself wrote, with what it says they hold.
    struct Case {
        name: &'static str,
        compressed: &'static [u8],
        length: usize,
        adler: u32,
    }

    const CASES: &[Case] = &[
        Case {
            name: "a dynamic block of repeated words",
            compressed: &[
                0x78, 0xda, 0x2b, 0x2e, 0x28, 0xca, 0x2c, 0x49, 0x55, 0x28, 0xce, 0x48, 0x4d, 0x2d,
                0x51, 0x28, 0x1e, 0xe5, 0x8c, 0x72, 0x46, 0x39, 0xa3, 0x9c, 0x51, 0xce, 0x48, 0xe7,
                0x00, 0x00, 0xe0, 0xf9, 0x50, 0x9f,
            ],
            length: 1560,
            adler: 0xe0f9_509f,
        },
        Case {
            name: "a stored block",
            compressed: &[
                0x78, 0x01, 0x01, 0x2b, 0x00, 0xd4, 0xff, 0x74, 0x68, 0x65, 0x20, 0x71, 0x75, 0x69,
                0x63, 0x6b, 0x20, 0x62, 0x72, 0x6f, 0x77, 0x6e, 0x20, 0x66, 0x6f, 0x78, 0x20, 0x6a,
                0x75, 0x6d, 0x70, 0x73, 0x20, 0x6f, 0x76, 0x65, 0x72, 0x20, 0x74, 0x68, 0x65, 0x20,
                0x6c, 0x61, 0x7a, 0x79, 0x20, 0x64, 0x6f, 0x67, 0x61, 0x3c, 0x0f, 0xfa,
            ],
            length: 43,
            adler: 0x613c_0ffa,
        },
        Case {
            name: "a run of one byte",
            compressed: &[
                0x78, 0x9c, 0xed, 0xc1, 0x31, 0x01, 0x00, 0x00, 0x00, 0xc2, 0xa0, 0xac, 0xeb, 0x5f,
                0xc2, 0x14, 0x7e, 0x40, 0x01, 0x00, 0x00, 0x00, 0x00, 0x6f, 0x03, 0x4b, 0x6f, 0x66,
                0xf2,
            ],
            length: 5000,
            adler: 0x4b6f_66f2,
        },
        Case {
            name: "a fixed-code block",
            compressed: &[
                0x78, 0x01, 0x73, 0xf3, 0x8c, 0x70, 0x75, 0x51, 0x70, 0x1b, 0x25, 0x69, 0x4c, 0x02,
                0x00, 0x39, 0x66, 0x5d, 0xc1,
            ],
            length: 360,
            adler: 0x3966_5dc1,
        },
    ];

    #[test]
    fn every_stream_decodes_to_the_length_and_checksum_zlib_states() {
        for case in CASES {
            let (output, consumed) = inflate(&case.compressed[2..]).expect(case.name);
            assert_eq!(output.len(), case.length, "{}", case.name);
            assert_eq!(adler32(&output), case.adler, "{}", case.name);
            // The trailer follows the DEFLATE body on a byte boundary.
            assert_eq!(consumed + 2, case.compressed.len() - 4, "{}", case.name);
        }
    }

    #[test]
    fn the_two_decoders_agree_on_every_stream_the_crate_holds() {
        // The first decoder and this one are independent, so agreeing with each other on
        // streams neither wrote is worth as much as agreeing with zlib.
        for case in CASES {
            let fast = crate::inflate::zlib_decompress(case.compressed).expect(case.name);
            let (reference, _) = inflate(&case.compressed[2..]).expect(case.name);
            assert_eq!(fast, reference, "{}", case.name);
        }
    }

    #[test]
    fn a_damaged_stream_is_refused_rather_than_decoded_into_something_plausible() {
        for case in CASES {
            for cut in 2..case.compressed.len() {
                let truncated = &case.compressed[..cut];
                if let Ok((output, _)) = inflate(&truncated[2..]) {
                    // A prefix can legitimately end on a final block; what it must not do is
                    // claim more bytes than the whole stream holds.
                    assert!(output.len() <= case.length, "{} at {cut}", case.name);
                }
            }
        }
    }

    fn adler32(data: &[u8]) -> u32 {
        const MOD: u32 = 65_521;
        let (mut a, mut b) = (1u32, 0u32);
        for chunk in data.chunks(5_552) {
            for byte in chunk {
                a += u32::from(*byte);
                b += a;
            }
            a %= MOD;
            b %= MOD;
        }
        (b << 16) | a
    }
}
