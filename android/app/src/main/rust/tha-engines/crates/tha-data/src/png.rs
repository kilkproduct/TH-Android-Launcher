//! PNG decoding for the sprite sheets inside the archives.
//!
//! Sprite sheets in the TH10-and-later archives are stored as ordinary PNG files: an
//! `IHDR`, a palette for the indexed ones, `IDAT` chunks holding one zlib stream, and a
//! filter type in front of every row. This decoder turns one into RGBA8 pixels, which is
//! what the engines draw from.
//!
//! Supported: colour types 0 (grey), 2 (RGB), 3 (palette, with `tRNS` transparency),
//! 4 (grey + alpha) and 6 (RGBA), at bit depths 8 and 16 (16-bit is reduced to 8 by
//! keeping the high byte, which is what the games' art requires anyway). Not supported,
//! and reported as such rather than guessed at: interlaced images, 1/2/4-bit depths, and
//! the `sBIT`/`iCCP`-style colour management that would change pixel values.
//!
//! Everything is bounds-checked: a truncated or malformed sheet is an error, never a
//! partly-filled image.

use crate::inflate::zlib_decompress_sized;
use crate::{read_at, DataError, Result};

/// A big-endian `u32` at `offset`.
///
/// PNG is a network-order format: chunk lengths and the `IHDR` dimensions are big-endian,
/// unlike everything in the archives that contain the PNG. Reading them little-endian
/// turns every chunk length into a colossal number and the file into "truncated".
fn be_u32(bytes: &[u8], offset: u64) -> Result<u32> {
    let field = read_at(bytes, offset, 4, "PNG integer")?;
    Ok(u32::from_be_bytes([field[0], field[1], field[2], field[3]]))
}

/// The eight-byte PNG signature.
const SIGNATURE: [u8; 8] = [0x89, b'P', b'N', b'G', 0x0d, 0x0a, 0x1a, 0x0a];

/// True when these bytes start with the PNG signature.
///
/// Audio pages inside a TH19 animation file can be either raw pixels or a PNG stream; this
/// is how that is told apart without trying to decode both.
pub(crate) fn is_png(bytes: &[u8]) -> bool {
    bytes.len() >= SIGNATURE.len() && bytes[..SIGNATURE.len()] == SIGNATURE
}

/// The name of a colour type, as PNG spells it.
fn colour_name(colour_type: u8) -> &'static str {
    match colour_type {
        0 => "grey",
        2 => "RGB",
        3 => "palette",
        4 => "grey+alpha",
        6 => "RGBA",
        _ => "unknown colour type",
    }
}

/// A chunk's type as text, with anything unprintable replaced.
fn chunk_name(kind: &[u8]) -> String {
    kind.iter()
        .map(|byte| {
            if byte.is_ascii_graphic() {
                char::from(*byte)
            } else {
                '?'
            }
        })
        .collect()
}

/// A one-line description of a PNG's structure, for a page that will not decode.
///
/// The counterpart of [`crate::jpeg::describe`], and it exists for the same reason: a report
/// that says "the checksum disagrees" leaves the reader to ask what the file is, while a
/// report that says what the header declares and where the chunk walk stopped answers it.
/// `st03enm.anm` on a device (2026-12-18) failed with the bare words "invalid Huffman code",
/// which says nothing about whether the page is 1 MB of filtered rows or 300 bytes of
/// something else entirely.
///
/// Nothing is decoded here and no pixels are copied: the walk reads chunk headers, the
/// `IHDR` fields, and how many `IDAT` chunks there are and how many bytes they total.
pub fn describe(bytes: &[u8]) -> String {
    if !is_png(bytes) {
        return "not a PNG stream".to_string();
    }
    let mut header = "no IHDR".to_string();
    let mut idat_chunks = 0u32;
    let mut idat_declared: u64 = 0;
    let mut idat_present: u64 = 0;
    let mut extra: Vec<String> = Vec::new();
    let mut cursor: u64 = 8;
    let mut walked = 0u32;
    let mut stop: Option<String> = None;
    let mut saw_end = false;
    while cursor + 8 <= bytes.len() as u64 {
        let Ok(length) = be_u32(bytes, cursor) else {
            stop = Some(format!("stops at chunk {walked} (offset {cursor}): no length"));
            break;
        };
        let length = u64::from(length);
        let Ok(kind) = read_at(bytes, cursor + 4, 4, "PNG chunk type") else {
            stop = Some(format!("stops at chunk {walked} (offset {cursor}): no type"));
            break;
        };
        let kind = kind.to_vec();
        let body = cursor + 8;
        let end = match body.checked_add(length).and_then(|end| end.checked_add(4)) {
            Some(end) => end,
            None => {
                stop = Some(format!(
                    "stops at chunk {walked} (offset {cursor}): {} declares a length that cannot be added",
                    chunk_name(&kind)
                ));
                break;
            }
        };
        if kind == b"IDAT" {
            // Counted before the end check, so a page that stops inside its image data still
            // says how much of it is there.
            idat_chunks += 1;
            idat_declared += length;
            let available = (bytes.len() as u64).saturating_sub(body);
            idat_present += length.min(available);
        }
        if end > bytes.len() as u64 {
            let available = bytes.len().saturating_sub(body as usize);
            stop = Some(format!(
                "stops at chunk {walked} (offset {cursor}): {} declares {length} bytes and {available} are left",
                chunk_name(&kind)
            ));
            break;
        }
        walked += 1;
        match kind.as_slice() {
            b"IHDR" if length == 13 => {
                let data = &bytes[body as usize..(body + 13) as usize];
                let width = u32::from_be_bytes([data[0], data[1], data[2], data[3]]);
                let height = u32::from_be_bytes([data[4], data[5], data[6], data[7]]);
                let bit_depth = data[8];
                let colour_type = data[9];
                header = format!(
                    "IHDR {width}x{height} {bit_depth}-bit {} (colour type {colour_type}), {}",
                    colour_name(colour_type),
                    if data[12] == 0 {
                        "no interlace".to_string()
                    } else {
                        format!("interlaced ({}), which this reader refuses", data[12])
                    }
                );
            }
            b"IHDR" => header = format!("IHDR of {length} bytes"),
            // Counted above, before the end check; nothing more to say about it here.
            b"IDAT" => {}
            b"IEND" => {
                saw_end = true;
                break;
            }
            _ => extra.push(format!("{}({length})", chunk_name(&kind))),
        }
        cursor = end;
    }
    let idat = if idat_chunks == 0 {
        "no IDAT".to_string()
    } else if idat_present == idat_declared {
        format!("IDAT {idat_chunks} chunk(s), {idat_declared} bytes")
    } else {
        format!(
            "IDAT {idat_chunks} chunk(s), {idat_present} of {idat_declared} bytes present"
        )
    };
    let extras = if extra.is_empty() {
        String::new()
    } else {
        format!("; also {}", extra.join(", "))
    };
    let ending = match stop {
        Some(words) => format!("; {words}"),
        None if saw_end => format!("; then IEND at {cursor}"),
        None => format!("; the walk ends at offset {cursor} with no IEND"),
    };
    format!("{header}; {idat}{extras}{ending}")
}

/// A decoded image: RGBA8, top row first, no padding between rows.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Image {
    /// Width in pixels.
    pub width: u32,
    /// Height in pixels.
    pub height: u32,
    /// `width * height * 4` bytes of RGBA.
    pub rgba: Vec<u8>,
}

impl Image {
    /// The colour of one pixel, or fully transparent black outside the image.
    pub fn pixel(&self, x: u32, y: u32) -> [u8; 4] {
        if x >= self.width || y >= self.height {
            return [0, 0, 0, 0];
        }
        let index = ((y as usize * self.width as usize) + x as usize) * 4;
        [
            self.rgba[index],
            self.rgba[index + 1],
            self.rgba[index + 2],
            self.rgba[index + 3],
        ]
    }

    /// Bytes the decoded image occupies.
    pub fn byte_len(&self) -> usize {
        self.rgba.len()
    }
}

/// What the `IHDR` said, kept so a caller can report the source format.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Header {
    /// Width in pixels.
    pub width: u32,
    /// Height in pixels.
    pub height: u32,
    /// Bits per channel: 8 or 16.
    pub bit_depth: u8,
    /// PNG colour type (0, 2, 3, 4 or 6).
    pub colour_type: u8,
}

/// Read a PNG's `IHDR` without decoding any pixels.
///
/// The inspection document needs a page's size and colour format, not its pixels:
/// decoding a title's worth of sheets on a phone would cost seconds and megabytes for
/// metadata that is the first thirteen bytes of the chunk stream.
pub fn header(bytes: &[u8]) -> Result<Header> {
    if bytes.len() < 8 + 8 + 13 {
        return Err(DataError::Truncated("PNG header"));
    }
    if bytes[..8] != SIGNATURE {
        return Err(DataError::BadMagic {
            found: String::from_utf8_lossy(&bytes[..4]).into_owned(),
            expected: "PNG signature",
        });
    }
    let length = u64::from(be_u32(bytes, 8)?);
    let kind = read_at(bytes, 12, 4, "PNG chunk type")?;
    if kind != b"IHDR" || length != 13 {
        return Err(DataError::corrupt("the first PNG chunk is not a 13-byte IHDR"));
    }
    let data = read_at(bytes, 16, 13, "PNG IHDR")?;
    let width = be_u32(data, 0)?;
    let height = be_u32(data, 4)?;
    let bit_depth = data[8];
    let colour_type = data[9];
    if width == 0 || height == 0 {
        return Err(DataError::corrupt("a PNG with no pixels"));
    }
    if !matches!(bit_depth, 8 | 16) {
        return Err(DataError::Unsupported(format!(
            "PNG at {bit_depth} bits per channel"
        )));
    }
    if !matches!(colour_type, 0 | 2 | 3 | 4 | 6) {
        return Err(DataError::Unsupported(format!(
            "PNG colour type {colour_type}"
        )));
    }
    if data[12] != 0 {
        return Err(DataError::Unsupported("interlaced PNG (Adam7)".into()));
    }
    Ok(Header { width, height, bit_depth, colour_type })
}

/// Decode a PNG file into RGBA8 pixels.
pub fn decode(bytes: &[u8]) -> Result<Image> {
    let (header, pixels) = decode_with_header(bytes)?;
    Ok(Image { width: header.width, height: header.height, rgba: pixels })
}

/// Decode a PNG file, also returning what its header declared.
pub fn decode_with_header(bytes: &[u8]) -> Result<(Header, Vec<u8>)> {
    let signature = read_at(bytes, 0, 8, "PNG signature")?;
    if signature != SIGNATURE {
        return Err(DataError::BadMagic {
            found: String::from_utf8_lossy(&signature[..4]).into_owned(),
            expected: "PNG signature",
        });
    }

    let mut header: Option<Header> = None;
    let mut palette: Vec<[u8; 3]> = Vec::new();
    let mut transparency: Vec<u8> = Vec::new();
    let mut idat = Vec::new();
    let mut cursor = 8u64;
    let mut saw_end = false;

    while cursor + 8 <= bytes.len() as u64 {
        let length = u64::from(be_u32(bytes, cursor)?);
        let kind = read_at(bytes, cursor + 4, 4, "PNG chunk type")?.to_vec();
        let body = cursor + 8;
        let data = read_at(bytes, body, length as usize, "PNG chunk body")?;
        match kind.as_slice() {
            b"IHDR" => {
                if length != 13 {
                    return Err(DataError::corrupt("IHDR is not 13 bytes"));
                }
                let width = be_u32(data, 0)?;
                let height = be_u32(data, 4)?;
                let bit_depth = data[8];
                let colour_type = data[9];
                if data[10] != 0 {
                    return Err(DataError::Unsupported(format!(
                        "PNG compression method {}",
                        data[10]
                    )));
                }
                if data[11] != 0 {
                    return Err(DataError::Unsupported(format!(
                        "PNG filter method {}",
                        data[11]
                    )));
                }
                if data[12] != 0 {
                    return Err(DataError::Unsupported(
                        "interlaced PNG (Adam7); these games' sheets are not interlaced".into(),
                    ));
                }
                if width == 0 || height == 0 {
                    return Err(DataError::corrupt("a PNG with no pixels"));
                }
                if !matches!(bit_depth, 8 | 16) {
                    return Err(DataError::Unsupported(format!(
                        "PNG at {bit_depth} bits per channel"
                    )));
                }
                if !matches!(colour_type, 0 | 2 | 3 | 4 | 6) {
                    return Err(DataError::Unsupported(format!(
                        "PNG colour type {colour_type}"
                    )));
                }
                header = Some(Header { width, height, bit_depth, colour_type });
            }
            b"PLTE" => {
                if length % 3 != 0 {
                    return Err(DataError::corrupt("PLTE is not a multiple of three bytes"));
                }
                palette = data.chunks_exact(3).map(|rgb| [rgb[0], rgb[1], rgb[2]]).collect();
            }
            b"tRNS" => transparency = data.to_vec(),
            b"IDAT" => idat.extend_from_slice(data),
            b"IEND" => {
                saw_end = true;
                break;
            }
            _ => {}
        }
        // length + type + body + CRC
        cursor = body + length + 4;
    }
    let _ = saw_end;

    let header = header.ok_or_else(|| DataError::corrupt("the PNG has no IHDR"))?;
    if idat.is_empty() {
        return Err(DataError::corrupt("the PNG has no IDAT data"));
    }
    if header.colour_type == 3 && palette.is_empty() {
        return Err(DataError::corrupt("a palette PNG with no PLTE chunk"));
    }

    let channels = match header.colour_type {
        0 => 1,
        2 => 3,
        3 => 1,
        4 => 2,
        6 => 4,
        _ => unreachable!("colour type validated above"),
    };
    let bytes_per_sample = usize::from(header.bit_depth / 8);
    let bits_per_pixel = channels as usize * usize::from(header.bit_depth);
    let stride = ((header.width as usize * bits_per_pixel) + 7) / 8;
    let expected = (stride + 1) * header.height as usize;

    // IHDR states the size the image data must produce, so the stream is checked against
    // it: `(stride + 1) * height` bytes is the whole frame with its filter bytes, and a
    // stream that ends on its own final block having produced exactly that is whole.
    let raw = zlib_decompress_sized(&idat, Some(expected))?;
    if raw.len() < expected {
        return Err(DataError::Truncated("PNG image data"));
    }

    let mut previous = vec![0u8; stride];
    let mut current = vec![0u8; stride];
    let mut rgba = vec![0u8; header.width as usize * header.height as usize * 4];
    // The distance to the pixel on the left: one whole pixel, not one byte past it.
    let filter_bytes = bytes_per_sample * channels as usize;

    for row in 0..header.height as usize {
        let start = row * (stride + 1);
        let filter = raw[start];
        current.copy_from_slice(&raw[start + 1..start + 1 + stride]);
        unfilter(filter, &previous, &mut current, filter_bytes)?;

        for column in 0..header.width as usize {
            let source = column * filter_bytes;
            let pixel = match header.colour_type {
                0 => {
                    let grey = current[source];
                    let alpha = transparency
                        .get(1)
                        .map(|value| if u16::from(grey) == u16::from(*value) { 0 } else { 255 })
                        .unwrap_or(255);
                    [grey, grey, grey, alpha]
                }
                2 => {
                    let alpha = if transparency.len() >= 6 {
                        let key_r = u16::from(transparency[1]) << 8 | u16::from(transparency[0]);
                        let key_g = u16::from(transparency[3]) << 8 | u16::from(transparency[2]);
                        let key_b = u16::from(transparency[5]) << 8 | u16::from(transparency[4]);
                        let r = u16::from(current[source]) << 8 | u16::from(current[source + bytes_per_sample]);
                        let g = u16::from(current[source + 2 * bytes_per_sample]) << 8
                            | u16::from(current[source + 3 * bytes_per_sample]);
                        let b = u16::from(current[source + 4 * bytes_per_sample]) << 8
                            | u16::from(current[source + 5 * bytes_per_sample]);
                        if (r, g, b) == (key_r, key_g, key_b) { 0 } else { 255 }
                    } else {
                        255
                    };
                    [current[source], current[source + bytes_per_sample], current[source + 2 * bytes_per_sample], alpha]
                }
                3 => {
                    let index = usize::from(current[source]);
                    let colour = palette.get(index).copied().ok_or_else(|| {
                        DataError::corrupt(format!("palette index {index} is past the PLTE"))
                    })?;
                    let alpha = transparency.get(index).copied().unwrap_or(255);
                    [colour[0], colour[1], colour[2], alpha]
                }
                4 => {
                    let grey = current[source];
                    [grey, grey, grey, current[source + bytes_per_sample]]
                }
                6 => [
                    current[source],
                    current[source + bytes_per_sample],
                    current[source + 2 * bytes_per_sample],
                    current[source + 3 * bytes_per_sample],
                ],
                _ => unreachable!(),
            };
            let target = (row * header.width as usize + column) * 4;
            rgba[target..target + 4].copy_from_slice(&pixel);
        }
        std::mem::swap(&mut previous, &mut current);
    }

    Ok((header, rgba))
}

/// Undo one row's filter, in place.
///
/// `filter_bytes` is the distance to the pixel on the left: one full pixel, because the
/// filters operate on whole pixels for 8- and 16-bit images.
fn unfilter(filter: u8, previous: &[u8], current: &mut [u8], filter_bytes: usize) -> Result<()> {
    let length = current.len();
    match filter {
        0 => {}
        1 => {
            for index in filter_bytes..length {
                current[index] = current[index].wrapping_add(current[index - filter_bytes]);
            }
        }
        2 => {
            for index in 0..length {
                current[index] = current[index].wrapping_add(previous[index]);
            }
        }
        3 => {
            for index in 0..length {
                let left = if index >= filter_bytes { u16::from(current[index - filter_bytes]) } else { 0 };
                let above = u16::from(previous[index]);
                current[index] = current[index].wrapping_add(((left + above) / 2) as u8);
            }
        }
        4 => {
            for index in 0..length {
                let left = if index >= filter_bytes { current[index - filter_bytes] } else { 0 };
                let above = previous[index];
                let upper_left = if index >= filter_bytes { previous[index - filter_bytes] } else { 0 };
                // The Paeth predictor, RFC 2083 section 6.6. The estimate is signed: with
                // `left` and `above` both zero and `upper_left` 255 it is -255, and adding
                // those as unsigned bytes is an overflow that panics in a debug build (the
                // one Android tests run) and wraps in a release one. The fixtures under
                // `tests/data/jpeg` found it: a plain RGB PNG from ImageMagick filters its
                // first row with Paeth and dies on it here.
                let estimate = i32::from(left) + i32::from(above) - i32::from(upper_left);
                let distance_left = (estimate - i32::from(left)).unsigned_abs();
                let distance_above = (estimate - i32::from(above)).unsigned_abs();
                let distance_upper_left = (estimate - i32::from(upper_left)).unsigned_abs();
                let predictor = if distance_left <= distance_above && distance_left <= distance_upper_left {
                    left
                } else if distance_above <= distance_upper_left {
                    above
                } else {
                    upper_left
                };
                current[index] = current[index].wrapping_add(predictor);
            }
        }
        other => {
            return Err(DataError::corrupt(format!(
                "PNG row filter {other} is not defined"
            )))
        }
    }
    Ok(())
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    #[test]
    fn a_page_that_will_not_decode_says_what_it_is() {
        // The same rule as the JPEG pages: a refusal carries the file's own structure, so
        // the reader of a document does not have to ask what the page was.
        let png: &[u8] = include_bytes!("../tests/data/jpeg/flat-16x16-444.png");
        let described = describe(png);
        assert!(
            described.contains("IHDR 16x16 8-bit RGB (colour type 2)"),
            "{described}"
        );
        assert!(described.contains("no interlace"), "{described}");
        assert!(described.contains("IDAT 1 chunk(s)"), "{described}");
        assert!(described.contains("then IEND"), "{described}");
    }

    #[test]
    fn a_truncated_page_says_where_the_walk_stopped_and_how_much_was_missing() {
        let png: &[u8] = include_bytes!("../tests/data/jpeg/flat-16x16-444.png");
        let described = describe(&png[..png.len() / 2]);
        assert!(described.contains("stops at chunk"), "{described}");
        assert!(described.contains("are left"), "{described}");
        assert!(described.contains("of 456 bytes present"), "{described}");
        assert!(!described.contains("then IEND"), "{described}");
    }

    #[test]
    fn something_that_is_not_a_png_says_so_in_five_words() {
        assert_eq!(describe(b"GIF89a not a png at all"), "not a PNG stream");
        assert_eq!(describe(b""), "not a PNG stream");
    }

    /// A zlib stream using stored (uncompressed) DEFLATE blocks, so the fixtures do not
    /// depend on this crate's Huffman code — a bug shared by an encoder and a decoder
    /// would otherwise cancel out.
    fn zlib_stored(data: &[u8]) -> Vec<u8> {
        let mut out = vec![0x78, 0x01];
        for (index, chunk) in data.chunks(0xfff0).enumerate() {
            let last = (index + 1) * 0xfff0 >= data.len();
            out.push(if last { 1 } else { 0 });
            let length = chunk.len() as u16;
            out.extend_from_slice(&length.to_le_bytes());
            out.extend_from_slice(&(!length).to_le_bytes());
            out.extend_from_slice(chunk);
        }
        if data.is_empty() {
            out.push(1);
            out.extend_from_slice(&[0, 0, 0xff, 0xff]);
        }
        // Adler-32 of the uncompressed data.
        let mut a: u32 = 1;
        let mut b: u32 = 0;
        for byte in data {
            a = (a + u32::from(*byte)) % 65_521;
            b = (b + a) % 65_521;
        }
        out.extend_from_slice(&((b << 16) | a).to_be_bytes());
        out
    }

    fn chunk(kind: &[u8], body: &[u8]) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(&(body.len() as u32).to_be_bytes());
        out.extend_from_slice(kind);
        out.extend_from_slice(body);
        // The CRC is not verified by the decoder; zeroes keep the fixture small.
        out.extend_from_slice(&[0, 0, 0, 0]);
        out
    }

    /// Build a PNG from raw (unfiltered) rows, applying filter 0 to each.
    fn build(width: u32, height: u32, bit_depth: u8, colour_type: u8, extra: &[(&[u8], Vec<u8>)], rows: &[Vec<u8>]) -> Vec<u8> {
        let mut file = Vec::new();
        file.extend_from_slice(&SIGNATURE);
        let mut ihdr = Vec::new();
        ihdr.extend_from_slice(&width.to_be_bytes());
        ihdr.extend_from_slice(&height.to_be_bytes());
        ihdr.extend_from_slice(&[bit_depth, colour_type, 0, 0, 0]);
        file.extend_from_slice(&chunk(b"IHDR", &ihdr));
        for (kind, body) in extra {
            file.extend_from_slice(&chunk(kind, body));
        }
        let mut raw = Vec::new();
        for row in rows {
            raw.push(0); // filter: none
            raw.extend_from_slice(row);
        }
        file.extend_from_slice(&chunk(b"IDAT", &zlib_stored(&raw)));
        file.extend_from_slice(&chunk(b"IEND", &[]));
        file
    }

    /// A valid RGBA PNG of the given size, every pixel opaque red.
    ///
    /// Exposed to the crate's other tests (the manifest test decodes one) so that they do
    /// not each carry their own PNG writer.
    pub fn fixture_rgba(width: u32, height: u32) -> Vec<u8> {
        let row: Vec<u8> = (0..width).flat_map(|_| [255u8, 0, 0, 255]).collect();
        let rows = vec![row; height as usize];
        build(width, height, 8, 6, &[], &rows)
    }

    #[test]
    fn an_rgba_png_decodes_to_its_pixels() {
        let rows = vec![
            vec![255, 0, 0, 255, 0, 255, 0, 128],
            vec![0, 0, 255, 255, 10, 20, 30, 40],
        ];
        let file = build(2, 2, 8, 6, &[], &rows);
        let image = decode(&file).unwrap();
        assert_eq!(image.width, 2);
        assert_eq!(image.height, 2);
        assert_eq!(image.pixel(0, 0), [255, 0, 0, 255]);
        assert_eq!(image.pixel(1, 0), [0, 255, 0, 128]);
        assert_eq!(image.pixel(1, 1), [10, 20, 30, 40]);
    }

    #[test]
    fn a_palette_png_uses_plte_and_trns() {
        let palette = vec![255u8, 0, 0, 0, 255, 0, 0, 0, 255];
        let alpha = vec![255u8, 128, 0];
        let rows = vec![vec![0u8, 1, 2]];
        let file = build(3, 1, 8, 3, &[(b"PLTE", palette), (b"tRNS", alpha)], &rows);
        let image = decode(&file).unwrap();
        assert_eq!(image.pixel(0, 0), [255, 0, 0, 255]);
        assert_eq!(image.pixel(1, 0), [0, 255, 0, 128]);
        assert_eq!(image.pixel(2, 0), [0, 0, 255, 0]);
    }

    #[test]
    fn a_sixteen_bit_rgba_png_keeps_the_high_bytes() {
        // 0xFF00 is "255" at 16 bits; 0x0080 is 0 at the high byte.
        let rows = vec![vec![0xff, 0x00, 0x00, 0x40, 0x00, 0x80, 0xff, 0xff]];
        let file = build(1, 1, 16, 6, &[], &rows);
        let image = decode(&file).unwrap();
        assert_eq!(image.pixel(0, 0), [255, 0, 0, 255]);
    }

    #[test]
    fn the_paeth_filter_does_not_overflow_when_its_estimate_goes_negative() {
        // `left` and `above` are the darkest value and `upper_left` the brightest, so the
        // estimate is negative. Written in unsigned bytes this panicked in a debug build.
        let previous = [255u8, 255, 255, 255];
        let mut current = [0u8, 0, 0, 0];
        unfilter(4, &previous, &mut current, 4).unwrap();
        // left = above = 0, upper_left = 255: the estimate is -255, so the distances are
        // 255 (left), 255 (above) and 0 (upper left), and the predictor is `upper_left`.
        assert_eq!(current, [255, 255, 255, 255]);

        // The same on a row long enough that the filter reaches past `filter_bytes`, worked
        // out by hand: the first pixel has no left neighbour, so its predictor is the pixel
        // above; the second pixel's estimate is its left neighbour, so it copies that.
        let previous = [200u8, 10, 240, 250, 200, 10, 240, 250];
        let mut current = [1u8, 2, 3, 4, 5, 6, 7, 8];
        unfilter(4, &previous, &mut current, 4).unwrap();
        assert_eq!(current, [201, 12, 243, 254, 206, 18, 250, 6]);
    }

    #[test]
    fn every_row_filter_is_undone() {
        // Two rows of four pixels, filtered with 1 (sub), 2 (up), 3 (average) and 4
        // (paeth), then decoded back to the same pixels.
        let width = 4u32;
        let rows: Vec<Vec<u8>> = vec![
            vec![10, 20, 30, 255, 15, 25, 35, 200, 20, 30, 40, 150, 25, 35, 45, 100],
            vec![30, 40, 50, 200, 35, 45, 55, 150, 40, 50, 60, 100, 45, 55, 65, 50],
        ];
        for filter in 1..=4u8 {
            let mut raw = Vec::new();
            let mut previous = vec![0u8; width as usize * 4];
            for row in &rows {
                raw.push(filter);
                let mut encoded = Vec::with_capacity(row.len());
                for index in 0..row.len() {
                    let left = if index >= 4 { row[index - 4] as i16 } else { 0 };
                    let above = previous[index] as i16;
                    let upper_left = if index >= 4 { previous[index - 4] as i16 } else { 0 };
                    let predictor = match filter {
                        1 => left,
                        2 => above,
                        3 => (left + above) / 2,
                        _ => {
                            let estimate = left + above - upper_left;
                            let dl = (estimate - left).abs();
                            let da = (estimate - above).abs();
                            let dul = (estimate - upper_left).abs();
                            if dl <= da && dl <= dul { left } else if da <= dul { above } else { upper_left }
                        }
                    };
                    encoded.push((row[index] as i16 - predictor) as u8);
                }
                raw.extend_from_slice(&encoded);
                previous = row.clone();
            }
            let mut file = Vec::new();
            file.extend_from_slice(&SIGNATURE);
            let mut ihdr = Vec::new();
            ihdr.extend_from_slice(&width.to_be_bytes());
            ihdr.extend_from_slice(&2u32.to_be_bytes());
            ihdr.extend_from_slice(&[8, 6, 0, 0, 0]);
            file.extend_from_slice(&chunk(b"IHDR", &ihdr));
            file.extend_from_slice(&chunk(b"IDAT", &zlib_stored(&raw)));
            file.extend_from_slice(&chunk(b"IEND", &[]));
            let image = decode(&file).unwrap_or_else(|error| {
                panic!("filter {filter} failed to decode: {error}")
            });
            for (row_index, row) in rows.iter().enumerate() {
                for column in 0..width {
                    let start = column as usize * 4;
                    assert_eq!(
                        image.pixel(column, row_index as u32)[..],
                        row[start..start + 4],
                        "filter {filter}, pixel ({column}, {row_index})"
                    );
                }
            }
        }
    }

    #[test]
    fn an_interlaced_png_is_reported_rather_than_drawn_wrong() {
        let rows = vec![vec![0u8, 0, 0, 255]];
        let mut file = build(1, 1, 8, 6, &[], &rows);
        // Interlace method is the last byte of IHDR: 8 signature + 8 chunk header + 12.
        file[8 + 8 + 12] = 1;
        assert!(matches!(
            decode(&file),
            Err(DataError::Unsupported(message)) if message.contains("interlaced")
        ));
    }

    #[test]
    fn a_file_that_is_not_a_png_is_refused() {
        assert!(matches!(
            decode(b"not a png at all"),
            Err(DataError::BadMagic { .. })
        ));
    }

    #[test]
    fn a_palette_index_past_the_table_is_an_error() {
        let palette = vec![0u8, 0, 0];
        let rows = vec![vec![7u8]];
        let file = build(1, 1, 8, 3, &[(b"PLTE", palette)], &rows);
        assert!(matches!(
            decode(&file),
            Err(DataError::Corrupt(message)) if message.contains("past the PLTE")
        ));
    }
}
