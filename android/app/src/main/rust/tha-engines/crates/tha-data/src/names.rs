//! Names that are not UTF-8.
//!
//! TH19 and TH20 name their animation scripts and their music tracks in Shift-JIS. A reader
//! that demands UTF-8 therefore refuses every such table: the inspection documents from a
//! real device show all 115 TH19 sheets and 57 TH20 sheets failing, and both titles' music
//! indexes rejected, while TH07.5 — whose names are ASCII — parsed its 34 tracks happily.
//! The tables were fine; the names were the wrong encoding.
//!
//! This crate has no Shift-JIS table and writing one by hand would be a guess dressed up as
//! data, so a name is kept as text when its bytes *are* text, and otherwise as `sjis:`
//! followed by the bytes in hex. That is unique, stable across runs, obviously not a
//! translation, and enough to tell one script from another and to name a track in a log.
//! When a real conversion table arrives, only [`from_field`] has to change.

/// Longest escaped name: `sjis:` plus two characters per byte of a sixteen-byte field.
pub const ESCAPED_PREFIX: &str = "sjis:";

/// A name read from a fixed-size, NUL-padded field, or `None` when the field cannot be one.
///
/// A control byte is what a table read at the wrong offset produces, so it stays a refusal:
/// that check is what stops a file being half-parsed by a layout that happens to fit.
pub(crate) fn from_field(field: &[u8]) -> Option<String> {
    let end = field.iter().position(|byte| *byte == 0).unwrap_or(field.len());
    let bytes = &field[..end];
    if bytes.is_empty() || bytes.iter().any(|byte| *byte < 0x20 || *byte == 0x7f) {
        return None;
    }
    Some(match std::str::from_utf8(bytes) {
        Ok(text) => text.to_string(),
        Err(_) => {
            let mut escaped = String::with_capacity(ESCAPED_PREFIX.len() + bytes.len() * 2);
            escaped.push_str(ESCAPED_PREFIX);
            for byte in bytes {
                escaped.push_str(&format!("{byte:02x}"));
            }
            escaped
        }
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ascii_text_is_returned_as_itself() {
        assert_eq!(from_field(b"idle\0\0\0\0").as_deref(), Some("idle"));
    }

    #[test]
    fn a_shift_jis_name_is_kept_as_its_bytes() {
        // 「通常攻撃」 in Shift-JIS, then NUL padding: valid text in that encoding, and not
        // valid UTF-8, which is what used to make every TH19 and TH20 table unreadable.
        let field = [0x92, 0xca, 0x92, 0xca, 0x8d, 0x55, 0x8c, 0x82, 0, 0, 0, 0, 0, 0, 0, 0];
        assert_eq!(
            from_field(&field).as_deref(),
            Some("sjis:92ca92ca8d558c82")
        );
    }

    #[test]
    fn an_empty_or_control_laden_field_is_not_a_name() {
        assert_eq!(from_field(b"\0\0\0\0"), None);
        assert_eq!(from_field(b"a\x01b\0"), None);
        assert_eq!(from_field(b"tab\there"), None);
    }

    #[test]
    fn a_full_field_without_a_nul_still_names_something() {
        assert_eq!(from_field(b"abcdefgh").as_deref(), Some("abcdefgh"));
    }
}
