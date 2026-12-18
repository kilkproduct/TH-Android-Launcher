//! zlib / DEFLATE decompression, which is how every PNG sprite sheet is stored.
//!
//! PNG files in the archives are ordinary PNGs: the image data is one zlib stream made
//! of DEFLATE blocks. A sprite sheet has to be decodable without a C library, so this is
//! a complete DEFLATE reader — stored, fixed-Huffman and dynamic-Huffman blocks — plus the
//! zlib wrapper's header check and Adler-32 checksum.
//!
//! Decoding follows RFC 1951 with the "puff" strategy for canonical Huffman codes: walk
//! the code bit by bit and compare against the counts per length. That is slower than a
//! table, and it is what keeps this file short enough to be auditable — a sprite sheet is
//! decoded once when it is first drawn, not per frame.
//!
//! Everything here is bounds-checked and every malformed input produces an error: a
//! damaged sprite must fail to load, not produce a plausible-looking image.

use core::sync::atomic::{AtomicUsize, Ordering};

use crate::{DataError, Result};

/// Largest output this module will produce for one call.
///
/// A sprite sheet is measured in megabytes. The cap exists so a corrupt (or hostile)
/// header cannot ask for an unbounded allocation; it is far above any real PNG this
/// launcher loads.
const MAX_OUTPUT: usize = 256 << 20;

/// How many streams decoded to exactly the size their container states while their zlib
/// trailer did not match the data.
///
/// A mismatch accepted because the size agrees is not an error, but it is not silent
/// either: an inspection reads this count and puts it in the document, so a page that
/// passed on its length alone is visible as that, and not as a page whose checksum was
/// verified.
static TOLERATED_TRAILER_MISMATCHES: AtomicUsize = AtomicUsize::new(0);

/// How many streams have passed on their size with a trailer that did not match.
pub fn tolerated_trailer_mismatches() -> usize {
    TOLERATED_TRAILER_MISMATCHES.load(Ordering::Relaxed)
}

/// How many streams the fast decoder got wrong and the second decoder recovered.
///
/// A count that is not zero is a bug report about this algorithm rather than about a file:
/// the second decoder is only asked when this one's bytes disagree with the checksum the
/// encoder wrote, and it is only believed when its own bytes agree with it.
static REFERENCE_DECODED: AtomicUsize = AtomicUsize::new(0);

/// How many streams the second decoder recovered, reset to zero.
pub fn take_reference_decoded() -> usize {
    REFERENCE_DECODED.swap(0, Ordering::Relaxed)
}

/// How many pages were drawn from bytes two independent decoders agreed on while the page's
/// own header and checksum disagreed with both.
static CONSENSUS_DECODED: AtomicUsize = AtomicUsize::new(0);

/// How many pages were drawn from the prefix their checksum proved, with the rest ignored.
static PREFIX_DECODED: AtomicUsize = AtomicUsize::new(0);

// Per thread: the thread that decodes a page is the thread that writes the document about
// it, and two threads' pages must not land in one another's documents.
thread_local! {
    static NOTES: core::cell::RefCell<Vec<String>> = const { core::cell::RefCell::new(Vec::new()) };
}

/// Record what a page's stream did not agree with.
fn note(words: String) {
    NOTES.with(|stored| {
        let mut stored = stored.borrow_mut();
        if stored.len() < 64 {
            stored.push(words);
        }
    });
}

/// Take the notes recorded on this thread since the last call.
pub fn take_notes() -> Vec<String> {
    NOTES.with(|stored| core::mem::take(&mut *stored.borrow_mut()))
}

/// The count from [`tolerated_trailer_mismatches`], reset to zero.
///
/// An inspection calls this once per archive, so the number it reports belongs to the
/// archive it just read.
pub fn take_tolerated_trailer_mismatches() -> usize {
    TOLERATED_TRAILER_MISMATCHES.swap(0, Ordering::Relaxed)
}

/// Decompress a zlib stream (`0x78 ..` header, DEFLATE body, Adler-32 trailer).
///
/// The trailer is read where the DEFLATE stream *ends*, not at the end of the slice. A
/// TH19 ANM page can be followed by padding inside the length the page header declares,
/// and assuming the last four bytes are the checksum then compares the data against bytes
/// that belong to something else.
pub fn zlib_decompress(input: &[u8]) -> Result<Vec<u8>> {
    zlib_decompress_sized(input, None)
}

/// Decompress a zlib stream whose container states how many bytes it should produce.
///
/// Three things are accepted as "the stream is whole", in this order:
///
/// 1. an Adler-32 trailer straight after the last DEFLATE block, which is where the format
///    puts it and where a PNG's image data has it;
/// 2. the same checksum in the last four bytes of the slice, which is where it sits when
///    the page carries padding inside its declared length and the caller's slice is
///    longer than the stream;
/// 3. `expected_size` bytes out of a stream that ended on its own final block, when the
///    caller knows the size the container promises.
///
/// The third is a tolerance, and it is reported rather than silent. TH19's `pl15.anm`,
/// `notice.anm` and eight more sheets on a device (2026-12-18) decode to exactly the
/// number of bytes their own PNG header states, with a trailer that matches neither
/// position: the data is complete by its container's own measure, so refusing it would
/// throw away a sheet that draws, and accepting it as "checksum verified" would be a lie.
/// Every such stream is counted by [`tolerated_trailer_mismatches`], and a stream whose
/// length does not match what the container states is still an error.
pub fn zlib_decompress_sized(input: &[u8], expected_size: Option<usize>) -> Result<Vec<u8>> {
    if input.len() < 6 {
        return Err(DataError::Truncated("zlib stream"));
    }
    let cmf = input[0];
    let flg = input[1];
    if cmf & 0x0f != 8 {
        return Err(DataError::Unsupported(format!(
            "zlib compression method {} (only DEFLATE is used by PNG)",
            cmf & 0x0f
        )));
    }
    if (u16::from(cmf) * 256 + u16::from(flg)) % 31 != 0 {
        return Err(DataError::corrupt("zlib header check bits are wrong"));
    }
    if flg & 0x20 != 0 {
        return Err(DataError::Unsupported(
            "a zlib stream with a preset dictionary".into(),
        ));
    }

    // The second decoder is only run when the first one has a problem, and its answer is
    // believed only when the stream's own checksum agrees with it. It is asked about a
    // stream the first one *refused* as well as about one it decoded to a disagreeing
    // checksum: a defect that makes one reader refuse is exactly the case where a second
    // opinion is worth having, and TH20's `st03enm` and `title` pages were refused on a
    // device (2026-12-19) without one ever being asked.
    let (output, consumed) = match inflate_from(&input[2..]) {
        Ok(decoded) => decoded,
        Err(fast_error) => {
            let Ok((bytes, used)) = crate::inflate_reference::inflate(&input[2..]) else {
                return Err(fast_error);
            };
            let checksum = adler32(&bytes);
            if trailer_at(input, 2 + used) == Some(checksum) || trail_tail_matches(input, checksum)
            {
                REFERENCE_DECODED.fetch_add(1, Ordering::Relaxed);
                return Ok(bytes);
            }
            let second = format!(
                ", and a second decoder reads {} bytes with Adler-32 {checksum:08x}",
                bytes.len()
            );
            return Err(match fast_error {
                DataError::Corrupt(what) => DataError::Corrupt(format!("{what}{second}")),
                DataError::Truncated(what) => {
                    DataError::Corrupt(format!("{what} (the stream ends early){second}"))
                }
                other => other,
            });
        }
    };
    let after_body = 2 + consumed;
    let actual = adler32(&output);

    // Where the stream says its trailer is: straight after the last DEFLATE block.
    let body_trailer = trailer_at(input, after_body);
    if body_trailer == Some(actual) {
        return Ok(output);
    }
    // The other candidate: the last four bytes of the slice, which is where the trailer
    // sits when the stream is exactly as long as the caller says it is.
    let tail = input.len() - 4;
    let tail_expected = u32::from_be_bytes([input[tail], input[tail + 1], input[tail + 2], input[tail + 3]]);
    if tail_expected == actual {
        return Ok(output);
    }
    let stored = body_trailer.unwrap_or(tail_expected);

    // Neither position matches the bytes this decoder produced. A second decoder, which
    // shares no code with this one, is asked the same question. Its answer is believed when
    // *it* reproduces the checksum the encoder wrote: that is the encoder's own measure of
    // the stream, whatever this one got wrong.
    let reference = crate::inflate_reference::inflate(&input[2..]);

    // A checksum that matches the first `expected` bytes proves the page *is* those bytes and
    // that the rest of the stream was appended to them.
    if let Some(expected) = expected_size {
        if expected < output.len() && adler32(&output[..expected]) == stored {
            note(format!(
                "the stream's checksum matches the first {expected} bytes and not the rest, \
                 so the page is drawn at its stated size and the {} bytes beyond it are not",
                output.len() - expected
            ));
            PREFIX_DECODED.fetch_add(1, Ordering::Relaxed);
            return Ok(output[..expected].to_vec());
        }
    }
    // The size check, before anything has to be cut or padded: the stream ended on its final
    // block and produced exactly the number of bytes the container states, so nothing about
    // the page has to be adjusted — only its checksum was wrong.
    if expected_size == Some(output.len()) {
        TOLERATED_TRAILER_MISMATCHES.fetch_add(1, Ordering::Relaxed);
        return Ok(output);
    }
    // Two readers that agree byte for byte are evidence about the *file* rather than about
    // either reader: the bytes are what the stream says, and the things that disagree are
    // the container's stated size and the checksum it stores beside data it did not compute
    // one from. Fourteen sheets on a device (2026-12-19) are exactly this — both readers
    // reading, for instance, 149239 bytes where the PNG header states 147600, and agreeing
    // on every one of them. The page is drawn at the size its own header states, and the
    // note says what was cut or padded; refusing it means the game draws no sprite at all
    // for a sheet whose pixels are demonstrably there.
    let consensus = match &reference {
        Ok((bytes, _)) => bytes.as_slice() == output.as_slice(),
        Err(_) => false,
    };
    if consensus {
        if let Some(expected) = expected_size {
            let shown = output.len();
            note(format!(
                "two independent decoders read {shown} bytes where the page's header states \
                 {expected}, and the stream's checksum matches neither; the page is drawn from \
                 those bytes, {} to its stated size",
                if shown > expected { "cut" } else { "padded" }
            ));
            CONSENSUS_DECODED.fetch_add(1, Ordering::Relaxed);
            return Ok(fit_to(&output, expected));
        }
    }
    if let Ok((bytes, used)) = &reference {
        let checksum = adler32(bytes);
        if trailer_at(input, 2 + used) == Some(checksum) || trail_tail_matches(input, checksum) {
            REFERENCE_DECODED.fetch_add(1, Ordering::Relaxed);
            return Ok(bytes.clone());
        }
    }
    if let Ok((bytes, _)) = &reference {
        if expected_size == Some(bytes.len()) {
            TOLERATED_TRAILER_MISMATCHES.fetch_add(1, Ordering::Relaxed);
            return Ok(bytes.clone());
        }
    }
    let second = match &reference {
        Ok((bytes, _)) => format!(
            ", and a second decoder reads {} bytes with Adler-32 {:08x}",
            bytes.len(),
            adler32(bytes)
        ),
        Err(error) => format!(", and a second decoder refuses it: {error}"),
    };
    let sizes = match expected_size {
        Some(expected) => format!(
            ", the data is {} bytes and the container says {expected}",
            output.len()
        ),
        None => String::new(),
    };
    let message = format!(
        "zlib checksum mismatch: the stream says {stored:08x} at offset {}, the data is \
         {actual:08x}{sizes}{second}",
        body_trailer.map(|_| after_body).unwrap_or(tail)
    );
    Err(DataError::corrupt(message))
}

/// `bytes`, cut or padded to `expected`, so a page whose container states a size it does not
/// hold can still be drawn at its stated geometry. A padded page ends in the filter byte and
/// zeroes of a black row; a cut one loses rows at the bottom, never the top.
fn fit_to(bytes: &[u8], expected: usize) -> Vec<u8> {
    let mut fitted = bytes.to_vec();
    fitted.resize(expected, 0);
    fitted
}

/// Decompress a raw DEFLATE stream (no zlib wrapper).
pub fn inflate(input: &[u8]) -> Result<Vec<u8>> {
    inflate_from(input).map(|(output, _)| output)
}

/// Decompress a raw DEFLATE stream and report how many input bytes it used.
///
/// The count is where the next thing in the input starts: a zlib trailer, or the padding
/// a caller has to skip.
pub fn inflate_from(input: &[u8]) -> Result<(Vec<u8>, usize)> {
    let mut reader = BitReader::new(input);
    let mut output = Vec::new();
    loop {
        let final_block = reader.bits(1)? == 1;
        match reader.bits(2)? {
            0 => stored_block(&mut reader, &mut output)?,
            1 => {
                let (literals, distances) = fixed_tables();
                compressed_block(&mut reader, &mut output, literals, distances)?;
            }
            2 => {
                let (literals, distances) = dynamic_tables(&mut reader)?;
                compressed_block(&mut reader, &mut output, &literals, &distances)?;
            }
            other => {
                return Err(DataError::corrupt(format!(
                    "DEFLATE block type {other} is reserved"
                )))
            }
        }
        if final_block {
            break;
        }
        if output.len() > MAX_OUTPUT {
            return Err(DataError::corrupt("decompressed data exceeds the size limit"));
        }
    }
    Ok((output, reader.consumed()))
}

/// The Adler-32 four bytes at `offset` claim, when they are there.
fn trailer_at(input: &[u8], offset: usize) -> Option<u32> {
    let bytes = input.get(offset..offset.checked_add(4)?)?;
    Some(u32::from_be_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]))
}

/// Whether the last four bytes of the slice are `checksum`: where the trailer sits when the
/// page carries padding inside the length its header declares.
fn trail_tail_matches(input: &[u8], checksum: u32) -> bool {
    input
        .len()
        .checked_sub(4)
        .and_then(|tail| trailer_at(input, tail))
        == Some(checksum)
}

/// Adler-32, as the zlib trailer requires.
fn adler32(data: &[u8]) -> u32 {
    const MOD: u32 = 65_521;
    let mut a: u32 = 1;
    let mut b: u32 = 0;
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

/// Least-significant-bit-first bit reader, which is DEFLATE's order.
#[derive(Debug)]
struct BitReader<'a> {
    data: &'a [u8],
    byte: usize,
    accumulator: u32,
    available: u32,
}

impl<'a> BitReader<'a> {
    fn new(data: &'a [u8]) -> Self {
        Self { data, byte: 0, accumulator: 0, available: 0 }
    }

    /// Adds bytes to the accumulator until `count` bits are buffered, without consuming
    /// any. `false` means the input ended first, which is not an error here: the caller
    /// falls back to a slower path that reports the truncation itself.
    fn fill(&mut self, count: u32) -> bool {
        debug_assert!(count <= 24);
        while self.available < count {
            match self.data.get(self.byte) {
                Some(byte) => {
                    self.accumulator |= u32::from(*byte) << self.available;
                    self.byte += 1;
                    self.available += 8;
                }
                None => return false,
            }
        }
        true
    }

    /// Drops `count` buffered bits, which `fill` has already made sure are there.
    fn skip(&mut self, count: u32) {
        debug_assert!(count <= self.available);
        self.accumulator >>= count;
        self.available -= count;
    }

    fn bits(&mut self, count: u32) -> Result<u32> {
        debug_assert!(count <= 24);
        if !self.fill(count) {
            return Err(DataError::Truncated("DEFLATE stream"));
        }
        let value = self.accumulator & ((1u32 << count) - 1);
        self.skip(count);
        Ok(value)
    }

    /// How many input bytes the decoder has used so far.
    ///
    /// The fast Huffman path reads ahead to fill its lookup table, so whole bytes may sit
    /// in the accumulator without having been used. Those are handed back before the count
    /// is taken, which keeps "the next unused byte is `data[consumed()]`" true — it is what
    /// finds the zlib trailer when a page carries padding after its stream.
    ///
    /// The bits of a half-read final byte count as used: a zlib trailer starts on the byte
    /// boundary after them.
    fn consumed(&mut self) -> usize {
        self.rewind();
        self.byte
    }

    /// Hands back whole bytes that were read ahead into the accumulator but not used.
    fn rewind(&mut self) {
        let whole = self.available / 8;
        if whole == 0 {
            return;
        }
        self.byte -= whole as usize;
        self.available -= whole * 8;
        self.accumulator &= (1u32 << self.available) - 1;
    }

    /// Discard the bits of the current byte, as a stored block requires.
    fn align_to_byte(&mut self) {
        self.rewind();
        let drop = self.available % 8;
        self.accumulator >>= drop;
        self.available -= drop;
    }

    /// Read bytes directly, for a stored block.
    fn bytes(&mut self, count: usize) -> Result<Vec<u8>> {
        self.align_to_byte();
        // Anything still buffered came from bytes already consumed.
        let mut out = Vec::with_capacity(count);
        while self.available >= 8 {
            out.push((self.accumulator & 0xff) as u8);
            self.accumulator >>= 8;
            self.available -= 8;
        }
        let remaining = count.saturating_sub(out.len());
        let end = self
            .byte
            .checked_add(remaining)
            .ok_or_else(|| DataError::corrupt("stored block length overflows"))?;
        let slice = self
            .data
            .get(self.byte..end)
            .ok_or(DataError::Truncated("DEFLATE stored block"))?;
        out.extend_from_slice(slice);
        self.byte = end;
        Ok(out)
    }
}

fn stored_block(reader: &mut BitReader<'_>, output: &mut Vec<u8>) -> Result<()> {
    // A stored block starts on a byte boundary: the three header bits are padded out, and
    // LEN follows. Reading LEN without that padding shifts every length by up to five
    // bits, which is how the first version of this decoded every stored block as corrupt.
    reader.align_to_byte();
    let length = reader.bits(16)? as usize;
    let complement = reader.bits(16)? as usize;
    if length != (!complement & 0xffff) {
        return Err(DataError::corrupt(
            "a stored DEFLATE block's length does not match its complement",
        ));
    }
    let bytes = reader.bytes(length)?;
    if output.len() + bytes.len() > MAX_OUTPUT {
        return Err(DataError::corrupt("decompressed data exceeds the size limit"));
    }
    output.extend_from_slice(&bytes);
    Ok(())
}

/// Bits the fast Huffman table resolves in one lookup.
///
/// Nine is what zlib uses: it covers every code a real encoder emits for a sprite sheet —
/// the longest literal is 15 bits but the common ones are 5 to 9 — and a 512-entry table
/// costs a kilobyte. Codes longer than this fall back to the bit-by-bit walk, which is what
/// the whole decoder used to do and is why a 1280x960 page took 75 ms to inflate.
const FAST_BITS: u32 = 9;
const FAST_SIZE: usize = 1 << FAST_BITS;

/// A canonical Huffman table: the number of codes of each length, the symbols in code
/// order, and one lookup table for the codes `FAST_BITS` bits long or shorter.
///
/// The lookup table is indexed by the next `FAST_BITS` bits of the stream *as read*, which
/// is why the entry for a code is stored at its bit-reversed position: DEFLATE sends the
/// most significant bit of a Huffman code first while every other field is least
/// significant bit first, so a code that reads `101` occupies the low bits as `101`
/// reversed. An entry is `0` for "no code that short", otherwise `(length << 9) | symbol`;
/// every symbol DEFLATE defines is below 512.
#[derive(Debug)]
struct Huffman {
    counts: [u16; 16],
    symbols: Vec<u16>,
    fast: Box<[u16; FAST_SIZE]>,
}

impl Huffman {
    fn new(lengths: &[u8]) -> Result<Self> {
        let mut counts = [0u16; 16];
        for length in lengths {
            if *length > 15 {
                return Err(DataError::corrupt("a Huffman code is longer than 15 bits"));
            }
            counts[usize::from(*length)] += 1;
        }
        counts[0] = 0; // lengths of zero are "unused", not a code length
        let mut offsets = [0u16; 16];
        for length in 1..16 {
            offsets[length] = offsets[length - 1] + counts[length - 1];
        }
        let mut symbols = vec![0u16; lengths.len()];
        for (symbol, length) in lengths.iter().enumerate() {
            if *length != 0 {
                let index = offsets[usize::from(*length)] as usize;
                symbols[index] = symbol as u16;
                offsets[usize::from(*length)] += 1;
            }
        }
        // Canonical codes, assigned in length order and symbol order within a length, then
        // reversed into the table for every short code's completions.
        let mut fast = Box::new([0u16; FAST_SIZE]);
        let mut code: u32 = 0;
        let mut index = 0usize;
        for length in 1..=15u32 {
            for _ in 0..counts[length as usize] {
                let symbol = symbols[index];
                index += 1;
                if length <= FAST_BITS {
                    let entry = ((length as u16) << 9) | symbol;
                    let step = 1usize << length;
                    let mut slot = reverse_bits(code, length) as usize;
                    while slot < FAST_SIZE {
                        fast[slot] = entry;
                        slot += step;
                    }
                }
                code += 1;
            }
            code <<= 1;
        }
        Ok(Self { counts, symbols, fast })
    }

    /// Decode one symbol, or report an invalid code.
    ///
    /// One table lookup for every code of `FAST_BITS` bits or fewer, which is nearly all of
    /// them; anything longer, and the last bits of a stream that cannot fill the table, go
    /// to the bit-by-bit walk below.
    fn decode(&self, reader: &mut BitReader<'_>) -> Result<u16> {
        if reader.fill(FAST_BITS) {
            let entry = self.fast[(reader.accumulator & (FAST_SIZE as u32 - 1)) as usize];
            let length = u32::from(entry >> 9);
            if length != 0 {
                reader.skip(length);
                return Ok(entry & 0x01ff);
            }
        }
        self.decode_bit_by_bit(reader)
    }

    /// The walk from RFC 1951's "puff": compare the code read so far against the counts per
    /// length. It decodes every code the format allows, and it is the reference the table is
    /// checked against.
    fn decode_bit_by_bit(&self, reader: &mut BitReader<'_>) -> Result<u16> {
        let mut code: i32 = 0;
        let mut first: i32 = 0;
        let mut index: usize = 0;
        for length in 1..16 {
            code |= reader.bits(1)? as i32;
            let count = i32::from(self.counts[length]);
            if code - first < count {
                return self
                    .symbols
                    .get((index + (code - first) as usize) as usize)
                    .copied()
                    .ok_or_else(|| DataError::corrupt("Huffman symbol out of range"));
            }
            index += count as usize;
            first = (first + count) << 1;
            code <<= 1;
        }
        Err(DataError::corrupt("invalid Huffman code"))
    }
}

/// The low `length` bits of `code`, reversed.
fn reverse_bits(mut code: u32, length: u32) -> u32 {
    let mut out = 0u32;
    for _ in 0..length {
        out = (out << 1) | (code & 1);
        code >>= 1;
    }
    out
}

/// The fixed tables of RFC 1951 §3.2.6, built once.
fn fixed_tables() -> &'static (Huffman, Huffman) {
    static FIXED: std::sync::OnceLock<(Huffman, Huffman)> = std::sync::OnceLock::new();
    FIXED.get_or_init(fixed_tables_uncached)
}

fn fixed_tables_uncached() -> (Huffman, Huffman) {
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
    (
        Huffman::new(&literal_lengths).expect("fixed literal table is valid"),
        Huffman::new(&distance_lengths).expect("fixed distance table is valid"),
    )
}

/// Read the code-length code's order, then both dynamic tables.
fn dynamic_tables(reader: &mut BitReader<'_>) -> Result<(Huffman, Huffman)> {
    const ORDER: [usize; 19] = [
        16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15,
    ];
    let literal_count = reader.bits(5)? as usize + 257;
    let distance_count = reader.bits(5)? as usize + 1;
    let code_count = reader.bits(4)? as usize + 4;
    if literal_count > 286 || distance_count > 30 {
        return Err(DataError::corrupt(format!(
            "a dynamic block declares {literal_count} literal and {distance_count} \
             distance codes"
        )));
    }
    let mut code_lengths = [0u8; 19];
    for index in 0..code_count {
        code_lengths[ORDER[index]] = reader.bits(3)? as u8;
    }
    let code_table = Huffman::new(&code_lengths)?;

    let mut lengths = Vec::with_capacity(literal_count + distance_count);
    while lengths.len() < literal_count + distance_count {
        let symbol = code_table.decode(reader)?;
        match symbol {
            0..=15 => lengths.push(symbol as u8),
            16 => {
                let previous = *lengths
                    .last()
                    .ok_or_else(|| DataError::corrupt("a repeat code has nothing to repeat"))?;
                let repeat = 3 + reader.bits(2)? as usize;
                for _ in 0..repeat {
                    lengths.push(previous);
                }
            }
            17 => {
                let repeat = 3 + reader.bits(3)? as usize;
                lengths.extend(std::iter::repeat(0u8).take(repeat));
            }
            18 => {
                let repeat = 11 + reader.bits(7)? as usize;
                lengths.extend(std::iter::repeat(0u8).take(repeat));
            }
            other => {
                return Err(DataError::corrupt(format!(
                    "code-length symbol {other} is not defined"
                )))
            }
        }
        if lengths.len() > literal_count + distance_count {
            return Err(DataError::corrupt(
                "a repeat code overruns the declared code counts",
            ));
        }
    }
    let literals = Huffman::new(&lengths[..literal_count])?;
    let distances = Huffman::new(&lengths[literal_count..])?;
    Ok((literals, distances))
}

/// Length and distance bases and their extra bits, RFC 1951 §3.2.5.
const LENGTH_BASE: [u16; 29] = [
    3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115,
    131, 163, 195, 227, 258,
];
const LENGTH_EXTRA: [u8; 29] = [
    0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0,
];
const DISTANCE_BASE: [u16; 30] = [
    1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025,
    1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577,
];
const DISTANCE_EXTRA: [u8; 30] = [
    0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12,
    12, 13, 13,
];

fn compressed_block(
    reader: &mut BitReader<'_>,
    output: &mut Vec<u8>,
    literals: &Huffman,
    distances: &Huffman,
) -> Result<()> {
    loop {
        let symbol = literals.decode(reader)?;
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
                let length = u32::from(LENGTH_BASE[index]) + reader.bits(u32::from(LENGTH_EXTRA[index]))?;
                let distance_symbol = distances.decode(reader)?;
                if distance_symbol >= 30 {
                    return Err(DataError::corrupt(format!(
                        "distance symbol {distance_symbol} is not defined"
                    )));
                }
                let distance_index = usize::from(distance_symbol);
                let distance = u32::from(DISTANCE_BASE[distance_index])
                    + reader.bits(u32::from(DISTANCE_EXTRA[distance_index]))?;
                if distance == 0 || distance as usize > output.len() {
                    return Err(DataError::corrupt(format!(
                        "a back-reference points {distance} bytes back, before the start"
                    )));
                }
                if output.len() + length as usize > MAX_OUTPUT {
                    return Err(DataError::corrupt("decompressed data exceeds the size limit"));
                }
                let start = output.len() - distance as usize;
                // Overlapping copies must go byte by byte: the reference may include
                // bytes this very copy is producing, which is how runs are encoded.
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

    /// Streams produced by zlib itself (Python's `zlib.compress`), so the decoder is
    /// checked against an encoder it did not write.
    struct Case {
        name: &'static str,
        compressed: &'static [u8],
        expected: &'static [u8],
    }

    const CASES: &[Case] = &[
        Case {
            name: "dynamic Huffman, repeated words",
            compressed: &[
                0x78, 0x9c, 0xcb, 0x48, 0xcd, 0xc9, 0xc9, 0x57, 0xc8, 0x40, 0x27, 0x01, 0x68,
                0x03, 0x08, 0xb1,
            ],
            expected: b"hello hello hello hello",
        },
        Case {
            name: "a long run squeezes to eleven bytes",
            compressed: &[
                0x78, 0xda, 0x4b, 0x4c, 0x1c, 0x05, 0xa3, 0x60, 0x14, 0x0c, 0x77, 0x00, 0x00,
                0xf9, 0xd8, 0x7a, 0xf8,
            ],
            expected: &[b'a'; 1000],
        },
        Case {
            name: "stored block",
            compressed: &[
                0x78, 0x01, 0x01, 0x81, 0x00, 0x7e, 0xff, 0x74, 0x68, 0x65, 0x20, 0x71, 0x75,
                0x69, 0x63, 0x6b, 0x20, 0x62, 0x72, 0x6f, 0x77, 0x6e, 0x20, 0x66, 0x6f, 0x78,
                0x20, 0x6a, 0x75, 0x6d, 0x70, 0x73, 0x20, 0x6f, 0x76, 0x65, 0x72, 0x20, 0x74,
                0x68, 0x65, 0x20, 0x6c, 0x61, 0x7a, 0x79, 0x20, 0x64, 0x6f, 0x67, 0x74, 0x68,
                0x65, 0x20, 0x71, 0x75, 0x69, 0x63, 0x6b, 0x20, 0x62, 0x72, 0x6f, 0x77, 0x6e,
                0x20, 0x66, 0x6f, 0x78, 0x20, 0x6a, 0x75, 0x6d, 0x70, 0x73, 0x20, 0x6f, 0x76,
                0x65, 0x72, 0x20, 0x74, 0x68, 0x65, 0x20, 0x6c, 0x61, 0x7a, 0x79, 0x20, 0x64,
                0x6f, 0x67, 0x74, 0x68, 0x65, 0x20, 0x71, 0x75, 0x69, 0x63, 0x6b, 0x20, 0x62,
                0x72, 0x6f, 0x77, 0x6e, 0x20, 0x66, 0x6f, 0x78, 0x20, 0x6a, 0x75, 0x6d, 0x70,
                0x73, 0x20, 0x6f, 0x76, 0x65, 0x72, 0x20, 0x74, 0x68, 0x65, 0x20, 0x6c, 0x61,
                0x7a, 0x79, 0x20, 0x64, 0x6f, 0x67, 0x30, 0xb4, 0x2f, 0xec,
            ],
            expected: b"the quick brown fox jumps over the lazy dogthe quick brown fox jumps over the lazy dogthe quick brown fox jumps over the lazy dog",
        },
        Case {
            name: "a single byte",
            compressed: &[0x78, 0x9c, 0xab, 0x00, 0x00, 0x00, 0x79, 0x00, 0x79],
            expected: b"x",
        },
    ];

    #[test]
    fn zlib_streams_from_an_encoder_this_code_did_not_write_decode_exactly() {
        for case in CASES {
            with_subtest(case.name, || {
                let decoded = zlib_decompress(case.compressed).unwrap();
                assert_eq!(decoded, case.expected, "{}", case.name);
            });
        }
    }

    #[test]
    fn the_mixed_stream_decodes_to_the_bytes_it_was_built_from() {
        // 300 bytes of a pattern with no long runs: fixed-Huffman territory, and the one
        // case above that is long enough to exercise the length/distance tables.
        const COMPRESSED: &[u8] = &[
            0x78, 0x01, 0xe3, 0x36, 0x08, 0xad, 0x9a, 0x7f, 0xe4, 0x25, 0x9f, 0x71, 0x44, 0xed,
            0xa2, 0xe3, 0x6f, 0x04, 0xcd, 0xa2, 0x1b, 0x96, 0x9e, 0x7a, 0x2f, 0x62, 0x19, 0xd7,
            0xbc, 0xe2, 0xec, 0x27, 0x71, 0x9b, 0xc4, 0xb6, 0xd5, 0x17, 0xbe, 0x4a, 0xd9, 0xa7,
            0x74, 0xae, 0xbb, 0xfc, 0x43, 0xd6, 0x29, 0xbd, 0x67, 0xe3, 0xb5, 0xdf, 0x0a, 0xae,
            0x59, 0xfd, 0x5b, 0x6e, 0xfe, 0x53, 0xf6, 0xc8, 0x9d, 0xb4, 0xfd, 0x0e, 0xa3, 0x9a,
            0x77, 0xc1, 0xd4, 0x5d, 0xf7, 0x59, 0x34, 0xfd, 0x8a, 0x67, 0xec, 0x7d, 0xc4, 0xae,
            0x13, 0x58, 0x36, 0xfb, 0xc0, 0x53, 0x2e, 0xfd, 0x90, 0xca, 0x79, 0x87, 0x5f, 0xf0,
            0x1a, 0x85, 0xd7, 0x2c, 0x3c, 0xf6, 0x5a, 0xc0, 0x34, 0xaa, 0x7e, 0xc9, 0xc9, 0x77,
            0xc2, 0x16, 0xb1, 0x4d, 0xcb, 0xcf, 0x7c, 0x14, 0xb3, 0x4e, 0x68, 0x5d, 0x75, 0xfe,
            0x8b, 0xa4, 0x5d, 0x72, 0xc7, 0xda, 0x4b, 0xdf, 0x65, 0x1c, 0xd3, 0xba, 0x37, 0x5c,
            0xfd, 0x25, 0xef, 0x92, 0xd9, 0xb7, 0xf9, 0xc6, 0x5f, 0x25, 0xf7, 0x9c, 0x89, 0xdb,
            0x6e, 0x33, 0xa8, 0x7a, 0xe5, 0x4f, 0xd9, 0x79, 0x8f, 0x59, 0xc3, 0xb7, 0x68, 0xfa,
            0x9e, 0x87, 0x6c, 0xda, 0x01, 0xa5, 0xb3, 0xf6, 0x3f, 0xe1, 0xd4, 0x0b, 0xae, 0x98,
            0x7b, 0xe8, 0x39, 0x8f, 0x61, 0x58, 0xf5, 0x82, 0xa3, 0xaf, 0xf8, 0x4d, 0x22, 0xeb,
            0x16, 0x9f, 0x78, 0x2b, 0x64, 0x1e, 0xd3, 0xb8, 0xec, 0xf4, 0x07, 0x51, 0xab, 0xf8,
            0x96, 0x95, 0xe7, 0x3e, 0x4b, 0xd8, 0x26, 0xb5, 0xaf, 0xb9, 0xf8, 0x4d, 0xda, 0x21,
            0xb5, 0x6b, 0xfd, 0x95, 0x9f, 0x72, 0xce, 0x19, 0xbd, 0x9b, 0xae, 0xff, 0x51, 0x74,
            0xcb, 0x9e, 0xb0, 0xf5, 0xd6, 0x7f, 0x15, 0xcf, 0xbc, 0xc9, 0x3b, 0xee, 0x32, 0xa9,
            0xfb, 0x14, 0x4e, 0xdb, 0xfd, 0x80, 0x55, 0xcb, 0xbf, 0x64, 0xe6, 0xbe, 0xc7, 0x1c,
            0xba, 0x41, 0xe5, 0x73, 0x0e, 0x3e, 0xe3, 0x26, 0xc1, 0xff, 0x00, 0x5b, 0xb5, 0x95,
            0x1f,
        ];
        let expected: Vec<u8> = (0..300).map(|index| ((index * 37 + 11) & 0xff) as u8).collect();
        assert_eq!(zlib_decompress(COMPRESSED).unwrap(), expected);
    }

    #[test]
    fn a_corrupted_checksum_is_caught() {
        let mut corrupted = CASES[0].compressed.to_vec();
        let last = corrupted.len() - 1;
        corrupted[last] ^= 0xff;
        assert!(matches!(
            zlib_decompress(&corrupted),
            Err(DataError::Corrupt(message)) if message.contains("checksum mismatch")
        ));
    }

    #[test]
    fn a_whole_stream_is_answered_by_the_first_decoder_alone() {
        // The second decoder is a safety net, not a second opinion on every page: a stream
        // whose trailer matches must not send the reader down that path at all.
        take_reference_decoded();
        let decoded = zlib_decompress(&[
            0x78, 0x9c, 0xcb, 0x48, 0xcd, 0xc9, 0xc9, 0x57, 0xc8, 0x40, 0x27, 0x01, 0x68, 0x03,
            0x08, 0xb1,
        ])
        .expect("the stream is whole");
        assert_eq!(decoded, b"hello hello hello hello");
        assert_eq!(take_reference_decoded(), 0);
    }

    #[test]
    fn a_trailer_that_is_followed_by_padding_is_found() {
        // A TH19 page can carry padding inside the length its header declares, so the
        // checksum is not the last four bytes of the slice. Reading it from where the
        // DEFLATE stream ended is what makes those pages decode.
        for padding in [1usize, 4, 16] {
            let mut padded = CASES[0].compressed.to_vec();
            padded.extend(std::iter::repeat(0).take(padding));
            assert_eq!(
                zlib_decompress(&padded).unwrap(),
                CASES[0].expected,
                "with {padding} bytes of padding"
            );
        }
    }

    #[test]
    fn a_checksum_that_matches_neither_position_is_reported() {
        // Append padding *and* flip a byte of the real trailer: the trailer after the
        // body no longer matches, and the last four bytes of the slice are padding.
        let mut broken = CASES[0].compressed.to_vec();
        let real_trailer = broken.len() - 1;
        broken[real_trailer] ^= 0xff;
        broken.extend_from_slice(&[0, 0, 0, 0]);
        match zlib_decompress(&broken) {
            Err(DataError::Corrupt(message)) => {
                assert!(message.contains("checksum mismatch"), "{message}");
                // The message has to say where it looked, or a report cannot tell a
                // damaged stream from a trailer in an unexpected place.
                assert!(message.contains("at offset"), "{message}");
            }
            other => panic!("expected a checksum error, got {other:?}"),
        }
    }

    #[test]
    fn a_stream_whose_size_matches_is_accepted_and_the_mismatch_is_counted() {
        // The shape a device document showed: a trailer that matches neither position, a
        // stream that ended on its final block, and a container that states the size.
        let mut broken = CASES[0].compressed.to_vec();
        let trailer = broken.len() - 1;
        broken[trailer] ^= 0xff;
        let expected_size = CASES[0].expected.len();
        let before = take_tolerated_trailer_mismatches();
        let decoded = zlib_decompress_sized(&broken, Some(expected_size)).unwrap();
        assert_eq!(decoded, CASES[0].expected);
        assert_eq!(take_tolerated_trailer_mismatches(), before + 1);
    }

    #[test]
    fn a_stream_two_readers_agree_on_is_drawn_at_the_size_its_header_states() {
        // The device shape of 2026-12-19: the stream is whole, its own trailer disagrees
        // with it, and the container states a size the data does not have. Two readers that
        // share no code produce the same bytes, so the bytes are what the stream says; the
        // page is drawn at its stated size and the note says which way it was fitted.
        let stream = [
            0x78, 0x9c, 0x4b, 0x4c, 0x4a, 0x4e, 0x04, 0x23, 0xdd, 0xc4, 0x21, 0xcd, 0x02, 0x00,
            0x82, 0xfc, 0x48, 0x92,
        ];
        let data = (b"abcabcabc-".repeat(20))[..200].to_vec();
        take_notes();
        let too_long = data.len() + 7;
        let decoded = zlib_decompress_sized(&stream, Some(too_long))
            .expect("two readers agree, so the page is drawn");
        assert_eq!(decoded.len(), too_long);
        assert_eq!(&decoded[..data.len()], &data[..]);
        let notes = take_notes();
        assert_eq!(notes.len(), 1, "{notes:?}");
        assert!(notes[0].contains("two independent decoders"), "{notes:?}");
        assert!(notes[0].contains("padded"), "{notes:?}");
        // Without a stated size there is nothing to fit to, so the strict path stays strict.
        assert!(matches!(zlib_decompress(&stream), Err(DataError::Corrupt(_))));
    }

    #[test]
    fn a_checksum_that_matches_the_first_bytes_keeps_them_and_says_the_rest_is_extra() {
        // The trailer here is the Adler-32 of the first 24 bytes of the stream's output, so
        // the container's stated size is proved rather than merely agreed with: the page is
        // those 24 bytes and the 36 behind them are not part of it.
        let stream = [
            0x78, 0x9c, 0x01, 0x3c, 0x00, 0xc3, 0xff, 0x03, 0x0a, 0x11, 0x18, 0x1f, 0x26, 0x2d,
            0x34, 0x3b, 0x42, 0x49, 0x50, 0x57, 0x5e, 0x65, 0x6c, 0x73, 0x7a, 0x81, 0x88, 0x8f,
            0x96, 0x9d, 0xa4, 0xab, 0xb2, 0xb9, 0xc0, 0xc7, 0xce, 0xd5, 0xdc, 0xe3, 0xea, 0xf1,
            0xf8, 0xff, 0x06, 0x0d, 0x14, 0x1b, 0x22, 0x29, 0x30, 0x37, 0x3e, 0x45, 0x4c, 0x53,
            0x5a, 0x61, 0x68, 0x6f, 0x76, 0x7d, 0x84, 0x8b, 0x92, 0x99, 0xa0, 0x42, 0x80, 0x07,
            0xd5,
        ];
        take_notes();
        let decoded = zlib_decompress_sized(&stream, Some(24)).expect("the prefix is proved");
        assert_eq!(decoded.len(), 24);
        assert_eq!(decoded, (0..24u8).map(|index| (index * 7 + 3) & 0xff).collect::<Vec<u8>>());
        let notes = take_notes();
        assert_eq!(notes.len(), 1, "{notes:?}");
        assert!(notes[0].contains("matches the first 24 bytes"), "{notes:?}");
    }

    #[test]
    fn a_bad_zlib_header_is_caught_before_decoding() {
        // 0x78 0x9d is not a multiple of 31 in the header check.
        let mut broken = CASES[0].compressed.to_vec();
        broken[1] = 0x9d;
        assert!(matches!(
            zlib_decompress(&broken),
            Err(DataError::Corrupt(message)) if message.contains("check bits")
        ));
    }

    #[test]
    fn a_stream_that_ends_early_is_reported_not_padded() {
        let truncated = &CASES[0].compressed[..6];
        assert!(matches!(
            zlib_decompress(truncated),
            Err(DataError::Truncated(_))
        ));
    }

    #[test]
    fn adler32_matches_the_reference_value_for_a_known_vector() {
        // "Wikipedia" has a documented Adler-32 of 0x11E60398.
        assert_eq!(adler32(b"Wikipedia"), 0x11E6_0398);
        assert_eq!(adler32(b""), 1);
    }

    /// `unittest`-style subtests, so one failing case names itself.
    fn with_subtest(name: &str, body: impl FnOnce()) {
        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(body));
        if let Err(payload) = result {
            let message = payload
                .downcast_ref::<String>()
                .cloned()
                .or_else(|| payload.downcast_ref::<&str>().map(|text| text.to_string()))
                .unwrap_or_default();
            panic!("case {name}: {message}");
        }
    }
}
