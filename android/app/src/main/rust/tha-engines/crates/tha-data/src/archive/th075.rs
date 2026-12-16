//! The TH07.5 container: `th075.dat`, `th075b.dat`, `th075bgm.dat`.
//!
//! Layout, straight from `thtk/thtk/thdat105.c` (`th75_open`):
//!
//! ```text
//! u16          entry count                       (plaintext)
//! entry[count]                                    (each 108 bytes, obfuscated)
//!     char name[100]      NUL-padded, `\` separators, upper case
//!     u32  size           uncompressed length
//!     u32  offset         absolute offset of the data
//! data...                                         (stored raw)
//! ```
//!
//! The table is obfuscated with [`crate::crypt::crypt75_list`] and the fixed constants
//! `0x64, 0x64, 0x4d`. Unlike the `THA1` containers, entries are **not** compressed and
//! **not** individually transformed, which is why this reader is a dozen lines and why
//! an archive is much bigger than the equivalent TH19 one.
//!
//! `th075bgm.dat` is a container of this same shape whose entries are RIFF WAV files.

use crate::archive::{Entry, Source};
use crate::{crypt, DataError, Result};

/// Width of the name field in a table record.
pub const NAME_LEN: usize = 100;
/// Width of the trailing two integers.
const TRAILER_LEN: usize = 8;
/// A whole table record: the name plus the size and offset.
pub const ENTRY_TABLE_STRIDE: usize = NAME_LEN + TRAILER_LEN;

/// Read the entry table of a v75 archive.
pub fn read_index(source: &mut dyn Source) -> Result<Vec<Entry>> {
    let total = source.len();
    let mut count_bytes = [0u8; 2];
    source.read_exact_at(0, &mut count_bytes)?;
    let count = u16::from_le_bytes(count_bytes) as u64;
    if count == 0 {
        return Err(DataError::Corrupt(
            "a TH07.5 archive must list at least one entry".into(),
        ));
    }
    let table_size = count
        .checked_mul(ENTRY_TABLE_STRIDE as u64)
        .ok_or_else(|| DataError::corrupt("v75 entry count overflows the table size"))?;
    if 2 + table_size > total {
        return Err(DataError::Truncated("v75 entry table"));
    }
    let mut table = vec![
        0u8;
        usize::try_from(table_size).map_err(|_| DataError::corrupt(
            "v75 entry table too large"
        ))?
    ];
    source.read_exact_at(2, &mut table)?;
    crypt::crypt75_list(&mut table, 0x64, 0x64, 0x4d);

    let mut entries = Vec::with_capacity(count as usize);
    for index in 0..count as usize {
        let base = index * ENTRY_TABLE_STRIDE;
        let record = &table[base..base + ENTRY_TABLE_STRIDE];
        let name = decode_name(&record[..NAME_LEN])?;
        let size = u64::from(u32::from_le_bytes([
            record[NAME_LEN],
            record[NAME_LEN + 1],
            record[NAME_LEN + 2],
            record[NAME_LEN + 3],
        ]));
        let offset = u64::from(u32::from_le_bytes([
            record[NAME_LEN + 4],
            record[NAME_LEN + 5],
            record[NAME_LEN + 6],
            record[NAME_LEN + 7],
        ]));
        let end = offset
            .checked_add(size)
            .ok_or_else(|| DataError::corrupt(format!("{name}: offset plus size overflows")))?;
        if offset < 2 + table_size || end > total {
            return Err(DataError::corrupt(format!(
                "{name}: stored at {offset}..{end}, outside the {} bytes of data after \
                 the entry table",
                total.saturating_sub(2 + table_size)
            )));
        }
        entries.push(Entry {
            index,
            name,
            offset,
            stored_size: size,
            size,
            extra: 0,
        });
    }
    Ok(entries)
}

/// Turn the fixed-width, NUL-padded, backslash-separated name field into a name.
fn decode_name(field: &[u8]) -> Result<String> {
    let end = field.iter().position(|byte| *byte == 0).unwrap_or(field.len());
    if end == 0 {
        return Err(DataError::corrupt("a v75 entry has an empty name"));
    }
    let text = std::str::from_utf8(&field[..end])
        .map_err(|_| DataError::corrupt("a v75 entry name is not valid UTF-8"))?;
    Ok(text.replace('\\', "/"))
}

#[cfg(any(test, feature = "fixtures"))]
pub mod tests {
    use super::*;

    /// Build a v75 archive from `(name, data)` pairs, exactly as the game stores one.
    ///
    /// This is the writer side of the reader above, and it deliberately keeps no state
    /// from it: if both sides shared a bug the round-trip test would still pass, so the
    /// other tests in this module check the byte layout directly.
    pub fn archive(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let count = entries.len() as u16;
        let table_size = 2 + entries.len() * ENTRY_TABLE_STRIDE;
        let mut file = Vec::new();
        file.extend_from_slice(&count.to_le_bytes());
        let mut table = vec![0u8; entries.len() * ENTRY_TABLE_STRIDE];
        let mut data = Vec::new();
        for (index, (name, payload)) in entries.iter().enumerate() {
            let base = index * ENTRY_TABLE_STRIDE;
            let encoded = name.as_bytes();
            assert!(encoded.len() < NAME_LEN, "name too long for the field");
            table[base..base + encoded.len()].copy_from_slice(encoded);
            let offset = (table_size + data.len()) as u32;
            table[base + NAME_LEN..base + NAME_LEN + 4]
                .copy_from_slice(&(payload.len() as u32).to_le_bytes());
            table[base + NAME_LEN + 4..base + NAME_LEN + 8]
                .copy_from_slice(&offset.to_le_bytes());
            data.extend_from_slice(payload);
        }
        crypt::crypt75_list(&mut table, 0x64, 0x64, 0x4d);
        file.extend_from_slice(&table);
        file.extend_from_slice(&data);
        file
    }

    #[test]
    fn the_table_is_obfuscated_in_the_file() {
        // The name must not be readable in the archive: that is the whole point of the
        // transform, and a test that reads it back through the same function would not
        // notice if both sides forgot to apply it.
        let file = archive(&[("TH075\\DATA\\TEST.ANM", b"payload")]);
        let transformed = &file[2..2 + ENTRY_TABLE_STRIDE];
        assert!(
            !transformed.windows(5).any(|window| window == b"TEST."),
            "the entry table is stored in plaintext"
        );
    }

    #[test]
    fn names_are_normalised_to_forward_slashes() {
        let mut source = archive(&[("TH075\\DATA\\TEST.ANM", b"payload")]);
        let entries = read_index(&mut source).unwrap();
        assert_eq!(entries[0].name, "TH075/DATA/TEST.ANM");
        assert_eq!(entries[0].size, 7);
        assert_eq!(entries[0].offset, 2 + ENTRY_TABLE_STRIDE as u64);
    }

    #[test]
    fn an_offset_past_the_end_of_the_file_is_refused() {
        let mut file = archive(&[("TH075\\DATA\\TEST.ANM", b"payload")]);
        // Rewrite the offset field with a value beyond the file: unlock the table, patch
        // it, lock it again.
        let mut table = file[2..2 + ENTRY_TABLE_STRIDE].to_vec();
        crypt::crypt75_list(&mut table, 0x64, 0x64, 0x4d);
        table[NAME_LEN + 4..NAME_LEN + 8].copy_from_slice(&9_999u32.to_le_bytes());
        crypt::crypt75_list(&mut table, 0x64, 0x64, 0x4d);
        file[2..2 + ENTRY_TABLE_STRIDE].copy_from_slice(&table);
        assert!(matches!(
            read_index(&mut file),
            Err(DataError::Corrupt(message)) if message.contains("outside")
        ));
    }

    #[test]
    fn an_empty_archive_is_refused() {
        let mut file = 0u16.to_le_bytes().to_vec();
        file.extend_from_slice(&[0u8; 16]);
        assert!(matches!(
            read_index(&mut file),
            Err(DataError::Corrupt(message)) if message.contains("at least one entry")
        ));
    }
}
