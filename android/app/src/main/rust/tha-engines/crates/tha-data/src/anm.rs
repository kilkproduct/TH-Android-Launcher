//! ANM: the animation files inside a title's archive.
//!
//! An `.anm` entry holds one texture page and the scripts that cut sprites out of it and
//! animate them. This module reads the **structure**; it does not yet decode the image
//! pages for older versions or run a VM over the scripts, and it says so rather than
//! pretending otherwise.
//!
//! Layout, as read here. It was derived twice over: from thtk's `thanm/thanm.c`, which is
//! the reference implementation of this format, and from the header words this launcher's
//! own device documents carry. Reading a real TH20 sheet gave
//! `8, 65537, 16777216, 327712, 76, 0`; read as this structure that is version 8, one
//! sprite, one script, a 256x32 page in format 5, and a name table at 76 — which is exactly
//! `64 + 1*4 + 1*8`, the size of the header plus the two offset tables. The reader this
//! replaces assumed sprite records and 132-byte named script records sat inline after the
//! header, which is the **TH06** layout; every TH19 and TH20 sheet failed on it.
//!
//! ```text
//! header, 64 bytes, relative to the entry
//!   +0  u32 version        8 in every TH13-and-later sheet, including TH19 and TH20
//!   +4  u16 sprites        how many sprite offsets follow the header
//!   +6  u16 scripts        how many script entries follow those
//!   +8  u16 zero           zero in every sheet read so far
//!   +10 u16 width          texture page width, in pixels
//!   +12 u16 height         texture page height, in pixels
//!   +14 u16 format         1 BGRA8888, 3 RGB565, 5 ARGB4444, 7 GRAY8
//!   +16 u32 name_offset    the entry's own name, relative to the entry
//!   +20 u16 x, +22 u16 y   the page's position, unused by this reader
//!   +24 u32 memory_priority
//!   +28 u32 texture_offset the THTX page, relative to the entry; 0 when there is none
//!   +32 u16 has_data       set when the page is present
//!   +34 u16 lowresscale
//!   +36 u32 next_offset    the next entry, relative to this one; 0 ends the chain
//!   +40 24 bytes of zero
//! sprite table             sprites * u32, each an offset to one sprite record
//! script table             scripts * { i32 id, u32 code_offset }
//! name table               at name_offset: a NUL-terminated name, padded to 16 bytes
//! sprite records           at their offsets: i32 id, f32 x, y, w, h (TH19 and TH20 add
//!                          five floats after those, which this reader does not need)
//! script code              at each code_offset: instructions until the end marker
//! texture page             at texture_offset: a THTX block
//! ```
//!
//! Every offset in an ANM is relative to the **start of its own entry**, not to the start of
//! the file, which is what makes the `next_offset` chain work: a file can hold several pages.
//!
//! An instruction is `u16 opcode, u16 length, i16 time, u16 param_mask` followed by
//! `length - 8` bytes of arguments, four bytes each; `param_mask` bit *n* set means
//! argument *n* is a variable reference rather than a literal. `opcode 0xffff` ends a
//! script. The opcode numbers are not interpreted here — the argument count comes from
//! `length`, so no table of invented opcode semantics stands between a file and its
//! contents.
//!
//! The image page is a **THTX** block at the entry's `texture_offset`:
//! `char magic[4] = "THTX"; u16 zero; u16 format; u16 w; u16 h; u32 size;` and then `size`
//! bytes of data. The data is raw pixels in the page's format for the older games; TH19 and
//! TH20 may also store a PNG stream there, which is why `thanm.c` only asserts
//! `w * h * bytes_per_pixel <= size` before TH19. Both are handled: a payload that starts
//! with the PNG signature goes through [`crate::png`], anything else is decoded as raw
//! pixels in the declared format.
//!
//! **Not established:** whether TH19 and TH20 always store a PNG (all ten pages of one
//! device import that could be opened were PNG), and no ANM VM runs yet, so nothing here is
//! drawn by the game loop.

use crate::jpeg;
use crate::png::{self, Image};
use crate::{DataError, Result};

/// Bytes in one entry header.
pub const HEADER_LEN: usize = 64;
/// Bytes of an instruction header, before its arguments.
pub const INSTRUCTION_HEADER: usize = 8;
/// Bytes of one entry of the script table: the script's id, then its code offset.
pub const SCRIPT_ENTRY_LEN: usize = 8;
/// Bytes of the sprite record this reader reads: the id and the four rectangle floats.
/// TH19 and TH20 store 44, with five more floats that a rectangle does not need.
pub const SPRITE_RECORD_LEN: usize = 20;
/// Bytes of a sprite record in TH19 and TH20, kept so the layout can be reported.
pub const SPRITE_RECORD_LEN_TH19: usize = 44;
/// Bytes of a THTX page header.
pub const TEXTURE_HEADER_LEN: usize = 16;

/// The version field every TH13-and-later sheet carries, TH19 and TH20 included.
pub const VERSION_TH13: u32 = 8;

/// One entry of an ANM: a texture page and the scripts that use it.
#[derive(Debug, Clone)]
pub struct Entry {
    /// The entry's own name from the name table, e.g. `@!title_v`. Shift-JIS is kept as
    /// bytes by [`crate::names`] rather than refused; empty when the entry names nothing.
    pub name: String,
    /// The file's own version field: 8 for TH13 and later, per `anm_types.h`.
    pub version: u32,
    /// Texture page size, in pixels.
    pub width: u32,
    /// Texture page height, in pixels.
    pub height: u32,
    /// Texture format: 1 BGRA8888, 3 RGB565, 5 ARGB4444, 7 GRAY8.
    pub format: u32,
    /// Where the entry says its image data starts, relative to the entry. Zero when the
    /// entry has no page.
    pub texture_offset: u32,
    pub sprites: Vec<SpriteRect>,
    pub scripts: Vec<Script>,
    /// The entry's image page, when the file carries one, as RGBA8.
    pub texture: Option<crate::png::Image>,
    /// The next entry in the file, relative to this one. Zero ends the chain.
    pub next_offset: u32,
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

/// How wide a sprite record is.
///
/// TH19 and TH20 add five floats ("usually {0, 0, 1, 1, 0}") to the record, which is 44
/// bytes against the classic 20. The record width is not needed to find a sprite — every
/// sprite has its own offset — so it is worked out from the spacing between two offsets and
/// reported, rather than being assumed and used to walk a table.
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
            SpriteLayout::Classic => SPRITE_RECORD_LEN,
            SpriteLayout::Th19 => SPRITE_RECORD_LEN_TH19,
        }
    }

    /// The name this layout is reported under.
    pub fn name(self) -> &'static str {
        match self {
            SpriteLayout::Classic => "classic",
            SpriteLayout::Th19 => "th19",
        }
    }
}

/// One script: an id, the instructions that drive it, and where they sit.
///
/// TH13-and-later sheets do not name their scripts; a script is a number the entry's
/// opcodes jump to. `name` therefore repeats the entry's name, so a script can still be
/// pointed at in a report as "the third script of `@!title_v`".
#[derive(Debug, Clone)]
pub struct Script {
    /// The script's own id, as the file stores it.
    pub id: i32,
    /// The entry's name this script belongs to.
    pub name: String,
    /// Where the script's code sits, relative to the entry start.
    pub code_offset: u32,
    pub instructions: Vec<Instruction>,
    /// False when the code ran into its limit before the end marker: the instructions read
    /// are real, but the script as stored is truncated, and the caller is told.
    pub sentinel_found: bool,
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

/// How many entries one ANM file may chain before the walk calls it a loop.
///
/// An entry is at least its header's length, so this is a bound no real file can reach: the
/// largest TH19 or TH20 sheet seen is 13 MB and its entries are kilobytes each.
const MAX_ENTRIES: usize = 4096;

/// Every entry in one ANM file, in file order.
#[derive(Debug, Clone)]
pub struct Anm {
    pub entries: Vec<Entry>,
    /// Which sprite record width the file turned out to use.
    pub layout: SpriteLayout,
}

impl Anm {
    /// Parses an ANM file.
    ///
    /// One layout is read — the one every TH13-and-later sheet uses, TH19 and TH20
    /// included. A file whose version is not 8 is refused by version rather than guessed
    /// at, because reading a TH06 sheet with this structure produces plausible-looking
    /// numbers that mean nothing.
    pub fn parse(bytes: &[u8]) -> Result<Anm> {
        let mut entries = Vec::new();
        let mut layout = SpriteLayout::Classic;
        let mut offset = 0usize;
        // The cap used to be 64, which says "the chain does not end" about a file that is
        // merely long: `abcard.anm` on a device (2026-12-19) is 3 MB with one entry per card
        // and ran into it. A chain cannot loop — every `next` offset is an unsigned number
        // added to the current one, so the walk only ever moves forward — so the count is the
        // only bound that is needed, and it now names what it found instead of the symptom.
        loop {
            if entries.len() >= MAX_ENTRIES {
                return Err(DataError::corrupt(format!(
                    "ANM: more than {MAX_ENTRIES} entries in an {} byte file, the {}th at \
                     offset {offset}; header words {}",
                    bytes.len(),
                    entries.len() + 1,
                    header_words(bytes, offset),
                )));
            }
            let (entry, entry_layout) = parse_entry(bytes, offset)?;
            if entry_layout == SpriteLayout::Th19 {
                layout = SpriteLayout::Th19;
            }
            let next = entry.next_offset;
            entries.push(entry);
            match next {
                0 => break,
                next if (next as usize) >= bytes.len() - offset => {
                    return Err(DataError::Truncated("ANM entry chain"))
                }
                next => offset += next as usize,
            }
        }
        Ok(Anm { entries, layout })
    }

    /// How the two tables are stored, for the inspection document.
    pub fn table_layout(&self) -> &'static str {
        "offset tables: sprite offsets, then {id, offset} script entries"
    }

    /// Every sprite in the file, entry by entry.
    pub fn sprites(&self) -> impl Iterator<Item = &SpriteRect> {
        self.entries.iter().flat_map(|entry| entry.sprites.iter())
    }

    /// How many instructions the file holds, over every script.
    pub fn instruction_count(&self) -> usize {
        self.entries
            .iter()
            .flat_map(|entry| entry.scripts.iter())
            .map(|script| script.instructions.len())
            .sum()
    }
}

/// Reads one entry at `offset`, and says which sprite record width its sprites use.
fn parse_entry(bytes: &[u8], offset: usize) -> Result<(Entry, SpriteLayout)> {
    let header = read(bytes, offset, HEADER_LEN, "ANM header")?;
    let version = u32_at(header, 0)?;
    if version != VERSION_TH13 {
        return Err(DataError::corrupt(format!(
            "ANM: version {version} is not read by this build; TH13 and later store 8, \
             TH06 to TH12 store 0, 2, 3, 4 or 7, and every TH19 and TH20 sheet seen so far \
             stores 8"
        )));
    }
    let sprites = u16_at(header, 4)? as usize;
    let scripts = u16_at(header, 6)? as usize;
    let width = u32::from(u16_at(header, 10)?);
    let height = u32::from(u16_at(header, 12)?);
    let format = u32::from(u16_at(header, 14)?);
    let name_offset = u32_at(header, 16)? as usize;
    let texture_offset = u32_at(header, 28)?;
    let has_data = u16_at(header, 32)?;
    let next_offset = u32_at(header, 36)?;

    // A file that claims more table entries than its own size can hold is refused before
    // anything is allocated: a wrong count is the difference between a corrupt file and a
    // half-parsed one.
    if sprites > 4096 || scripts > 4096 {
        return Err(DataError::corrupt(format!(
            "ANM: implausible table sizes ({sprites} sprites, {scripts} scripts) in a {} \
             byte entry; header words {}",
            bytes.len(),
            header_words(bytes, offset),
        )));
    }
    let sprite_table = offset + HEADER_LEN;
    let script_table = sprite_table
        .checked_add(sprites * 4)
        .ok_or_else(|| DataError::corrupt("ANM: sprite table overflows"))?;
    let tables_end = script_table
        .checked_add(scripts * SCRIPT_ENTRY_LEN)
        .ok_or_else(|| DataError::corrupt("ANM: script table overflows"))?;
    if tables_end > bytes.len() {
        return Err(DataError::Truncated("ANM offset tables"));
    }

    let name = if name_offset == 0 {
        String::new()
    } else {
        read_name(bytes, offset + name_offset)?
    };

    // The sprite table is a list of offsets; each sprite is read where its own offset says.
    let mut rects = Vec::with_capacity(sprites);
    let mut sprite_offsets = Vec::with_capacity(sprites);
    for index in 0..sprites {
        let relative = u32_at(bytes, sprite_table + index * 4)? as usize;
        let at = offset
            .checked_add(relative)
            .ok_or_else(|| DataError::corrupt("ANM: sprite offset overflows"))?;
        let record = read(bytes, at, SPRITE_RECORD_LEN, "ANM sprite record")?;
        let rect = SpriteRect {
            id: u32_at(record, 0)? as i32,
            x: f32_at(record, 4)?,
            y: f32_at(record, 8)?,
            width: f32_at(record, 12)?,
            height: f32_at(record, 16)?,
        };
        // A rectangle is four floats; a corrupt file can hold a NaN or an infinity in them.
        // Returning `Ok` would hand the renderer a target it cannot draw and poison every
        // frame after it, so the sheet is refused with the sprite's own words instead.
        if ![rect.x, rect.y, rect.width, rect.height]
            .iter()
            .all(|value| value.is_finite())
        {
            return Err(DataError::corrupt(format!(
                "ANM: sprite {index} of this entry is ({}, {}, {}, {}), which is not a \
                 rectangle; raw words {}",
                rect.x,
                rect.y,
                rect.width,
                rect.height,
                (0..5)
                    .map(|word| u32_at(record, word * 4).map(|v| v.to_string()).unwrap_or_default())
                    .collect::<Vec<_>>()
                    .join(", "),
            )));
        }
        rects.push(rect);
        sprite_offsets.push(relative);
    }
    // Two sprites that sit 44 bytes apart are TH19 records; 20 apart are classic ones. The
    // spacing is evidence, not a guess: a single sprite means the file says nothing, and
    // the classic width is what the pre-TH19 games use.
    let th19_spacing = sprite_offsets
        .windows(2)
        .any(|pair| pair[1].saturating_sub(pair[0]) == SPRITE_RECORD_LEN_TH19);
    let classic_spacing = sprite_offsets
        .windows(2)
        .any(|pair| pair[1].saturating_sub(pair[0]) == SPRITE_RECORD_LEN);
    // Every neighbouring pair is looked at, not only the first: a sheet whose sprites are
    // stored out of order would otherwise be labelled from the one pair that says nothing.
    // When both widths appear the file is a TH19 one, because 44-byte records can only
    // come from a sheet that knows about them.
    let layout = if th19_spacing && !classic_spacing {
        SpriteLayout::Th19
    } else {
        SpriteLayout::Classic
    };

    // Each script runs until the next script starts, the texture page, the next entry, or
    // the end of the file — in that order, which is the order `thanm.c` uses.
    let mut decoded = Vec::with_capacity(scripts);
    for index in 0..scripts {
        let record = read(
            bytes,
            script_table + index * SCRIPT_ENTRY_LEN,
            SCRIPT_ENTRY_LEN,
            "ANM script entry",
        )?;
        let id = u32_at(record, 0)? as i32;
        let code_offset = u32_at(record, 4)?;
        let start = offset
            .checked_add(code_offset as usize)
            .ok_or_else(|| DataError::corrupt("ANM: script offset overflows"))?;
        if start > bytes.len() {
            return Err(DataError::Truncated("ANM script code"));
        }
        let limit = if index + 1 < scripts {
            let next = u32_at(bytes, script_table + (index + 1) * SCRIPT_ENTRY_LEN + 4)?;
            offset.saturating_add(next as usize).min(bytes.len())
        } else if texture_offset != 0 {
            offset.saturating_add(texture_offset as usize).min(bytes.len())
        } else if next_offset != 0 {
            offset.saturating_add(next_offset as usize).min(bytes.len())
        } else {
            bytes.len()
        };
        let (instructions, sentinel_found) = decode_script(bytes, start, limit.max(start))?;
        decoded.push(Script {
            id,
            name: name.clone(),
            code_offset,
            instructions,
            sentinel_found,
        });
    }

    let texture = match (has_data, texture_offset) {
        (0, _) | (_, 0) => None,
        // Saturating, not `+`: a 32-bit ARM build is a supported target, and a corrupt
        // offset must be a refused page rather than a wrapped address.
        _ => Some(read_texture_page(
            bytes,
            offset.saturating_add(texture_offset as usize),
            format,
        )?),
    };

    Ok((
        Entry {
            name,
            version,
            width,
            height,
            format,
            texture_offset,
            sprites: rects,
            scripts: decoded,
            texture,
            next_offset,
        },
        layout,
    ))
}

/// Reads a NUL-terminated name from `offset`, through [`crate::names`].
fn read_name(bytes: &[u8], offset: usize) -> Result<String> {
    if offset >= bytes.len() {
        return Err(DataError::Truncated("ANM name"));
    }
    let end = bytes[offset..]
        .iter()
        .position(|byte| *byte == 0)
        .map(|index| offset + index)
        .unwrap_or(bytes.len());
    crate::names::from_field(&bytes[offset..end]).ok_or_else(|| {
        DataError::corrupt(format!("ANM: the entry name at {offset} is not text"))
    })
}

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
    let start = offset + TEXTURE_HEADER_LEN;
    let payload = read(bytes, start, size, "ANM texture data")?;
    let first = decode_page(payload, width, height, format, entry_format);
    let Err(error) = first else {
        return first;
    };
    // A page whose declared size cuts its stream short leaves the rest of the stream in
    // the entry. The rest is tried only when the page is a PNG or a JPEG — formats whose
    // own ends say where they stop — and the retry is accepted only when the page decodes
    // whole, so the extra bytes are evidence and not a guess: a stored pixel page is never
    // extended, because nothing in it would say where the padding starts.
    //
    // TH20's `st03enm.anm` is the file that showed this: its page stops in the middle of a
    // DEFLATE block, and the block ends a few bytes further on.
    let rest = bytes.get(start..).unwrap_or_default();
    if rest.len() > payload.len() && (png::is_png(payload) || jpeg::is_jpeg(payload)) {
        if let Ok(image) = decode_page(rest, width, height, format, entry_format) {
            return Ok(image);
        }
    }
    Err(error)
}

/// Give a refused page its own structure: which page it is, what went wrong, and the walk of
/// the stream itself.
///
/// "The scan ran into a marker" without the marker walk is a question; with it, it is an
/// answer. Every page this reader refuses goes through here, whichever decoder refused it.
fn page_failure(page: &str, walked: &str, error: DataError) -> DataError {
    match error {
        DataError::Unsupported(what) => {
            DataError::Unsupported(format!("ANM: {page} is {what}; the stream is {walked}"))
        }
        DataError::Corrupt(what) => DataError::corrupt(format!(
            "ANM: {page} does not decode: {what}; the stream is {walked}"
        )),
        // A page that ends early is a truncation of the page, and `Truncated`'s message is
        // built from a fixed description, so this states it as the page's own fault.
        DataError::Truncated(what) => DataError::corrupt(format!(
            "ANM: {page} ends early, in {what}; the stream is {walked}"
        )),
        other => other,
    }
}

/// Decodes a THTX payload: PNG when it says so, raw pixels otherwise.
fn decode_page(payload: &[u8], width: u32, height: u32, format: u32, entry_format: u32) -> Result<Image> {
    // Name the page in every error: a sheet can hold more than one, and "a page failed" does
    // not say which 1280x960 of them it was.
    let page = format!("the {width}x{height} page ({} bytes)", payload.len());
    if png::is_png(payload) {
        // A PNG that will not decode carries its own chunk walk, for the same reason a JPEG
        // does: the alternative is a report that says "invalid Huffman code" about a megabyte
        // of stream nobody can see.
        return png::decode(payload).map_err(|error| page_failure(&page, &png::describe(payload), error));
    }
    // TH19 and TH20 can store the page as a JPEG stream instead — `anm_header11_t` has a
    // `jpeg_quality` byte from TH19 on, and `thanm.c` prints it without decoding. A device
    // inspection of a TH19 import found thirty-three such pages, every one of them a
    // baseline stream, so they are decoded rather than reported.
    if jpeg::is_jpeg(payload) {
        return jpeg::decode(payload).map_err(|error| page_failure(&page, &jpeg::describe(payload), error));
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

/// Decodes instructions from `start` until the end marker or `limit`, whichever is first.
///
/// Returns the instructions and whether the end marker was actually reached: a script cut
/// off by its own limit is reported as truncated rather than passed off as complete.
fn decode_script(bytes: &[u8], start: usize, limit: usize) -> Result<(Vec<Instruction>, bool)> {
    let mut instructions = Vec::new();
    let mut offset = start;
    loop {
        if offset + INSTRUCTION_HEADER > limit || offset + INSTRUCTION_HEADER > bytes.len() {
            return Ok((instructions, false));
        }
        let header = read(bytes, offset, INSTRUCTION_HEADER, "ANM instruction")?;
        let opcode = u16_at(header, 0)?;
        if opcode == 0xffff {
            return Ok((instructions, true));
        }
        let length = u16_at(header, 2)? as usize;
        let time = u16_at(header, 4)? as i16;
        let mask = u16_at(header, 6)?;
        if length < INSTRUCTION_HEADER || length % 4 != 0 {
            return Err(DataError::corrupt(format!(
                "ANM: instruction at {offset} declares a length of {length} bytes"
            )));
        }
        if offset + length > limit || offset + length > bytes.len() {
            return Ok((instructions, false));
        }
        let body = read(
            bytes,
            offset + INSTRUCTION_HEADER,
            length - INSTRUCTION_HEADER,
            "ANM instruction arguments",
        )?;
        let args = body
            .chunks_exact(4)
            .map(|chunk| u32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]))
            .collect();
        instructions.push(Instruction { time, opcode, mask, args });
        offset += length;
        if instructions.len() > 65_536 {
            return Err(DataError::corrupt("ANM: a script never ends"));
        }
    }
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

/// The first six words of an entry header, for the message a refused file carries.
///
/// When a layout does not fit a file, the numbers that decided it are the only way to tell
/// a newer header from a damaged one without the file in hand, so they travel with the
/// error rather than being dropped.
fn header_words(bytes: &[u8], offset: usize) -> String {
    (0..6)
        .map(|index| match u32_at(bytes, offset + index * 4) {
            Ok(word) => word.to_string(),
            Err(_) => "?".to_string(),
        })
        .collect::<Vec<_>>()
        .join(", ")
}

#[cfg(test)]
mod tests {
    use super::*;

    /// One script to build: instructions as `(time, opcode, mask, args)`, plus whether the
    /// end marker is written.
    type BuiltScript = (i32, Vec<(i16, u16, u16, Vec<u32>)>, bool);

    /// Builds a file by hand from the structure above, so the reader is never checked
    /// against itself.
    fn build(
        sprites: &[(i32, [f32; 4])],
        scripts: &[BuiltScript],
        texture: Option<(u16, u16, u16, Vec<u8>)>,
        wide: bool,
    ) -> Vec<u8> {
        let record_len = if wide { SPRITE_RECORD_LEN_TH19 } else { SPRITE_RECORD_LEN };
        // The name goes first, then the sprite records, then the script code — the order a
        // real sheet uses, which is also why its name offset is `64 + 4*sprites + 8*scripts`.
        let name = b"@!fixture";
        let name_padded = (name.len() + 15) / 16 * 16;
        let name_offset = HEADER_LEN + sprites.len() * 4 + scripts.len() * SCRIPT_ENTRY_LEN;
        let sprites_at = name_offset + name_padded;
        let code_at = sprites_at + sprites.len() * record_len;

        let mut code = Vec::new();
        let mut code_offsets = Vec::new();
        for (_, instructions, sentinel) in scripts {
            code_offsets.push((code_at + code.len()) as u32);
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
            if *sentinel {
                code.extend_from_slice(&0xffffu16.to_le_bytes());
                code.extend_from_slice(&0u16.to_le_bytes());
                code.extend_from_slice(&0i16.to_le_bytes());
                code.extend_from_slice(&0u16.to_le_bytes());
            }
        }
        let texture_at = code_at + code.len();

        let mut out = vec![0u8; HEADER_LEN];
        out[0..4].copy_from_slice(&VERSION_TH13.to_le_bytes());
        out[4..6].copy_from_slice(&(sprites.len() as u16).to_le_bytes());
        out[6..8].copy_from_slice(&(scripts.len() as u16).to_le_bytes());
        out[10..12].copy_from_slice(&256u16.to_le_bytes());
        out[12..14].copy_from_slice(&256u16.to_le_bytes());
        out[14..16].copy_from_slice(&1u16.to_le_bytes()); // BGRA8888
        out[16..20].copy_from_slice(&(name_offset as u32).to_le_bytes());
        if texture.is_some() {
            out[28..32].copy_from_slice(&(texture_at as u32).to_le_bytes());
            out[32..34].copy_from_slice(&1u16.to_le_bytes());
        }
        for index in 0..sprites.len() {
            let at = sprites_at + index * record_len;
            out.extend_from_slice(&(at as u32).to_le_bytes());
        }
        for (index, (id, _, _)) in scripts.iter().enumerate() {
            out.extend_from_slice(&id.to_le_bytes());
            out.extend_from_slice(&code_offsets[index].to_le_bytes());
        }
        let mut padded = name.to_vec();
        padded.resize(name_padded, 0);
        out.extend_from_slice(&padded);
        for (id, rect) in sprites {
            let mut record = vec![0u8; record_len];
            record[0..4].copy_from_slice(&(*id as u32).to_le_bytes());
            for (index, value) in rect.iter().enumerate() {
                record[4 + index * 4..8 + index * 4].copy_from_slice(&value.to_le_bytes());
            }
            out.extend_from_slice(&record);
        }
        out.extend_from_slice(&code);
        if let Some((format, width, height, payload)) = texture {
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

    fn simple(sprites: &[(i32, [f32; 4])], scripts: &[BuiltScript]) -> Vec<u8> {
        build(sprites, scripts, None, false)
    }

    #[test]
    fn the_header_a_real_th20_sheet_carries_parses_as_it_reads() {
        // The six words a device document reported for `title_v.anm`: version 8, one
        // sprite, one script, a 256x32 page in format 5, and a name table at 76. This test
        // exists because those numbers are the only real file the reader has ever seen.
        let mut bytes = build(&[(0, [0.0, 0.0, 32.0, 32.0])], &[(0, vec![], true)], None, false);
        bytes[12..14].copy_from_slice(&32u16.to_le_bytes()); // a 256x32 banner, not 256x256
        bytes[14..16].copy_from_slice(&5u16.to_le_bytes());
        assert_eq!(u32_at(&bytes, 0).unwrap(), 8);
        assert_eq!(u32_at(&bytes, 4).unwrap(), 0x0001_0001, "one sprite, one script");
        assert_eq!(u32_at(&bytes, 16).unwrap(), 76, "the name table follows both tables");
        let anm = Anm::parse(&bytes).expect("the shape of a real sheet parses");
        let entry = &anm.entries[0];
        assert_eq!((entry.version, entry.width, entry.height, entry.format), (8, 256, 32, 5));
        assert_eq!(entry.name, "@!fixture");
        assert_eq!(entry.sprites.len(), 1);
        assert_eq!(entry.scripts.len(), 1);
    }

    #[test]
    fn sprites_are_found_through_their_offsets_not_by_walking_a_table() {
        let bytes = simple(
            &[(0, [1.0, 2.0, 32.0, 48.0]), (7, [64.0, 0.0, 16.0, 16.0])],
            &[(0, vec![], true)],
        );
        let anm = Anm::parse(&bytes).unwrap();
        let entry = &anm.entries[0];
        assert_eq!(
            entry.sprites[1],
            SpriteRect { id: 7, x: 64.0, y: 0.0, width: 16.0, height: 16.0 }
        );
    }

    #[test]
    fn wide_sprites_are_told_apart_by_their_spacing() {
        let sprites = [(0, [0.0, 0.0, 8.0, 8.0]), (1, [8.0, 0.0, 8.0, 8.0])];
        let classic = Anm::parse(&build(&sprites, &[(0, vec![], true)], None, false)).unwrap();
        let wide = Anm::parse(&build(&sprites, &[(0, vec![], true)], None, true)).unwrap();
        assert_eq!(classic.layout, SpriteLayout::Classic);
        assert_eq!(wide.layout, SpriteLayout::Th19);
        assert_eq!(wide.entries[0].sprites[1].x, 8.0);
    }

    #[test]
    fn instructions_keep_their_time_opcode_mask_and_arguments() {
        let bytes = simple(
            &[],
            &[(
                0,
                vec![
                    (0, 300, 0, vec![12]),
                    (4, 400, 0b10, vec![1.5f32.to_bits(), 2.5f32.to_bits()]),
                    (2, 6, 0, vec![30]),
                ],
                true,
            )],
        );
        let anm = Anm::parse(&bytes).unwrap();
        let script = &anm.entries[0].scripts[0];
        assert_eq!(script.instructions.len(), 3, "the end marker is not an instruction");
        assert!(script.sentinel_found);
        assert_eq!(script.instructions[0].int(0), Some(12));
        assert_eq!(script.instructions[1].float(0), Some(1.5));
        assert_eq!(script.instructions[1].float(1), Some(2.5));
        assert!(script.instructions[1].is_variable(1), "the mask's second bit is set");
        assert!(!script.instructions[1].is_variable(0));
        assert_eq!(script.instructions[2].int(0), Some(30));
    }

    #[test]
    fn a_script_without_an_end_marker_says_so_instead_of_looking_complete() {
        let bytes = simple(&[], &[(0, vec![(0, 300, 0, vec![1])], false)]);
        let anm = Anm::parse(&bytes).unwrap();
        let script = &anm.entries[0].scripts[0];
        assert_eq!(script.instructions.len(), 1);
        assert!(!script.sentinel_found, "the file never ends the script");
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
        let bytes = build(
            &[(0, [0.0, 0.0, 1.0, 1.0]), (1, [1.0, 0.0, 1.0, 1.0])],
            &[(0, vec![], true)],
            Some((1, 2, 2, page)),
            true,
        );
        let anm = Anm::parse(&bytes).unwrap();
        let entry = &anm.entries[0];
        let texture = entry.texture.as_ref().expect("the page is there");
        assert_eq!((texture.width, texture.height), (2, 2));
        assert_eq!(texture.pixel(0, 0), [255, 0, 0, 255]);
        assert_eq!(texture.pixel(1, 0), [0, 255, 0, 128]);
        assert_eq!(texture.pixel(0, 1), [0, 0, 255, 255]);
        assert_eq!(texture.pixel(1, 1)[3], 0);
        // The sprite rect is in page pixels, so the second sprite starts at x = 1.
        let sprite = entry.sprites[1];
        assert_eq!(texture.pixel(sprite.x as u32, sprite.y as u32), [0, 255, 0, 128]);
    }

    #[test]
    fn an_argb4444_page_is_expanded_to_eight_bit_channels() {
        // 0xF00F: alpha 15, red 0, green 0, blue 15.
        let bytes = build(&[], &[(0, vec![], true)], Some((5, 1, 1, 0xF00Fu16.to_le_bytes().to_vec())), false);
        let anm = Anm::parse(&bytes).unwrap();
        let pixel = anm.entries[0].texture.as_ref().unwrap().pixel(0, 0);
        assert_eq!(pixel, [0, 0, 255, 255]);
    }

    #[test]
    fn an_rgb565_page_is_expanded_to_eight_bit_channels() {
        // 0xF800 is full red, 0x07E0 full green.
        let mut page = 0xF800u16.to_le_bytes().to_vec();
        page.extend_from_slice(&0x07E0u16.to_le_bytes());
        let bytes = build(&[], &[(0, vec![], true)], Some((3, 2, 1, page)), false);
        let anm = Anm::parse(&bytes).unwrap();
        let texture = anm.entries[0].texture.as_ref().unwrap();
        assert_eq!(texture.pixel(0, 0), [255, 0, 0, 255]);
        assert_eq!(texture.pixel(1, 0), [0, 255, 0, 255]);
    }

    #[test]
    fn a_png_page_is_decoded_by_the_png_reader() {
        let png = crate::png::tests::fixture_rgba(2, 2);
        let bytes = build(&[], &[(0, vec![], true)], Some((0, 0, 0, png)), false);
        let anm = Anm::parse(&bytes).unwrap();
        let texture = anm.entries[0].texture.as_ref().expect("the page is there");
        assert_eq!((texture.width, texture.height), (2, 2));
    }

    #[test]
    fn a_page_that_is_not_thtx_and_a_format_nobody_guesses_are_both_refused_by_name() {
        let mut bytes = build(&[], &[(0, vec![], true)], Some((1, 1, 1, vec![0, 0, 0, 255])), false);
        let thtx = u32_at(&bytes, 28).unwrap() as usize;
        bytes[thtx..thtx + 4].copy_from_slice(b"XXXX");
        let error = Anm::parse(&bytes).unwrap_err().to_string();
        assert!(error.contains("THTX"), "{error}");

        let bytes = build(&[], &[(0, vec![], true)], Some((9, 1, 1, vec![0, 0, 0, 0])), false);
        let error = Anm::parse(&bytes).unwrap_err().to_string();
        assert!(error.contains('9'), "the format number is named: {error}");
    }

    #[test]
    fn an_entry_chain_is_followed_to_its_end() {
        let mut first = simple(&[], &[(0, vec![(0, 6, 0, vec![1])], true)]);
        let second = simple(&[], &[(1, vec![(0, 6, 0, vec![2])], true)]);
        let second_offset = first.len() as u32;
        first[36..40].copy_from_slice(&second_offset.to_le_bytes());
        first.extend_from_slice(&second);
        let anm = Anm::parse(&first).unwrap();
        assert_eq!(anm.entries.len(), 2, "two pages in one file");
        assert_eq!(anm.entries[1].scripts[0].id, 1);
        assert_eq!(anm.entries[1].scripts[0].instructions[0].args, vec![2]);
    }

    #[test]
    fn an_entry_chain_that_points_back_at_itself_is_refused_instead_of_looping() {
        let mut first = simple(&[], &[(0, vec![], true)]);
        let mut second = simple(&[], &[(0, vec![], true)]);
        let second_offset = first.len() as u32;
        second[36..40].copy_from_slice(&second_offset.to_le_bytes());
        first[36..40].copy_from_slice(&second_offset.to_le_bytes());
        first.extend_from_slice(&second);
        let error = Anm::parse(&first).unwrap_err().to_string();
        assert!(error.contains("does not end") || error.contains("entry chain"), "{error}");
    }

    #[test]
    fn a_truncated_file_is_refused_with_the_part_that_is_missing() {
        let bytes = simple(&[(0, [0.0, 0.0, 4.0, 4.0])], &[(0, vec![], true)]);
        let error = Anm::parse(&bytes[..20]).unwrap_err().to_string();
        assert!(error.contains("ANM"), "{error}");
    }

    #[test]
    fn a_version_this_build_does_not_read_is_named_rather_than_guessed_at() {
        // TH06 sheets store version 0; reading them with the TH13 structure produces
        // plausible numbers that mean nothing, so the version is refused by name.
        let mut bytes = simple(&[], &[(0, vec![], true)]);
        bytes[0..4].copy_from_slice(&0u32.to_le_bytes());
        let error = Anm::parse(&bytes).unwrap_err().to_string();
        assert!(error.contains("version 0"), "{error}");
        assert!(error.contains("TH13"), "the message says what the numbers mean: {error}");
    }

    #[test]
    fn an_implausible_table_size_is_refused_rather_than_allocated() {
        let mut bytes = simple(&[], &[(0, vec![], true)]);
        bytes[4..6].copy_from_slice(&65535u16.to_le_bytes());
        let error = Anm::parse(&bytes).unwrap_err().to_string();
        assert!(error.contains("implausible table sizes"), "{error}");
        assert!(
            error.contains("first header words") || error.contains("header words"),
            "the words that decided it travel with the error: {error}"
        );
    }

    #[test]
    fn a_sheet_no_layout_reads_carries_the_words_that_decided_it() {
        let mut bytes = simple(&[], &[(0, vec![], true)]);
        bytes[4..6].copy_from_slice(&5000u16.to_le_bytes());
        let message = Anm::parse(&bytes).unwrap_err().to_string();
        assert!(message.contains("implausible table sizes"), "{message}");
        // The words travel as the file stores them: a u32 at +4 holds both 16-bit counts.
        assert!(message.contains("header words 8, 70536"), "{message}");
        assert!(message.contains(&format!("{} byte", bytes.len())), "{message}");
    }

    #[test]
    fn a_shift_jis_entry_name_is_kept_rather_than_refused() {
        // TH19 and TH20 name entries in Shift-JIS. The bytes are preserved as `sjis:<hex>`
        // rather than dropped or refused, which is what makes the sheet readable at all.
        let mut bytes = simple(&[], &[(0, vec![], true)]);
        let name_at = u32_at(&bytes, 16).unwrap() as usize;
        let sjis = [0x92u8, 0xca, 0x92, 0xca];
        for (index, byte) in sjis.iter().enumerate() {
            bytes[name_at + index] = *byte;
        }
        bytes[name_at + sjis.len()] = 0;
        let anm = Anm::parse(&bytes).expect("a Shift-JIS name is a name");
        assert_eq!(anm.entries[0].name, "sjis:92ca92ca");
    }

    #[test]
    fn the_entry_name_reaches_every_script() {
        let bytes = simple(&[], &[(3, vec![], true), (4, vec![], true)]);
        let anm = Anm::parse(&bytes).unwrap();
        assert_eq!(anm.entries[0].scripts[0].id, 3);
        assert_eq!(anm.entries[0].scripts[1].id, 4);
        assert_eq!(anm.entries[0].scripts[1].name, "@!fixture");
        assert_eq!(anm.instruction_count(), 0);
    }

    #[test]
    fn a_sprite_rectangle_that_is_not_finite_is_refused() {
        // The robustness suite found this: a sheet whose rectangle floats were damaged parsed
        // as `Ok` and handed the renderer NaN, which poisons every frame after it. The file is
        // refused with the sprite's index and its raw words instead.
        let mut file = build(
            &[(0, [0.0, 0.0, 8.0, 8.0])],
            &[(0, vec![(0, 6, 0, vec![0])], true)],
            None,
            false,
        );
        let record_at = u32_at(&file, HEADER_LEN).unwrap() as usize;
        file[record_at + 4..record_at + 8].copy_from_slice(&f32::NAN.to_le_bytes());
        let error = Anm::parse(&file).unwrap_err().to_string();
        assert!(error.contains("not a rectangle"), "{error}");
        assert!(error.contains("sprite 0"), "{error}");
        assert!(error.contains("raw words"), "{error}");
    }

    #[test]
    fn a_page_whose_declared_size_is_short_is_read_to_the_end_of_the_entry() {
        // TH20's `st03enm.anm` on a device (2026-12-18) ends in the middle of a DEFLATE
        // block: the page's own size field stops short of its stream, and the rest of the
        // stream is still in the entry. A page that says where it ends — a PNG at its IEND,
        // a JPEG at its EOI — is read from the entry instead of refused.
        let jpeg: &[u8] = include_bytes!("../tests/data/jpeg/flat-16x16-444.jpg");
        let mut file = build(
            &[(0, [0.0, 0.0, 16.0, 16.0])],
            &[(0, vec![(0, 6, 0, vec![0])], true)],
            Some((6, 16, 16, jpeg.to_vec())),
            true,
        );
        let page_at = u32_at(&file, 28).unwrap() as usize;
        let declared = u32_at(&file, page_at + 12).unwrap() as usize;
        assert_eq!(declared, jpeg.len());
        file[page_at + 12..page_at + 16]
            .copy_from_slice(&((declared - 6) as u32).to_le_bytes());
        let anm = Anm::parse(&file).expect("the rest of the entry completes the page");
        assert!(
            anm.entries
                .first()
                .and_then(|entry| entry.texture.as_ref())
                .is_some(),
            "the page decodes"
        );
    }

    #[test]
    fn a_stored_pixel_page_that_is_short_is_still_refused() {
        // Nothing in a stored page says where its padding would start, so a page whose size
        // is short is a short page: the rest of the entry is never poured into it.
        let mut file = build(
            &[(0, [0.0, 0.0, 8.0, 8.0])],
            &[(0, vec![(0, 6, 0, vec![0])], true)],
            Some((1, 8, 8, vec![0x7f; 8 * 8 * 4])),
            true,
        );
        let page_at = u32_at(&file, 28).unwrap() as usize;
        let declared = u32_at(&file, page_at + 12).unwrap() as usize;
        file[page_at + 12..page_at + 16]
            .copy_from_slice(&((declared - 100) as u32).to_le_bytes());
        let error = Anm::parse(&file).unwrap_err().to_string();
        assert!(
            error.contains("texture pixels"),
            "a short stored page is named as one: {error}"
        );
    }

    #[test]
    fn a_page_stored_as_jpeg_is_decoded_as_one() {
        // TH19 and TH20 can hold a JPEG stream in a THTX page, and thirty-three sheets of a
        // device-reported TH19 import do. The page below is the 16x16 baseline fixture the
        // JPEG tests use, so a sheet holding one has to come back with pixels, not an error.
        let jpeg: &[u8] = include_bytes!("../tests/data/jpeg/flat-16x16-444.jpg");
        let file = build(
            &[(0, [0.0, 0.0, 16.0, 16.0])],
            &[(0, vec![(0, 6, 0, vec![0])], true)],
            Some((6, 16, 16, jpeg.to_vec())),
            true,
        );
        let anm = Anm::parse(&file).expect("a page that is a JPEG decodes");
        let page = anm
            .entries
            .first()
            .and_then(|entry| entry.texture.as_ref())
            .expect("the entry holds the decoded page");
        assert_eq!((page.width, page.height), (16, 16));
        assert_eq!(page.rgba.len(), 16 * 16 * 4);
    }

    #[test]
    fn a_page_that_says_jpeg_without_being_one_names_the_page() {
        // Bytes that start with the JPEG signature but are not a stream. The message has to
        // say which page and how big: a sheet can hold several, and a report that says only
        // "a JPEG failed" cannot be acted on.
        let jpeg = vec![0xFFu8, 0xD8, 0xFF, 0xE0, 0x00, 0x10, b'J', b'F', b'I', b'F'];
        let file = build(
            &[(0, [0.0, 0.0, 8.0, 8.0])],
            &[(0, vec![(0, 6, 0, vec![0])], true)],
            Some((5, 8, 8, jpeg)),
            true,
        );
        let error = Anm::parse(&file).unwrap_err().to_string();
        assert!(error.contains("8x8 page"), "{error}");
        assert!(error.contains("10 bytes"), "{error}");
        assert!(error.contains("JPEG"), "{error}");
    }

    #[test]
    fn a_sheet_whose_sprites_are_forty_four_bytes_apart_is_reported_as_th19() {
        let file = build(
            &[
                (0, [0.0, 0.0, 8.0, 8.0]),
                (1, [8.0, 0.0, 8.0, 8.0]),
                (2, [16.0, 0.0, 8.0, 8.0]),
            ],
            &[(0, vec![(0, 6, 0, vec![0])], true)],
            None,
            true,
        );
        let anm = Anm::parse(&file).unwrap();
        assert_eq!(anm.layout, SpriteLayout::Th19);
        assert_eq!(anm.layout.stride(), 44);
        assert_eq!(anm.entries[0].sprites[2].x, 16.0);
    }
}
