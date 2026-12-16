//! The contract between an engine and the Android host.
//!
//! Each engine owns a `Game` implementation. The host (`tha-platform`) drives it at a
//! fixed 60 Hz: poll input, call [`Game::step`], call [`Game::render`] into a
//! framebuffer, blit, and push the mixer's PCM to SDL's audio queue. Pausing, focus
//! loss and shutdown are separate calls so an engine can freeze its clock without
//! guessing from missing input.
//!
//! File layout mirrors the rest of the launcher:
//!
//! ```text
//! filesDir/games/thaXXX/    imported game data (read-only to the engine)
//! filesDir/saves/thaXXX/    config.ini, save files, engine.log, last_error.txt
//! ```
//!
//! The data directory is shared with the pinned engines for the same title on
//! purpose: a player imports one copy of their game folder, and the Rust engines read
//! the same archives to validate what was imported. They do not decode the original
//! stage scripts, and each engine's module docs say exactly what it does read.

use crate::audio::Mixer;
use crate::canvas::Canvas;
use crate::error::Result;
use crate::input::InputSet;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

/// Data and save roots for one engine.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct EnginePaths {
    pub data: PathBuf,
    pub save: PathBuf,
}

impl EnginePaths {
    /// Builds the conventional paths under the app's internal storage.
    pub fn from_internal_storage(root: impl AsRef<Path>, game_id: &str) -> EnginePaths {
        let root = root.as_ref();
        EnginePaths {
            data: root.join("games").join(game_id),
            save: root.join("saves").join(game_id),
        }
    }

    /// Creates the save directory if it is missing.
    pub fn ensure_save_dir(&self) -> Result<()> {
        fs::create_dir_all(&self.save).map_err(|error| {
            crate::error::EngineError::io(self.save.display().to_string(), error.to_string())
        })
    }

    /// Path of the engine's configuration file.
    pub fn config_file(&self) -> PathBuf {
        self.save.join("config.ini")
    }

    /// Path of the engine's save file.
    pub fn save_file(&self) -> PathBuf {
        self.save.join("save.bin")
    }

    /// Path of the engine's log file.
    pub fn log_file(&self) -> PathBuf {
        self.save.join("engine.log")
    }

    /// Path the launcher reads after a launch fails.
    pub fn error_file(&self) -> PathBuf {
        self.save.join("last_error.txt")
    }

    /// True when the imported data directory exists and is not empty.
    pub fn has_data(&self) -> bool {
        match fs::read_dir(&self.data) {
            Ok(mut entries) => entries.any(|entry| {
                entry
                    .map(|entry| entry.path().is_file())
                    .unwrap_or(false)
            }),
            Err(_) => false,
        }
    }

    /// Size in bytes of `file` inside the data directory, or 0 when absent.
    pub fn data_file_len(&self, file: &str) -> u64 {
        fs::metadata(self.data.join(file))
            .map(|meta| meta.len())
            .unwrap_or(0)
    }

    /// Writes `last_error.txt`, which the launcher shows when a title exits
    /// immediately. Bounded to keep the report readable.
    pub fn write_last_error(&self, headline: &str, detail: &str) {
        let _ = fs::create_dir_all(&self.save);
        let path = self.error_file();
        if let Ok(mut file) = fs::File::create(&path) {
            let mut text = String::new();
            text.push_str(&headline.chars().take(400).collect::<String>());
            text.push('\n');
            if !detail.is_empty() {
                text.push('\n');
                text.push_str(&detail.chars().take(4000).collect::<String>());
                text.push('\n');
            }
            let _ = file.write_all(text.as_bytes());
            let _ = file.flush();
        }
    }

    /// Removes a stale `last_error.txt` when a launch starts.
    pub fn clear_last_error(&self) {
        let _ = fs::remove_file(self.error_file());
    }
}

/// What the engine wants the host to do after a tick.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum StepResult {
    /// Keep running.
    Continue,
    /// The player asked to leave; the host tears down and exits `SDL_main`.
    Quit,
}

/// One engine, as the host sees it.
///
/// Implementors keep their own state machine; the host only knows about frames,
/// pixels, PCM and lifecycle.
pub trait Game {
    /// Advances the simulation by exactly one 60 Hz frame. Both players' input is
    /// passed in even for single-player engines, which read `inputs.p1`.
    fn step(&mut self, inputs: &InputSet) -> StepResult;

    /// Draws the current frame into `canvas`. The canvas is sized by the engine's
    /// constructor and the host presents it letterboxed to the display.
    fn render(&mut self, canvas: &mut Canvas);

    /// The mixer this engine renders sound into.
    fn audio(&mut self) -> &mut Mixer;

    /// The app went to the background or lost audio focus. Engines freeze their
    /// clock and stop accepting gameplay input; menus may still accept input.
    fn on_pause(&mut self) {}

    /// The app came back.
    fn on_resume(&mut self) {}

    /// Called once before the host exits. Engines persist settings and, when a run is
    /// in progress, checkpoint it.
    fn shutdown(&mut self) {}

    /// Size of the framebuffer the engine draws, in pixels.
    fn canvas_size(&self) -> (u32, u32);

    /// Key maps for player one and two. The host resolves raw codes through these
    /// every frame, so an options menu that rebinds a key takes effect immediately.
    fn key_maps(&self) -> (&crate::input::KeyMap, &crate::input::KeyMap);

    /// Configuration lines the engine ignored because they were out of range. The
    /// host logs them once at shutdown; returning `None` means "nothing to report".
    fn take_config_warnings(&mut self) -> Option<Vec<String>> {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn paths_follow_launcher_convention() {
        let paths = EnginePaths::from_internal_storage("/data/user/0/org.touhou.android/files", "tha075");
        assert_eq!(
            paths.data,
            Path::new("/data/user/0/org.touhou.android/files/games/tha075")
        );
        assert_eq!(
            paths.save,
            Path::new("/data/user/0/org.touhou.android/files/saves/tha075")
        );
        assert_eq!(paths.config_file(), paths.save.join("config.ini"));
        assert_eq!(paths.error_file(), paths.save.join("last_error.txt"));
    }

    #[test]
    fn error_file_is_bounded_and_readable() {
        let mut root = std::env::temp_dir();
        root.push(format!("tha-core-paths-{}", std::process::id()));
        let paths = EnginePaths::from_internal_storage(&root, "tha020");
        paths.ensure_save_dir().unwrap();
        let long = "x".repeat(10_000);
        paths.write_last_error("Could not start", &long);
        let text = fs::read_to_string(paths.error_file()).unwrap();
        assert!(text.starts_with("Could not start"));
        assert!(text.len() < 5000);
        paths.clear_last_error();
        assert!(!paths.error_file().exists());
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn missing_data_directory_is_reported() {
        let paths = EnginePaths::from_internal_storage("/nonexistent-tha-root", "tha075");
        assert!(!paths.has_data());
        assert_eq!(paths.data_file_len("th075.dat"), 0);
    }
}
