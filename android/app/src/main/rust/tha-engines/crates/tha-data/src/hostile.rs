//! Parsers against bytes they were not written for.
//!
//! The readers in this crate are handed whatever a player's installed copy contains: a
//! truncated download, a file from another title, a disk that lost a sector, an archive whose
//! records were written by a different build. Every one of those has to be a `Err(...)` the
//! launcher can report, because a panic in a Rust engine on Android is not an error message:
//! it is a process that dies before it can write one, and the player sees the launcher crash
//! back to the home screen with nothing recorded.
//!
//! These tests do not assert what the parsers say — a random buffer has no correct answer.
//! They assert that saying it cannot panic, and that a parse which succeeds never describes
//! something outside the bytes it was given. That second half matters as much as the first:
//! a reader that returns a sprite whose rectangle is at `x = NaN` or whose texture is a
//! million pixels in an eight-byte file has "succeeded" into a crash further down.

#[cfg(test)]
mod tests {
    use crate::anm::Anm;
    use crate::bgm::BgmFmt;
    use crate::jpeg;
    use crate::png;
    use crate::sht::Sht;

    /// A cheap deterministic generator: no dependency, and the same bytes on every machine, so a
    /// failure is reproducible from the test's own name.
    struct Noise(u64);

    impl Noise {
        fn next(&mut self) -> u64 {
            // xorshift64*, chosen because it is four lines and its period outlives this test.
            let mut x = self.0;
            x ^= x >> 12;
            x ^= x << 25;
            x ^= x >> 27;
            self.0 = x;
            x.wrapping_mul(0x2545_F491_4F6C_DD1D)
        }

        fn bytes(&mut self, length: usize) -> Vec<u8> {
            let mut out = Vec::with_capacity(length);
            while out.len() < length {
                out.extend_from_slice(&self.next().to_le_bytes());
            }
            out.truncate(length);
            out
        }
    }

    /// Every parser this crate hands a file to, in one place, so a new one is added once.
    ///
    /// When a parser accepts bytes, the result is held to the invariants an engine relies on.
    /// Returning `Ok` for a file that describes a sprite at infinity, a page bigger than its
    /// own data or a track that runs past its `thbgm.dat` is a worse failure than returning
    /// the wrong error: the engine trusts what the parser says and draws or indexes with it.
    fn parse_everything(bytes: &[u8]) {
        if let Ok(anm) = Anm::parse(bytes) {
            for entry in &anm.entries {
                for sprite in &entry.sprites {
                    assert!(
                        [sprite.x, sprite.y, sprite.width, sprite.height]
                            .iter()
                            .all(|value| value.is_finite()),
                        "a sprite rectangle is not finite"
                    );
                }
                for script in &entry.scripts {
                    for instruction in &script.instructions {
                        assert!(
                            instruction.args.len() * 4 < 65_536,
                            "an instruction holds more arguments than its length field can"
                        );
                    }
                }
                if let Some(page) = &entry.texture {
                    assert_eq!(
                        page.rgba.len(),
                        (page.width as usize) * (page.height as usize) * 4,
                        "a decoded page is not width * height * 4"
                    );
                }
            }
        }
        let data_length = bytes.len() as u64;
        for length in [data_length, 0] {
            if let Ok(fmt) = BgmFmt::parse(bytes, length) {
                for track in &fmt.tracks {
                    assert!(
                        track.offset + track.total_bytes() <= length,
                        "an accepted track runs past the thbgm.dat it says it fits"
                    );
                }
            }
        }
        if let Ok(sht) = Sht::parse(bytes) {
            for index in 0..sht.len() {
                if let Some(pattern) = sht.pattern(index) {
                    assert!(
                        pattern.len() < 65_536,
                        "an accepted pattern holds more rows than a file could"
                    );
                }
            }
        }
        let _ = png::header(bytes);
        let _ = png::decode(bytes);
        if let Ok(image) = jpeg::decode(bytes) {
            assert_eq!(
                image.rgba.len(),
                image.width as usize * image.height as usize * 4,
                "a decoded JPEG page is not width * height * 4"
            );
        }
    }

    #[test]
    fn random_bytes_are_refused_without_panicking() {
        let mut noise = Noise(0x5EED_1234_ABCD_0001);
        for round in 0..400 {
            let length = (noise.next() % 4_096) as usize;
            let bytes = noise.bytes(length);
            parse_everything(&bytes);
            // The same bytes with a header the readers look for, so the deeper paths run: a
            // random buffer is refused at the first field, which proves the least.
            let mut seeded = bytes.clone();
            if seeded.len() >= 16 {
                seeded[0..4].copy_from_slice(&8u32.to_le_bytes()); // ANM version 8
                seeded[16..20].copy_from_slice(&100u32.to_le_bytes()); // a name offset
                seeded[28..32].copy_from_slice(&32u32.to_le_bytes()); // a texture offset
                parse_everything(&seeded);
            }
            assert!(round < 400, "the generator is a loop, not a deadline");
        }
    }

    #[test]
    fn a_valid_file_cut_short_anywhere_is_refused_without_panicking() {
        // Truncation is the interesting case: the header is intact, so the reader gets past its
        // version check and into the tables, the records and the page, which is where a length
        // that is not checked turns into a panic.
        let fixtures = [
            crate::fixtures::anm_entry(
                true,
                (1, 2, 1, vec![0, 0, 255, 255, 255, 0, 0, 255]),
                &[(0, 0.0, 0.0, 1.0, 1.0), (1, 1.0, 0.0, 1.0, 1.0)],
                2,
            ),
            crate::fixtures::sht_table(&[
                vec![(4, 0, 30, 0.0, 6.0, 0)],
                vec![(0, 2, 12, 0.1, 8.0, 2)],
            ]),
            crate::fixtures::bgm_pair(&[("th19_01", 40, 4, 8)], b"Touhou Music File").1,
            // A real baseline JPEG, so the truncation test gets into the entropy decoder
            // rather than stopping at the signature.
            include_bytes!("../tests/data/jpeg/flat-16x16-444.jpg").to_vec(),
        ];
        for bytes in &fixtures {
            for length in 0..bytes.len() {
                parse_everything(&bytes[..length]);
            }
            parse_everything(bytes);
        }
    }

    #[test]
    fn every_single_byte_change_is_survived() {
        // A one-byte flip is what a bad sector or a half-written file looks like. Every position
        // of one small sheet, flipped to three values that tend to break lengths (0, 0xff and
        // the byte's own inverse), has to be a refusal or a parse — never a panic.
        let sheet = crate::fixtures::anm_entry(
            false,
            (5, 4, 4, vec![0u8; 32]),
            &[(0, 0.0, 0.0, 4.0, 4.0)],
            1,
        );
        let bytes = sheet;
        for position in 0..bytes.len() {
            for replacement in [0u8, 0xFF, bytes[position] ^ 0x80] {
                let mut copy = bytes.clone();
                copy[position] = replacement;
                parse_everything(&copy);
            }
        }
    }

    #[test]
    fn every_single_byte_change_of_a_jpeg_page_is_survived() {
        // A JPEG's tables and its entropy stream are both delicate: a flipped length, a
        // Huffman count that no longer adds up, a quantisation byte zero. None of them may
        // panic, and none may produce a page whose buffer disagrees with its own size.
        let page: &[u8] = include_bytes!("../tests/data/jpeg/flat-16x16-444.jpg");
        for position in 0..page.len() {
            for replacement in [0u8, 0xFF, page[position] ^ 0x80] {
                let mut copy = page.to_vec();
                copy[position] = replacement;
                parse_everything(&copy);
            }
        }
    }
}
