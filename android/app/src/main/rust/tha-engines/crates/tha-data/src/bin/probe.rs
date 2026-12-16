//! `tha-data-probe`: print what an imported game directory actually contains.
//!
//! Run it against a copy of a phone's import tree, or against `<filesDir>/games` pulled off
//! a device with `adb pull`:
//!
//! ```text
//! tha-data-probe <games-dir>            # every game directory below it
//! tha-data-probe <games-dir> th20       # one title
//! tha-data-probe --inventory <games-dir> # names and sizes only, no image decoding
//! tha-data-probe --json <path> --developer-mode <games-dir> [th20]  # the JSON report
//! tha-data-probe --inspect <path> --developer-mode <games-dir> th20  # game inspection
//! tha-data-probe --inspect <path> --budget=20000 ...      # the same, in a smaller budget
//! ```
//!
//! `--json` writes the same diagnostic document the engines write on a phone
//! (`tha_data::report`), so a bug report can be reproduced on a desktop with the same
//! schema, the same size cap and the same privacy rules. It refuses to write anything
//! without `--developer-mode`: the gate is in the generator, not only in the launcher.
//!
//! Exit status: 0 when every game it examined has its required files, 1 when one does
//! not, 2 on a usage error. This is the same code the engines run in the app, so a probe
//! that reports a title as complete is reporting what the engine will find.

use std::path::PathBuf;
use std::process::ExitCode;

use tha_data::inspection;
use tha_data::manifest::{self, Game, ScanOptions};
use tha_data::report::{self, Environment, Request};

fn main() -> ExitCode {
    let mut arguments: Vec<String> = std::env::args().skip(1).collect();
    let mut options = ScanOptions::default();
    let mut json: Option<String> = None;
    let mut inspect: Option<String> = None;
    let mut budget: Option<usize> = None;
    let mut developer_mode = false;
    while let Some(position) = arguments.iter().position(|argument| {
        argument == "--inventory"
            || argument == "--json"
            || argument == "--inspect"
            || argument == "--developer-mode"
            || argument.starts_with("--budget=")
    }) {
        let flag = arguments.remove(position);
        match flag.as_str() {
            "--inventory" => options = ScanOptions::inventory_only(),
            "--developer-mode" => developer_mode = true,
            "--json" => {
                if arguments.is_empty() {
                    eprintln!("--json needs a path");
                    return ExitCode::from(2);
                }
                json = Some(arguments.remove(0));
            }
            other if other.starts_with("--budget=") => {
                match other.trim_start_matches("--budget=").parse::<usize>() {
                    Ok(value) if value > 0 => budget = Some(value),
                    _ => {
                        eprintln!("--budget needs a positive number of bytes");
                        return ExitCode::from(2);
                    }
                }
            }
            "--inspect" => {
                if arguments.is_empty() {
                    eprintln!("--inspect needs a path");
                    return ExitCode::from(2);
                }
                inspect = Some(arguments.remove(0));
            }
            _ => unreachable!("the loop only matches these flags"),
        }
    }
    if json.is_some() && inspect.is_some() {
        eprintln!("--json and --inspect write different documents; ask for one of them");
        return ExitCode::from(2);
    }
    if arguments.is_empty() || arguments[0] == "--help" || arguments[0] == "-h" {
        eprintln!(
            "usage: tha-data-probe [--inventory] <games-dir> [th075|th19|th20]\n\n\
             Prints the archives, sprite sheets and music tracks found in each imported\n\
             game directory, and every file that is missing."
        );
        return ExitCode::from(2);
    }
    let root = PathBuf::from(&arguments[0]);
    if (json.is_some() || inspect.is_some()) && !developer_mode {
        eprintln!(
            "refusing to write a report: --developer-mode was not given.\n\
             Both the diagnostic report and the inspection document are only produced while\n\
             Developer Mode is enabled."
        );
        return ExitCode::from(2);
    }

    let manifests = match arguments.get(1) {
        Some(id) => match Game::from_id(id) {
            Some(game) => vec![manifest::scan(&root, game, options)],
            None => {
                eprintln!("unknown game id {id:?}; expected th075, th19 or th20");
                return ExitCode::from(2);
            }
        },
        None => match manifest::scan_dir(&root) {
            Ok(manifests) => manifests,
            Err(error) => {
                eprintln!("{error}");
                return ExitCode::from(1);
            }
        },
    };

    if let (Some(path), Some(game)) = (&json, arguments.get(1).and_then(|id| Game::from_id(id))) {
        return write_json(std::path::Path::new(path), &root, game, &manifests[0]);
    }
    if let Some(path) = &inspect {
        // One title per document: an inspection is about what *this* import contains, and a
        // document covering three titles could be handed out as if it described the one the
        // player selected.
        let Some(game) = arguments.get(1).and_then(|id| Game::from_id(id)) else {
            eprintln!("--inspect asks about one title: name it (th075, th19 or th20)");
            return ExitCode::from(2);
        };
        return write_inspection(std::path::Path::new(path), &root, game, options, budget);
    }

    let mut complete = true;
    for manifest in &manifests {
        println!("{}", manifest.to_text());
        if !manifest.is_complete() {
            complete = false;
        }
    }
    if complete {
        ExitCode::SUCCESS
    } else {
        ExitCode::from(1)
    }
}

/// Write the diagnostic document for one game.
fn write_json(path: &std::path::Path, root: &std::path::Path, game: Game, _manifest: &manifest::Manifest) -> ExitCode {
    let mut environment = Environment {
        platform: "host".into(),
        engine_id: "tha-data-probe".into(),
        engine_version: env!("CARGO_PKG_VERSION").into(),
        app_version: std::env::var(report::variables::APP_VERSION).ok(),
        android_release: None,
        android_sdk: None,
        device_model: None,
        abis: vec![std::env::consts::ARCH.to_string()],
        selected_game: Some(game.id().to_string()),
    };
    if environment.app_version.is_none() {
        environment.app_version = Some(env!("CARGO_PKG_VERSION").into());
    }
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.as_secs())
        .unwrap_or(0);
    // The engine's own log, when this probe is run against a pulled save directory.
    let log_path = root
        .parent()
        .map(|parent| parent.join("saves"))
        .map(|saves| saves.join(format!("tha{}", game.id().trim_start_matches("th"))))
        .map(|directory| directory.join("engine.log"));
    let log_text = log_path.and_then(|path| std::fs::read_to_string(path).ok());

    let mut request = Request::new(environment, game, root);
    request.developer_mode = true;
    request.generated_at_unix_seconds = now;
    request.log_text = log_text;
    let document = match report::build(&request) {
        Ok(document) => document,
        Err(error) => {
            eprintln!("{error}");
            return ExitCode::from(1);
        }
    };
    let bytes = document.as_bytes();
    if let Err(error) = std::fs::write(path, bytes) {
        eprintln!("cannot write {}: {error}", path.display());
        return ExitCode::from(1);
    }
    println!(
        "wrote {} ({} bytes, {} of {} allowed)",
        path.display(),
        bytes.len(),
        bytes.len(),
        report::MAX_REPORT_BYTES
    );
    ExitCode::SUCCESS
}

/// Write the game inspection document for one title.
///
/// Unlike the diagnostic report this is not about a launch: it is what the import
/// contains and what an engine would have to do with it. `--developer-mode` is required
/// before this function is reached, and the generator checks the flag again itself.
fn write_inspection(
    path: &std::path::Path,
    root: &std::path::Path,
    game: Game,
    options: ScanOptions,
    budget: Option<usize>,
) -> ExitCode {
    let mut environment = Environment {
        platform: "host".into(),
        engine_id: "tha-data-probe".into(),
        engine_version: env!("CARGO_PKG_VERSION").into(),
        app_version: std::env::var(report::variables::APP_VERSION).ok(),
        android_release: None,
        android_sdk: None,
        device_model: None,
        abis: vec![std::env::consts::ARCH.to_string()],
        selected_game: Some(game.id().to_string()),
    };
    if environment.app_version.is_none() {
        environment.app_version = Some(env!("CARGO_PKG_VERSION").into());
    }
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.as_secs())
        .unwrap_or(0);
    let mut request = inspection::Request::new(environment, game, root);
    request.developer_mode = true;
    request.generated_at_unix_seconds = now;
    request.decode_images = options.decode_images;
    if let Some(budget) = budget {
        // Tests ask for a small budget to see the truncation ladder work; a launch never
        // does, because the launcher's own ceiling is the same constant.
        request.max_bytes = budget;
    }
    let document = match inspection::build(&request) {
        Ok(document) => document,
        Err(error) => {
            eprintln!("{error}");
            return ExitCode::from(1);
        }
    };
    if let Err(error) = std::fs::write(path, document.as_bytes()) {
        eprintln!("cannot write {}: {error}", path.display());
        return ExitCode::from(1);
    }
    println!(
        "wrote {} ({} bytes, {} allowed)",
        path.display(),
        document.len(),
        inspection::MAX_DOCUMENT_BYTES
    );
    ExitCode::SUCCESS
}
