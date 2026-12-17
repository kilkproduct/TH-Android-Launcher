//! The Android entry point.
//!
//! The launcher's SDL2 Java glue (`org.libsdl.app.sdl2.SDLActivity`) loads this
//! library with `System.loadLibrary("tha19")` and calls the C symbol `SDL_main`
//! through `nativeRunMain`. Everything after that point is
//! [`tha_platform::host::run`]: it resolves SDL2 with `dlopen`/`dlsym`, creates the
//! window, texture and audio device, and pumps a fixed 60 Hz loop.
//!
//! Where the files directory comes from, in priority order:
//!
//! 1. `--root=/path` or `--root /path` in the arguments the Activity supplies through
//!    `SDLActivity.getArguments()`;
//! 2. a bare absolute path as the first argument;
//! 3. the `THA_ROOT` environment variable, which the Activity sets with
//!    `SDLActivity.nativeSetenv("THA_ROOT", filesDir.absolutePath)` before starting the
//!    thread — this is the path the launcher's own Activities use;
//! 4. the standard internal-storage directory for this package.
//!
//! `--seed=N` forces the deterministic generator's seed; without it the seed comes from
//! the clock, and a run's seed is written to the log so a reported bug can be replayed.
//! `--net-host=PORT` and `--net-join=HOST:PORT` set up the launcher's own two-device
//! versus match; both are optional and a match without either plays locally.

use std::ffi::CStr;
use std::path::Path;
use std::os::raw::c_char;
use tha_core::game::EnginePaths;
use tha_core::log_file;
use tha_core::{engine_log, rng::Rng};
use tha_platform::host::{self, HostConfig};
use tha_platform::music::ImportedSoundtrack;

use crate::game::Engine;
use crate::{ENGINE_ID, GAME_ID, VERSION, WINDOW_TITLE};

/// Fallback files directory for this app's package, used when nothing else is given.
pub const DEFAULT_ROOT: &str = "/data/user/0/org.touhou.android/files";

/// How much of the engine log a report and a failure message may carry.
///
/// The report trims to its own budget afterwards; this only stops a long-running session
/// from being read into memory in full at launch.
const LOG_TAIL_BYTES: usize = 64 * 1024;

/// Exit code used when the player's own copy of the game is not imported.
///
/// The engine does not fall back to generated content: without the original archives there
/// is nothing here that the game is made of, and a playable-looking substitute is worse than
/// a clear refusal. The launcher shows the `last_error.txt` this exit leaves behind.
pub const EXIT_DATA_MISSING: i32 = 3;
/// Exit status: the runtime was already running, so a second one was refused.
pub const EXIT_ALREADY_RUNNING: i32 = 6;

/// Parsed command line.
#[derive(Clone, Debug, Default)]
pub struct Args {
    pub root: Option<String>,
    pub seed: Option<u64>,
    /// Port to listen on for a network match.
    pub net_host: Option<u16>,
    /// Address of the peer to connect to for a network match.
    pub net_join: Option<String>,
    /// Write the game inspection document and start nothing (`--inspect`).
    pub inspect: bool,
}

/// Parses the arguments the Java glue passes to `SDL_main`.
///
/// This is untrusted input in the sense that it comes from outside the engine, so it is
/// only ever used as a path or an integer and never interpreted as anything else. An
/// argument that does not parse is ignored rather than fatal.
pub fn parse_args<I, S>(arguments: I) -> Args
where
    I: IntoIterator<Item = S>,
    S: AsRef<str>,
{
    let mut args = Args::default();
    let mut wants_root = false;
    let mut first = true;
    for argument in arguments {
        let text = argument.as_ref();
        if first {
            // argv[0] is the program name; SDL passes "SDL_app".
            first = false;
            if !text.starts_with('/') && !text.starts_with("--") {
                continue;
            }
        }
        if wants_root {
            wants_root = false;
            if args.root.is_none() {
                args.root = Some(text.to_string());
            }
            continue;
        }
        if text == "--root" {
            wants_root = true;
        } else if let Some(value) = text.strip_prefix("--root=") {
            args.root = Some(value.to_string());
        } else if text == "--inspect" {
            // The launcher's Developer Mode Play path: describe the import and start no
            // game. What it may write is still decided by THA_DEVELOPER_MODE, not by this
            // flag, so an argument cannot turn the report on by itself.
            args.inspect = true;
        } else if let Some(value) = text.strip_prefix("--seed=") {
            args.seed = value.trim().parse::<u64>().ok();
        } else if let Some(value) = text.strip_prefix("--net-host=") {
            // A port is a number in 1..=65535; anything else is ignored rather than
            // fatal, because this is untrusted input from outside the engine.
            args.net_host = value.trim().parse::<u16>().ok().filter(|port| *port > 0);
        } else if let Some(value) = text.strip_prefix("--net-join=") {
            let address = value.trim();
            // Only a host:port pair is accepted; the address is handed to the resolver
            // and never used as a path or a command.
            if !address.is_empty()
                && address.len() <= 64
                && address.contains(':')
                && address
                    .chars()
                    .all(|character| character.is_ascii_alphanumeric() || ".:-[]".contains(character))
            {
                args.net_join = Some(address.to_string());
            }
        } else if args.root.is_none() && text.starts_with('/') {
            args.root = Some(text.to_string());
        }
    }
    args
}

/// Resolves the files directory from the parsed arguments, the environment, or the
/// package default.
pub fn resolve_root(args: &Args) -> String {
    if let Some(root) = &args.root {
        return root.clone();
    }
    if let Ok(root) = std::env::var("THA_ROOT") {
        if root.starts_with('/') && root.len() > 1 {
            return root;
        }
    }
    DEFAULT_ROOT.to_string()
}

/// Seed for this session: the parsed value, or the wall clock.
pub fn resolve_seed(args: &Args) -> u64 {
    match args.seed {
        Some(seed) => seed,
        None => {
            let nanos = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map(|duration| duration.as_nanos())
                .unwrap_or(0x5EED);
            Rng::seed_from_time(nanos)
        }
    }
}

/// Runs one engine session and returns the process exit code.
pub fn run_engine(args: Args) -> i32 {
    let root = resolve_root(&args);
    let seed = resolve_seed(&args);
    // The launcher imports a title into `<filesDir>/games/<id>` and drops the engine's
    // own saves in `<filesDir>/saves/<engine id>`. Both matter, and this is the line that
    // used to confuse them: the data root was built correctly here and then the *scan*
    // below was handed the files directory instead, which appends the game id again.
    let import_root = import_root(&root);
    let mut paths = EnginePaths::from_internal_storage(&root, ENGINE_ID);
    // The importer writes the player's files under the *game's* id (`games/th19`,
    // `games/th20`), while this engine's own config, saves and log stay under its own id.
    paths.data = import_root.join(GAME_ID);
    if let Err(error) = paths.ensure_save_dir() {
        // The host reports this properly; make sure the log location exists first is
        // not possible, so print through stderr, which Android routes to logcat.
        eprintln!("tha19: cannot create save directory: {}", error.headline());
        return 1;
    }
    log_file::set_log_file(paths.log_file());
    // Developer Mode's Play path asks for an inspection: the same document the settings
    // screen offers to export, written without starting a game. Returning here is what
    // keeps "Play" from meaning "play" while the switch is on, and the exit status tells
    // the launcher whether a document exists.
    if args.inspect {
        return tha_data::inspection::inspect_command(
            tha_data::manifest::Game::Th19,
            &import_root,
            &paths.save,
            ENGINE_ID,
            VERSION,
            log_file::tail(LOG_TAIL_BYTES).as_deref(),
        );
    }

    engine_log!(
        "tha19 {} starting (root={}, seed={})",
        VERSION,
        root,
        seed
    );
        // Developer Mode, when the launcher enabled it, also asks for a diagnostic report: it
    // is written here, at startup, so what the player exports describes the launch that
    // actually happened. With the switch off nothing is written and this is a no-op.
    // The log tail is handed over rather than `None`: a report exported after a failed
    // launch used to say `log_present: "no"` for a log that was sitting next to it.
    let log_tail = log_file::tail(LOG_TAIL_BYTES);
    // One reading of the switch for the whole launch: the two documents it gates must agree
    // about it, and a toggle in between them would leave a report with no inspection beside
    // it or the other way round.
    let developer_mode = tha_data::report::developer_mode_enabled(|name| std::env::var(name).ok());
    match tha_data::report::write_startup_report_when(
        developer_mode,
        tha_data::manifest::Game::Th19,
        &import_root,
        &paths.save,
        ENGINE_ID,
        VERSION,
        log_tail.as_deref(),
    ) {
        Ok(Some(path)) => engine_log!("diagnostic report: {}", path.display()),
        Ok(None) => {}
        Err(error) => engine_log!("diagnostic report not written: {}", error),
    }
    // And the inspection document for the same launch. Play writes both: the report above
    // says what this run did, this one says what the title's import contains. A launch
    // reaches the game through more than `--inspect` — "Play anyway" after a failed
    // inspection, and any start with the switch flipped on mid-folder — so the document is
    // written here too, rather than only by the inspect path that returns before this line.
    match tha_data::inspection::write_report(
        tha_data::manifest::Game::Th19,
        &import_root,
        &paths.save,
        ENGINE_ID,
        VERSION,
        developer_mode,
    ) {
        Ok(Some(path)) => engine_log!("inspection document: {}", path.display()),
        Ok(None) => {}
        Err(error) => engine_log!("inspection document not written: {}", error),
    }

    // What the player imported, stated before anything is drawn. If the archives are not
    // there, this stops here and names them: an engine that cannot read TH19's own data
    // has nothing authentic to run.
    let data = tha_data::manifest::scan(
        &import_root,
        tha_data::manifest::Game::Th19,
        tha_data::manifest::ScanOptions::inventory_only(),
    );
    engine_log!("{}", data.to_text());
    // Music is reported, not required: the launcher offers Play on the archive alone.
    if !data.is_complete() {
        engine_log!("tha19: the soundtrack is incomplete; the game will run silently");
    }
    if !data.is_playable() {
        let detail = data.to_text();
        paths.write_last_error("The original TH19 game data is not imported", &detail);
        engine_log!("tha19: not starting, the game archive is not usable");
        eprintln!("tha19: {}", detail);
        return EXIT_DATA_MISSING;
    }

    // The player's own soundtrack, if it was imported. Music is optional here, but what
    // is not acceptable is generated audio standing in for it: with no soundtrack the
    // engine runs silently and says so, which is the truth a player can check.
    let soundtrack = match ImportedSoundtrack::open(
        tha_data::manifest::Game::Th19,
        &paths.data,
        0,
    ) {
        Ok(Some(music)) => {
            engine_log!("tha19: soundtrack {} ({})", music.name(), music.directory().display());
            Some(music)
        }
        Ok(None) => {
            engine_log!("tha19: no soundtrack imported; running silently");
            None
        }
        Err(error) => {
            engine_log!("tha19: the soundtrack could not be read: {error}; running silently");
            None
        }
    };

    // The player's sprites, decoded out of the archive the gate just accepted. Loading
    // them here proves the reader against the real file set at run time; the engines do
    // not draw from them yet, and say so rather than pretending otherwise.
    let art = match tha_platform::art::ImportedArt::open(tha_data::manifest::Game::Th19, &paths.data)
    {
        Ok(Some(art)) => {
            engine_log!("tha19: art {}", art.describe());
            Some(art)
        }
        Ok(None) => {
            engine_log!("tha19: no animation archive; drawing the engine's own shapes");
            None
        }
        Err(error) => {
            engine_log!("tha19: the animation archive could not be read: {error}");
            None
        }
    };

    let mut engine = Engine::new(Some(&paths), seed);
    // Recorded before the values move into the engine.
    let had_art = art.is_some();
    let had_music = soundtrack.is_some();
    if let Some(art) = art {
        engine.use_imported_art(art);
    }
    engine.use_imported_music(soundtrack);
    engine.net_host = args.net_host;
    engine.net_join = args.net_join.clone();
    if let Some(port) = args.net_host {
        engine_log!("tha19: network host on port {}", port);
    }
    if let Some(address) = &args.net_join {
        engine_log!("tha19: network join {}", address);
    }
    // This launch owns exactly one runtime. Starting it here, with the resources that
    // actually loaded, is what lets the log and the launcher tell a clean exit from a
    // runtime that never started or one that started twice.
    let mut lifecycle = crate::lifecycle::Lifecycle::new();
    let mut loaded: Vec<&'static str> = Vec::new();
    if had_music {
        loaded.push("music");
    }
    if had_art {
        loaded.push("art");
    }
    if let Err(refusal) = lifecycle.start(loaded) {
        engine_log!("tha19: refusing a second runtime: {refusal:?}");
        return EXIT_ALREADY_RUNNING;
    }
    let code = host::run(
        engine,
        HostConfig {
            title: WINDOW_TITLE,
            paths: &paths,
        },
    );
    // The host has already run the engine's own shutdown and torn down its SDL objects;
    // this releases the ledger and says what it held, so an exit leaves nothing behind.
    let released = lifecycle.stop();
    engine_log!(
        "tha19: runtime stopped, released {} resource(s): {}",
        released.len(),
        lifecycle.describe()
    );
    report_engine_exit(&paths, code);
    code
}

/// Where the launcher puts a title's files, from the app's files directory.
///
/// `<filesDir>/games/th19` — not `<filesDir>/th19`. Getting this wrong is what made
/// all three titles exit on their first frame on a real device: the archive was reported
/// missing, the data gate refused to start, and the launcher saw the window vanish.
fn import_root(files_dir: &str) -> std::path::PathBuf {
    tha_data::manifest::games_dir(Path::new(files_dir))
}

/// Leaves a message behind when the engine stops for any reason other than a clean quit.
///
/// The Activity finishes as soon as `SDL_main` returns, which from the player's side is
/// the window vanishing. The launcher reads `last_error.txt` on resume, so writing it here
/// turns an unexplained close into a sentence — with the log tail that goes with it.
fn report_engine_exit(paths: &EnginePaths, code: i32) {
    if code == 0 {
        return;
    }
    // `host::run` explains a failure to start in more detail than an exit code can;
    // leave that message alone rather than replacing it with "the window closed".
    if paths.error_file().exists() {
        return;
    }
    let detail = log_file::tail(LOG_TAIL_BYTES).unwrap_or_default();
    paths.write_last_error(
        &format!("The TH19 engine stopped with exit code {code}"),
        &detail,
    );
    eprintln!("tha19: engine stopped with exit code {code}");
}

/// Collects `argv` into owned strings.
///
/// # Safety
///
/// `argc`/`argv` must be the parameters SDL hands to `SDL_main`: `argv` points to
/// `argc` NUL-terminated strings. Entries that are null or not valid UTF-8 are skipped.
unsafe fn collect_args(argc: i32, argv: *const *const c_char) -> Vec<String> {
    let mut out = Vec::new();
    if argv.is_null() || argc <= 0 {
        return out;
    }
    let limit = argc.min(32) as usize;
    for index in 0..limit {
        let pointer = *argv.add(index);
        if pointer.is_null() {
            continue;
        }
        match CStr::from_ptr(pointer).to_str() {
            Ok(text) => out.push(text.to_string()),
            Err(_) => continue,
        }
    }
    out
}

/// The symbol the launcher's SDL2 Java glue calls on the game thread.
///
/// # Safety
///
/// Called by SDL with its own `argc`/`argv`; the pointers are only read inside
/// [`collect_args`].
#[no_mangle]
pub unsafe extern "C" fn SDL_main(argc: i32, argv: *const *const c_char) -> i32 {
    let arguments = collect_args(argc, argv);
    let args = parse_args(arguments);
    run_engine(args)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parse(list: &[&str]) -> Args {
        parse_args(list.iter().copied())
    }

    #[test]
    fn the_program_name_is_not_a_path() {
        let args = parse(&["SDL_app"]);
        assert!(args.root.is_none());
    }

    #[test]
    fn root_can_be_given_either_way() {
        assert_eq!(parse(&["SDL_app", "--root=/data/x"]).root.as_deref(), Some("/data/x"));
        assert_eq!(parse(&["SDL_app", "--root", "/data/y"]).root.as_deref(), Some("/data/y"));
    }

    #[test]
    fn a_bare_absolute_path_is_the_root() {
        assert_eq!(
            parse(&["SDL_app", "/data/user/0/org.touhou.android/files"]).root.as_deref(),
            Some("/data/user/0/org.touhou.android/files")
        );
    }

    #[test]
    fn the_inspection_flag_is_read_and_is_only_a_flag() {
        // Developer Mode's Play passes `--inspect`: the engine then writes the inspection
        // document and starts nothing. The flag cannot turn anything else on by itself —
        // whether a report may be written is decided by THA_DEVELOPER_MODE.
        let args = parse(&["SDL_app", "--root=/data/x", "--inspect"]);
        assert!(args.inspect);
        assert_eq!(args.root.as_deref(), Some("/data/x"));
        assert!(!parse(&["SDL_app", "--root=/data/x"]).inspect);
        // A value that merely starts with the word is not the flag.
        assert!(!parse(&["SDL_app", "--inspect=1"]).inspect);
    }

    #[test]
    fn a_seed_parses_and_garbage_is_ignored() {
        assert_eq!(parse(&["SDL_app", "--seed=42"]).seed, Some(42));
        assert_eq!(parse(&["SDL_app", "--seed=notanumber"]).seed, None);
        assert!(parse(&["SDL_app", "--seed="]).seed.is_none());
    }

    #[test]
    fn network_arguments_are_parsed_and_bounded() {
        assert_eq!(parse(&["SDL_app", "--net-host=7777"]).net_host, Some(7777));
        assert_eq!(parse(&["SDL_app", "--net-host=0"]).net_host, None);
        assert_eq!(parse(&["SDL_app", "--net-host=nope"]).net_host, None);
        assert_eq!(
            parse(&["SDL_app", "--net-join=192.168.1.5:7777"]).net_join.as_deref(),
            Some("192.168.1.5:7777")
        );
        // A bare host name is not enough: the port has to be there.
        assert!(parse(&["SDL_app", "--net-join=192.168.1.5"]).net_join.is_none());
        // An address with a slash or a space is refused rather than passed on.
        assert!(parse(&["SDL_app", "--net-join=/etc/passwd:1"]).net_join.is_none());
        assert!(parse(&["SDL_app", "--net-join=host name:1"]).net_join.is_none());
    }

    #[test]
    fn garbage_arguments_do_not_panic() {
        let args = parse(&["SDL_app", "hello", "--root", "", "--unknown=1", "", "--"]);
        assert!(args.root.is_none() || args.root.as_deref() == Some(""));
    }

    #[test]
    fn the_default_root_is_the_package_files_directory() {
        let args = Args::default();
        // The environment variable is not set in the test process on CI.
        if std::env::var("THA_ROOT").is_err() {
            assert_eq!(resolve_root(&args), DEFAULT_ROOT);
        }
        assert_ne!(resolve_seed(&args), 0);
    }

    #[test]
    fn the_import_root_is_where_the_launcher_imports() {
        let files = "/data/user/0/org.touhou.android/files";
        let root = import_root(files);
        assert_eq!(root, Path::new(files).join("games"));
        assert!(
            root.join("th19").ends_with(Path::new("games").join("th19")),
            "the engine must read <filesDir>/games/th19, not <filesDir>/th19: {}",
            root.join("th19").display()
        );
    }

    #[test]
    fn a_null_argv_yields_no_arguments() {
        // SAFETY: passing a null pointer and a zero count is the documented guard path.
        let arguments = unsafe { collect_args(0, std::ptr::null()) };
        assert!(arguments.is_empty());
    }
}
