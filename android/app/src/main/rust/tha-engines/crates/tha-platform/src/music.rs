//! The player's own soundtrack, wired into the mixer.
//!
//! `tha-data` decodes a title's music (raw PCM indexed by `thbgm.fmt` for TH19/TH20, RIFF
//! WAVs inside `th075bgm.dat` for TH07.5); `tha-core` mixes 16-bit stereo frames. This
//! module is the join: it remembers *where* the soundtrack came from, so an engine can
//! restart it at a scene change without holding a decoded copy of every track, and it
//! never invents audio when the player has not imported the music — the engines run
//! silently and say so.

use std::path::{Path, PathBuf};

use tha_core::audio::{ImportedMusic, Mixer};
use tha_data::manifest::Game;
use tha_data::soundtrack;

/// One track of a title's soundtrack, reopened on demand.
#[derive(Clone, Debug)]
pub struct ImportedSoundtrack {
    game: Game,
    /// The game's own directory (`<filesDir>/games/<id>`), not the files directory.
    directory: PathBuf,
    index: usize,
    name: String,
}

impl ImportedSoundtrack {
    /// Opens track `index` of `game`'s soundtrack.
    ///
    /// `Ok(None)` means the player has not imported the music. That is a supported state:
    /// the launcher's import rules ask for the game archive, not the soundtrack.
    pub fn open(game: Game, directory: &Path, index: usize) -> tha_data::Result<Option<Self>> {
        match soundtrack::open_track(game, directory, index)? {
            Some(track) => Ok(Some(ImportedSoundtrack {
                game,
                directory: directory.to_path_buf(),
                index,
                name: track.name().to_string(),
            })),
            None => Ok(None),
        }
    }

    /// The name the game's files use, e.g. `th20_01` or `BGM01.WAV`.
    pub fn name(&self) -> &str {
        &self.name
    }

    /// The directory the track is read from.
    pub fn directory(&self) -> &Path {
        &self.directory
    }

    /// Reopens the track and hands it to the mixer as the music source.
    ///
    /// Returns false when the file could not be read this time — the engine keeps running
    /// without music rather than failing a launch over a soundtrack.
    pub fn restart(&self, mixer: &mut Mixer) -> bool {
        let track = match soundtrack::open_track(self.game, &self.directory, self.index) {
            Ok(Some(track)) => track,
            Ok(None) | Err(_) => return false,
        };
        let mut track = track;
        let rate = track.sample_rate();
        mixer.play_music_source(ImportedMusic::new(
            rate,
            Box::new(move |out: &mut [i16]| track.fill(out)),
        ));
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const RECORD_LEN: usize = 52;

    /// One `thbgm.fmt` record: name, offset, intro bytes, looped bytes, `WAVEFORMATEX`.
    fn record(name: &str, offset: u32, intro: u32, looped: u32, channels: u16, rate: u32) -> Vec<u8> {
        let mut out = vec![0u8; RECORD_LEN];
        let bytes = name.as_bytes();
        out[..bytes.len()].copy_from_slice(bytes);
        out[16..20].copy_from_slice(&offset.to_le_bytes());
        out[20..24].copy_from_slice(&looped.to_le_bytes());
        out[24..28].copy_from_slice(&intro.to_le_bytes());
        out[28..32].copy_from_slice(&looped.to_le_bytes());
        out[32..34].copy_from_slice(&1u16.to_le_bytes());
        out[34..36].copy_from_slice(&channels.to_le_bytes());
        out[36..40].copy_from_slice(&rate.to_le_bytes());
        let frame = channels * 2;
        out[40..44].copy_from_slice(&(rate * u32::from(frame)).to_le_bytes());
        out[44..46].copy_from_slice(&frame.to_le_bytes());
        out[46..48].copy_from_slice(&16u16.to_le_bytes());
        out
    }

    fn soundtrack_directory(name: &str) -> PathBuf {
        let directory =
            std::env::temp_dir().join(format!("tha-music-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&directory);
        std::fs::create_dir_all(&directory).unwrap();
        // Two stereo frames at 44.1 kHz, looping over both, so a render has audio to play.
        let mut dat = Vec::new();
        for sample in [1000i16, -1000, 2000, -2000] {
            dat.extend_from_slice(&sample.to_le_bytes());
        }
        std::fs::write(directory.join("thbgm.dat"), &dat).unwrap();
        let mut fmt = record("th20_01", 0, 0, dat.len() as u32, 2, 44_100);
        fmt.extend_from_slice(&[0u8; RECORD_LEN]);
        std::fs::write(directory.join("thbgm.fmt"), &fmt).unwrap();
        directory
    }

    #[test]
    fn a_soundtrack_plays_the_players_own_samples() {
        let directory = soundtrack_directory("plays");
        let music = ImportedSoundtrack::open(Game::Th20, &directory, 0)
            .unwrap()
            .expect("the fixture imported its music");
        assert_eq!(music.name(), "th20_01");

        let mut mixer = Mixer::new();
        mixer.set_master_volume(1.0);
        mixer.set_music_volume(1.0);
        assert!(music.restart(&mut mixer));
        assert!(mixer.music_playing());
        assert!(mixer.music_is_imported(), "the source is the player's data");
        let mut out = Vec::new();
        mixer.render_interleaved(8, &mut out);
        assert!(
            out.chunks(2).any(|frame| frame[0] != 0),
            "the track produced no audio: {out:?}"
        );
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn music_that_was_not_imported_reports_none_instead_of_failing() {
        let directory = std::env::temp_dir()
            .join(format!("tha-music-absent-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&directory);
        std::fs::create_dir_all(&directory).unwrap();
        let opened = ImportedSoundtrack::open(Game::Th20, &directory, 0);
        assert!(opened.unwrap().is_none());
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn restarting_after_the_file_was_removed_fails_without_panicking() {
        let directory = soundtrack_directory("removed");
        let music = ImportedSoundtrack::open(Game::Th20, &directory, 0)
            .unwrap()
            .unwrap();
        std::fs::remove_file(directory.join("thbgm.dat")).unwrap();
        let mut mixer = Mixer::new();
        assert!(!music.restart(&mut mixer));
        assert!(!mixer.music_playing());
        let _ = std::fs::remove_dir_all(directory);
    }
}
