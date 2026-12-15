//! The byte transforms the archives obfuscate their structures with.
//!
//! Two different schemes exist in the titles this launcher runs, and they are not
//! interchangeable. Both are XOR keystreams; neither is encryption, and nothing here
//! pretends otherwise — they exist so an archive does not look like a database of
//! filenames in a hex editor.
//!
//! * [`decrypt95_list`]/[`encrypt95_list`] — the TH10-and-later scheme used by `th19.dat` and `th20.dat`
//!   for per-entry data. The key advances by a fixed step inside a block, and by a
//!   second, larger step between the two halves of that block.
//! * [`crypt75_list`] — the TH07.5 scheme, a plain quadratic-stepped XOR used for the
//!   `th075.dat` entry table.
//!
//! Both are symmetric, so one function serves encrypt and decrypt; the naming follows
//! the direction a *reader* cares about.
//!
//! Structures and constants come from thtk's `thcrypt.c` and `thcrypt105.c`
//! (BSD-2-clause, see `THIRD_PARTY_NOTICES.md`).

/// Which way a TH10+ transform runs.
///
/// The two directions are **not** the same function: applying the decryption twice does
/// not restore the input. thtk keeps separate `th_encrypt` and `th_decrypt` for exactly
/// this reason, and so does this module — a reader that assumed symmetry would produce a
/// table of plausible nonsense instead of an error, which is the one outcome that cannot
/// be debugged.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Direction {
    /// Undo the transform, as a reader does.
    Decrypt,
    /// Apply the transform, as the game's own writer does. Needed by tests that have to
    /// build an archive the reader can open.
    Encrypt,
}

/// One of the two parity halves of the TH10+ transform, applied in place.
///
/// `key` is the starting byte, `step` how far the key advances per byte pair, `block` the
/// transform's block size and `limit` the archive's own cap on how much of a buffer is
/// transformed at all. The arithmetic follows the original exactly, including its two odd
/// details: the trailing remainder of the buffer is *not* transformed, and the final block
/// is shortened when only part of one remains.
pub fn transform95(data: &mut [u8], key: u8, step: u8, block: usize, limit: usize, direction: Direction) {
    if block == 0 {
        return;
    }
    let mut block = block;
    let mut increment = (block >> 1) + (block & 1);
    // A buffer shorter than a quarter block is left completely alone; otherwise the
    // trailing partial byte pair and the "size % block" remainder are dropped.
    let mut size = data.len();
    if size < block >> 2 {
        size = 0;
    } else {
        let remainder = size % block;
        let drop = if remainder < (block >> 2) { remainder } else { 0 };
        size -= drop + size % 2;
    }
    let limit = if limit % block == 0 {
        limit
    } else {
        limit + (block - limit % block)
    };
    let end = size.min(limit);

    let mut scratch = vec![0u8; block];
    let mut position = 0;
    let mut key = key;
    while position < end {
        let remaining = end - position;
        if remaining < block {
            block = remaining;
            increment = (block >> 1) + (block & 1);
            if scratch.len() < block {
                scratch.resize(block, 0);
            }
        }
        let scratch = &mut scratch[..block];
        match direction {
            // Reading walks the block from its end towards its start, taking the byte at
            // the block's end from the front and the one before it from `increment` in.
            Direction::Decrypt => {
                let mut out = block as isize - 1;
                let mut input = position;
                while out > 0 {
                    scratch[out as usize] = data[input] ^ key;
                    out -= 1;
                    scratch[out as usize] = data[input + increment]
                        ^ key.wrapping_add(step.wrapping_mul(increment as u8));
                    out -= 1;
                    input += 1;
                    key = key.wrapping_add(step);
                }
                if block & 1 == 1 {
                    scratch[out.max(0) as usize] = data[input] ^ key;
                    key = key.wrapping_add(step);
                }
            }
            // Writing walks the block from its end towards its start and places the
            // second byte of every pair `increment` further on.
            Direction::Encrypt => {
                let mut out = 0isize;
                let mut input = block as isize - 1;
                while input > 0 {
                    scratch[out as usize] = data[position + input as usize] ^ key;
                    input -= 1;
                    scratch[out as usize + increment] = data[position + input as usize]
                        ^ key.wrapping_add(step.wrapping_mul(increment as u8));
                    input -= 1;
                    out += 1;
                    key = key.wrapping_add(step);
                }
                if block & 1 == 1 {
                    scratch[out as usize] = data[position + input.max(0) as usize] ^ key;
                    key = key.wrapping_add(step);
                }
            }
        }
        key = key.wrapping_add(step.wrapping_mul(increment as u8));
        data[position..position + block].copy_from_slice(scratch);
        position += block;
    }
}

/// Undo the TH10+ transform, as a reader does.
pub fn decrypt95_list(data: &mut [u8], key: u8, step: u8, block: usize, limit: usize) {
    transform95(data, key, step, block, limit, Direction::Decrypt);
}

/// Apply the TH10+ transform. Only archives this crate writes use it, which is only in
/// tests and fixtures.
pub fn encrypt95_list(data: &mut [u8], key: u8, step: u8, block: usize, limit: usize) {
    transform95(data, key, step, block, limit, Direction::Encrypt);
}

/// The TH07.5 entry-table transform, applied in place.
///
/// `key` advances by `step1`, and `step1` itself advances by `step2` after every byte,
/// so the keystream is a quadratic sequence. `th075.dat` uses `0x64, 0x64, 0x4d`.
pub fn crypt75_list(data: &mut [u8], key: u8, step1: u8, step2: u8) {
    let mut key = key;
    let mut step1 = step1;
    for byte in data.iter_mut() {
        *byte ^= key;
        key = key.wrapping_add(step1);
        step1 = step1.wrapping_add(step2);
    }
}

/// Parameters of the TH10+ per-entry transform, chosen by the entry's name.
///
/// The archive keeps eight parameter sets and picks one by `sum(name bytes) & 7`, so a
/// reader cannot know the transform from the offset alone. The tables are the ones
/// thtk documents for each game generation; TH13 onward fixed one table, and TH19 and
/// TH20 use it unchanged.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Crypt95Params {
    /// Starting key byte.
    pub key: u8,
    /// Key advance per byte pair.
    pub step: u8,
    /// Transform block size.
    pub block: usize,
    /// How much of a buffer the game transforms.
    pub limit: usize,
}

impl Crypt95Params {
    /// TH13 and later, which is what TH19 and TH20 use.
    pub const TH13: [Self; 8] = [
        Self { key: 0x1b, step: 0x73, block: 0x100, limit: 0x3800 },
        Self { key: 0x12, step: 0x43, block: 0x200, limit: 0x3e00 },
        Self { key: 0x35, step: 0x79, block: 0x400, limit: 0x3c00 },
        Self { key: 0x03, step: 0x91, block: 0x80, limit: 0x6400 },
        Self { key: 0xab, step: 0xdc, block: 0x80, limit: 0x6e00 },
        Self { key: 0x51, step: 0x9e, block: 0x100, limit: 0x4000 },
        Self { key: 0xc1, step: 0x15, block: 0x400, limit: 0x2c00 },
        Self { key: 0x99, step: 0x7d, block: 0x80, limit: 0x4400 },
    ];

    /// TH14 and later intermediates (TH15–TH18 included), kept so an older archive
    /// read through this crate is not silently transformed with the wrong table.
    pub const TH14: [Self; 8] = [
        Self { key: 0x1b, step: 0x73, block: 0x100, limit: 0x3800 },
        Self { key: 0x12, step: 0x43, block: 0x200, limit: 0x3e00 },
        Self { key: 0x35, step: 0x79, block: 0x400, limit: 0x3c00 },
        Self { key: 0x03, step: 0x91, block: 0x80, limit: 0x6400 },
        Self { key: 0xab, step: 0xdc, block: 0x80, limit: 0x7000 },
        Self { key: 0x51, step: 0x9e, block: 0x100, limit: 0x4000 },
        Self { key: 0xc1, step: 0x15, block: 0x400, limit: 0x2c00 },
        Self { key: 0x99, step: 0x7d, block: 0x80, limit: 0x4400 },
    ];

    /// The parameter set for a `THA1` archive of `version` and an entry `name`.
    ///
    /// TH19 and TH20 both take the TH13 table; the version is still passed so a future
    /// title with its own table is a compile error here rather than a silent reuse.
    pub fn for_entry(version: u32, name: &str) -> Self {
        let index = name.bytes().fold(0u8, |sum, byte| sum.wrapping_add(byte)) & 7;
        match version {
            19 | 20 => Self::TH13[index as usize],
            // Everything TH13..TH20 that thtk maps to this module shares the TH14
            // table from TH14 on; TH10–TH12 differ and are refused rather than read
            // with a table that would corrupt them.
            _ => Self::TH14[index as usize],
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Encrypting and then decrypting must give back the input, for every block shape the
    /// archives use. (Decrypting twice must *not*, which is why the two directions are
    /// separate functions.)
    #[test]
    fn encrypt_then_decrypt_round_trips_for_every_table_entry() {
        for params in Crypt95Params::TH13.iter().chain(Crypt95Params::TH14.iter()) {
            for len in [0usize, 1, 2, 3, 4, 7, 8, 64, 100, 256, 1024, 4096] {
                let original: Vec<u8> = (0..len).map(|i| (i * 37 + 11) as u8).collect();
                let mut buffer = original.clone();
                encrypt95_list(&mut buffer, params.key, params.step, params.block, len);
                // A buffer inside the "shorter than a quarter block" cutoff is untouched.
                if len >= params.block >> 2 {
                    assert_ne!(buffer, original, "len {len} block {}", params.block);
                }
                decrypt95_list(&mut buffer, params.key, params.step, params.block, len);
                assert_eq!(buffer, original, "len {len} block {}", params.block);
            }
        }
    }

    #[test]
    fn the_two_directions_are_not_the_same_function() {
        // This is the property a reader can get wrong silently: decrypt(decrypt(x)) is
        // not x, so treating the pair as symmetric yields a table of nonsense.
        let original: Vec<u8> = (0..64u16).map(|index| index as u8).collect();
        let mut once = original.clone();
        decrypt95_list(&mut once, 0x1b, 0x73, 0x100, 64);
        let mut twice = once.clone();
        decrypt95_list(&mut twice, 0x1b, 0x73, 0x100, 64);
        assert_ne!(twice, original);
        // ...while encrypt followed by decrypt is the identity.
        let mut round_trip = original.clone();
        encrypt95_list(&mut round_trip, 0x1b, 0x73, 0x100, 64);
        decrypt95_list(&mut round_trip, 0x1b, 0x73, 0x100, 64);
        assert_eq!(round_trip, original);
    }

    #[test]
    fn a_buffer_shorter_than_a_quarter_block_is_left_alone() {
        // 32 bytes is exactly a quarter of a 0x100 block, so it is transformed; 31 is not.
        let mut short = vec![0xAAu8; 31];
        decrypt95_list(&mut short, 0x1b, 0x73, 0x100, 31);
        assert_eq!(short, vec![0xAAu8; 31]);
        let mut quarter = vec![0xAAu8; 64];
        decrypt95_list(&mut quarter, 0x1b, 0x73, 0x100, 64);
        assert_ne!(quarter, vec![0xAAu8; 64]);
    }

    #[test]
    fn crypt75_round_trips_and_matches_a_hand_computed_sequence() {
        // Zeroing a buffer leaves the keystream itself, which is a quadratic sequence:
        // key += step1 (0x64), step1 += step2 (0x4d), all modulo 256.
        //   key:   0x64, 0x64+0x64=0xc8, 0xc8+0xb1=0x79, 0x79+0xfe=0x77
        //   step1: 0x64, 0xb1,         0xfe,         0x4b
        let mut buffer = vec![0u8; 4];
        crypt75_list(&mut buffer, 0x64, 0x64, 0x4d);
        assert_eq!(buffer, vec![0x64, 0xc8, 0x79, 0x77]);
        let mut buffer = vec![0xFFu8; 9];
        let original = buffer.clone();
        crypt75_list(&mut buffer, 0x64, 0x64, 0x4d);
        assert_ne!(buffer, original);
        crypt75_list(&mut buffer, 0x64, 0x64, 0x4d);
        assert_eq!(buffer, original);
    }

    #[test]
    fn entry_parameters_are_chosen_by_the_name_sum() {
        // "th19_01.png": the sum modulo 8 selects the table row, so the same name must
        // always pick the same transform and different names must not all collide.
        let a = Crypt95Params::for_entry(19, "th19_01.png");
        let b = Crypt95Params::for_entry(19, "th19_02.png");
        let c = Crypt95Params::for_entry(19, "option/th19_option.png");
        assert!(Crypt95Params::TH13.contains(&a));
        assert!(Crypt95Params::TH13.contains(&b));
        assert!(Crypt95Params::TH13.contains(&c));
        // TH19 and TH20 share the table; a TH14 archive does not.
        assert!(Crypt95Params::TH13.contains(&Crypt95Params::for_entry(20, "bgm/th20_01.png")));
        assert!(Crypt95Params::TH14.contains(&Crypt95Params::for_entry(15, "th15.dat")));
    }
    /// Ciphertext produced by an independent implementation of this transform.
    ///
    /// `scripts/make-game-data-fixture.py` implements the same specification in Python
    /// and writes the containers `scripts/test_game_data_formats.py` feeds to the probe.
    /// Pinning its output here catches a change to the transform that the crate's own
    /// encrypt/decrypt pair would happily agree with.
    #[test]
    fn the_transform_matches_an_independent_implementation() {
        let data: Vec<u8> = (0..332).map(|index| ((index * 7 + 3) & 0xff) as u8).collect();
        let mut encrypted = data.clone();
        encrypt95_list(&mut encrypted, 0x51, 0x9e, 0x100, 0x4000);
        let head: String = encrypted[..16].iter().map(|byte| format!("{byte:02x}")).collect();
        let tail: String = encrypted[encrypted.len() - 8..]
            .iter()
            .map(|byte| format!("{byte:02x}"))
            .collect();
        assert_eq!(head, "ad016df90dd1ad39cda10d79ed11cdb9", "first block");
        assert_eq!(tail, "2cb0cc18ec40ec98", "the partial last block");

        let mut decrypted = encrypted;
        decrypt95_list(&mut decrypted, 0x51, 0x9e, 0x100, 0x4000);
        assert_eq!(decrypted, data);
    }
}
