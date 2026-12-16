//! The `THA1` container: `th19.dat` and `th20.dat` (and everything TH10 onward).
//!
//! Layout, from `thtk/thtk/thdat95.c`:
//!
//! ```text
//! u8  header[16]        "THA1" + size + zsize + entry_count, obfuscated
//!                      size  = uncompressed entry-table length, stored +123456789
//!                      zsize = compressed entry-table length,  stored +987654321
//!                      count = number of entries,               stored +135792468
//! data...               entries, back to back, each obfuscated and maybe LZSS'd
//! u8  table[zsize]      the entry table, LZSS-compressed and obfuscated
//! ```
//!
//! The table lives at the *end* of the file, which is why a reader seeks to
//! `file_length - zsize` rather than reading forward. Each record is
//!
//! ```text
//! char name[...]        NUL-terminated, padded so the field is a multiple of 4
//! u32  offset           absolute offset of the entry's data
//! u32  size             uncompressed length
//! u32  extra            unused in these titles
//! ```
//!
//! and an entry's *stored* length is implied: the next entry's offset minus its own,
//! with the last one running to the start of the table. That is the only reason the
//! reader has to keep the table start around.
//!
//! Every entry is transformed with one of eight parameter sets chosen by the sum of its
//! name's bytes ([`crate::crypt::Crypt95Params`]), then decompressed when
//! `stored_size != size`.

use crate::archive::{Entry, Source};
use crate::{crypt, lzss, DataError, Result};

/// The uncompressed header, before obfuscation.
const HEADER_LEN: u64 = 16;

/// Read the entry table of a `THA1` archive.
pub fn read_index(source: &mut dyn Source) -> Result<Vec<Entry>> {
    let total = source.len();
    if total < HEADER_LEN {
        return Err(DataError::Truncated("THA1 header"));
    }
    let mut header = [0u8; HEADER_LEN as usize];
    source.read_exact_at(0, &mut header)?;
    crypt::decrypt95_list(&mut header, 0x1b, 0x37, 16, 16);
    if &header[..4] != b"THA1" {
        return Err(DataError::BadMagic {
            found: header[..4].iter().map(|byte| *byte as char).collect(),
            expected: "THA1",
        });
    }
    let size = u64::from(read_u32(&header, 4)) - 123_456_789u64;
    let zsize = u64::from(read_u32(&header, 8)) - 987_654_321u64;
    let count = u64::from(read_u32(&header, 12)) - 135_792_468u64;

    if count == 0 {
        return Err(DataError::Corrupt("the archive lists no entries".into()));
    }
    // A table may grow slightly when LZSS cannot help (a tiny table of short names), so
    // only the file's own length is a bound here, not the relationship between the two.
    if size > total || zsize > total {
        return Err(DataError::Corrupt(format!(
            "the header claims a {size}-byte table in {zsize} bytes, in a {total}-byte file"
        )));
    }
    let table_offset = total - zsize;
    let mut table = vec![
        0u8;
        usize::try_from(zsize).map_err(|_| DataError::corrupt(
            "the entry table is larger than this device can address"
        ))?
    ];
    source.read_exact_at(table_offset, &mut table)?;
    crypt::decrypt95_list(&mut table, 0x3e, 0x9b, 0x80, zsize as usize);
    let table = if zsize == size {
        table
    } else {
        lzss::decompress(&table, size as usize)?
    };

    let mut entries: Vec<Entry> = Vec::with_capacity(count as usize);
    let mut cursor = 0usize;
    for index in 0..count as usize {
        if cursor >= table.len() {
            return Err(DataError::Truncated("THA1 entry table"));
        }
        let name_end = table[cursor..]
            .iter()
            .position(|byte| *byte == 0)
            .ok_or(DataError::Truncated("THA1 entry name"))?
            + cursor;
        let name = std::str::from_utf8(&table[cursor..name_end])
            .map_err(|_| DataError::corrupt("a THA1 entry name is not valid UTF-8"))?
            .replace('\\', "/");
        if name.is_empty() {
            return Err(DataError::corrupt(format!("entry {index} has an empty name")));
        }
        // The field occupies `len + 1` bytes rounded up to a multiple of four.
        let field = (name_end - cursor) + 1;
        let padded = field + (4 - field % 4) % 4;
        cursor += padded;
        let offset = u64::from(read_u32(&table, cursor));
        let size = u64::from(read_u32(&table, cursor + 4));
        let extra = read_u32(&table, cursor + 8);
        cursor += 12;
        if cursor > table.len() {
            return Err(DataError::Truncated("THA1 entry record"));
        }
        if offset >= table_offset && size > 0 {
            return Err(DataError::corrupt(format!(
                "{name}: stored at {offset}, inside the entry table at {table_offset}"
            )));
        }
        entries.push(Entry { index, name, offset, stored_size: 0, size, extra });
    }
    if cursor > table.len() {
        return Err(DataError::Truncated("THA1 entry table"));
    }

    // Entries are packed in table order: a stored size is the distance to the next entry,
    // and the last one ends where the table begins.
    for index in 0..entries.len() {
        let start = entries[index].offset;
        let end = entries
            .get(index + 1)
            .map(|next| next.offset)
            .unwrap_or(table_offset);
        if end < start {
            return Err(DataError::corrupt(format!(
                "{} starts at {start} but the next entry starts at {end}",
                entries[index].name
            )));
        }
        entries[index].stored_size = end - start;
        if entries[index].stored_size == 0 && entries[index].size > 0 {
            return Err(DataError::corrupt(format!(
                "{} has no stored bytes but claims {} bytes of data",
                entries[index].name, entries[index].size
            )));
        }
    }
    Ok(entries)
}

/// Read a little-endian `u32` from a slice, treating a short slice as zero.
///
/// Callers bound-check the table once, at the end, so a short read here cannot escape:
/// the `cursor > table.len()` check after every record turns it into an error.
fn read_u32(bytes: &[u8], offset: usize) -> u32 {
    let mut value = [0u8; 4];
    for (index, byte) in value.iter_mut().enumerate() {
        *byte = bytes.get(offset + index).copied().unwrap_or(0);
    }
    u32::from_le_bytes(value)
}

#[cfg(any(test, feature = "fixtures"))]
pub mod tests {
    use super::*;
    use crate::lzss::test_support::literal_stream;

    /// An obfuscated `THA1` header for a table of `size` bytes compressed to `zsize`.
    pub fn header(version: u32, count: u32, size: u32, zsize: u32) -> [u8; 16] {
        header_with_magic(version, count, size, zsize, b"THA1")
    }

    /// The same, with a chosen magic, for the "this is not a THA1 file" case.
    pub fn header_with_magic(version: u32, count: u32, size: u32, zsize: u32, magic: &[u8; 4]) -> [u8; 16] {
        let _ = version;
        let mut header = [0u8; 16];
        header[..4].copy_from_slice(magic);
        header[4..8].copy_from_slice(&(size + 123_456_789).to_le_bytes());
        header[8..12].copy_from_slice(&(zsize + 987_654_321).to_le_bytes());
        header[12..16].copy_from_slice(&(count + 135_792_468).to_le_bytes());
        crypt::encrypt95_list(&mut header, 0x1b, 0x37, 16, 16);
        header
    }

    /// A `THA1` archive holding `entries` stored raw (uncompressed, but still obfuscated).
    pub fn archive(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let header_len: usize = 16;
        let mut data = Vec::new();
        let mut records: Vec<(String, u32, u32)> = Vec::new();
        for (name, payload) in entries {
            records.push((name.to_string(), data.len() as u32 + header_len as u32, payload.len() as u32));
            data.extend_from_slice(payload);
        }
        let mut table = Vec::new();
        for (name, offset, size) in &records {
            table.extend_from_slice(name.as_bytes());
            table.push(0);
            while table.len() % 4 != 0 {
                table.push(0);
            }
            table.extend_from_slice(&offset.to_le_bytes());
            table.extend_from_slice(&size.to_le_bytes());
            table.extend_from_slice(&0u32.to_le_bytes());
        }
        let mut stream = literal_stream(&table);
        // The archive's own data is obfuscated per entry, so do that too.
        let mut cursor = 0usize;
        for (name, _, size) in &records {
            let params = crypt::Crypt95Params::for_entry(19, name);
            crypt::encrypt95_list(
                &mut data[cursor..cursor + *size as usize],
                params.key,
                params.step,
                params.block,
                params.limit,
            );
            cursor += *size as usize;
        }
        let zsize = stream.len() as u32;
        let mut file = header(19, entries.len() as u32, table.len() as u32, zsize).to_vec();
        file.extend_from_slice(&data);
        crypt::encrypt95_list(&mut stream, 0x3e, 0x9b, 0x80, zsize as usize);
        file.extend_from_slice(&stream);
        file
    }

    #[test]
    fn the_table_lives_at_the_end_of_the_file() {
        // A reader that looked for the table at a fixed offset (or at the front) would
        // pass a round-trip test that shared the mistake, so this checks the layout of
        // the bytes themselves: unlock the header by hand and find the table's start.
        let file = archive(&[("a.png", b"1234")]);
        let mut unlocked = [0u8; 16];
        unlocked.copy_from_slice(&file[..16]);
        crypt::decrypt95_list(&mut unlocked, 0x1b, 0x37, 16, 16);
        let zsize = u32::from_le_bytes([unlocked[8], unlocked[9], unlocked[10], unlocked[11]])
            - 987_654_321;
        assert_eq!(
            file.len() as u32 - zsize,
            16 + 4,
            "the entry table must follow the entry data"
        );
    }

    #[test]
    fn entries_carry_their_offsets_and_sizes() {
        let mut file = archive(&[("th19_01.png", b"aaaa"), ("th19_02.png", b"bb")]);
        let entries = read_index(&mut file).unwrap();
        assert_eq!(entries.len(), 2);
        assert_eq!(entries[0].name, "th19_01.png");
        assert_eq!(entries[0].offset, 16);
        assert_eq!(entries[0].stored_size, 4);
        assert_eq!(entries[1].offset, 20);
        assert_eq!(entries[1].stored_size, 2);
    }

    #[test]
    fn a_name_field_is_padded_to_a_multiple_of_four() {
        // "abc" is three bytes plus the NUL: padded by zero, the next record starts at
        // an unaligned offset and every field after it is garbage. "abcd" needs three
        // padding bytes. Both are covered.
        for name in ["abc", "abcd", "abcde"] {
            let mut file = archive(&[(name, b"x")]);
            let entries = read_index(&mut file).unwrap();
            assert_eq!(entries[0].name, name);
            assert_eq!(entries[0].size, 1);
        }
    }

    #[test]
    fn an_unlocked_header_that_does_not_say_tha1_is_refused() {
        // The header is transformed, so the magic cannot be patched in place: the
        // ciphertext byte that carries `T` lives at the end of the block. Build a header
        // that unlocks to the wrong magic instead.
        let mut file = archive(&[("a", b"1")]);
        let wrong = header_with_magic(19, 1, 1, 1, b"NOPE");
        file[..16].copy_from_slice(&wrong);
        assert!(matches!(
            read_index(&mut file),
            Err(DataError::BadMagic { .. })
        ));
    }

    #[test]
    fn a_table_larger_than_the_file_is_refused() {
        let mut file = archive(&[("a", b"1")]);
        file[..16].copy_from_slice(&header(19, 1, 1 << 20, 1 << 20));
        assert!(matches!(
            read_index(&mut file),
            Err(DataError::Corrupt(message)) if message.contains("in a")
        ));
    }
}
