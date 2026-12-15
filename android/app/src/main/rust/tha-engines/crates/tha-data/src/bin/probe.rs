//! `tha-data-probe`: print what an imported game directory actually contains.
//!
//! Run it against a copy of a phone's import tree, or against `<filesDir>/games` pulled off
//! a device with `adb pull`:
//!
//! ```text
//! tha-data-probe <games-dir>            # every game directory below it
//! tha-data-probe <games-dir> th20       # one title
//! tha-data-probe --inventory <games-dir> # names and sizes only, no image decoding
//! ```
//!
//! Exit status: 0 when every game it examined has its required files, 1 when one does
//! not, 2 on a usage error. This is the same code the engines run in the app, so a probe
//! that reports a title as complete is reporting what the engine will find.

use std::process::ExitCode;

use tha_data::manifest::{self, Game, ScanOptions};

fn main() -> ExitCode {
    let mut arguments: Vec<String> = std::env::args().skip(1).collect();
    let mut options = ScanOptions::default();
    if let Some(position) = arguments.iter().position(|argument| argument == "--inventory") {
        arguments.remove(position);
        options = ScanOptions::inventory_only();
    }
    if arguments.is_empty() || arguments[0] == "--help" || arguments[0] == "-h" {
        eprintln!(
            "usage: tha-data-probe [--inventory] <games-dir> [th075|th19|th20]\n\n\
             Prints the archives, sprite sheets and music tracks found in each imported\n\
             game directory, and every file that is missing."
        );
        return ExitCode::from(2);
    }
    let root = std::path::PathBuf::from(&arguments[0]);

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
