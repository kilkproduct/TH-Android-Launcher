//! A whole-archive census: every name, every entry, and the option to write it out.
//!
//! The inspection document answers "what did a *title* import look like on this device".
//! This answers a different question: "what is in *these* archives, all of it, entry by
//! entry" — so that a reader for a format nobody has decoded yet (the `.ecl` stage scripts,
//! the `.msg` text, the `.std` definitions) can be written against real bytes rather than
//! against a description of them.
//!
//! Three things it does that the inspection document does not:
//!
//! * **It reads every entry**, not a sample, bounded only by a byte budget the caller sets
//!   (800 MiB by default — enough for `thbgm.dat` beside a title archive).
//! * **It writes the entries out** when asked (`extract`), so the contents leave the phone
//!   or the archive in one run instead of one request per file.
//! * **It keeps the strings inside a format nobody has read yet.** An `.ecl` entry is
//!   unreadable today; the names inside it — enemy identifiers, sprite names, stage labels —
//!   are exactly what a reader has to be written against, and they survive as printable
//!   runs without a single assumption about the structure.
//!
//! It reads only. A file that is short, wrong or unknown is a record with a note, never a
//! substitute, and the budget is reported rather than silently truncating the list.

use std::fmt::Write as _;
use std::path::{Path, PathBuf};

use crate::anm::Anm;
use crate::archive::Archive;
use crate::sht::Sht;
use crate::wav::Wav;

/// How many bytes of entry data one run may read, unless the caller says otherwise.
///
/// TH19 ships a 590 MB `thbgm.dat` and TH20 a 430 MB one; with a title archive beside it
/// (150–190 MB) a whole import is a little over 700 MB, so 800 MiB covers a full directory
/// in one run while still being a bound rather than "whatever is on the device".
pub const DEFAULT_BUDGET: usize = 800 << 20;

/// How many printable runs to keep from an entry no reader understands.
pub const DEFAULT_STRINGS: usize = 8;

/// What a census run may do.
#[derive(Clone, Debug)]
pub struct Options {
    /// Bytes of entry data this run may read, across every archive.
    pub budget: usize,
    /// Bytes of any one entry to read; `0` reads whole entries.
    pub per_entry: usize,
    /// Where to write the entries out, when the caller wants the contents.
    pub extract: Option<PathBuf>,
    /// Printable runs to keep per entry, for formats without a reader.
    pub strings: usize,
}

impl Default for Options {
    fn default() -> Self {
        Self {
            budget: DEFAULT_BUDGET,
            per_entry: 0,
            extract: None,
            strings: DEFAULT_STRINGS,
        }
    }
}

/// One entry, as the census saw it.
#[derive(Clone, Debug)]
pub struct EntryRecord {
    pub index: usize,
    pub resource_id: String,
    pub name: String,
    pub extension: String,
    pub offset: u64,
    pub stored_size: u64,
    pub size: u64,
    pub compressed: bool,
    /// How many bytes of this entry were actually read.
    pub read_bytes: usize,
    /// True when the whole entry was read.
    pub complete: bool,
    /// What the reader said about it: `key`/`value`, in the order it was learned.
    pub facts: Vec<(String, String)>,
    /// Why it was not read in full, or what the reader refused — never silent.
    pub note: Option<String>,
    /// Where the entry was written, relative to the extraction directory.
    pub extracted: Option<String>,
}

/// One archive, as the census saw it.
#[derive(Clone, Debug)]
pub struct ArchiveRecord {
    /// The file it came from, or the name hint for bytes handed in directly.
    pub source: String,
    /// `THA1 v20`, `v75`, and so on.
    pub kind: String,
    pub entries: Vec<EntryRecord>,
    pub read_bytes: usize,
    pub extracted: usize,
    /// Why the archive could not be opened, when that is the reason it has no entries.
    pub note: Option<String>,
}

/// A whole run: one record per archive, plus what the run itself did.
#[derive(Clone, Debug)]
pub struct Census {
    pub archives: Vec<ArchiveRecord>,
    pub budget: usize,
    pub per_entry: usize,
    pub read_bytes: usize,
    pub extracted: usize,
    pub notes: Vec<String>,
}

impl Census {
    fn totals(&self) -> (usize, usize, usize) {
        let entries = self.archives.iter().map(|archive| archive.entries.len()).sum();
        let unread = self
            .archives
            .iter()
            .flat_map(|archive| archive.entries.iter())
            .filter(|entry| entry.read_bytes == 0)
            .count();
        (self.archives.len(), entries, unread)
    }

    /// A one-line summary, for the terminal and the report.
    pub fn summary(&self) -> String {
        let (archives, entries, unread) = self.totals();
        let mut line = format!(
            "{archives} archive(s), {entries} entry/entries, {} byte(s) read of a {} byte budget, {} written out",
            self.read_bytes, self.budget, self.extracted
        );
        if unread > 0 {
            let _ = write!(line, ", {unread} entry/entries not read");
        }
        for note in &self.notes {
            let _ = write!(line, "; {note}");
        }
        line
    }

    /// The census as JSON: the document a bug report or a reader author works from.
    pub fn to_json(&self) -> String {
        let mut out = String::new();
        out.push_str("{\n");
        out.push_str("  \"tool\": \"tha-data-census\",\n");
        let _ = writeln!(out, "  \"budget\": {},", self.budget);
        let _ = writeln!(out, "  \"per_entry\": {},", self.per_entry);
        let _ = writeln!(out, "  \"read_bytes\": {},", self.read_bytes);
        let _ = writeln!(out, "  \"extracted\": {},", self.extracted);
        out.push_str("  \"notes\": [");
        for (position, note) in self.notes.iter().enumerate() {
            if position > 0 {
                out.push_str(", ");
            }
            out.push_str(&quote(note));
        }
        out.push_str("],\n");
        out.push_str("  \"archives\": [\n");
        for (position, archive) in self.archives.iter().enumerate() {
            archive.write_json(&mut out, "    ");
            if position + 1 < self.archives.len() {
                out.push(',');
            }
            out.push('\n');
        }
        out.push_str("  ]\n}\n");
        out
    }
}

impl ArchiveRecord {
    fn write_json(&self, out: &mut String, indent: &str) {
        let _ = writeln!(out, "{indent}{{");
        let _ = writeln!(out, "{indent}  \"source\": {},", quote(&self.source));
        let _ = writeln!(out, "{indent}  \"kind\": {},", quote(&self.kind));
        let _ = writeln!(out, "{indent}  \"read_bytes\": {},", self.read_bytes);
        let _ = writeln!(out, "{indent}  \"extracted\": {},", self.extracted);
        match &self.note {
            Some(note) => let_note(out, indent, note),
            None => {
                let _ = writeln!(out, "{indent}  \"note\": null,");
            }
        }
        let _ = writeln!(out, "{indent}  \"entries\": [");
        for (position, entry) in self.entries.iter().enumerate() {
            entry.write_json(out, &format!("{indent}    "));
            if position + 1 < self.entries.len() {
                out.push(',');
            }
            out.push('\n');
        }
        let _ = writeln!(out, "{indent}  ]");
        let _ = writeln!(out, "{indent}}}");
    }
}

fn let_note(out: &mut String, indent: &str, note: &str) {
    let _ = writeln!(out, "{indent}  \"note\": {},", quote(note));
}

impl EntryRecord {
    fn write_json(&self, out: &mut String, indent: &str) {
        let _ = writeln!(out, "{indent}{{");
        let _ = writeln!(out, "{indent}  \"index\": {},", self.index);
        let _ = writeln!(out, "{indent}  \"resource_id\": {},", quote(&self.resource_id));
        let _ = writeln!(out, "{indent}  \"name\": {},", quote(&self.name));
        let _ = writeln!(out, "{indent}  \"extension\": {},", quote(&self.extension));
        let _ = writeln!(out, "{indent}  \"offset\": {},", self.offset);
        let _ = writeln!(out, "{indent}  \"stored_size\": {},", self.stored_size);
        let _ = writeln!(out, "{indent}  \"size\": {},", self.size);
        let _ = writeln!(out, "{indent}  \"compressed\": {},", self.compressed);
        let _ = writeln!(out, "{indent}  \"read_bytes\": {},", self.read_bytes);
        let _ = writeln!(out, "{indent}  \"complete\": {},", self.complete);
        match &self.extracted {
            Some(path) => let_field(out, indent, "extracted", path),
            None => {
                let _ = writeln!(out, "{indent}  \"extracted\": null,");
            }
        }
        match &self.note {
            Some(note) => let_field(out, indent, "note", note),
            None => {
                let _ = writeln!(out, "{indent}  \"note\": null,");
            }
        }
        let _ = writeln!(out, "{indent}  \"facts\": {{");
        for (position, (key, value)) in self.facts.iter().enumerate() {
            let _ = write!(out, "{indent}    {}: {}", quote(key), quote(value));
            if position + 1 < self.facts.len() {
                out.push(',');
            }
            out.push('\n');
        }
        let _ = writeln!(out, "{indent}  }}");
        let _ = writeln!(out, "{indent}}}");
    }
}

fn let_field(out: &mut String, indent: &str, key: &str, value: &str) {
    let _ = writeln!(out, "{indent}  {}: {},", quote(key), quote(value));
}

/// Quotes a string as a JSON string, escaping what has to be escaped.
fn quote(text: &str) -> String {
    let mut out = String::with_capacity(text.len() + 2);
    out.push('"');
    for character in text.chars() {
        match character {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            other if (other as u32) < 0x20 => {
                let _ = write!(out, "\\u{:04x}", other as u32);
            }
            other => out.push(other),
        }
    }
    out.push('"');
    out
}

/// Counts and describes one archive that is already open.
pub fn walk(archive: &mut Archive, source: &str, options: &Options) -> ArchiveRecord {
    let kind = archive.kind().label();
    let entries = archive.entries().to_vec();
    let mut records = Vec::with_capacity(entries.len());
    let mut read_bytes = 0usize;
    let mut extracted = 0usize;
    let stem = archive_stem(source);
    for entry in entries {
        let mut record = EntryRecord {
            index: entry.index,
            resource_id: format!("{stem}#{}", entry.index),
            name: entry.name.clone(),
            extension: entry.extension(),
            offset: entry.offset,
            stored_size: entry.stored_size,
            size: entry.size,
            compressed: !entry.is_stored(),
            read_bytes: 0,
            complete: false,
            facts: Vec::new(),
            note: None,
            extracted: None,
        };
        if read_bytes >= options.budget {
            record.note = Some(format!(
                "not read: the run's {} byte budget was spent before this entry",
                options.budget
            ));
            records.push(record);
            continue;
        }
        let mut bytes = match archive.read_entry(entry.index) {
            Ok(bytes) => bytes,
            Err(error) => {
                record.note = Some(format!("could not be read: {error}"));
                records.push(record);
                continue;
            }
        };
        let mut truncated = false;
        if options.per_entry > 0 && bytes.len() > options.per_entry {
            bytes.truncate(options.per_entry);
            truncated = true;
        }
        if read_bytes + bytes.len() > options.budget {
            let room = options.budget - read_bytes;
            bytes.truncate(room);
            truncated = true;
        }
        read_bytes += bytes.len();
        record.read_bytes = bytes.len();
        record.complete = !truncated && record.read_bytes as u64 == entry.size;
        if truncated {
            record.note = Some(format!(
                "{} of {} byte(s) read: the rest was outside the run's limit",
                bytes.len(),
                entry.size
            ));
        }
        let (facts, note) = facts(&record.extension, &bytes, options);
        record.facts = facts;
        if record.note.is_none() {
            record.note = note;
        }
        if let Some(directory) = options.extract.as_ref() {
            match write_entry(directory, &stem, &record.name, &bytes) {
                Ok(relative) => {
                    extracted += 1;
                    record.extracted = Some(relative);
                }
                Err(error) => {
                    record.note = Some(match record.note.take() {
                        Some(previous) => format!("{previous}; not written out: {error}"),
                        None => format!("not written out: {error}"),
                    });
                }
            }
        }
        records.push(record);
    }
    ArchiveRecord {
        source: source.to_string(),
        kind,
        entries: records,
        read_bytes,
        extracted,
        note: None,
    }
}

/// Describes one archive file.
pub fn census_file(path: &Path, options: &Options) -> ArchiveRecord {
    let source = path.display().to_string();
    let mut archive = match Archive::open(path) {
        Ok(archive) => archive,
        Err(error) => {
            return ArchiveRecord {
                source,
                kind: String::new(),
                entries: Vec::new(),
                read_bytes: 0,
                extracted: 0,
                note: Some(format!("could not be opened: {error}")),
            }
        }
    };
    walk(&mut archive, &source, options)
}

/// Describes one archive already in memory — the same walk, for a caller holding bytes.
pub fn census_bytes(name_hint: &str, bytes: Vec<u8>, options: &Options) -> ArchiveRecord {
    let mut archive = match Archive::from_bytes(name_hint, bytes) {
        Ok(archive) => archive,
        Err(error) => {
            return ArchiveRecord {
                source: name_hint.to_string(),
                kind: String::new(),
                entries: Vec::new(),
                read_bytes: 0,
                extracted: 0,
                note: Some(format!("could not be opened: {error}")),
            }
        }
    };
    walk(&mut archive, name_hint, options)
}

/// Describes every archive in a directory, and in the directories directly below it.
///
/// The launcher's import tree is `<games>/th19/th19.dat`, so a path may be the title
/// directory, one archive, or `games` itself; all three answer the same question.
pub fn census_path(path: &Path, options: &Options) -> Census {
    let mut census = Census {
        archives: Vec::new(),
        budget: options.budget,
        per_entry: options.per_entry,
        read_bytes: 0,
        extracted: 0,
        notes: Vec::new(),
    };
    let mut roots: Vec<PathBuf> = Vec::new();
    if path.is_file() {
        roots.push(path.to_path_buf());
    } else if path.is_dir() {
        let mut directories = vec![path.to_path_buf()];
        if let Ok(children) = std::fs::read_dir(path) {
            for child in children.flatten() {
                if child.path().is_dir() {
                    directories.push(child.path());
                }
            }
        }
        for directory in directories {
            let Ok(children) = std::fs::read_dir(&directory) else {
                continue;
            };
            let mut files: Vec<PathBuf> = children
                .flatten()
                .map(|child| child.path())
                .filter(|child| {
                    child.is_file()
                        && child
                            .extension()
                            .map(|extension| extension.eq_ignore_ascii_case("dat"))
                            .unwrap_or(false)
                })
                .collect();
            files.sort();
            roots.extend(files);
        }
    } else {
        census
            .notes
            .push(format!("{}: no such file or directory", path.display()));
        return census;
    }
    if roots.is_empty() {
        census.notes.push(format!(
            "{}: no .dat archive in it or one directory below it",
            path.display()
        ));
        return census;
    }
    for root in roots {
        let record = census_file(&root, options);
        census.read_bytes += record.read_bytes;
        census.extracted += record.extracted;
        census.archives.push(record);
    }
    census
}

/// What a reader can say about one entry, as `key`/`value` pairs.
fn facts(extension: &str, bytes: &[u8], options: &Options) -> (Vec<(String, String)>, Option<String>) {
    let mut facts: Vec<(String, String)> = vec![
        ("header".to_string(), hex(&bytes[..bytes.len().min(16)])),
        ("strings".to_string(), printable(bytes, options.strings).join(" | ")),
    ];
    let mut note = None;
    match extension {
        "anm" => match Anm::parse(bytes) {
            Ok(anm) => {
                facts.push(("entries".to_string(), anm.entries.len().to_string()));
                facts.push(("sprites".to_string(), anm.sprites().count().to_string()));
                facts.push(("instructions".to_string(), anm.instruction_count().to_string()));
                let pages: Vec<String> = anm
                    .entries
                    .iter()
                    .filter_map(|entry| {
                        entry
                            .texture
                            .as_ref()
                            .map(|image| format!("{}x{}", image.width, image.height))
                    })
                    .collect();
                facts.push(("pages".to_string(), format!("{} ({})", pages.len(), pages.join(" "))));
                facts.push(("table_layout".to_string(), anm.table_layout().to_string()));
            }
            Err(error) => note = Some(format!("the animation reader refused it: {error}")),
        },
        "png" => {
            facts.push(("description".to_string(), crate::png::describe(bytes)));
            if let Ok(header) = crate::png::header(bytes) {
                facts.push((
                    "geometry".to_string(),
                    format!("{}x{}", header.width, header.height),
                ));
            }
        }
        "jpg" | "jpeg" => {
            facts.push(("description".to_string(), crate::jpeg::describe(bytes)));
        }
        "sht" => match Sht::parse(bytes) {
            Ok(table) => {
                let rows: usize = table.patterns.iter().map(|pattern| pattern.len()).sum();
                facts.push(("patterns".to_string(), table.patterns.len().to_string()));
                facts.push(("rows".to_string(), rows.to_string()));
                facts.push(("layout".to_string(), format!("{:?}", table.layout)));
            }
            Err(error) => note = Some(format!("the shot table reader refused it: {error}")),
        },
        "wav" => match Wav::parse(bytes) {
            Ok(wav) => {
                let format = wav.format;
                facts.push((
                    "format".to_string(),
                    format!(
                        "tag {} {} ch {} Hz {} bit",
                        format.format_tag, format.channels, format.sample_rate, format.bits_per_sample
                    ),
                ));
                facts.push((
                    "frames".to_string(),
                    format.frames(wav.data.len()).to_string(),
                ));
                facts.push(("loops".to_string(), wav.loops.len().to_string()));
            }
            Err(error) => note = Some(format!("the wave reader refused it: {error}")),
        },
        _ => {}
    }
    (facts, note)
}

/// The first `count` bytes, as hex, for a format nothing here reads yet.
fn hex(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        let _ = write!(out, "{byte:02x}");
    }
    out
}

/// Printable ASCII runs of four characters or more, which is where the identifiers a reader
/// has to be written against live inside a format nobody has decoded.
fn printable(bytes: &[u8], limit: usize) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let mut current = String::new();
    for &byte in bytes {
        let printable = (0x20..=0x7e).contains(&byte);
        if printable {
            if current.len() < 64 {
                current.push(byte as char);
            }
        } else {
            if current.len() >= 4 && out.len() < limit {
                out.push(std::mem::take(&mut current));
            } else {
                current.clear();
            }
        }
        if out.len() >= limit {
            break;
        }
    }
    if current.len() >= 4 && out.len() < limit {
        out.push(current);
    }
    out
}

/// The name an archive is known by, for `resource_id` and for the extraction directory.
fn archive_stem(source: &str) -> String {
    Path::new(source)
        .file_stem()
        .map(|stem| stem.to_string_lossy().into_owned())
        .unwrap_or_else(|| source.to_string())
}

/// Writes one entry below `directory`, flat, and returns where it went.
fn write_entry(directory: &Path, stem: &str, name: &str, bytes: &[u8]) -> std::io::Result<String> {
    let flat: String = name
        .chars()
        .map(|character| match character {
            '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|' => '_',
            other => other,
        })
        .collect();
    let flat = flat.trim_start_matches('.').to_string();
    let target = directory.join(stem);
    std::fs::create_dir_all(&target)?;
    std::fs::write(target.join(&flat), bytes)?;
    Ok(format!("{stem}/{flat}"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fixtures::{anm_entry, fixtures_archive};

    fn scratch(name: &str) -> PathBuf {
        let directory = std::env::temp_dir().join(format!("tha-census-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&directory);
        std::fs::create_dir_all(&directory).unwrap();
        directory
    }

    fn archive_with_two_entries() -> Vec<u8> {
        let page: Vec<u8> = vec![0, 0, 255, 255, 255, 0, 0, 255];
        let anm = anm_entry(true, (1, 2, 1, page), &[(0, 0.0, 0.0, 2.0, 1.0)], 1);
        fixtures_archive::th19(&[("pl00.anm", &anm), ("st01.ecl", b"ECL\0\x01\0\0\0EnemyCreate")])
    }

    #[test]
    fn every_entry_is_named_described_and_counted() {
        let options = Options::default();
        let record = census_bytes("th19.dat", archive_with_two_entries(), &options);
        assert_eq!(record.entries.len(), 2);
        assert_eq!(record.entries[0].name, "pl00.anm");
        assert_eq!(record.entries[0].resource_id, "th19#0");
        assert!(record.entries[0].complete);
        let facts: Vec<&str> = record.entries[0].facts.iter().map(|(key, _)| key.as_str()).collect();
        assert!(facts.contains(&"entries"), "{facts:?}");
        assert!(facts.contains(&"pages"), "{facts:?}");
        // The census is not the reader: it says what it read, not only that it read.
        let pages = record.entries[0]
            .facts
            .iter()
            .find(|(key, _)| key == "pages")
            .map(|(_, value)| value.clone())
            .unwrap();
        assert!(pages.starts_with('1'), "{pages}");
    }

    #[test]
    fn a_format_without_a_reader_keeps_the_names_inside_it() {
        let options = Options::default();
        let record = census_bytes("th19.dat", archive_with_two_entries(), &options);
        let ecl = &record.entries[1];
        assert_eq!(ecl.extension, "ecl");
        let strings = ecl
            .facts
            .iter()
            .find(|(key, _)| key == "strings")
            .map(|(_, value)| value.clone())
            .unwrap();
        assert!(strings.contains("EnemyCreate"), "{strings}");
        assert!(ecl.note.is_none(), "an unread format is not an error");
    }

    #[test]
    fn the_entries_can_be_written_out() {
        let directory = scratch("extract");
        let options = Options {
            extract: Some(directory.clone()),
            ..Options::default()
        };
        let record = census_bytes("th19.dat", archive_with_two_entries(), &options);
        assert_eq!(record.extracted, 2);
        let written = directory.join("th19").join("st01.ecl");
        let bytes = std::fs::read(&written).expect("the entry is on disk");
        assert_eq!(bytes, b"ECL\0\x01\0\0\0EnemyCreate");
        let _ = std::fs::remove_dir_all(&directory);
    }

    #[test]
    fn a_spent_budget_names_every_entry_it_did_not_read() {
        let options = Options {
            budget: 1,
            ..Options::default()
        };
        let record = census_bytes("th19.dat", archive_with_two_entries(), &options);
        assert_eq!(record.entries.len(), 2, "the names come from the index, not the budget");
        assert!(record.read_bytes <= 1);
        let note = record.entries[1].note.as_deref().unwrap_or("");
        assert!(note.contains("budget"), "{note}");
    }

    #[test]
    fn a_directory_is_walked_including_one_level_below_it() {
        let directory = scratch("tree");
        let games = directory.join("games");
        std::fs::create_dir_all(games.join("th19")).unwrap();
        std::fs::write(games.join("th19").join("th19.dat"), archive_with_two_entries()).unwrap();
        let census = census_path(&games, &Options::default());
        assert_eq!(census.archives.len(), 1);
        assert_eq!(census.archives[0].entries.len(), 2);
        assert!(census.summary().contains("2 entry/entries"), "{}", census.summary());
        let _ = std::fs::remove_dir_all(&directory);
    }

    #[test]
    fn the_json_quotes_a_name_that_needs_it() {
        let census = Census {
            archives: vec![ArchiveRecord {
                source: "th19.dat".to_string(),
                kind: "THA1 v19".to_string(),
                entries: vec![EntryRecord {
                    index: 0,
                    resource_id: "th19#0".to_string(),
                    name: "a\"b\\c.anm".to_string(),
                    extension: "anm".to_string(),
                    offset: 0,
                    stored_size: 1,
                    size: 1,
                    compressed: false,
                    read_bytes: 1,
                    complete: true,
                    facts: vec![("k".to_string(), "v\tw".to_string())],
                    note: None,
                    extracted: None,
                }],
                read_bytes: 1,
                extracted: 0,
                note: None,
            }],
            budget: 1,
            per_entry: 0,
            read_bytes: 1,
            extracted: 0,
            notes: Vec::new(),
        };
        let json = census.to_json();
        assert!(json.contains("a\\\"b\\\\c.anm"), "{json}");
        assert!(json.contains("v\\tw"), "{json}");
        assert_eq!(json.matches('{').count(), json.matches('}').count());
    }
}
