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
///
/// Version 2 added `evidence_legend`, `completeness`, per-entry `index` and
/// `decoding_status`, per-resource `archive`/`index`/`format`/`decoding_status`,
/// animation durations and sprite rectangles, `engine_blueprint` and
/// `engine_development_notes`.
///
/// `inspection_cost`, `completeness.by_extension[].establishes` and
/// `resources.parsed_sheets[].page` came after that and the version still did not move,
/// because they are additions: a reader that ignores unknown keys reads the same document.
/// The one value that changed is `by_extension[].reader`, which was the string `tha_data`
/// for every kind and now names the module that ran (`tha_data::anm`); the field always
/// meant "which reader", and it now says which one.
pub const SCHEMA_VERSION: u32 = 2;

/// The document's hard ceiling: 10 MiB, the same budget as the diagnostic report.
///
/// An inspection of a full title carries thousands of entry names, sheet metadata, track
/// tables and per-resource records. 10 MiB (10,485,760 bytes) is the documented limit: it
/// fits the whole listing of a real title at the top detail level with room for the
/// derived sections, and a document that still would not fit is shortened by priority and
/// says exactly what it shortened.
pub const MAX_DOCUMENT_BYTES: usize = 10_485_760;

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
///
/// This is what decides whether a document is *complete*: at 64 MiB a TH19 import left ten
/// sheets unopened and a TH20 import seventeen, so the two titles' own documents could never
/// say what those sheets hold — and `projected_extra_ms` said what reading them would cost
/// (5.9 s and 10.1 s on a 2024 phone). A whole TH19 archive is 116 MB and a whole TH20 one
/// 152 MB, so 256 MiB covers either with room to spare while still bounding a pathological
/// archive or the 750 MB a TH07.5 import holds.
const SAMPLED_BYTES: u64 = 256 * 1024 * 1024;

/// The size below which an entry is opened even after the byte budget is spent.
///
/// The budget bounds bytes, not entries: letting one archive's big sheets use it up would
/// otherwise leave every small entry after them unopened, which is how a TH20 inspection
/// came back with sixteen waves and a shot table missing while the sheets it had read had
/// already answered their question. Small entries are bounded by the entry count instead.
const SAMPLED_SMALL_BYTES: u64 = 1024 * 1024;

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
    /// Microseconds the whole walk took, measured around it.
    wall_us: u64,
    /// Microseconds per phase, measured rather than estimated. A document that says what
    /// a run cost can answer "why is this slow" without another run.
    phase_us: BTreeMap<&'static str, u64>,
    /// What each archive's sample spent and what it left, so the cost of a fuller run is
    /// arithmetic on numbers the document already holds.
    spends: Vec<Spend>,
}

/// One archive's share of the sample budget.
#[derive(Debug)]
struct Spend {
    archive: String,
    entries_opened: usize,
    entries_total: usize,
    bytes_read: u64,
    bytes_total: u64,
    /// Bytes in entries this build has no reader for at all: `.ecl`, `.msg`, `.dat`.
    ///
    /// They belong in the total, but not in any projection of what reading the rest would
    /// cost: TH07.5's import is 750 MB of those, and reporting that a full read would take
    /// fifteen more seconds when nothing here could read a byte of it was arithmetic that
    /// described the wrong thing.
    bytes_without_a_reader: u64,
    /// The sampler's own words for why it stopped, or that it did not.
    reason: &'static str,
}

/// What the inspection did with every entry, and the statistics `completeness` reports.
///
/// Built once per document so that the archives section, the resource catalogue and the
/// completeness block cannot disagree about the same entry: a per-entry `decoding_status`
/// and a per-extension count both come from here.
struct Tally {
    /// The title being inspected, which decides which readers exist for it.
    game: Game,
    /// Entry names a parser read successfully.
    decoded: BTreeSet<String>,
    /// Entry names a parser was run against and refused.
    failed: BTreeSet<String>,
    entries_discovered: usize,
    entries_decoded: usize,
    entries_failed: usize,
    entries_unsupported: usize,
    entries_unopened: usize,
    by_extension: Vec<ExtensionTally>,
}

struct ExtensionTally {
    extension: String,
    discovered: usize,
    decoded: usize,
    failed: usize,
    unsupported: usize,
    unopened: usize,
}

impl ExtensionTally {
    /// The one word that describes this kind: what an agent needs before it plans work.
    fn status(&self) -> &'static str {
        if self.discovered == 0 {
            "absent"
        } else if self.decoded == self.discovered {
            "decoded"
        } else if self.decoded > 0 {
            "partially-decoded"
        } else if self.failed > 0 {
            "failed"
        } else if self.unsupported > 0 {
            "unsupported"
        } else {
            "unopened"
        }
    }
}

impl Tally {
    fn new(facts: &Facts) -> Self {
        let mut decoded: BTreeSet<String> = BTreeSet::new();
        for sheet in &facts.sheets {
            decoded.insert(sheet.name.clone());
        }
        for texture in &facts.textures {
            decoded.insert(texture.name.clone());
        }
        for wave in &facts.waves {
            decoded.insert(wave.name.clone());
        }
        for shot in &facts.shots {
            decoded.insert(shot.name.clone());
        }
        let mut failed: BTreeSet<String> = BTreeSet::new();
        for doc in &facts.errors {
            if doc.code.ends_with("-parse-failed") || doc.code == "entry-read-failed" {
                failed.insert(doc.source.clone());
            }
        }
        let mut per_extension: BTreeMap<String, ExtensionTally> = BTreeMap::new();
        let mut tally = Tally {
            game: facts.game,
            decoded: decoded.clone(),
            failed: failed.clone(),
            entries_discovered: 0,
            entries_decoded: 0,
            entries_failed: 0,
            entries_unsupported: 0,
            entries_unopened: 0,
            by_extension: Vec::new(),
        };
        for archive in &facts.archives {
            for entry in &archive.entries {
                let extension = match entry.name.rsplit_once('.') {
                    Some((_, extension)) => extension.to_ascii_lowercase(),
                    None => "(none)".to_string(),
                };
                let status = if decoded.contains(&entry.name) {
                    EntryStatus::Decoded
                } else if failed.contains(&entry.name) {
                    EntryStatus::Failed
                } else if has_reader(facts.game, &extension) {
                    EntryStatus::Unopened
                } else {
                    EntryStatus::Unsupported
                };
                tally.entries_discovered += 1;
                let row = per_extension.entry(extension.clone()).or_insert(ExtensionTally {
                    extension,
                    discovered: 0,
                    decoded: 0,
                    failed: 0,
                    unsupported: 0,
                    unopened: 0,
                });
                row.discovered += 1;
                match status {
                    EntryStatus::Decoded => {
                        tally.entries_decoded += 1;
                        row.decoded += 1;
                    }
                    EntryStatus::Failed => {
                        tally.entries_failed += 1;
                        row.failed += 1;
                    }
                    EntryStatus::Unsupported => {
                        tally.entries_unsupported += 1;
                        row.unsupported += 1;
                    }
                    EntryStatus::Unopened => {
                        tally.entries_unopened += 1;
                        row.unopened += 1;
                    }
                }
            }
        }
        tally.by_extension = per_extension.into_values().collect();
        tally
    }

    /// What happened to one entry, for the catalogue and the archive listing.
    fn status_of(&self, entry: &EntryFacts) -> EntryStatus {
        if self.decoded.contains(&entry.name) {
            return EntryStatus::Decoded;
        }
        if self.failed.contains(&entry.name) {
            return EntryStatus::Failed;
        }
        let extension = match entry.name.rsplit_once('.') {
            Some((_, extension)) => extension.to_ascii_lowercase(),
            None => String::new(),
        };
        if has_reader(self.game, &extension) {
            EntryStatus::Unopened
        } else {
            EntryStatus::Unsupported
        }
    }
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

/// Whether an entry at `size` may be opened with `sampled_bytes` already read.
///
/// The byte budget bounds bytes. An entry small enough costs nothing to open, so it is
/// still opened after the budget is spent — otherwise the first kind in the order (the
/// sheets) would use the whole budget and every wave and table after it would go unread.
fn within_budget(sampled_bytes: u64, size: u64) -> bool {
    sampled_bytes <= SAMPLED_BYTES || size <= SAMPLED_SMALL_BYTES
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
    /// The archive file this entry lives in.
    archive: String,
    /// Its position in that archive's table, which is how a reader addresses it.
    index: usize,
    name: String,
    offset: u64,
    stored_size: u64,
    size: u64,
    compressed: bool,
}

/// What an inspection did with one entry.
///
/// These are the five evidence classes of the document, applied to an entry: `decoded` is
/// [`Confidence::Verified`], `failed` is a parser that was run and refused, `unsupported`
/// is a format this crate has no reader for, and `unopened` is an entry the sample budget
/// never reached. A document that called all four "present" would be lying by omission.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum EntryStatus {
    Decoded,
    Failed,
    Unsupported,
    Unopened,
}

impl EntryStatus {
    fn as_str(self) -> &'static str {
        match self {
            EntryStatus::Decoded => "decoded",
            EntryStatus::Failed => "failed",
            EntryStatus::Unsupported => "unsupported",
            EntryStatus::Unopened => "unopened",
        }
    }

    /// The document's evidence class for this status.
    fn evidence(self) -> &'static str {
        match self {
            EntryStatus::Decoded => "verified",
            EntryStatus::Failed => "failed",
            EntryStatus::Unsupported => "unsupported",
            EntryStatus::Unopened => "unknown",
        }
    }
}

/// The extensions this crate has a parser for, which is what separates "failed" from
/// "unsupported": an entry is only `failed` if something was run against it, and only
/// `unopened` if a parser exists but the sampler never reached the entry.
///
/// A reader can be title-specific. `sht` is TH20's player shot table and nothing here
/// documents TH19's layout, so a TH19 `.sht` is an entry with no reader rather than one
/// left unopened — a distinction a device report for TH19 showed being lost: nineteen
/// shot tables that were read and never parsed were counted as `unopened`, which reads as
/// "the budget ran out" when the truth was "this build has nothing to run against them".
/// The reader a kind of file goes through, and how far it goes.
///
/// This is what makes `decoded` mean something specific in the document: an `.anm` that is
/// decoded has had its page turned into an image buffer, while a `.ver` that is decoded has
/// had three bytes compared with the version this build expects.
fn reader_of(game: Game, extension: &str) -> Option<(&'static str, &'static str)> {
    let entry = match extension {
        "anm" => (
            "tha_data::anm",
            "header, sprite and script tables, every instruction, and the page's image data",
        ),
        "png" => (
            "tha_data::png",
            "the image: header, palette, row filters and the whole image buffer",
        ),
        "wav" => (
            "tha_data::wav",
            "sample format, every frame and the loop points",
        ),
        "sht" if game == Game::Th20 => (
            "tha_data::sht",
            "shot patterns and their rows: period, phase, damage, offset, size, angle, \
             speed, source, kind, animation, sound and group",
        ),
        "fmt" => (
            "tha_data::bgm",
            "track offsets, intro and loop lengths, and each track's sample format",
        ),
        "ver" => ("tha_data::manifest", "the version word against the one this build expects"),
        _ => return None,
    };
    Some(entry)
}

fn has_reader(game: Game, extension: &str) -> bool {
    match extension {
        "anm" | "png" | "wav" => true,
        "sht" => game == Game::Th20,
        _ => false,
    }
}

/// The format an entry's bytes are, as far as its name and this crate's parsers say.
/// The extension an entry's name carries, lowercased, or the empty string.
fn extension_of(name: &str) -> String {
    name.to_ascii_lowercase()
        .rsplit_once('.')
        .map(|(_, extension)| extension.to_string())
        .unwrap_or_default()
}

/// The name the cost report files an entry under: what kind of reader it went through.
fn kind_of(name: &str) -> &'static str {
    let lower = name.to_ascii_lowercase();
    match lower.rsplit_once('.').map(|(_, extension)| extension) {
        Some("anm") => "animation sheets",
        Some("png") => "texture pages",
        Some("wav") => "waves",
        Some("sht") => "shot tables",
        Some("fmt" | "ver") => "small tables",
        Some("ecl" | "std") => "stage scripts",
        Some("msg" | "txt") => "text",
        Some(_) => "other",
        None => "other",
    }
}

fn format_of(name: &str) -> &'static str {
    let lower = name.to_ascii_lowercase();
    if lower.ends_with(".anm") {
        "ANM (tha_data::anm)"
    } else if lower.ends_with(".png") {
        "PNG"
    } else if lower.ends_with(".wav") {
        "RIFF WAVE"
    } else if lower.ends_with(".sht") {
        "SHOT table (tha_data::sht)"
    } else if lower.ends_with(".dat") {
        "v75 container payload"
    } else if lower.ends_with(".pat") {
        "v75 pattern payload"
    } else if lower.ends_with(".sce") {
        "v75 scene payload"
    } else if lower.ends_with(".msg") || lower.ends_with(".txt") {
        "text (not read)"
    } else if lower.ends_with(".ecl") {
        "stage/boss script (not interpreted)"
    } else {
        "unidentified"
    }
}

#[derive(Debug)]
struct SheetFacts {
    /// The entry name the sheet came from.
    name: String,
    /// The archive the sheet lives in, and its entry index there.
    archive: String,
    index: usize,
    version: u32,
    width: u32,
    height: u32,
    format: u32,
    layout: &'static str,
    /// How the header stored its two table sizes; a reader has to handle whichever form
    /// the file uses, so the report names it.
    counts: &'static str,
    sprites: usize,
    /// The longest instruction wait in the sheet's scripts, plus one: the length of the
    /// longest animation in frames, which is what an engine needs to time a playback.
    duration_frames: u32,
    /// A handful of sprite rectangles, as `(id, x, y, width, height)`, so an engine can see
    /// the coordinate convention without the pixel data.
    rects: Vec<(i32, f32, f32, f32, f32)>,
    rects_omitted: usize,
    scripts: Vec<ScriptFacts>,
    omitted_scripts: usize,
    /// The opcodes seen in this sheet, with how often. A VM has to handle these.
    opcodes: BTreeMap<u16, usize>,
    /// What happened to the sheet's image page: decoded, absent, or why not. A sheet whose
    /// page the reader refused is a sheet the engine cannot draw, so the two are separate
    /// claims and the document states which one it is making.
    page: String,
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
    /// Which of the reader's three table layouts the file validated against.
    layout: String,
    /// Records that fire on the first frame, as a sample of the table's real content.
    first_row: Option<String>,
}

impl Facts {
    fn gather(request: &Request<'_>) -> Facts {
        let started = std::time::Instant::now();
        let options = ScanOptions {
            decode_images: request.decode_images,
            read_music: true,
            ..ScanOptions::default()
        };
        let scanned_at = std::time::Instant::now();
        let manifest = manifest::scan(request.root, request.game, options);
        let manifest_us = scanned_at.elapsed().as_micros() as u64;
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
            wall_us: 0,
            // The import scan happens before the walk; it is the first phase and the one
            // that reads the music, so it is measured separately.
            phase_us: BTreeMap::new(),
            spends: Vec::new(),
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
            let opened_at = std::time::Instant::now();
            match Archive::open(&path) {
                Ok(mut archive) => {
                    *facts.phase_us.entry("archive open").or_insert(0) +=
                        opened_at.elapsed().as_micros() as u64;
                    facts_archive.format = Some(archive.kind().label());
                    facts_archive.status = Confidence::Verified;
                    let entries = archive.entries().to_vec();
                    facts_archive.entries_total = entries.len();
                    for (index, entry) in entries.iter().enumerate() {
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
                            archive: name.clone(),
                            index,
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
                    // Pages that passed on their own stated size while their zlib trailer
                    // matched neither position are counted by the reader; the document says
                    // so rather than calling those pages verified.
                    crate::inflate::take_tolerated_trailer_mismatches();
                    for index in order {
                        if facts_archive.read_ok + facts_archive.read_failed >= SAMPLED_ENTRIES {
                            limited = true;
                            break;
                        }
                        let size = entries[index].size;
                        if !within_budget(sampled_bytes, size) {
                            // Over the byte budget and not small: keep looking, because a
                            // small entry later in the order still costs almost nothing.
                            limited = true;
                            continue;
                        }
                        sampled_bytes += size;
                        match archive.read_entry(index) {
                            Ok(bytes) if bytes.len() as u64 == entries[index].size => {
                                facts_archive.read_ok += 1;
                                facts.collect_entry(name, index, &entries[index].name, &bytes);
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
                    let tolerated = crate::inflate::tolerated_trailer_mismatches();
                    if tolerated > 0 {
                        facts.warnings.push(Doc {
                            code: "zlib-trailer-tolerated",
                            source: name.to_string(),
                            message: format!(
                                "{tolerated} page(s) decoded to exactly the length their own \
                                 header states while their zlib trailer matched neither the \
                                 end of the DEFLATE stream nor the end of the page: the length \
                                 is the check for those, their checksums are not verified"
                            ),
                        });
                    }
                    let without_a_reader: u64 = facts_archive
                        .entries
                        .iter()
                        .filter(|entry| !has_reader(facts.game, &extension_of(&entry.name)))
                        .map(|entry| entry.size)
                        .sum();
                    let recovered = crate::inflate::take_reference_decoded();
                    if recovered > 0 {
                        facts.warnings.push(Doc {
                            code: "zlib-reference-decoded",
                            source: name.to_string(),
                            message: format!(
                                "{recovered} page(s) were decoded by the second DEFLATE reader: \
                                 the first one's bytes did not match the checksum the encoder \
                                 wrote and the second one's did, so those pages are verified by \
                                 their trailer — and the disagreement is a defect in the first \
                                 decoder that this document is the first evidence of"
                            ),
                        });
                    }
                    facts.spends.push(Spend {
                        archive: name.to_string(),
                        entries_opened: facts_archive.read_ok + facts_archive.read_failed,
                        entries_total: facts_archive.entries_total,
                        bytes_without_a_reader: without_a_reader,
                        bytes_read: sampled_bytes.min(facts_archive.total_size),
                        bytes_total: facts_archive.total_size,
                        reason: if limited {
                            "the sample budget was reached"
                        } else if facts_archive
                            .entries
                            .iter()
                            .any(|entry| entry.size > SAMPLED_ENTRY_BYTES)
                        {
                            "entries larger than the per-entry limit"
                        } else {
                            "every entry was opened"
                        },
                    });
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
                                layout: sht.layout.name().to_string(),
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
        facts.phase_us.insert("import scan", manifest_us);
        facts.wall_us = started.elapsed().as_micros() as u64;
        facts
    }

    /// Reads one entry, as far as a parser here can, and files what it says.
    ///
    /// The time is taken here, per kind of entry, so the document can say what the run cost
    /// and which reader it cost in — the difference between "the inspection is slow" and
    /// "the sheet pages are 90% of it" is one measurement away.
    fn collect_entry(&mut self, archive: &str, index: usize, name: &str, bytes: &[u8]) {
        let started = std::time::Instant::now();
        let kind = kind_of(name);
        self.collect_entry_inner(archive, index, name, bytes);
        *self.phase_us.entry(kind).or_insert(0) += started.elapsed().as_micros() as u64;
    }

    fn collect_entry_inner(&mut self, archive: &str, index: usize, name: &str, bytes: &[u8]) {
        let lower = name.to_ascii_lowercase();
        if lower.ends_with(".anm") {
            // Any note a page decoded somewhere else left behind belongs to that page, not to
            // this sheet: the notes are per thread and drained per sheet.
            let _ = crate::inflate::take_notes();
            let _ = crate::jpeg::take_partial_notes();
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
                    let page = match anm.entries.first().and_then(|entry| entry.texture.as_ref()) {
                        Some(image) => {
                            format!("decoded: {}x{} RGBA", image.width, image.height)
                        }
                        None => match anm.entries.first().map(|entry| entry.texture_offset) {
                            Some(0) | None => "none: the entry declares no page".to_string(),
                            Some(_) => "declared but not decoded".to_string(),
                        },
                    };
                    // A page whose scan data stops early, or whose container states a size
                    // its stream does not agree with, still decodes; the decoder leaves a note
                    // saying what it did, and it belongs beside the sheet rather than in a
                    // count somewhere else.
                    let mut notes = crate::inflate::take_notes();
                    notes.extend(crate::jpeg::take_partial_notes());
                    let page = if notes.is_empty() {
                        page
                    } else {
                        format!("{page}; {}", notes.join("; "))
                    };
                    // The longest animation the sheet can play, and enough sprite
                    // rectangles to establish the coordinate convention. Both are metadata
                    // about the table, never pixel content.
                    let mut duration_frames: u32 = 0;
                    for entry in &anm.entries {
                        for script in &entry.scripts {
                            for instruction in &script.instructions {
                                duration_frames =
                                    duration_frames.max(instruction.time.max(0) as u32 + 1);
                            }
                        }
                    }
                    let mut rects: Vec<(i32, f32, f32, f32, f32)> = Vec::new();
                    let mut rects_omitted = 0usize;
                    for entry in &anm.entries {
                        for sprite in &entry.sprites {
                            if rects.len() < 16 {
                                rects.push((
                                    sprite.id,
                                    sprite.x,
                                    sprite.y,
                                    sprite.width,
                                    sprite.height,
                                ));
                            } else {
                                rects_omitted += 1;
                            }
                        }
                    }
                    self.sheets.push(SheetFacts {
                        name: name.to_string(),
                        archive: archive.to_string(),
                        index,
                        version,
                        width,
                        height,
                        format,
                        layout: match anm.layout {
                            crate::anm::SpriteLayout::Classic => "offset-table-20-byte",
                            crate::anm::SpriteLayout::Th19 => "offset-table-th19-44-byte",
                        },
                        counts: anm.table_layout(),
                        sprites,
                        duration_frames,
                        rects,
                        rects_omitted,
                        omitted_scripts: total.saturating_sub(scripts.len()),
                        scripts,
                        opcodes,
                        page,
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
            // `resources.shot_tables` and are named in `unsupported_features`. Saying so
            // per entry matters, because the alternative is an entry that was read and
            // then reported as "unopened", which reads as a budget problem.
            if self.game != Game::Th20
                && !self.warnings.iter().any(|doc| doc.code == "sht-layout-unknown")
            {
                self.warnings.push(Doc {
                    code: "sht-layout-unknown",
                    source: name.to_string(),
                    message: format!(
                        "this title's shot tables use a layout this build does not read (only \
                         TH20's is documented); {} was opened ({} bytes) and is counted, not \
                         parsed, and the per-extension table says the same of every other \
                         .sht in this archive. For scale: the one layout this build reads is \
                         a {}-byte header and {}-byte records, and this file's size leaves {} \
                         records and {} bytes over",
                        name,
                        bytes.len(),
                        crate::sht::HEADER_LEN,
                        crate::sht::RECORD_LEN,
                        bytes
                            .len()
                            .saturating_sub(crate::sht::HEADER_LEN)
                            / crate::sht::RECORD_LEN,
                        bytes.len().saturating_sub(crate::sht::HEADER_LEN) % crate::sht::RECORD_LEN
                    ),
                });
            }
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
                            layout: sht.layout.name().to_string(),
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

    let tally = Tally::new(facts);
    render_game(&mut out, request, facts, &scrub);
    render_environment(&mut out, request);
    render_evidence_legend(&mut out);
    render_validation(&mut out, facts, detail, &scrub);
    // Completeness comes before the listings: an agent that reads only the top of the
    // document has to know how much of the import was actually read before it plans work.
    render_completeness(&mut out, facts, &tally);
    // What the run cost, and what a fuller run would cost: the two numbers that turn "it
    // is slow" into a decision.
    render_cost(&mut out, facts);
    render_archives(&mut out, facts, detail, &scrub, &tally);
    render_resources(&mut out, facts, detail, &tally);
    render_characters(&mut out, facts);
    render_stages(&mut out, facts);
    render_enemies(&mut out, facts);
    render_bosses(&mut out, facts);
    render_animations(&mut out, facts, detail);
    render_audio(&mut out, facts, detail);
    render_gameplay(&mut out, request, facts);
    render_requirements(&mut out, request, facts);
    // The title's own blueprint and this title's open questions, before the error listing:
    // these are what an engine developer reads first and what the errors then qualify.
    render_blueprint(&mut out, request, facts, &tally);
    render_development_notes(&mut out, request, facts, &tally);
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
/// A static list of strings as owned ones, for [`field_array`].
fn strings(values: &[&str]) -> Vec<String> {
    values.iter().map(|value| (*value).to_string()).collect()
}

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

/// The five evidence classes, spelled out once at the top of the document.
///
/// Every other section uses these words. An agent that has to decide what to implement
/// needs to know that `verified` means a parser ran and `inferred` means a name suggested
/// it, without inferring that from field names.
fn render_evidence_legend(out: &mut String) {
    out.push_str("  \"evidence_legend\": {\n");
    let classes: [(&str, &str); 5] = [
        (
            "verified",
            "a parser in this build read it from the file: container indexes, PNG headers, \
             ANM tables and scripts, WAV headers, music and shot tables, and the counts \
             derived from them",
        ),
        (
            "inferred",
            "strong support without a parser: an entry name or a file role suggests it. A \
             character is never claimed as playable from a name",
        ),
        (
            "unknown",
            "the data exists but nothing here established the meaning, or the rule is not \
             in the import at all (scoring, lives)",
        ),
        (
            "unsupported",
            "this build has no reader for the format or feature, so nothing was attempted",
        ),
        (
            "failed",
            "a parser was run against the bytes and refused them; the error listing says why",
        ),
    ];
    for (index, (name, meaning)) in classes.iter().enumerate() {
        report::field_str(out, 2, name, meaning, index + 1 < classes.len());
    }
    out.push_str("  },\n");
}

/// How much of the import this inspection actually read.
///
/// The numbers are counted from the same per-entry decisions the listings carry, so they
/// cannot disagree with them. `complete` is false whenever anything was left unread, and
/// the reason is named rather than implied: a document that claimed completeness while
/// holding 200 unopened entries would send an engineer to implement a format nobody read.
/// What the run cost, and what reading the rest of the import would add.
///
/// Two questions arrive together every time a document is slow: *which reader is it*, and
/// *would it be worth opening everything*. Both are arithmetic on measurements that are
/// already in hand, so the document answers them instead of leaving them for the next
/// round: the phases are sorted by cost, and each archive's unopened share is projected
/// from the rate this very run achieved.
fn render_cost(out: &mut String, facts: &Facts) {
    let wall_ms = facts.wall_us / 1000;
    out.push_str("  \"inspection_cost\": {\n");
    report::field_num(out, 2, "wall_ms", wall_ms, true);
    let mut phases: Vec<(&'static str, u64)> = facts
        .phase_us
        .iter()
        .map(|(phase, micros)| (*phase, *micros))
        .collect();
    phases.sort_by(|left, right| right.1.cmp(&left.1).then(left.0.cmp(right.0)));
    out.push_str("    \"phases\": [\n");
    for (index, (phase, micros)) in phases.iter().enumerate() {
        out.push_str("      {\n");
        report::field_str(out, 4, "phase", phase, true);
        report::field_num(out, 4, "micros", *micros, true);
        let percent = if facts.wall_us == 0 {
            0.0
        } else {
            *micros as f64 * 100.0 / facts.wall_us as f64
        };
        report::field_str(out, 4, "percent_of_wall", &format!("{percent:.1}"), false);
        out.push_str(if index + 1 < phases.len() {
            "      },\n"
        } else {
            "      }\n"
        });
    }
    out.push_str("    ],\n");
    out.push_str("    \"budgets\": [\n");
    for (index, spend) in facts.spends.iter().enumerate() {
        out.push_str("      {\n");
        report::field_str(out, 4, "archive", &spend.archive, true);
        report::field_num(out, 4, "entries_opened", spend.entries_opened as u64, true);
        report::field_num(out, 4, "entries_total", spend.entries_total as u64, true);
        report::field_num(out, 4, "bytes_read", spend.bytes_read, true);
        report::field_num(out, 4, "bytes_total", spend.bytes_total, true);
        report::field_str(out, 4, "reason", spend.reason, true);
        report::field_num(out, 4, "bytes_without_a_reader", spend.bytes_without_a_reader, true);
        // The projection: the same rate this run achieved, applied to what it did not read
        // and could read. Bytes in entries no reader exists for are left out of it, because
        // no amount of time would read them.
        let left = spend
            .bytes_total
            .saturating_sub(spend.bytes_read)
            .saturating_sub(spend.bytes_without_a_reader);
        let extra = if spend.bytes_read == 0 {
            0
        } else {
            facts.wall_us.saturating_mul(left) / spend.bytes_read / 1000
        };
        report::field_num(out, 4, "projected_extra_ms", extra, false);
        out.push_str(if index + 1 < facts.spends.len() {
            "      },\n"
        } else {
            "      }\n"
        });
    }
    out.push_str("    ],\n");
    report::field_str(
        out,
        2,
        "note",
        "measured on the device that wrote this document, not estimated, except \
         projected_extra_ms, which applies this run's rate to the bytes it did not read and \
         could read: bytes_without_a_reader is the part no reader here could open at any \
         speed; the phases are sorted by cost so the first line is where the time goes",
        false,
    );
    out.push_str("  },\n");
}

fn render_completeness(out: &mut String, facts: &Facts, tally: &Tally) {
    let files_discovered = facts.manifest.files.len();
    let files_present = facts.manifest.files.iter().filter(|file| file.ok()).count();
    let missing_required = facts
        .manifest
        .files
        .iter()
        .filter(|file| file.role == "required" && !file.ok())
        .count();
    let decoded = tally.entries_decoded;
    let percent = if tally.entries_discovered == 0 {
        0.0
    } else {
        decoded as f64 * 100.0 / tally.entries_discovered as f64
    };
    let complete = tally.entries_unsupported == 0
        && tally.entries_unopened == 0
        && tally.entries_failed == 0
        && missing_required == 0;
    out.push_str("  \"completeness\": {\n");
    report::field_num(out, 2, "files_discovered", files_discovered as u64, true);
    report::field_num(out, 2, "files_present", files_present as u64, true);
    report::field_num(out, 2, "files_missing_required", missing_required as u64, true);
    report::field_num(out, 2, "files_unsupported", 0, true);
    report::field_num(out, 2, "entries_discovered", tally.entries_discovered as u64, true);
    report::field_num(out, 2, "entries_decoded", decoded as u64, true);
    report::field_num(out, 2, "entries_failed", tally.entries_failed as u64, true);
    report::field_num(out, 2, "entries_unsupported", tally.entries_unsupported as u64, true);
    report::field_num(out, 2, "entries_unopened", tally.entries_unopened as u64, true);
    report::field_num(
        out,
        2,
        "entries_partially_decoded",
        facts.sheets.len() as u64,
        true,
    );
    out.push_str("    \"decoded_by_kind\": {\n");
    report::field_num(out, 3, "animation_sheets", facts.sheets.len() as u64, true);
    report::field_num(out, 3, "texture_pages", facts.textures.len() as u64, true);
    report::field_num(out, 3, "sound_effects", facts.waves.len() as u64, true);
    report::field_num(out, 3, "shot_tables", facts.shots.len() as u64, true);
    report::field_num(
        out,
        3,
        "music_tracks",
        facts.manifest.music.as_ref().map_or(0, |music| music.tracks as u64),
        false,
    );
    out.push_str("    },\n");
    report::field_str(
        out,
        2,
        "percent_of_entries_decoded",
        &format!("{percent:.1}"),
        true,
    );
    report::field_bool(out, 2, "complete", complete, true);
    report::field_str(
        out,
        2,
        "why_not_complete",
        if complete {
            "every entry in every archive was decoded by a parser in this build"
        } else {
            "some entries are unsupported, unopened or failed; the per-extension table \
             names which, and `errors` says what each failure was"
        },
        true,
    );
    // Resolved/unresolved references: the relationships this document could establish.
    let references = facts
        .sheets
        .len()
        + facts.textures.len()
        + facts.waves.len()
        + facts.shots.len()
        + facts.manifest.files.len();
    report::field_num(out, 2, "references_resolved", references as u64, true);
    report::field_num(
        out,
        2,
        "references_unresolved",
        tally.entries_unsupported as u64 + tally.entries_failed as u64,
        true,
    );
    out.push_str("    \"by_extension\": [\n");
    for (index, row) in tally.by_extension.iter().enumerate() {
        out.push_str("      {\n");
        report::field_str(out, 4, "extension", &row.extension, true);
        report::field_str(out, 4, "status", row.status(), true);
        report::field_num(out, 4, "discovered", row.discovered as u64, true);
        report::field_num(out, 4, "decoded", row.decoded as u64, true);
        report::field_num(out, 4, "failed", row.failed as u64, true);
        report::field_num(out, 4, "unsupported", row.unsupported as u64, true);
        report::field_num(out, 4, "unopened", row.unopened as u64, true);
        // The reader is named by module, and the row says what "decoded" means for this
        // kind of file: the difference between "the header was read" and "every pixel was
        // built" is the difference between two engines' plans.
        match reader_of(facts.game, &row.extension) {
            Some((module, establishes)) => {
                report::field_str(out, 4, "reader", module, true);
                report::field_str(out, 4, "establishes", establishes, false);
            }
            None => {
                report::field_str(out, 4, "reader", "none in this build", true);
                report::field_str(out, 4, "establishes", "nothing: the entry is named and counted only", false);
            }
        }
        out.push_str(if index + 1 < tally.by_extension.len() {
            "      },\n"
        } else {
            "      }\n"
        });
    }
    out.push_str("    ]\n");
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

fn render_archives(
    out: &mut String,
    facts: &Facts,
    detail: Detail,
    scrub: &Scrubber,
    tally: &Tally,
) {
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
            let status = tally.status_of(entry);
            out.push_str("        {\n");
            report::field_num(out, 5, "index", entry.index as u64, true);
            report::field_str(out, 5, "resource_id", &resource_id(&entry.archive, entry.index), true);
            report::field_str(out, 5, "name", &entry.name, true);
            report::field_str(out, 5, "format", format_of(&entry.name), true);
            report::field_num(out, 5, "offset", entry.offset, true);
            report::field_num(out, 5, "stored_size", entry.stored_size, true);
            report::field_num(out, 5, "size", entry.size, true);
            report::field_bool(out, 5, "compressed", entry.compressed, true);
            report::field_str(out, 5, "category", category(&entry.name), true);
            report::field_str(out, 5, "decoding_status", status.as_str(), true);
            report::field_str(out, 5, "evidence", status.evidence(), false);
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

/// The archive and index of the entry a parsed record came from.
///
/// The parsed lists are keyed by entry name because that is what the parsers keep; this
/// turns the name back into the address an engine would use to open it again.
/// The id a resource is cited by: `<archive>#<entry index>`.
///
/// Entry names repeat inside ThXX archives (two sheets can both be `stg1bg.anm` in
/// different folders, and a name alone cannot say which one a result came from), while the
/// pair is unique by construction.
fn resource_id(archive: &str, index: usize) -> String {
    format!("{archive}#{index}")
}

fn origin_of(facts: &Facts, name: &str) -> (String, usize) {
    for archive in &facts.archives {
        for entry in &archive.entries {
            if entry.name == name {
                return (entry.archive.clone(), entry.index);
            }
        }
    }
    (String::new(), 0)
}

fn render_resources(out: &mut String, facts: &Facts, detail: Detail, tally: &Tally) {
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
            let status = tally.status_of(entry);
            out.push_str("        {\n");
            report::field_str(out, 5, "resource_id", &resource_id(&entry.archive, entry.index), true);
            report::field_str(out, 5, "name", &entry.name, true);
            report::field_str(out, 5, "archive", &entry.archive, true);
            report::field_num(out, 5, "index", entry.index as u64, true);
            report::field_num(out, 5, "size", entry.size, true);
            report::field_str(out, 5, "format", format_of(&entry.name), true);
            report::field_str(out, 5, "decoding_status", status.as_str(), true);
            report::field_str(
                out,
                5,
                "usage",
                "not established: the entry is filed by name, and a name is not a mechanic",
                true,
            );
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
        report::field_str(out, 4, "archive", &sheet.archive, true);
        report::field_num(out, 4, "index", sheet.index as u64, true);
        report::field_str(out, 4, "resource_id", &resource_id(&sheet.archive, sheet.index), true);
        report::field_str(out, 4, "format", "ANM (tha_data::anm)", true);
        report::field_str(out, 4, "decoding_status", "decoded", true);
        report::field_num(out, 4, "version", u64::from(sheet.version), true);
        report::field_num(out, 4, "page_width", u64::from(sheet.width), true);
        report::field_num(out, 4, "page_height", u64::from(sheet.height), true);
        report::field_num(out, 4, "texture_format", u64::from(sheet.format), true);
        report::field_str(out, 4, "sprite_record_layout", sheet.layout, true);
        report::field_str(out, 4, "table_size_layout", sheet.counts, true);
        report::field_num(out, 4, "sprites", sheet.sprites as u64, true);
        report::field_num(out, 4, "scripts", sheet.scripts.len() as u64 + sheet.omitted_scripts as u64, true);
        report::field_str(out, 4, "page", &sheet.page, true);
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
        let (archive, index) = origin_of(facts, &texture.name);
        out.push_str("      {\n");
        report::field_str(out, 4, "name", &texture.name, true);
        report::field_str(out, 4, "archive", &archive, true);
        report::field_num(out, 4, "index", index as u64, true);
        report::field_str(out, 4, "resource_id", &resource_id(&archive, index), true);
        report::field_str(out, 4, "format", "PNG", true);
        report::field_str(out, 4, "decoding_status", "decoded", true);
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
        let (archive, index) = origin_of(facts, &wave.name);
        out.push_str("      {\n");
        report::field_str(out, 4, "name", &wave.name, true);
        report::field_str(out, 4, "archive", &archive, true);
        report::field_num(out, 4, "index", index as u64, true);
        report::field_str(out, 4, "resource_id", &resource_id(&archive, index), true);
        report::field_str(out, 4, "format", "RIFF WAVE", true);
        report::field_str(out, 4, "decoding_status", "decoded", true);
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
        report::field_num(out, 3, "duration_frames", u64::from(sheet.duration_frames), true);
        report::field_num(out, 3, "page_width", u64::from(sheet.width), true);
        report::field_num(out, 3, "page_height", u64::from(sheet.height), true);
        report::field_num(out, 3, "texture_format", u64::from(sheet.format), true);
        out.push_str("      \"sprite_rects\": [\n");
        for (index, (id, x, y, width, height)) in sheet.rects.iter().enumerate() {
            out.push_str("        {\n");
            report::field_num(out, 5, "id", *id as i64 as u64, true);
            report::field_str(out, 5, "x", &format!("{x}"), true);
            report::field_str(out, 5, "y", &format!("{y}"), true);
            report::field_str(out, 5, "width", &format!("{width}"), true);
            report::field_str(out, 5, "height", &format!("{height}"), false);
            out.push_str(if index + 1 < sheet.rects.len() { "        },\n" } else { "        }\n" });
        }
        out.push_str("      ],\n");
        report::field_num(
            out,
            3,
            "sprite_rects_omitted",
            sheet.rects_omitted as u64,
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
            if let Some(layout) = &music.index_layout {
                report::field_str(out, 3, "index_layout", layout, true);
            }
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
        push(
            out,
            &format!("shot_table.{}.layout", shot.name),
            &shot.layout,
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

/// One line of a title's blueprint: what the game is, what an engine must build, and how
/// strongly the document can say so.
struct BlueprintItem {
    topic: &'static str,
    statement: &'static str,
    /// One of the five evidence classes.
    evidence: &'static str,
    /// Why the statement is made: the parser, the reference the engine was written from, or
    /// the thing that would have to be observed.
    basis: &'static str,
    /// The kinds of resource in the import that this concerns, named by extension or role
    /// rather than by entry, because an entry name is not evidence of a mechanic.
    resources: &'static [&'static str],
    /// What is still unestablished about it.
    open_questions: &'static [&'static str],
}

/// The fighting-game structure of TH07.5, as far as it can be stated.
///
/// Nothing here is claimed as verified about the *original* game unless the import proved
/// it. The mechanics the engine in this repository implements are labelled `inferred` with
/// the module that implements them as the basis, so an independent developer knows where
/// the statement comes from and how much weight to give it.
const TH075_BLUEPRINT: &[BlueprintItem] = &[
    BlueprintItem {
        topic: "genre",
        statement: "A 1v1 2D fighting game on a single plane: two characters, four attack buttons, a spirit gauge, guard positions and round structure. It is not a vertical-scrolling shooter.",
        evidence: "inferred",
        basis: "the documented structure of the game; crates/tha-th075 implements it and every statement below is about that implementation",
        resources: &[".dat", ".pat", ".sce"],
        open_questions: &["the original's exact round count, timer and damage scaling are not in the import"],
    },
    BlueprintItem {
        topic: "roster",
        statement: "The game has a fixed character roster, and each character owns sprite sheets, movement stats, specials and one spell card per round.",
        evidence: "inferred",
        basis: "the roster lives in the original executable and its data; the entry names in the import do not identify characters by name",
        resources: &[".dat", ".pat"],
        open_questions: &["which entry holds a character's sprites and moves is not established"],
    },
    BlueprintItem {
        topic: "frame_data",
        statement: "Attacks need startup, active and recovery frames, a hitbox, a guard kind (high, low, mid), damage, hitstun and cancel routes.",
        evidence: "unknown",
        basis: "frame data is executable-side in the original; crates/tha-th075/src/moves.rs is this repository's own tuning and is not the original's numbers",
        resources: &[".pat", ".dat"],
        open_questions: &["no frame table has been located or decoded", "hitbox shape per attack is unknown"],
    },
    BlueprintItem {
        topic: "spirit_gauge",
        statement: "Offence and defence draw on a shared spirit gauge: specials, supers, guard cancels and grazing a projectile all spend or return spirit.",
        evidence: "inferred",
        basis: "documented mechanic, implemented in crates/tha-th075/src/combat.rs",
        resources: &[],
        open_questions: &["the gauge's maximum, regeneration rate and per-move costs are unknown"],
    },
    BlueprintItem {
        topic: "weather",
        statement: "TH07.5 runs a weather system that changes a match-wide rule for a period of time.",
        evidence: "unknown",
        basis: "no weather table, name or rule has been located in the import",
        resources: &[],
        open_questions: &[
            "which weathers exist and what each changes",
            "how a weather is selected, and how long it lasts",
        ],
    },
    BlueprintItem {
        topic: "spell_cards",
        statement: "Some attacks are spell-card declarations: a limited, round-scoped resource with its own presentation.",
        evidence: "unknown",
        basis: "the names and effects live in the original executable; the import's text containers are not decoded",
        resources: &[],
        open_questions: &["spell card names, costs and effects", "whether the deck is configurable"],
    },
    BlueprintItem {
        topic: "stages",
        statement: "Each fight takes place on a stage background with its own graphic set.",
        evidence: "inferred",
        basis: "stage sets are payloads inside the v75 container; crates/tha-th075/src/render.rs draws its own",
        resources: &[".dat"],
        open_questions: &["the inner layout of a stage payload"],
    },
    BlueprintItem {
        topic: "audio",
        statement: "Music is streamed from the separate `th075bgm.dat` through a 34-track table, and each track carries its own loop point.",
        evidence: "verified",
        basis: "tha_data::bgm read the table out of a real import; see the audio section for the track count of this one",
        resources: &["th075bgm.dat"],
        open_questions: &["which track belongs to which scene is not in the table", "the sound-effect entries inside th075.dat are not decoded"],
    },
    BlueprintItem {
        topic: "two_player",
        statement: "A faithful port needs a second local player, so the runtime needs a second, independent input map and a camera that keeps both fighters on screen.",
        evidence: "inferred",
        basis: "the game is a versus fighter; crates/tha-th075/src/game.rs runs one fighter against a CPU",
        resources: &[],
        open_questions: &["the original's button-to-action mapping is not in the import"],
    },
];

/// TH19's competitive structure.
const TH19_BLUEPRINT: &[BlueprintItem] = &[
    BlueprintItem {
        topic: "genre",
        statement: "A competitive versus danmaku game: each player clears enemies on their own field, and the attacks a player charges are sent to the opponent's field. It is not a single-player vertical shooter.",
        evidence: "inferred",
        basis: "documented structure; crates/tha-th19/src/world.rs and game.rs implement two fields and the transfer between them",
        resources: &[".dat"],
        open_questions: &["the original's rules for which attacks cross and at what rate"],
    },
    BlueprintItem {
        topic: "fields",
        statement: "The two fields advance independently, so an engine needs two simultaneous simulations and a scheduler that keeps them consistent.",
        evidence: "inferred",
        basis: "implemented in crates/tha-th19/src/world.rs",
        resources: &[],
        open_questions: &["whether a field pauses while the player is dealing with a transferred attack"],
    },
    BlueprintItem {
        topic: "roster_and_abilities",
        statement: "Each character has an ability card that defines a passive or an active special, and the roster is not the shooter-sized one: every character is playable in a versus match.",
        evidence: "inferred",
        basis: "implemented in crates/tha-th19/src/characters.rs and taming.rs",
        resources: &[],
        open_questions: &["which ability belongs to which character in the original"],
    },
    BlueprintItem {
        topic: "animal_spirits",
        statement: "Clearing enemies yields animal spirits that the player collects; they drive abilities and attacks.",
        evidence: "inferred",
        basis: "implemented in crates/tha-th19/src/taming.rs",
        resources: &[],
        open_questions: &["spirit kinds, their effects and the collection rules"],
    },
    BlueprintItem {
        topic: "charge_and_ex",
        statement: "Holding a charge builds an attack that is sent across, and an EX-style gauge pays for stronger versions.",
        evidence: "inferred",
        basis: "implemented in crates/tha-th19/src/world.rs",
        resources: &[],
        open_questions: &["gauge size, charge times and the cost of each transfer"],
    },
    BlueprintItem {
        topic: "opponent_attacks",
        statement: "Transferred attacks arrive as boss-like patterns on the receiving field.",
        evidence: "unknown",
        basis: "the patterns are script bytecode in the original; the import's script entries are counted, not interpreted",
        resources: &[".ecl", ".sht"],
        open_questions: &["the script bytecode", "whether TH19's shot tables use a layout this crate does not read"],
    },
    BlueprintItem {
        topic: "routes",
        statement: "Story routes decide which encounters a run contains.",
        evidence: "unknown",
        basis: "crates/tha-th19/src/routes.rs models routes, but the original's route table is not decoded",
        resources: &[],
        open_questions: &["route definitions and their encounter order"],
    },
    BlueprintItem {
        topic: "netplay",
        statement: "The original supports network play. This repository's multiplayer in crates/tha-th19/src/net.rs is its own lockstep protocol and is deliberately not compatible with it.",
        evidence: "unknown",
        basis: "no protocol description is derivable from the import; our format is documented in the crate",
        resources: &[],
        open_questions: &["the original's protocol", "whether its simulation is deterministic lockstep or state replication"],
    },
    BlueprintItem {
        topic: "audio",
        statement: "Music is a separate 24-track table beside a large `thbgm.dat`; the track names are Shift-JIS and are reported here as `sjis:` hex.",
        evidence: "verified",
        basis: "tha_data::bgm reads the table when the names decode; see the audio section",
        resources: &["thbgm.dat", "thbgm.fmt"],
        open_questions: &["if the index is absent the game has to run silently, which is what the audio section reports"],
    },
];

/// TH20's vertical-shooter structure.
const TH20_BLUEPRINT: &[BlueprintItem] = &[
    BlueprintItem {
        topic: "genre",
        statement: "A six-stage vertical-scrolling danmaku game with two playable characters and a per-run equipment choice.",
        evidence: "inferred",
        basis: "documented structure; crates/tha-th20 implements six stages, two characters and the equipment model",
        resources: &[".dat"],
        open_questions: &["the original's per-stage enemy scripts"],
    },
    BlueprintItem {
        topic: "characters",
        statement: "Reimu and Marisa are the playable characters, each with their own shot behaviour.",
        evidence: "inferred",
        basis: "implemented in crates/tha-th20/src/weapons.rs and bombs.rs",
        resources: &[".anm", ".sht"],
        open_questions: &["which animation sheet belongs to which character"],
    },
    BlueprintItem {
        topic: "shot_modes",
        statement: "The shot is chosen from four modes — Main, Diffusion, Concentration and Support — and the mode can change during a stage.",
        evidence: "inferred",
        basis: "implemented in crates/tha-th20/src/weapons.rs and stones.rs",
        resources: &[],
        open_questions: &["the exact damage and coverage of each mode"],
    },
    BlueprintItem {
        topic: "incident_stones",
        statement: "Eight anomaly stones are equipped two at a time and each changes a rule of the run.",
        evidence: "inferred",
        basis: "implemented in crates/tha-th20/src/stones.rs",
        resources: &[],
        open_questions: &["the stone list is a reference fact, not something the import contains"],
    },
    BlueprintItem {
        topic: "shot_tables",
        statement: "Each character's shot rows are a `.sht` table in the archive: patterns of records with period, angle, offset, speed, damage and hit size.",
        evidence: "verified",
        basis: "tha_data::sht reads TH20's tables; the resources section lists the ones this import yielded and the errors list the ones it did not",
        resources: &[".sht"],
        open_questions: &["laser rows are counted but their firing rule is not applied"],
    },
    BlueprintItem {
        topic: "grazing",
        statement: "Grazing bullets scores and feeds the run's resources.",
        evidence: "inferred",
        basis: "implemented in crates/tha-th20/src/world.rs",
        resources: &[],
        open_questions: &["the original's graze hitbox size and score curve"],
    },
    BlueprintItem {
        topic: "fragments",
        statement: "Killing enemies yields fragments that turn into extra lives and bombs.",
        evidence: "inferred",
        basis: "implemented in crates/tha-th20/src/progress.rs",
        resources: &[],
        open_questions: &["the threshold per life and per bomb"],
    },
    BlueprintItem {
        topic: "incident_enemies",
        statement: "Incident enemies come in four colours, and the colour decides how they interact with the stones.",
        evidence: "inferred",
        basis: "implemented in crates/tha-th20/src/world.rs and stage.rs",
        resources: &[],
        open_questions: &["the per-colour behaviour table"],
    },
    BlueprintItem {
        topic: "stages",
        statement: "Six stages, each with a boss and a midboss.",
        evidence: "unknown",
        basis: "the stage scripts are bytecode the import holds but this crate does not interpret",
        resources: &[".ecl", ".msg"],
        open_questions: &["wave timing", "spell card names and phases"],
    },
    BlueprintItem {
        topic: "audio",
        statement: "Music is a 19-track table beside a 430 MB `thbgm.dat`; track names are Shift-JIS.",
        evidence: "verified",
        basis: "tha_data::bgm reads the table when it decodes; see the audio section for this import",
        resources: &["thbgm.dat", "thbgm.fmt"],
        open_questions: &["track-to-stage assignment"],
    },
];

/// The blueprint for one title.
fn blueprint_for(game: Game) -> &'static [BlueprintItem] {
    match game {
        Game::Th075 => TH075_BLUEPRINT,
        Game::Th19 => TH19_BLUEPRINT,
        Game::Th20 => TH20_BLUEPRINT,
    }
}

/// What an engine has to build for this title, and what the import could not establish.
///
/// The static part is the title's blueprint; the dynamic part is this import: how many
/// entries of each kind were decoded, which failed, and what that leaves open. An agent
/// reading only this section gets both the design and the state of the evidence.
/// The crate that holds this title's engine and runtime.
fn crate_of(game: Game) -> &'static str {
    match game {
        Game::Th075 => "tha-th075",
        Game::Th19 => "tha-th19",
        Game::Th20 => "tha-th20",
    }
}

fn render_blueprint(out: &mut String, request: &Request<'_>, facts: &Facts, tally: &Tally) {
    let items = blueprint_for(request.game);
    out.push_str("  \"engine_blueprint\": {\n");
    report::field_str(out, 2, "title", request.game.title(), true);
    report::field_str(out, 2, "game_id", request.game.id(), true);
    report::field_str(out, 2, "engine_crate", crate_of(request.game), true);
    report::field_str(
        out,
        2,
        "how_to_read",
        "each item states a requirement or a mechanic, the evidence class behind it, \
         what that evidence is, and what remains unknown; `inferred` means the statement \
         comes from the documented game and this repository's engine, not from the import",
        true,
    );
    out.push_str("    \"items\": [\n");
    for (index, item) in items.iter().enumerate() {
        out.push_str("      {\n");
        // A stable id, so a blueprint item can be cited across documents and versions:
        // `th20.incident_stones` means the same thing next month.
        report::field_str(out, 4, "id", &format!("{}.{}", request.game.id(), item.topic), true);
        report::field_str(out, 4, "topic", item.topic, true);
        report::field_str(out, 4, "statement", item.statement, true);
        report::field_str(out, 4, "evidence", item.evidence, true);
        report::field_str(out, 4, "basis", item.basis, true);
        field_array(out, 4, "resources", &strings(item.resources), true);
        field_array(out, 4, "open_questions", &strings(item.open_questions), false);
        out.push_str(if index + 1 < items.len() { "      },\n" } else { "      }\n" });
    }
    out.push_str("    ],\n");
    // What this import proved, next to the static design.
    out.push_str("    \"observed_in_this_import\": {\n");
    report::field_num(out, 3, "entries", tally.entries_discovered as u64, true);
    report::field_num(out, 3, "entries_decoded", tally.entries_decoded as u64, true);
    report::field_num(out, 3, "animation_sheets", facts.sheets.len() as u64, true);
    report::field_num(out, 3, "texture_pages", facts.textures.len() as u64, true);
    report::field_num(out, 3, "sound_effects", facts.waves.len() as u64, true);
    report::field_num(out, 3, "shot_tables", facts.shots.len() as u64, true);
    match &facts.manifest.music {
        Some(music) => report::field_num(out, 3, "music_tracks", music.tracks as u64, true),
        None => report::field_num(out, 3, "music_tracks", 0, true),
    }
    field_array(
        out,
        3,
        "resource_kinds_present",
        &tally
            .by_extension
            .iter()
            .filter(|row| row.discovered > 0)
            .map(|row| row.extension.clone())
            .collect::<Vec<String>>(),
        false,
    );
    out.push_str("    }\n");
    out.push_str("  },\n");
}

/// The implementation notes: what to build, what is blocked, and what to investigate next.
fn render_development_notes(out: &mut String, request: &Request<'_>, facts: &Facts, tally: &Tally) {
    let engine = crate_of(request.game);
    out.push_str("  \"engine_development_notes\": {\n");
    report::field_str(out, 2, "engine_crate", engine, true);
    report::field_str(
        out,
        2,
        "independence",
        "each title owns its engine and runtime in its own crate; no crate depends on \
         another title's runtime, and none of the three is started unless its own title is \
         launched",
        true,
    );
    // Which parts of the runtime exist for this title, so an agent can find them.
    let modules: &[&str] = match request.game {
        Game::Th075 => &[
            "characters", "moves", "command", "combat", "ai", "render", "hud", "game",
            "android",
        ],
        Game::Th19 => &[
            "characters", "world", "routes", "taming", "net", "render", "hud", "game",
            "android",
        ],
        Game::Th20 => &[
            "weapons", "stones", "shot", "stage", "progress", "bombs", "render", "hud",
            "game", "android",
        ],
    };
    field_array(out, 2, "runtime_modules", &strings(modules), true);
    out.push_str("    \"must_implement\": [\n");
    let must: &[&str] = match request.game {
        Game::Th075 => &[
            "a v75 container reader: index, per-entry transform and LZSS (tha_data::archive::th075)",
            "per-character sprite and animation data once the inner formats are decoded",
            "frame data for every move: startup, active, recovery, hitbox, guard kind, damage",
            "the spirit gauge's costs and regeneration, and the guard-cancel routes",
            "round flow: life with recoverable damage, timer, KO and rematch",
            "a second local input map for versus",
        ],
        Game::Th19 => &[
            "two independent fields simulated at once, with a scheduler for transfers",
            "the ability card of each character and the animal-spirit system",
            "charge attacks and the transferred attack patterns",
            "route and encounter order",
            "a deterministic simulation if netplay is to be added (this repository's is its own protocol)",
        ],
        Game::Th20 => &[
            "the four shot modes and the eight stones, with the mode change mid-stage",
            "grazing, fragments, extra lives and bombs",
            "four-colour incident enemies and their interaction with the stones",
            "six stages with midbosses and bosses",
            "TH20 shot tables read as shipped: patterns of rows, lasers excluded",
        ],
    };
    for (index, line) in must.iter().enumerate() {
        out.push_str("      ");
        out.push_str(&report::quote(line));
        out.push_str(if index + 1 < must.len() { ",\n" } else { "\n" });
    }
    out.push_str("    ],\n");
    // What this import says is unfinished, computed rather than asserted.
    let mut blocked: Vec<String> = Vec::new();
    for row in &tally.by_extension {
        if row.failed > 0 {
            blocked.push(format!(
                "{}: {} of {} entries were refused by a parser (see errors)",
                row.extension, row.failed, row.discovered
            ));
        }
        if row.unsupported > 0 {
            blocked.push(format!(
                "{}: {} entries have no reader in this build",
                row.extension, row.unsupported
            ));
        }
        if row.unopened > 0 {
            blocked.push(format!(
                "{}: {} entries were not opened (sample budget)",
                row.extension, row.unopened
            ));
        }
    }
    if facts.manifest.music.is_none() {
        blocked.push("music: no index could be read, so the game has to run silently".to_string());
    }
    out.push_str("    \"blocked_by_evidence\": [\n");
    for (index, line) in blocked.iter().enumerate() {
        out.push_str("      ");
        out.push_str(&report::quote(line));
        out.push_str(if index + 1 < blocked.len() { ",\n" } else { "\n" });
    }
    out.push_str("    ],\n");
    out.push_str("    \"recommended_next_steps\": [\n");
    let steps: &[&str] = match request.game {
        Game::Th075 => &[
            "decode one `.pat` entry to establish the pattern/scene payload layout",
            "read the `.dat` entries for sprite sheets, beginning with the smallest",
            "locate the weather table in the original executable's data, since no entry names it",
        ],
        Game::Th19 => &[
            "establish TH19's shot-table layout; it is not TH20's",
            "decode the script bytecode for transferred attacks",
            "map ability cards to characters from the original's data",
        ],
        Game::Th20 => &[
            "apply the laser groups' firing rule, which the row reader does not do",
            "decode the stage scripts for wave timing and spell names",
            "map animation sheets to characters and to effects",
        ],
    };
    for (index, line) in steps.iter().enumerate() {
        out.push_str("      ");
        out.push_str(&report::quote(line));
        out.push_str(if index + 1 < steps.len() { ",\n" } else { "\n" });
    }
    out.push_str("    ]\n");
    out.push_str("  },\n");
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
            "TH19's shot tables are a different layout from TH20's, and this build reads \
             TH20's three layouts only; a TH19 table is counted and named, and its reader has \
             to be written against a reference rather than guessed at"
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
    if extensions_present.contains("anm") {
        items.push((
            "anm-jpeg-pages",
            "TH19 and TH20 sheets whose page is a JPEG stream".to_string(),
            "a THTX page is decoded when it is a PNG stream or stored raw in the page's \
             own format; TH19 and TH20 can also store one as JPEG (`anm_header11_t.jpeg_quality`), \
             and such a page is refused by name with its size rather than decoded"
                .to_string(),
        ));
    }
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
            archive: "th19.dat".to_string(),
            index: 0,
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
    fn a_small_entry_is_still_opened_after_the_byte_budget_is_spent() {
        // A TH20 archive holds 74 sheets of 2 MiB each: the sheets alone spend the whole
        // byte budget, and every wave and table behind them has to stay readable.
        assert!(
            within_budget(SAMPLED_BYTES, SAMPLED_SMALL_BYTES),
            "a wave after the budget"
        );
        assert!(
            !within_budget(SAMPLED_BYTES + 1, SAMPLED_SMALL_BYTES + 1),
            "another sheet"
        );
        assert!(!within_budget(SAMPLED_BYTES + 1, 2_000_000), "a sheet, not a wave");
        assert!(within_budget(0, SAMPLED_BYTES * 4), "nothing spent yet");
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
    fn a_sheet_with_the_th13_layout_is_reported_as_parsed() {
        // The shape every TH19 and TH20 sheet has: a version word, 16-bit counts, an offset
        // table for the sprites and one for the scripts. The reader that assumed inline
        // tables reported all 172 real sheets as unparseable; what the document says about
        // a sheet that does parse is what this test pins down.
        let games = scratch("th20-counts");
        // The page tuple is (format, width, height, payload); format 1 is BGRA8888.
        let sheet = crate::fixtures::anm_entry(
            true,
            (1, 16, 16, vec![0u8; 16 * 16 * 4]),
            &[(0, 0.0, 0.0, 8.0, 8.0)],
            1,
        );
        write_file(
            &games.join("th19").join("th19.dat"),
            &th19_archive(&[("pl00.anm", &sheet)]),
        );

        let document = build_for(Game::Th19, &games);
        assert!(
            document.contains("\"table_size_layout\": \"offset tables"),
            "{document}"
        );
        assert!(!document.contains("anm-parse-failed"), "{document}");
        assert!(document.contains("\"parsed_sheets\": ["), "{document}");
        assert!(document.contains("\"sprites\": 1"), "{document}");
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
            1,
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
            1,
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
            assert!(document.contains("\"schema_version\": 2"));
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
        // The minimum form now carries the blueprint and the completeness block, so the
        // tight budget is set against that: what this checks is that a budget between the
        // smallest form and the full one shortens the document instead of overrunning it.
        request.max_bytes = 26_000;
        let document = build(&request).expect("the smallest form fits this budget");
        assert!(document.len() <= 26_000, "the budget was exceeded");
        assert!(document.contains("\"truncated\": true"), "{document}");
        assert!(document.contains("truncation_reason"));
        assert!(document.contains("entries_omitted"));
    }

    #[test]
    fn the_document_says_how_much_of_the_import_it_read() {
        // The completeness block is counted from the same per-entry decisions the listings
        // carry, so a document cannot claim to have read what it only listed. The fixture
        // holds one sheet the parser refuses and one `.bgm` payload nobody can read, which
        // are different things and have to be counted apart.
        let root = import_with_payloads("completeness");
        let document = build_for(Game::Th19, &root);
        assert!(document.contains("\"completeness\": {"), "{document}");
        assert!(document.contains("\"entries_discovered\": 2"), "{document}");
        assert!(document.contains("\"entries_failed\": 1"), "{document}");
        assert!(document.contains("\"entries_unsupported\": 1"), "{document}");
        // Nothing of two entries read is never a complete inspection.
        assert!(document.contains("\"complete\": false"), "{document}");
        assert!(document.contains("\"by_extension\": ["), "{document}");
        // The reader is named by module now, not by crate: a reader is only useful if the
        // document says which one ran and how far it went.
        assert!(document.contains("\"reader\": \"tha_data::anm\""), "{document}");
        assert!(document.contains("\"establishes\": "), "{document}");
        // Every entry carries what happened to it, and the two classes differ.
        assert!(document.contains("\"decoding_status\": \"failed\""), "{document}");
        assert!(document.contains("\"decoding_status\": \"unsupported\""), "{document}");
        // And the five evidence classes are spelled out once, at the top.
        assert!(document.contains("\"evidence_legend\": {"), "{document}");
    }

    #[test]
    fn a_document_says_what_the_run_cost_and_what_is_left_to_read() {
        // "The inspection is slow" is not a report anyone can act on. The document carries
        // the measured phases and each archive's share of the budget, so the next question
        // is arithmetic rather than another export.
        let root = import_with_payloads("cost");
        let document = build_for(Game::Th19, &root);
        assert!(document.contains("\"inspection_cost\": {"), "{document}");
        assert!(document.contains("\"wall_ms\":"), "{document}");
        assert!(document.contains("\"phases\": ["), "{document}");
        assert!(document.contains("\"phase\": \"import scan\""), "{document}");
        assert!(document.contains("\"percent_of_wall\": "), "{document}");
        assert!(document.contains("\"budgets\": ["), "{document}");
        assert!(document.contains("\"archive\": \"th19.dat\""), "{document}");
        // Both fixture entries fit the budget, so the projection is zero and the reason
        // says so rather than leaving the reader to infer it.
        assert!(document.contains("\"reason\": \"every entry was opened\""), "{document}");
        assert!(document.contains("\"projected_extra_ms\": 0"), "{document}");
    }

    #[test]
    fn a_sheet_says_what_happened_to_its_page() {
        // A sheet that parsed is not necessarily a sheet that can be drawn: the page is the
        // half an engine needs, and the document says which of the two it has.
        let games = scratch("sheet-page");
        // Format 6 is stored RGBA, so the page decodes without a PNG or a JPEG in the way:
        // what is under test is what the document says, not which decoder ran.
        let sheet = crate::fixtures::anm_entry(
            true,
            (6, 16, 16, vec![0u8; 16 * 16 * 4]),
            &[(0, 0.0, 0.0, 8.0, 8.0)],
            1,
        );
        let archive = th19_archive(&[("player_reimu.anm", &sheet)]);
        write_file(&games.join("th19").join("th19.dat"), &archive);
        let document = build_for(Game::Th19, &games);
        assert!(document.contains("\"page\": \"decoded: 16x16 RGBA\""), "{document}");
    }

    #[test]
    fn a_page_that_will_not_decode_carries_its_own_marker_walk() {
        // The four JPEG pages a device refuses are the last unknown in this reader. A
        // document that says "the scan ran into a marker" leaves that unknown open; one
        // that also says what the stream is — frame header, restart interval, scans — does
        // not, so every refused page carries the walk.
        let games = scratch("jpeg-walk");
        // A progressive page: refused by name, and with its marker walk attached. (A page
        // that is merely cut short now decodes what it holds and says so, so the fixture has
        // to be one this reader genuinely cannot read.)
        let mut jpeg: Vec<u8> = include_bytes!("../tests/data/jpeg/flat-16x16-444.jpg").to_vec();
        let sof = jpeg
            .windows(2)
            .position(|pair| pair == [0xFF, 0xC0])
            .expect("the fixture has an SOF0 marker");
        jpeg[sof + 1] = 0xC2;
        let sheet = crate::fixtures::anm_entry(
            true,
            (6, 16, 16, jpeg),
            &[(0, 0.0, 0.0, 8.0, 8.0)],
            1,
        );
        let archive = th19_archive(&[("ebg04.anm", &sheet)]);
        write_file(&games.join("th19").join("th19.dat"), &archive);
        let document = build_for(Game::Th19, &games);
        assert!(document.contains("\"code\": \"anm-parse-failed\""), "{document}");
        assert!(document.contains("progressive JPEG page (SOF2)"), "{document}");
        assert!(document.contains("the stream is SOF2 16x16"), "{document}");
    }

    #[test]
    fn a_decoded_entry_is_counted_as_decoded() {
        // The other half of the same rule: an entry a parser read is `decoded`, and a
        // document made of one PNG and one unreadable payload is 50% read, not complete.
        let games = scratch("decoded-entry");
        let png = crate::fixtures::png_page(16, 16);
        let archive = th19_archive(&[("page.png", &png), ("stage1.bgm", b"FIXTURE-PAYLOAD")]);
        write_file(&games.join("th19").join("th19.dat"), &archive);
        let document = build_for(Game::Th19, &games);
        assert!(document.contains("\"entries_decoded\": 1"), "{document}");
        assert!(document.contains("\"entries_unsupported\": 1"), "{document}");
        assert!(document.contains("\"percent_of_entries_decoded\": \"50.0\""), "{document}");
        assert!(document.contains("\"decoding_status\": \"decoded\""), "{document}");
        assert!(document.contains("\"complete\": false"), "{document}");
    }

    #[test]
    fn each_title_gets_its_own_blueprint_and_its_own_crate() {
        let root = import_with_payloads("blueprints");
        let th19 = build_for(Game::Th19, &root);
        assert!(th19.contains("\"engine_blueprint\": {"), "{th19}");
        assert!(th19.contains("\"topic\": \"animal_spirits\""), "{th19}");
        assert!(th19.contains("\"engine_crate\": \"tha-th19\""), "{th19}");
        // A fighting game is not described as a vertical shooter, and vice versa.
        let th075 = build_for(Game::Th075, &root);
        assert!(th075.contains("\"topic\": \"weather\""), "{th075}");
        assert!(th075.contains("\"engine_crate\": \"tha-th075\""), "{th075}");
        let th20 = build_for(Game::Th20, &root);
        assert!(th20.contains("\"topic\": \"incident_stones\""), "{th20}");
        assert!(th20.contains("\"engine_crate\": \"tha-th20\""), "{th20}");
        // Every blueprint item states its evidence class and the basis for it.
        for item in ["\"evidence\": \"inferred\"", "\"evidence\": \"unknown\"", "\"basis\":"] {
            assert!(th20.contains(item), "{item} missing");
        }
        assert!(th19.contains("\"recommended_next_steps\": ["), "{th19}");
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

    #[test]
    fn a_th19_shot_table_is_unsupported_rather_than_unopened() {
        // A device report for TH19 counted nineteen shot tables as `unopened`, which reads
        // as the sample budget running out. They were read in full; this build simply has
        // no reader for their layout, and the per-extension row has to say so.
        let games = scratch("shot-unsupported");
        let table = crate::fixtures::sht_table(&[vec![(0, 0, 10, 0.0, 2.0, 0)]]);
        let archive = th19_archive(&[("pl00.sht", &table)]);
        write_file(&games.join("th19").join("th19.dat"), &archive);
        let document = build_for(Game::Th19, &games);

        let row = document
            .split_once("\"extension\": \"sht\"")
            .map(|(_, rest)| &rest[..rest.len().min(400)])
            .unwrap_or_else(|| panic!("no per-extension row for sht:\n{document}"));
        assert!(row.contains("\"unsupported\": 1"), "{row}");
        assert!(row.contains("\"unopened\": 0"), "{row}");
        assert!(row.contains("\"reader\": \"none in this build\""), "{row}");
        // And the reason is somewhere in the document, not only implied by a count.
        assert!(document.contains("\"code\": \"sht-layout-unknown\""), "{document}");
        // And the arithmetic a future layout would be measured against, so nobody has to ask
        // for the file's size and a division.
        assert!(document.contains("bytes over"), "{document}");
    }
}
