//! Builders for the synthetic files the tests use.
//!
//! Kept behind the `fixtures` feature so an ordinary build never compiles them, and so a
//! test in another crate can build the same files this crate does without copying the
//! format knowledge a second time.

/// Builds one ANM entry: a THTX page, a sprite table and one script per name.
///
/// `page` is `(format, width, height, payload)`; `sprites` are `(id, x, y, w, h)` corners
/// in page pixels. Every script gets a single `wait`-like instruction and its sentinel.
/// A PNG with a valid signature and `IHDR`, and nothing after it.
///
/// Enough for `png::header`, which is all the inspection reads: a page's dimensions and
/// colour type are metadata, and decoding the pixels is a separate, much dearer step.
/// The fixture carries no image data, because a test that needs a picture is a test of the
/// decoder, not of the inspector.
pub fn png_page(width: u32, height: u32) -> Vec<u8> {
    let mut out = vec![0x89, b'P', b'N', b'G', 0x0d, 0x0a, 0x1a, 0x0a];
    out.extend_from_slice(&13u32.to_be_bytes());
    out.extend_from_slice(b"IHDR");
    out.extend_from_slice(&width.to_be_bytes());
    out.extend_from_slice(&height.to_be_bytes());
    out.push(8); // bit depth
    out.push(6); // colour type: RGBA
    out.push(0); // compression
    out.push(0); // filter
    out.push(0); // interlace
    out.extend_from_slice(&0u32.to_be_bytes()); // CRC: the header reader does not verify it
    out
}

pub fn anm_entry(
    wide_sprites: bool,
    page: (u16, u16, u16, Vec<u8>),
    sprites: &[(i32, f32, f32, f32, f32)],
    script_names: &[&str],
) -> Vec<u8> {
    let stride = if wide_sprites { 44 } else { 20 };
    let header_len = 64usize;
    let script_entry_len = 132usize;
    // One instruction (`u16 opcode, u16 length, i16 time, u16 mask` + one argument) and
    // the end sentinel, per script.
    let per_script = 12 + 8;
    let _code_len = per_script * script_names.len();
    let code_start = header_len + sprites.len() * stride + script_names.len() * script_entry_len;

    let mut out = vec![0u8; header_len];
    out[0..4].copy_from_slice(&(sprites.len() as u32).to_le_bytes());
    out[4..8].copy_from_slice(&(script_names.len() as u32).to_le_bytes());
    out[16..20].copy_from_slice(&u32::from(page.1).to_le_bytes());
    out[20..24].copy_from_slice(&u32::from(page.2).to_le_bytes());
    out[24..28].copy_from_slice(&1u32.to_le_bytes());
    out[40..44].copy_from_slice(&8u32.to_le_bytes());
    for (id, x, y, w, h) in sprites {
        let mut record = vec![0u8; stride];
        record[0..4].copy_from_slice(&(*id as u32).to_le_bytes());
        for (index, value) in [x, y, w, h].iter().enumerate() {
            record[4 + index * 4..8 + index * 4].copy_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&record);
    }
    for (index, name) in script_names.iter().enumerate() {
        let mut record = vec![0u8; script_entry_len];
        record[..name.len()].copy_from_slice(name.as_bytes());
        let at = code_start + index * per_script;
        record[128..].copy_from_slice(&(at as u32).to_le_bytes());
        out.extend_from_slice(&record);
    }
    for index in 0..script_names.len() {
        out.extend_from_slice(&6u16.to_le_bytes()); // opcode 6, wait
        out.extend_from_slice(&12u16.to_le_bytes()); // length: header + one argument
        out.extend_from_slice(&0i16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&(index as u32).to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes()); // sentinel
        out.extend_from_slice(&8u16.to_le_bytes());
        out.extend_from_slice(&0i16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
    }

    let at = out.len() as u32;
    out[48..52].copy_from_slice(&at.to_le_bytes());
    out[52..54].copy_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(b"THTX");
    out.extend_from_slice(&0u16.to_le_bytes());
    out.extend_from_slice(&page.0.to_le_bytes());
    out.extend_from_slice(&page.1.to_le_bytes());
    out.extend_from_slice(&page.2.to_le_bytes());
    out.extend_from_slice(&(page.3.len() as u32).to_le_bytes());
    out.extend_from_slice(&page.3);
    out
}

/// A `THA1` v19 archive holding these entries, stored raw.
pub mod fixtures_archive {
    pub fn th19(entries: &[(&str, &[u8])]) -> Vec<u8> {
        super::super::archive::tests_fixtures::th19_archive(entries)
    }
}
