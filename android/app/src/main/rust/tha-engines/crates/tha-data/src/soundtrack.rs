//! The player's own music, opened from an imported title.
//!
//! Each title keeps its soundtrack in its own format, and this module is where that
//! difference lives:
//!
//! * **TH19 / TH20** — `thbgm.dat` holds every track as raw PCM; `thbgm.fmt` indexes them
//!   with a 52-byte record per track (name, byte offset, preload/intro/loop lengths and a
//!   `WAVEFORMATEX`). [`crate::bgm::Bgm`] parses the table; a track is read by seeking to
//!   its offset, so a 400 MB `thbgm.dat` costs one track's bytes in memory, not the file.
//! * **TH07.5** — `th075bgm.dat` is a v75 archive of complete RIFF WAVs, each carrying its
//!   loop in a `smpl` chunk. The archive is indexed and one entry is decoded.
//!
//! Music is **optional**: the launcher's import rules require the game archive, not the
//! soundtrack, so [`open`] answers `Ok(None)` when the player has not imported the music.
//! The engines then run silently and say so in the log. What must never happen is the
//! other thing: a generated substitute standing in for the soundtrack the player owns.

use std::path::Path;

use crate::archive::Archive;
use crate::bgm::{Bgm, Player};
use crate::manifest::Game;
use crate::wav::{self, Wav, WavInfo};
use crate::{DataError, Result};

/// One playable track of a title's soundtrack.
#[derive(Debug)]
pub struct Soundtrack {
    name: String,
    source: Source,
}

#[derive(Debug)]
enum Source {
    /// `thbgm.dat` + `thbgm.fmt`: intro once, then the looped section, forever.
    Indexed(Player),
    /// A `th075bgm.dat` entry: a complete WAV, looping over its `smpl` range when it has one.
    Wave {
        bytes: Vec<u8>,
        info: WavInfo,
        /// Next sample frame to emit.
        position: usize,
    },
}

impl Soundtrack {
    /// The name the game's own files give this track (`th19_08`, `BGM01.WAV`).
    pub fn name(&self) -> &str {
        &self.name
    }

    /// Sample rate of the track, in Hz.
    pub fn sample_rate(&self) -> u32 {
        match &self.source {
            Source::Indexed(player) => player.track().format.sample_rate,
            Source::Wave { info, .. } => info.format.sample_rate,
        }
    }

    /// Channels: 1 or 2.
    pub fn channels(&self) -> u16 {
        match &self.source {
            Source::Indexed(player) => player.track().format.channels,
            Source::Wave { info, .. } => info.format.channels,
        }
    }

    /// Seconds played before the loop starts, or 0 when the track does not loop.
    pub fn intro_seconds(&self) -> f32 {
        let rate = self.sample_rate().max(1) as f32;
        match &self.source {
            Source::Indexed(player) => player.loop_frame() as f32 / rate,
            Source::Wave { info, .. } => match info.loop_point {
                Some(loop_point) => loop_point.start as f32 / rate,
                None => 0.0,
            },
        }
    }

    /// Seconds of the looped section, or of the whole track when it does not loop.
    pub fn loop_seconds(&self) -> f32 {
        let rate = self.sample_rate().max(1) as f32;
        match &self.source {
            Source::Indexed(player) => (player.loop_end() - player.loop_frame()) as f32 / rate,
            Source::Wave { info, .. } => match info.loop_point {
                Some(loop_point) => {
                    (loop_point.end.saturating_sub(loop_point.start)) as f32 / rate
                }
                None => info.frames as f32 / rate,
            },
        }
    }

    /// Total sample frames the track holds.
    pub fn frames(&self) -> usize {
        match &self.source {
            Source::Indexed(player) => player.loop_end(),
            Source::Wave { info, .. } => info.frames,
        }
    }

    /// True when the track restarts instead of ending.
    pub fn loops(&self) -> bool {
        match &self.source {
            Source::Indexed(player) => player.loop_end() > player.loop_frame(),
            Source::Wave { info, .. } => info.loop_point.is_some(),
        }
    }

    /// Fill `out` with interleaved stereo frames.
    ///
    /// Returns the number of frames written. A track that has ended without a loop writes
    /// nothing, which is how the mixer learns to stop.
    pub fn read_stereo(&mut self, out: &mut [i16]) -> Result<usize> {
        let frames = out.len() / 2;
        if frames == 0 {
            return Ok(0);
        }
        match &mut self.source {
            Source::Indexed(player) => player.read_stereo(out),
            Source::Wave { bytes, info, position } => {
                let channels = usize::from(info.format.channels);
                // `bytes` is the whole RIFF file; the samples start at the `data` payload.
                let payload = info.data(bytes)?;
                let written = match info.loop_point {
                    Some(loop_point) => {
                        // Play the intro, then the loop, then the loop again forever.
                        let mut written = 0;
                        while written < frames {
                            let remaining_in_play_range = if *position < loop_point.start as usize {
                                loop_point.start as usize - *position
                            } else {
                                loop_point.end as usize - *position
                            };
                            let take = remaining_in_play_range.min(frames - written);
                            if take == 0 {
                                *position = loop_point.start as usize;
                                continue;
                            }
                            let mut scratch = vec![0i16; take * channels];
                            wav::read_frames_of(info, payload, *position, take, &mut scratch)?;
                            copy_stereo(&scratch, channels, &mut out[written * 2..]);
                            *position += take;
                            written += take;
                            if *position >= loop_point.end as usize {
                                *position = loop_point.start as usize;
                            }
                        }
                        written
                    }
                    None => {
                        if *position >= info.frames {
                            return Ok(0);
                        }
                        let take = (info.frames - *position).min(frames);
                        let mut scratch = vec![0i16; take * channels];
                        wav::read_frames_of(info, payload, *position, take, &mut scratch)?;
                        copy_stereo(&scratch, channels, &mut out[..take * 2]);
                        *position += take;
                        take
                    }
                };
                Ok(written)
            }
        }
    }

    /// Fill `out` with interleaved stereo frames, reporting `0` once the track has ended.
    ///
    /// This is the shape the mixer's source wants: a music glitch is silence, never a
    /// stopped game, so a read error ends the track instead of propagating during audio
    /// rendering.
    pub fn fill(&mut self, out: &mut [i16]) -> usize {
        match self.read_stereo(out) {
            Ok(written) => written,
            Err(_) => 0,
        }
    }

    /// A one-line description for the engine log.
    pub fn describe(&self) -> String {
        format!(
            "{} ({} Hz, {} channel{}, {:.1} s intro, {:.1} s loop)",
            self.name,
            self.sample_rate(),
            self.channels(),
            if self.channels() == 1 { "" } else { "s" },
            self.intro_seconds(),
            self.loop_seconds()
        )
    }
}

/// Copy interleaved 16-bit frames of `channels` channels into stereo.
fn copy_stereo(source: &[i16], channels: usize, out: &mut [i16]) {
    for (frame, target) in out.chunks_exact_mut(2).enumerate() {
        let left = source.get(frame * channels).copied().unwrap_or(0);
        let right = if channels == 2 {
            source.get(frame * channels + 1).copied().unwrap_or(left)
        } else {
            left
        };
        target[0] = left;
        target[1] = right;
    }
}

/// The bytes of a title's `thbgm.fmt`: the loose file, or the copy inside the title's
/// archive.
///
/// The PC releases ship the index both ways. A TH20 import read here carried
/// `thbgm.dat` (429 MiB) and no loose `thbgm.fmt`, while `th20.dat` held a
/// `thbgm.fmt` entry — so insisting on the loose file reported a soundtrack as absent
/// when the index was in the archive the launcher had just verified.
///
/// `Ok(None)` means the index is neither loose nor in the archive: the music was not
/// imported, which is a supported state.
pub fn index_bytes(game: Game, directory: &Path) -> Result<Option<Vec<u8>>> {
    let loose = directory.join("thbgm.fmt");
    if loose.is_file() {
        return std::fs::read(&loose).map(Some).map_err(|error| {
            DataError::Io(format!("cannot read {}: {error}", loose.display()))
        });
    }
    // TH07.5's soundtrack is a WAV archive with no index file at all.
    if !game.music().contains(&"thbgm.fmt") {
        return Ok(None);
    }
    let archive_path = directory.join(game.archive_name());
    if !archive_path.is_file() {
        return Ok(None);
    }
    let mut archive = Archive::open(&archive_path)?;
    let Some(entry) = archive.entry("thbgm.fmt") else {
        return Ok(None);
    };
    let index = entry.index;
    Ok(Some(archive.read_entry(index)?))
}

/// The names of the tracks `game`'s imported soundtrack provides, in play order.
///
/// This reads the index only. `Ok(None)` when the music was not imported at all.
pub fn tracks(game: Game, directory: &Path) -> Result<Option<Vec<String>>> {
    match game {
        Game::Th075 => {
            let path = directory.join("th075bgm.dat");
            if !path.is_file() {
                return Ok(None);
            }
            let archive = Archive::open(&path)?;
            Ok(Some(wav_entries(&archive)))
        }
        Game::Th19 | Game::Th20 => {
            let dat = directory.join("thbgm.dat");
            if !dat.is_file() {
                return Ok(None);
            }
            let Some(index) = index_bytes(game, directory)? else {
                return Ok(None);
            };
            let bgm = Bgm::open_indexed(&dat, &index)?;
            Ok(Some(
                bgm.fmt()
                    .tracks
                    .iter()
                    .map(|track| track.name.clone())
                    .collect(),
            ))
        }
    }
}

/// Open the first track of `game`'s soundtrack from its imported directory.
///
/// `Ok(None)` means the player has not imported the music; that is a supported state.
pub fn open(game: Game, directory: &Path) -> Result<Option<Soundtrack>> {
    open_track(game, directory, 0)
}

/// Open one track by index, counting the order [`tracks`] returns.
pub fn open_track(game: Game, directory: &Path, index: usize) -> Result<Option<Soundtrack>> {
    match game {
        Game::Th075 => {
            let path = directory.join("th075bgm.dat");
            if !path.is_file() {
                return Ok(None);
            }
            let mut archive = Archive::open(&path)?;
            let names = wav_entries(&archive);
            let name = match names.get(index) {
                Some(name) => name.clone(),
                None => {
                    return Err(DataError::corrupt(format!(
                        "th075bgm.dat has no track {index} (it holds {})",
                        names.len()
                    )))
                }
            };
            let entry = archive
                .entry(&name)
                .ok_or_else(|| DataError::corrupt(format!("{name} vanished from the index")))?;
            let bytes = archive.read_entry(entry.index)?;
            let parsed = Wav::parse(&bytes)?;
            let info = parsed.info();
            Ok(Some(Soundtrack {
                name,
                source: Source::Wave { bytes, info, position: 0 },
            }))
        }
        Game::Th19 | Game::Th20 => {
            let dat = directory.join("thbgm.dat");
            if !dat.is_file() {
                return Ok(None);
            }
            let Some(table) = index_bytes(game, directory)? else {
                return Ok(None);
            };
            let mut bgm = Bgm::open_indexed(&dat, &table)?;
            let name = bgm
                .fmt()
                .track(index)
                .map(|track| track.name.clone())
                .ok_or_else(|| {
                    DataError::corrupt(format!(
                        "thbgm.fmt has no track {index} (it holds {})",
                        bgm.fmt().tracks.len()
                    ))
                })?;
            let player = bgm.load(index)?;
            Ok(Some(Soundtrack { name, source: Source::Indexed(player) }))
        }
    }
}

/// Open a track by the name the game's files use.
pub fn open_named(game: Game, directory: &Path, name: &str) -> Result<Option<Soundtrack>> {
    let index = match tracks(game, directory)? {
        Some(names) => names
            .iter()
            .position(|candidate| candidate.eq_ignore_ascii_case(name)),
        None => return Ok(None),
    };
    match index {
        Some(index) => open_track(game, directory, index),
        None => Err(DataError::corrupt(format!(
            "{} has no track named {name}",
            game.id()
        ))),
    }
}

/// The `.WAV` entries of a TH07.5 soundtrack archive, in the order the game plays them.
fn wav_entries(archive: &Archive) -> Vec<String> {
    let mut names: Vec<String> = archive
        .entries()
        .iter()
        .filter(|entry| entry.extension().eq_ignore_ascii_case("wav"))
        .map(|entry| entry.name.clone())
        .collect();
    names.sort();
    names
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::archive::tests_fixtures::{th075_archive, th19_archive, write_file};
    use crate::bgm::tests::pair;
    use std::path::PathBuf;

    fn scratch(name: &str) -> PathBuf {
        let directory = std::env::temp_dir()
            .join(format!("tha-soundtrack-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&directory);
        std::fs::create_dir_all(&directory).unwrap();
        directory
    }

    fn th075_soundtrack(name: &str, wav: &[u8], extra: &[(&str, &[u8])]) -> (PathBuf, Soundtrack) {
        let directory = scratch(name);
        let mut entries: Vec<(&str, &[u8])> = vec![("TH075\\BGM\\BGM01.WAV", wav)];
        entries.extend_from_slice(extra);
        write_file(&directory.join("th075bgm.dat"), &th075_archive(&entries));
        let track = open(Game::Th075, &directory).unwrap().expect("music is there");
        (directory, track)
    }

    #[test]
    fn a_th075_track_is_read_from_the_wav_archive_and_loops_on_its_smpl_range() {
        // Four frames, looping from frame 1 to frame 4: the intro frame plays once, then
        // frames 1..4 repeat. Getting the seam wrong is audible as a click every loop.
        let samples: Vec<i16> = (1..=8).map(|value| value * 100).collect();
        let wav = wav::tests::build(2, 44_100, 16, &samples, Some((1, 4)));
        let (directory, mut track) = th075_soundtrack("loop", &wav, &[]);
        assert_eq!(track.sample_rate(), 44_100);
        assert_eq!(track.channels(), 2);
        assert_eq!(track.frames(), 4);
        assert!(track.loops());

        let mut out = vec![0i16; 16];
        let written = track.read_stereo(&mut out).unwrap();
        assert_eq!(written, 8);
        // Frames 0,1,2,3 then wrap to 1,2,3,1 for eight frames.
        let left: Vec<i16> = out.chunks(2).map(|frame| frame[0]).collect();
        assert_eq!(left, vec![100, 300, 500, 700, 300, 500, 700, 300]);
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn a_th075_track_without_a_loop_ends_instead_of_repeating() {
        let samples: Vec<i16> = (1..=8).map(|value| value * 100).collect();
        let wav = wav::tests::build(2, 44_100, 16, &samples, None);
        let (directory, mut track) = th075_soundtrack("once", &wav, &[]);
        assert!(!track.loops());
        let mut out = vec![0i16; 8];
        assert_eq!(track.read_stereo(&mut out).unwrap(), 4);
        assert_eq!(track.read_stereo(&mut out).unwrap(), 0, "an ended track reports 0");
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn a_mono_th075_track_is_widened_to_stereo() {
        let samples: Vec<i16> = vec![1000, 2000, -1000, -2000];
        let wav = wav::tests::build(1, 44_100, 16, &samples, None);
        let (directory, mut track) = th075_soundtrack("mono", &wav, &[]);
        let mut out = vec![0i16; 4];
        track.read_stereo(&mut out).unwrap();
        assert_eq!(out, vec![1000, 1000, 2000, 2000]);
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn th19_music_is_read_from_thbgm_and_thbgm_fmt() {
        let directory = scratch("th19");
        let (dat, fmt) = pair();
        write_file(&directory.join("thbgm.dat"), &dat);
        write_file(&directory.join("thbgm.fmt"), &fmt);

        let names = tracks(Game::Th19, &directory).unwrap().unwrap();
        assert_eq!(names, vec!["th19_01".to_string(), "th19_02".to_string()]);

        let mut track = open(Game::Th19, &directory).unwrap().unwrap();
        assert_eq!(track.name(), "th19_01");
        assert_eq!(track.channels(), 2);
        assert_eq!(track.sample_rate(), 1000);
        // Track 0 in the fixture: two intro frames (1,2 / 3,4) then two looped (5,6 / 7,8).
        let mut out = vec![0i16; 8];
        assert_eq!(track.read_stereo(&mut out).unwrap(), 4);
        assert_eq!(out, vec![1, 2, 3, 4, 5, 6, 7, 8]);
        let mut out = vec![0i16; 4];
        assert_eq!(track.read_stereo(&mut out).unwrap(), 2);
        assert_eq!(out, vec![5, 6, 7, 8], "past the intro it loops");
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn an_index_inside_the_archive_opens_the_music_too() {
        // The releases ship thbgm.fmt both loose and inside <title>.dat. The TH20 import
        // that produced the inspection document carried only the archive copy, with a
        // 429 MiB thbgm.dat beside it; insisting on the loose file reported the music
        // absent and played nothing.
        let directory = scratch("index-in-archive");
        let (dat, fmt) = pair();
        write_file(&directory.join("thbgm.dat"), &dat);
        write_file(
            &directory.join("th20.dat"),
            &th19_archive(&[("thbgm.fmt", &fmt), ("th20_00.anm", b"not read here")]),
        );

        let names = tracks(Game::Th20, &directory).unwrap().unwrap();
        assert_eq!(names, vec!["th19_01".to_string(), "th19_02".to_string()]);

        let mut track = open(Game::Th20, &directory).unwrap().unwrap();
        assert_eq!(track.name(), "th19_01");
        let mut out = vec![0i16; 8];
        assert_eq!(track.read_stereo(&mut out).unwrap(), 4);
        assert_eq!(out, vec![1, 2, 3, 4, 5, 6, 7, 8], "the archive index plays the same audio");
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn a_track_can_be_opened_by_the_name_in_the_games_files() {
        let directory = scratch("named");
        let (dat, fmt) = pair();
        write_file(&directory.join("thbgm.dat"), &dat);
        write_file(&directory.join("thbgm.fmt"), &fmt);
        let track = open_named(Game::Th20, &directory, "TH19_02").unwrap().unwrap();
        assert_eq!(track.name(), "th19_02");
        assert_eq!(track.channels(), 1, "the fixture's second track is mono");
        let missing = open_named(Game::Th20, &directory, "th20_99");
        assert!(missing.is_err(), "a name the table does not hold is an error");
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn music_that_was_not_imported_is_not_an_error() {
        let directory = scratch("absent");
        assert!(open(Game::Th075, &directory).unwrap().is_none());
        assert!(open(Game::Th19, &directory).unwrap().is_none());
        assert!(open(Game::Th20, &directory).unwrap().is_none());
        assert!(tracks(Game::Th19, &directory).unwrap().is_none());
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn a_th075_archive_whose_first_wav_is_broken_is_reported_with_its_name() {
        let directory = scratch("broken");
        let broken = b"not a riff file";
        write_file(
            &directory.join("th075bgm.dat"),
            &th075_archive(&[("TH075\\BGM\\BGM01.WAV", broken)]),
        );
        let error = open(Game::Th075, &directory).unwrap_err().to_string();
        assert!(error.contains("RIFF") || error.contains("BGM01"), "{error}");
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn the_description_names_the_track_and_its_loop() {
        let samples: Vec<i16> = vec![0; 4 * 44_100 / 4];
        let wav = wav::tests::build(2, 44_100, 16, &samples, Some((0, 4 * 44_100 / 4)));
        let (directory, track) = th075_soundtrack("describe", &wav, &[]);
        let text = track.describe();
        assert!(text.contains("BGM01.WAV"), "{text}");
        assert!(text.contains("44100 Hz"), "{text}");
        assert!(text.contains("2 channels"), "{text}");
        let _ = std::fs::remove_dir_all(directory);
    }
}
