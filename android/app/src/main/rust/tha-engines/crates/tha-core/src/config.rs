//! Line-oriented configuration files.
//!
//! Format, one entry per line:
//!
//! ```text
//! # comment
//! key=value
//! ```
//!
//! Keys are matched exactly; unknown keys are kept so a newer build's settings
//! survive a round trip through an older one. Values are never interpreted until a
//! typed getter asks for them, and a getter that sees an unparsable value returns the
//! caller's default *and* records the key in [`Config::warnings`], so the engine can
//! log "I ignored your malformed setting" instead of silently clamping.
//!
//! Writing is atomic: the new text goes to `<path>.tmp`, is flushed, then renamed
//! over the old file. A crash mid-write therefore leaves the previous settings
//! intact, which matters because these files sit next to save data the player cannot
//! recover.

use crate::error::{EngineError, Result};
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

/// A parsed configuration file.
#[derive(Clone, Debug, Default)]
pub struct Config {
    path: Option<PathBuf>,
    entries: Vec<(String, String)>,
    warnings: Vec<String>,
}

impl Config {
    /// An empty configuration with no backing file.
    pub fn new() -> Config {
        Config {
            path: None,
            entries: Vec::new(),
            warnings: Vec::new(),
        }
    }

    /// Loads `path`, returning an empty configuration (not an error) when the file
    /// does not exist yet — first launch is not a failure.
    pub fn load(path: impl AsRef<Path>) -> Result<Config> {
        let path = path.as_ref();
        let mut config = Config {
            path: Some(path.to_path_buf()),
            entries: Vec::new(),
            warnings: Vec::new(),
        };
        let text = match fs::read_to_string(path) {
            Ok(text) => text,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(config),
            Err(error) => return Err(EngineError::io(path.display().to_string(), error.to_string())),
        };
        for line in text.lines() {
            let trimmed = line.trim();
            if trimmed.is_empty() || trimmed.starts_with('#') || trimmed.starts_with(';') {
                continue;
            }
            match trimmed.split_once('=') {
                Some((key, value)) => {
                    let key = key.trim().to_string();
                    if key.is_empty() {
                        config.warnings.push(format!("ignored a line without a key: {}", trimmed));
                        continue;
                    }
                    config.entries.push((key, value.trim().to_string()));
                }
                None => config
                    .warnings
                    .push(format!("ignored a line without '=': {}", trimmed)),
            }
        }
        Ok(config)
    }

    /// Points this configuration at `path` for later [`Config::save`] calls.
    pub fn set_path(&mut self, path: impl AsRef<Path>) {
        self.path = Some(path.as_ref().to_path_buf());
    }

    pub fn path(&self) -> Option<&Path> {
        self.path.as_deref()
    }

    /// Lines that could not be parsed at load time.
    pub fn warnings(&self) -> &[String] {
        &self.warnings
    }

    /// Raw value for `key`.
    pub fn get(&self, key: &str) -> Option<&str> {
        self.entries
            .iter()
            .find(|(entry_key, _)| entry_key == key)
            .map(|(_, value)| value.as_str())
    }

    pub fn contains(&self, key: &str) -> bool {
        self.get(key).is_some()
    }

    /// Replaces (or adds) `key`.
    pub fn set(&mut self, key: &str, value: impl Into<String>) {
        let value = value.into();
        if let Some(slot) = self.entries.iter_mut().find(|(entry_key, _)| entry_key == key) {
            slot.1 = value;
        } else {
            self.entries.push((key.to_string(), value));
        }
    }

    pub fn remove(&mut self, key: &str) {
        self.entries.retain(|(entry_key, _)| entry_key != key);
    }

    pub fn get_i32(&mut self, key: &str, default: i32) -> i32 {
        match self.get(key).and_then(|value| value.parse::<i32>().ok()) {
            Some(value) => value,
            None => {
                if self.contains(key) {
                    self.warnings.push(format!("{} is not a whole number; using {}", key, default));
                }
                default
            }
        }
    }

    pub fn get_f32(&mut self, key: &str, default: f32) -> f32 {
        match self.get(key).and_then(|value| value.parse::<f32>().ok()) {
            Some(value) if value.is_finite() => value,
            _ => {
                if self.contains(key) {
                    self.warnings.push(format!("{} is not a number; using {}", key, default));
                }
                default
            }
        }
    }

    /// Boolean values accept `1/0`, `true/false`, `yes/no`, `on/off`.
    pub fn get_bool(&mut self, key: &str, default: bool) -> bool {
        match self.get(key).map(|value| value.trim().to_ascii_lowercase()) {
            Some(value) => match value.as_str() {
                "1" | "true" | "yes" | "on" => true,
                "0" | "false" | "no" | "off" => false,
                _ => {
                    self.warnings
                        .push(format!("{} is not a yes/no value; using {}", key, default));
                    default
                }
            },
            None => default,
        }
    }

    /// Integer clamped into `[min, max]`, warning when clamping happened.
    pub fn get_i32_clamped(&mut self, key: &str, default: i32, min: i32, max: i32) -> i32 {
        let value = self.get_i32(key, default);
        if value < min {
            self.warnings.push(format!("{} is below {}; using {}", key, min, min));
            min
        } else if value > max {
            self.warnings.push(format!("{} is above {}; using {}", key, max, max));
            max
        } else {
            value
        }
    }

    /// Float clamped into `[min, max]`, warning when clamping happened.
    pub fn get_f32_clamped(&mut self, key: &str, default: f32, min: f32, max: f32) -> f32 {
        let value = self.get_f32(key, default);
        if value < min {
            self.warnings.push(format!("{} is below {}; using {}", key, min, min));
            min
        } else if value > max {
            self.warnings.push(format!("{} is above {}; using {}", key, max, max));
            max
        } else {
            value
        }
    }

    /// The file as it would be written.
    pub fn render(&self) -> String {
        let mut text = String::with_capacity(self.entries.len() * 24 + 64);
        text.push_str("# Written by the launcher's Rust engine. Lines are key=value.\n");
        for (key, value) in &self.entries {
            text.push_str(key);
            text.push('=');
            text.push_str(value);
            text.push('\n');
        }
        text
    }

    /// Writes the file atomically to its path (or to `path` when given).
    pub fn save(&self, path: Option<&Path>) -> Result<()> {
        let target: PathBuf = match (path, self.path.as_deref()) {
            (Some(path), _) => path.to_path_buf(),
            (None, Some(path)) => path.to_path_buf(),
            (None, None) => {
                return Err(EngineError::config(
                    "(none)",
                    "no path was given for this configuration file",
                ))
            }
        };
        if let Some(parent) = target.parent() {
            let _ = fs::create_dir_all(parent);
        }
        let mut temporary = target.clone();
        let name = target
            .file_name()
            .map(|name| name.to_string_lossy().to_string())
            .unwrap_or_else(|| String::from("config"));
        temporary.set_file_name(format!("{}.tmp", name));
        {
            let mut file = fs::File::create(&temporary)
                .map_err(|error| EngineError::io(temporary.display().to_string(), error.to_string()))?;
            file.write_all(self.render().as_bytes())
                .map_err(|error| EngineError::io(temporary.display().to_string(), error.to_string()))?;
            file.sync_all()
                .map_err(|error| EngineError::io(temporary.display().to_string(), error.to_string()))?;
        }
        fs::rename(&temporary, &target)
            .map_err(|error| EngineError::io(target.display().to_string(), error.to_string()))?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    fn scratch(name: &str) -> PathBuf {
        let mut path = std::env::temp_dir();
        path.push(format!("tha-core-config-{}-{}", std::process::id(), name));
        path
    }

    #[test]
    fn loads_comments_and_pairs() {
        let path = scratch("load.ini");
        fs::write(&path, "# comment\n; other\nvolume=0.5\nlanguage=en\n").unwrap();
        let config = Config::load(&path).unwrap();
        assert_eq!(config.get("volume"), Some("0.5"));
        assert_eq!(config.get("language"), Some("en"));
        assert!(config.warnings().is_empty());
        let _ = fs::remove_file(&path);
    }

    #[test]
    fn missing_file_is_empty_config() {
        let config = Config::load(scratch("absent.ini")).unwrap();
        assert!(config.get("volume").is_none());
    }

    #[test]
    fn malformed_lines_warn_but_do_not_fail() {
        let path = scratch("bad.ini");
        fs::write(&path, "just-text\n=val\nkey=value\n").unwrap();
        let config = Config::load(&path).unwrap();
        assert_eq!(config.get("key"), Some("value"));
        assert_eq!(config.warnings().len(), 2);
        let _ = fs::remove_file(&path);
    }

    #[test]
    fn typed_getters_fall_back_and_warn() {
        let mut config = Config::new();
        config.set("volume", "loud");
        assert_eq!(config.get_f32("volume", 0.8), 0.8);
        assert_eq!(config.warnings().len(), 1);
        config.set("mode", "2");
        assert_eq!(config.get_i32("mode", 0), 2);
    }

    #[test]
    fn clamping_records_a_warning() {
        let mut config = Config::new();
        config.set("volume", "9.0");
        assert_eq!(config.get_f32_clamped("volume", 0.8, 0.0, 1.0), 1.0);
        assert_eq!(config.warnings().len(), 1);
    }

    #[test]
    fn booleans_accept_common_spellings() {
        let mut config = Config::new();
        for (text, expected) in [("1", true), ("0", false), ("YES", true), ("off", false)] {
            config.set("flag", text);
            assert_eq!(config.get_bool("flag", !expected), expected);
        }
    }

    #[test]
    fn round_trips_through_disk() {
        let path = scratch("roundtrip.ini");
        let mut config = Config::new();
        config.set_path(&path);
        config.set("volume", "0.65");
        config.set("key.a", "29");
        config.save(None).unwrap();
        let reloaded = Config::load(&path).unwrap();
        assert_eq!(reloaded.get("volume"), Some("0.65"));
        assert_eq!(reloaded.get("key.a"), Some("29"));
        let _ = fs::remove_file(&path);
    }

    #[test]
    fn save_leaves_no_temporary_file() {
        let path = scratch("atomic.ini");
        let mut config = Config::new();
        config.set("a", "1");
        config.save(Some(&path)).unwrap();
        let mut temporary = path.clone();
        temporary.set_file_name(format!(
            "{}.tmp",
            path.file_name().unwrap().to_string_lossy()
        ));
        assert!(!temporary.exists());
        let _ = fs::remove_file(&path);
    }
}
