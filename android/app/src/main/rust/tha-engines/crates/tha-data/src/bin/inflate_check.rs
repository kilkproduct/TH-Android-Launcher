//! Decodes length-prefixed zlib streams from stdin, one line of output each.
//!
//! The line is `ok <decoded length> <Adler-32 of the decoded bytes>` or `err <message>`.
//! `scripts/test_inflate_against_zlib.py` writes streams with zlib itself — every level,
//! window size, memory level, strategy and flush the encoder offers — and compares what
//! this decoder produces against what zlib says it should. A decompressor that agrees with
//! its own fixtures can still be wrong; one that agrees with zlib over hundreds of streams
//! it did not write is the evidence a device report needs before blaming the file.
//!
//! Input is a sequence of `u32` little-endian lengths, each followed by that many bytes.

use std::io::{Read, Write};

/// Adler-32, written here so the check does not use the decoder's own copy of it.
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

fn main() {
    let mut input = Vec::new();
    if std::io::stdin().read_to_end(&mut input).is_err() {
        eprintln!("inflate_check: could not read stdin");
        std::process::exit(2);
    }
    let mut out = std::io::stdout().lock();
    let mut rest = &input[..];
    while rest.len() >= 4 {
        let length = usize::try_from(u32::from_le_bytes([rest[0], rest[1], rest[2], rest[3]]))
            .unwrap_or(usize::MAX);
        rest = &rest[4..];
        let Some((stream, tail)) = rest.split_at_checked(length) else {
            eprintln!("inflate_check: a length runs past the end of the input");
            std::process::exit(2);
        };
        rest = tail;
        match tha_data::inflate::zlib_decompress(stream) {
            Ok(decoded) => {
                let _ = writeln!(out, "ok {} {:08x}", decoded.len(), adler32(&decoded));
            }
            Err(error) => {
                let _ = writeln!(out, "err {error}");
            }
        }
    }
}
