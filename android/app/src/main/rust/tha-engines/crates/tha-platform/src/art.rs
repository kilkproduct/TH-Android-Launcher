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

/// How much decoded RGBA one import may keep, across every page.
///
/// TH19's archive carries 125 animation files and TH20's 74, and a page is a full-size
/// RGBA sheet — `pl00.anm` in TH20 is a 1.8 MB entry that decodes to whole screens. Loading
/// every one of them eagerly is hundreds of megabytes on a device that has already given
/// the game its heap, which is a launch that dies in the art loader rather than a launch
/// that draws the player from the file. The budget bounds what is *kept*: pages decode in
/// archive order, and the ones that do not fit are counted and said out loud.
pub const ART_BYTE_BUDGET: usize = 96 << 20;

/// Every animation entry the title's archive provides.
#[derive(Debug)]
pub struct ImportedArt {
    pages: Vec<ArtPage>,
    /// Pages that were decoded but left out to stay inside [`ART_BYTE_BUDGET`].
    skipped: usize,
    /// Entries that were found but could not be decoded.
    failed: usize,
    /// The first refusal, in the reader's own words.
    ///
    /// A count alone is what made the ANM defect invisible: "74 entries refused" says
    /// nothing about whether the header, the sprite table or the image page was wrong, and
    /// the answer decided the fix. The log line carries the first one, so the next device
    /// report explains itself.
    first_failure: Option<String>,
}

impl ImportedArt {
    /// Loads the title's animation entries from its imported directory.
    ///
    /// `Ok(None)` when the game archive is not there: art is loaded after the data gate, so
    /// this is a "nothing to load" answer, not an error.
    pub fn open(game: Game, directory: &Path) -> tha_data::Result<Option<Self>> {
        Self::open_with_budget(game, directory, ART_BYTE_BUDGET)
    }

    /// As [`ImportedArt::open`], with an explicit page budget — for the tests, and for a
    /// host that knows how much memory this launch can afford.
    pub fn open_with_budget(
        game: Game,
        directory: &Path,
        budget: usize,
    ) -> tha_data::Result<Option<Self>> {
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
        let mut kept_bytes = 0usize;
        let mut skipped = 0;
        let mut failed = 0;
        let mut first_failure: Option<String> = None;
        for name in names {
            if kept_bytes >= budget {
                // The budget is spent. Reading the rest would decode pages only to throw
                // them away, and a title with 125 animation files pays that at every
                // launch, so they are counted without being read.
                skipped += 1;
                continue;
            }
            let Some(entry) = archive.entry(&name) else {
                continue;
            };
            let bytes = match archive.read_entry(entry.index) {
                Ok(bytes) => bytes,
                Err(error) => {
                    failed += 1;
                    first_failure.get_or_insert_with(|| format!("{name}: {error}"));
                    continue;
                }
            };
            let parsed = match Anm::parse(&bytes) {
                Ok(parsed) => parsed,
                Err(error) => {
                    failed += 1;
                    first_failure.get_or_insert_with(|| format!("{name}: {error}"));
                    continue;
                }
            };
            for entry in parsed.entries {
                let sheet = match entry.texture {
                    Some(image) if kept_bytes + image.rgba.len() > budget => {
                        // Decoded, but keeping it would spend memory this launch does not
                        // have. Counted, so the log says the archive held more than was
                        // drawn instead of implying the pages were not there.
                        skipped += 1;
                        continue;
                    }
                    Some(image) => {
                        kept_bytes += image.rgba.len();
                        Some(SpriteSheet {
                            width: image.width,
                            height: image.height,
                            rgba: image.rgba,
                        })
                    }
                    None => None,
                };
                pages.push(ArtPage {
                    name: name.clone(),
                    sheet,
                    sprites: entry.sprites,
                });
            }
        }
        Ok(Some(ImportedArt {
            pages,
            skipped,
            failed,
            first_failure,
        }))
    }

    /// The pages that decoded.
    pub fn pages(&self) -> &[ArtPage] {
        &self.pages
    }

    /// How many entries were found but could not be decoded.
    pub fn failed(&self) -> usize {
        self.failed
    }

    /// How many pages decoded but were left out to stay inside the byte budget.
    pub fn skipped(&self) -> usize {
        self.skipped
    }

    /// The first refusal, in the reader's words: the name, then what was wrong with it.
    pub fn first_failure(&self) -> Option<&str> {
        self.first_failure.as_deref()
    }

    /// Total sprites across every page.
    pub fn sprites(&self) -> usize {
        self.pages.iter().map(|page| page.sprites.len()).sum()
    }

    /// Builds an art set from pages that were decoded elsewhere.
    ///
    /// The engines only ever get their pages from [`ImportedArt::open`]; this exists so the
    /// drawing path can be tested without an archive on disk.
    pub fn from_pages(pages: Vec<ArtPage>) -> ImportedArt {
        ImportedArt {
            pages,
            skipped: 0,
            failed: 0,
            first_failure: None,
        }
    }

    /// The first page whose entry name contains `needle` (case-insensitive) and that has a
    /// texture and at least one sprite.
    ///
    /// The game picks its sprites through an ANM script this engine does not run, so the
    /// choice here is by name: a page called something like `player_reimu.anm` is the
    /// player's. A miss is answered honestly with `None`, and the caller draws its own
    /// shapes instead.
    pub fn page_matching(&self, needle: &str) -> Option<usize> {
        self.page_matching_any(&[needle])
    }

    /// The first page matching any of `needles`, trying them in the order given.
    ///
    /// The titles do not name their pages after the character. TH19 and TH20 call Reimu's
    /// page `pl00.anm` and Marisa's `pl01.anm` — the archive listing says so, entry by
    /// entry — so a search for "reimu" found nothing, and the engine drew its own marker
    /// over a page it had already decoded without complaint. A caller now passes the
    /// archive's own stems first and the character's name second, and the log records which
    /// entry answered so the next report can check the choice.
    pub fn page_matching_any(&self, needles: &[&str]) -> Option<usize> {
        needles.iter().find_map(|needle| {
            let needle = needle.to_ascii_lowercase();
            self.pages.iter().position(|page| {
                page.sheet.is_some()
                    && !page.sprites.is_empty()
                    && page.name.to_ascii_lowercase().contains(&needle)
            })
        })
    }

    /// The archive entry name behind a page index, for the log.
    pub fn page_name(&self, page: usize) -> Option<&str> {
        self.pages.get(page).map(|page| page.name.as_str())
    }

    /// The first sprite in a page that is roughly the size of a character, or `None`.
    ///
    /// Sprite 0 of a page is as likely to be a bullet or an effect as a character, so the
    /// search asks for something between 16 and 128 pixels on its longest side first and
    /// falls back to sprite 0.
    pub fn character_sprite(&self, page: usize) -> Option<usize> {
        let found = self.pages.get(page)?;
        let sized = found.sprites.iter().position(|sprite| {
            let longest = sprite.width.max(sprite.height);
            let shortest = sprite.width.min(sprite.height);
            longest >= 16.0 && longest <= 128.0 && shortest >= 8.0
        });
        sized.or(if found.sprites.is_empty() { None } else { Some(0) })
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
            "{} animation page(s), {} sprite(s), {} with a texture{}{}",
            self.pages.len(),
            self.sprites(),
            self.textures(),
            match self.skipped {
                0 => String::new(),
                count => format!(", {count} page(s) left out to stay inside the art budget"),
            },
            match (self.failed, self.first_failure()) {
                (0, _) => String::new(),
                (count, Some(reason)) => format!(", {count} entry/entries refused ({reason})"),
                (count, None) => format!(", {count} entry/entries refused"),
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
            1,
        );
        let archive = fixtures_archive::th19(&[("player.anm", &anm)]);
        std::fs::write(directory.join("th19.dat"), archive).unwrap();
    }

    #[test]
    fn an_entry_that_cannot_be_read_says_which_one_and_why() {
        // "74 entries refused" is not a diagnosis. The first refusal, with the entry's name
        // and the reader's own words, is what a device report needs to be actionable — and
        // it is what would have shown, without another round trip, that every TH19 and TH20
        // sheet was being read with the TH06 layout.
        let directory = scratch("refused");
        let not_a_sheet = vec![0xAAu8; 96];
        let archive = fixtures_archive::th19(&[("broken.anm", &not_a_sheet)]);
        std::fs::write(directory.join("th19.dat"), archive).unwrap();
        let art = ImportedArt::open(Game::Th19, &directory).unwrap().unwrap();
        assert_eq!(art.pages().len(), 0);
        assert_eq!(art.failed(), 1);
        let reason = art.first_failure().expect("the refusal is kept");
        assert!(reason.starts_with("broken.anm: "), "{reason}");
        assert!(art.describe().contains("broken.anm"), "{}", art.describe());
        let _ = std::fs::remove_dir_all(&directory);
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

    fn sprite_rect(x: f32, y: f32, width: f32, height: f32) -> SpriteRect {
        SpriteRect {
            id: 0,
            x,
            y,
            width,
            height,
        }
    }

    fn page_named(name: &str, width: u32, height: u32, sprites: Vec<SpriteRect>) -> ArtPage {
        let page: Vec<u8> = std::iter::repeat([0, 0, 255, 255])
            .take((width * height) as usize)
            .flatten()
            .collect();
        ArtPage {
            name: name.to_string(),
            sheet: Some(SpriteSheet {
                width,
                height,
                rgba: page,
            }),
            sprites,
        }
    }

    #[test]
    fn the_players_page_is_found_by_name_and_a_character_sprite_picked() {
        let art = ImportedArt::from_pages(vec![
            page_named("effect.anm", 2, 1, vec![sprite_rect(0.0, 0.0, 32.0, 32.0)]),
            page_named("player_reimu.anm", 8, 8, vec![
                sprite_rect(0.0, 0.0, 32.0, 32.0),
                sprite_rect(0.0, 0.0, 32.0, 32.0),
            ]),
        ]);
        let page = art.page_matching("reimu").expect("the page by name");
        assert_eq!(page, 1);
        assert_eq!(art.character_sprite(page), Some(0));
        assert_eq!(art.page_matching("marisa"), None, "a miss is a miss");
    }

    #[test]
    fn a_page_is_found_by_the_stem_the_title_actually_uses() {
        let art = ImportedArt::from_pages(vec![
            page_named("effect.anm", 2, 1, vec![sprite_rect(0.0, 0.0, 32.0, 32.0)]),
            page_named("pl01.anm", 8, 8, vec![sprite_rect(0.0, 0.0, 32.0, 48.0)]),
        ]);
        assert_eq!(art.page_matching_any(&["pl01", "marisa"]), Some(1));
        assert_eq!(art.page_name(1), Some("pl01.anm"));
        assert_eq!(
            art.page_matching_any(&["pl00"]),
            None,
            "another character's page is not borrowed"
        );
        assert_eq!(art.page_matching_any(&[]), None, "no stems, no page");
    }

    #[test]
    fn the_art_budget_bounds_what_a_launch_keeps() {
        // 125 animation entries is TH19's real count, and the pages behind them are not
        // small. What the budget must guarantee is that the loader stops keeping pages
        // instead of the process being killed for holding them.
        let directory = scratch("budget");
        let page: Vec<u8> = vec![0, 255, 0, 255];
        let entry = anm_entry(true, (1, 1, 1, page), &[(0, 0.0, 0.0, 1.0, 1.0)], 1);
        let archive = fixtures_archive::th19(&[("first.anm", &entry), ("second.anm", &entry)]);
        std::fs::write(directory.join("th19.dat"), archive).unwrap();
        let art = ImportedArt::open_with_budget(Game::Th19, &directory, 4)
            .unwrap()
            .unwrap();
        assert_eq!(art.pages().len(), 1, "the first page fits the budget");
        assert_eq!(art.skipped(), 1, "the second is counted, not silently dropped");
        assert!(art.describe().contains("budget"), "{}", art.describe());
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn a_page_without_a_texture_is_not_offered() {
        let art = ImportedArt::from_pages(vec![ArtPage {
            name: "player_reimu.anm".to_string(),
            sheet: None,
            sprites: vec![sprite_rect(0.0, 0.0, 32.0, 32.0)],
        }]);
        assert_eq!(art.page_matching("reimu"), None);
    }

    #[test]
    fn an_entry_that_does_not_decode_is_counted_and_the_rest_still_load() {
        let directory = scratch("partial");
        let page: Vec<u8> = vec![0, 255, 0, 255];
        let good = anm_entry(true, (1, 1, 1, page), &[(0, 0.0, 0.0, 1.0, 1.0)], 1);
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
