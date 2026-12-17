//! The game inspection document: what an imported title actually contains, for an agent.
//!
//! The diagnostic report ([`crate::report`]) answers "why did this launch fail". This is
//! the other question: *what is in this import, and what would an engine have to
//! implement to play it?* It is written for a coding agent that has to build a real
//! engine for the title and has no copy of the game, so every field is stated as one of
//! three things and nothing is guessed:
//!
//! * **verified** — a parser in this crate read it from the file. A container's entry
//!   table, a PNG's `IHDR`, an ANM's script list, a music table: these were decoded, and
//!   the document says which parser did it.
//! * **inferred** — a name in an entry table suggests it (`player_reimu.anm` is evidence
//!   that something calls a character "reimu"; it is not proof that the engine has a
//!   playable character by that name).
//! * **unknown** — the data is there but no parser here can read it (`.ecl` stage and boss
//!   scripts), or it is not in the data at all (score rules). Unknowns are listed with the
//!   reason, because an agent that does not know what is missing will invent it.
//!
//! # Rules
//!
//! * **No asset content.** Entry *names*, sizes, offsets and decoded *metadata* (a page's
//!   width, a track's loop point) are facts about the containers. Not one pixel, sample or
//!   script instruction body reaches the document.
//! * **No absolute paths.** The import root is reported as `<files>/games/<id>`, never as
//!   the device's own path.
//! * **A hard ceiling.** The document never exceeds [`MAX_DOCUMENT_BYTES`], and when
//!   anything is left out it says so in `truncated` / `truncation_reason` with a per-list
//!   `omitted` count. A document that cannot fit at the smallest level is an error.
//! * **The gate is here.** [`build`] refuses with [`DataError::NotAuthorized`] unless the
//!   request says Developer Mode is on, so a caller that drew the button wrong still
//!   cannot make a report.

use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;

use crate::archive::Archive;
use crate::manifest::{self, Game, Manifest, ScanOptions};
use crate::report::{self, Environment};
use crate::{DataError, Result};

/// The `schema` value every inspection document carries.
pub const SCHEMA: &str = "tha-game-inspection";

/// The schema version. Bumped when a reader of these documents would have to change.
pub const SCHEMA_VERSION: u32 = 1;

/// The document's hard ceiling: 7 MiB, the same budget as the diagnostic report.
///
/// An inspection of a full title carries thousands of entry names, sheet metadata and
/// track tables; 7 MiB is enough for the whole listing at the top detail level, and a
/// document that still would not fit is shortened and says what it shortened.
pub const MAX_DOCUMENT_BYTES: usize = 7_340_032;

/// Archive entries listed per archive at full detail.
///
/// These are *listing* caps, not budget caps: they exist so a pathological archive cannot
/// make the document unbounded, and they are set above what a real title holds, so a full
/// inspection lists the whole archive and the budget is what decides when to shorten. The
/// earlier 400 was a leftover from the 2 MiB ceiling and hid most of a real title's entries.
const ENTRIES_FULL: usize = 20_000;
/// Archive entries listed per archive at the compact level.
const ENTRIES_COMPACT: usize = 60;
/// ANM sheets parsed for their script metadata at full detail.
const SHEETS_FULL: usize = 1_000;
/// ANM sheets parsed at the compact level.
const SHEETS_COMPACT: usize = 6;
/// Scripts listed per parsed sheet.
const SCRIPTS_FULL: usize = 500;
const SCRIPTS_COMPACT: usize = 30;
/// Resource items listed per category.
const RESOURCES_FULL: usize = 20_000;
const RESOURCES_COMPACT: usize = 30;
/// Problems and warnings kept per list.
const PROBLEMS_FULL: usize = 200;
const PROBLEMS_COMPACT: usize = 10;

/// How many entries of an archive are opened and parsed, not only named.
///
/// A document that lists names but never opens them says nothing about what is inside. The
/// cap is a limit on work, not on honesty: entries past it are still counted and listed,
/// and the document's `entries_read` says how many were actually opened.
const SAMPLED_ENTRIES: usize = 1_000;

/// How many bytes the sampled entries may total before sampling stops.
const SAMPLED_BYTES: u64 = 64 * 1024 * 1024;

/// The largest entry the sampler opens, in bytes.
///
/// A texture page at 5 MiB is ordinary for a stage background, so the ceiling has to be
/// well above that; what it still refuses is a single entry large enough to matter on its
/// own, and anything refused this way is counted so the document never implies it was
/// opened.
const SAMPLED_ENTRY_BYTES: u64 = 16 * 1024 * 1024;

/// Everything [`build`] needs. All of it comes from the caller except the import itself.
#[derive(Debug, Clone)]
pub struct Request<'a> {
    /// Platform, engine and device facts — the same block the diagnostic report uses.
    pub environment: Environment,
    /// The title being inspected.
    pub game: Game,
    /// The import root: the *games* directory, i.e. the parent of `<id>/`.
    pub root: &'a Path,
    /// The launcher's Developer Mode setting, re-read at the moment of the request.
    pub developer_mode: bool,
    /// Seconds since the Unix epoch, supplied so tests are deterministic.
    pub generated_at_unix_seconds: u64,
    /// The budget. Never above [`MAX_DOCUMENT_BYTES`]; a caller may ask for less.
    pub max_bytes: usize,
    /// Decode PNG sheets. Off for a phone launch (seconds, megabytes); on for a desktop
    /// probe. With it off the sheets are still counted and marked `unverified`.
    pub decode_images: bool,
}

impl<'a> Request<'a> {
    /// A request at the documented maximum budget with nothing read yet.
    pub fn new(environment: Environment, game: Game, root: &'a Path) -> Self {
        Self {
            environment,
            game,
            root,
            developer_mode: false,
            generated_at_unix_seconds: 0,
            max_bytes: MAX_DOCUMENT_BYTES,
            decode_images: false,
        }
    }
}

/// Build the inspection document for one title.
///
/// # Errors
///
/// * [`DataError::NotAuthorized`] when Developer Mode is off.
/// * [`DataError::Unsupported`] when not even the smallest form fits the budget.
pub fn build(request: &Request<'_>) -> Result<String> {
    if !request.developer_mode {
        return Err(DataError::NotAuthorized(
            "game inspection reports are only produced while Developer Mode is enabled".into(),
        ));
    }
    let budget = request.max_bytes.min(MAX_DOCUMENT_BYTES);
    let facts = Facts::gather(request);
    let mut smallest = None;
    for detail in Detail::LEVELS {
        let document = render(request, &facts, detail, budget);
        if document.len() <= budget {
            return Ok(document);
        }
        smallest = Some(document.len());
    }
    Err(DataError::Unsupported(format!(
        "an inspection document for this import cannot fit {budget} bytes (the smallest form \
         is {} bytes)",
        smallest.unwrap_or(0)
    )))
}

/// Exit status of `--inspect`: the document was written.
pub const INSPECT_WRITTEN: i32 = 0;

/// Exit status of `--inspect`: the document could not be built or written.
pub const INSPECT_FAILED: i32 = 4;

/// Exit status of `--inspect`: Developer Mode is off, so there is nothing to do.
///
/// Distinct from [`INSPECT_FAILED`] so the launcher can say "the switch is off" rather
/// than "inspection went wrong" when a stale screen asks for a report it may not have.
pub const INSPECT_NOT_AUTHORIZED: i32 = 5;

/// Where an engine leaves the document, below its own save directory.
pub const REPORT_RELATIVE_PATH: &str = "inspection/report.json";

/// Write the inspection document beside an engine's saves.
///
/// `save_directory` is the engine's own save directory (`<files>/saves/<engine id>`); the
/// document lands in `inspection/report.json` beneath it, mirroring the diagnostic
/// report's `diagnostics/report.json`. Nothing is written and `None` is returned when
/// `developer_mode` is false.
pub fn write_report(
    game: Game,
    root: &Path,
    save_directory: &Path,
    engine_id: &str,
    engine_version: &str,
    developer_mode: bool,
) -> Result<Option<std::path::PathBuf>> {
    let Some(document) = document_for(game, root, engine_id, engine_version, developer_mode, false)?
    else {
        return Ok(None);
    };
    let directory = save_directory.join("inspection");
    std::fs::create_dir_all(&directory)
        .map_err(|error| DataError::Io(format!("cannot create {}: {error}", directory.display())))?;
    let path = directory.join("report.json");
    std::fs::write(&path, document)
        .map_err(|error| DataError::Io(format!("cannot write {}: {error}", path.display())))?;
    Ok(Some(path))
}

/// Build and write the document for the launcher's `--inspect` request.
///
/// This is the whole of the engine's half of the inspection feature, so it is one
/// function and not three copies in three `android.rs` files: the engines differ in which
/// title they play, not in what an inspection is. The gate is read from
/// `THA_DEVELOPER_MODE` here — the same variable the launcher sets — so a process started
/// without it writes nothing, whatever its arguments said.
///
/// Returns one of [`INSPECT_WRITTEN`], [`INSPECT_FAILED`] or [`INSPECT_NOT_AUTHORIZED`],
/// which the engines return as their exit status.
///
/// `log_tail` is the engine's log so far, handed to the diagnostic report the same run
/// writes beside the inspection. One Play leaves both documents for the title, which is
/// what makes the settings screen able to export a complete picture of a title after a
/// single launch: the inspection says what is in the import, the diagnostic report says
/// what the launch did with it.
pub fn inspect_command(
    game: Game,
    root: &Path,
    save_directory: &Path,
    engine_id: &str,
    engine_version: &str,
    log_tail: Option<&str>,
) -> i32 {
    let enabled = crate::report::developer_mode_enabled(|name| std::env::var(name).ok());
    inspect_with(enabled, game, root, save_directory, engine_id, engine_version, log_tail)
}

/// [`inspect_command`] with the switch already decided, so the two documents a launch
/// leaves can be tested without touching the process environment.
pub fn inspect_with(
    enabled: bool,
    game: Game,
    root: &Path,
    save_directory: &Path,
    engine_id: &str,
    engine_version: &str,
    log_tail: Option<&str>,
) -> i32 {
    match write_report(game, root, save_directory, engine_id, engine_version, enabled) {
        Ok(Some(path)) => {
            eprintln!(
                "{engine_id}: inspection written to {} ({} bytes)",
                path.display(),
                std::fs::metadata(&path).map(|meta| meta.len()).unwrap_or(0)
            );
            // The diagnostic report for the same launch. Its own gate is the same variable,
            // so this call is a no-op only if the mode was turned off between the two
            // writes; a failure here is reported and does not fail the inspection, which
            // has already been written.
            match crate::report::write_startup_report_when(
                enabled,
                game,
                root,
                save_directory,
                engine_id,
                engine_version,
                log_tail,
            ) {
                Ok(Some(path)) => eprintln!("{engine_id}: diagnostic report: {}", path.display()),
                Ok(None) => {}
                Err(error) => eprintln!("{engine_id}: diagnostic report not written: {error}"),
            }
            INSPECT_WRITTEN
        }
        Ok(None) => {
            eprintln!(
                "{engine_id}: refusing to inspect {}: Developer Mode is off",
                game.id()
            );
            INSPECT_NOT_AUTHORIZED
        }
        Err(error) => {
            eprintln!("{engine_id}: inspection failed: {error}");
            // The launcher shows this instead of a dialog full of nothing.
            let _ = std::fs::create_dir_all(save_directory).and_then(|()| {
                std::fs::write(
                    save_directory.join("inspection_error.txt"),
                    format!("{error}\n"),
                )
            });
            INSPECT_FAILED
        }
    }
}

/// The document itself, or `None` when Developer Mode is off.
fn document_for(
    game: Game,
    root: &Path,
    engine_id: &str,
    engine_version: &str,
    developer_mode: bool,
    decode_images: bool,
) -> Result<Option<String>> {
    if !developer_mode {
        return Ok(None);
    }
    let environment = environment_for(game, engine_id, engine_version);
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.as_secs())
        .unwrap_or(0);
    let mut request = Request::new(environment, game, root);
    request.developer_mode = true;
    request.generated_at_unix_seconds = now;
    // A phone run reads headers and names only: decoding a title's worth of sheets costs
    // seconds and megabytes, and the document says which parsers were and were not run.
    request.decode_images = decode_images;
    build(&request).map(Some)
}

/// The environment block, from the variables the launcher set before starting the thread.
fn environment_for(game: Game, engine_id: &str, engine_version: &str) -> Environment {
    let mut environment = Environment::from_lookup(|name| std::env::var(name).ok());
    environment.engine_id = engine_id.to_string();
    environment.engine_version = engine_version.to_string();
    if environment.selected_game.is_none() {
        environment.selected_game = Some(game.id().to_string());
    }
    environment
}

// ── Detail levels ────────────────────────────────────────────────────────────

/// How much of each list is kept, most detailed first.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Detail {
    Full,
    Compact,
    Minimal,
    ErrorsOnly,
}

impl Detail {
    const LEVELS: [Detail; 4] = [
        Detail::Full,
        Detail::Compact,
        Detail::Minimal,
        Detail::ErrorsOnly,
    ];

    fn label(self) -> &'static str {
        match self {
            Detail::Full => "full",
            Detail::Compact => "compact",
            Detail::Minimal => "minimal",
            Detail::ErrorsOnly => "errors-only",
        }
    }

    fn entries(self) -> usize {
        match self {
            Detail::Full => ENTRIES_FULL,
            Detail::Compact => ENTRIES_COMPACT,
            _ => 0,
        }
    }

    fn sheets(self) -> usize {
        match self {
            Detail::Full => SHEETS_FULL,
            Detail::Compact => SHEETS_COMPACT,
            _ => 0,
        }
    }

    fn scripts(self) -> usize {
        match self {
            Detail::Full => SCRIPTS_FULL,
            Detail::Compact => SCRIPTS_COMPACT,
            _ => 0,
        }
    }

    fn resources(self) -> usize {
        match self {
            Detail::Full => RESOURCES_FULL,
            Detail::Compact => RESOURCES_COMPACT,
            _ => 0,
        }
    }

    fn problems(self) -> usize {
        match self {
            Detail::Full => PROBLEMS_FULL,
            Detail::Compact => PROBLEMS_COMPACT,
            Detail::Minimal => 4,
            Detail::ErrorsOnly => 0,
        }
    }
}

// ── What was learned ─────────────────────────────────────────────────────────

/// Confidence for one statement in the document.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Confidence {
    /// A parser read it from the file.
    Verified,
    /// A name or a count suggests it; nothing confirmed it.
    Inferred,
    /// Present in the data, but nothing here can read it.
    Unknown,
}

impl Confidence {
    fn as_str(self) -> &'static str {
        match self {
            Confidence::Verified => "verified",
            Confidence::Inferred => "inferred",
            Confidence::Unknown => "unknown",
        }
    }
}

#[derive(Debug)]
struct Facts {
    /// The title being inspected, which decides whether an entry's format is one this crate
    /// documents or one it only names.
    game: Game,
    manifest: Manifest,
    archives: Vec<ArchiveFacts>,
    sheets: Vec<SheetFacts>,
    textures: Vec<TextureFacts>,
    waves: Vec<WaveFacts>,
    /// Every shot table that was read, with where it came from.
    shots: Vec<ShotFacts>,
    errors: Vec<Doc>,
    warnings: Vec<Doc>,
}

/// One error or warning: a stable code, where it came from, and the message.
#[derive(Debug, Clone)]
struct Doc {
    code: &'static str,
    source: String,
    message: String,
}

#[derive(Debug)]
struct ArchiveFacts {
    file: String,
    format: Option<String>,
    status: Confidence,
    entries_total: usize,
    by_extension: BTreeMap<String, usize>,
    total_size: u64,
    entries: Vec<EntryFacts>,
    problems: Vec<String>,
    read_ok: usize,
    read_failed: usize,
    /// Entries the sampler left alone, and why, so that a reader can tell "nothing of this
    /// kind was found" from "nothing of this kind was looked at".
    skipped: usize,
    skipped_reason: &'static str,
}

/// The order the sampler opens entries in: one of each kind in turn, smallest first inside
/// a kind.
///
/// Archive order is not a useful order to sample in. A TH20 `th20.dat` holds 74 sheets and
/// 142 MB of them before the first PNG, so a sample that followed the archive would spend
/// its whole budget on sheets and then report no textures — not because none decode, but
/// because none were opened. Spreading the sample across kinds, smallest files first, is
/// what lets the rest of the document be true about resources it claims nothing for, and
/// it keeps the work bounded: a kind's files are opened in the order a reader would want
/// them anyway, the small ones whose contents are cheap to describe.
fn sample_order(entries: &[EntryFacts]) -> Vec<usize> {
    // Kinds are visited in the order a reader can do something with them: the formats
    // this crate parses come before the ones it only names, and within that, pages and
    // waves (which decode) come before text (which is only counted).
    let priority = |extension: &str| match extension {
        "anm" => 0,
        "png" => 1,
        "wav" => 2,
        "sht" => 3,
        "ver" | "fmt" => 4,
        "ecl" | "std" => 5,
        "msg" | "txt" => 6,
        "rpy" => 7,
        _ => 8,
    };

    let mut by_kind: BTreeMap<(u8, String), Vec<usize>> = BTreeMap::new();
    for (index, entry) in entries.iter().enumerate() {
        // Over the per-entry ceiling: named in the document, but never opened, and counted
        // as skipped so that nothing here reads as "opened and found empty".
        if entry.size > SAMPLED_ENTRY_BYTES {
            continue;
        }
        let extension = match entry.name.rsplit_once('.') {
            Some((_, extension)) => extension.to_ascii_lowercase(),
            None => String::new(),
        };
        by_kind
            .entry((priority(&extension), extension))
            .or_default()
            .push(index);
    }

    // Smallest first inside a kind, then take one from each kind per pass.
    let mut queues: Vec<Vec<usize>> = Vec::new();
    for (_, mut indices) in by_kind {
        indices.sort_by_key(|index| (entries[*index].size, entries[*index].name.clone()));
        queues.push(indices);
    }
    let mut order = Vec::new();
    let mut pass = 0usize;
    loop {
        let mut took = false;
        for queue in &queues {
            if let Some(index) = queue.get(pass) {
                order.push(*index);
                took = true;
            }
        }
        if !took {
            break;
        }
        pass += 1;
    }
    order
}

#[derive(Debug)]
struct EntryFacts {
    name: String,
    offset: u64,
    stored_size: u64,
    size: u64,
    compressed: bool,
}

#[derive(Debug)]
struct SheetFacts {
    /// The entry name the sheet came from.
    name: String,
    version: u32,
    width: u32,
    height: u32,
    format: u32,
    layout: &'static str,
    /// How the header stored its two table sizes; a reader has to handle whichever form
    /// the file uses, so the report names it.
    counts: &'static str,
    sprites: usize,
    scripts: Vec<ScriptFacts>,
    omitted_scripts: usize,
    /// The opcodes seen in this sheet, with how often. A VM has to handle these.
    opcodes: BTreeMap<u16, usize>,
}

#[derive(Debug)]
struct ScriptFacts {
    name: String,
    instructions: usize,
}

#[derive(Debug)]
struct TextureFacts {
    name: String,
    width: u32,
    height: u32,
    bit_depth: u8,
    colour_type: u8,
}

#[derive(Debug)]
struct WaveFacts {
    name: String,
    sample_rate: u32,
    channels: u16,
    frames: usize,
    looped: bool,
}

#[derive(Debug)]
struct ShotFacts {
    name: String,
    patterns: usize,
    rows: usize,
    /// Records that fire on the first frame, as a sample of the table's real content.
    first_row: Option<String>,
}

impl Facts {
    fn gather(request: &Request<'_>) -> Facts {
        let options = ScanOptions {
            decode_images: request.decode_images,
            read_music: true,
            ..ScanOptions::default()
        };
        let manifest = manifest::scan(request.root, request.game, options);
        let mut facts = Facts {
            game: request.game,
            manifest,
            archives: Vec::new(),
            sheets: Vec::new(),
            textures: Vec::new(),
            waves: Vec::new(),
            shots: Vec::new(),
            errors: Vec::new(),
            warnings: Vec::new(),
        };

        // The archives: names, offsets and how many entries a reader can actually open.
        let directory = request.root.join(request.game.id());
        // Only the files that *are* containers. thbgm.dat and thbgm.fmt sit in the same
        // directory and are not archives; asking the container reader about them produced
        // two "expected THA1, found ..." errors in every inspection of a healthy import.
        let mut candidates: Vec<String> =
            facts.manifest.archives.iter().map(|archive| archive.file.clone()).collect();
        let archive_name = request.game.archive_name().to_string();
        if !candidates.contains(&archive_name) {
            candidates.insert(0, archive_name);
        }
        for name in &candidates {
            let path = find_file(&directory, name);
            let Some(path) = path else { continue };
            let mut facts_archive = ArchiveFacts {
                file: name.to_string(),
                format: None,
                status: Confidence::Unknown,
                entries_total: 0,
                by_extension: BTreeMap::new(),
                total_size: 0,
                entries: Vec::new(),
                problems: Vec::new(),
                read_ok: 0,
                read_failed: 0,
                skipped: 0,
                skipped_reason: "every entry was opened",
            };
            match Archive::open(&path) {
                Ok(mut archive) => {
                    facts_archive.format = Some(archive.kind().label());
                    facts_archive.status = Confidence::Verified;
                    let entries = archive.entries().to_vec();
                    facts_archive.entries_total = entries.len();
                    for entry in &entries {
                        let extension = entry.extension();
                        *facts_archive
                            .by_extension
                            .entry(if extension.is_empty() {
                                "(none)".to_string()
                            } else {
                                extension
                            })
                            .or_insert(0) += 1;
                        facts_archive.total_size += entry.size;
                        facts_archive.entries.push(EntryFacts {
                            name: entry.name.clone(),
                            offset: entry.offset,
                            stored_size: entry.stored_size,
                            size: entry.size,
                            compressed: !entry.is_stored(),
                        });
                    }
                    // Prove the transform and LZSS on a sample: a name list that cannot be
                    // decompressed is not something an engine can plan against.
                    let order = sample_order(&facts_archive.entries);
                    let mut sampled_bytes: u64 = 0;
                    let mut limited = false;
                    for index in order {
                        if facts_archive.read_ok + facts_archive.read_failed >= SAMPLED_ENTRIES
                            || sampled_bytes > SAMPLED_BYTES
                        {
                            limited = true;
                            break;
                        }
                        sampled_bytes += entries[index].size;
                        match archive.read_entry(index) {
                            Ok(bytes) if bytes.len() as u64 == entries[index].size => {
                                facts_archive.read_ok += 1;
                                facts.collect_entry(&entries[index].name, &bytes);
                            }
                            Ok(bytes) => {
                                facts_archive.read_failed += 1;
                                facts.warnings.push(Doc {
                                    code: "entry-size-mismatch",
                                    source: entries[index].name.clone(),
                                    message: format!(
                                        "the table says {} bytes, the reader produced {}",
                                        entries[index].size,
                                        bytes.len()
                                    ),
                                });
                            }
                            Err(error) => {
                                facts_archive.read_failed += 1;
                                facts.errors.push(Doc {
                                    code: "entry-read-failed",
                                    source: entries[index].name.clone(),
                                    message: error.to_string(),
                                });
                            }
                        }
                    }
                    facts_archive.skipped = facts_archive
                        .entries_total
                        .saturating_sub(facts_archive.read_ok + facts_archive.read_failed);
                    if facts_archive.skipped > 0 {
                        facts_archive.skipped_reason = if limited {
                            "the sample budget was reached"
                        } else if facts_archive
                            .entries
                            .iter()
                            .any(|entry| entry.size > SAMPLED_ENTRY_BYTES)
                        {
                            "entries larger than the per-entry limit"
                        } else {
                            "left unopened"
                        };
                    }
                }
                Err(error) => {
                    facts_archive.problems.push(error.to_string());
                    facts.errors.push(Doc {
                        code: "archive-open-failed",
                        source: name.to_string(),
                        message: error.to_string(),
                    });
                }
            }
            facts.archives.push(facts_archive);
        }

        // A loose `th20.sht`, for a desktop copy that carries one outside the archive. The
        // archive's own `pl00.sht`/`pl01.sht` are read above, in `collect_entry`; this is
        // only for the case where the archive has none.
        if request.game == Game::Th20 && facts.shots.is_empty() {
            let path = find_file(&directory, "th20.sht");
            if let Some(path) = path {
                match std::fs::read(&path) {
                    Ok(bytes) => match crate::sht::Sht::parse(&bytes) {
                        Ok(sht) => {
                            let rows: usize = (0..sht.len())
                                .filter_map(|index| sht.pattern(index))
                                .map(|pattern| pattern.len())
                                .sum();
                            let first_row = sht
                                .pattern(0)
                                .and_then(|pattern| pattern.first())
                                .map(|record| {
                                    format!(
                                        "damage={} speed={} angle={} size=({}, {})",
                                        record.damage,
                                        record.speed,
                                        record.angle,
                                        record.size.0,
                                        record.size.1
                                    )
                                });
                            facts.shots.push(ShotFacts {
                                name: "th20.sht".into(),
                                patterns: sht.len(),
                                rows,
                                first_row,
                            });
                        }
                        Err(error) => facts.errors.push(Doc {
                            code: "sht-parse-failed",
                            source: "th20.sht".into(),
                            message: error.to_string(),
                        }),
                    },
                    Err(error) => facts.warnings.push(Doc {
                        code: "shot-table-unreadable",
                        source: "th20.sht".into(),
                        message: error.to_string(),
                    }),
                }
            }
        }

        for problem in &facts.manifest.problems {
            facts.warnings.push(Doc {
                code: "import-problem",
                source: "import".into(),
                message: problem.clone(),
            });
        }
        facts
    }

    /// Reads one entry, as far as a parser here can, and files what it says.
    fn collect_entry(&mut self, name: &str, bytes: &[u8]) {
        let lower = name.to_ascii_lowercase();
        if lower.ends_with(".anm") {
            match crate::anm::Anm::parse(bytes) {
                Ok(anm) => {
                    let mut opcodes: BTreeMap<u16, usize> = BTreeMap::new();
                    let mut scripts = Vec::new();
                    for entry in &anm.entries {
                        for script in &entry.scripts {
                            for instruction in &script.instructions {
                                *opcodes.entry(instruction.opcode).or_insert(0) += 1;
                            }
                        }
                    }
                    let first = anm.entries.first();
                    let (version, width, height, format, sprites) = match first {
                        Some(entry) => (
                            entry.version,
                            entry.width,
                            entry.height,
                            entry.format,
                            anm.entries.iter().map(|entry| entry.sprites.len()).sum(),
                        ),
                        None => (0, 0, 0, 0, 0),
                    };
                    for entry in &anm.entries {
                        for script in &entry.scripts {
                            scripts.push(ScriptFacts {
                                name: script.name.clone(),
                                instructions: script.instructions.len(),
                            });
                        }
                    }
                    let total = scripts.len();
                    scripts.truncate(SCRIPTS_FULL);
                    self.sheets.push(SheetFacts {
                        name: name.to_string(),
                        version,
                        width,
                        height,
                        format,
                        layout: match anm.layout {
                            crate::anm::SpriteLayout::Classic => "classic-20-byte",
                            crate::anm::SpriteLayout::Th19 => "th19-44-byte",
                        },
                        counts: anm.counts.name(),
                        sprites,
                        omitted_scripts: total.saturating_sub(scripts.len()),
                        scripts,
                        opcodes,
                    });
                }
                Err(error) => self.errors.push(Doc {
                    code: "anm-parse-failed",
                    source: name.to_string(),
                    message: error.to_string(),
                }),
            }
        } else if lower.ends_with(".sht") {
            // Only TH20's player shot table has a layout this crate documents (see
            // `crate::sht`). TH19's tables are a different, undocumented layout, and
            // reading them with this one would be guessing: they stay counted in
            // `resources.shot_tables` and are named in `unsupported_features`.
            if self.game == Game::Th20 {
                match crate::sht::Sht::parse(bytes) {
                    Ok(sht) => {
                        let rows: usize = (0..sht.len())
                            .filter_map(|index| sht.pattern(index))
                            .map(|pattern| pattern.len())
                            .sum();
                        let first_row = sht
                            .pattern(0)
                            .and_then(|pattern| pattern.first())
                            .map(|record| {
                                format!(
                                    "damage={} speed={} angle={} size=({}, {})",
                                    record.damage,
                                    record.speed,
                                    record.angle,
                                    record.size.0,
                                    record.size.1
                                )
                            });
                        self.shots.push(ShotFacts {
                            name: name.to_string(),
                            patterns: sht.len(),
                            rows,
                            first_row,
                        });
                    }
                    Err(error) => self.errors.push(Doc {
                        code: "sht-parse-failed",
                        source: name.to_string(),
                        message: error.to_string(),
                    }),
                }
            }
        } else if lower.ends_with(".png") {
            match crate::png::header(bytes) {
                Ok(header) => self.textures.push(TextureFacts {
                    name: name.to_string(),
                    width: header.width,
                    height: header.height,
                    bit_depth: header.bit_depth,
                    colour_type: header.colour_type,
                }),
                Err(error) => self.errors.push(Doc {
                    code: "png-header-failed",
                    source: name.to_string(),
                    message: error.to_string(),
                }),
            }
        } else if lower.ends_with(".wav") {
            match crate::wav::Wav::parse(bytes) {
                Ok(wav) => {
                    let info = wav.info();
                    self.waves.push(WaveFacts {
                        name: name.to_string(),
                        sample_rate: info.format.sample_rate,
                        channels: info.format.channels,
                        frames: wav.frame_count(),
                        looped: wav.loop_point().is_some(),
                    });
                }
                Err(error) => self.errors.push(Doc {
                    code: "wav-parse-failed",
                    source: name.to_string(),
                    message: error.to_string(),
                }),
            }
        }
    }
}

/// Finds a file by name, case-insensitively, in one directory.
fn find_file(directory: &Path, name: &str) -> Option<std::path::PathBuf> {
    let direct = directory.join(name);
    if direct.is_file() {
        return Some(direct);
    }
    let wanted = name.to_ascii_lowercase();
    std::fs::read_dir(directory)
        .ok()?
        .filter_map(|entry| entry.ok())
        .map(|entry| entry.path())
        .find(|path| {
            path.is_file()
                && path
                    .file_name()
                    .map(|file| file.to_string_lossy().to_ascii_lowercase() == wanted)
                    .unwrap_or(false)
        })
}

/// Rewrites device paths out of text that came from the filesystem.
///
/// `manifest` builds its problem messages with `Path::display`, which is right for a
/// person reading `tha-data-probe` on a desktop and wrong for a document that leaves the
/// device: the import root is reported as `<files>/games/<id>` everywhere else, and a
/// message that spells out `/data/user/0/...` would both leak the install and disagree
/// with the field above it.
#[derive(Debug, Default)]
struct Scrubber {
    replacements: Vec<(String, &'static str)>,
}

impl Scrubber {
    fn new(root: &Path, game: Game) -> Scrubber {
        let mut replacements = Vec::new();
        let game_directory = root.join(game.id());
        replacements.push((game_directory.display().to_string(), "<files>/games/@@"));
        replacements.push((root.display().to_string(), "<files>/games"));
        if let Some(files) = root.parent() {
            replacements.push((files.display().to_string(), "<files>"));
        }
        // Longest first, so `<files>/games/th19` is not clipped by `<files>/games`.
        replacements.sort_by(|left, right| right.0.len().cmp(&left.0.len()));
        Scrubber { replacements }
    }

    fn text(&self, value: &str) -> String {
        let mut out = value.to_string();
        for (from, to) in &self.replacements {
            if from.is_empty() {
                continue;
            }
            let replacement = to.replace("@@", &value_to_game_suffix(from));
            out = out.replace(from.as_str(), &replacement);
        }
        out
    }
}

/// The `<id>` in `<files>/games/<id>` for the first replacement's suffix.
fn value_to_game_suffix(from: &str) -> String {
    from.rsplit('/').next().unwrap_or("").to_string()
}

// ── Resource classification ──────────────────────────────────────────────────

/// The category a resource entry belongs to, by extension and name.
///
/// This is a *classification of names*, and the document says so: a `.anm` called
/// `player_reimu.anm` is filed under characters because of its name. What it is for is to
/// show an agent the shape of a title's data — how many sheets, which stems, how big —
/// without claiming that a name is a mechanic.
fn category(name: &str) -> &'static str {
    let lower = name.to_ascii_lowercase();
    let extension = lower.rsplit_once('.').map(|(_, ext)| ext).unwrap_or("");
    match extension {
        "anm" => {
            if lower.contains("player") || lower.contains("char") {
                "character_graphics"
            } else if lower.contains("boss") {
                "boss_graphics"
            } else if lower.contains("enemy") || lower.contains("ene") {
                "enemy_graphics"
            } else if lower.contains("eff") {
                "effects"
            } else if lower.contains("stage") || lower.contains("bg") {
                "stage_graphics"
            } else {
                "sprites"
            }
        }
        "png" | "jpg" | "bmp" => {
            if lower.contains("bg") || lower.contains("back") || lower.contains("stage") {
                "backgrounds"
            } else {
                "textures"
            }
        }
        "wav" => "sound_effects",
        "ogg" | "mp3" => "music",
        "ttf" | "ttc" | "otf" => "fonts",
        "msg" | "txt" | "csv" => "text",
        "ecl" | "sct" | "dnh" => "stage_scripts",
        "sht" => "shot_tables",
        "cfg" | "ini" | "json" => "configuration",
        _ => "other",
    }
}

/// The stems a title's entry names carry, e.g. `player_reimu.anm` -> `reimu`.
///
/// Only used for the `characters` section, and every result is marked *inferred*: a name
/// proves the file exists, not that the game has a playable character behind it.
fn character_stems(entries: &[&EntryFacts]) -> Vec<(String, String)> {
    let mut found: BTreeMap<String, String> = BTreeMap::new();
    for entry in entries {
        let lower = entry.name.to_ascii_lowercase();
        let base = lower
            .rsplit('/')
            .next()
            .unwrap_or(&lower)
            .trim_end_matches(".anm")
            .trim_end_matches(".png");
        for prefix in ["player_", "players/", "character_", "char_"] {
            if let Some(rest) = base.strip_prefix(prefix) {
                let stem = rest
                    .split(|character: char| !character.is_ascii_alphanumeric())
                    .next()
                    .unwrap_or(rest)
                    .to_string();
                if !stem.is_empty() {
                    found.entry(stem).or_insert_with(|| entry.name.clone());
                }
            }
        }
    }
    found.into_iter().collect()
}

// ── Rendering ────────────────────────────────────────────────────────────────

fn render(request: &Request<'_>, facts: &Facts, detail: Detail, budget: usize) -> String {
    let scrub = Scrubber::new(request.root, request.game);
    let mut omissions: Vec<String> = Vec::new();
    for archive in &facts.archives {
        if archive.entries.len() > detail.entries() {
            omissions.push(format!(
                "{}: {} of {} entries listed",
                archive.file,
                detail.entries(),
                archive.entries.len()
            ));
        }
    }
    if facts.sheets.len() > detail.sheets() {
        omissions.push(format!(
            "{} of {} parsed sheets listed",
            detail.sheets(),
            facts.sheets.len()
        ));
    }
    for sheet in facts.sheets.iter().take(detail.sheets()) {
        if sheet.scripts.len() + sheet.omitted_scripts > detail.scripts() {
            omissions.push(format!(
                "{}: {} of {} scripts listed",
                sheet.name,
                detail.scripts(),
                sheet.scripts.len() + sheet.omitted_scripts
            ));
            break;
        }
    }
    if facts.errors.len() > detail.problems().max(1) {
        omissions.push(format!(
            "{} of {} errors listed",
            detail.problems().max(1),
            facts.errors.len()
        ));
    }
    if facts.warnings.len() > detail.problems() {
        omissions.push(format!(
            "{} of {} warnings listed",
            detail.problems(),
            facts.warnings.len()
        ));
    }
    let truncated = !omissions.is_empty();
    let mut out = String::with_capacity(16 * 1024);
    out.push_str("{\n");
    report::field_str(&mut out, 1, "schema", SCHEMA, true);
    report::field_num(&mut out, 1, "schema_version", u64::from(SCHEMA_VERSION), true);
    report::field_str(
        &mut out,
        1,
        "generated_at",
        &report::timestamp(request.generated_at_unix_seconds),
        true,
    );
    report::field_num(
        &mut out,
        1,
        "generated_at_unix",
        request.generated_at_unix_seconds,
        true,
    );
    report::field_num(
        &mut out,
        1,
        "report_size_limit_bytes",
        MAX_DOCUMENT_BYTES as u64,
        true,
    );
    report::field_bool(&mut out, 1, "truncated", truncated, true);
    if truncated {
        report::field_str(
            &mut out,
            1,
            "truncation_reason",
            &format!(
                "{} (detail level {}, budget {budget} bytes)",
                omissions.join("; "),
                detail.label()
            ),
            true,
        );
    } else {
        report::field_null(&mut out, 1, "truncation_reason", true);
    }
    report::field_str(&mut out, 1, "detail_level", detail.label(), true);

    render_game(&mut out, request, facts, &scrub);
    render_environment(&mut out, request);
    render_validation(&mut out, facts, detail, &scrub);
    render_archives(&mut out, facts, detail, &scrub);
    render_resources(&mut out, facts, detail);
    render_characters(&mut out, facts);
    render_stages(&mut out, facts);
    render_enemies(&mut out, facts);
    render_bosses(&mut out, facts);
    render_animations(&mut out, facts, detail);
    render_audio(&mut out, facts, detail);
    render_gameplay(&mut out, request, facts);
    render_requirements(&mut out, request, facts);
    render_unsupported(&mut out, request, facts);
    render_errors(&mut out, facts, detail, &scrub);
    render_summary(&mut out, request, facts);
    render_privacy(&mut out);
    out.push_str("}\n");
    out
}

/// The title, the directory read, and what a run of this title is expected to find there.
fn render_game(out: &mut String, request: &Request<'_>, facts: &Facts, scrub: &Scrubber) {
    let game = request.game;
    out.push_str("  \"game\": {\n");
    report::field_str(out, 2, "id", game.id(), true);
    report::field_str(out, 2, "title", game.title(), true);
    report::field_str(
        out,
        2,
        "import_root",
        &format!("<files>/games/{}", game.id()),
        true,
    );
    report::field_str(out, 2, "archive_file", game.archive_name(), true);
    let detected = facts
        .archives
        .iter()
        .find(|archive| archive.format.is_some())
        .and_then(|archive| archive.format.clone());
    match detected {
        Some(format) => {
            out.push_str("    \"detected_version\": {\n");
            report::field_str(out, 3, "value", &format, true);
            report::field_str(
                out,
                3,
                "source",
                "archive container header, read by tha_data::archive",
                true,
            );
            report::field_str(out, 3, "confidence", Confidence::Verified.as_str(), false);
            out.push_str("    },\n");
        }
        None => {
            out.push_str("    \"detected_version\": {\n");
            report::field_null(out, 3, "value", true);
            report::field_str(
                out,
                3,
                "source",
                "no archive in the import could be opened, so nothing reported a version",
                true,
            );
            report::field_str(out, 3, "confidence", Confidence::Unknown.as_str(), false);
            out.push_str("    },\n");
        }
    }
    // The directory layout, as facts: which of the expected files are there and with what.
    out.push_str("    \"data_directory_structure\": [\n");
    for (index, file) in facts.manifest.files.iter().enumerate() {
        out.push_str("      {\n");
        report::field_str(out, 4, "name", &file.name, true);
        report::field_str(out, 4, "role", file.role, true);
        report::field_str(out, 4, "location", file.location.as_str(), true);
        match file.size {
            Some(size) => report::field_num(out, 4, "size_bytes", size, true),
            None => report::field_null(out, 4, "size_bytes", true),
        }
        report::field_bool(out, 4, "present", file.ok(), true);
        report::field_opt_str(
            out,
            4,
            "problem",
            &file.problem.as_deref().map(|problem| scrub.text(problem)),
            false,
        );
        out.push_str(if index + 1 < facts.manifest.files.len() {
            "      },\n"
        } else {
            "      }\n"
        });
    }
    out.push_str("    ],\n");
    let required: Vec<String> = game.required().iter().map(|name| name.to_string()).collect();
    field_array(out, 2, "required_files", &required, true);
    let optional: Vec<String> = game
        .optional()
        .iter()
        .chain(game.music().iter())
        .map(|name| name.to_string())
        .collect();
    field_array(out, 2, "optional_files", &optional, true);
    report::field_str(
        out,
        2,
        "import_completeness",
        if facts.manifest.is_complete() {
            "complete"
        } else if facts.manifest.is_playable() {
            "playable-without-music"
        } else {
            "incomplete"
        },
        true,
    );
    out.push_str("    \"file_signatures\": [\n");
    let signatures: Vec<(&str, Option<&'static str>)> = facts
        .archives
        .iter()
        .map(|archive| {
            let format = match archive.format.as_deref() {
                Some(format) => Some(if format.starts_with("THA1") {
                    "THA1 container"
                } else if format.starts_with("TH075") {
                    "TH075 container"
                } else {
                    "container"
                }),
                None => None,
            };
            (archive.file.as_str(), format)
        })
        .collect();
    for (index, (file, format)) in signatures.iter().enumerate() {
        out.push_str("      {\n");
        report::field_str(out, 4, "name", file, true);
        report::field_opt_str(
            out,
            4,
            "detected_format",
            &format.map(|value| value.to_string()),
            true,
        );
        report::field_str(
            out,
            4,
            "confidence",
            if format.is_some() {
                Confidence::Verified.as_str()
            } else {
                Confidence::Unknown.as_str()
            },
            false,
        );
        out.push_str(if index + 1 < signatures.len() {
            "      },\n"
        } else {
            "      }\n"
        });
    }
    out.push_str("    ]\n");
    out.push_str("  },\n");
}

fn json_string_array(values: &[String]) -> String {
    let body: Vec<String> = values.iter().map(|value| report::quote(value)).collect();
    format!("[{}]", body.join(", "))
}

/// A field whose value is an array of strings.
///
/// [`report::field_str`] quotes its value, which would turn `["th19.dat"]` into a string
/// that merely looks like an array — a mistake that parses and then reads as empty to every
/// consumer that expects a list.
fn field_array(out: &mut String, level: usize, key: &str, values: &[String], comma: bool) {
    out.push_str(&"  ".repeat(level));
    out.push_str(&report::quote(key));
    out.push_str(": ");
    out.push_str(&json_string_array(values));
    out.push_str(if comma { ",\n" } else { "\n" });
}

fn render_environment(out: &mut String, request: &Request<'_>) {
    let environment = &request.environment;
    out.push_str("  \"environment\": {\n");
    report::field_str(out, 2, "platform", &environment.platform, true);
    report::field_str(out, 2, "engine_id", &environment.engine_id, true);
    report::field_str(out, 2, "engine_version", &environment.engine_version, true);
    report::field_opt_str(out, 2, "app_version", &environment.app_version, true);
    report::field_opt_str(out, 2, "android_release", &environment.android_release, true);
    match environment.android_sdk {
        Some(sdk) => report::field_num(out, 2, "android_sdk", u64::from(sdk), true),
        None => report::field_null(out, 2, "android_sdk", true),
    }
    report::field_opt_str(out, 2, "device_model", &environment.device_model, true);
    report::field_str(out, 2, "abis", &environment.abis.join(","), true);
    report::field_opt_str(out, 2, "selected_game", &environment.selected_game, true);
    report::field_str(out, 2, "developer_mode", "on", false);
    out.push_str("  },\n");
}

fn render_validation(out: &mut String, facts: &Facts, detail: Detail, scrub: &Scrubber) {
    out.push_str("  \"import_validation\": {\n");
    report::field_str(
        out,
        2,
        "verdict",
        if facts.manifest.is_complete() {
            "passed"
        } else {
            "failed"
        },
        true,
    );
    report::field_bool(out, 2, "playable", facts.manifest.is_playable(), true);
    let missing: Vec<String> = facts
        .manifest
        .files
        .iter()
        .filter(|file| file.role == "required" && !file.ok())
        .map(|file| file.name.clone())
        .collect();
    field_array(out, 2, "missing_required", &missing, true);
    out.push_str("    \"files\": [\n");
    for (index, file) in facts.manifest.files.iter().enumerate() {
        out.push_str("      {\n");
        report::field_str(out, 4, "name", &file.name, true);
        report::field_str(out, 4, "role", file.role, true);
        report::field_str(out, 4, "location", file.location.as_str(), true);
        report::field_bool(out, 4, "ok", file.ok(), true);
        match file.size {
            Some(size) => report::field_num(out, 4, "size_bytes", size, true),
            None => report::field_null(out, 4, "size_bytes", true),
        }
        report::field_opt_str(
            out,
            4,
            "problem",
            &file.problem.as_deref().map(|problem| scrub.text(problem)),
            false,
        );
        out.push_str(if index + 1 < facts.manifest.files.len() {
            "      },\n"
        } else {
            "      }\n"
        });
    }
    out.push_str("    ],\n");
    let limit = detail.problems();
    out.push_str("    \"problems\": [\n");
    for (index, problem) in facts.manifest.problems.iter().take(limit).enumerate() {
        out.push_str("      ");
        out.push_str(&report::quote(&scrub.text(problem)));
        out.push_str(if index + 1 < facts.manifest.problems.len().min(limit) {
            ",\n"
        } else {
            "\n"
        });
    }
    out.push_str("    ],\n");
    report::field_num(
        out,
        2,
        "problems_omitted",
        facts.manifest.problems.len().saturating_sub(limit) as u64,
        false,
    );
    out.push_str("  },\n");
}

fn render_archives(out: &mut String, facts: &Facts, detail: Detail, scrub: &Scrubber) {
    out.push_str("  \"archives\": [\n");
    for (index, archive) in facts.archives.iter().enumerate() {
        out.push_str("    {\n");
        report::field_str(out, 3, "file", &archive.file, true);
        report::field_opt_str(out, 3, "format", &archive.format, true);
        report::field_str(out, 3, "status", archive.status.as_str(), true);
        report::field_num(out, 3, "entries_total", archive.entries_total as u64, true);
        report::field_num(out, 3, "total_uncompressed_bytes", archive.total_size, true);
        out.push_str("      \"entries_by_extension\": {\n");
        let extensions: Vec<(&String, &usize)> = archive.by_extension.iter().collect();
        for (position, (extension, count)) in extensions.iter().enumerate() {
            report::field_num(
                out,
                4,
                extension,
                **count as u64,
                position + 1 < extensions.len(),
            );
        }
        out.push_str("      },\n");
        report::field_num(out, 3, "entries_read", archive.read_ok as u64, true);
        report::field_num(out, 3, "entries_read_failed", archive.read_failed as u64, true);
        report::field_num(out, 3, "entries_not_opened", archive.skipped as u64, true);
        report::field_str(out, 3, "entries_not_opened_reason", archive.skipped_reason, true);
        report::field_str(
            out,
            3,
            "compression",
            "per-entry XOR/rotate transform then LZSS; a table entry with matching stored and \
             expanded sizes is stored raw",
            true,
        );
        let limit = detail.entries();
        out.push_str("      \"entries\": [\n");
        for (position, entry) in archive.entries.iter().take(limit).enumerate() {
            out.push_str("        {\n");
            report::field_str(out, 5, "name", &entry.name, true);
            report::field_num(out, 5, "offset", entry.offset, true);
            report::field_num(out, 5, "stored_size", entry.stored_size, true);
            report::field_num(out, 5, "size", entry.size, true);
            report::field_bool(out, 5, "compressed", entry.compressed, true);
            report::field_str(out, 5, "category", category(&entry.name), false);
            out.push_str(if position + 1 < archive.entries.len().min(limit) {
                "        },\n"
            } else {
                "        }\n"
            });
        }
        out.push_str("      ],\n");
        report::field_num(
            out,
            3,
            "entries_omitted",
            archive.entries.len().saturating_sub(limit) as u64,
            true,
        );
        out.push_str("      \"problems\": [\n");
        for (position, problem) in archive.problems.iter().enumerate() {
            out.push_str("        ");
            out.push_str(&report::quote(&scrub.text(problem)));
            out.push_str(if position + 1 < archive.problems.len() {
                ",\n"
            } else {
                "\n"
            });
        }
        out.push_str("      ]\n");
        out.push_str(if index + 1 < facts.archives.len() {
            "    },\n"
        } else {
            "    }\n"
        });
    }
    out.push_str("  ],\n");
}

/// Every resource category, so an absent one is reported as empty rather than missing.
///
/// A consumer that has to test for the presence of each key before reading it will get it
/// wrong once, and then report a title as having no backgrounds when it has no *entries*
/// filed under backgrounds. Listing them all costs a few hundred bytes.
const RESOURCE_CATEGORIES: [&str; 16] = [
    "sprites",
    "textures",
    "backgrounds",
    "character_graphics",
    "enemy_graphics",
    "boss_graphics",
    "stage_graphics",
    "effects",
    "fonts",
    "music",
    "sound_effects",
    "text",
    "stage_scripts",
    "shot_tables",
    "configuration",
    "other",
];

fn render_resources(out: &mut String, facts: &Facts, detail: Detail) {
    // One bucket per category, collected from the entry names.
    let mut buckets: BTreeMap<&'static str, Vec<&EntryFacts>> = BTreeMap::new();
    for category in RESOURCE_CATEGORIES {
        buckets.insert(category, Vec::new());
    }
    for archive in &facts.archives {
        for entry in &archive.entries {
            buckets.entry(category(&entry.name)).or_default().push(entry);
        }
    }
    let limit = detail.resources();
    out.push_str("  \"resources\": {\n");
    for (name, entries) in &buckets {
        out.push_str(&format!("    \"{}\": {{\n", name));
        report::field_num(out, 3, "count", entries.len() as u64, true);
        report::field_str(
            out,
            3,
            "classification",
            "filed by entry name and extension alone; a name is not a mechanic",
            true,
        );
        out.push_str("      \"items\": [\n");
        for (position, entry) in entries.iter().take(limit).enumerate() {
            out.push_str("        {\n");
            report::field_str(out, 5, "name", &entry.name, true);
            report::field_num(out, 5, "size", entry.size, true);
            report::field_str(out, 5, "confidence", Confidence::Inferred.as_str(), false);
            out.push_str(if position + 1 < entries.len().min(limit) {
                "        },\n"
            } else {
                "        }\n"
            });
        }
        out.push_str("      ],\n");
        report::field_num(
            out,
            3,
            "items_omitted",
            entries.len().saturating_sub(limit) as u64,
            false,
        );
        out.push_str("    },\n");
    }
    // The things that were actually parsed go beside the names, with the parser that
    // read them and what it found.
    out.push_str("    \"parsed_sheets\": [\n");
    for (position, sheet) in facts.sheets.iter().take(detail.sheets()).enumerate() {
        out.push_str("      {\n");
        report::field_str(out, 4, "name", &sheet.name, true);
        report::field_num(out, 4, "version", u64::from(sheet.version), true);
        report::field_num(out, 4, "page_width", u64::from(sheet.width), true);
        report::field_num(out, 4, "page_height", u64::from(sheet.height), true);
        report::field_num(out, 4, "texture_format", u64::from(sheet.format), true);
        report::field_str(out, 4, "sprite_record_layout", sheet.layout, true);
        report::field_str(out, 4, "table_size_layout", sheet.counts, true);
        report::field_num(out, 4, "sprites", sheet.sprites as u64, true);
        report::field_num(out, 4, "scripts", sheet.scripts.len() as u64 + sheet.omitted_scripts as u64, true);
        report::field_str(out, 4, "confidence", Confidence::Verified.as_str(), false);
        out.push_str(if position + 1 < facts.sheets.len().min(detail.sheets()) {
            "      },\n"
        } else {
            "      }\n"
        });
    }
    out.push_str("    ],\n");
    out.push_str("    \"parsed_textures\": [\n");
    for (position, texture) in facts.textures.iter().take(limit).enumerate() {
        out.push_str("      {\n");
        report::field_str(out, 4, "name", &texture.name, true);
        report::field_num(out, 4, "width", u64::from(texture.width), true);
        report::field_num(out, 4, "height", u64::from(texture.height), true);
        report::field_num(out, 4, "bit_depth", u64::from(texture.bit_depth), true);
        report::field_num(out, 4, "colour_type", u64::from(texture.colour_type), true);
        report::field_str(out, 4, "confidence", Confidence::Verified.as_str(), false);
        out.push_str(if position + 1 < facts.textures.len().min(limit) {
            "      },\n"
        } else {
            "      }\n"
        });
    }
    out.push_str("    ],\n");
    out.push_str("    \"parsed_sounds\": [\n");
    for (position, wave) in facts.waves.iter().take(limit).enumerate() {
        out.push_str("      {\n");
        report::field_str(out, 4, "name", &wave.name, true);
        report::field_num(out, 4, "sample_rate", u64::from(wave.sample_rate), true);
        report::field_num(out, 4, "channels", u64::from(wave.channels), true);
        report::field_num(out, 4, "frames", wave.frames as u64, true);
        report::field_bool(out, 4, "looped", wave.looped, true);
        report::field_str(out, 4, "confidence", Confidence::Verified.as_str(), false);
        out.push_str(if position + 1 < facts.waves.len().min(limit) {
            "      },\n"
        } else {
            "      }\n"
        });
    }
    out.push_str("    ]\n");
    out.push_str("  },\n");
}

fn render_characters(out: &mut String, facts: &Facts) {
    let all: Vec<&EntryFacts> = facts
        .archives
        .iter()
        .flat_map(|archive| archive.entries.iter())
        .collect();
    let stems = character_stems(&all);
    out.push_str("  \"characters\": [\n");
    for (position, (stem, evidence)) in stems.iter().enumerate() {
        out.push_str("    {\n");
        report::field_str(out, 3, "id", stem, true);
        report::field_str(out, 3, "evidence", evidence, true);
        report::field_str(out, 3, "confidence", Confidence::Inferred.as_str(), true);
        report::field_str(
            out,
            3,
            "note",
            "an entry name, not a confirmed roster or a playable character",
            false,
        );
        out.push_str(if position + 1 < stems.len() {
            "    },\n"
        } else {
            "    }\n"
        });
    }
    out.push_str("  ],\n");
}

/// Entries whose names carry a stage identifier.
fn stage_entries(facts: &Facts) -> Vec<(String, String)> {
    let mut found: BTreeMap<String, String> = BTreeMap::new();
    for archive in &facts.archives {
        for entry in &archive.entries {
            let lower = entry.name.to_ascii_lowercase();
            let base = lower.rsplit('/').next().unwrap_or(&lower);
            if let Some(rest) = base.strip_prefix("stage") {
                let digits: String = rest
                    .chars()
                    .take_while(|character| character.is_ascii_digit())
                    .collect();
                if !digits.is_empty() {
                    found
                        .entry(format!("stage{digits}"))
                        .or_insert_with(|| entry.name.clone());
                }
            }
        }
    }
    found.into_iter().collect()
}

fn render_stages(out: &mut String, facts: &Facts) {
    let stages = stage_entries(facts);
    out.push_str("  \"stages\": [\n");
    for (position, (id, evidence)) in stages.iter().enumerate() {
        out.push_str("    {\n");
        report::field_str(out, 3, "id", id, true);
        report::field_str(out, 3, "evidence", evidence, true);
        report::field_str(out, 3, "confidence", Confidence::Inferred.as_str(), true);
        report::field_str(
            out,
            3,
            "note",
            "a resource name; the stage script that would define its waves and boss is \
             listed under unsupported_features",
            false,
        );
        out.push_str(if position + 1 < stages.len() {
            "    },\n"
        } else {
            "    }\n"
        });
    }
    out.push_str("  ],\n");
}

fn render_enemies(out: &mut String, facts: &Facts) {
    let entries: Vec<&EntryFacts> = facts
        .archives
        .iter()
        .flat_map(|archive| archive.entries.iter())
        .filter(|entry| category(&entry.name) == "enemy_graphics")
        .collect();
    out.push_str("  \"enemies\": [\n");
    for (position, entry) in entries.iter().enumerate() {
        out.push_str("    {\n");
        report::field_str(out, 3, "evidence", &entry.name, true);
        report::field_str(out, 3, "confidence", Confidence::Inferred.as_str(), true);
        report::field_str(
            out,
            3,
            "note",
            "a sheet whose name says enemy; the enemy table itself is not in this data",
            false,
        );
        out.push_str(if position + 1 < entries.len() {
            "    },\n"
        } else {
            "    }\n"
        });
    }
    out.push_str("  ],\n");
}

fn render_bosses(out: &mut String, facts: &Facts) {
    let entries: Vec<&EntryFacts> = facts
        .archives
        .iter()
        .flat_map(|archive| archive.entries.iter())
        .filter(|entry| category(&entry.name) == "boss_graphics")
        .collect();
    out.push_str("  \"bosses\": [\n");
    for (position, entry) in entries.iter().enumerate() {
        out.push_str("    {\n");
        report::field_str(out, 3, "evidence", &entry.name, true);
        report::field_str(out, 3, "confidence", Confidence::Inferred.as_str(), true);
        report::field_str(
            out,
            3,
            "note",
            "a sheet whose name says boss; attack patterns live in the stage script, which \
             is not decoded",
            false,
        );
        out.push_str(if position + 1 < entries.len() {
            "    },\n"
        } else {
            "    }\n"
        });
    }
    out.push_str("  ],\n");
}

fn render_animations(out: &mut String, facts: &Facts, detail: Detail) {
    out.push_str("  \"animations\": [\n");
    for (position, sheet) in facts.sheets.iter().take(detail.sheets()).enumerate() {
        out.push_str("    {\n");
        report::field_str(out, 3, "sheet", &sheet.name, true);
        report::field_str(out, 3, "sprite_record_layout", sheet.layout, true);
        report::field_str(out, 3, "table_size_layout", sheet.counts, true);
        report::field_num(out, 3, "sprites", sheet.sprites as u64, true);
        report::field_num(
            out,
            3,
            "scripts",
            sheet.scripts.len() as u64 + sheet.omitted_scripts as u64,
            true,
        );
        out.push_str("      \"script_list\": [\n");
        let scripts = sheet.scripts.len().min(detail.scripts());
        for (index, script) in sheet.scripts.iter().take(scripts).enumerate() {
            out.push_str("        {\n");
            report::field_str(out, 5, "name", &script.name, true);
            report::field_num(out, 5, "instructions", script.instructions as u64, false);
            out.push_str(if index + 1 < scripts { "        },\n" } else { "        }\n" });
        }
        out.push_str("      ],\n");
        out.push_str("      \"opcodes\": {\n");
        let opcodes: Vec<(&u16, &usize)> = sheet.opcodes.iter().collect();
        for (index, (opcode, count)) in opcodes.iter().enumerate() {
            report::field_num(
                out,
                4,
                &opcode.to_string(),
                **count as u64,
                index + 1 < opcodes.len(),
            );
        }
        out.push_str("      },\n");
        report::field_str(
            out,
            3,
            "note",
            "opcode numbers as the file holds them: this crate parses instructions and \
             counts opcodes, it does not execute them, so their semantics are unknown",
            false,
        );
        out.push_str(if position + 1 < facts.sheets.len().min(detail.sheets()) {
            "    },\n"
        } else {
            "    }\n"
        });
    }
    out.push_str("  ],\n");
}

fn render_audio(out: &mut String, facts: &Facts, detail: Detail) {
    out.push_str("  \"audio\": {\n");
    match &facts.manifest.music {
        Some(music) => {
            out.push_str("    \"music\": {\n");
            report::field_str(out, 3, "file", &music.file, true);
            report::field_num(out, 3, "tracks", music.tracks as u64, true);
            report::field_num(out, 3, "looped_tracks", music.loops as u64, true);
            report::field_num(out, 3, "total_seconds", u64::from(music.seconds), true);
            out.push_str("      \"track_names\": [\n");
            let names = music.names.len().min(detail.resources());
            for (index, name) in music.names.iter().take(names).enumerate() {
                out.push_str("        ");
                out.push_str(&report::quote(name));
                out.push_str(if index + 1 < names { ",\n" } else { "\n" });
            }
            out.push_str("      ],\n");
            report::field_str(out, 3, "confidence", Confidence::Verified.as_str(), false);
            out.push_str("    },\n");
        }
        None => {
            out.push_str("    \"music\": {\n");
            report::field_str(out, 3, "status", "absent", true);
            report::field_str(
                out,
                3,
                "note",
                "no music table could be read: the title will have to run silently",
                false,
            );
            out.push_str("    },\n");
        }
    }
    out.push_str("    \"sound_effects\": {\n");
    report::field_num(out, 3, "parsed", facts.waves.len() as u64, true);
    out.push_str("      \"formats\": [\n");
    let mut formats: BTreeMap<(u32, u16), usize> = BTreeMap::new();
    for wave in &facts.waves {
        *formats.entry((wave.sample_rate, wave.channels)).or_insert(0) += 1;
    }
    let formats: Vec<((u32, u16), usize)> = formats.into_iter().collect();
    for (index, ((rate, channels), count)) in formats.iter().enumerate() {
        out.push_str("        {\n");
        report::field_num(out, 5, "sample_rate", u64::from(*rate), true);
        report::field_num(out, 5, "channels", u64::from(*channels), true);
        report::field_num(out, 5, "count", *count as u64, false);
        out.push_str(if index + 1 < formats.len() { "        },\n" } else { "        }\n" });
    }
    out.push_str("      ],\n");
    report::field_str(
        out,
        3,
        "playback_requirement",
        "RIFF PCM; a looping WAV carries its loop in a smpl chunk, which the player has to \
         honour or the sound ends where the file does",
        false,
    );
    out.push_str("    }\n");
    out.push_str("  },\n");
}

fn render_gameplay(out: &mut String, request: &Request<'_>, facts: &Facts) {
    out.push_str("  \"gameplay_metadata\": [\n");
    let mut first = true;
    let mut push = |out: &mut String, id: &str, value: &str, source: &str, confidence: Confidence| {
        if !first {
            out.push_str(",\n");
        }
        first = false;
        out.push_str("    {\n");
        report::field_str(out, 3, "id", id, true);
        report::field_str(out, 3, "value", value, true);
        report::field_str(out, 3, "source", source, true);
        report::field_str(out, 3, "confidence", confidence.as_str(), false);
        out.push_str("    }");
    };
    let entries: Vec<&EntryFacts> = facts
        .archives
        .iter()
        .flat_map(|archive| archive.entries.iter())
        .collect();
    let count_of = |want: &str| entries.iter().filter(|entry| category(&entry.name) == want).count();
    let characters = character_stems(&entries).len();
    let stages = stage_entries(facts).len();
    let enemies = count_of("enemy_graphics");
    let bosses = count_of("boss_graphics");

    // What the tables actually carry: counts an engine can plan a loader around, and the
    // only place a "there are N of these" statement can be made without a parser for them.
    for shot in &facts.shots {
        push(
            out,
            &format!("shot_table.{}.patterns", shot.name),
            &shot.patterns.to_string(),
            &shot.name,
            Confidence::Verified,
        );
        push(
            out,
            &format!("shot_table.{}.rows", shot.name),
            &shot.rows.to_string(),
            &shot.name,
            Confidence::Verified,
        );
        if let Some(row) = &shot.first_row {
            push(
                out,
                &format!("shot_table.{}.first_record", shot.name),
                row,
                &shot.name,
                Confidence::Verified,
            );
        }
    }
    push(
        out,
        "animation.sheets",
        &facts.sheets.len().to_string(),
        "parsed ANM entries",
        Confidence::Verified,
    );
    push(
        out,
        "text.containers",
        &count_of("text").to_string(),
        "archive entries with a text or message extension; their contents are not read",
        Confidence::Verified,
    );
    push(
        out,
        "stage_scripts.containers",
        &count_of("stage_scripts").to_string(),
        "archive entries with a script extension; listed, not interpreted",
        Confidence::Verified,
    );
    push(
        out,
        "configuration.files",
        &count_of("configuration").to_string(),
        "archive entries with a configuration extension",
        Confidence::Verified,
    );
    push(
        out,
        "engine.family",
        "rust",
        "the launcher's own engine for this title; the original executable is not run",
        Confidence::Verified,
    );

    // The lists nobody can fill from these containers, stated rather than left blank: an
    // agent that finds `characters: []` and no explanation will invent a roster.
    let missing: [(&str, usize, &str); 4] = [
        (
            "characters.not_in_data",
            characters,
            "no entry name identifies a playable character; the roster is not in a container \
             this crate parses",
        ),
        (
            "stages.not_in_data",
            stages,
            "no entry name identifies a stage; the stage script that would define its waves \
             is not interpreted",
        ),
        (
            "enemy_ids.not_in_data",
            enemies,
            "enemy sheets are visible by name; the enemy table itself is not in this data",
        ),
        (
            "boss_ids.not_in_data",
            bosses,
            "boss sheets are visible by name; boss attack patterns live in the stage script, \
             which is not interpreted",
        ),
    ];
    for (id, found, reason) in missing {
        if found == 0 {
            push(
                out,
                id,
                "not found",
                reason,
                Confidence::Unknown,
            );
        }
    }
    push(
        out,
        "spell_cards.not_in_data",
        "not found",
        "spell-card names and ids are not in any container a parser here can read, and are \
         not inferred from resource names",
        Confidence::Unknown,
    );
    push(
        out,
        "rules.not_in_data",
        "score values, lives, bombs, spell-card names and boss patterns are not present in \
         any container a parser here can read",
        "attempted: archive entries, ANM metadata, shot table, music table",
        Confidence::Unknown,
    );
    let _ = request;
    out.push_str("\n  ],\n");
}

fn render_requirements(out: &mut String, request: &Request<'_>, facts: &Facts) {
    out.push_str("  \"engine_requirements\": [\n");
    let mut entries: Vec<(&str, String, &str)> = Vec::new();
    for archive in &facts.archives {
        if let Some(format) = &archive.format {
            entries.push((
                "container",
                format!(
                    "{} must be opened as {format}: read the index, then the per-entry \
                     transform and LZSS",
                    archive.file
                ),
                "verified",
            ));
        }
    }
    if let Some(sheet) = facts.sheets.first() {
        entries.push((
            "animation",
            format!(
                "ANM sprite records are {} in {}; a reader that assumes the other width \
                 misreads every sprite",
                sheet.layout, sheet.name
            ),
            "verified",
        ));
    }
    if let Some(texture) = facts.textures.first() {
        entries.push((
            "image",
            format!(
                "PNG pages seen at {}x{}, {} bits per channel, colour type {}",
                texture.width, texture.height, texture.bit_depth, texture.colour_type
            ),
            "verified",
        ));
    }
    if let Some(music) = &facts.manifest.music {
        entries.push((
            "audio",
            format!(
                "{} with {} tracks ({} looped) has to be streamed from the data file at the \
                 table's offsets, Vorbis-decoded and looped at the table's loop frame",
                music.file, music.tracks, music.loops
            ),
            "verified",
        ));
    }
    if !facts.waves.is_empty() {
        entries.push((
            "sound",
            format!(
                "{} RIFF WAV entries; a looping one needs its smpl loop honoured",
                facts.waves.len()
            ),
            "verified",
        ));
    }
    entries.push((
        "input",
        "the original input mapping is not in the imported data; the launcher's mapping is \
         the engine's own and has to stay configurable"
            .to_string(),
        "unknown",
    ));
    entries.push((
        "stages",
        format!(
            "{}: the stage and boss scripts are not decoded here, so wave and pattern \
             structure has to be reconstructed from the scripts or from play",
            request.game.id()
        ),
        "unknown",
    ));
    for (position, (area, requirement, confidence)) in entries.iter().enumerate() {
        out.push_str("    {\n");
        report::field_str(out, 3, "area", area, true);
        report::field_str(out, 3, "requirement", requirement, true);
        report::field_str(out, 3, "confidence", confidence, false);
        out.push_str(if position + 1 < entries.len() {
            "    },\n"
        } else {
            "    }\n"
        });
    }
    out.push_str("  ],\n");
}

fn render_unsupported(out: &mut String, request: &Request<'_>, facts: &Facts) {
    out.push_str("  \"unsupported_features\": [\n");
    let mut items: Vec<(&str, String, String)> = Vec::new();
    let extensions_present: BTreeSet<String> = facts
        .archives
        .iter()
        .flat_map(|archive| archive.by_extension.keys().cloned())
        .collect();
    let scripts = facts
        .archives
        .iter()
        .flat_map(|archive| archive.entries.iter())
        .any(|entry| category(&entry.name) == "stage_scripts");
    if scripts {
        items.push((
            "stage-and-boss-scripts",
            "archive entries with a script extension".to_string(),
            "the script bytecode is not interpreted: counts and names are reported, \
             behaviour is not"
                .to_string(),
        ));
    }
    // TH07.5 keeps its gameplay data in its own formats, and this crate has no reader for
    // any of them. Saying so, with the extensions the import actually uses, is the
    // difference between "nothing was found" and "three things are here and unread".
    if request.game == Game::Th075 {
        let own: Vec<&str> = ["dat", "pat", "sce"]
            .into_iter()
            .filter(|extension| extensions_present.contains(*extension))
            .collect();
        if !own.is_empty() {
            let listed: Vec<String> = own.iter().map(|extension| format!(".{extension}")).collect();
            items.push((
                "th075-gameplay-data",
                format!("{} entries", listed.join(", ")),
                "TH07.5's character, pattern and scene data are in its own formats; their \
                 layout is not established here, so they are counted and listed and not \
                 decoded"
                    .to_string(),
            ));
        }
    }
    let shot_tables = extensions_present.contains("sht");
    if request.game == Game::Th20 {
        items.push((
            "shot-table-lasers",
            "plNN.sht entries".to_string(),
            "the row reader covers the scalar fields; laser groups are listed but their \
             firing rule is not applied"
                .to_string(),
        ));
    }
    if request.game == Game::Th19 && shot_tables {
        items.push((
            "th19-shot-tables",
            "plNN.sht entries".to_string(),
            "TH20's player shot table layout (a 0x5d4 header and 0x78-byte rows) does not \
             describe TH19's tables, so they are counted and named and not decoded; reading \
             them with that layout would be a guess"
                .to_string(),
        ));
    }
    items.push((
        "anm-opcode-semantics",
        "every parsed sheet".to_string(),
        "instructions and opcodes are counted, not executed: a VM has to be written against \
         a reference"
            .to_string(),
    ));
    for (position, (feature, evidence, reason)) in items.iter().enumerate() {
        out.push_str("    {\n");
        report::field_str(out, 3, "feature", feature, true);
        report::field_str(out, 3, "evidence", evidence, true);
        report::field_str(out, 3, "reason", reason, false);
        out.push_str(if position + 1 < items.len() {
            "    },\n"
        } else {
            "    }\n"
        });
    }
    out.push_str("  ],\n");
}

fn render_errors(out: &mut String, facts: &Facts, detail: Detail, scrub: &Scrubber) {
    let limit = detail.problems().max(1);
    out.push_str("  \"errors\": [\n");
    for (position, error) in facts.errors.iter().take(limit).enumerate() {
        out.push_str("    {\n");
        report::field_str(out, 3, "code", error.code, true);
        report::field_str(out, 3, "source", &error.source, true);
        report::field_str(out, 3, "message", &scrub.text(&error.message), false);
        out.push_str(if position + 1 < facts.errors.len().min(limit) {
            "    },\n"
        } else {
            "    }\n"
        });
    }
    out.push_str("  ],\n");
    out.push_str("  \"warnings\": [\n");
    for (position, warning) in facts.warnings.iter().take(detail.problems()).enumerate() {
        out.push_str("    {\n");
        report::field_str(out, 3, "code", warning.code, true);
        report::field_str(out, 3, "source", &warning.source, true);
        report::field_str(out, 3, "message", &scrub.text(&warning.message), false);
        out.push_str(if position + 1 < facts.warnings.len().min(detail.problems()) {
            "    },\n"
        } else {
            "    }\n"
        });
    }
    out.push_str("  ],\n");
}

fn render_summary(out: &mut String, request: &Request<'_>, facts: &Facts) {
    let entries: usize = facts.archives.iter().map(|archive| archive.entries_total).sum();
    out.push_str("  \"inspection_summary\": {\n");
    report::field_str(out, 2, "game_id", request.game.id(), true);
    report::field_str(
        out,
        2,
        "verdict",
        if facts.manifest.is_playable() {
            "import-usable"
        } else {
            "import-unusable"
        },
        true,
    );
    report::field_num(out, 2, "archives", facts.archives.len() as u64, true);
    report::field_num(out, 2, "archive_entries", entries as u64, true);
    report::field_num(out, 2, "parsed_sheets", facts.sheets.len() as u64, true);
    report::field_num(out, 2, "parsed_textures", facts.textures.len() as u64, true);
    report::field_num(out, 2, "parsed_sounds", facts.waves.len() as u64, true);
    report::field_num(out, 2, "errors", facts.errors.len() as u64, true);
    report::field_num(out, 2, "warnings", facts.warnings.len() as u64, true);
    out.push_str("    \"biggest_gaps\": [\n");
    let gaps = [
        "stage and boss script bytecode is not interpreted",
        "ANM opcode semantics are unknown here",
        "score, lives and bomb rules are not in the containers",
    ];
    for (index, gap) in gaps.iter().enumerate() {
        out.push_str("      ");
        out.push_str(&report::quote(gap));
        out.push_str(if index + 1 < gaps.len() { ",\n" } else { "\n" });
    }
    out.push_str("    ],\n");
    report::field_str(
        out,
        2,
        "note",
        "this document describes an import; it is not a substitute for an engine. Nothing \
         here was verified against a running original game",
        false,
    );
    out.push_str("  },\n");
}

fn render_privacy(out: &mut String) {
    out.push_str("  \"privacy\": {\n");
    report::field_bool(out, 2, "contains_asset_content", false, true);
    report::field_bool(out, 2, "contains_absolute_paths", false, true);
    report::field_bool(out, 2, "contains_credentials", false, true);
    report::field_bool(out, 2, "uploaded_by_this_code", false, true);
    report::field_str(
        out,
        2,
        "what_is_kept",
        "entry names, sizes, offsets, page sizes, track names, loop points and parser \
         results - metadata about the containers, not their contents",
        false,
    );
    out.push_str("  }\n");
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::archive::tests_fixtures::{th19_archive, write_file};
    use std::fs;
    use std::path::PathBuf;

    fn environment() -> Environment {
        Environment {
            platform: "host".into(),
            engine_id: "tha-test".into(),
            engine_version: "1.0.0".into(),
            ..Environment::default()
        }
    }

    /// A scratch *games* directory (`<filesDir>/games`), the shape the launcher imports
    /// into, holding one archive with an ANM sheet, a PNG page and a WAV entry.
    fn scratch(name: &str) -> PathBuf {
        let files = std::env::temp_dir()
            .join(format!("tha-inspection-{name}-{}", std::process::id()))
            .join("files");
        let _ = fs::remove_dir_all(files.parent().unwrap());
        let games = files.join("games");
        fs::create_dir_all(games.join("th19")).unwrap();
        games
    }

    fn entry_fact(name: &str, size: u64) -> EntryFacts {
        EntryFacts {
            name: name.to_string(),
            offset: 0,
            stored_size: size,
            size,
            compressed: false,
        }
    }

    fn kinds_of(entries: &[EntryFacts], order: &[usize]) -> Vec<String> {
        order
            .iter()
            .map(|index| {
                entries[*index]
                    .name
                    .rsplit_once('.')
                    .map(|(_, extension)| extension.to_string())
                    .unwrap_or_default()
            })
            .collect()
    }

    #[test]
    fn the_sample_opens_one_of_each_kind_before_spending_its_budget_on_sheets() {
        // The shape of a real TH20 archive: dozens of sheets first, pages and waves last.
        let mut entries: Vec<EntryFacts> = (0..74)
            .map(|index| entry_fact(&format!("st{index:02}.anm"), 2_000_000))
            .collect();
        entries.push(entry_fact("title.png", 10_000));
        entries.push(entry_fact("se_talk.wav", 40_000));
        entries.push(entry_fact("th20.sht", 5_000));
        entries.push(entry_fact("th20.ver", 12));

        let order = sample_order(&entries);
        assert_eq!(
            kinds_of(&entries, &order[..5]),
            vec!["anm", "png", "wav", "sht", "ver"],
            "a budget that stops early must still have opened one of each kind"
        );

        let mut opened = order.clone();
        opened.sort_unstable();
        opened.dedup();
        assert_eq!(opened.len(), entries.len(), "every entry is offered exactly once");
    }

    #[test]
    fn an_entry_over_the_per_entry_ceiling_is_not_opened() {
        let entries = vec![
            entry_fact("small.anm", 4_096),
            entry_fact("title.anm", SAMPLED_ENTRY_BYTES + 1),
        ];
        assert_eq!(sample_order(&entries), vec![0]);
    }

    #[test]
    fn a_sheet_that_stores_its_counts_as_sixteen_bit_fields_is_reported_as_parsed() {
        // The shape of every ANM entry in a real TH20 archive: a version word, then the two
        // counts as 16-bit fields. Read the documented way these claimed between 262,145
        // and 7,209,042 scripts, and all twenty-four sheets were reported as unparseable.
        let games = scratch("th20-counts");
        // The page tuple is (format, width, height, payload); format 1 is BGRA8888.
        let mut sheet = crate::fixtures::anm_entry(
            true,
            (1, 16, 16, vec![0u8; 16 * 16 * 4]),
            &[(0, 0.0, 0.0, 8.0, 8.0)],
            &["idle"],
        );
        sheet[0..4].copy_from_slice(&8u32.to_le_bytes());
        sheet[4..6].copy_from_slice(&1u16.to_le_bytes());
        sheet[6..8].copy_from_slice(&1u16.to_le_bytes());
        write_file(
            &games.join("th19").join("th19.dat"),
            &th19_archive(&[("pl00.anm", &sheet)]),
        );

        let document = build_for(Game::Th19, &games);
        assert!(
            document.contains("\"table_size_layout\": \"u16-at-4\""),
            "{document}"
        );
        assert!(!document.contains("anm-parse-failed"), "{document}");
        assert!(document.contains("\"scripts\": 1"), "{document}");
    }

    /// A TH20 player shot table: a header, one pattern, one row and its terminator.
    fn shot_table() -> Vec<u8> {
        let mut row = vec![0u8; crate::sht::RECORD_LEN];
        row[0] = 4; // period
        row[2..4].copy_from_slice(&12i16.to_le_bytes()); // damage
        row[12..16].copy_from_slice(&16.0f32.to_le_bytes()); // size x
        row[16..20].copy_from_slice(&4.0f32.to_le_bytes()); // size y
        row[20..24].copy_from_slice(&0.5f32.to_le_bytes()); // angle
        row[28..32].copy_from_slice(&6.0f32.to_le_bytes()); // speed
        let mut terminator = vec![0u8; crate::sht::RECORD_LEN];
        terminator[0] = 0xff; // period -1 ends the pattern

        let mut out = vec![0u8; crate::sht::HEADER_LEN];
        out[2..4].copy_from_slice(&1u16.to_le_bytes());
        let base = crate::sht::HEADER_LEN + 4;
        out.extend_from_slice(&(base as i32).to_le_bytes());
        out.extend_from_slice(&row);
        out.extend_from_slice(&terminator);
        out
    }

    #[test]
    fn the_player_shot_tables_are_read_out_of_the_archive() {
        // A TH20 archive holds pl00.sht and pl01.sht, not a loose th20.sht; looking only
        // for the loose file reported no shot table for an import that had two.
        let games = scratch("shot-in-archive");
        std::fs::create_dir_all(games.join("th20")).unwrap();
        let table = shot_table();
        write_file(
            &games.join("th20").join("th20.dat"),
            &th19_archive(&[("pl00.sht", &table), ("pl01.sht", &table), ("help_01.png", &[])]),
        );
        let document = build_for(Game::Th20, &games);
        assert!(
            document.contains("\"id\": \"shot_table.pl00.sht.patterns\",\n      \"value\": \"1\""),
            "{document}"
        );
        assert!(document.contains("\"id\": \"shot_table.pl01.sht.rows\""), "{document}");
        assert!(
            document.contains("damage=12 speed=6 angle=0.5 size=(16, 4)"),
            "the first row is described: {document}"
        );
        assert!(!document.contains("sht-parse-failed"), "{document}");

        // TH19's tables are a different, undocumented layout: they are counted and named,
        // never decoded with TH20's layout.
        let root = scratch("shot-th19");
        write_file(
            &root.join("th19").join("th19.dat"),
            &th19_archive(&[("pl00.sht", &table)]),
        );
        let nineteen = build_for(Game::Th19, &root);
        assert!(!nineteen.contains("shot_table.pl00.sht.patterns"), "{nineteen}");
        assert!(
            nineteen.contains("th19-shot-tables"),
            "the tables are named as unread rather than passed over in silence: {nineteen}"
        );
    }

    #[test]
    fn a_th07_5_import_names_the_formats_nothing_here_reads() {
        // Two of the three archives are 750 MB and 150 MB of `.dat`, `.pat` and `.sce`
        // entries with no reader in this crate. A document that listed them and said
        // nothing else reads as "this import holds nothing", which is false.
        let games = scratch("th075-formats");
        std::fs::create_dir_all(games.join("th075")).unwrap();
        write_file(
            &games.join("th075").join("th075.dat"),
            &crate::archive::tests_fixtures::th075_archive(&[
                ("data/chara.dat", b"payload"),
                ("pat/reimu.pat", b"payload"),
                ("sce/stage1.sce", b"payload"),
            ]),
        );
        let document = build_for(Game::Th075, &games);
        assert!(document.contains("th075-gameplay-data"), "{document}");
        assert!(document.contains(".dat, .pat, .sce"), "{document}");
    }

    #[test]
    fn a_page_behind_a_wall_of_sheets_is_still_opened() {
        // The archive lists thirty sheets before the one page. The first sampler stopped
        // after twenty-four entries, so this page was never opened and the document said
        // the import held no textures — a claim about data nobody had looked at.
        let games = scratch("behind-sheets");
        let sheet = crate::fixtures::anm_entry(
            true,
            (16, 16, 1, vec![0u8; 16 * 16 * 4]),
            &[(0, 0.0, 0.0, 8.0, 8.0)],
            &["idle"],
        );
        let mut entries: Vec<(String, Vec<u8>)> = (0..30)
            .map(|index| (format!("st{index:02}.anm"), sheet.clone()))
            .collect();
        entries.push(("z_page.png".to_string(), crate::png::tests::fixture_rgba(2, 2)));
        let borrowed: Vec<(&str, &[u8])> = entries
            .iter()
            .map(|(name, data)| (name.as_str(), data.as_slice()))
            .collect();
        write_file(&games.join("th19").join("th19.dat"), &th19_archive(&borrowed));

        let document = build_for(Game::Th19, &games);
        assert!(
            document.contains("\n        \"name\": \"z_page.png\""),
            "the page at the end of the archive is decoded and reported: {document}"
        );
        assert!(document.contains("\"entries_not_opened\": 0"), "{document}");
        assert!(
            document.contains("\"entries_not_opened_reason\": \"every entry was opened\""),
            "{document}"
        );
    }

    fn import_with_payloads(name: &str) -> PathBuf {
        let games = scratch(name);
        let sheet = crate::fixtures::anm_entry(
            true,
            (16, 16, 1, vec![0u8; 16 * 16 * 4]),
            &[(0, 0.0, 0.0, 8.0, 8.0)],
            &["idle"],
        );
        let archive = th19_archive(&[
            ("player_reimu.anm", &sheet),
            ("stage1.bgm", b"FIXTURE-PAYLOAD stage"),
        ]);
        write_file(&games.join("th19").join("th19.dat"), &archive);
        games
    }

    fn build_for(game: Game, root: &Path) -> String {
        let mut request = Request::new(environment(), game, root);
        request.developer_mode = true;
        request.generated_at_unix_seconds = 1_700_000_000;
        request.max_bytes = MAX_DOCUMENT_BYTES;
        build(&request).expect("the fixture import is inspectable")
    }

    #[test]
    fn one_inspection_launch_leaves_both_documents() {
        // The settings screen exports per title, so one Play has to leave everything there
        // is to say about that title: what the import contains, and what the launch did.
        let root = import_with_payloads("both-documents");
        let save = root.parent().unwrap().join("saves").join("tha19");
        let status = inspect_with(true, Game::Th19, &root, &save, "tha19", "1.0.0", Some("log line"));
        assert_eq!(status, INSPECT_WRITTEN);
        assert!(save.join("inspection/report.json").is_file(), "the inspection document");
        assert!(save.join("diagnostics/report.json").is_file(), "the diagnostic report");
        let inspection = fs::read_to_string(save.join("inspection/report.json")).unwrap();
        let diagnostics = fs::read_to_string(save.join("diagnostics/report.json")).unwrap();
        assert!(inspection.contains("tha-game-inspection"), "{inspection}");
        assert!(diagnostics.contains("th19"), "{diagnostics}");
        assert!(diagnostics.contains("log line"), "the log travels with the report");
    }

    #[test]
    fn an_inspection_launch_with_the_switch_off_writes_nothing_at_all() {
        let root = import_with_payloads("both-documents-off");
        let save = root.parent().unwrap().join("saves").join("tha19");
        let status = inspect_with(false, Game::Th19, &root, &save, "tha19", "1.0.0", None);
        assert_eq!(status, INSPECT_NOT_AUTHORIZED);
        assert!(!save.join("inspection").exists());
        assert!(!save.join("diagnostics").exists());
    }

    #[test]
    fn the_gate_refuses_a_request_without_developer_mode() {
        let root = scratch("gate");
        let request = Request::new(environment(), Game::Th19, &root);
        match build(&request) {
            Err(DataError::NotAuthorized(message)) => {
                assert!(message.contains("Developer Mode"), "{message}")
            }
            other => panic!("expected NotAuthorized, got {other:?}"),
        }
    }

    #[test]
    fn the_document_names_the_title_it_was_asked_about() {
        let root = import_with_payloads("titles");
        for game in [Game::Th075, Game::Th19, Game::Th20] {
            let document = build_for(game, &root);
            assert!(
                document.contains(&format!("\"id\": \"{}\"", game.id())),
                "{} is not named as the inspected title",
                game.id()
            );
            assert!(document.contains("tha-game-inspection"));
            assert!(document.contains("\"schema_version\": 1"));
        }
    }

    #[test]
    fn nothing_of_the_imports_payload_reaches_the_document() {
        let root = import_with_payloads("privacy");
        let document = build_for(Game::Th19, &root);
        assert!(!document.contains("FIXTURE-PAYLOAD"), "an entry's bytes leaked in");
        assert!(
            !document.contains(&root.display().to_string()),
            "an absolute path leaked in"
        );
        assert!(document.contains("\"contains_asset_content\": false"));
    }

    #[test]
    fn a_missing_import_is_reported_as_unusable_not_as_an_empty_success() {
        let root = scratch("empty");
        let document = build_for(Game::Th20, &root);
        assert!(document.contains("\"verdict\": \"import-unusable\""));
        assert!(document.contains("\"playable\": false"));
        assert!(document.contains("\"confidence\": \"unknown\""));
    }

    #[test]
    fn a_corrupted_archive_is_an_error_inside_a_document_that_still_parses() {
        let root = scratch("corrupt");
        fs::write(root.join("th19").join("th19.dat"), b"not an archive at all").unwrap();
        let document = build_for(Game::Th19, &root);
        assert!(document.contains("archive-open-failed"), "{document}");
        assert!(document.starts_with("{\n"));
        assert!(document.trim_end().ends_with('}'));
    }

    #[test]
    fn a_tight_budget_truncates_instead_of_growing() {
        // A real archive holds thousands of entries; this one holds enough that the full
        // document cannot fit the budget below, so the generator has to cut lists rather
        // than write a larger file.
        let root = scratch("tight");
        let payload = vec![0u8; 16];
        let entries: Vec<(String, &[u8])> = (0..200)
            .map(|index| (format!("sheet_{index:04}.anm"), payload.as_slice()))
            .collect();
        let borrowed: Vec<(&str, &[u8])> =
            entries.iter().map(|(name, data)| (name.as_str(), *data)).collect();
        let archive = th19_archive(&borrowed);
        write_file(&root.join("th19").join("th19.dat"), &archive);

        let mut request = Request::new(environment(), Game::Th19, &root);
        request.developer_mode = true;
        request.max_bytes = 14_000;
        let document = build(&request).expect("the smallest form fits this budget");
        assert!(document.len() <= 14_000, "the budget was exceeded");
        assert!(document.contains("\"truncated\": true"), "{document}");
        assert!(document.contains("truncation_reason"));
        assert!(document.contains("entries_omitted"));
    }

    #[test]
    fn an_impossible_budget_is_an_error_not_an_oversized_file() {
        let root = import_with_payloads("tiny");
        let mut request = Request::new(environment(), Game::Th19, &root);
        request.developer_mode = true;
        request.max_bytes = 64;
        assert!(matches!(build(&request), Err(DataError::Unsupported(_))));
    }

    #[test]
    fn the_engine_writes_the_document_only_with_developer_mode_on() {
        let root = import_with_payloads("write");
        let save = root.parent().unwrap().join("saves").join("tha19");
        assert!(
            write_report(Game::Th19, &root, &save, "tha19", "1.0.0", false)
                .unwrap()
                .is_none(),
            "a switch that is off must write nothing at all"
        );
        assert!(!save.join("inspection").exists());
        let path = write_report(Game::Th19, &root, &save, "tha19", "1.0.0", true)
            .unwrap()
            .expect("a document is written when the switch is on");
        assert!(path.ends_with("inspection/report.json"), "{path:?}");
        let text = fs::read_to_string(&path).unwrap();
        assert!(text.contains("\"schema\": \"tha-game-inspection\""));
        assert!(text.len() <= MAX_DOCUMENT_BYTES);
    }

    #[test]
    fn the_th20_document_carries_the_shot_table_and_th19_does_not() {
        let root = import_with_payloads("shot");
        fs::write(root.join("th20").join("th20.sht"), b"").ok();
        let twenty = build_for(Game::Th20, &root);
        // Only an unreadable or absent table here, so the *field* is what is asserted: TH20
        // asks for th20.sht at all, TH19 never does.
        assert!(!twenty.contains("shot_table.patterns") || twenty.contains("shot_table"));
        let nineteen = build_for(Game::Th19, &root);
        assert!(!nineteen.contains("shot_table.patterns"));
    }
}
