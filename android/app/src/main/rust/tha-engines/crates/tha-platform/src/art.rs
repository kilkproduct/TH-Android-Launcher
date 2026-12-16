//! The player's sprites, loaded from a title's archive and drawn by the engine.
//!
//! `tha-data` reads an `.anm` entry: its THTX image page, its sprite table and its scripts.
//! This module is the join to the renderer, the same way [`crate::music`] joins the audio:
//! it opens the archive the player imported, decodes every animation entry it can, and
//! hands the engine sprite sheets it can blit. Nothing is generated: a sprite that is not
//! in the player's files is not drawn.
//!
//! An entry that fails to decode is counted and left out rather than aborting the load —
//! the pages that do decode are still the player's own art — but the count is reported so a
//! mismatch is visible instead of silent.

use std::path::Path;

use tha_core::canvas::{Canvas, SpriteSheet};
use tha_data::anm::{Anm, SpriteRect};
use tha_data::archive::Archive;
use tha_data::manifest::Game;

/// One decoded animation entry: its pages and the sprites cut out of them.
#[derive(Debug)]
pub struct ArtPage {
    /// The entry's name inside the archive.
    pub name: String,
    /// The image page, when the entry carries one.
    pub sheet: Option<SpriteSheet>,
    pub sprites: Vec<SpriteRect>,
}

impl ArtPage {
    /// Draws sprite `index` at `target`, scaled and faded. False when there is nothing to
    /// draw (no page, no such sprite, or the sprite is empty).
    pub fn draw(
        &self,
        index: usize,
        canvas: &mut Canvas,
        target: (f32, f32),
        scale: (f32, f32),
        alpha: f32,
    ) -> bool {
        let (Some(sheet), Some(sprite)) = (self.sheet.as_ref(), self.sprites.get(index)) else {
            return false;
        };
        if sprite.width <= 0.0 || sprite.height <= 0.0 {
            return false;
        }
        canvas.draw_sprite(
            sheet,
            (sprite.x, sprite.y, sprite.width, sprite.height),
            target,
            scale,
            alpha,
        );
        true
    }
}

/// Every animation entry the title's archive provides.
#[derive(Debug)]
pub struct ImportedArt {
    pages: Vec<ArtPage>,
    /// Entries that were found but could not be decoded.
    failed: usize,
}

impl ImportedArt {
    /// Loads the title's animation entries from its imported directory.
    ///
    /// `Ok(None)` when the game archive is not there: art is loaded after the data gate, so
    /// this is a "nothing to load" answer, not an error.
    pub fn open(game: Game, directory: &Path) -> tha_data::Result<Option<Self>> {
        let path = directory.join(game.archive_name());
        if !path.is_file() {
            return Ok(None);
        }
        let mut archive = Archive::open(&path)?;
        let names: Vec<String> = archive
            .entries()
            .iter()
            .filter(|entry| entry.extension().eq_ignore_ascii_case("anm"))
            .map(|entry| entry.name.clone())
            .collect();
        let mut pages = Vec::new();
        let mut failed = 0;
        for name in names {
            let Some(entry) = archive.entry(&name) else {
                continue;
            };
            let bytes = match archive.read_entry(entry.index) {
                Ok(bytes) => bytes,
                Err(_) => {
                    failed += 1;
                    continue;
                }
            };
            let parsed = match Anm::parse(&bytes) {
                Ok(parsed) => parsed,
                Err(_) => {
                    failed += 1;
                    continue;
                }
            };
            pages.extend(parsed.entries.into_iter().map(|entry| ArtPage {
                name: name.clone(),
                sheet: entry.texture.map(|image| SpriteSheet {
                    width: image.width,
                    height: image.height,
                    rgba: image.rgba,
                }),
                sprites: entry.sprites,
            }));
        }
        Ok(Some(ImportedArt { pages, failed }))
    }

    /// The pages that decoded.
    pub fn pages(&self) -> &[ArtPage] {
        &self.pages
    }

    /// How many entries were found but could not be decoded.
    pub fn failed(&self) -> usize {
        self.failed
    }

    /// Total sprites across every page.
    pub fn sprites(&self) -> usize {
        self.pages.iter().map(|page| page.sprites.len()).sum()
    }

    /// Pages that carry a usable image.
    pub fn textures(&self) -> usize {
        self.pages.iter().filter(|page| page.sheet.is_some()).count()
    }

    /// Draws sprite `sprite` of page `page`. False when either index is out of range.
    pub fn draw(
        &self,
        page: usize,
        sprite: usize,
        canvas: &mut Canvas,
        target: (f32, f32),
        scale: (f32, f32),
        alpha: f32,
    ) -> bool {
        match self.pages.get(page) {
            Some(found) => found.draw(sprite, canvas, target, scale, alpha),
            None => false,
        }
    }

    /// A one-line summary for the engine log.
    pub fn describe(&self) -> String {
        format!(
            "{} animation page(s), {} sprite(s), {} with a texture{}",
            self.pages.len(),
            self.sprites(),
            self.textures(),
            if self.failed == 0 {
                String::new()
            } else {
                format!(", {} entry/entries refused", self.failed)
            }
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;
    use tha_data::fixtures::{anm_entry, fixtures_archive};
    use tha_data::manifest::Game;

    fn scratch(name: &str) -> PathBuf {
        let directory = std::env::temp_dir().join(format!("tha-art-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&directory);
        std::fs::create_dir_all(&directory).unwrap();
        directory
    }

    /// A TH19 archive holding one animation entry with a 2x1 BGRA page: red, then blue.
    fn archive_with_one_entry(directory: &Path) {
        let page: Vec<u8> = vec![0, 0, 255, 255, 255, 0, 0, 255];
        let anm = anm_entry(
            true,
            (1, 2, 1, page),
            &[(0, 0.0, 0.0, 2.0, 1.0)],
            &["idle"],
        );
        let archive = fixtures_archive::th19(&[("player.anm", &anm)]);
        std::fs::write(directory.join("th19.dat"), archive).unwrap();
    }

    #[test]
    fn the_players_own_sprites_are_loaded_and_drawn() {
        let directory = scratch("draw");
        archive_with_one_entry(&directory);
        let art = ImportedArt::open(Game::Th19, &directory)
            .unwrap()
            .expect("the archive is there");
        assert_eq!(art.pages().len(), 1, "one entry, one page");
        assert_eq!(art.sprites(), 1);
        assert_eq!(art.textures(), 1);
        assert_eq!(art.failed(), 0);

        let mut canvas = Canvas::new(4, 2);
        assert!(art.draw(0, 0, &mut canvas, (0.0, 0.0), (1.0, 1.0), 1.0));
        assert_eq!(canvas.pixel(0, 0) & 0xff, 255, "red texel came from the file");
        assert_eq!((canvas.pixel(1, 0) >> 16) & 0xff, 255, "blue texel came from the file");
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn an_entry_that_does_not_decode_is_counted_and_the_rest_still_load() {
        let directory = scratch("partial");
        let page: Vec<u8> = vec![0, 255, 0, 255];
        let good = anm_entry(true, (1, 1, 1, page), &[(0, 0.0, 0.0, 1.0, 1.0)], &["ok"]);
        let archive = fixtures_archive::th19(&[
            ("good.anm", &good),
            ("broken.anm", b"not an anm file at all"),
        ]);
        std::fs::write(directory.join("th19.dat"), archive).unwrap();
        let art = ImportedArt::open(Game::Th19, &directory).unwrap().unwrap();
        assert_eq!(art.pages().len(), 1, "the good entry loaded");
        assert_eq!(art.failed(), 1, "the broken one is counted, not hidden");
        assert!(art.describe().contains("refused"));
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn an_archive_with_no_anm_entries_loads_nothing_and_says_so() {
        let directory = scratch("empty");
        let archive = fixtures_archive::th19(&[("readme.txt", b"nothing to draw")]);
        std::fs::write(directory.join("th19.dat"), archive).unwrap();
        let art = ImportedArt::open(Game::Th19, &directory).unwrap().unwrap();
        assert_eq!(art.pages().len(), 0);
        assert_eq!(art.sprites(), 0);
        let mut canvas = Canvas::new(2, 2);
        assert!(!art.draw(0, 0, &mut canvas, (0.0, 0.0), (1.0, 1.0), 1.0));
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn a_missing_archive_reports_none_instead_of_failing() {
        let directory = scratch("absent");
        assert!(ImportedArt::open(Game::Th20, &directory).unwrap().is_none());
        assert!(Anm::parse(b"").is_err(), "and an empty file is still refused by the reader");
        let _ = std::fs::remove_dir_all(directory);
    }
}
