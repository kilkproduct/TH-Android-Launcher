//! The archive files a Touhou game keeps its assets in.
//!
//! Three of them matter to this launcher, and they are **not** the same format:
//!
//! | file | written by | kind | notes |
//! |---|---|---|---|
//! | `th075.dat` | TH07.5 | v75 | uncompressed entries, obfuscated 108-byte entry table |
//! | `th075b.dat` | TH07.5 | v75 | the same format; the second disc of assets |
//! | `th19.dat` | TH19 | `THA1` v19 | LZSS-compressed entries, per-entry transform |
//! | `th20.dat` | TH20 | `THA1` v20 | the same structure as TH19 |
//!
//! TH07.5 predates the `THA1` container by six releases and shares its format with
//! nothing else here — it is the same reader SWR (TH10.5) uses, with a 100-byte name
//! field. TH19 and TH20 use the container TH10 introduced and every game since has
//! kept, so one reader serves both; only the version number differs, and it selects the
//! per-entry transform table ([`crate::crypt::Crypt95Params`]).
//!
//! A player's `th075bgm.dat` is also a v75 archive: the TH07.5 soundtrack is a stack of
//! RIFF WAV files inside it, each with its own `smpl` loop chunk. That is why it is read
//! here and decoded by [`crate::wav`], not treated like the `thbgm.dat` of later games.
//!
//! Everything is read from the file on demand: a `th20.dat` is hundreds of megabytes and
//! is not going to be held in memory to show one sprite. Only the entry table is kept.

mod th075;
mod th95;

use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};

use crate::{crypt, lzss, u16_at, u32_at, DataError, Result};

/// A random-access byte source: a file on disk, or a slice in a test.
///
/// The archives are read through this rather than by loading a whole file, because on
/// a phone the files are far larger than the memory the launcher is granted.
pub trait Source {
    /// Total length in bytes.
    fn len(&self) -> u64;
    /// Fill `buffer` completely from `offset`.
    fn read_exact_at(&mut self, offset: u64, buffer: &mut [u8]) -> Result<()>;
    /// True when the source holds nothing.
    fn is_empty(&self) -> bool {
        self.len() == 0
    }
}

impl Source for &[u8] {
    fn len(&self) -> u64 {
        <[u8]>::len(self) as u64
    }

    fn read_exact_at(&mut self, offset: u64, buffer: &mut [u8]) -> Result<()> {
        let slice = crate::read_at(self, offset, buffer.len(), "archive")?;
        buffer.copy_from_slice(slice);
        Ok(())
    }
}

impl Source for Vec<u8> {
    fn len(&self) -> u64 {
        <[u8]>::len(self) as u64
    }

    fn read_exact_at(&mut self, offset: u64, buffer: &mut [u8]) -> Result<()> {
        let slice = crate::read_at(self.as_slice(), offset, buffer.len(), "archive")?;
        buffer.copy_from_slice(slice);
        Ok(())
    }
}

/// A file on disk, read with `seek`+`read` rather than mapped.
#[derive(Debug)]
pub struct FileSource {
    file: File,
    length: u64,
}

impl FileSource {
    /// Open an existing file for reading.
    pub fn open(path: impl AsRef<Path>) -> Result<Self> {
        let path = path.as_ref();
        let file = File::open(path).map_err(|error| {
            DataError::Io(format!("cannot open {}: {error}", path.display()))
        })?;
        let length = file
            .metadata()
            .map_err(|error| {
                DataError::Io(format!("cannot stat {}: {error}", path.display()))
            })?
            .len();
        Ok(Self { file, length })
    }
}

impl Source for FileSource {
    fn len(&self) -> u64 {
        self.length
    }

    fn read_exact_at(&mut self, offset: u64, buffer: &mut [u8]) -> Result<()> {
        self.file
            .seek(SeekFrom::Start(offset))
            .map_err(|error| DataError::Io(format!("seek to {offset}: {error}")))?;
        self.file
            .read_exact(buffer)
            .map_err(|error| DataError::Io(format!("read {} bytes at {offset}: {error}", buffer.len())))
    }
}

/// Which container an archive turned out to be.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ArchiveKind {
    /// TH07.5 (and TH10.5): the 108-byte entry table, unlocked with `crypt75_list`.
    V75,
    /// A `THA1` container. The version selects the per-entry transform table.
    Tha1 {
        /// 19 for `th19.dat`, 20 for `th20.dat`.
        version: u32,
    },
}

impl ArchiveKind {
    /// How to name this kind in a manifest or an error.
    pub fn label(self) -> String {
        match self {
            Self::V75 => "v75 (TH07.5)".into(),
            Self::Tha1 { version } => format!("THA1 v{version}"),
        }
    }
}

/// One file inside an archive.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Entry {
    /// Position in the table, which is also what [`Archive::read_entry`] takes.
    pub index: usize,
    /// The name the game uses, with `\` separators normalised to `/`.
    pub name: String,
    /// Where the stored bytes begin in the archive.
    pub offset: u64,
    /// How many bytes the entry occupies in the archive.
    pub stored_size: u64,
    /// How many bytes it expands to. Equal to `stored_size` when stored raw.
    pub size: u64,
    /// The third field of the table: a checksum for TH06, unused later.
    pub extra: u32,
}

impl Entry {
    /// The extension in lower case, without the dot, or `""`.
    pub fn extension(&self) -> String {
        self.name
            .rsplit_once('.')
            .map(|(_, extension)| extension.to_ascii_lowercase())
            .unwrap_or_default()
    }

    /// True when the entry is stored without compression.
    pub fn is_stored(&self) -> bool {
        self.stored_size == self.size
    }
}

/// An opened archive: its entry table, plus a handle to read entries through.
pub struct Archive {
    kind: ArchiveKind,
    source: Box<dyn Source>,
    entries: Vec<Entry>,
    path: Option<PathBuf>,
}

impl std::fmt::Debug for Archive {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Archive")
            .field("kind", &self.kind)
            .field("entries", &self.entries.len())
            .field("path", &self.path)
            .finish_non_exhaustive()
    }
}

impl Archive {
    /// Open a file and read its entry table.
    ///
    /// The format is decided by the file's own magic first and its name second, so a
    /// user who renamed `th19.dat` to something else still gets a usable archive, and a
    /// file that is neither is refused with [`DataError::BadMagic`].
    pub fn open(path: impl AsRef<Path>) -> Result<Self> {
        let path = path.as_ref();
        let mut source = FileSource::open(path)?;
        let length = source.len();
        let mut prefix = vec![0u8; usize::try_from(length.min(PREFIX_LEN as u64)).unwrap_or(0)];
        source.read_exact_at(0, &mut prefix)?;
        let kind = detect(path, &prefix, length)?;
        let mut archive = Self::with_source(kind, Box::new(source))?;
        archive.path = Some(path.to_path_buf());
        Ok(archive)
    }

    /// Open an archive that is already in memory. Used by the tests and by callers that
    /// have read a small file themselves.
    pub fn from_bytes(name_hint: &str, bytes: Vec<u8>) -> Result<Self> {
        let length = bytes.len() as u64;
        let prefix = bytes[..bytes.len().min(PREFIX_LEN)].to_vec();
        let kind = detect(Path::new(name_hint), &prefix, length)?;
        Self::with_source(kind, Box::new(bytes))
    }

    fn with_source(kind: ArchiveKind, mut source: Box<dyn Source>) -> Result<Self> {
        let entries = match kind {
            ArchiveKind::V75 => th075::read_index(source.as_mut())?,
            ArchiveKind::Tha1 { .. } => th95::read_index(source.as_mut())?,
        };
        if entries.is_empty() {
            return Err(DataError::Corrupt("the archive lists no entries".into()));
        }
        Ok(Self { kind, source, entries, path: None })
    }

    /// The container this file turned out to be.
    pub fn kind(&self) -> ArchiveKind {
        self.kind
    }

    /// Where it came from, when it came from a file.
    pub fn path(&self) -> Option<&Path> {
        self.path.as_deref()
    }

    /// Every entry, in table order — which is the order the game itself indexes them in.
    pub fn entries(&self) -> &[Entry] {
        &self.entries
    }

    /// Look an entry up by name.
    ///
    /// The games use lower-case names with `/` separators; a caller's `\"data\\\\face_01.anm\"`
    /// is accepted too, and the comparison ignores case, because an imported directory
    /// may have been handled on a case-insensitive filesystem.
    pub fn entry(&self, name: &str) -> Option<&Entry> {
        let wanted = normalise(name);
        self.entries
            .iter()
            .find(|entry| normalise(&entry.name).eq_ignore_ascii_case(&wanted))
    }

    /// Every entry whose name ends with `suffix`, ignoring case.
    pub fn entries_ending_with(&self, suffix: &str) -> Vec<&Entry> {
        let wanted = suffix.to_ascii_lowercase();
        self.entries
            .iter()
            .filter(|entry| entry.name.to_ascii_lowercase().ends_with(&wanted))
            .collect()
    }

    /// Read and decode one entry.
    ///
    /// This is where a `THA1` entry loses its obfuscation and its LZSS wrapper; a v75
    /// entry is stored raw and comes back as-is.
    pub fn read_entry(&mut self, index: usize) -> Result<Vec<u8>> {
        let entry = self
            .entries
            .get(index)
            .ok_or_else(|| DataError::Corrupt(format!("no entry {index}")))?
            .clone();
        let mut stored = vec![0u8; usize::try_from(entry.stored_size).map_err(|_| {
            DataError::Corrupt(format!("entry {} is too large to load", entry.name))
        })?];
        self.source.read_exact_at(entry.offset, &mut stored)?;
        match self.kind {
            ArchiveKind::V75 => {
                // Stored raw. The `size` field is what the game asked for, so a mismatch
                // means the table and the data disagree.
                if stored.len() as u64 != entry.size {
                    return Err(DataError::Corrupt(format!(
                        "{}: table says {} bytes, entry occupies {}",
                        entry.name,
                        entry.size,
                        stored.len()
                    )));
                }
                Ok(stored)
            }
            ArchiveKind::Tha1 { version } => {
                let params = crypt::Crypt95Params::for_entry(version, &entry.name);
                crypt::decrypt95_list(&mut stored, params.key, params.step, params.block, params.limit);
                if entry.is_stored() {
                    Ok(stored)
                } else {
                    lzss::decompress(&stored, entry.size as usize)
                }
            }
        }
    }

    /// Read one entry by name.
    pub fn read(&mut self, name: &str) -> Result<Vec<u8>> {
        let index = self
            .entry(name)
            .map(|entry| entry.index)
            .ok_or_else(|| DataError::Io(format!("the archive has no entry named {name}")))?;
        self.read_entry(index)
    }
}

/// How many leading bytes format detection is given: sixteen for a `THA1` header, plus
/// the 108-byte table record a TH07.5 archive starts with.
const PREFIX_LEN: usize = 2 + 108;

/// Normalise a name for comparison: separators to `/`, no leading `./`.
fn normalise(name: &str) -> String {
    let replaced = name.replace('\\', "/");
    replaced.trim_start_matches("./").to_string()
}

/// Work out which container a file is, from its first bytes and its name.
///
/// `prefix` must hold the first 110 bytes (or the whole file, when shorter): sixteen are
/// enough to see a `THA1` header once unlocked, and the TH07.5 test needs its first
/// 108-byte table record as well.
fn detect(path: &Path, prefix: &[u8], length: u64) -> Result<ArchiveKind> {
    if prefix.len() < 2 {
        return Err(DataError::Truncated("archive header"));
    }

    // A THA1 header is obfuscated, so the magic is only visible after the transform.
    if prefix.len() >= 16 {
        let mut unlocked = [0u8; 16];
        unlocked.copy_from_slice(&prefix[..16]);
        crypt::decrypt95_list(&mut unlocked, 0x1b, 0x37, 16, 16);
        if &unlocked[..4] == b"THA1" {
            let version = archive_version_from_name(path).ok_or_else(|| {
                DataError::Unsupported(format!(
                    "{} is a THA1 archive but its game version is not in its name; \
                     open it as th19.dat or th20.dat so the right transform table is used",
                    path.display()
                ))
            })?;
            if !matches!(version, 19 | 20) {
                return Err(DataError::Unsupported(format!(
                    "{} is a THA1 v{version} archive; this launcher reads v19 (TH19) and \
                     v20 (TH20)",
                    path.display()
                )));
            }
            return Ok(ArchiveKind::Tha1 { version });
        }
    }

    // TH07.5 has no magic: the file starts with the entry count and the table follows.
    if looks_like_v75(prefix, length)? {
        return Ok(ArchiveKind::V75);
    }

    Err(DataError::BadMagic {
        found: prefix[..prefix.len().min(8)]
            .iter()
            .map(|byte| if byte.is_ascii_graphic() { *byte as char } else { '.' })
            .collect(),
        expected: "THA1 (TH19/TH20) or a TH07.5 entry table",
    })
}

/// The `thNN` in a filename, as the archive version.
fn archive_version_from_name(path: &Path) -> Option<u32> {
    let name = path.file_name()?.to_string_lossy().to_ascii_lowercase();
    // Longest prefix first: `th075` must not be read as the nonexistent version 7.
    for (prefix, version) in [("th075", 75u32), ("th19", 19), ("th20", 20)] {
        if name.starts_with(prefix) {
            return Some(version);
        }
    }
    None
}

/// Decide whether the file is a v75 archive by checking that its entry table parses.
///
/// There is no magic to test, so the test is structural: the count has to fit, and the
/// table, once unlocked, has to be a run of printable names each followed by a size and
/// an offset that lie inside the file. A false positive would have to be a file whose
/// second and third bytes are a plausible count *and* whose next 108 bytes unlock to an
/// ASCII name with a plausible size and offset, which is not a thing that happens by
/// accident.
fn looks_like_v75(prefix: &[u8], length: u64) -> Result<bool> {
    let count = u16_at(prefix, 0, "v75 entry count")? as u64;
    if count == 0 {
        return Ok(false);
    }
    let table_size = 2 + count * th075::ENTRY_TABLE_STRIDE as u64;
    if table_size > length {
        return Ok(false);
    }
    if prefix.len() < 2 + th075::ENTRY_TABLE_STRIDE {
        return Ok(false);
    }
    let mut first = [0u8; th075::ENTRY_TABLE_STRIDE];
    first.copy_from_slice(&prefix[2..2 + th075::ENTRY_TABLE_STRIDE]);
    crypt::crypt75_list(&mut first, 0x64, 0x64, 0x4d);
    let name = &first[..th075::NAME_LEN];
    let name_end = name.iter().position(|byte| *byte == 0).unwrap_or(name.len());
    if name_end == 0 {
        return Ok(false);
    }
    let printable = name[..name_end]
        .iter()
        .all(|byte| byte.is_ascii_graphic() || *byte == b' ' || *byte == b'\\' || *byte == b'/');
    if !printable {
        return Ok(false);
    }
    let size = u32_at(&first, th075::NAME_LEN as u64, "v75 size")? as u64;
    let offset = u32_at(&first, (th075::NAME_LEN + 4) as u64, "v75 offset")? as u64;
    // The first entry's data must lie inside the file, after the table.
    Ok(offset >= table_size && offset <= length && size <= length - offset)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The bytes `detect` is given by `open`.
    fn prefix_of(bytes: &[u8]) -> Vec<u8> {
        bytes[..bytes.len().min(110)].to_vec()
    }

    #[test]
    fn a_tha1_archive_is_recognised_after_its_header_is_unlocked() {
        let header = th95::tests::header(19, 0, 0, 3);
        let mut file = header.to_vec();
        file.resize(4096, 0);
        let kind = detect(Path::new("th19.dat"), &prefix_of(&file), file.len() as u64).unwrap();
        assert_eq!(kind, ArchiveKind::Tha1 { version: 19 });
    }

    #[test]
    fn a_tha1_archive_without_a_game_in_its_name_is_refused() {
        let header = th95::tests::header(20, 0, 0, 3);
        let mut file = header.to_vec();
        file.resize(4096, 0);
        assert!(matches!(
            detect(Path::new("29.dat"), &prefix_of(&file), file.len() as u64),
            Err(DataError::Unsupported(message)) if message.contains("th19.dat or th20.dat")
        ));
    }

    #[test]
    fn a_v75_archive_is_recognised_by_its_entry_table() {
        let file = th075::tests::archive(&[("th075\\data\\test.anm", b"payload")]);
        let kind = detect(Path::new("th075.dat"), &prefix_of(&file), file.len() as u64).unwrap();
        assert_eq!(kind, ArchiveKind::V75);
    }

    #[test]
    fn a_file_that_is_neither_is_refused_without_guessing() {
        let file = b"RIFF\0\0\0\0WAVEfmt ".to_vec();
        assert!(matches!(
            detect(Path::new("th19.dat"), &prefix_of(&file), file.len() as u64),
            Err(DataError::BadMagic { .. })
        ));
    }

    #[test]
    fn names_are_compared_without_separator_or_case_differences() {
        let file = th075::tests::archive(&[("th075\\data\\Face_01.anm", b"x")]);
        let mut archive = Archive::from_bytes("th075.dat", file).unwrap();
        assert!(archive.entry("th075/data/face_01.anm").is_some());
        assert!(archive.entry("TH075\\DATA\\FACE_01.ANM").is_some());
        assert_eq!(archive.read("th075/data/face_01.anm").unwrap(), b"x");
    }
}

/// Fixture builders shared by the tests in other modules.
///
/// Kept here so a test in `manifest` can build a TH07.5 or `THA1` archive without
/// depending on the private test module of each reader.
#[cfg(any(test, feature = "fixtures"))]
pub mod tests_fixtures {
    use std::path::Path;

    /// Build a TH07.5 archive from `(name, data)` pairs.
    pub fn th075_archive(entries: &[(&str, &[u8])]) -> Vec<u8> {
        super::th075::tests::archive(entries)
    }

    /// Build a `THA1` v19 archive from `(name, data)` pairs, entries stored raw.
    pub fn th19_archive(entries: &[(&str, &[u8])]) -> Vec<u8> {
        super::th95::tests::archive(entries)
    }

    /// Write a file, creating its parent directory if needed.
    pub fn write_file(path: &Path, bytes: &[u8]) {
        std::fs::write(path, bytes).unwrap_or_else(|error| {
            panic!("cannot write {}: {error}", path.display())
        });
    }
}
