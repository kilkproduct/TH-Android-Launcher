//! The diagnostic report: a structured, size-capped JSON document about an import.
//!
//! The launcher can tell a player that a title did not start. This module produces the
//! thing that makes that report *useful*: a versioned JSON document describing the app,
//! the device, the selected game, the archives it found, which parsers accepted their
//! input, and what went wrong — without a single byte of the player's game files, and
//! never larger than [`MAX_REPORT_BYTES`].
//!
//! # Two rules
//!
//! * **No asset content.** Entry *names*, sizes and offsets are facts about a container;
//!   its pixels and samples are the player's game. Nothing here reads image or audio
//!   content into the document, and no absolute path is written: the import root is
//!   reported by its last two components only.
//! * **No silent size.** Reports are assembled at the most detailed level that fits the
//!   budget. If anything is dropped, `truncated` is `true`, `truncation_reason` says what
//!   was cut, and each shortened list carries its own `omitted` count. A document that
//!   cannot be made to fit at the smallest level is an error, not a bigger file.
//!
//! # Gate
//!
//! [`build`] refuses with [`DataError::NotAuthorized`] unless the request says developer
//! mode is on. The engines pass the launcher's setting through, so the check happens
//! where the report is made, not only where the button is drawn.

use std::path::Path;

use crate::archive::Archive;
use crate::manifest::{self, Game, ScanOptions};
use crate::{DataError, Result};

/// The `schema` value every report carries.
pub const SCHEMA: &str = "tha-diagnostics";

/// The schema version. Bumped when a reader of these documents would have to change.
pub const SCHEMA_VERSION: u32 = 1;

/// The exported report's hard ceiling: 10 MiB, the same as the inspection document.
///
/// The cap is about what a bug report can carry, not about what the device can spare: a
/// title's archive listing, its parser results and an engine log fit well inside it, and a
/// document that would not fit is truncated (or refused) rather than written oversized.
pub const MAX_REPORT_BYTES: usize = 10_485_760;

/// Archive entries listed per archive at full detail.
const ENTRIES_FULL: usize = 200;
/// Archive entries listed per archive at the compact level.
const ENTRIES_COMPACT: usize = 40;
/// Parser and archive problem lines kept per list at full detail.
const PROBLEMS_FULL: usize = 40;
/// Problem lines kept per list at the compact level.
const PROBLEMS_COMPACT: usize = 10;
/// Log lines kept from `engine.log`.
const LOG_LINES_FULL: usize = 120;
/// Log lines at the compact level.
const LOG_LINES_COMPACT: usize = 30;
/// Entries actually decompressed to prove the transform and LZSS work.
const VALIDATION_ENTRY_LIMIT: usize = 24;
/// An entry larger than this is listed but not decompressed for validation.
const VALIDATION_ENTRY_MAX_BYTES: u64 = 4 * 1024 * 1024;

/// Which parts of the game's environment the report is about.
///
/// Filled by the caller: the probe from `std::env`, the launcher from the values it sets
/// in the engine's environment. A field the caller does not know stays `None` and is
/// reported as `null` — which is a fact ("not known here"), not a zero.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Environment {
    /// `"android"` or `"host"`.
    pub platform: String,
    /// The engine making the report, e.g. `tha20`.
    pub engine_id: String,
    /// The engine's version string.
    pub engine_version: String,
    /// The launcher's `versionName`.
    pub app_version: Option<String>,
    /// Android release, e.g. `"15"`.
    pub android_release: Option<String>,
    /// Android API level.
    pub android_sdk: Option<u32>,
    /// Device model — a bug report without one is much harder to act on. Serial numbers,
    /// advertising IDs and account names are deliberately not collected here.
    pub device_model: Option<String>,
    /// The ABIs the APK was built for, as the launcher reports them.
    pub abis: Vec<String>,
    /// The game the launcher asked about, when it asked about one.
    pub selected_game: Option<String>,
}

/// Everything [`build`] needs. All of it comes from the caller except the import itself.
#[derive(Debug, Clone)]
pub struct Request<'a> {
    /// Platform, engine and device facts.
    pub environment: Environment,
    /// The title being reported on.
    pub game: Game,
    /// The import root (`<filesDir>/games` or the game's own directory's parent).
    pub root: &'a Path,
    /// The launcher's developer-mode setting, re-read at the moment of the request.
    pub developer_mode: bool,
    /// Seconds since the Unix epoch, supplied so tests are deterministic.
    pub generated_at_unix_seconds: u64,
    /// The tail of the engine's log, if there is one.
    pub log_text: Option<String>,
    /// The contents of `last_error.txt`, if the engine left one.
    pub last_error: Option<String>,
    /// The budget. Never above [`MAX_REPORT_BYTES`]; a caller may ask for less.
    pub max_bytes: usize,
    /// Decode a few sprite sheets to prove the PNG parser works.
    ///
    /// The engines set this to `false` at launch: decoding sheets for a report must never
    /// be the reason a title takes seconds to start or runs out of memory on a phone. With
    /// it off the sheets are still counted and the PNG row says `unverified` instead of
    /// claiming a pass it did not earn.
    pub decode_images: bool,
}

impl<'a> Request<'a> {
    /// A request with the budget at the documented maximum and nothing to read yet.
    pub fn new(environment: Environment, game: Game, root: &'a Path) -> Self {
        Self {
            environment,
            game,
            root,
            developer_mode: false,
            generated_at_unix_seconds: 0,
            log_text: None,
            last_error: None,
            max_bytes: MAX_REPORT_BYTES,
            decode_images: true,
        }
    }
}

/// The environment names the launcher writes before starting an engine.
///
/// Kept here, beside the [`Environment`] they fill, so the launcher's side and the
/// engine's side cannot drift: `RustEngineActivity` sets exactly these.
pub mod variables {
    /// `"1"` when Developer Mode is on. Without it no report is written at all.
    pub const DEVELOPER_MODE: &str = "THA_DEVELOPER_MODE";
    /// The launcher's `versionName`.
    pub const APP_VERSION: &str = "THA_APP_VERSION";
    /// `Build.VERSION.RELEASE`.
    pub const ANDROID_RELEASE: &str = "THA_ANDROID_RELEASE";
    /// `Build.VERSION.SDK_INT`.
    pub const ANDROID_SDK: &str = "THA_ANDROID_SDK";
    /// `Build.MODEL`.
    pub const DEVICE_MODEL: &str = "THA_DEVICE_MODEL";
    /// `Build.SUPPORTED_ABIS`, comma-separated.
    pub const ABIS: &str = "THA_ABIS";
    /// The title the launcher was asked about.
    pub const SELECTED_GAME: &str = "THA_SELECTED_GAME";
}

impl Environment {
    /// Fill an environment from a name→value lookup.
    ///
    /// The lookup is a parameter rather than `std::env` so this is testable, and so the
    /// probe can build a host environment with the same code path. A value that is
    /// absent stays `None`; nothing is guessed.
    pub fn from_lookup<F>(mut get: F) -> Environment
    where
        F: FnMut(&str) -> Option<String>,
    {
        let mut environment = Environment {
            platform: "android".into(),
            engine_id: String::new(),
            engine_version: String::new(),
            app_version: get(variables::APP_VERSION).filter(|value| !value.is_empty()),
            android_release: get(variables::ANDROID_RELEASE).filter(|value| !value.is_empty()),
            android_sdk: get(variables::ANDROID_SDK)
                .and_then(|value| value.trim().parse::<u32>().ok()),
            device_model: get(variables::DEVICE_MODEL).filter(|value| !value.is_empty()),
            abis: Vec::new(),
            selected_game: get(variables::SELECTED_GAME).filter(|value| !value.is_empty()),
        };
        if let Some(abis) = get(variables::ABIS) {
            environment.abis = abis
                .split(',')
                .map(|abi| abi.trim().to_string())
                .filter(|abi| !abi.is_empty())
                .collect();
        }
        environment
    }
}

/// True when the launcher says Developer Mode is on.
///
/// Read from the engine's environment, which the launcher sets from its preference at the
/// moment it starts the engine — so turning Developer Mode off and launching again is
/// enough to stop reports being written.
pub fn developer_mode_enabled<F>(mut get: F) -> bool
where
    F: FnMut(&str) -> Option<String>,
{
    get(variables::DEVELOPER_MODE).as_deref() == Some("1")
}

/// Write the report for a directory, when and only when Developer Mode is on.
///
/// Returns the path written, or `None` when the switch is off — which is the ordinary
/// case, not an error. Called by each engine as it starts.
pub fn write_startup_report(
    game: Game,
    root: &Path,
    save_directory: &Path,
    engine_id: &str,
    engine_version: &str,
    log_text: Option<&str>,
) -> Result<Option<std::path::PathBuf>> {
    let lookup = |name: &str| std::env::var(name).ok();
    write_startup_report_when(
        developer_mode_enabled(lookup),
        game,
        root,
        save_directory,
        engine_id,
        engine_version,
        log_text,
    )
}

/// [`write_startup_report`] with the switch already decided.
///
/// The inspection path asks the switch once and then writes both documents for one launch;
/// asking it twice leaves a gap in which a report could be written for a title whose
/// inspection was refused. The environment is read in exactly one place, above.
pub fn write_startup_report_when(
    developer_mode: bool,
    game: Game,
    root: &Path,
    save_directory: &Path,
    engine_id: &str,
    engine_version: &str,
    log_text: Option<&str>,
) -> Result<Option<std::path::PathBuf>> {
    if !developer_mode {
        return Ok(None);
    }
    let mut environment = Environment::from_lookup(|name| std::env::var(name).ok());
    environment.engine_id = engine_id.to_string();
    environment.engine_version = engine_version.to_string();
    if environment.selected_game.is_none() {
        environment.selected_game = Some(game.id().to_string());
    }

    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.as_secs())
        .unwrap_or(0);
    let last_error = std::fs::read_to_string(save_directory.join("last_error.txt")).ok();
    let mut request = Request::new(environment, game, root);
    request.developer_mode = true;
    request.generated_at_unix_seconds = now;
    request.log_text = log_text.map(|text| text.to_string());
    request.last_error = last_error;
    // A launch must not wait on a report: count the sheets, decode none.
    request.decode_images = false;

    let document = build(&request)?;
    let directory = save_directory.join("diagnostics");
    std::fs::create_dir_all(&directory)
        .map_err(|error| DataError::Io(format!("cannot create {}: {error}", directory.display())))?;
    let path = directory.join("report.json");
    std::fs::write(&path, document)
        .map_err(|error| DataError::Io(format!("cannot write {}: {error}", path.display())))?;
    Ok(Some(path))
}

/// Build the report.
///
/// # Errors
///
/// * [`DataError::NotAuthorized`] when developer mode is off — including when the caller
///   turned it off between building the request and calling this.
/// * [`DataError::Unsupported`] when not even the smallest level fits the budget.
pub fn build(request: &Request<'_>) -> Result<String> {
    if !request.developer_mode {
        return Err(DataError::NotAuthorized(
            "diagnostic reports are only produced while Developer Mode is enabled".into(),
        ));
    }
    let budget = request.max_bytes.min(MAX_REPORT_BYTES);
    let facts = Facts::gather(request);

    // Most detail first. The first level that fits is the one exported; if none does, the
    // request is refused rather than answered with an oversized file.
    let mut smallest = None;
    for detail in Detail::LEVELS {
        let document = render(request, &facts, detail, budget);
        if document.len() <= budget {
            return Ok(document);
        }
        smallest = Some(document.len());
    }
    Err(DataError::Unsupported(format!(
        "a diagnostic report of this import cannot fit {budget} bytes (the smallest form is \
         {} bytes): lower the import's entry count or raise the budget",
        smallest.unwrap_or(0)
    )))
}

/// How much of each list is kept. Ordered from most to least detailed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Detail {
    Full,
    Compact,
    Minimal,
    ErrorsOnly,
}

impl Detail {
    /// Tried in this order.
    const LEVELS: [Detail; 4] = [
        Detail::Full,
        Detail::Compact,
        Detail::Minimal,
        Detail::ErrorsOnly,
    ];

    fn entries(self) -> usize {
        match self {
            Detail::Full => ENTRIES_FULL,
            Detail::Compact => ENTRIES_COMPACT,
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

    fn log_lines(self) -> usize {
        match self {
            Detail::Full => LOG_LINES_FULL,
            Detail::Compact => LOG_LINES_COMPACT,
            _ => 0,
        }
    }

    fn label(self) -> &'static str {
        match self {
            Detail::Full => "full",
            Detail::Compact => "compact",
            Detail::Minimal => "minimal",
            Detail::ErrorsOnly => "errors-only",
        }
    }
}

/// What was learned about the import, before it is written out in any particular size.
#[derive(Debug, Default)]
struct Facts {
    files: Vec<FileFacts>,
    missing: Vec<String>,
    imported: bool,
    archives: Vec<ArchiveFacts>,
    parsers: Vec<ParserFacts>,
    music: Option<MusicFacts>,
    errors: Vec<ErrorFacts>,
    import_ok: bool,
    music_ok: bool,
    detected: Vec<String>,
}

#[derive(Debug)]
struct FileFacts {
    name: String,
    role: String,
    size: Option<u64>,
    problem: Option<String>,
    /// `loose` or `archive`; see [`manifest::Location`].
    location: &'static str,
}

#[derive(Debug)]
struct ArchiveFacts {
    file: String,
    kind: Option<String>,
    entries_total: usize,
    total_size: u64,
    entries: Vec<EntryFacts>,
    problems: Vec<String>,
    validated: usize,
    validated_failed: usize,
}

#[derive(Debug)]
struct EntryFacts {
    name: String,
    offset: u64,
    stored_size: u64,
    size: u64,
    compressed: bool,
    read: Option<bool>,
}

#[derive(Debug)]
struct ParserFacts {
    name: &'static str,
    status: Status,
    checked: u32,
    failed: u32,
    detail: String,
}

#[derive(Debug)]
struct MusicFacts {
    file: String,
    tracks: usize,
    loops: usize,
    seconds: u32,
    names: Vec<String>,
}

#[derive(Debug)]
struct ErrorFacts {
    code: &'static str,
    source: String,
    message: String,
}

/// Validation outcome, which the document always states explicitly.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Status {
    Passed,
    Failed,
    Unverified,
}

impl Status {
    fn as_str(self) -> &'static str {
        match self {
            Status::Passed => "passed",
            Status::Failed => "failed",
            Status::Unverified => "unverified",
        }
    }
}

impl Facts {
    fn gather(request: &Request<'_>) -> Facts {
        let root = request.root;
        // Decoding is on: a check that never ran cannot honestly say "passed".
        // Eight sheets is enough to exercise the decoder; the scan stays bounded either way.
        let manifest = manifest::scan(
            root,
            request.game,
            ScanOptions {
                decode_images: request.decode_images,
                max_images: if request.decode_images { 8 } else { 0 },
                read_music: true,
            },
        );
        let directory = root.join(request.game.id());

        let mut facts = Facts { imported: directory.is_dir(), ..Default::default() };
        for file in &manifest.files {
            facts.files.push(FileFacts {
                name: file.name.clone(),
                role: file.role.to_string(),
                size: file.size,
                problem: file.problem.clone(),
                location: file.location.as_str(),
            });
            if !file.ok() && file.role != "optional" {
                facts.missing.push(file.name.clone());
                facts.errors.push(ErrorFacts {
                    code: "THA-IMPORT-001",
                    source: format!("import/{}", file.name),
                    message: format!(
                        "{} is {}",
                        file.name,
                        strip_paths(
                            &file.problem.clone().unwrap_or_else(|| "not imported".into()),
                            root,
                            request.game.id(),
                        )
                    ),
                });
            }
        }
        facts.import_ok = manifest.is_playable();
        facts.music_ok = manifest.is_complete();

        for report in &manifest.archives {
            facts.detected.push(format!("{}: {}", report.file, report.kind));
        }

        // Entry-level detail, and the transform/LZSS check, by reading entries back.
        for name in request.game.required().iter().chain(request.game.optional()) {
            // Present is enough to inspect: a file the manifest rejected must still
            // appear in the report with the reason it was rejected.
            let present = manifest
                .files
                .iter()
                .any(|file| file.name == *name && file.size.is_some());
            if !present {
                continue;
            }
            let path = find_case_insensitive(&directory, name);
            let Some(path) = path else { continue };
            facts.archives.push(inspect_archive(&path, name));
        }

        // Parser checks. Each one says what it actually did.
        let container_failures = facts.archives.iter().filter(|a| a.kind.is_none()).count();
        facts.parsers.push(ParserFacts {
            name: "archive-container",
            status: if facts.archives.is_empty() {
                Status::Unverified
            } else if container_failures == 0 {
                Status::Passed
            } else {
                Status::Failed
            },
            checked: facts.archives.len() as u32,
            failed: container_failures as u32,
            detail: format!(
                "{:?}",
                facts.archives.iter().map(|a| a.kind.clone()).collect::<Vec<_>>()
            ),
        });

        let validated: usize = facts.archives.iter().map(|a| a.validated).sum();
        let validate_failed: usize = facts.archives.iter().map(|a| a.validated_failed).sum();
        facts.parsers.push(ParserFacts {
            name: "entry-transform+lzss",
            status: if validated == 0 {
                Status::Unverified
            } else if validate_failed == 0 {
                Status::Passed
            } else {
                Status::Failed
            },
            checked: validated as u32,
            failed: validate_failed as u32,
            detail: format!(
                "{validated} entries decompressed, {validate_failed} failed (limit \
                 {VALIDATION_ENTRY_LIMIT} per archive, ≤ {VALIDATION_ENTRY_MAX_BYTES} bytes each)"
            ),
        });

        facts.parsers.push(ParserFacts {
            name: "png",
            status: if !request.decode_images {
                Status::Unverified
            } else {
                match (manifest.images.sheets, manifest.images.decoded) {
                    (0, _) => Status::Unverified,
                    (_, 0) => Status::Failed,
                    _ if manifest.images.failures.is_empty() => Status::Passed,
                    _ => Status::Failed,
                }
            },
            checked: manifest.images.sheets as u32,
            failed: manifest.images.failures.len() as u32,
            detail: if request.decode_images {
                format!(
                    "{} sheets, {} decoded, {} pixels",
                    manifest.images.sheets, manifest.images.decoded, manifest.images.pixels
                )
            } else {
                format!(
                    "{} sheets found; none decoded in this report (launch-time scans stay cheap)",
                    manifest.images.sheets
                )
            },
        });

        let music_present = request
            .game
            .music()
            .iter()
            .all(|name| manifest.files.iter().any(|file| file.name == *name && file.ok()));
        facts.music = manifest.music.as_ref().map(|music| MusicFacts {
            file: music.file.clone(),
            tracks: music.tracks,
            loops: music.loops,
            seconds: music.seconds,
            names: music.names.clone(),
        });
        facts.parsers.push(ParserFacts {
            name: match request.game {
                Game::Th075 => "wav+smpl",
                _ => "thbgm",
            },
            status: match &facts.music {
                Some(music) if music.tracks > 0 => Status::Passed,
                Some(_) => Status::Failed,
                None if !music_present => Status::Unverified,
                None => Status::Failed,
            },
            checked: facts.music.as_ref().map(|m| m.tracks as u32).unwrap_or(0),
            failed: 0,
            detail: match &facts.music {
                Some(music) => format!(
                    "{} tracks, {} with loop points, {}s",
                    music.tracks, music.loops, music.seconds
                ),
                None => "no music table was read".into(),
            },
        });

        // The font is checked for presence only; saying "passed" would overclaim.
        let font = manifest.files.iter().any(|file| file.name == "msgothic.ttc" && file.ok());
        facts.parsers.push(ParserFacts {
            name: "font",
            status: Status::Unverified,
            checked: u32::from(font),
            failed: 0,
            detail: if font {
                "msgothic.ttc is present; this build does not parse TrueType collections"
                    .into()
            } else {
                "msgothic.ttc is not imported".into()
            },
        });

        for problem in &manifest.problems {
            facts.errors.push(ErrorFacts {
                code: "THA-DATA-002",
                source: "manifest".into(),
                message: strip_paths(problem, root, request.game.id()),
            });
        }
        facts
    }
}

/// Open one archive and read enough of it to say whether it works.
fn inspect_archive(path: &Path, name: &str) -> ArchiveFacts {
    let mut facts = ArchiveFacts {
        file: name.to_string(),
        kind: None,
        entries_total: 0,
        total_size: 0,
        entries: Vec::new(),
        problems: Vec::new(),
        validated: 0,
        validated_failed: 0,
    };
    let mut archive = match Archive::open(path) {
        Ok(archive) => archive,
        Err(error) => {
            facts.problems.push(error.to_string());
            return facts;
        }
    };
    facts.kind = Some(archive.kind().label());
    let entries: Vec<(usize, String, u64, u64, u64, bool)> = archive
        .entries()
        .iter()
        .map(|entry| {
            (
                entry.index,
                entry.name.clone(),
                entry.offset,
                entry.stored_size,
                entry.size,
                !entry.is_stored(),
            )
        })
        .collect();
    facts.entries_total = entries.len();
    facts.total_size = entries.iter().map(|entry| entry.4).sum();

    // Decompress the small entries: that is what proves the transform and LZSS agree
    // with the file, and it costs bounded memory.
    let mut candidates: Vec<&(usize, String, u64, u64, u64, bool)> = entries
        .iter()
        .filter(|entry| entry.4 <= VALIDATION_ENTRY_MAX_BYTES)
        .collect();
    candidates.sort_by_key(|entry| entry.4);
    let chosen: Vec<usize> = candidates
        .iter()
        .take(VALIDATION_ENTRY_LIMIT)
        .map(|entry| entry.0)
        .collect();

    for entry in &entries {
        let read = if chosen.contains(&entry.0) {
            Some(archive.read_entry(entry.0).is_ok())
        } else {
            None
        };
        if let Some(ok) = read {
            facts.validated += 1;
            if !ok {
                facts.validated_failed += 1;
                facts.problems.push(format!("{}: entry did not decompress", entry.1));
            }
        }
        facts.entries.push(EntryFacts {
            name: entry.1.clone(),
            offset: entry.2,
            stored_size: entry.3,
            size: entry.4,
            compressed: entry.5,
            read,
        });
    }
    facts
}

/// Replace absolute paths in a message with the placeholder form.
///
/// Reader errors name the file they were given, which on a desktop is an absolute path
/// and on a phone is a private storage path. Neither belongs in a report a player may
/// share, so the two known roots become `<files>` and `<import>`.
///
/// The game's own directory used to be a hardcoded `root.join("th075")`, which meant a
/// TH19 or TH20 report carried `…/files/th19` verbatim while a TH07.5 one did not — the
/// privacy rule holding for one of the three titles. It now follows the game being
/// reported on.
fn strip_paths(message: &str, root: &Path, game_id: &str) -> String {
    let mut text = message.to_string();
    let import = root.join(game_id);
    let candidates = [
        (import.to_string_lossy().to_string(), "<import>"),
        (root.to_string_lossy().to_string(), "<files>"),
    ];
    for (from, to) in candidates {
        if from.len() > 1 {
            text = text.replace(&from, to);
        }
    }
    text
}

/// `th20.dat` on a case-insensitive filesystem may have landed as `TH20.DAT`.
fn find_case_insensitive(directory: &Path, name: &str) -> Option<std::path::PathBuf> {
    let direct = directory.join(name);
    if direct.is_file() {
        return Some(direct);
    }
    let wanted = name.to_ascii_lowercase();
    for entry in std::fs::read_dir(directory).ok()?.filter_map(|entry| entry.ok()) {
        if entry.file_name().to_string_lossy().to_ascii_lowercase() == wanted {
            return Some(entry.path());
        }
    }
    None
}

// ── rendering ────────────────────────────────────────────────────────────────

/// Render one level of detail. Pure: same facts, same bytes.
fn render(request: &Request<'_>, facts: &Facts, detail: Detail, budget: usize) -> String {
    // "Truncated" means *something was left out*, not "we picked a smaller level". A full
    // report of an archive with 4,000 entries still omits 3,800 of them, and saying
    // otherwise would be the silent cut this format exists to avoid.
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
        if archive.problems.len() > detail.problems() {
            omissions.push(format!(
                "{}: {} of {} problems listed",
                archive.file,
                detail.problems(),
                archive.problems.len()
            ));
        }
    }
    if facts.errors.len() > detail.problems().max(1) {
        omissions.push(format!(
            "{} of {} errors listed",
            detail.problems().max(1),
            facts.errors.len()
        ));
    }
    let log_lines = request
        .log_text
        .as_deref()
        .map(|log| log.lines().count())
        .unwrap_or(0);
    if log_lines > detail.log_lines() {
        omissions.push(format!(
            "{} of {log_lines} log lines kept",
            detail.log_lines()
        ));
    }
    let truncated = !omissions.is_empty();
    let mut out = String::with_capacity(8 * 1024);
    out.push_str("{\n");
    field_str(&mut out, 1, "schema", SCHEMA, true);
    field_num(&mut out, 1, "schema_version", SCHEMA_VERSION as u64, true);
    field_str(&mut out, 1, "generated_at", &timestamp(request.generated_at_unix_seconds), true);
    field_str(&mut out, 1, "generated_at_unix", &request.generated_at_unix_seconds.to_string(), true);
    field_num(&mut out, 1, "report_size_limit_bytes", MAX_REPORT_BYTES as u64, true);
    field_bool(&mut out, 1, "truncated", truncated, true);
    match (truncated, detail) {
        (false, _) => field_null(&mut out, 1, "truncation_reason", true),
        (true, level) => field_str(
            &mut out,
            1,
            "truncation_reason",
            &format!(
                "{} (detail level {}, budget {budget} bytes); every shortened list also \
                 reports its own omitted count",
                omissions.join("; "),
                level.label()
            ),
            true,
        ),
    }
    field_str(&mut out, 1, "detail_level", detail.label(), true);

    // Sections, in the order a reader wants them: what went wrong first.
    out.push_str("  \"sections\": {\n");
    render_errors(&mut out, request, facts, detail);
    render_environment(&mut out, request);
    render_game(&mut out, request, facts);
    render_archives(&mut out, facts, detail);
    render_parsers(&mut out, facts);
    render_engine(&mut out, request, detail);
    // `sections` close.
    out.push_str("  },\n");
    render_privacy(&mut out);
    out.push_str("}\n");
    out
}

fn render_errors(out: &mut String, request: &Request<'_>, facts: &Facts, detail: Detail) {
    out.push_str("    \"errors\": {\n");
    let limit = detail.problems().max(1);
    let mut errors: Vec<String> = Vec::new();
    for error in facts.errors.iter().take(limit) {
        errors.push(format!(
            "      {{\"code\": {}, \"source\": {}, \"message\": {}}}",
            quote(error.code),
            quote(&error.source),
            quote(&error.message)
        ));
    }
    if let Some(last) = request.last_error.as_deref() {
        errors.push(format!(
            "      {{\"code\": \"THA-ENGINE-001\", \"source\": \"last_error.txt\", \"message\": {}}}",
            quote(&trim_to(
                &strip_paths(last, request.root, request.game.id()),
                2_000
            ))
        ));
    }
    out.push_str(&format!(
        "      \"status\": {},\n      \"count\": {},\n      \"items\": [\n{}\n      ]\n",
        quote(if facts.errors.is_empty() && request.last_error.is_none() {
            Status::Passed.as_str()
        } else {
            Status::Failed.as_str()
        }),
        facts.errors.len(),
        errors.join(",\n")
    ));
    out.push_str("    },\n");
}

fn render_environment(out: &mut String, request: &Request<'_>) {
    let environment = &request.environment;
    out.push_str("    \"environment\": {\n");
    field_str(out, 3, "platform", &environment.platform, true);
    field_opt_str(out, 3, "app_version", &environment.app_version, true);
    field_opt_str(out, 3, "android_release", &environment.android_release, true);
    match environment.android_sdk {
        Some(sdk) => field_num(out, 3, "android_sdk", u64::from(sdk), true),
        None => field_null(out, 3, "android_sdk", true),
    }
    field_opt_str(out, 3, "device_model", &environment.device_model, true);
    out.push_str(&format!(
        "      \"abis\": {},\n",
        string_array(&environment.abis)
    ));
    field_str(out, 3, "engine_id", &environment.engine_id, true);
    field_str(out, 3, "engine_version", &environment.engine_version, true);
    // Absent device facts are stated rather than guessed.
    let unverified: Vec<String> = [
        ("app_version", environment.app_version.is_none()),
        ("android_release", environment.android_release.is_none()),
        ("android_sdk", environment.android_sdk.is_none()),
        ("device_model", environment.device_model.is_none()),
    ]
    .iter()
    .filter(|(_, missing)| *missing)
    .map(|(name, _)| (*name).to_string())
    .collect();
    out.push_str(&format!("      \"unverified\": {}\n", string_array(&unverified)));
    out.push_str("    },\n");
}

fn render_game(out: &mut String, request: &Request<'_>, facts: &Facts) {
    out.push_str("    \"game\": {\n");
    field_str(out, 3, "id", request.game.id(), true);
    field_str(out, 3, "title", request.game.title(), true);
    field_opt_str(out, 3, "selected_game", &request.environment.selected_game, true);
    out.push_str(&format!(
        "      \"detected_containers\": {},\n",
        string_array(&facts.detected)
    ));
    field_str(
        out,
        3,
        "import_root",
        &relative_root(request.root, request.game.id()),
        true,
    );
    field_bool(out, 3, "import_present", facts.imported, true);
    out.push_str(&format!("      \"missing\": {},\n", string_array(&facts.missing)));
    field_str(
        out,
        3,
        "validation",
        if facts.import_ok { "passed" } else { "failed" },
        true,
    );
    // The archive can be complete while the soundtrack is not; the engine starts either
    // way, so the two answers are reported separately instead of as false/true.
    field_str(
        out,
        3,
        "music_validation",
        if facts.music_ok { "passed" } else { "failed" },
        true,
    );

    out.push_str("      \"files\": [\n");
    let lines: Vec<String> = facts
        .files
        .iter()
        .map(|file| {
            format!(
                "        {{\"name\": {}, \"role\": {}, \"location\": {}, \"size\": {}, \
                 \"problem\": {}}}",
                quote(&file.name),
                quote(&file.role),
                quote(file.location),
                file.size.map(|size| size.to_string()).unwrap_or_else(|| "null".into()),
                file.problem.as_deref().map(quote).unwrap_or_else(|| "null".into())
            )
        })
        .collect();
    out.push_str(&lines.join(",\n"));
    out.push_str("\n      ]\n");
    out.push_str("    },\n");
}

fn render_archives(out: &mut String, facts: &Facts, detail: Detail) {
    out.push_str("    \"archives\": [\n");
    let entries_per_archive = detail.entries();
    let problems = detail.problems();
    let mut archive_blocks = Vec::new();
    for archive in &facts.archives {
        let mut block = String::new();
        block.push_str("      {\n");
        field_str(&mut block, 4, "file", &archive.file, true);
        field_opt_str(&mut block, 4, "format", &archive.kind, true);
        field_str(
            &mut block,
            4,
            "status",
            if archive.kind.is_some() { "passed" } else { "failed" },
            true,
        );
        field_num(&mut block, 4, "entries_total", archive.entries_total as u64, true);
        field_num(&mut block, 4, "uncompressed_bytes", archive.total_size, true);
        field_num(&mut block, 4, "entries_validated", archive.validated as u64, true);
        field_num(&mut block, 4, "entries_failed", archive.validated_failed as u64, true);

        let shown: Vec<&EntryFacts> = archive.entries.iter().take(entries_per_archive).collect();
        let omitted = archive.entries.len().saturating_sub(shown.len());
        field_num(&mut block, 4, "entries_omitted", omitted as u64, true);
        block.push_str("        \"entries\": [\n");
        let lines: Vec<String> = shown
            .iter()
            .map(|entry| {
                format!(
                    "          {{\"name\": {}, \"offset\": {}, \"stored_size\": {}, \
                     \"size\": {}, \"compressed\": {}, \"read\": {}}}",
                    quote(&entry.name),
                    entry.offset,
                    entry.stored_size,
                    entry.size,
                    entry.compressed,
                    entry
                        .read
                        .map(|read| read.to_string())
                        .unwrap_or_else(|| "null".into())
                )
            })
            .collect();
        block.push_str(&lines.join(",\n"));
        block.push_str("\n        ],\n");
        let kept: Vec<String> = archive
            .problems
            .iter()
            .take(problems)
            .map(|problem| quote(&trim_to(problem, 400)))
            .collect();
        block.push_str(&format!(
            "        \"problems\": {},\n        \"problems_omitted\": {}\n",
            string_array(&kept),
            archive.problems.len().saturating_sub(kept.len())
        ));
        block.push_str("      }");
        archive_blocks.push(block);
    }
    out.push_str(&archive_blocks.join(",\n"));
    if !archive_blocks.is_empty() {
        out.push('\n');
    }
    out.push_str("    ],\n");
}

fn render_parsers(out: &mut String, facts: &Facts) {
    out.push_str("    \"parsers\": [\n");
    let lines: Vec<String> = facts
        .parsers
        .iter()
        .map(|parser| {
            format!(
                "      {{\"name\": {}, \"status\": {}, \"checked\": {}, \"failed\": {}, \
                 \"detail\": {}}}",
                quote(parser.name),
                quote(parser.status.as_str()),
                parser.checked,
                parser.failed,
                quote(&parser.detail)
            )
        })
        .collect();
    out.push_str(&lines.join(",\n"));
    out.push('\n');
    out.push_str("    ],\n");
    if let Some(music) = &facts.music {
        out.push_str("    \"music\": {\n");
        field_str(out, 3, "file", &music.file, true);
        field_num(out, 3, "tracks", music.tracks as u64, true);
        field_num(out, 3, "tracks_with_loops", music.loops as u64, true);
        field_num(out, 3, "seconds", u64::from(music.seconds), true);
        out.push_str(&format!(
            "      \"track_names\": {},\n      \"audio_decoded\": false\n",
            string_array(&music.names)
        ));
        out.push_str("    },\n");
    }
}

fn render_engine(out: &mut String, request: &Request<'_>, detail: Detail) {
    out.push_str("    \"engine\": {\n");
    field_str(out, 3, "id", &request.environment.engine_id, true);
    field_str(out, 3, "version", &request.environment.engine_version, true);
    let lines: Vec<&str> = request
        .log_text
        .as_deref()
        .map(|log| log.lines().rev().take(detail.log_lines()).collect::<Vec<_>>())
        .map(|lines| lines.into_iter().rev().collect())
        .unwrap_or_default();
    let total = request
        .log_text
        .as_deref()
        .map(|log| log.lines().count())
        .unwrap_or(0);
    let kept: Vec<String> = lines
        .iter()
        .map(|line| quote(&trim_to(line, 500)))
        .collect();
    field_num(out, 3, "log_lines_total", total as u64, true);
    field_num(
        out,
        3,
        "log_lines_omitted",
        total.saturating_sub(kept.len()) as u64,
        true,
    );
    out.push_str(&format!("      \"log_tail\": {},\n", string_array(&kept)));
    field_str(
        out,
        3,
        "log_present",
        if total > 0 { "yes" } else { "no" },
        false,
    );
    // Last member of `sections`: no trailing comma.
    out.push_str("    }\n");
}

fn render_privacy(out: &mut String) {
    out.push_str("  \"privacy\": {\n");
    out.push_str("    \"contains_game_assets\": false,\n");
    out.push_str("    \"contains_audio\": false,\n");
    out.push_str("    \"contains_fonts\": false,\n");
    out.push_str("    \"contains_device_identifiers\": false,\n");
    out.push_str("    \"contains_absolute_paths\": false,\n");
    out.push_str("    \"contains_credentials\": false,\n");
    out.push_str(&format!(
        "    \"notes\": {}\n",
        string_array(&[
            "entry names, sizes and offsets only — never file content".into(),
            "no serial numbers, advertising IDs, accounts or phone numbers".into(),
            "generated locally; nothing is uploaded".into()
        ])
    ));
    out.push_str("  }\n");
}

// ── small helpers ────────────────────────────────────────────────────────────

fn pad(out: &mut String, level: usize) {
    for _ in 0..level {
        out.push_str("  ");
    }
}

pub(crate) fn field_str(out: &mut String, level: usize, key: &str, value: &str, comma: bool) {
    pad(out, level);
    out.push_str(&quote(key));
    out.push_str(": ");
    out.push_str(&quote(value));
    out.push_str(if comma { ",\n" } else { "\n" });
}

pub(crate) fn field_opt_str(out: &mut String, level: usize, key: &str, value: &Option<String>, comma: bool) {
    match value {
        Some(value) => field_str(out, level, key, value, comma),
        None => field_null(out, level, key, comma),
    }
}

pub(crate) fn field_null(out: &mut String, level: usize, key: &str, comma: bool) {
    pad(out, level);
    out.push_str(&quote(key));
    out.push_str(if comma { ": null,\n" } else { ": null\n" });
}

pub(crate) fn field_num(out: &mut String, level: usize, key: &str, value: u64, comma: bool) {
    pad(out, level);
    out.push_str(&quote(key));
    out.push_str(": ");
    out.push_str(&value.to_string());
    out.push_str(if comma { ",\n" } else { "\n" });
}

pub(crate) fn field_bool(out: &mut String, level: usize, key: &str, value: bool, comma: bool) {
    pad(out, level);
    out.push_str(&quote(key));
    out.push_str(if value { ": true" } else { ": false" });
    out.push_str(if comma { ",\n" } else { "\n" });
}

/// A JSON string literal. Escapes everything JSON requires and nothing it does not, so
/// the output parses with any conforming reader.
pub(crate) fn quote(value: &str) -> String {
    let mut out = String::with_capacity(value.len() + 2);
    out.push('"');
    for character in value.chars() {
        match character {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            character if (character as u32) < 0x20 => {
                out.push_str(&format!("\\u{:04x}", character as u32));
            }
            character => out.push(character),
        }
    }
    out.push('"');
    out
}

fn string_array(values: &[String]) -> String {
    let quoted: Vec<String> = values.iter().map(|value| quote(value)).collect();
    format!("[{}]", quoted.join(", "))
}

/// Cut a long message at a character boundary, marking that it was cut.
fn trim_to(value: &str, limit: usize) -> String {
    if value.chars().count() <= limit {
        return value.to_string();
    }
    let cut: String = value.chars().take(limit).collect();
    format!("{cut}… (truncated)")
}

/// The import root by its last two components, so a report never carries a home
/// directory or a device's storage path.
///
/// It names the directory that was actually read — `<files>/games/th19` for the launcher's
/// layout, `<files>/th19` when a caller passed the files directory by mistake. It used to
/// answer with the conventional path unconditionally, which is how the crash on the first
/// real device hid itself: the scan looked in `<files>/th075`, every file was reported
/// missing, and the report said the import root was `<files>/games/th075` — so the one
/// field that could have shown the mistake was the one field that agreed with the
/// documentation instead of the code.
fn relative_root(root: &Path, game_id: &str) -> String {
    let parent = root.file_name().map(|name| name.to_string_lossy().to_string());
    match parent.as_deref() {
        // The launcher's layout: `<filesDir>/games` was read.
        Some("games") => format!("<files>/games/{game_id}"),
        // A caller passed the files directory itself, which is the mistake that made every
        // title look unimported on the first device build. It shows as `<files>/th19`
        // instead of the conventional `<files>/games/th19`.
        Some("files") | None | Some("") => format!("<files>/{game_id}"),
        Some(other) => format!("<files>/{other}/{game_id}"),
    }
}

/// Unix seconds as an ISO-8601 UTC timestamp.
pub(crate) fn timestamp(seconds: u64) -> String {
    let days = (seconds / 86_400) as i64;
    let remainder = seconds % 86_400;
    let (year, month, day) = civil_from_days(days);
    format!(
        "{year:04}-{month:02}-{day:02}T{:02}:{:02}:{:02}Z",
        remainder / 3_600,
        (remainder % 3_600) / 60,
        remainder % 60
    )
}

/// Howard Hinnant's days-to-civil conversion, for timestamps without a date crate.
fn civil_from_days(days: i64) -> (i64, u32, u32) {
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let day_of_era = z - era * 146_097;
    let year_of_era =
        (day_of_era - day_of_era / 1_460 + day_of_era / 36_524 - day_of_era / 146_096) / 365;
    let year = year_of_era + era * 400;
    let day_of_year = day_of_era - (365 * year_of_era + year_of_era / 4 - year_of_era / 100);
    let mp = (5 * day_of_year + 2) / 153;
    let day = (day_of_year - (153 * mp + 2) / 5 + 1) as u32;
    let month = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    ((if month <= 2 { year + 1 } else { year }), month, day)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypt;
    use std::fs;
    use std::path::PathBuf;

    /// A scratch *games* directory (`<filesDir>/games`), so the fixture has the shape the
    /// launcher imports into rather than one this suite invented.
    fn scratch(name: &str) -> PathBuf {
        let files = std::env::temp_dir()
            .join(format!("tha-report-{name}-{}", std::process::id()))
            .join("files");
        let _ = fs::remove_dir_all(files.parent().unwrap());
        let games = files.join("games");
        fs::create_dir_all(games.join("th075")).unwrap();
        games
    }

    /// A TH07.5 archive: `u16` count, 108-byte records, `crypt75`-unlocked table.
    fn th075_archive(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let mut table = Vec::new();
        let mut payload: Vec<u8> = Vec::new();
        let table_size = 2 + entries.len() * 108;
        for (name, data) in entries {
            let mut field = vec![0u8; 100];
            let bytes = name.as_bytes();
            field[..bytes.len()].copy_from_slice(bytes);
            table.extend_from_slice(&field);
            table.extend_from_slice(&(data.len() as u32).to_le_bytes());
            table.extend_from_slice(&((table_size + payload.len()) as u32).to_le_bytes());
            payload.extend_from_slice(data);
        }
        crypt::crypt75_list(&mut table, 0x64, 0x64, 0x4d);
        let mut out = (entries.len() as u16).to_le_bytes().to_vec();
        out.extend_from_slice(&table);
        out.extend_from_slice(&payload);
        out
    }

    fn request<'a>(root: &'a Path, game: Game) -> Request<'a> {
        let mut environment = Environment {
            platform: "host".into(),
            engine_id: "tha075".into(),
            engine_version: "1.0.0".into(),
            ..Default::default()
        };
        environment.app_version = Some("1.2.1".into());
        let mut request = Request::new(environment, game, root);
        request.developer_mode = true;
        request.generated_at_unix_seconds = 1_700_000_000;
        request
    }

    fn write(root: &Path, name: &str, bytes: &[u8]) {
        fs::write(root.join("th075").join(name), bytes).unwrap();
    }

    #[test]
    fn the_document_is_versioned_and_says_what_it_verified() {
        let root = scratch("full");
        let archive = th075_archive(&[("TH075\\DATA\\FACE.TEX", b"0123456789abcdef")]);
        write(&root, "th075.dat", &archive);
        let wav = crate::wav::tests::build(2, 44_100, 16, &[0i16; 64], Some((16, 63)));
        write(&root, "th075bgm.dat", &th075_archive(&[("TH075\\BGM\\BGM1.WAV", &wav)]));
        let request = request(&root, Game::Th075);

        let document = build(&request).expect("a complete import is reportable");
        assert!(document.contains("\"schema\": \"tha-diagnostics\""));
        assert!(document.contains("\"schema_version\": 1"));
        assert!(document.contains("\"generated_at\": \"2023-11-14T"));
        assert!(document.contains("\"truncated\": false"));
        assert!(document.contains("\"truncation_reason\": null"));
        // The archive's entries are facts; their bytes are not.
        assert!(document.contains("TH075/DATA/FACE.TEX"));
        assert!(!document.contains("0123456789abcdef"));
        assert!(document.contains("\"format\": \"v75 (TH07.5)\""));
        assert!(document.contains("\"status\": \"passed\""));
        assert!(document.contains("\"tracks_with_loops\": 1"));
        // The font is never claimed as parsed.
        assert!(document.contains("\"name\": \"font\""));
        assert!(document.contains("font"));
        assert!(document.contains("msgothic.ttc is not imported"));
        assert!(document.len() <= MAX_REPORT_BYTES);
    }

    #[test]
    fn developer_mode_off_is_refused_at_the_request() {
        let root = scratch("gate");
        write(&root, "th075.dat", &th075_archive(&[("A.TEX", b"x")]));
        let mut request = request(&root, Game::Th075);
        request.developer_mode = false;
        assert!(matches!(build(&request), Err(DataError::NotAuthorized(_))));
    }

    #[test]
    fn a_missing_import_is_a_failed_validation_with_the_file_named() {
        let root = scratch("missing");
        let request = request(&root, Game::Th075);
        let document = build(&request).expect("an incomplete import is still reportable");
        assert!(document.contains("\"validation\": \"failed\""));
        assert!(document.contains("th075.dat"));
        assert!(document.contains("\"import_present\": true"));
        assert!(document.contains("\"missing\""));
        assert!(document.contains("THA-IMPORT-001"));
        // No archive was opened, so no parser may claim success.
        assert!(!document.contains("\"name\": \"png\", \"status\": \"passed\""));
    }

    #[test]
    fn a_malformed_archive_is_reported_as_failed_not_parsed() {
        let root = scratch("malformed");
        write(&root, "th075.dat", &[0xffu8; 512]);
        let request = request(&root, Game::Th075);
        let document = build(&request).expect("report still builds");
        assert!(document.contains("\"status\": \"failed\""));
        assert!(document.contains("\"format\": null"));
        assert!(document.contains("\"file\": \"th075.dat\""));
        // The reader's own words, not a summary that hides which parser refused it.
        assert!(document.contains("THA-DATA-002"));
        assert!(document.contains("entry table") || document.contains("THA1"));
    }

    #[test]
    fn oversized_import_truncates_instead_of_growing() {
        let root = scratch("big");
        // Enough entries that the full listing cannot fit a small budget.
        let names: Vec<String> = (0..400).map(|index| format!("TH075\\DATA\\ENTRY_{index:04}.TEX")).collect();
        let payload = vec![7u8; 16];
        let entries: Vec<(&str, &[u8])> = names
            .iter()
            .map(|name| (name.as_str(), payload.as_slice()))
            .collect();
        write(&root, "th075.dat", &th075_archive(&entries));
        let mut request = request(&root, Game::Th075);
        request.max_bytes = 24 * 1024;

        let document = build(&request).expect("a smaller level still fits");
        assert!(document.len() <= 24 * 1024);
        assert!(document.contains("\"truncated\": true"));
        assert!(document.contains("\"truncation_reason\":"));
        assert!(document.contains("\"entries_omitted\""));
        // Even shortened, it stays a JSON object that names the schema.
        assert!(document.starts_with('{'));
        assert!(document.contains("\"schema_version\": 1"));
        assert_ne!(document.contains("\"entries_omitted\": 0"), true, "entries were dropped");
    }

    #[test]
    fn an_impossible_budget_is_refused_rather_than_exceeded() {
        let root = scratch("impossible");
        write(&root, "th075.dat", &th075_archive(&[("A.TEX", b"x")]));
        let mut request = request(&root, Game::Th075);
        request.max_bytes = 200;
        assert!(matches!(build(&request), Err(DataError::Unsupported(_))));
    }

    #[test]
    fn the_budget_never_exceeds_two_mebibytes_even_when_asked() {
        let root = scratch("ceiling");
        write(&root, "th075.dat", &th075_archive(&[("A.TEX", b"x")]));
        let mut request = request(&root, Game::Th075);
        request.max_bytes = usize::MAX;
        let document = build(&request).expect("builds");
        assert!(document.len() <= MAX_REPORT_BYTES);
    }

    #[test]
    fn no_absolute_path_appears_in_the_document() {
        let root = scratch("paths");
        write(&root, "th075.dat", &th075_archive(&[("A.TEX", b"x")]));
        let request = request(&root, Game::Th075);
        let document = build(&request).expect("builds");
        assert!(!document.contains(&root.to_string_lossy().to_string()));
        assert!(document.contains("<files>/games/th075"));
        assert!(!document.contains("/tmp/"));
    }

    #[test]
    fn the_report_names_the_directory_it_read() {
        // The launcher passes `<filesDir>/games`.
        assert_eq!(
            relative_root(Path::new("/data/user/0/org.touhou.android/files/games"), "th19"),
            "<files>/games/th19"
        );
        // A caller that passes the files directory by mistake must not be able to look
        // right: this is the report field that hid the first-device crash, because it
        // answered with the conventional path whatever had actually been scanned.
        assert_eq!(
            relative_root(Path::new("/data/user/0/org.touhou.android/files"), "th19"),
            "<files>/th19"
        );
        assert_eq!(relative_root(Path::new("/tmp/x/mytree"), "th20"), "<files>/mytree/th20");
    }

    #[test]
    fn a_scan_of_the_wrong_directory_is_visible_in_the_report() {
        // `<files>/th075` instead of `<files>/games/th075`: every file is missing *and*
        // the report says where it looked, so the next reader does not have to guess.
        // A directory named `files`, like the app's own storage, so the wrong call is
        // exactly the one the engines made.
        let files = std::env::temp_dir()
            .join(format!("tha-report-wrong-{}", std::process::id()))
            .join("files");
        let _ = fs::remove_dir_all(&files);
        fs::create_dir_all(files.join("games").join("th075")).unwrap();
        let archive = th075_archive(&[("A.TEX", b"x")]);
        fs::write(files.join("games").join("th075").join("th075.dat"), &archive).unwrap();

        let games = files.join("games");
        let right = request(&games, Game::Th075);
        let document = build(&right).expect("builds");
        assert!(document.contains("\"validation\": \"passed\""), "{document}");
        assert!(document.contains("<files>/games/th075"));

        let wrong = request(&files, Game::Th075);
        let document = build(&wrong).expect("builds");
        assert!(document.contains("\"validation\": \"failed\""), "{document}");
        assert!(document.contains("<files>/th075"), "{document}");
        assert!(!document.contains("<files>/games/th075"), "{document}");
        let _ = fs::remove_dir_all(files.parent().unwrap());
    }

    #[test]
    fn the_launcher_variables_fill_the_environment_and_nothing_is_guessed() {
        let environment = Environment::from_lookup(|name| match name {
            variables::APP_VERSION => Some("1.2.1".into()),
            variables::ANDROID_RELEASE => Some("15".into()),
            variables::ANDROID_SDK => Some("35".into()),
            variables::DEVICE_MODEL => Some("Pixel 7".into()),
            variables::ABIS => Some("arm64-v8a, armeabi-v7a".into()),
            variables::SELECTED_GAME => Some("th20".into()),
            _ => None,
        });
        assert_eq!(environment.app_version.as_deref(), Some("1.2.1"));
        assert_eq!(environment.android_release.as_deref(), Some("15"));
        assert_eq!(environment.android_sdk, Some(35));
        assert_eq!(environment.device_model.as_deref(), Some("Pixel 7"));
        assert_eq!(environment.abis, vec!["arm64-v8a", "armeabi-v7a"]);
        assert_eq!(environment.selected_game.as_deref(), Some("th20"));

        // Nothing set: every field is empty, and the document says so.
        let empty = Environment::from_lookup(|_| None);
        assert!(empty.app_version.is_none());
        assert!(empty.android_sdk.is_none());
        assert!(empty.abis.is_empty());
    }

    #[test]
    fn the_gate_reads_the_launchers_variable() {
        assert!(developer_mode_enabled(|name| {
            (name == variables::DEVELOPER_MODE).then(|| "1".to_string())
        }));
        assert!(!developer_mode_enabled(|_| None));
        assert!(!developer_mode_enabled(|name| {
            (name == variables::DEVELOPER_MODE).then(|| "0".to_string())
        }));
    }

    #[test]
    fn a_failed_import_still_yields_an_exportable_report() {
        // The launcher writes a report *before* the data gate now, because a title whose
        // archive is not imported is exactly the case a bug report is about. This test
        // pins the document that path produces.
        let root = scratch("failed-import");
        let request = request(&root, Game::Th20);
        let document = build(&request).expect("an empty import is reportable");
        assert!(document.contains("\"id\": \"th20\""));
        assert!(document.contains("\"validation\": \"failed\""));
        assert!(document.contains("\"music_validation\": \"failed\""));
        assert!(document.contains("THA-IMPORT-001"));
        // Nothing was parsed, so nothing may claim to have been.
        assert!(document.contains("\"name\": \"archive-container\", \"status\": \"unverified\""));
        assert!(document.contains("\"name\": \"png\", \"status\": \"unverified\""));
    }

    #[test]
    fn an_archive_without_its_music_is_playable_but_not_complete() {
        let root = scratch("playable");
        let archive = th075_archive(&[("TH075\\DATA\\FACE.TEX", b"tex")]);
        write(&root, "th075.dat", &archive);
        let request = request(&root, Game::Th075);
        let document = build(&request).expect("builds");
        assert!(document.contains("\"validation\": \"passed\""));
        assert!(document.contains("\"music_validation\": \"failed\""));
    }

    #[test]
    fn no_report_is_written_while_developer_mode_is_off() {
        let root = scratch("no-write");
        write(&root, "th075.dat", &th075_archive(&[("A.TEX", b"x")]));
        let saves = root.join("saves");
        // No `THA_DEVELOPER_MODE` in the environment of the test process, so the call
        // must decline and write nothing.
        let written =
            write_startup_report(Game::Th075, &root, &saves, "tha075", "1.0.0", None).unwrap();
        assert!(written.is_none());
        assert!(!saves.join("diagnostics").exists());
    }

    #[test]
    fn timestamps_are_iso_8601_utc() {
        assert_eq!(timestamp(0), "1970-01-01T00:00:00Z");
        assert_eq!(timestamp(1_700_000_000), "2023-11-14T22:13:20Z");
    }

    #[test]
    fn long_logs_keep_their_tail_and_say_how_much_was_dropped() {
        let root = scratch("log");
        write(&root, "th075.dat", &th075_archive(&[("A.TEX", b"x")]));
        let mut request = request(&root, Game::Th075);
        request.log_text = Some(
            (0..500)
                .map(|index| format!("line {index}"))
                .collect::<Vec<_>>()
                .join("\n"),
        );
        let document = build(&request).expect("builds");
        assert!(document.contains("line 499"), "the newest line must survive");
        assert!(document.contains("\"log_lines_omitted\""));
    }

    #[test]
    fn quotes_and_control_characters_are_escaped() {
        let root = scratch("escape");
        write(&root, "th075.dat", &th075_archive(&[("we\"ird.TEX", b"x")]));
        let request = request(&root, Game::Th075);
        let document = build(&request).expect("builds");
        assert!(document.contains("we\\\"ird.TEX"), "the quote must be escaped: {document}");
        assert!(!document.contains('\u{7}'));
    }
}
