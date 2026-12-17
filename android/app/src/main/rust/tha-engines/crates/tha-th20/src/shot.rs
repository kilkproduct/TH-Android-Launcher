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

/// Why a table was taken to be a character's.
///
/// The archive does not say which player a table belongs to, so the answer is an inference
/// and the log states which one was made. Getting it silently wrong would give the player
/// another character's shots, which looks like a working game.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Evidence {
    /// The entry name carries the character's name (`sht/reimu_a.sht`).
    Named,
    /// It is the only `.sht` in the archive.
    Only,
    /// It is `plNN.sht` and `NN` is the character's position in the roster — which is how
    /// TH20 names its own player tables (`pl00.sht`, `pl01.sht`).
    Roster,
}

impl Evidence {
    pub fn as_str(self) -> &'static str {
        match self {
            Evidence::Named => "the entry name",
            Evidence::Only => "the only table in the archive",
            Evidence::Roster => "the roster position in plNN.sht",
        }
    }
}

/// A shot table that was found in the player's own archive.
#[derive(Clone, Debug)]
pub struct LoadedShot {
    /// The archive entry it came from, for the log and the diagnostics report.
    pub name: String,
    pub table: Sht,
    /// What in the archive said this table belongs to this character.
    pub evidence: Evidence,
}

impl LoadedShot {
    /// One line for the log: where it came from, what is in it, and why it was taken.
    pub fn describe(&self) -> String {
        let rows: usize = self.table.patterns.iter().map(|pattern| pattern.len()).sum();
        format!(
            "{} ({} patterns, {} rows), chosen by {}",
            self.name,
            self.table.len(),
            rows,
            self.evidence.as_str()
        )
    }
}

/// The table chosen for a character, and the evidence behind the choice.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Pick {
    pub index: usize,
    pub evidence: Evidence,
}

/// The character's own name as it appears in resource names.
fn stem(character: Character) -> &'static str {
    match character {
        Character::Reimu => "reimu",
        Character::Marisa => "marisa",
    }
}

/// The player number in a `plNN.sht` entry name, when the name has one.
///
/// TH20's own archive holds `pl00.sht` and `pl01.sht` and nothing that carries a character's
/// name, so the numbering is the only handle the data offers.
fn player_number(name: &str) -> Option<usize> {
    let file = name.rsplit('/').next().unwrap_or(name);
    let stem = file.strip_suffix(".sht")?;
    let digits = stem.strip_prefix("pl")?;
    if digits.len() != 2 || !digits.bytes().all(|byte| byte.is_ascii_digit()) {
        return None;
    }
    digits.parse().ok()
}

/// Picks the entry for a character out of the archive's names.
///
/// In order: an entry whose name carries the character's name; the only `.sht` in the
/// archive; `plNN.sht` at the character's position in the roster. Two or more candidates
/// that none of those identify are ambiguous, and ambiguity is reported as `None` rather
/// than guessed.
pub fn choose_entry(names: &[String], character: Character) -> Option<Pick> {
    let candidates: Vec<usize> = names
        .iter()
        .enumerate()
        .filter(|(_, name)| name.to_ascii_lowercase().ends_with(".sht"))
        .map(|(index, _)| index)
        .collect();
    let needle = stem(character);
    if let Some(index) = candidates.iter().copied().find(|index| {
        names[*index].to_ascii_lowercase().contains(needle)
    }) {
        return Some(Pick { index, evidence: Evidence::Named });
    }
    if candidates.len() == 1 {
        return Some(Pick { index: candidates[0], evidence: Evidence::Only });
    }
    let position = character.roster_index();
    if let Some(index) = candidates
        .iter()
        .copied()
        .find(|index| player_number(&names[*index]) == Some(position))
    {
        return Some(Pick { index, evidence: Evidence::Roster });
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
    let Some(pick) = choose_entry(&names, character) else {
        return Ok(None);
    };
    let name = names[pick.index].clone();
    let bytes = archive.read(&name)?;
    let table = Sht::parse(&bytes)?;
    if table.is_empty() {
        return Ok(None);
    }
    Ok(Some(LoadedShot { name, table, evidence: pick.evidence }))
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
        assert_eq!(
            choose_entry(&list, Character::Reimu),
            Some(Pick { index: 0, evidence: Evidence::Named })
        );
        assert_eq!(
            choose_entry(&list, Character::Marisa),
            Some(Pick { index: 1, evidence: Evidence::Named })
        );
    }

    #[test]
    fn the_match_ignores_the_case_of_the_entry_name() {
        let list = names(&["SHT/REIMU_B.SHT"]);
        assert_eq!(
            choose_entry(&list, Character::Reimu),
            Some(Pick { index: 0, evidence: Evidence::Named })
        );
    }

    #[test]
    fn a_single_table_is_taken_even_without_a_name_match() {
        let list = names(&["shots.sht", "player.anm"]);
        assert_eq!(
            choose_entry(&list, Character::Marisa),
            Some(Pick { index: 0, evidence: Evidence::Only })
        );
    }

    #[test]
    fn two_unrelated_tables_are_ambiguous() {
        let list = names(&["a.sht", "b.sht"]);
        assert_eq!(choose_entry(&list, Character::Reimu), None);
    }

    #[test]
    fn th20s_own_player_tables_are_picked_by_their_number() {
        // What the archive on the device actually holds: two `.sht` entries, neither of
        // which carries a character's name. Treating that as ambiguous left the engine
        // firing its own cadence on a device whose shot tables were right there.
        let list = names(&["pl00.sht", "pl01.sht", "help_01.png"]);
        assert_eq!(
            choose_entry(&list, Character::Reimu),
            Some(Pick { index: 0, evidence: Evidence::Roster })
        );
        assert_eq!(
            choose_entry(&list, Character::Marisa),
            Some(Pick { index: 1, evidence: Evidence::Roster })
        );
    }

    #[test]
    fn a_player_number_that_no_character_holds_is_not_taken() {
        // Three tables and two characters: the extra one belongs to somebody else, and
        // neither roster position may land on it by accident.
        let list = names(&["pl02.sht", "pl03.sht"]);
        assert_eq!(choose_entry(&list, Character::Reimu), None);
        let list = names(&["pl00.sht", "pl00b.sht"]);
        assert_eq!(
            choose_entry(&list, Character::Marisa),
            None,
            "pl00b is not pl00, and nothing else names Marisa"
        );
    }

    #[test]
    fn the_evidence_says_how_the_table_was_chosen() {
        let list = names(&["pl00.sht", "pl01.sht"]);
        let pick = choose_entry(&list, Character::Reimu).expect("pl00 is Reimu's");
        assert_eq!(pick.evidence.as_str(), "the roster position in plNN.sht");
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
