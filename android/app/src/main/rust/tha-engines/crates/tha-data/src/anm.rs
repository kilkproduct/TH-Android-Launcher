//! ANM: the animation files inside a title's archive.
//!
//! An `.anm` entry holds one texture page and the scripts that cut sprites out of it and
//! animate them. This module reads the **structure**; it does not yet decode the image
//! pages or run a VM over the scripts, and it says so rather than pretending otherwise.
//!
//! Layout, as read here (verified field by field against `thtypes/anm_types.h`, and the
//! instruction stream against `thtk/thanm/thanm.c`):
//!
//! ```text
//! entry header (64 bytes)          sprites, scripts, w, h, format, colorkey, nameoffset,
//!                                  version, memorypriority, thtxoffset, hasdata,
//!                                  lowresscale, jpeg_quality, nextoffset, w_max, h_max
//! sprite table                     version dependent, see [`SpriteLayout`]
//! script table                     per script: name[128], u32 offset
//! script data                      at the offset given, relative to the file start
//! ```
//!
//! An instruction is `u16 opcode, u16 length, i16 time, u16 param_mask` followed by
//! `length - 8` bytes of arguments, four bytes each; `param_mask` bit *n* set means
//! argument *n* is a variable reference rather than a literal. The opcode numbers are not
//! interpreted here — the argument count comes from `length`, so no table of invented
//! opcode semantics stands between a file and its contents.
//!
//! The image page is a **THTX** block at the entry's `thtxoffset`, present when `hasdata`
//! is set: `char magic[4] = "THTX"; u16 zero; u16 format; u16 w; u16 h; u32 size;` and then
//! `size` bytes of data (`thtypes/anm_types.h`, and `thanm.c` reads it exactly there). The
//! data is raw pixels in the page's format for the older games; from TH19 the reader may
//! also find a PNG stream there, which is why `thanm.c` only asserts
//! `w * h * bytes_per_pixel <= size` for pre-TH19 files. Both are handled: a payload that
//! starts with the PNG signature goes through [`crate::png`], anything else is decoded as
//! raw pixels in the declared format.
//!
//! **Not established:** the two compressed forms other than PNG (the `jpeg_quality` field
//! suggests TH19 can also store JPEG) are refused by name rather than guessed at, and no
//! ANM VM runs yet, so nothing here is drawn.

use crate::png::{self, Image};
use crate::{DataError, Result};

/// Bytes in one entry header.
pub const HEADER_LEN: usize = 64;
/// Bytes of an instruction header, before its arguments.
pub const INSTRUCTION_HEADER: usize = 8;
/// Bytes of a script table entry: the name, then its offset.
pub const SCRIPT_NAME_LEN: usize = 128;
pub const SCRIPT_ENTRY_LEN: usize = SCRIPT_NAME_LEN + 4;

/// One entry of an ANM: a texture page and the scripts that use it.
#[derive(Debug, Clone)]
pub struct Entry {
    /// The file's own version field: 8 for TH13 and later, per `anm_types.h`.
    pub version: u32,
    /// Texture page size, in pixels.
    pub width: u32,
    /// Texture page height, in pixels.
    pub height: u32,
    /// Texture format: 1 BGRA8888, 3 RGB565, 5 ARGB4444, 7 GRAY8.
    pub format: u32,
    /// Where the entry says its image data starts. Conveyed but not trusted; see the
    /// module note.
    pub pixel_offset: u32,
    pub sprites: Vec<SpriteRect>,
    pub scripts: Vec<Script>,
    /// The entry's image page, when the file carries one, as RGBA8.
    pub texture: Option<crate::png::Image>,
}

/// One sprite: a rectangle of the entry's texture page, in pixels.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SpriteRect {
    pub id: i32,
    pub x: f32,
    pub y: f32,
    pub width: f32,
    pub height: f32,
}

/// How wide a sprite record is. TH19 and TH20 add five floats ("usually {0, 0, 1, 1, 0}").
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SpriteLayout {
    /// `sprite_t`: 20 bytes. TH06 through TH18.
    Classic,
    /// `sprite19_t`: 44 bytes. TH19 and TH20.
    Th19,
}

impl SpriteLayout {
    pub fn stride(self) -> usize {
        match self {
            SpriteLayout::Classic => 20,
            SpriteLayout::Th19 => 44,
        }
    }
}

/// One script: a name and the instructions that drive it.
#[derive(Debug, Clone)]
pub struct Script {
    /// The name the game's files use to start this script.
    pub name: String,
    /// Where the script's code sits, relative to the file start.
    pub code_offset: u32,
    pub instructions: Vec<Instruction>,
}

/// One instruction, decoded as far as the file itself says.
#[derive(Debug, Clone, PartialEq)]
pub struct Instruction {
    /// Frames to wait before this instruction runs.
    pub time: i16,
    /// The opcode, as the file holds it. No table of semantics is applied.
    pub opcode: u16,
    /// One bit per argument: set means the argument names a variable, not a literal.
    pub mask: u16,
    /// Raw arguments, four bytes each, in file order.
    pub args: Vec<u32>,
}

impl Instruction {
    /// Argument `index` read as a signed integer.
    pub fn int(&self, index: usize) -> Option<i32> {
        self.args.get(index).map(|value| *value as i32)
    }

    /// Argument `index` read as an IEEE-754 single.
    pub fn float(&self, index: usize) -> Option<f32> {
        self.args.get(index).map(|value| f32::from_bits(*value))
    }

    /// True when argument `index` is a variable reference rather than a literal.
    pub fn is_variable(&self, index: usize) -> bool {
        index < 16 && self.mask & (1 << index) != 0
    }
}

/// Every entry in one ANM file, in file order.
#[derive(Debug, Clone)]
pub struct Anm {
    pub entries: Vec<Entry>,
    /// Which sprite record width the file turned out to use.
    pub layout: SpriteLayout,
}

impl Anm {
    /// Parses an ANM file, detecting the sprite record width from the file itself.
    ///
    /// TH19 and TH20 widened the sprite record by twenty-four bytes, and the header's
    /// version field does not distinguish them (`anm_types.h` maps version 8 to "TH13 and
    /// later"). Rather than guess from the version, both widths are tried and the one
    /// whose script table reads as names wins; a file that cannot be read either way is
    /// refused instead of half-parsed.
    pub fn parse(bytes: &[u8]) -> Result<Anm> {
        // The narrow record is the common case, and its failure is the informative one
        // when neither width works: reporting "neither width reads this" would hide which
        // part of the file was wrong.
        match Anm::parse_with(bytes, SpriteLayout::Classic) {
            Ok(anm) => Ok(anm),
            Err(classic) => match Anm::parse_with(bytes, SpriteLayout::Th19) {
                Ok(anm) => Ok(anm),
                Err(_) => Err(classic),
            },
        }
    }

    /// Parses an ANM file whose sprite record width is already known.
    pub fn parse_with(bytes: &[u8], layout: SpriteLayout) -> Result<Anm> {
        let mut entries = Vec::new();
        let mut offset = 0usize;
        loop {
            if entries.len() > 64 {
                return Err(DataError::corrupt("ANM: entry chain does not end"));
            }
            let (entry, next) = parse_entry(bytes, offset, layout)?;
            entries.push(entry);
            match next {
                0 => break,
                next if next as usize >= bytes.len() => {
                    return Err(DataError::Truncated("ANM entry chain"))
                }
                next => offset = next as usize,
            }
        }
        Ok(Anm { entries, layout })
    }
}

fn parse_entry(bytes: &[u8], offset: usize, layout: SpriteLayout) -> Result<(Entry, u32)> {
    let header = read(bytes, offset, HEADER_LEN, "ANM header")?;
    let sprites = u32_at(header, 0)? as usize;
    let scripts = u32_at(header, 4)? as usize;
    let width = u32_at(header, 16)?;
    let height = u32_at(header, 20)?;
    let format = u32_at(header, 24)?;
    let version = u32_at(header, 40)?;
    let pixel_offset = u32_at(header, 48)?;
    let next_offset = u32_at(header, 60)?;
    if sprites > 4096 || scripts > 65_536 {
        return Err(DataError::corrupt(format!(
            "ANM: implausible table sizes ({sprites} sprites, {scripts} scripts)"
        )));
    }

    let sprite_start = offset + HEADER_LEN;
    let sprite_bytes = sprites * layout.stride();
    let table = read(bytes, sprite_start, sprite_bytes, "ANM sprite table")?;
    let mut rects = Vec::with_capacity(sprites);
    for record in table.chunks_exact(layout.stride()) {
        rects.push(SpriteRect {
            id: u32_at(record, 0)? as i32,
            x: f32_at(record, 4)?,
            y: f32_at(record, 8)?,
            width: f32_at(record, 12)?,
            height: f32_at(record, 16)?,
        });
    }

    let script_start = sprite_start + sprite_bytes;
    let script_table = read(bytes, script_start, scripts * SCRIPT_ENTRY_LEN, "ANM script table")?;
    let mut decoded = Vec::with_capacity(scripts);
    for record in script_table.chunks_exact(SCRIPT_ENTRY_LEN) {
        let name = name_of(&record[..SCRIPT_NAME_LEN], offset)?;
        let code_offset = u32_at(record, SCRIPT_NAME_LEN)?;
        let instructions = decode_script(bytes, code_offset as usize)?;
        decoded.push(Script { name, code_offset, instructions });
    }

    let has_data = u16_at(header, 52)?;
    let texture = match (has_data, pixel_offset) {
        (0, _) | (_, 0) => None,
        _ => Some(read_texture_page(bytes, pixel_offset as usize, format)?),
    };

    Ok((
        Entry {
            version,
            width,
            height,
            format,
            pixel_offset,
            sprites: rects,
            scripts: decoded,
            texture,
        },
        next_offset,
    ))
}

/// Bytes of a THTX page header.
pub const TEXTURE_HEADER_LEN: usize = 16;

/// Reads the image page an entry points at.
///
/// The page's own header wins over the entry header for size and format, which
/// `thtx_header_t` allows ("these may be different from the parent entry").
fn read_texture_page(bytes: &[u8], offset: usize, entry_format: u32) -> Result<Image> {
    let header = read(bytes, offset, TEXTURE_HEADER_LEN, "ANM texture header")?;
    if &header[..4] != b"THTX" {
        return Err(DataError::corrupt(format!(
            "ANM: no THTX page where the entry says one is (at {offset})"
        )));
    }
    let format = u32::from(u16_at(header, 6)?);
    let width = u32::from(u16_at(header, 8)?);
    let height = u32::from(u16_at(header, 10)?);
    let size = u32_at(header, 12)? as usize;
    let payload = read(bytes, offset + TEXTURE_HEADER_LEN, size, "ANM texture data")?;
    decode_page(payload, width, height, format, entry_format)
}

/// Decodes a THTX payload: PNG when it says so, raw pixels otherwise.
fn decode_page(payload: &[u8], width: u32, height: u32, format: u32, entry_format: u32) -> Result<Image> {
    if png::is_png(payload) {
        return png::decode(payload);
    }
    // thtk checks `w * h * bpp <= size` only before TH19; a payload smaller than its own
    // declared pixels is corrupt rather than a compressed form we could mistake for raw.
    let bytes_per_pixel = match format {
        1 | 6 => 4,
        3 | 5 => 2,
        7 => 1,
        other => {
            return Err(DataError::corrupt(format!(
                "ANM: texture format {other} (entry format {entry_format}) is not one of \
                 the four the files use, and is not guessed at"
            )))
        }
    };
    let needed = (width as usize) * (height as usize) * bytes_per_pixel;
    if payload.len() < needed {
        return Err(DataError::Truncated("ANM texture pixels"));
    }
    let mut rgba = Vec::with_capacity(needed / bytes_per_pixel * 4);
    match format {
        1 => {
            // BGRA, little-endian bytes.
            for pixel in payload[..needed].chunks_exact(4) {
                rgba.extend_from_slice(&[pixel[2], pixel[1], pixel[0], pixel[3]]);
            }
        }
        6 => rgba.extend_from_slice(&payload[..needed]),
        3 => {
            for pixel in payload[..needed].chunks_exact(2) {
                let value = u16::from_le_bytes([pixel[0], pixel[1]]);
                let r = (value >> 11) & 0x1f;
                let g = (value >> 5) & 0x3f;
                let b = value & 0x1f;
                // Bit replication, so full-scale channels reach 255.
                let expand = |v: u16, bits: u16| (((v << (8 - bits)) | (v >> (2 * bits - 8))) & 0xff) as u8;
                rgba.extend_from_slice(&[expand(r, 5), expand(g, 6), expand(b, 5), 255]);
            }
        }
        5 => {
            // `0xAARRGGBB` as two little-endian bytes.
            for pixel in payload[..needed].chunks_exact(2) {
                let value = u16::from_le_bytes([pixel[0], pixel[1]]);
                let a = (value >> 12) & 0xf;
                let r = (value >> 8) & 0xf;
                let g = (value >> 4) & 0xf;
                let b = value & 0xf;
                rgba.extend_from_slice(&[
                    (r * 17) as u8,
                    (g * 17) as u8,
                    (b * 17) as u8,
                    (a * 17) as u8,
                ]);
            }
        }
        _ => {
            for value in &payload[..needed] {
                rgba.extend_from_slice(&[*value, *value, *value, 255]);
            }
        }
    }
    Ok(Image { width, height, rgba })
}

/// Decodes instructions until the end sentinel (`opcode 0`, no arguments, no delay).
fn decode_script(bytes: &[u8], start: usize) -> Result<Vec<Instruction>> {
    let mut instructions = Vec::new();
    let mut offset = start;
    loop {
        let header = read(bytes, offset, INSTRUCTION_HEADER, "ANM instruction")?;
        let opcode = u16_at(header, 0)?;
        let length = u16_at(header, 2)? as usize;
        let time = u16_at(header, 4)? as i16;
        let mask = u16_at(header, 6)?;
        if length < INSTRUCTION_HEADER || length % 4 != 0 {
            return Err(DataError::corrupt(format!(
                "ANM: instruction at {offset} declares a length of {length} bytes"
            )));
        }
        let body = read(bytes, offset + INSTRUCTION_HEADER, length - INSTRUCTION_HEADER, "ANM instruction arguments")?;
        let args = body
            .chunks_exact(4)
            .map(|chunk| u32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]))
            .collect();
        instructions.push(Instruction { time, opcode, mask, args });
        offset += length;
        if opcode == 0 && length == INSTRUCTION_HEADER && time == 0 {
            return Ok(instructions);
        }
        if instructions.len() > 65_536 {
            return Err(DataError::corrupt("ANM: a script never ends"));
        }
    }
}

/// A script name: NUL-padded, and required to be printable rather than whatever bytes
/// happen to sit at that offset when the wrong sprite width was assumed.
fn name_of(raw: &[u8], entry_offset: usize) -> Result<String> {
    let end = raw.iter().position(|byte| *byte == 0).unwrap_or(raw.len());
    let text = std::str::from_utf8(&raw[..end]).map_err(|_| {
        DataError::corrupt(format!("ANM: script name at {entry_offset} is not text"))
    })?;
    if text.is_empty() || !text.chars().all(|c| c.is_ascii_graphic() || c == ' ') {
        return Err(DataError::corrupt(format!(
            "ANM: script name at {entry_offset} is not text"
        )));
    }
    Ok(text.to_string())
}

fn read<'a>(bytes: &'a [u8], offset: usize, len: usize, what: &'static str) -> Result<&'a [u8]> {
    let end = offset
        .checked_add(len)
        .ok_or_else(|| DataError::corrupt(format!("{what}: offset overflows")))?;
    bytes
        .get(offset..end)
        .ok_or_else(|| DataError::Truncated(what))
}

fn u32_at(bytes: &[u8], offset: usize) -> Result<u32> {
    let chunk = read(bytes, offset, 4, "ANM field")?;
    Ok(u32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]))
}

fn u16_at(bytes: &[u8], offset: usize) -> Result<u16> {
    let chunk = read(bytes, offset, 2, "ANM field")?;
    Ok(u16::from_le_bytes([chunk[0], chunk[1]]))
}

fn f32_at(bytes: &[u8], offset: usize) -> Result<f32> {
    Ok(f32::from_bits(u32_at(bytes, offset)?))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Builds a file by hand from the documented fields, so the reader is never checked
    /// against itself.
    fn build(layout: SpriteLayout, sprites: &[(i32, [f32; 4])], scripts: &[(&str, Vec<(i16, u16, u16, Vec<u32>)>)]) -> Vec<u8> {
        build_with_texture(layout, sprites, scripts, None)
    }

    /// The same, plus an optional THTX page: `(format, width, height, payload)`.
    fn build_with_texture(
        layout: SpriteLayout,
        sprites: &[(i32, [f32; 4])],
        scripts: &[(&str, Vec<(i16, u16, u16, Vec<u32>)>)],
        texture: Option<(u16, u16, u16, Vec<u8>)>,
    ) -> Vec<u8> {
        let mut code = Vec::new();
        let mut offsets = Vec::new();
        for (_, instructions) in scripts {
            offsets.push(code.len() as u32);
            for (time, opcode, mask, args) in instructions {
                let length = (INSTRUCTION_HEADER + args.len() * 4) as u16;
                code.extend_from_slice(&opcode.to_le_bytes());
                code.extend_from_slice(&length.to_le_bytes());
                code.extend_from_slice(&time.to_le_bytes());
                code.extend_from_slice(&mask.to_le_bytes());
                for arg in args {
                    code.extend_from_slice(&arg.to_le_bytes());
                }
            }
            // the end sentinel
            code.extend_from_slice(&0u16.to_le_bytes());
            code.extend_from_slice(&(INSTRUCTION_HEADER as u16).to_le_bytes());
            code.extend_from_slice(&0i16.to_le_bytes());
            code.extend_from_slice(&0u16.to_le_bytes());
        }

        let table_start = HEADER_LEN + sprites.len() * layout.stride() + scripts.len() * SCRIPT_ENTRY_LEN;
        let mut out = vec![0u8; HEADER_LEN];
        out[0..4].copy_from_slice(&(sprites.len() as u32).to_le_bytes());
        out[4..8].copy_from_slice(&(scripts.len() as u32).to_le_bytes());
        out[16..20].copy_from_slice(&256u32.to_le_bytes());
        out[20..24].copy_from_slice(&256u32.to_le_bytes());
        out[24..28].copy_from_slice(&1u32.to_le_bytes()); // BGRA8888
        out[40..44].copy_from_slice(&8u32.to_le_bytes()); // version
        for (id, rect) in sprites {
            let mut record = vec![0u8; layout.stride()];
            record[0..4].copy_from_slice(&(*id as u32).to_le_bytes());
            for (index, value) in rect.iter().enumerate() {
                record[4 + index * 4..8 + index * 4].copy_from_slice(&value.to_le_bytes());
            }
            out.extend_from_slice(&record);
        }
        for (index, (name, _)) in scripts.iter().enumerate() {
            let mut record = vec![0u8; SCRIPT_ENTRY_LEN];
            record[..name.len()].copy_from_slice(name.as_bytes());
            record[SCRIPT_NAME_LEN..].copy_from_slice(&(table_start as u32 + offsets[index]).to_le_bytes());
            out.extend_from_slice(&record);
        }
        out.extend_from_slice(&code);
        if let Some((format, width, height, payload)) = texture {
            let at = out.len() as u32;
            out[48..52].copy_from_slice(&at.to_le_bytes());
            out[52..54].copy_from_slice(&1u16.to_le_bytes());
            out.extend_from_slice(b"THTX");
            out.extend_from_slice(&0u16.to_le_bytes());
            out.extend_from_slice(&format.to_le_bytes());
            out.extend_from_slice(&width.to_le_bytes());
            out.extend_from_slice(&height.to_le_bytes());
            out.extend_from_slice(&(payload.len() as u32).to_le_bytes());
            out.extend_from_slice(&payload);
        }
        out
    }

    #[test]
    fn a_classic_entry_parses_its_sprites_and_scripts() {
        let bytes = build(
            SpriteLayout::Classic,
            &[(0, [1.0, 2.0, 32.0, 48.0]), (7, [64.0, 0.0, 16.0, 16.0])],
            &[("idle", vec![(0, 300, 0, vec![7])])],
        );
        let anm = Anm::parse(&bytes).unwrap();
        assert_eq!(anm.layout, SpriteLayout::Classic);
        assert_eq!(anm.entries.len(), 1);
        let entry = &anm.entries[0];
        assert_eq!((entry.width, entry.height, entry.format, entry.version), (256, 256, 1, 8));
        assert_eq!(
            entry.sprites[1],
            SpriteRect { id: 7, x: 64.0, y: 0.0, width: 16.0, height: 16.0 }
        );
        assert_eq!(entry.scripts[0].name, "idle");
    }

    #[test]
    fn both_sprite_record_widths_are_told_apart_by_the_file() {
        let sprites = [(0, [0.0, 0.0, 8.0, 8.0])];
        let scripts = [("loop", vec![(1, 300, 0, vec![0])])];
        let classic = Anm::parse(&build(SpriteLayout::Classic, &sprites, &scripts)).unwrap();
        let th19 = Anm::parse(&build(SpriteLayout::Th19, &sprites, &scripts)).unwrap();
        assert_eq!(classic.layout, SpriteLayout::Classic);
        assert_eq!(th19.layout, SpriteLayout::Th19);
        assert_eq!(th19.entries[0].scripts[0].name, "loop");
    }

    #[test]
    fn instructions_keep_their_time_opcode_mask_and_arguments() {
        let bytes = build(
            SpriteLayout::Th19,
            &[],
            &[("shot", vec![
                (0, 300, 0, vec![12]),
                (4, 400, 0b10, vec![1.5f32.to_bits(), 2.5f32.to_bits()]),
                (2, 6, 0, vec![30]),
            ])],
        );
        let anm = Anm::parse(&bytes).unwrap();
        let instructions = &anm.entries[0].scripts[0].instructions;
        assert_eq!(instructions.len(), 4, "three instructions and the sentinel");
        assert_eq!(instructions[0].int(0), Some(12));
        assert_eq!(instructions[1].float(0), Some(1.5));
        assert_eq!(instructions[1].float(1), Some(2.5));
        assert!(instructions[1].is_variable(1), "the mask's second bit is set");
        assert!(!instructions[1].is_variable(0));
        assert_eq!(instructions[2].int(0), Some(30));
        assert_eq!(instructions[3].opcode, 0, "the sentinel ends the script");
        assert!(instructions[3].args.is_empty());
    }


    #[test]
    fn a_bgra_page_is_decoded_and_lines_up_with_the_sprite_table() {
        // A 2x2 page: red, green / blue, white, stored as BGRA.
        let page: Vec<u8> = vec![
            0, 0, 255, 255, // red
            0, 255, 0, 128, // half-transparent green
            255, 0, 0, 255, // blue
            255, 255, 255, 0, // fully transparent white
        ];
        let bytes = build_with_texture(
            SpriteLayout::Th19,
            &[(0, [0.0, 0.0, 1.0, 1.0]), (1, [1.0, 0.0, 1.0, 1.0])],
            &[("page", vec![(0, 300, 0, vec![0])])],
            Some((1, 2, 2, page)),
        );
        let anm = Anm::parse(&bytes).unwrap();
        let texture = anm.entries[0].texture.as_ref().expect("the page is there");
        assert_eq!((texture.width, texture.height), (2, 2));
        assert_eq!(texture.pixel(0, 0), [255, 0, 0, 255]);
        assert_eq!(texture.pixel(1, 0), [0, 255, 0, 128]);
        assert_eq!(texture.pixel(0, 1), [0, 0, 255, 255]);
        assert_eq!(texture.pixel(1, 1)[3], 0);
        // The sprite rect is in page pixels, so the second sprite starts at x = 1.
        let sprite = anm.entries[0].sprites[1];
        assert_eq!(texture.pixel(sprite.x as u32, sprite.y as u32), [0, 255, 0, 128]);
    }

    #[test]
    fn an_argb4444_page_is_expanded_to_eight_bit_channels() {
        // 0xF00F: alpha 15, red 0, green 0, blue 15.
        let bytes = build_with_texture(
            SpriteLayout::Th19,
            &[],
            &[("a", vec![])],
            Some((5, 1, 1, 0xF00Fu16.to_le_bytes().to_vec())),
        );
        let anm = Anm::parse(&bytes).unwrap();
        let pixel = anm.entries[0].texture.as_ref().unwrap().pixel(0, 0);
        assert_eq!(pixel, [0, 0, 255, 255]);
    }

    #[test]
    fn an_rgb565_page_is_expanded_to_eight_bit_channels() {
        // 0xF800 is full red, 0x07E0 full green.
        let mut page = 0xF800u16.to_le_bytes().to_vec();
        page.extend_from_slice(&0x07E0u16.to_le_bytes());
        let bytes = build_with_texture(SpriteLayout::Th19, &[], &[("a", vec![])], Some((3, 2, 1, page)));
        let anm = Anm::parse(&bytes).unwrap();
        let texture = anm.entries[0].texture.as_ref().unwrap();
        assert_eq!(texture.pixel(0, 0), [255, 0, 0, 255]);
        assert_eq!(texture.pixel(1, 0), [0, 255, 0, 255]);
    }

    #[test]
    fn a_png_page_from_th19_is_decoded_by_the_png_reader() {
        let png = crate::png::tests::fixture_rgba(2, 2);
        let bytes = build_with_texture(
            SpriteLayout::Th19,
            &[],
            &[("a", vec![])],
            // The THTX header's own size/format are not consulted for a PNG payload.
            Some((0, 0, 0, png)),
        );
        let anm = Anm::parse(&bytes).unwrap();
        let texture = anm.entries[0].texture.as_ref().expect("the page is there");
        assert_eq!((texture.width, texture.height), (2, 2));
    }

    #[test]
    fn a_page_that_is_not_thtx_and_a_format_nobody_guesses_are_both_refused_by_name() {
        let mut bytes = build_with_texture(SpriteLayout::Th19, &[], &[("a", vec![])], Some((1, 1, 1, vec![0, 0, 0, 255])));
        let thtx = u32_at(&bytes, 48).unwrap() as usize;
        bytes[thtx..thtx + 4].copy_from_slice(b"XXXX");
        let error = Anm::parse(&bytes).unwrap_err().to_string();
        assert!(error.contains("THTX"), "{error}");

        let bytes = build_with_texture(SpriteLayout::Th19, &[], &[("a", vec![])], Some((9, 1, 1, vec![0, 0, 0, 0])));
        let error = Anm::parse(&bytes).unwrap_err().to_string();
        assert!(error.contains('9'), "the format number is named: {error}");
    }

    #[test]
    fn an_entry_chain_is_followed_to_its_end() {
        let mut first = build(SpriteLayout::Classic, &[], &[("a", vec![(0, 6, 0, vec![1])])]);
        let second = build(SpriteLayout::Classic, &[], &[("b", vec![(0, 6, 0, vec![2])])]);
        let second_offset = first.len() as u32;
        first[60..64].copy_from_slice(&second_offset.to_le_bytes());
        first.extend_from_slice(&second);
        let anm = Anm::parse(&first).unwrap();
        assert_eq!(anm.entries.len(), 2);
        assert_eq!(anm.entries[0].scripts[0].name, "a");
        assert_eq!(anm.entries[1].scripts[0].name, "b");
    }

    #[test]
    fn an_entry_chain_that_points_back_at_itself_is_refused_instead_of_looping() {
        let mut first = build(SpriteLayout::Classic, &[], &[("a", vec![])]);
        let mut second = build(SpriteLayout::Classic, &[], &[("b", vec![])]);
        // The second entry points at itself: nothing in the file ends the chain, so only
        // the guard stops the reader.
        let second_offset = first.len() as u32;
        second[60..64].copy_from_slice(&second_offset.to_le_bytes());
        first[60..64].copy_from_slice(&second_offset.to_le_bytes());
        first.extend_from_slice(&second);
        let error = Anm::parse(&first).unwrap_err().to_string();
        assert!(error.contains("does not end"), "{error}");
    }

    #[test]
    fn a_truncated_file_is_refused_with_the_part_that_is_missing() {
        let bytes = build(SpriteLayout::Th19, &[(0, [0.0, 0.0, 4.0, 4.0])], &[("x", vec![(0, 6, 0, vec![1])])]);
        let error = Anm::parse(&bytes[..20]).unwrap_err().to_string();
        assert!(error.contains("ANM"), "{error}");
    }

    #[test]
    fn an_implausible_table_size_is_refused_rather_than_allocated() {
        let mut bytes = build(SpriteLayout::Classic, &[], &[]);
        bytes[0..4].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(Anm::parse(&bytes).is_err());
    }
}
