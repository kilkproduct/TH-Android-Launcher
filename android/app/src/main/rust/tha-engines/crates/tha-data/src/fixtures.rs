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
    scripts: usize,
) -> Vec<u8> {
    // The TH13-and-later layout: header, sprite offsets, script entries, the name, the
    // sprite records, the script code, then the THTX page. Every offset is relative to the
    // entry, which is also what the reader checks.
    let stride = if wide_sprites { 44 } else { 20 };
    let header_len = 64usize;
    let script_entry_len = 8usize;
    let name = b"@!fixture";
    let name_padded = (name.len() + 15) / 16 * 16;
    let name_offset = header_len + sprites.len() * 4 + scripts * script_entry_len;
    let sprites_at = name_offset + name_padded;
    let code_at = sprites_at + sprites.len() * stride;
    // One instruction (`u16 opcode, u16 length, i16 time, u16 mask` + one argument) and
    // the end marker, per script.
    let per_script = 12 + 8;

    let mut out = vec![0u8; header_len];
    out[0..4].copy_from_slice(&8u32.to_le_bytes()); // version: TH13 and later
    out[4..6].copy_from_slice(&(sprites.len() as u16).to_le_bytes());
    out[6..8].copy_from_slice(&(scripts as u16).to_le_bytes());
    out[10..12].copy_from_slice(&page.1.to_le_bytes());
    out[12..14].copy_from_slice(&page.2.to_le_bytes());
    out[14..16].copy_from_slice(&1u16.to_le_bytes()); // BGRA8888
    out[16..20].copy_from_slice(&(name_offset as u32).to_le_bytes());
    out[28..32].copy_from_slice(&(code_at as u32 + (per_script * scripts) as u32).to_le_bytes());
    out[32..34].copy_from_slice(&1u16.to_le_bytes()); // has_data
    for index in 0..sprites.len() {
        let at = sprites_at + index * stride;
        out.extend_from_slice(&(at as u32).to_le_bytes());
    }
    for index in 0..scripts {
        out.extend_from_slice(&(index as i32).to_le_bytes());
        out.extend_from_slice(&((code_at + index * per_script) as u32).to_le_bytes());
    }
    let mut padded = name.to_vec();
    padded.resize(name_padded, 0);
    out.extend_from_slice(&padded);
    for (id, x, y, w, h) in sprites {
        let mut record = vec![0u8; stride];
        record[0..4].copy_from_slice(&(*id as u32).to_le_bytes());
        for (index, value) in [x, y, w, h].iter().enumerate() {
            record[4 + index * 4..8 + index * 4].copy_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&record);
    }
    for index in 0..scripts {
        out.extend_from_slice(&6u16.to_le_bytes()); // opcode 6, wait
        out.extend_from_slice(&12u16.to_le_bytes()); // length: header + one argument
        out.extend_from_slice(&0i16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&(index as u32).to_le_bytes());
        out.extend_from_slice(&0xffffu16.to_le_bytes()); // end marker
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0i16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
    }
    // The THTX page the entry points at.
    out.extend_from_slice(b"THTX");
    out.extend_from_slice(&0u16.to_le_bytes());
    out.extend_from_slice(&page.0.to_le_bytes());
    out.extend_from_slice(&page.1.to_le_bytes());
    out.extend_from_slice(&page.2.to_le_bytes());
    out.extend_from_slice(&(page.3.len() as u32).to_le_bytes());
    out.extend_from_slice(&page.3);
    out
}

/// Builds one TH20 shot table in the shape its own files have: 12 bytes, then packed rows.
///
/// Each pattern is a list of `(period, phase, damage, angle, speed, source)` rows, written as
/// 120-byte records and ended by a terminator (`period < 0`). `pl00.sht` and `pl01.sht` are
/// 57,012 and 51,252 bytes on a device — 12 bytes plus 475 and 427 records — so this is the
/// layout a reader has to handle, not the 0x5d4-byte header the format notes describe.
pub fn sht_table(patterns: &[Vec<(i8, u8, u16, f32, f32, u8)>]) -> Vec<u8> {
    let mut out = vec![0u8; 12];
    out[2..4].copy_from_slice(&(patterns.len() as u16).to_le_bytes());
    for rows in patterns {
        for (period, phase, damage, angle, speed, source) in rows {
            let mut record = vec![0u8; SHT_RECORD_LEN];
            record[0] = *period as u8;
            record[1] = *phase;
            record[2..4].copy_from_slice(&damage.to_le_bytes());
            record[12..16].copy_from_slice(&8.0f32.to_le_bytes());
            record[16..20].copy_from_slice(&8.0f32.to_le_bytes());
            record[20..24].copy_from_slice(&angle.to_le_bytes());
            record[28..32].copy_from_slice(&speed.to_le_bytes());
            record[40] = *source;
            out.extend_from_slice(&record);
        }
        let mut terminator = vec![0u8; SHT_RECORD_LEN];
        terminator[0] = (-1i8) as u8;
        out.extend_from_slice(&terminator);
    }
    out
}

/// Bytes of one shot record: what `pl00.sht` and `pl01.sht` are made of.
const SHT_RECORD_LEN: usize = 120;

/// Builds a `thbgm.fmt` and the `thbgm.dat` it indexes.
///
/// Each track is `(name, frames, intro_frames, loop_frames)` at 44.1 kHz stereo 16-bit, so
/// four bytes per frame. `prefix` is written before the first record: TH19's and TH20's own
/// indexes carry 17 bytes there, and 1,265 = 17 + 24*52 is where that number comes from.
pub fn bgm_pair(
    tracks: &[(&str, usize, usize, usize)],
    prefix: &[u8],
) -> (Vec<u8>, Vec<u8>) {
    let mut dat = Vec::new();
    let mut fmt = prefix.to_vec();
    for (name, frames, intro, looped) in tracks {
        let offset = dat.len() as u32;
        dat.extend(std::iter::repeat(0u8).take(frames * 4));
        let mut record = vec![0u8; BGM_RECORD_LEN];
        let bytes = name.as_bytes();
        record[..bytes.len().min(16)].copy_from_slice(&bytes[..bytes.len().min(16)]);
        record[16..20].copy_from_slice(&offset.to_le_bytes());
        record[20..24].copy_from_slice(&((looped * 4) as u32).to_le_bytes());
        record[24..28].copy_from_slice(&((intro * 4) as i32).to_le_bytes());
        record[28..32].copy_from_slice(&((looped * 4) as i32).to_le_bytes());
        record[32..34].copy_from_slice(&1u16.to_le_bytes()); // PCM
        record[34..36].copy_from_slice(&2u16.to_le_bytes()); // stereo
        record[36..40].copy_from_slice(&44_100u32.to_le_bytes());
        record[40..44].copy_from_slice(&(44_100u32 * 4).to_le_bytes());
        record[44..46].copy_from_slice(&4u16.to_le_bytes());
        record[46..48].copy_from_slice(&16u16.to_le_bytes());
        fmt.extend_from_slice(&record);
    }
    fmt.extend_from_slice(&[0u8; BGM_RECORD_LEN]); // the table's zero terminator
    (dat, fmt)
}

/// Bytes of one `thbgm.fmt` record.
const BGM_RECORD_LEN: usize = 52;

/// A `THA1` v19 archive holding these entries, stored raw.
pub mod fixtures_archive {
    pub fn th19(entries: &[(&str, &[u8])]) -> Vec<u8> {
        super::super::archive::tests_fixtures::th19_archive(entries)
    }
}
