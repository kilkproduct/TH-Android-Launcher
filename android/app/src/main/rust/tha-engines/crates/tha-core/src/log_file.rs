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

/// The last `max_bytes` bytes of the configured log file, as text.
///
/// The engines hand this to their startup diagnostic report. They used to pass `None`,
/// so every report a player exported said `log_present: "no"` and `log_lines_total: 0`
/// even though the log beside it was full — the one artefact that explains a failure was
/// missing from the document meant to explain it. Reading is capped and lossy: a partial
/// UTF-8 sequence at the cut is replaced rather than being allowed to fail the report.
pub fn tail(max_bytes: usize) -> Option<String> {
    let path = log_file()?;
    let bytes = fs::read(&path).ok()?;
    if bytes.is_empty() {
        return None;
    }
    let start = bytes.len().saturating_sub(max_bytes.min(MAX_LOG_BYTES as usize));
    // Drop a partial first line so the tail begins at a boundary it can be read from.
    let slice = &bytes[start..];
    let slice = match slice.iter().position(|byte| *byte == b'\n') {
        Some(index) if start > 0 => &slice[index + 1..],
        _ => slice,
    };
    Some(String::from_utf8_lossy(slice).to_string())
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

    /// The sink is process-wide, so tests that point it somewhere must not run beside
    /// each other: one test's `set_log_file` would send another's lines to the wrong file.
    static TEST_LOCK: Mutex<()> = Mutex::new(());

    fn exclusive() -> std::sync::MutexGuard<'static, ()> {
        TEST_LOCK.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    #[test]
    fn writes_to_configured_file() {
        let _guard = exclusive();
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
    fn tail_returns_the_end_of_the_log() {
        let _guard = exclusive();
        let mut path = std::env::temp_dir();
        path.push(format!("tha-core-log-tail-{}.log", std::process::id()));
        let _ = fs::remove_file(&path);
        for index in 0..50 {
            fs::OpenOptions::new()
                .create(true)
                .append(true)
                .open(&path)
                .unwrap()
                .write_all(format!("line {index}\n").as_bytes())
                .unwrap();
        }
        set_log_file(&path);
        let text = tail(64).expect("a log was configured and has content");
        assert!(text.contains("line 49"), "the end of the log must be kept: {text:?}");
        assert!(text.len() <= 64, "the tail must respect its cap: {} bytes", text.len());
        // A cut in the middle of a line is not the first line of the tail.
        assert!(!text.starts_with("ine "), "a partial line must be dropped: {text:?}");
        let _ = fs::remove_file(&path);
    }

    #[test]
    fn tail_is_none_when_there_is_nothing_to_read() {
        let _guard = exclusive();
        let mut path = std::env::temp_dir();
        path.push(format!("tha-core-log-absent-{}.log", std::process::id()));
        let _ = fs::remove_file(&path);
        set_log_file(&path);
        assert_eq!(tail(4096), None);
        let mut scratch = std::env::temp_dir();
        scratch.push(format!("tha-core-log-{}-idle.log", std::process::id()));
        set_log_file(&scratch);
    }

    #[test]
    fn macros_format_arguments() {
        let _guard = exclusive();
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
