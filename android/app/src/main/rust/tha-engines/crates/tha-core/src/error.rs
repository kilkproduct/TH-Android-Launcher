//! Error type and result alias shared by the engines.
//!
//! Errors are deliberately few and user-actionable: the launcher shows a headline
//! plus the engine's own message (see `docs/engines/*.md`), so every variant carries
//! a short text that names the file or the rule that failed rather than an OS errno.

use core::fmt;

/// Anything an engine can fail at.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum EngineError {
    /// A file could not be read or written. Holds the path and the OS message.
    Io { path: String, detail: String },
    /// A file was read but does not match the format the engine expects.
    InvalidData { path: String, detail: String },
    /// The build or platform cannot do what was asked (missing SDL2 symbol, for
    /// example). Not the player's fault and not fixed by re-importing data.
    Platform { detail: String },
    /// A configuration value was out of range and was rejected rather than clamped.
    Config { key: String, detail: String },
    /// Netplay refused or ended a session for a protocol-level reason.
    Netplay { detail: String },
}

impl EngineError {
    pub fn io(path: impl Into<String>, detail: impl Into<String>) -> EngineError {
        EngineError::Io {
            path: path.into(),
            detail: detail.into(),
        }
    }

    pub fn invalid(path: impl Into<String>, detail: impl Into<String>) -> EngineError {
        EngineError::InvalidData {
            path: path.into(),
            detail: detail.into(),
        }
    }

    pub fn platform(detail: impl Into<String>) -> EngineError {
        EngineError::Platform {
            detail: detail.into(),
        }
    }

    pub fn config(key: impl Into<String>, detail: impl Into<String>) -> EngineError {
        EngineError::Config {
            key: key.into(),
            detail: detail.into(),
        }
    }

    pub fn netplay(detail: impl Into<String>) -> EngineError {
        EngineError::Netplay {
            detail: detail.into(),
        }
    }

    /// One-line message suitable for `last_error.txt`.
    pub fn headline(&self) -> String {
        match self {
            EngineError::Io { path, detail } => {
                format!("Could not use {}: {}", path, detail)
            }
            EngineError::InvalidData { path, detail } => {
                format!("{} is not usable: {}", path, detail)
            }
            EngineError::Platform { detail } => format!("This build cannot start the engine: {}", detail),
            EngineError::Config { key, detail } => format!("Setting {} was rejected: {}", key, detail),
            EngineError::Netplay { detail } => format!("Netplay stopped: {}", detail),
        }
    }
}

impl fmt::Display for EngineError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.headline())
    }
}

impl std::error::Error for EngineError {}

/// Engine result alias.
pub type Result<T> = core::result::Result<T, EngineError>;

impl From<std::io::Error> for EngineError {
    fn from(error: std::io::Error) -> EngineError {
        EngineError::Io {
            path: String::from("(unstated)"),
            detail: error.to_string(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn headlines_name_the_path() {
        let error = EngineError::io("/tmp/x.dat", "missing");
        assert!(error.headline().contains("/tmp/x.dat"));
        assert!(error.headline().contains("missing"));
    }

    #[test]
    fn io_errors_convert_without_losing_detail() {
        let io = std::io::Error::new(std::io::ErrorKind::PermissionDenied, "denied");
        let error: EngineError = io.into();
        assert!(error.headline().contains("denied"));
    }
}
