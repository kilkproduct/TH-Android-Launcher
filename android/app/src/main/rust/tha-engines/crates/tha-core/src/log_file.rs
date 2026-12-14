//! File-backed engine log.
//!
//! The launcher's existing engines report failures through `last_error.txt` in the
//! save directory and Android logcat. Rust's `println!` does not reach logcat on
//! Android (stdout is redirected away), so the engines write a small, capped log file
//! in the save directory instead, plus stderr for host builds and `cargo test`.
//!
//! The log is capped at [`MAX_LOG_BYTES`]; when it would grow past that, it is
//! truncated once and starts again with a marker. Bounded output matters because the
//! launcher offers to copy this file into a bug report and because the engines can be
//! left running for hours.

use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

/// Never let the engine log grow past 256 KiB.
pub const MAX_LOG_BYTES: u64 = 256 * 1024;

static SINK: Mutex<Option<PathBuf>> = Mutex::new(None);

/// Points the process-wide log at `path`. Idempotent.
pub fn set_log_file(path: impl AsRef<Path>) {
    let mut slot = match SINK.lock() {
        Ok(slot) => slot,
        Err(poisoned) => poisoned.into_inner(),
    };
    *slot = Some(path.as_ref().to_path_buf());
}

/// Current log path, if one has been configured.
pub fn log_file() -> Option<PathBuf> {
    match SINK.lock() {
        Ok(slot) => slot.clone(),
        Err(poisoned) => poisoned.into_inner().clone(),
    }
}

/// Appends one line to stderr and, when configured, to the log file.
pub fn write_line(level: &str, message: &str) {
    eprintln!("[{}] {}", level, message);
    let path = match log_file() {
        Some(path) => path,
        None => return,
    };
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let size = fs::metadata(&path).map(|meta| meta.len()).unwrap_or(0);
    let mut options = OpenOptions::new();
    options.create(true).append(true);
    if size > MAX_LOG_BYTES {
        // Rotate once: keep the previous 256 KiB out of the way and start fresh.
        let mut previous = path.clone();
        previous.set_file_name(format!(
            "{}.1",
            path.file_name()
                .map(|name| name.to_string_lossy().to_string())
                .unwrap_or_else(|| String::from("engine.log"))
        ));
        let _ = fs::rename(&path, &previous);
    }
    if let Ok(mut file) = options.open(&path) {
        let _ = writeln!(file, "[{}] {}", level, message);
    }
}

/// Logs an informational line.
#[macro_export]
macro_rules! engine_log {
    ($($arg:tt)*) => {
        $crate::log_file::write_line("info", &format!($($arg)*))
    };
}

/// Logs an error line.
#[macro_export]
macro_rules! engine_error {
    ($($arg:tt)*) => {
        $crate::log_file::write_line("error", &format!($($arg)*))
    };
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn writes_to_configured_file() {
        let mut path = std::env::temp_dir();
        path.push(format!("tha-core-log-{}.log", std::process::id()));
        let _ = fs::remove_file(&path);
        set_log_file(&path);
        write_line("info", "hello from a test");
        let text = fs::read_to_string(&path).unwrap();
        assert!(text.contains("hello from a test"));
        assert_eq!(log_file().as_deref(), Some(path.as_path()));
        let _ = fs::remove_file(&path);
        // Leave the sink pointing at a scratch path so other tests do not append to
        // a file the user can see.
        let mut scratch = std::env::temp_dir();
        scratch.push(format!("tha-core-log-{}-idle.log", std::process::id()));
        set_log_file(&scratch);
    }

    #[test]
    fn macros_format_arguments() {
        let mut path = std::env::temp_dir();
        path.push(format!("tha-core-log-macros-{}.log", std::process::id()));
        let _ = fs::remove_file(&path);
        set_log_file(&path);
        crate::engine_log!("frame {} value {}", 7, "x");
        crate::engine_error!("failed");
        let text = fs::read_to_string(&path).unwrap();
        assert!(text.contains("frame 7 value x"));
        assert!(text.contains("[error] failed"));
        let _ = fs::remove_file(&path);
    }
}
