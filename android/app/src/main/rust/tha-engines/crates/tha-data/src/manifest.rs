//! The inventory of one game's imported directory.
//!
//! A player's import either contains what a title needs or it does not, and the difference
//! has to be visible: "TH20 is installed" is not the same statement as "th20.dat opens,
//! holds 3 812 entries, 214 of them sprite sheets that decode, and thbgm.dat has 23 tracks
//! with loop points". This module produces the second statement — from the files
//! themselves, never from a list of what is expected to be there.
//!
//! It is used two ways: by `tha-data-probe` on a desktop against a copied game directory,
//! and inside the app, where the engines log the same summary and the launcher can show it.
//! Both read the same code, so what is reported is what the engine will load.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

use crate::archive::Archive;
use crate::bgm::Bgm;
use crate::png;
use crate::{DataError, Result};

/// Which of the three titles a directory belongs to.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Game {
    /// Touhou 07.5, *Immaterial and Missing Power*.
    Th075,
    /// Touhou 19, *Unfinished Dream of All Living Ghost*.
    Th19,
    /// Touhou 20, *Fossilized Wonders*.
    Th20,
}

/// What container a title's archive should be, without depending on `archive`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ExpectedKind {
    /// TH07.5's 108-byte entry table.
    V75,
    /// A `THA1` container at a given version.
    Tha1 {
        /// 19 or 20.
        version: u32,
    },
}

impl Game {
    /// The directory name the launcher imports into (`<filesDir>/games/<id>`).
    pub fn id(self) -> &'static str {
        match self {
            Self::Th075 => "th075",
            Self::Th19 => "th19",
            Self::Th20 => "th20",
        }
    }

    /// The archive a title's assets live in: the file the import gate requires.
    pub fn archive_name(self) -> &'static str {
        match self {
            Game::Th075 => "th075.dat",
            Game::Th19 => "th19.dat",
            Game::Th20 => "th20.dat",
        }
    }

    /// The human-readable title.
    pub fn title(self) -> &'static str {
        match self {
            Self::Th075 => "Touhou 07.5 — Immaterial and Missing Power",
            Self::Th19 => "Touhou 19 — Unfinished Dream of All Living Ghost",
            Self::Th20 => "Touhou 20 — Fossilized Wonders",
        }
    }

    /// The files the engine cannot run without, in the order a player should import them.
    pub fn required(self) -> &'static [&'static str] {
        match self {
            Self::Th075 => &["th075.dat"],
            Self::Th19 => &["th19.dat"],
            Self::Th20 => &["th20.dat"],
        }
    }

    /// The files that add music.
    pub fn music(self) -> &'static [&'static str] {
        match self {
            // TH07.5 is the odd one out: one archive of RIFF WAVs, not a dat/fmt pair.
            Self::Th075 => &["th075bgm.dat"],
            Self::Th19 | Self::Th20 => &["thbgm.dat", "thbgm.fmt"],
        }
    }

    /// Files that are read when present, and whose absence is not an error.
    pub fn optional(self) -> &'static [&'static str] {
        match self {
            Self::Th075 => &["th075b.dat", "msgothic.ttc"],
            Self::Th19 | Self::Th20 => &["msgothic.ttc"],
        }
    }

    /// The container this title's own archive uses, as a check on what was imported.
    ///
    /// `Archive::open` sniffs the container from the bytes, so it will happily read a
    /// TH07.5 table out of a file named `th20.dat`. For a *known* title that is the wrong
    /// answer: the file is not TH20's, and the engine has to say so instead of finding
    /// plausible-looking entries in it. TH19 and TH20 share `THA1` structurally and the
    /// version only selects the transform table, so this cannot tell those two apart.
    pub fn expected_kind(self) -> ExpectedKind {
        match self {
            Self::Th075 => ExpectedKind::V75,
            Self::Th19 => ExpectedKind::Tha1 { version: 19 },
            Self::Th20 => ExpectedKind::Tha1 { version: 20 },
        }
    }

    /// Every game this crate knows, for a probe that walks a whole import tree.
    pub fn all() -> &'static [Game] {
        &[Game::Th075, Game::Th19, Game::Th20]
    }

    /// Parse a game id (`th075`, `th19`, `th20`).
    pub fn from_id(id: &str) -> Option<Self> {
        match id.to_ascii_lowercase().as_str() {
            "th075" => Some(Self::Th075),
            "th19" => Some(Self::Th19),
            "th20" => Some(Self::Th20),
            _ => None,
        }
    }
}

/// How one expected file turned out.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FileStatus {
    /// The name the engine looks for.
    pub name: String,
    /// Whether it is required, optional or music.
    pub role: &'static str,
    /// Size in bytes when present.
    pub size: Option<u64>,
    /// Why it could not be used, when it is present but unreadable.
    pub problem: Option<String>,
    /// Where the file was found: `loose` beside the others, or `archive` inside the
    /// title's own archive. A TH19/TH20 import may carry `thbgm.fmt` only in the archive,
    /// and that is the game's own index, not a missing file.
    pub location: Location,
}

/// Where an imported file lives.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Location {
    /// A file of its own in the title's directory.
    Loose,
    /// An entry of the title's archive, which is the only copy the import has.
    Archive,
}

impl Location {
    pub fn as_str(self) -> &'static str {
        match self {
            Location::Loose => "loose",
            Location::Archive => "archive",
        }
    }
}

impl FileStatus {
    /// True when the file is present and readable.
    pub fn ok(&self) -> bool {
        self.size.is_some() && self.problem.is_none()
    }
}

/// What an archive contained, by kind rather than by entry.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ArchiveReport {
    /// File name, as imported.
    pub file: String,
    /// Container detected, e.g. `THA1 v20`.
    pub kind: String,
    /// Number of entries.
    pub entries: usize,
    /// Entry count per extension, so a sheet of `.anm` files is visible at a glance.
    pub by_extension: BTreeMap<String, usize>,
    /// Uncompressed size of everything the archive holds, for a size report.
    pub total_size: u64,
}

/// What was decoded from the sprite sheets.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ImageReport {
    /// PNG entries found.
    pub sheets: usize,
    /// Sheets that decoded.
    pub decoded: usize,
    /// Total pixels decoded.
    pub pixels: u64,
    /// The first few failures, with the entry they came from.
    pub failures: Vec<String>,
}

/// What the music files contained.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MusicReport {
    /// The `thbgm.dat` (or `th075bgm.dat`) that was read.
    pub file: String,
    /// Tracks in the table.
    pub tracks: usize,
    /// Tracks with a loop point the engine can honour.
    pub loops: usize,
    /// Total length in seconds.
    pub seconds: u32,
    /// Track names, in table order — these are the identifiers the games select by.
    pub names: Vec<String>,
    /// How the index's own records were read, when it was an index at all.
    ///
    /// TH07.5's soundtrack is a WAV archive with no index, so this is `None` there; TH19's
    /// and TH20's indexes are read by finding the record layout that validates against the
    /// `thbgm.dat`, and this says which one that was.
    pub index_layout: Option<String>,
}

/// The whole inventory.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Manifest {
    /// Which title.
    pub game: Game,
    /// The directory scanned.
    pub root: PathBuf,
    /// Every expected file and how it turned out.
    pub files: Vec<FileStatus>,
    /// Every archive that opened.
    pub archives: Vec<ArchiveReport>,
    /// The sprite sheets.
    pub images: ImageReport,
    /// The music, when the import has any.
    pub music: Option<MusicReport>,
    /// Anything that was present but could not be used, stated plainly.
    pub problems: Vec<String>,
}

/// How much work [`scan`] should do.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ScanOptions {
    /// Decode PNG sheets (slow: seconds for a full title) or only count them.
    pub decode_images: bool,
    /// Stop after this many sheets. Ignored when `decode_images` is false.
    pub max_images: usize,
    /// Read the music table and validate it against the data.
    pub read_music: bool,
}

impl Default for ScanOptions {
    fn default() -> Self {
        Self { decode_images: true, max_images: 512, read_music: true }
    }
}

impl ScanOptions {
    /// Counting only: opens the archives, decodes nothing.
    pub fn inventory_only() -> Self {
        Self { decode_images: false, max_images: 0, read_music: false }
    }
}

/// The directory the launcher imports a title into, from the app's files directory.
///
/// This is the *only* place the layout is written down. It exists because it was written
/// down in three engines separately and all three got it wrong: they passed the files
/// directory (`/data/user/0/<package>/files`) to [`scan`], which appends the game id, so
/// every launch looked in `<files>/th075` instead of `<files>/games/th075`, reported
/// "th075.dat is not imported" for an import that was there, and exited with
/// [`crate::report`]'s data-missing code before drawing a frame. The launcher's importer
/// (`FolderGameImporter`), its registry (`GameRegistry`) and the diagnostics preview all
/// use `<filesDir>/games/<id>`; this function is the Rust side of the same statement.
pub fn games_dir(files_dir: impl AsRef<Path>) -> PathBuf {
    files_dir.as_ref().join("games")
}

/// Scan `<root>/<game.id()>` and describe what is actually there.
///
/// `root` is the *games* directory (`<filesDir>/games`, or a copy of it on a desktop), not
/// the files directory: see [`games_dir`].
///
/// A missing required file is reported in [`Manifest::problems`] and leaves
/// [`FileStatus::size`] empty; it is not an error the caller has to catch, because "the
/// player has not imported this yet" is the normal state of a fresh install.
pub fn scan(root: impl AsRef<Path>, game: Game, options: ScanOptions) -> Manifest {
    let root = root.as_ref().join(game.id());
    let mut manifest = Manifest {
        game,
        root: root.clone(),
        files: Vec::new(),
        archives: Vec::new(),
        images: ImageReport::default(),
        music: None,
        problems: Vec::new(),
    };

    // A directory that is absent is not an error to catch: it is what a fresh install
    // looks like. The file list below is filled in either way, so the caller always gets
    // the same shape and the same "thNN.dat is missing" message.
    let entries = match std::fs::read_dir(&root) {
        Ok(entries) => entries.filter_map(|entry| entry.ok()).collect::<Vec<_>>(),
        Err(error) => {
            if root.exists() {
                manifest.problems.push(format!(
                    "{}: cannot read the import directory ({error})",
                    root.display()
                ));
            }
            Vec::new()
        }
    };

    // Case-insensitive lookup: an import that came through a case-insensitive filesystem
    // may hold `TH19.DAT`, and the engines look for the lowercase name.
    let mut by_name: BTreeMap<String, (String, u64)> = BTreeMap::new();
    for entry in &entries {
        let path = entry.path();
        if !path.is_file() {
            continue;
        }
        let name = entry.file_name().to_string_lossy().to_string();
        let size = entry.metadata().map(|meta| meta.len()).unwrap_or(0);
        by_name.insert(name.to_ascii_lowercase(), (name, size));
    }

    for (role, names) in [
        ("required", game.required()),
        ("music", game.music()),
        ("optional", game.optional()),
    ] {
        for name in names {
            let found = by_name.get(&name.to_ascii_lowercase());
            let mut status = FileStatus {
                name: (*name).to_string(),
                role,
                size: found.map(|(_, size)| *size),
                problem: None,
                location: Location::Loose,
            };
            // The releases ship `thbgm.fmt` both loose and inside the title's archive. An
            // import that carries only the archive copy has the index the game itself
            // reads, so the file is present — it is just not a file of its own.
            if status.size.is_none() && role == "music" {
                if let Some(size) = archive_entry_size(game, &root, name) {
                    status.size = Some(size);
                    status.location = Location::Archive;
                }
            }
            manifest.files.push(status);
        }
    }
    for (names, role) in [(game.required(), "required"), (game.music(), "music")] {
        for name in names {
            if manifest.files.iter().any(|file| file.name == *name && file.ok()) {
                continue;
            }
            if role == "music" && manifest.files.iter().any(|file| file.name == *name && file.problem.is_some()) {
                continue; // already reported with its own reason
            }
            manifest.problems.push(format!(
                "{name} is missing from {}: import the game's own files; this launcher \
                 ships none",
                root.display()
            ));
        }
    }

    // The archives themselves.
    for name in game.required().iter().chain(game.optional()).chain(game.music()) {
        let Some((actual, size)) = by_name.get(&name.to_ascii_lowercase()).cloned() else {
            continue;
        };
        if size == 0 {
            if let Some(status) = manifest.files.iter_mut().find(|file| file.name == *name) {
                status.problem = Some("the file is empty".into());
            }
            manifest.problems.push(format!("{actual} is empty"));
            continue;
        }
        let path = root.join(&actual);
        let is_archive = matches!(*name, "th075.dat" | "th075b.dat" | "th19.dat" | "th20.dat");
        if is_archive {
            match Archive::open(&path) {
                Ok(mut archive) => {
                    // Right container for this title? A TH07.5 table found in `th20.dat`
                    // parses, so the file has to be checked against the title, not only
                    // against the format.
                    if let Some(problem) = wrong_container(game, archive.kind()) {
                        if let Some(status) = manifest.files.iter_mut().find(|file| file.name == *name) {
                            status.problem = Some(problem.clone());
                        }
                        manifest.problems.push(format!("{actual}: {problem}"));
                        continue;
                    }
                    let mut by_extension: BTreeMap<String, usize> = BTreeMap::new();
                    let mut total_size = 0u64;
                    for entry in archive.entries() {
                        *by_extension.entry(entry.extension()).or_insert(0) += 1;
                        total_size += entry.size;
                    }
                    let png_entries: Vec<(usize, String)> = archive
                        .entries()
                        .iter()
                        .filter(|entry| entry.extension() == "png")
                        .map(|entry| (entry.index, entry.name.clone()))
                        .collect();
                    manifest.images.sheets += png_entries.len();
                    if options.decode_images {
                        decode_sheets(
                            &mut archive,
                            &png_entries,
                            options.max_images,
                            &mut manifest.images,
                            &mut manifest.problems,
                        );
                    }
                    manifest.archives.push(ArchiveReport {
                        file: actual,
                        kind: archive.kind().label(),
                        entries: archive.entries().len(),
                        by_extension,
                        total_size,
                    });
                }
                Err(error) => {
                    if let Some(status) = manifest.files.iter_mut().find(|file| file.name == *name) {
                        status.problem = Some(error.to_string());
                    }
                    manifest.problems.push(format!("{actual}: {error}"));
                }
            }
        } else if actual.to_ascii_lowercase().ends_with(".bgm.dat") || actual.to_ascii_lowercase() == "th075bgm.dat" {
            // handled with the music below
        }
    }

    if options.read_music {
        manifest.music = read_music(&root, game, &by_name, &mut manifest.problems);
    }

    manifest
}

/// The size of `name` as an entry of the title's own archive, when the archive holds it.
///
/// Used for `thbgm.fmt`, which the releases ship both loose and inside `<title>.dat`.
fn archive_entry_size(game: Game, directory: &Path, name: &str) -> Option<u64> {
    let path = directory.join(game.archive_name());
    if !path.is_file() {
        return None;
    }
    let archive = Archive::open(&path).ok()?;
    archive.entry(name).map(|entry| entry.size)
}

/// The mismatch, when an archive is not the container this title uses.
fn wrong_container(game: Game, kind: crate::archive::ArchiveKind) -> Option<String> {
    use crate::archive::ArchiveKind;
    let actual = match kind {
        ArchiveKind::V75 => ExpectedKind::V75,
        ArchiveKind::Tha1 { version } => ExpectedKind::Tha1 { version },
    };
    if actual == game.expected_kind() {
        return None;
    }
    Some(format!(
        "this is a {} archive, but {} uses {}; the file belongs to a different game or \
         patch version, so it was not read",
        kind.label(),
        game.title(),
        match game.expected_kind() {
            ExpectedKind::V75 => "a v75 (TH07.5) container".to_string(),
            ExpectedKind::Tha1 { version } => format!("a THA1 v{version} container"),
        }
    ))
}

/// Decode PNG entries from one archive, recording counts and the first failures.
fn decode_sheets(
    archive: &mut Archive,
    sheets: &[(usize, String)],
    limit: usize,
    report: &mut ImageReport,
    problems: &mut Vec<String>,
) {
    for (index, name) in sheets.iter().take(limit) {
        match archive.read_entry(*index).and_then(|bytes| png::decode(&bytes)) {
            Ok(image) => {
                report.decoded += 1;
                report.pixels += u64::from(image.width) * u64::from(image.height);
            }
            Err(error) => {
                if report.failures.len() < 8 {
                    report.failures.push(format!("{name}: {error}"));
                }
                problems.push(format!("{name} could not be decoded: {error}"));
            }
        }
    }
}

/// Read the music table for whichever of the two layouts this title uses.
fn read_music(
    root: &Path,
    game: Game,
    by_name: &BTreeMap<String, (String, u64)>,
    problems: &mut Vec<String>,
) -> Option<MusicReport> {
    match game {
        Game::Th075 => {
            let (name, _) = by_name.get("th075bgm.dat")?.clone();
            let path = root.join(&name);
            match Archive::open(&path) {
                Ok(mut archive) => {
                    let wavs: Vec<(usize, String)> = archive
                        .entries()
                        .iter()
                        .filter(|entry| entry.extension() == "wav" || entry.extension() == "ogg")
                        .map(|entry| (entry.index, entry.name.clone()))
                        .collect();
                    let mut loops = 0usize;
                    let mut seconds = 0f32;
                    let mut names = Vec::new();
                    for (index, entry_name) in &wavs {
                        match archive.read_entry(*index) {
                            Ok(bytes) => match crate::wav::Wav::parse(&bytes) {
                                Ok(wav) => {
                                    if wav.loop_point().is_some() {
                                        loops += 1;
                                    }
                                    let rate = wav.format.sample_rate.max(1);
                                    seconds += wav.frame_count() as f32 / rate as f32;
                                    names.push(entry_name.clone());
                                }
                                Err(error) => problems.push(format!("{entry_name}: {error}")),
                            },
                            Err(error) => problems.push(format!("{entry_name}: {error}")),
                        }
                    }
                    Some(MusicReport {
                        file: name,
                        tracks: wavs.len(),
                        loops,
                        seconds: seconds as u32,
                        names,
                        index_layout: None,
                    })
                }
                Err(error) => {
                    problems.push(format!("{name}: {error}"));
                    None
                }
            }
        }
        Game::Th19 | Game::Th20 => {
            let dat = by_name.get("thbgm.dat")?.0.clone();
            let index = match crate::soundtrack::index_bytes(game, root) {
                Ok(Some(index)) => index,
                Ok(None) => return None,
                Err(error) => {
                    problems.push(format!("{dat}: {error}"));
                    return None;
                }
            };
            match Bgm::open_indexed(root.join(&dat), &index) {
                Ok(bgm) => {
                    let fmt = bgm.fmt();
                    let mut seconds = 0f32;
                    let mut loops = 0;
                    for track in &fmt.tracks {
                        let rate = track.format.sample_rate.max(1);
                        seconds += track.total_bytes() as f32
                            / (track.format.frame_bytes().max(1) as f32 * rate as f32);
                        if track.loop_frames() > 0 {
                            loops += 1;
                        }
                    }
                    Some(MusicReport {
                        file: dat,
                        tracks: fmt.tracks.len(),
                        loops,
                        seconds: seconds as u32,
                        names: fmt.tracks.iter().map(|track| track.name.clone()).collect(),
                        index_layout: Some(format!(
                            "{} (table start {})",
                            fmt.layout.describe(),
                            fmt.table_start
                        )),
                    })
                }
                Err(error) => {
                    problems.push(format!("{dat} with the thbgm.fmt index: {error}"));
                    None
                }
            }
        }
    }
}

impl Manifest {
    /// A short, human-readable summary: what is present, what decoded, what is missing.
    pub fn to_text(&self) -> String {
        let mut out = String::new();
        out.push_str(&format!("{}\n", self.game.title()));
        out.push_str(&format!("directory: {}\n", self.root.display()));
        out.push_str("\nfiles:\n");
        for file in &self.files {
            let state = match (file.size, &file.problem) {
                (_, Some(problem)) => format!("unusable ({problem})"),
                (Some(size), None) => format!("{size} bytes"),
                (None, None) => "missing".to_string(),
            };
            out.push_str(&format!("  [{:8}] {:16} {}\n", file.role, file.name, state));
        }
        if !self.archives.is_empty() {
            out.push_str("\narchives:\n");
            for archive in &self.archives {
                out.push_str(&format!(
                    "  {} — {}, {} entries, {} bytes uncompressed\n",
                    archive.file, archive.kind, archive.entries, archive.total_size
                ));
                let mut kinds: Vec<(&String, &usize)> = archive.by_extension.iter().collect();
                kinds.sort_by(|a, b| b.1.cmp(a.1).then(a.0.cmp(b.0)));
                let listed: Vec<String> = kinds
                    .iter()
                    .take(12)
                    .map(|(extension, count)| {
                        format!("{} x{}", if extension.is_empty() { "(none)" } else { extension }, count)
                    })
                    .collect();
                out.push_str(&format!("      {}\n", listed.join(", ")));
            }
        }
        out.push_str(&format!(
            "\nimages: {} sheets, {} decoded, {} pixels\n",
            self.images.sheets, self.images.decoded, self.images.pixels
        ));
        for failure in &self.images.failures {
            out.push_str(&format!("  failed: {failure}\n"));
        }
        match &self.music {
            Some(music) => {
                out.push_str(&format!(
                    "\nmusic: {} — {} tracks, {} with loop points, {}s\n",
                    music.file, music.tracks, music.loops, music.seconds
                ));
                if !music.names.is_empty() {
                    out.push_str(&format!("  {}\n", music.names.join(" ")));
                }
            }
            None => out.push_str("\nmusic: none imported\n"),
        }
        if self.problems.is_empty() {
            out.push_str("\nno problems found\n");
        } else {
            out.push_str("\nproblems:\n");
            for problem in &self.problems {
                out.push_str(&format!("  - {problem}\n"));
            }
        }
        out
    }

    /// True when every required file is present and usable.
    /// True when every file this title needs — its archive **and** its music — is present
    /// and readable.
    ///
    /// This is the *strict* answer, for diagnostics and for the probe: a report should say
    /// that a soundtrack is missing. It is deliberately not what an engine gates on; see
    /// [`Manifest::is_playable`].
    pub fn is_complete(&self) -> bool {
        self.is_playable()
            && self
                .game
                .music()
                .iter()
                .all(|name| self.files.iter().any(|file| file.name == *name && file.ok()))
    }

    /// True when the game itself can start: its own archive is present and readable.
    ///
    /// Music is **not** part of this. The launcher's Play button appears as soon as the
    /// archive is imported — `GameRegistry` asks a title's import rules, not the soundtrack —
    /// so an engine that also insisted on `thbgm.dat` turned a working import into a title
    /// that would not launch. Missing music is reported (in the log, in the manifest and in
    /// the diagnostic report) and the engine runs without it rather than refusing to start:
    /// nothing is substituted, nothing is invented, and the gap is stated where the player
    /// and a bug report can see it.
    pub fn is_playable(&self) -> bool {
        self.game
            .required()
            .iter()
            .all(|name| self.files.iter().any(|file| file.name == *name && file.ok()))
    }
}

/// The best-effort entry point for callers that only have a directory: guess the title
/// from the directory name.
pub fn scan_dir(root: impl AsRef<Path>) -> Result<Vec<Manifest>> {
    let root = root.as_ref();
    let mut manifests = Vec::new();
    for game in Game::all() {
        let directory = root.join(game.id());
        if directory.is_dir() {
            manifests.push(scan(root, *game, ScanOptions::default()));
        }
    }
    if manifests.is_empty() {
        return Err(DataError::Io(format!(
            "{}: no th075, th19 or th20 directory in it",
            root.display()
        )));
    }
    Ok(manifests)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::archive::tests_fixtures::{th075_archive, th19_archive, write_file};
    use std::fs;

    fn scratch(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("tha-data-manifest-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn a_missing_import_is_reported_as_instructions_not_as_a_crash() {
        let root = scratch("missing");
        let manifest = scan(&root, Game::Th20, ScanOptions::inventory_only());
        assert!(!manifest.is_complete());
        assert!(manifest
            .problems
            .iter()
            .any(|problem| problem.contains("th20.dat is missing")));
        let text = manifest.to_text();
        assert!(text.contains("Touhou 20"), "{text}");
        assert!(text.contains("missing"), "{text}");
    }

    #[test]
    fn an_imported_th19_directory_lists_its_archive_and_music() {
        let root = scratch("th19");
        let games = root.join("th19");
        fs::create_dir_all(&games).unwrap();
        let archive = th19_archive(&[
            ("th19_01.png", &small_png(2, 2)),
            ("face_01.anm", b"animation"),
        ]);
        write_file(&games.join("th19.dat"), &archive);
        let (dat, fmt) = crate::bgm::tests::pair();
        write_file(&games.join("thbgm.dat"), &dat);
        write_file(&games.join("thbgm.fmt"), &fmt);

        let manifest = scan(&root, Game::Th19, ScanOptions::default());
        assert!(manifest.is_complete(), "{:?}", manifest.problems);
        assert_eq!(manifest.archives.len(), 1);
        assert_eq!(manifest.archives[0].kind, "THA1 v19");
        assert_eq!(manifest.archives[0].by_extension.get("png"), Some(&1));
        assert_eq!(manifest.images.sheets, 1);
        assert_eq!(manifest.images.decoded, 1, "{:?}", manifest.images.failures);
        assert_eq!(manifest.images.pixels, 4);
        let music = manifest.music.clone().expect("music was imported");
        assert_eq!(music.tracks, 2);
        assert_eq!(music.loops, 2);
        assert_eq!(music.names, vec!["th19_01".to_string(), "th19_02".to_string()]);
        let text = manifest.to_text();
        assert!(text.contains("THA1 v19"), "{text}");
    }

    #[test]
    fn an_empty_required_file_is_reported_as_unusable() {
        let root = scratch("empty");
        let games = root.join("th20");
        fs::create_dir_all(&games).unwrap();
        write_file(&games.join("th20.dat"), &[]);
        let manifest = scan(&root, Game::Th20, ScanOptions::inventory_only());
        assert!(!manifest.is_complete());
        assert!(manifest.problems.iter().any(|problem| problem.contains("empty")));
    }

    #[test]
    fn a_th075_directory_reads_its_own_container_and_wav_music() {
        let root = scratch("th075");
        let games = root.join("th075");
        fs::create_dir_all(&games).unwrap();
        let wav = crate::wav::tests::build(2, 44_100, 16, &[0i16; 400], Some((128, 199)));
        let game = th075_archive(&[("TH075\\DATA\\FACE.TEX", b"texture")]);
        let bgm = th075_archive(&[("TH075\\BGM\\BGM1.WAV", &wav)]);
        write_file(&games.join("th075.dat"), &game);
        write_file(&games.join("th075bgm.dat"), &bgm);

        let manifest = scan(&root, Game::Th075, ScanOptions::default());
        assert!(manifest.is_complete(), "{:?}", manifest.problems);
        assert_eq!(manifest.archives[0].kind, "v75 (TH07.5)");
        let music = manifest.music.clone().expect("music was imported");
        assert_eq!(music.tracks, 1);
        assert_eq!(music.loops, 1, "the WAV's smpl chunk must be seen");
    }

    #[test]
    fn an_index_inside_the_archive_makes_the_import_complete() {
        // What the TH20 import on the device looked like: thbgm.dat present, no loose
        // thbgm.fmt, and a thbgm.fmt entry inside th20.dat. Calling that "thbgm.fmt is
        // missing" told the player to import files that were already there.
        let root = scratch("index-in-archive");
        let games = root.join("th20");
        fs::create_dir_all(&games).unwrap();
        let (dat, fmt) = crate::bgm::tests::pair();
        write_file(&games.join("thbgm.dat"), &dat);
        write_file(
            &games.join("th20.dat"),
            &th19_archive(&[("thbgm.fmt", &fmt), ("st01enm.anm", b"not read by the scan")]),
        );

        let manifest = scan(&root, Game::Th20, ScanOptions::default());
        let status = manifest
            .files
            .iter()
            .find(|file| file.name == "thbgm.fmt")
            .expect("thbgm.fmt is in the expected list");
        assert_eq!(status.location, Location::Archive);
        assert_eq!(status.size, Some(fmt.len() as u64));
        assert!(status.ok());
        assert!(
            !manifest
                .problems
                .iter()
                .any(|problem| problem.contains("thbgm.fmt")),
            "{:?}",
            manifest.problems
        );
        assert!(manifest.is_complete(), "the soundtrack is there, in the archive");
        let music = manifest.music.expect("the index was read");
        assert_eq!(music.tracks, 2);
        assert_eq!(music.names, vec!["th19_01".to_string(), "th19_02".to_string()]);
    }

    #[test]
    fn files_are_found_regardless_of_the_case_the_import_landed_with() {
        let root = scratch("case");
        let games = root.join("th20");
        fs::create_dir_all(&games).unwrap();
        write_file(&games.join("TH20.DAT"), &th19_archive(&[("a.png", &small_png(1, 1))]));
        let manifest = scan(&root, Game::Th20, ScanOptions::inventory_only());
        // The container is a v19 fixture, so it is read as one; what matters here is that
        // the uppercase name was found at all.
        let status = manifest
            .files
            .iter()
            .find(|file| file.name == "th20.dat")
            .expect("th20.dat is in the expected list");
        assert!(status.size.unwrap_or(0) > 0, "the uppercase file was not found");
        assert!(
            !manifest.problems.iter().any(|problem| problem.contains("th20.dat")),
            "{:?}",
            manifest.problems
        );
        // Music is part of a complete import now, and this tree has none.
        assert!(!manifest.is_complete());
    }

    #[test]
    fn a_container_from_another_game_is_refused_by_name() {
        let root = scratch("wrong-container");
        let games = root.join("th20");
        fs::create_dir_all(&games).unwrap();
        // A TH07.5 table in `th20.dat`. It parses as a v75 container, which is exactly why
        // the title has to be checked too: plausible entries are not the right entries.
        write_file(&games.join("th20.dat"), &th075_archive(&[("TH075\\DATA\\FACE.TEX", b"x")]));

        let manifest = scan(&root, Game::Th20, ScanOptions::inventory_only());
        assert!(manifest.archives.is_empty(), "a foreign container must not be listed");
        assert!(
            manifest
                .problems
                .iter()
                .any(|problem| problem.contains("different game or patch version")),
            "{:?}",
            manifest.problems
        );
        let status = manifest
            .files
            .iter()
            .find(|file| file.name == "th20.dat")
            .expect("th20.dat is in the list");
        assert!(!status.ok(), "the file is present but unusable");
        assert!(!manifest.is_complete());
    }

    #[test]
    fn music_alone_does_not_stop_a_title_from_being_playable() {
        let root = scratch("music-missing");
        let games = root.join("th19");
        fs::create_dir_all(&games).unwrap();
        write_file(&games.join("th19.dat"), &th19_archive(&[("a.png", &small_png(1, 1))]));

        let manifest = scan(&root, Game::Th19, ScanOptions::inventory_only());
        // The archive is there, so the launcher offers Play and the engine may start...
        assert!(manifest.is_playable(), "{:?}", manifest.problems);
        // ...but it is not *complete*: the soundtrack is missing and the report says so.
        assert!(!manifest.is_complete());
        assert!(
            manifest.problems.iter().any(|problem| problem.contains("thbgm.dat")),
            "{:?}",
            manifest.problems
        );
    }

    #[test]
    fn an_empty_archive_still_blocks_play() {
        let root = scratch("no-archive");
        fs::create_dir_all(root.join("th19")).unwrap();
        let manifest = scan(&root, Game::Th19, ScanOptions::inventory_only());
        assert!(!manifest.is_playable());
        assert!(!manifest.is_complete());
    }

    #[test]
    fn scanning_a_root_with_no_game_directories_says_so() {
        let root = scratch("empty-root");
        assert!(matches!(scan_dir(&root), Err(DataError::Io(message)) if message.contains("no th075")));
    }

    /// A tiny valid PNG, built with the crate's own stored-block writer.
    fn small_png(width: u32, height: u32) -> Vec<u8> {
        png::tests::fixture_rgba(width, height)
    }
}
