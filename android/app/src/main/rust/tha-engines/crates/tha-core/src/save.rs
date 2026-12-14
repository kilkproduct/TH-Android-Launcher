//! Small, checksummed save blobs.
//!
//! Every engine writes its persistent state (settings mirror, high scores, unlocked
//! content, story progress, replay seeds, RNG state) as one binary blob per file:
//!
//! ```text
//! offset size  field
//! 0      4     magic  "THAS"
//! 4      2     format version, little endian
//! 6      2     reserved, zero
//! 8      4     payload length, little endian
//! 12     4     payload checksum (FNV-1a 32), little endian
//! 16     ..    payload
//! ```
//!
//! Why bother: the launcher lets players export and re-import saves, and the engines
//! cannot tell a truncated copy from a corrupt one otherwise. A bad checksum or a
//! length that disagrees with the file makes the engine start a fresh save and keep
//! the broken file as `<name>.corrupt` rather than silently mixing old and new data.
//!
//! The header is intentionally fixed-width; no pointer-sized value is ever written,
//! so a save written on ARM64 reads back on ARMv7.

use crate::error::{EngineError, Result};
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

pub const MAGIC: [u8; 4] = *b"THAS";
pub const FORMAT_VERSION: u16 = 1;
pub const HEADER_LEN: usize = 16;
/// Refuse absurd payloads instead of allocating whatever a corrupt length claims.
pub const MAX_PAYLOAD: usize = 1 << 20;

/// FNV-1a 32-bit checksum.
pub fn checksum(bytes: &[u8]) -> u32 {
    let mut hash: u32 = 0x811C_9DC5;
    for byte in bytes {
        hash ^= *byte as u32;
        hash = hash.wrapping_mul(0x0100_0193);
    }
    hash
}

/// A decoded save file.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SaveBlob {
    pub version: u16,
    pub payload: Vec<u8>,
}

impl SaveBlob {
    pub fn new(payload: Vec<u8>) -> SaveBlob {
        SaveBlob {
            version: FORMAT_VERSION,
            payload,
        }
    }

    /// Serialises header + payload.
    pub fn to_bytes(&self) -> Vec<u8> {
        let mut out = Vec::with_capacity(HEADER_LEN + self.payload.len());
        out.extend_from_slice(&MAGIC);
        out.extend_from_slice(&self.version.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&(self.payload.len() as u32).to_le_bytes());
        out.extend_from_slice(&checksum(&self.payload).to_le_bytes());
        out.extend_from_slice(&self.payload);
        out
    }

    /// Parses a blob, rejecting wrong magic, unsupported versions, truncated data
    /// and checksum mismatches.
    pub fn parse(bytes: &[u8], label: &str) -> Result<SaveBlob> {
        if bytes.len() < HEADER_LEN {
            return Err(EngineError::invalid(label, "the file is shorter than its header"));
        }
        if bytes[0..4] != MAGIC {
            return Err(EngineError::invalid(label, "this is not a save file written by this engine"));
        }
        let version = u16::from_le_bytes([bytes[4], bytes[5]]);
        if version == 0 || version > FORMAT_VERSION {
            return Err(EngineError::invalid(
                label,
                format!(
                    "save format {} is newer than this build understands ({})",
                    version, FORMAT_VERSION
                ),
            ));
        }
        let declared = u32::from_le_bytes([bytes[8], bytes[9], bytes[10], bytes[11]]) as usize;
        let stored = u32::from_le_bytes([bytes[12], bytes[13], bytes[14], bytes[15]]);
        if declared > MAX_PAYLOAD {
            return Err(EngineError::invalid(label, "the file claims an implausible size"));
        }
        let available = bytes.len() - HEADER_LEN;
        if declared != available {
            return Err(EngineError::invalid(
                label,
                format!(
                    "the file is {} bytes where the header says {}",
                    available, declared
                ),
            ));
        }
        let payload = &bytes[HEADER_LEN..];
        if checksum(payload) != stored {
            return Err(EngineError::invalid(label, "the file's checksum does not match its contents"));
        }
        Ok(SaveBlob {
            version,
            payload: payload.to_vec(),
        })
    }

    /// Reads and validates a save file. A missing file is *not* an error: callers
    /// treat `None` as "start fresh".
    pub fn read(path: impl AsRef<Path>) -> Result<Option<SaveBlob>> {
        let path = path.as_ref();
        let bytes = match fs::read(path) {
            Ok(bytes) => bytes,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
            Err(error) => {
                return Err(EngineError::io(path.display().to_string(), error.to_string()))
            }
        };
        match SaveBlob::parse(&bytes, &path.display().to_string()) {
            Ok(blob) => Ok(Some(blob)),
            Err(error) => {
                // Preserve the damaged file instead of overwriting it on next save,
                // so a player can still send it in a bug report.
                let mut corrupt = path.to_path_buf();
                let name = path
                    .file_name()
                    .map(|name| name.to_string_lossy().to_string())
                    .unwrap_or_else(|| String::from("save"));
                corrupt.set_file_name(format!("{}.corrupt", name));
                let _ = fs::rename(path, &corrupt);
                Err(error)
            }
        }
    }

    /// Writes the blob atomically (`<name>.tmp` then rename).
    pub fn write(&self, path: impl AsRef<Path>) -> Result<()> {
        let path = path.as_ref();
        if let Some(parent) = path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        let mut temporary: PathBuf = path.to_path_buf();
        let name = path
            .file_name()
            .map(|name| name.to_string_lossy().to_string())
            .unwrap_or_else(|| String::from("save"));
        temporary.set_file_name(format!("{}.tmp", name));
        {
            let mut file = fs::File::create(&temporary)
                .map_err(|error| EngineError::io(temporary.display().to_string(), error.to_string()))?;
            file.write_all(&self.to_bytes())
                .map_err(|error| EngineError::io(temporary.display().to_string(), error.to_string()))?;
            file.sync_all()
                .map_err(|error| EngineError::io(temporary.display().to_string(), error.to_string()))?;
        }
        fs::rename(&temporary, path)
            .map_err(|error| EngineError::io(path.display().to_string(), error.to_string()))?;
        Ok(())
    }
}

/// Bounds-checked little-endian reader/writer for save payloads.
///
/// Engines describe their payload field by field with these helpers instead of
/// casting structs to bytes: no padding, no endianness surprises, and a truncated
/// payload yields `None` instead of reading past the buffer.
#[derive(Clone, Debug, Default)]
pub struct SaveWriter {
    bytes: Vec<u8>,
}

impl SaveWriter {
    pub fn new() -> SaveWriter {
        SaveWriter { bytes: Vec::new() }
    }

    pub fn u8(&mut self, value: u8) {
        self.bytes.push(value);
    }

    pub fn u16(&mut self, value: u16) {
        self.bytes.extend_from_slice(&value.to_le_bytes());
    }

    pub fn u32(&mut self, value: u32) {
        self.bytes.extend_from_slice(&value.to_le_bytes());
    }

    pub fn u64(&mut self, value: u64) {
        self.bytes.extend_from_slice(&value.to_le_bytes());
    }

    pub fn i32(&mut self, value: i32) {
        self.u32(value as u32);
    }

    pub fn bool(&mut self, value: bool) {
        self.u8(if value { 1 } else { 0 });
    }

    pub fn bytes(&mut self, data: &[u8]) {
        self.u32(data.len() as u32);
        self.bytes.extend_from_slice(data);
    }

    pub fn text(&mut self, text: &str) {
        self.bytes(text.as_bytes());
    }

    pub fn finish(self) -> Vec<u8> {
        self.bytes
    }
}

/// Bounds-checked reader matching [`SaveWriter`].
#[derive(Clone, Debug)]
pub struct SaveReader<'a> {
    bytes: &'a [u8],
    position: usize,
    /// Set by the first failed read. Parsers stay correct when they check one field
    /// and forget the rest: after a truncated read every later read also fails, so a
    /// half-understood file is never accepted.
    failed: bool,
}

impl<'a> SaveReader<'a> {
    pub fn new(bytes: &'a [u8]) -> SaveReader<'a> {
        SaveReader {
            bytes,
            position: 0,
            failed: false,
        }
    }

    pub fn remaining(&self) -> usize {
        self.bytes.len().saturating_sub(self.position)
    }

    /// True once a read has run past the end of the buffer.
    pub fn failed(&self) -> bool {
        self.failed
    }

    fn take(&mut self, count: usize) -> Option<&'a [u8]> {
        if self.failed || self.remaining() < count {
            self.failed = true;
            return None;
        }
        let slice = &self.bytes[self.position..self.position + count];
        self.position += count;
        Some(slice)
    }

    pub fn u8(&mut self) -> Option<u8> {
        self.take(1).map(|slice| slice[0])
    }

    pub fn u16(&mut self) -> Option<u16> {
        self.take(2)
            .map(|slice| u16::from_le_bytes([slice[0], slice[1]]))
    }

    pub fn u32(&mut self) -> Option<u32> {
        self.take(4).map(|slice| {
            u32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]])
        })
    }

    pub fn u64(&mut self) -> Option<u64> {
        self.take(8).map(|slice| {
            let mut word = [0u8; 8];
            word.copy_from_slice(slice);
            u64::from_le_bytes(word)
        })
    }

    pub fn i32(&mut self) -> Option<i32> {
        self.u32().map(|value| value as i32)
    }

    pub fn bool(&mut self) -> Option<bool> {
        self.u8().map(|value| value != 0)
    }

    /// Length-prefixed bytes; the length is validated against what is left.
    pub fn bytes(&mut self) -> Option<Vec<u8>> {
        let len = self.u32()? as usize;
        self.take(len).map(|slice| slice.to_vec())
    }

    /// Length-prefixed UTF-8; invalid UTF-8 is rejected rather than replaced.
    pub fn text(&mut self) -> Option<String> {
        let bytes = self.bytes()?;
        String::from_utf8(bytes).ok()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    fn scratch(name: &str) -> PathBuf {
        let mut path = std::env::temp_dir();
        path.push(format!("tha-core-save-{}-{}", std::process::id(), name));
        path
    }

    #[test]
    fn round_trip_blob() {
        let blob = SaveBlob::new(vec![1, 2, 3, 4]);
        let bytes = blob.to_bytes();
        let parsed = SaveBlob::parse(&bytes, "test").unwrap();
        assert_eq!(parsed.payload, vec![1, 2, 3, 4]);
        assert_eq!(parsed.version, FORMAT_VERSION);
    }

    #[test]
    fn rejects_short_header() {
        let error = SaveBlob::parse(&[0u8; 4], "test").unwrap_err();
        assert!(error.headline().contains("header"));
    }

    #[test]
    fn rejects_foreign_magic() {
        let mut bytes = SaveBlob::new(vec![9]).to_bytes();
        bytes[0] = b'X';
        assert!(SaveBlob::parse(&bytes, "test").is_err());
    }

    #[test]
    fn rejects_truncated_payload() {
        let mut bytes = SaveBlob::new(vec![9, 9, 9]).to_bytes();
        bytes.pop();
        let error = SaveBlob::parse(&bytes, "test").unwrap_err();
        assert!(error.headline().contains("header says"));
    }

    #[test]
    fn rejects_checksum_mismatch() {
        let mut bytes = SaveBlob::new(vec![1, 2, 3]).to_bytes();
        let last = bytes.len() - 1;
        bytes[last] ^= 0xFF;
        let error = SaveBlob::parse(&bytes, "test").unwrap_err();
        assert!(error.headline().contains("checksum"));
    }

    #[test]
    fn rejects_future_version() {
        let mut bytes = SaveBlob::new(vec![1]).to_bytes();
        bytes[4] = FORMAT_VERSION as u8 + 1;
        assert!(SaveBlob::parse(&bytes, "test").is_err());
    }

    #[test]
    fn missing_file_reads_as_none() {
        assert!(SaveBlob::read(scratch("absent.sav")).unwrap().is_none());
    }

    #[test]
    fn corrupt_file_is_quarantined() {
        let path = scratch("quarantine.sav");
        fs::write(&path, b"garbage-not-a-save").unwrap();
        assert!(SaveBlob::read(&path).is_err());
        assert!(!path.exists());
        let mut corrupt = path.clone();
        corrupt.set_file_name(format!(
            "{}.corrupt",
            path.file_name().unwrap().to_string_lossy()
        ));
        assert!(corrupt.exists());
        let _ = fs::remove_file(&corrupt);
    }

    #[test]
    fn writer_reader_round_trip() {
        let mut writer = SaveWriter::new();
        writer.u8(7);
        writer.u16(0xBEEF);
        writer.u32(0xDEAD_BEEF);
        writer.u64(0x0102_0304_0506_0708);
        writer.i32(-5);
        writer.bool(true);
        writer.bytes(&[4, 5, 6]);
        writer.text("hello");
        let bytes = writer.finish();

        let mut reader = SaveReader::new(&bytes);
        assert_eq!(reader.u8(), Some(7));
        assert_eq!(reader.u16(), Some(0xBEEF));
        assert_eq!(reader.u32(), Some(0xDEAD_BEEF));
        assert_eq!(reader.u64(), Some(0x0102_0304_0506_0708));
        assert_eq!(reader.i32(), Some(-5));
        assert_eq!(reader.bool(), Some(true));
        assert_eq!(reader.bytes(), Some(vec![4, 5, 6]));
        assert_eq!(reader.text(), Some(String::from("hello")));
        assert_eq!(reader.remaining(), 0);
    }

    #[test]
    fn reader_returns_none_instead_of_panicking() {
        let mut reader = SaveReader::new(&[1, 2]);
        assert_eq!(reader.u32(), None);
        assert_eq!(reader.u8(), None);
    }

    #[test]
    fn oversized_length_prefix_is_rejected() {
        let mut writer = SaveWriter::new();
        writer.u32(1024);
        writer.u8(1);
        let bytes = writer.finish();
        let mut reader = SaveReader::new(&bytes);
        assert_eq!(reader.bytes(), None);
    }

    #[test]
    fn checksum_changes_with_content() {
        assert_ne!(checksum(b"abc"), checksum(b"abd"));
        assert_eq!(checksum(b""), 0x811C_9DC5);
    }
}
