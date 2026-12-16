//! Finding the player's own shot table in the imported archive.
//!
//! TH20 keeps each weapon's shots in a `.sht` resource: rows with a period, an angle,
//! an offset, a speed, a damage and a hit size. `tha_data::sht` reads the format; this
//! module decides *which* table belongs to the character being played and hands it to
//! the run, which then fires from its rows instead of from the engine's built-in cadence.
//!
//! What is known and what is not:
//!
//! * Known: a `.sht` holds several patterns, and the game's own weapon code picks the
//!   focused and unfocused patterns separately, so pattern 0 is used unfocused and
//!   pattern 1 focused here.
//! * Not known from the reference read so far: the archive names of those resources.
//!   So the loader matches on the character's name inside the entry name, falls back to
//!   the only `.sht` in the archive, and logs the choice. If it cannot decide, the run
//!   keeps its built-in cadence rather than pretending it found the game's shots.
//! * Not modelled: laser rows (`kind == 2`). They are counted, not faked.

use std::path::Path;

use tha_data::archive::Archive;
use tha_data::manifest::Game;
use tha_data::sht::Sht;

use crate::bombs::Character;

/// A shot table that was found in the player's own archive.
#[derive(Clone, Debug)]
pub struct LoadedShot {
    /// The archive entry it came from, for the log and the diagnostics report.
    pub name: String,
    pub table: Sht,
}

impl LoadedShot {
    /// One line for the log: where it came from and what is in it.
    pub fn describe(&self) -> String {
        let rows: usize = self.table.patterns.iter().map(Vec::len).sum();
        format!(
            "{} ({} patterns, {} rows)",
            self.name,
            self.table.len(),
            rows
        )
    }
}

/// The character's own name as it appears in resource names.
fn stem(character: Character) -> &'static str {
    match character {
        Character::Reimu => "reimu",
        Character::Marisa => "marisa",
    }
}

/// Picks the entry for a character out of the archive's names.
///
/// A name that carries the character's name wins; otherwise a lone `.sht` entry is used.
/// Two or more candidates with no name match is ambiguous, and ambiguity is reported as
/// `None` rather than guessed.
pub fn choose_entry(names: &[String], character: Character) -> Option<usize> {
    let candidates: Vec<usize> = names
        .iter()
        .enumerate()
        .filter(|(_, name)| {
            let lower = name.to_ascii_lowercase();
            lower.ends_with(".sht")
        })
        .map(|(index, _)| index)
        .collect();
    let needle = stem(character);
    if let Some(index) = candidates.iter().copied().find(|index| {
        let lower = names[*index].to_ascii_lowercase();
        lower.contains(needle)
    }) {
        return Some(index);
    }
    if candidates.len() == 1 {
        return Some(candidates[0]);
    }
    None
}

/// Loads the character's shot table from the archive in `directory`.
///
/// Returns `Ok(None)` when there is no archive or no `.sht` that could be identified, so
/// the caller can fall back to its own cadence and say so.
pub fn load(
    directory: &Path,
    character: Character,
) -> tha_data::Result<Option<LoadedShot>> {
    let path = directory.join(Game::Th20.archive_name());
    if !path.is_file() {
        return Ok(None);
    }
    let mut archive = Archive::open(&path)?;
    let names: Vec<String> = archive
        .entries()
        .iter()
        .map(|entry| entry.name.clone())
        .collect();
    let Some(index) = choose_entry(&names, character) else {
        return Ok(None);
    };
    let name = names[index].clone();
    let bytes = archive.read(&name)?;
    let table = Sht::parse(&bytes)?;
    if table.is_empty() {
        return Ok(None);
    }
    Ok(Some(LoadedShot { name, table }))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn names(list: &[&str]) -> Vec<String> {
        list.iter().map(|name| name.to_string()).collect()
    }

    #[test]
    fn the_characters_name_picks_its_table() {
        let list = names(&["sht/reimu_a.sht", "sht/marisa_a.sht", "player.anm"]);
        assert_eq!(choose_entry(&list, Character::Reimu), Some(0));
        assert_eq!(choose_entry(&list, Character::Marisa), Some(1));
    }

    #[test]
    fn the_match_ignores_the_case_of_the_entry_name() {
        let list = names(&["SHT/REIMU_B.SHT"]);
        assert_eq!(choose_entry(&list, Character::Reimu), Some(0));
    }

    #[test]
    fn a_single_table_is_taken_even_without_a_name_match() {
        let list = names(&["shots.sht", "player.anm"]);
        assert_eq!(choose_entry(&list, Character::Marisa), Some(0));
    }

    #[test]
    fn two_unrelated_tables_are_ambiguous() {
        let list = names(&["a.sht", "b.sht"]);
        assert_eq!(choose_entry(&list, Character::Reimu), None);
    }

    #[test]
    fn no_table_at_all_is_not_an_error() {
        let list = names(&["player.anm", "title.anm"]);
        assert_eq!(choose_entry(&list, Character::Reimu), None);
    }

    #[test]
    fn loading_from_a_directory_without_an_archive_is_none() {
        let directory = std::env::temp_dir().join(format!(
            "tha-th20-shot-none-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&directory);
        std::fs::create_dir_all(&directory).unwrap();
        assert!(load(&directory, Character::Reimu).unwrap().is_none());
        let _ = std::fs::remove_dir_all(directory);
    }
}
