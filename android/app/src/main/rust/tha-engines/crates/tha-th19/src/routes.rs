//! Who each character meets on their story route.
//!
//! A story run is four phases; the fourth ends in a boss, and in the game that boss is
//! another member of the cast — the route is the list of people a character faces on the
//! way through the story. This module owns that list.
//!
//! The route below is **this engine's assignment**, not the game's: the original's routes
//! are dialogue scripts this engine does not read, and inventing their text would be
//! inventing story. What is real here is the structure — four phases, a named opponent per
//! phase, a boss that is one of the nineteen characters, and the roster itself. Each
//! opponent is drawn in their own colour, so the field says who has arrived.
//!
//! The assignment is fixed and derived rather than random, so two peers, two runs and two
//! seeds all meet the same people: `ROSTER[(self + 1 + 5 * phase) % 19]`, skipping the
//! player's own character.

use crate::characters::{CharacterId, ROSTER};
use crate::world::PHASES;

/// The people a character meets, one per phase.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Route {
    phases: [CharacterId; PHASES as usize],
}

impl Route {
    /// The opponent of a 1-based phase, if that phase exists.
    pub fn opponent(&self, phase: u8) -> Option<CharacterId> {
        if phase == 0 || phase > PHASES {
            return None;
        }
        self.phases.get(usize::from(phase) - 1).copied()
    }

    /// The boss of the last phase.
    pub fn final_opponent(&self) -> CharacterId {
        self.phases[PHASES as usize - 1]
    }

    /// Every opponent in phase order.
    pub fn phases(&self) -> &[CharacterId; PHASES as usize] {
        &self.phases
    }
}

/// The route for a character.
pub fn route(character: CharacterId) -> Route {
    let roster = ROSTER.len();
    let start = ROSTER
        .iter()
        .position(|candidate| *candidate == character)
        .unwrap_or(0);
    let mut phases = [character; PHASES as usize];
    for (index, slot) in phases.iter_mut().enumerate() {
        // Steps of five over nineteen are coprime, so four phases never repeat a name and
        // never land on the player's own character twice in a row.
        let mut offset = 1 + index * 5;
        let mut candidate = ROSTER[(start + offset) % roster];
        while candidate == character {
            offset += 1;
            candidate = ROSTER[(start + offset) % roster];
        }
        *slot = candidate;
    }
    Route { phases }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nobody_fights_themselves() {
        for character in ROSTER {
            let route = route(character);
            for phase in 1..=PHASES {
                let opponent = route.opponent(phase).expect("a phase");
                assert_ne!(opponent, character, "{} meets themselves", character.profile().name);
            }
        }
    }

    #[test]
    fn a_route_has_four_distinct_opponents() {
        for character in ROSTER {
            let route = route(character);
            let mut names: Vec<CharacterId> = route.phases().to_vec();
            names.sort_by_key(|candidate| ROSTER.iter().position(|c| c == candidate));
            names.dedup();
            assert_eq!(names.len(), PHASES as usize, "{}", character.profile().name);
        }
    }

    #[test]
    fn the_route_is_the_same_every_time() {
        for character in ROSTER {
            assert_eq!(route(character), route(character));
        }
        assert_ne!(route(CharacterId::Reimu), route(CharacterId::Marisa));
    }

    #[test]
    fn the_last_phase_is_the_boss() {
        let route = route(CharacterId::Reimu);
        assert_eq!(route.final_opponent(), route.opponent(PHASES).unwrap());
        assert_eq!(route.opponent(PHASES + 1), None);
        assert_eq!(route.opponent(0), None);
    }
}
