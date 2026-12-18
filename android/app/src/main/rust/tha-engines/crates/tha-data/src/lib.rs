//! Readers for the **original** game data of TH07.5, TH19 and TH20.
//!
//! The launcher imports a player's own copy of a game into
//! `<filesDir>/games/<id>/`, where `<id>` is `th075`, `th19` or `th20`. This crate
//! turns those directories back into the things the games are made of: the archive
//! entries, the sprite sheets, the animations, the PCM music and its loop points.
//! It reads; it never invents. A file that is absent or a structure that is not
//! understood is an error naming what is wrong, never a substitute.
//!
//! # What is in here
//!
//! | module | what it decodes |
//! |---|---|
//! | [`crypt`] | the byte transforms the archives store their headers and entries under |
//! | [`lzss`] | the LZSS streams those headers and entries are compressed with |
//! | [`archive`] | `th075.dat`/`th075b.dat` (v75) and `th19.dat`/`th20.dat` (`THA1`, v19/v20) |
//! | [`wav`] | RIFF/WAVE PCM, including the `smpl` loop chunk TH07.5 stores its loops in |
//! | [`bgm`] | `thbgm.fmt` + `thbgm.dat`: track offsets, loop lengths and sample format |
//! | [`inflate`] | zlib streams, which every PNG sprite sheet is stored in |
//! | [`png`] | PNG sprite sheets, including the palette and `tRNS` forms |
//! | [`jpeg`] | the JPEG pages TH19 and TH20 can store in place of a PNG |
//! | [`manifest`] | the inventory: what a game directory actually contains |
//!
//! # Where the formats come from
//!
//! Nothing here was guessed. The structures are the ones documented and implemented
//! by **thtk** (<https://github.com/thpatch/thtk>), the toolkit Touhou Patch Center
//! uses: `thtk/thtk/thdat95.c` and `thdat105.c` for the two archive families,
//! `thcrypt.c`/`thcrypt105.c` for the transforms, `thlzss.c` for the compression
//! stream, and `thtypes/bgm_types.h` for `thbgm.fmt`. thtk is distributed under a
//! two-clause BSD licence (see `THIRD_PARTY_NOTICES.md`); this is an independent Rust
//! implementation written from those structures, not a translation of its code.
//!
//! # What this crate does not do
//!
//! It does not contain game data, it does not download game data, and it does not
//! substitute anything when data is missing. It also does not implement the games'
//! rules: that is [`tha-th075`](../../tha_th075/index.html) and friends, and their
//! module docs state which parts of those are data-driven and which are unverified.

#![forbid(unsafe_code)]
#![warn(missing_debug_implementations)]

pub mod anm;
#[cfg(any(test, feature = "fixtures"))]
pub mod fixtures;

#[cfg(test)]
mod hostile;
pub mod archive;
pub mod bgm;
pub mod census;
pub mod crypt;
pub mod inflate;
mod inflate_reference;
pub mod inspection;
pub mod jpeg;
pub mod lzss;
pub mod manifest;
mod names;
pub mod png;
pub mod report;
pub mod sht;
pub mod soundtrack;
pub mod wav;

use core::fmt;

/// Everything that can go wrong while reading a player's game data.
///
/// The variants exist so a caller can tell "you did not import this file" apart from
/// "this file is not what it claims to be": the first is a message to the player, the
/// second is a bug report against this crate. Neither is ever answered with
/// substitute content.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DataError {
    /// A file is missing, unreadable, or a directory has no such entry.
    Io(String),
    /// A structure ended before its declared length. Carries what was being read.
    Truncated(&'static str),
    /// The data is present but is not the format it was expected to be.
    BadMagic {
        /// What was read, for the message.
        found: String,
        /// What the format requires, for the message.
        expected: &'static str,
    },
    /// The format was recognised but this version or feature is not implemented.
    Unsupported(String),
    /// The structure was readable but internally inconsistent (an offset past the end
    /// of the file, a cycle in an animation, an entry list that does not add up).
    Corrupt(String),
    /// The caller asked for something it is not allowed to have — a diagnostic report
    /// while Developer Mode is off, for instance.
    NotAuthorized(String),
}

impl fmt::Display for DataError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Io(message) => write!(f, "{message}"),
            Self::Truncated(what) => write!(f, "data ended while reading {what}"),
            Self::BadMagic { found, expected } => {
                write!(f, "expected {expected}, found {found:?}")
            }
            Self::Unsupported(what) => write!(f, "not implemented: {what}"),
            Self::Corrupt(what) => write!(f, "inconsistent data: {what}"),
            Self::NotAuthorized(what) => write!(f, "not permitted: {what}"),
        }
    }
}

impl std::error::Error for DataError {}

impl DataError {
    /// Convenience for the `Corrupt` case.
    pub(crate) fn corrupt(context: impl Into<String>) -> Self {
        Self::Corrupt(context.into())
    }
}

/// The result type every reader in this crate returns.
pub type Result<T> = core::result::Result<T, DataError>;

/// Read exactly `len` bytes at `offset`, or report which structure ran short.
///
/// Every archive reader goes through this so a truncated or hostile file produces a
/// named error instead of a panic or a slice past the end.
pub(crate) fn read_at<'a>(
    source: &'a [u8],
    offset: u64,
    len: usize,
    what: &'static str,
) -> Result<&'a [u8]> {
    let start = usize::try_from(offset).map_err(|_| DataError::Truncated(what))?;
    let end = start.checked_add(len).ok_or(DataError::Truncated(what))?;
    source.get(start..end).ok_or(DataError::Truncated(what))
}

/// Little-endian `u16` at `offset`.
pub(crate) fn u16_at(source: &[u8], offset: u64, what: &'static str) -> Result<u16> {
    let bytes = read_at(source, offset, 2, what)?;
    Ok(u16::from_le_bytes([bytes[0], bytes[1]]))
}

/// Little-endian `u32` at `offset`.
pub(crate) fn u32_at(source: &[u8], offset: u64, what: &'static str) -> Result<u32> {
    let bytes = read_at(source, offset, 4, what)?;
    Ok(u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn read_at_refuses_to_read_past_the_end() {
        let source = [1u8, 2, 3, 4];
        assert_eq!(read_at(&source, 0, 4, "test").unwrap(), &[1, 2, 3, 4]);
        assert_eq!(
            read_at(&source, 2, 3, "test"),
            Err(DataError::Truncated("test"))
        );
        // A `u64` offset that cannot even be represented must not wrap into a `usize`.
        assert_eq!(
            read_at(&source, u64::MAX, 1, "test"),
            Err(DataError::Truncated("test"))
        );
    }

    #[test]
    fn integer_helpers_are_little_endian() {
        let source = [0x34u8, 0x12, 0x78, 0x56, 0x34, 0x12];
        assert_eq!(u16_at(&source, 0, "test").unwrap(), 0x1234);
        assert_eq!(u32_at(&source, 2, "test").unwrap(), 0x1234_5678);
    }

    #[test]
    fn errors_read_as_instructions_to_the_player() {
        assert_eq!(
            DataError::Io("th19.dat is missing".into()).to_string(),
            "th19.dat is missing"
        );
        assert_eq!(
            DataError::BadMagic {
                found: "PBG4".into(),
                expected: "THA1"
            }
            .to_string(),
            "expected THA1, found \"PBG4\""
        );
    }
}
