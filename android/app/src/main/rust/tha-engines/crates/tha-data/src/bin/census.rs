//! `tha-data-census`: read every entry of an import, and say what is in it.
//!
//! ```text
//! tha-data-census games/th20                       # describe, print the JSON
//! tha-data-census games/th20/th20.dat              # one archive
//! tha-data-census games --out=census.json          # every title below games/
//! tha-data-census games/th19 --extract=th19-files  # write every entry out
//! tha-data-census games/th20 --budget=900000000    # a bigger byte budget
//! tha-data-census games/th20 --per-entry=65536     # read at most 64 KiB of any entry
//! ```
//!
//! The difference between this and `tha-data-probe` is what it is for. The probe reports
//! what a *device* imported, in the words of the launcher. This reads the archives
//! themselves — every entry, whole, up to a byte budget — and can write them out, which is
//! what a reader for a format nobody has decoded yet has to be built against.
//!
//! Exit status: 0 when every archive it found was opened, 1 when one could not be, 2 on a
//! usage error.

use std::path::PathBuf;
use std::process::ExitCode;

use tha_data::census::{self, Options};

fn usage() {
    eprintln!("usage: tha-data-census <path> [--out=<file>] [--extract=<dir>]");
    eprintln!("                      [--budget=<bytes>] [--per-entry=<bytes>] [--strings=<count>]");
    eprintln!();
    eprintln!("  <path>          a game directory, a games directory, or one .dat archive");
    eprintln!("  --out=<file>    write the census JSON there instead of stdout");
    eprintln!("  --extract=<dir> write every entry below <dir>/<archive name>/");
    eprintln!("  --budget        bytes of entry data this run may read (default 800 MiB)");
    eprintln!("  --per-entry     bytes of any one entry to read; 0 reads whole entries");
    eprintln!("  --strings       printable runs to keep per unread format (default 8)");
}

fn main() -> ExitCode {
    let mut options = Options::default();
    let mut out: Option<PathBuf> = None;
    let mut target: Option<PathBuf> = None;

    for argument in std::env::args().skip(1) {
        if argument == "--help" || argument == "-h" {
            usage();
            return ExitCode::from(2);
        }
        if let Some(value) = argument.strip_prefix("--out=") {
            out = Some(PathBuf::from(value));
            continue;
        }
        if let Some(value) = argument.strip_prefix("--extract=") {
            options.extract = Some(PathBuf::from(value));
            continue;
        }
        if let Some(value) = argument.strip_prefix("--budget=") {
            match value.parse::<usize>() {
                Ok(bytes) if bytes > 0 => options.budget = bytes,
                _ => {
                    eprintln!("--budget needs a positive number of bytes");
                    return ExitCode::from(2);
                }
            }
            continue;
        }
        if let Some(value) = argument.strip_prefix("--per-entry=") {
            match value.parse::<usize>() {
                Ok(bytes) => options.per_entry = bytes,
                Err(_) => {
                    eprintln!("--per-entry needs a number of bytes");
                    return ExitCode::from(2);
                }
            }
            continue;
        }
        if let Some(value) = argument.strip_prefix("--strings=") {
            match value.parse::<usize>() {
                Ok(count) => options.strings = count,
                Err(_) => {
                    eprintln!("--strings needs a count");
                    return ExitCode::from(2);
                }
            }
            continue;
        }
        if argument.starts_with("--") {
            eprintln!("unknown flag {argument}");
            usage();
            return ExitCode::from(2);
        }
        if target.is_some() {
            eprintln!("one path at a time: this run already has {}", target.unwrap().display());
            return ExitCode::from(2);
        }
        target = Some(PathBuf::from(argument));
    }

    let Some(target) = target else {
        usage();
        return ExitCode::from(2);
    };

    let census = census::census_path(&target, &options);
    let json = census.to_json();
    match out {
        Some(path) => {
            if let Err(error) = std::fs::write(&path, json.as_bytes()) {
                eprintln!("{}: {error}", path.display());
                return ExitCode::from(1);
            }
            eprintln!("{}", census.summary());
            eprintln!("written: {}", path.display());
        }
        None => {
            eprintln!("{}", census.summary());
            print!("{json}");
        }
    }

    if census.archives.is_empty() || census.archives.iter().any(|archive| archive.note.is_some()) {
        return ExitCode::from(1);
    }
    ExitCode::SUCCESS
}
