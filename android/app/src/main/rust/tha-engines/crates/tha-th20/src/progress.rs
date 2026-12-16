//! Lives, bombs and the fragments that buy them.
//!
//! In *Fossilized Wonders* a bomb item arrives in pieces: three bomb fragments make one
//! bomb, and the fragments reset when the bomb stock is already full. Lives work the same
//! way through life fragments. The caps and the fragment thresholds are the game's, read
//! from `eagler-touhou`'s `ports/th20/src/{item_system/rewards.cpp,hud_system/enable.cpp}`:
//!
//! * lives and bombs are clamped to `0..=7` (`clamp(...,0,7)` on both counters),
//! * a bomb counter may hold up to ten while the maximum is seven,
//! * bomb fragments reset when they pass two, i.e. **three fragments = one bomb**,
//! * life fragments use a threshold of three per life in the normal tables.
//!
//! Not established here: the starting counters. Three lives and three bombs is what this
//! engine starts a run with; the game's own value has not been read out of its initialisation
//! code, so it is named as this engine's choice rather than presented as the game's.

use crate::world::Sound;

/// Lives the engine starts a run with, before stones.
pub const STARTING_LIVES: u8 = 3;
/// Bombs the engine starts a run with.
pub const STARTING_BOMBS: u8 = 3;
/// The game's cap on both lives and bombs.
pub const MAX_LIVES: u8 = 7;
pub const MAX_BOMBS: u8 = 7;
/// Fragments needed for one extra bomb.
pub const BOMB_FRAGMENT_THRESHOLD: u8 = 3;
/// Fragments needed for one extra life in the normal tables.
pub const LIFE_FRAGMENT_THRESHOLD: u8 = 3;

/// What an item gives the player.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Reward {
    Points,
    Power,
    Bomb,
    Life,
    /// One third of a bomb, per [`BOMB_FRAGMENT_THRESHOLD`].
    BombFragment,
    /// One third of a life, per [`LIFE_FRAGMENT_THRESHOLD`].
    LifeFragment,
}

/// The player's stock and the fragments towards the next unit.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Progress {
    lives: u8,
    bombs: u8,
    life_fragments: u8,
    bomb_fragments: u8,
    /// How many times a life has been extended, which the game counts separately.
    extensions: u32,
    max_lives: u8,
    max_bombs: u8,
}

impl Progress {
    /// A fresh stock: the engine's starting lives plus any a stone grants.
    pub fn new(extra_lives: u8) -> Progress {
        Progress {
            lives: (STARTING_LIVES + extra_lives).min(MAX_LIVES),
            bombs: STARTING_BOMBS,
            life_fragments: 0,
            bomb_fragments: 0,
            extensions: 0,
            max_lives: MAX_LIVES,
            max_bombs: MAX_BOMBS,
        }
    }

    pub fn lives(&self) -> u8 {
        self.lives
    }

    pub fn bombs(&self) -> u8 {
        self.bombs
    }

    pub fn life_fragments(&self) -> u8 {
        self.life_fragments
    }

    pub fn bomb_fragments(&self) -> u8 {
        self.bomb_fragments
    }

    pub fn extensions(&self) -> u32 {
        self.extensions
    }

    pub fn max_lives(&self) -> u8 {
        self.max_lives
    }

    pub fn max_bombs(&self) -> u8 {
        self.max_bombs
    }

    /// Sets the life count, for a death or a test.
    pub fn set_lives(&mut self, lives: u8) {
        self.lives = lives.min(self.max_lives);
        if self.lives >= self.max_lives {
            self.life_fragments = 0;
        }
    }

    /// Spends a bomb. False when there is none, in which case nothing changes.
    pub fn spend_bomb(&mut self) -> bool {
        if self.bombs == 0 {
            return false;
        }
        self.bombs -= 1;
        if self.bombs >= self.max_bombs {
            self.bomb_fragments = 0;
        }
        true
    }

    /// One life lost. Returns false when that was the last one.
    pub fn lose_life(&mut self) -> bool {
        if self.lives == 0 {
            return false;
        }
        self.lives -= 1;
        if self.lives >= self.max_lives {
            self.life_fragments = 0;
        }
        self.lives > 0
    }

    /// Adds a whole bomb, respecting the cap. Returns true when it fitted.
    pub fn add_bomb(&mut self) -> bool {
        if self.bombs >= self.max_bombs {
            self.bomb_fragments = 0;
            return false;
        }
        self.bombs += 1;
        if self.bombs >= self.max_bombs {
            self.bomb_fragments = 0;
        }
        true
    }

    /// Adds a whole life. Returns true when it fitted.
    pub fn add_life(&mut self) -> bool {
        if self.lives >= self.max_lives {
            self.life_fragments = 0;
            return false;
        }
        self.lives += 1;
        if self.lives >= self.max_lives {
            self.life_fragments = 0;
        }
        true
    }

    /// One third of a bomb. Returns true when the third fragment arrived and a bomb was won.
    pub fn add_bomb_fragments(&mut self, amount: u8) -> bool {
        if self.bombs >= self.max_bombs {
            self.bomb_fragments = 0;
            return false;
        }
        let mut gained = false;
        for _ in 0..amount {
            self.bomb_fragments += 1;
            if self.bomb_fragments >= BOMB_FRAGMENT_THRESHOLD {
                self.bomb_fragments = 0;
                gained |= self.add_bomb();
            }
        }
        gained
    }

    /// One third of a life. Returns true when a life was extended.
    pub fn add_life_fragments(&mut self, amount: u8) -> bool {
        if self.lives >= self.max_lives {
            self.life_fragments = 0;
            return false;
        }
        let mut gained = false;
        for _ in 0..amount {
            self.life_fragments += 1;
            if self.life_fragments >= LIFE_FRAGMENT_THRESHOLD {
                self.life_fragments = 0;
                if self.add_life() {
                    self.extensions += 1;
                    gained = true;
                }
            }
        }
        gained
    }

    /// Applies an item, returning the sound the run should play.
    pub fn collect(&mut self, reward: Reward) -> Option<Sound> {
        match reward {
            Reward::Points | Reward::Power => None,
            Reward::Bomb => {
                self.add_bomb();
                Some(Sound::Item)
            }
            Reward::Life => {
                if self.add_life() {
                    self.extensions += 1;
                }
                Some(Sound::Item)
            }
            Reward::BombFragment => {
                if self.add_bomb_fragments(1) {
                    Some(Sound::Item)
                } else {
                    None
                }
            }
            Reward::LifeFragment => {
                if self.add_life_fragments(1) {
                    Some(Sound::Item)
                } else {
                    None
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn three_bomb_fragments_make_a_bomb_and_reset_the_count() {
        let mut progress = Progress::new(0);
        assert!(!progress.add_bomb_fragments(1));
        assert!(!progress.add_bomb_fragments(1));
        assert_eq!(progress.bomb_fragments(), 2);
        assert!(progress.add_bomb_fragments(1), "the third completes the bomb");
        assert_eq!(progress.bombs(), STARTING_BOMBS + 1);
        assert_eq!(progress.bomb_fragments(), 0);
    }

    #[test]
    fn fragments_are_dropped_once_the_stock_is_full() {
        let mut progress = Progress::new(0);
        while progress.bombs() < MAX_BOMBS {
            progress.add_bomb();
        }
        assert!(!progress.add_bomb_fragments(2), "nothing to fill");
        assert_eq!(progress.bomb_fragments(), 0);
        assert!(!progress.add_bomb(), "the cap holds");
        assert_eq!(progress.bombs(), MAX_BOMBS);
    }

    #[test]
    fn life_fragments_extend_a_life_and_are_counted_as_extensions() {
        let mut progress = Progress::new(0);
        assert!(!progress.add_life_fragments(1));
        assert!(!progress.add_life_fragments(1));
        assert!(progress.add_life_fragments(1));
        assert_eq!(progress.lives(), STARTING_LIVES + 1);
        assert_eq!(progress.life_fragments(), 0);
        assert_eq!(progress.extensions(), 1);
    }

    #[test]
    fn spending_a_bomb_needs_one_and_losing_the_last_life_ends_the_run() {
        let mut progress = Progress::new(0);
        assert!(progress.spend_bomb());
        assert_eq!(progress.bombs(), STARTING_BOMBS - 1);
        let mut empty = Progress::new(0);
        for _ in 0..STARTING_BOMBS {
            assert!(empty.spend_bomb());
        }
        assert!(!empty.spend_bomb(), "the stock is empty");
        let mut one = Progress::new(0);
        one.set_lives(1);
        assert!(!one.lose_life(), "the last life is the end");
        assert_eq!(one.lives(), 0);
    }

    #[test]
    fn the_caps_apply_to_lives_granted_by_stones_too() {
        let progress = Progress::new(40);
        assert_eq!(progress.lives(), MAX_LIVES, "a stone cannot pass the cap");
        let mut progress = Progress::new(0);
        while progress.lives() < MAX_LIVES {
            progress.add_life();
        }
        assert!(!progress.add_life());
        assert_eq!(progress.lives(), MAX_LIVES);
    }

    #[test]
    fn collecting_items_reports_what_the_run_should_sound() {
        let mut progress = Progress::new(0);
        assert_eq!(progress.collect(Reward::Points), None);
        progress.collect(Reward::BombFragment);
        progress.collect(Reward::BombFragment);
        assert_eq!(
            progress.collect(Reward::BombFragment),
            Some(Sound::Item),
            "the completing fragment is audible"
        );
    }
}
