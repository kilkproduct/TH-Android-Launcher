//! JPEG decoding for the ANM pages TH19 and TH20 store as JPEG streams.
//!
//! From TH19 on, an ANM texture page can be a JPEG stream instead of a PNG or raw pixels:
//! `anm_header11_t` grew a `jpeg_quality` byte, and a device inspection of a TH19 import
//! found thirty-three sheets whose pages are `0xFFD8FF…` — `ebg00-08`, `end00-18`, `sig`,
//! `staff` and `pl14b`…`pl18b`, at 1280x960, 1280x4096 and 512x512. Refusing them is what
//! a launcher without a decoder can do; reading them is what an engine needs, so this is a
//! baseline JPEG decoder.
//!
//! # What it reads
//!
//! Baseline sequential DCT (SOF0) and extended sequential (SOF1), 8-bit samples,
//! Huffman-coded, with restart intervals. One component is grey, three are YCbCr (or RGB
//! when the file says so through an Adobe `APP14` marker with transform 0, or through
//! component ids `R`, `G`, `B`), and four are refused: a CMYK page is not something these
//! games store, and guessing at its colour transform would produce a wrong picture rather
//! than no picture.
//!
//! Chroma subsampling is handled for every ratio JPEG allows (4:4:4, 4:2:2, 4:2:0, 4:1:1
//! and the rest): each component is decoded at its own resolution and then interpolated up
//! to the full one, with the same triangle filter libjpeg's "fancy upsampling" uses. That
//! is what makes a decoded page comparable with `convert`'s own decode of the same file,
//! which is how the tests here check it.
//!
//! # What it does not read
//!
//! Progressive (SOF2), lossless (SOF3) and arithmetic-coded (SOF9 and up) streams are
//! refused **by name**: each is a different decoder rather than a flag, and a page that
//! says "progressive" has to come back as a message an engineer can act on. No TH19 or
//! TH20 page seen so far is progressive — the ones a device build reported are baseline
//! streams, which is why baseline came first.
//!
//! # How it is checked
//!
//! Two ways, because a decoder checked only against itself proves nothing:
//!
//! * `tests/data/jpeg/*.jpg` are written by ImageMagick (`scripts/make-jpeg-fixtures.sh`
//!   holds the exact commands), together with `*.png` decodes of the same files made by
//!   ImageMagick's own libjpeg. The tests decode both and compare pixels, so the colours,
//!   the subsampling and the IDCT are checked against an encoder and a decoder this crate
//!   did not write.
//! * A JPEG built by hand in the tests, byte by byte, covers what `convert` will not
//!   produce here: restart intervals.

use crate::png::Image;
use crate::{DataError, Result};

/// Largest page this decoder will produce, in pixels.
///
/// The biggest ANM page a device report showed is 1280x4096 — 5.2 million pixels — so this
/// is several times the largest real page and still bounds the allocation a corrupt header
/// can ask for.
const MAX_PIXELS: u64 = 32 << 20;

/// The zigzag order: `ZIGZAG[i]` is the natural (row-major) index of the `i`th coefficient.
///
/// JPEG stores quantisation tables and DCT coefficients in this order, running from the
/// low frequencies a viewer notices to the high ones it does not. Everything here works in
/// natural order, so the tables are transposed once while they are read.
const ZIGZAG: [usize; 64] = [
    0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27,
    20, 13, 6, 7, 14, 21, 28, 35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58,
    59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63,
];

/// True when these bytes start with the JPEG `SOI` marker.
///
/// A TH19 ANM page can be a PNG, a JPEG or raw pixels; this is how the first two are told
/// apart from the third without trying each in turn.
pub(crate) fn is_jpeg(bytes: &[u8]) -> bool {
    bytes.len() >= 3 && bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF
}

/// One quantisation table, in natural order.
type Quant = [u16; 64];

/// A canonical Huffman table: how many codes of each length, and the symbols in code order.
#[derive(Debug, Default, Clone)]
struct Huffman {
    /// `counts[len]` is the number of codes of that length; index 0 is unused.
    counts: [u8; 17],
    values: Vec<u8>,
}

impl Huffman {
    /// Reads one `DHT` table and checks it describes a prefix code.
    fn read(counts: &[u8], values: &[u8]) -> Result<Self> {
        if counts.len() != 16 {
            return Err(DataError::corrupt("JPEG Huffman table has no length counts"));
        }
        let mut table = Huffman {
            counts: [0; 17],
            values: values.to_vec(),
        };
        let mut total = 0usize;
        for (index, count) in counts.iter().enumerate() {
            table.counts[index + 1] = *count;
            total += usize::from(*count);
        }
        if total != values.len() {
            return Err(DataError::corrupt(format!(
                "JPEG Huffman table declares {total} codes and lists {}",
                values.len()
            )));
        }
        if total == 0 || total > 256 {
            return Err(DataError::corrupt(format!(
                "JPEG Huffman table holds {total} codes"
            )));
        }
        // A prefix code cannot be over-subscribed: the codes of each length have to fit in
        // the space the previous lengths left over. libjpeg checks this with `left`; without
        // it a corrupt table decodes plausible garbage instead of being refused.
        let mut left: i32 = 1;
        for length in 1..=16 {
            left <<= 1;
            left -= i32::from(table.counts[length]);
            if left < 0 {
                return Err(DataError::corrupt(
                    "JPEG Huffman table is over-subscribed",
                ));
            }
        }
        Ok(table)
    }

    /// Decodes one symbol, most-significant bit first.
    fn decode(&self, bits: &mut Bits<'_>) -> Result<u8> {
        let mut code: i32 = 0;
        let mut first: i32 = 0;
        let mut index: i32 = 0;
        for length in 1..=16 {
            code |= bits.bit()? as i32;
            let count = i32::from(self.counts[length]);
            if code - first < count {
                let position = (index + code - first) as usize;
                return self
                    .values
                    .get(position)
                    .copied()
                    .ok_or_else(|| DataError::corrupt("JPEG Huffman code out of its table"));
            }
            index += count;
            first = (first + count) << 1;
            code <<= 1;
        }
        Err(DataError::corrupt(
            "JPEG scan holds a code that is in no Huffman table",
        ))
    }
}

/// One component of a frame.
#[derive(Debug)]
struct Component {
    id: u8,
    /// Horizontal and vertical sampling factors, 1..=4.
    h: usize,
    v: usize,
    quant: usize,
    dc_table: usize,
    ac_table: usize,
    /// The running DC predictor, reset at every restart.
    predictor: i32,
    /// The component's own samples at its own resolution, `stride * padded_rows` bytes.
    samples: Vec<u8>,
    /// How many bytes one row of the plane takes, rounded up to whole 8x8 blocks.
    stride: usize,
    /// The component's size in samples, before the padding to whole blocks.
    width: usize,
    height: usize,
    /// How each output column and row of the page maps into this component's samples, built
    /// once per page: a page is up to five million pixels and rebuilding the same arithmetic
    /// per pixel is the difference between a page that decodes when it is first drawn and
    /// one that stutters.
    columns: Vec<Weights>,
    rows: Vec<Weights>,
    /// True when the component is at full resolution and needs no interpolation at all.
    exact: bool,
}

/// Where one output column or row lands in a component's samples: between sample `first`
/// and `second`, `blend` of the way across.
#[derive(Debug, Clone, Copy)]
struct Weights {
    first: usize,
    second: usize,
    blend: f32,
}

impl Weights {
    /// One output position at `position` of a plane `count` samples wide, allowing the
    /// interpolation `ratio` (1 for the component that is already the page's size).
    fn new(position: usize, count: usize, ratio: f32) -> Self {
        // The scale is the sampling ratio, not the ratio between the plane and the image: a
        // 4:2:2 chroma plane of an odd-width image is 7 samples for 13 pixels, but the
        // filter libjpeg applies is a factor of two with the last column cropped. Using
        // 7/13 would put every chroma edge a fraction of a pixel off, which showed up as a
        // 36-level error one pixel inside the colour boundary of a test image.
        let source = (position as f32 + 0.5) / ratio - 0.5;
        let whole = source.floor();
        let blend = (source - whole).clamp(0.0, 1.0);
        let clamp = |value: f32| -> usize {
            if value < 0.0 {
                0
            } else {
                (value as usize).min(count.saturating_sub(1))
            }
        };
        Self {
            first: clamp(whole),
            second: clamp(whole + 1.0),
            blend,
        }
    }
}

/// Where the entropy-coded bits are, and which byte comes next.
///
/// Within a scan a `0xFF` byte is followed by `0x00` when it is data, and by a marker
/// otherwise. Reading the fill byte as data is the classic way to turn a valid JPEG into a
/// corrupt one after the first `0xFF` a coefficient happens to produce.
struct Bits<'a> {
    data: &'a [u8],
    position: usize,
    buffer: u32,
    available: u32,
}

impl<'a> Bits<'a> {
    fn new(data: &'a [u8]) -> Self {
        Self {
            data,
            position: 0,
            buffer: 0,
            available: 0,
        }
    }

    fn byte(&mut self) -> Result<u8> {
        let value = *self
            .data
            .get(self.position)
            .ok_or(DataError::Truncated("JPEG scan"))?;
        self.position += 1;
        if value != 0xFF {
            return Ok(value);
        }
        // A marker reached while reading bits is never normal: restarts are taken at MCU
        // boundaries, and a marker anywhere else means the scan is shorter than its header
        // claimed. It is reported rather than skipped, because skipping would resynchronise
        // onto whatever follows and decode the wrong picture.
        let next = *self
            .data
            .get(self.position)
            .ok_or(DataError::Truncated("JPEG scan"))?;
        if next == 0x00 {
            self.position += 1;
            return Ok(0xFF);
        }
        // The marker is named: RST0..RST7 means the scan's MCU count and the file's
        // restart interval disagree, anything else means the scan simply ends early.
        Err(DataError::corrupt(format!(
            "JPEG scan ran into marker FF{next:02X} before its last block"
        )))
    }

    fn bit(&mut self) -> Result<u32> {
        if self.available == 0 {
            let byte = self.byte()?;
            self.buffer = u32::from(byte);
            self.available = 8;
        }
        self.available -= 1;
        Ok((self.buffer >> self.available) & 1)
    }

    /// `count` (0..=16) bits as an unsigned value, most-significant bit first.
    fn bits(&mut self, count: u32) -> Result<i32> {
        debug_assert!(count <= 16);
        let mut value = 0i32;
        for _ in 0..count {
            value = (value << 1) | self.bit()? as i32;
        }
        Ok(value)
    }

    /// Drop the bits left in the current byte, as padding before a restart marker.
    fn align(&mut self) {
        self.available = 0;
    }

    /// Consume the restart marker at `position`, if it is one.
    fn restart(&mut self) -> Result<()> {
        self.align();
        let mut position = self.position;
        // Fill bytes (`0xFF`) may precede a marker.
        while self.data.get(position) == Some(&0xFF) {
            let next = *self
                .data
                .get(position + 1)
                .ok_or(DataError::Truncated("JPEG restart marker"))?;
            if next == 0xFF {
                position += 1;
                continue;
            }
            if (0xD0..=0xD7).contains(&next) {
                self.position = position + 2;
                return Ok(());
            }
            return Err(DataError::corrupt(
                "JPEG scan was shorter than its restart interval says",
            ));
        }
        Err(DataError::corrupt(
            "JPEG restart marker is missing where the interval says it must be",
        ))
    }
}

/// The cosine basis of the inverse DCT, built once per decode.
///
/// `basis[x][u] = 1/2 * C(u) * cos((2x + 1) u π / 16)`, with `C(0) = 1/√2` and `C(u) = 1`
/// otherwise, so that a block's samples are `Σ_u Σ_v basis[x][u] basis[y][v] F(u, v)` and a
/// DC-only block comes out as `DC / 8`. The transform is written out rather than optimised:
/// a page is decoded once when it is first drawn, and a separable 8x8 pass with the zero-
/// coefficient rows skipped is fast enough that a table-driven IDCT would be added
/// complexity for no reader-visible gain.
struct Basis {
    values: [[f32; 8]; 8],
}

impl Basis {
    fn new() -> Self {
        let mut values = [[0f32; 8]; 8];
        for (x, row) in values.iter_mut().enumerate() {
            for (u, value) in row.iter_mut().enumerate() {
                let scale = if u == 0 {
                    0.5 / std::f32::consts::SQRT_2
                } else {
                    0.5
                };
                let angle = ((2 * x + 1) as f32 * u as f32 * std::f32::consts::PI) / 16.0;
                *value = scale * angle.cos();
            }
        }
        Self { values }
    }

    /// Turns dequantised coefficients (natural order) into 64 samples.
    fn transform(&self, coefficients: &[i32; 64], out: &mut [u8; 64]) {
        // Rows first. A row with no non-zero coefficient contributes nothing, which is the
        // common case at high quality: most blocks carry only a handful of coefficients.
        let mut temporary = [0f32; 64];
        for v in 0..8 {
            let row = &coefficients[v * 8..v * 8 + 8];
            if row.iter().all(|coefficient| *coefficient == 0) {
                continue;
            }
            for x in 0..8 {
                let mut sum = 0f32;
                for u in 0..8 {
                    sum += row[u] as f32 * self.values[x][u];
                }
                temporary[v * 8 + x] = sum;
            }
        }
        for x in 0..8 {
            for y in 0..8 {
                let mut sum = 0f32;
                for v in 0..8 {
                    sum += temporary[v * 8 + x] * self.values[y][v];
                }
                // The level shift is part of JPEG: samples are signed around 128.
                let sample = sum + 128.0;
                out[y * 8 + x] = if sample <= 0.0 {
                    0
                } else if sample >= 255.0 {
                    255
                } else {
                    (sample + 0.5) as u8
                };
            }
        }
    }
}

/// A JPEG stream: its frame header, its tables and its decoded component samples.
struct Frame {
    width: usize,
    height: usize,
    components: Vec<Component>,
    max_h: usize,
    max_v: usize,
    quant: [Quant; 4],
    dc_tables: [Option<Huffman>; 4],
    ac_tables: [Option<Huffman>; 4],
    restart_interval: usize,
    /// How to turn the components into red, green and blue: `true` when they already are.
    direct_rgb: bool,
    /// What a scan did not hold: one entry per scan whose entropy data ended early.
    partial: Vec<String>,
}

impl Frame {
    /// Units per MCU column and row, i.e. the number of 8x8 blocks across the image.
    fn mcu_columns(&self) -> usize {
        self.width.div_ceil(8 * self.max_h)
    }

    fn mcu_rows(&self) -> usize {
        self.height.div_ceil(8 * self.max_v)
    }

    /// Decodes one block of `component` and writes it into the component's plane.
    fn decode_block(
        &mut self,
        bits: &mut Bits<'_>,
        basis: &Basis,
        component: usize,
        block_x: usize,
        block_y: usize,
    ) -> Result<()> {
        // The fields are destructured so the tables can be borrowed while the component's
        // predictor and samples are written: they live in different fields of the frame.
        let Frame {
            components,
            dc_tables,
            ac_tables,
            quant,
            ..
        } = self;
        let selected = components
            .get(component)
            .ok_or_else(|| DataError::corrupt("JPEG block names a component outside the frame"))?;
        let dc_table = dc_tables
            .get(selected.dc_table)
            .and_then(|table| table.as_ref())
            .ok_or_else(|| {
                DataError::corrupt(format!(
                    "JPEG scan uses DC table {} which the file does not define",
                    selected.dc_table
                ))
            })?;
        let ac_table = ac_tables
            .get(selected.ac_table)
            .and_then(|table| table.as_ref())
            .ok_or_else(|| {
                DataError::corrupt(format!(
                    "JPEG scan uses AC table {} which the file does not define",
                    selected.ac_table
                ))
            })?;
        let quant = quant.get(selected.quant).copied().ok_or_else(|| {
            DataError::corrupt(format!(
                "JPEG block uses quantisation table {} which the file does not define",
                selected.quant
            ))
        })?;

        let mut coefficients = [0i32; 64];
        // The DC coefficient is coded as a difference from the previous block's.
        let size = dc_table.decode(bits)? as u32;
        if size > 15 {
            return Err(DataError::corrupt("JPEG DC difference is 16 bits"));
        }
        let difference = extend(bits.bits(size)?, size);
        let selected = &mut components[component];
        let predictor = selected
            .predictor
            .checked_add(difference)
            .ok_or_else(|| DataError::corrupt("JPEG DC predictor overflows"))?;
        selected.predictor = predictor;
        coefficients[0] = predictor * i32::from(quant[0]);

        let mut position = 1usize;
        while position < 64 {
            let symbol = ac_table.decode(bits)?;
            let run = usize::from(symbol >> 4);
            let size = u32::from(symbol & 0x0f);
            if size == 0 {
                if run == 15 {
                    // Sixteen zero coefficients: part of a long run.
                    position += 16;
                    if position > 64 {
                        return Err(DataError::corrupt(format!(
                            "JPEG zero run leaves the block at coefficient {position}"
                        )));
                    }
                    continue;
                }
                break; // end of block
            }
            position += run;
            if position > 63 {
                return Err(DataError::corrupt(format!(
                    "JPEG AC coefficient leaves the block: symbol {symbol:02x} puts it at \
                     coefficient {position} of 64"
                )));
            }
            let value = extend(bits.bits(size)?, size);
            let natural = ZIGZAG[position];
            coefficients[natural] = value * i32::from(quant[natural]);
            position += 1;
        }

        let mut samples = [0u8; 64];
        basis.transform(&coefficients, &mut samples);
        let selected = &mut components[component];
        for row in 0..8 {
            let destination = (block_y * 8 + row) * selected.stride + block_x * 8;
            let source = row * 8;
            if destination + 8 <= selected.samples.len() {
                selected.samples[destination..destination + 8]
                    .copy_from_slice(&samples[source..source + 8]);
            }
        }
        Ok(())
    }

    /// Decodes one scan: every MCU of the frame, or every block of a single component.
    fn decode_scan(&mut self, scan: &[usize], data: &[u8]) -> Result<()> {
        let basis = Basis::new();
        let mut bits = Bits::new(data);
        let interleaved = scan.len() > 1;
        let (columns, rows) = if interleaved {
            (self.mcu_columns(), self.mcu_rows())
        } else {
            let component = &self.components[scan[0]];
            (
                self.width
                    .saturating_mul(component.h)
                    .div_ceil(8 * self.max_h),
                self.height
                    .saturating_mul(component.v)
                    .div_ceil(8 * self.max_v),
            )
        };
        // How many blocks this scan should hold, so a scan that stops early can say how much
        // of the image it left flat.
        let blocks_per_mcu: usize = if interleaved {
            scan.iter()
                .map(|index| self.components[*index].h * self.components[*index].v)
                .sum()
        } else {
            1
        };
        let total_blocks = columns * rows * blocks_per_mcu;
        let mut decoded = 0usize;
        let mut since_restart = 0usize;
        for row in 0..rows {
            for column in 0..columns {
                if self.restart_interval > 0 && since_restart == self.restart_interval {
                    bits.restart()?;
                    for component in &mut self.components {
                        component.predictor = 0;
                    }
                    since_restart = 0;
                }
                for index in scan {
                    let (h, v) = {
                        let component = &self.components[*index];
                        if interleaved {
                            (component.h, component.v)
                        } else {
                            (1, 1)
                        }
                    };
                    for block_y in 0..v {
                        for block_x in 0..h {
                            let target_x = if interleaved { column * h + block_x } else { column };
                            let target_y = if interleaved { row * v + block_y } else { row };
                            // Every failure inside a block says which block: a sheet can
                            // be a million blocks, and "the scan ran into a marker" alone
                            // does not say whether it broke on the first one.
                            if let Err(error) =
                                self.decode_block(&mut bits, &basis, *index, target_x, target_y)
                            {
                                // The error names the block: a sheet can be a million blocks,
                                // and "the scan ran into a marker" alone does not say whether
                                // it broke on the first one.
                                let place = format!(
                                    "JPEG block ({target_x}, {target_y}) of component {index}, \
                                     MCU ({column}, {row}) of {columns}x{rows}"
                                );
                                let reason = match error {
                                    DataError::Corrupt(what) => what,
                                    DataError::Truncated(what) => {
                                        format!("the scan ends before the block does, in {what}")
                                    }
                                    other => return Err(other),
                                };
                                // The scan's own data stops here, and that is the file's
                                // statement about its image, not a defect in this reader: four
                                // TH19 and TH20 pages are baseline frames whose entropy data
                                // ends about halfway and is followed by an APP15 segment.
                                // Refusing the page leaves the engine with no texture at all;
                                // decoding the blocks the file does hold leaves it with the
                                // top of the image and a note saying what is flat.
                                self.partial.push(format!(
                                    "{place}: {reason}; {decoded} of {total_blocks} blocks \
                                     decoded and the rest of the image is left flat"
                                ));
                                return Ok(());
                            }
                            decoded += 1;
                        }
                    }
                }
                since_restart += 1;
            }
        }
        Ok(())
    }

    /// The full-resolution sample of `component` at (`x`, `y`), interpolated upwards.
    ///
    /// The weights are the triangle filter libjpeg applies when it upsamples by two: for a
    /// horizontal factor of two, output pixel `2i` is `(3 p[i] + p[i-1]) / 4` and `2i+1` is
    /// `(3 p[i] + p[i+1]) / 4`, with the edges clamped. The same filter vertically, and it
    /// generalises to the other ratios JPEG allows.
    fn sample(&self, component: usize, x: usize, y: usize) -> u8 {
        let component = &self.components[component];
        let column = component.columns[x];
        let row = component.rows[y];
        let at = |column: usize, row: usize| -> f32 {
            f32::from(component.samples[row * component.stride + column])
        };
        if component.exact {
            return at(column.first, row.first) as u8;
        }
        let top = at(column.first, row.first) * (1.0 - column.blend)
            + at(column.second, row.first) * column.blend;
        let bottom = at(column.first, row.second) * (1.0 - column.blend)
            + at(column.second, row.second) * column.blend;
        let value = top * (1.0 - row.blend) + bottom * row.blend;
        if value <= 0.0 {
            0
        } else if value >= 255.0 {
            255
        } else {
            (value + 0.5) as u8
        }
    }

    /// Builds every component's interpolation weights, once per page.
    fn prepare(&mut self) {
        let (page_width, page_height, max_h, max_v) = (self.width, self.height, self.max_h, self.max_v);
        for component in &mut self.components {
            let ratio_x = max_h as f32 / component.h as f32;
            let ratio_y = max_v as f32 / component.v as f32;
            component.exact = ratio_x == 1.0 && ratio_y == 1.0;
            component.columns = (0..page_width)
                .map(|x| Weights::new(x, component.width, ratio_x))
                .collect();
            component.rows = (0..page_height)
                .map(|y| Weights::new(y, component.height, ratio_y))
                .collect();
        }
    }
}

/// A JPEG coefficient's magnitude, sign-extended: `value` is `size` bits long and the
/// values below the half way point are negative.
fn extend(value: i32, size: u32) -> i32 {
    if size == 0 {
        return 0;
    }
    let threshold = 1 << (size - 1);
    if value < threshold {
        value - (1 << size) + 1
    } else {
        value
    }
}

/// Notes about pages that decoded with part of their image missing.
///
/// A page whose scan data stops early still has pixels; the note says where it stopped and
/// how much is left flat, so the inspection document can report the page as that rather than
/// as a whole one. Bounded, because a session decodes a handful of pages and a note is only
/// interesting until it has been read.
///
/// Per thread, because who decoded a page and who is writing a document about it are the same
/// thread, and two threads' pages must not end up in one another's documents.
thread_local! {
    static PARTIAL_NOTES: std::cell::RefCell<Vec<String>> = std::cell::RefCell::new(Vec::new());
}
const PARTIAL_NOTES_KEPT: usize = 64;

/// Record what a page did not hold.
fn record_partial(notes: Vec<String>) {
    PARTIAL_NOTES.with(|stored| {
        let mut stored = stored.borrow_mut();
        for note in notes {
            if stored.len() < PARTIAL_NOTES_KEPT {
                stored.push(note);
            }
        }
    });
}

/// Take the notes recorded on this thread since the last call.
///
/// An inspection collects them per entry, so the sheet that holds a page with a short scan is
/// named in the document beside it.
pub fn take_partial_notes() -> Vec<String> {
    PARTIAL_NOTES.with(|stored| std::mem::take(&mut *stored.borrow_mut()))
}

/// Decodes a JPEG stream into RGBA8 pixels.
pub fn decode(data: &[u8]) -> Result<Image> {
    if !is_jpeg(data) {
        return Err(DataError::BadMagic {
            found: data.iter().take(4).map(|byte| format!("{byte:02x}")).collect(),
            expected: "a JPEG stream starting FFD8FF",
        });
    }
    let mut frame: Option<Frame> = None;
    let mut restart_interval = 0usize;
    let mut direct_rgb = false;
    let mut quant: [Quant; 4] = [[0; 64]; 4];
    let mut dc_tables: [Option<Huffman>; 4] = [None, None, None, None];
    let mut ac_tables: [Option<Huffman>; 4] = [None, None, None, None];
    let mut position = 2usize;

    loop {
        // Every marker starts with 0xFF; fill bytes may repeat it.
        while data.get(position) == Some(&0xFF) && data.get(position + 1) == Some(&0xFF) {
            position += 1;
        }
        if position >= data.len() {
            // The stream ends where a marker would start: every segment and scan it holds has
            // been read, and what is missing is the end-of-image marker. A page cut short
            // like this is a page the game's own data may well hold, and refusing it after
            // decoding all of its scan would throw away the image for the want of two bytes.
            break;
        }
        if data.get(position) != Some(&0xFF) {
            return Err(DataError::corrupt(
                "JPEG stream holds no marker where one is required",
            ));
        }
        let marker = *data
            .get(position + 1)
            .ok_or(DataError::Truncated("JPEG marker"))?;
        position += 2;
        match marker {
            0xD8 => continue, // start of image, already checked
            0xD9 => break,     // end of image
            // Markers with no length field.
            0x01 | 0xD0..=0xD7 => continue,
            0xDB => {
                // Quantisation tables: any number of them, each 8-bit or 16-bit.
                let length = segment_length(data, position)?;
                let mut cursor = position + 2;
                let end = position + length;
                while cursor < end {
                    let header = *data
                        .get(cursor)
                        .ok_or(DataError::Truncated("JPEG quantisation table"))?;
                    let precision = header >> 4;
                    let index = usize::from(header & 0x0f);
                    if index > 3 {
                        return Err(DataError::corrupt(format!(
                            "JPEG quantisation table {index} is out of range"
                        )));
                    }
                    cursor += 1;
                    if precision > 1 {
                        return Err(DataError::corrupt(format!(
                            "JPEG quantisation table {index} has precision {precision}"
                        )));
                    }
                    let width = if precision == 0 { 1 } else { 2 };
                    let needed = 64 * width;
                    let bytes = data
                        .get(cursor..cursor + needed)
                        .ok_or(DataError::Truncated("JPEG quantisation table"))?;
                    for step in 0..64 {
                        let value = if precision == 0 {
                            u16::from(bytes[step])
                        } else {
                            u16::from_be_bytes([bytes[step * 2], bytes[step * 2 + 1]])
                        };
                        quant[index][ZIGZAG[step]] = value;
                    }
                    cursor += needed;
                }
                position = end;
            }
            0xC4 => {
                // Huffman tables.
                let length = segment_length(data, position)?;
                let mut cursor = position + 2;
                let end = position + length;
                while cursor < end {
                    let header = *data
                        .get(cursor)
                        .ok_or(DataError::Truncated("JPEG Huffman table"))?;
                    cursor += 1;
                    let class = header >> 4;
                    let index = usize::from(header & 0x0f);
                    if index > 3 || class > 1 {
                        return Err(DataError::corrupt(format!(
                            "JPEG Huffman table {class}/{index} is out of range"
                        )));
                    }
                    let counts = data
                        .get(cursor..cursor + 16)
                        .ok_or(DataError::Truncated("JPEG Huffman table"))?;
                    cursor += 16;
                    let total: usize = counts.iter().map(|count| usize::from(*count)).sum();
                    let values = data
                        .get(cursor..cursor + total)
                        .ok_or(DataError::Truncated("JPEG Huffman table"))?;
                    cursor += total;
                    let table = Huffman::read(counts, values)?;
                    if class == 0 {
                        dc_tables[index] = Some(table);
                    } else {
                        ac_tables[index] = Some(table);
                    }
                }
                position = end;
            }
            0xDD => {
                // Restart interval, in MCUs.
                let length = segment_length(data, position)?;
                let value = data
                    .get(position + 2..position + 4)
                    .ok_or(DataError::Truncated("JPEG restart interval"))?;
                restart_interval = usize::from(u16::from_be_bytes([value[0], value[1]]));
                position += length;
            }
            0xC0 | 0xC1 => {
                let length = segment_length(data, position)?;
                let (width, height, components) = read_frame(data, position)?;
                let max_h = components.iter().map(|c| c.h).max().unwrap_or(1);
                let max_v = components.iter().map(|c| c.v).max().unwrap_or(1);
                if max_h == 0 || max_v == 0 || max_h > 4 || max_v > 4 {
                    return Err(DataError::corrupt(format!(
                        "JPEG sampling factors are {max_h}x{max_v}, which is not 1..=4"
                    )));
                }
                // Each component's plane is its own resolution, rounded up to whole blocks.
                let mut built = Vec::with_capacity(components.len());
                for component in components {
                    let horizontal = (width * component.h).div_ceil(max_h);
                    let vertical = (height * component.v).div_ceil(max_v);
                    let stride = horizontal.div_ceil(8) * 8;
                    let padded_rows = vertical.div_ceil(8) * 8;
                    if stride == 0 || padded_rows == 0 {
                        return Err(DataError::corrupt(
                            "JPEG component has a sampling factor of zero",
                        ));
                    }
                    built.push(Component {
                        // 128 is what a block of zero coefficients decodes to, so a block
                        // the file does not hold (a scan that stops early) reads as neutral
                        // grey rather than as black, and a chroma plane it does not hold does
                        // not tint the page.
                        samples: vec![128; stride * padded_rows],
                        stride,
                        width: horizontal,
                        height: vertical,
                        columns: Vec::new(),
                        rows: Vec::new(),
                        exact: false,
                        ..component
                    });
                }
                frame = Some(Frame {
                    width,
                    height,
                    components: built,
                    max_h,
                    max_v,
                    quant,
                    dc_tables: dc_tables.clone(),
                    ac_tables: ac_tables.clone(),
                    restart_interval,
                    direct_rgb,
                    partial: Vec::new(),
                });
                position += length;
            }
            0xC2 => {
                return Err(DataError::Unsupported(
                    "a progressive JPEG page (SOF2); this build decodes baseline and \
                     extended-sequential streams, and a progressive page needs a second \
                     decoder rather than a flag"
                        .into(),
                ))
            }
            0xC3 | 0xC5..=0xC7 | 0xC8..=0xCB | 0xCD..=0xCF => {
                return Err(DataError::Unsupported(format!(
                    "a JPEG page with marker {marker:02X} (lossless or arithmetic-coded), \
                     which this build does not decode"
                )))
            }
            0xDA => {
                let frame = frame.as_mut().ok_or_else(|| {
                    DataError::corrupt("JPEG scan appears before its frame header")
                })?;
                let (scan, offset) = read_scan(data, position, frame)?;
                // Everything the frame header asked for has to be in place before the scan
                // is decoded: a table defined after its scan cannot help it.
                frame.quant = quant;
                frame.dc_tables = dc_tables.clone();
                frame.ac_tables = ac_tables.clone();
                frame.restart_interval = restart_interval;
                frame.direct_rgb = direct_rgb;
                frame.decode_scan(&scan, &data[offset..])?;
                // A scan that stopped early has said everything it has to say. The bytes
                // behind it are not a marker walk a reader can trust, and following them is
                // how a half-decoded page came back as "no marker where one is required" on a
                // device: TH19's `ebg04`, `end03`, `end12` and `title`, TH20's `ebg04`,
                // `e01a3` and `e00a4` all failed that way *after* their scans had decoded.
                if !frame.partial.is_empty() {
                    break;
                }
                // Find where the scan's own data ends: the next marker that is not stuffed
                // data and not a restart.
                position = scan_end(data, offset);
            }
            0xE0..=0xEF => {
                let length = segment_length(data, position)?;
                if marker == 0xEE {
                    // Adobe APP14: the transform byte says whether three components are
                    // YCbCr (1), RGB (0) or YCCK (2).
                    let segment = data
                        .get(position + 2..position + length)
                        .ok_or(DataError::Truncated("JPEG Adobe marker"))?;
                    if segment.len() >= 12 && &segment[..5] == b"Adobe" {
                        let transform = segment[11];
                        direct_rgb = transform == 0;
                        if transform == 2 {
                            return Err(DataError::Unsupported(
                                "a JPEG page with a YCCK colour transform".into(),
                            ));
                        }
                    }
                }
                position += length;
            }
            _ => {
                // Any other segment carries its own length and can be skipped.
                let length = segment_length(data, position)?;
                position += length;
            }
        }
    }

    let frame = frame.ok_or_else(|| DataError::corrupt("JPEG stream ends before its frame"))?;
    let partial = frame.partial.clone();
    let image = assemble(frame)?;
    if !partial.is_empty() {
        record_partial(partial);
    }
    Ok(image)
}

/// The length field of the segment at `position`, which counts its own two bytes.
fn segment_length(data: &[u8], position: usize) -> Result<usize> {
    let bytes = data
        .get(position..position + 2)
        .ok_or(DataError::Truncated("JPEG segment length"))?;
    let length = usize::from(u16::from_be_bytes([bytes[0], bytes[1]]));
    if length < 2 {
        return Err(DataError::corrupt(format!(
            "JPEG segment declares a length of {length} bytes"
        )));
    }
    Ok(length)
}

/// Reads a frame header: its size and its components, with sampling factors and tables.
fn read_frame(data: &[u8], position: usize) -> Result<(usize, usize, Vec<Component>)> {
    let length = segment_length(data, position)?;
    let segment = data
        .get(position + 2..position + length)
        .ok_or(DataError::Truncated("JPEG frame header"))?;
    if segment.len() < 6 {
        return Err(DataError::Truncated("JPEG frame header"));
    }
    let precision = segment[0];
    if precision != 8 {
        return Err(DataError::Unsupported(format!(
            "a JPEG page with {precision}-bit samples; only 8-bit is decoded"
        )));
    }
    let height = usize::from(u16::from_be_bytes([segment[1], segment[2]]));
    let width = usize::from(u16::from_be_bytes([segment[3], segment[4]]));
    let count = usize::from(segment[5]);
    if width == 0 || height == 0 {
        return Err(DataError::corrupt(format!(
            "JPEG page declares {width}x{height} pixels"
        )));
    }
    if (width as u64) * (height as u64) > MAX_PIXELS {
        return Err(DataError::Unsupported(format!(
            "a {width}x{height} JPEG page is larger than this build decodes"
        )));
    }
    if !(1..=4).contains(&count) {
        return Err(DataError::Unsupported(format!(
            "a JPEG page with {count} colour components"
        )));
    }
    if segment.len() < 6 + count * 3 {
        return Err(DataError::Truncated("JPEG frame header"));
    }
    let mut components = Vec::with_capacity(count);
    for index in 0..count {
        let base = 6 + index * 3;
        let id = segment[base];
        let sampling = segment[base + 1];
        let h = usize::from(sampling >> 4);
        let v = usize::from(sampling & 0x0f);
        if h == 0 || v == 0 {
            return Err(DataError::corrupt(format!(
                "JPEG component {id} samples {h}x{v}"
            )));
        }
        components.push(Component {
            id,
            h,
            v,
            quant: usize::from(segment[base + 2]),
            dc_table: 0,
            ac_table: 0,
            predictor: 0,
            samples: Vec::new(),
            stride: 0,
            width: 0,
            height: 0,
            columns: Vec::new(),
            rows: Vec::new(),
            exact: false,
        });
    }
    Ok((width, height, components))
}

/// Reads a scan header and returns the component indexes it covers plus where its data starts.
fn read_scan(data: &[u8], position: usize, frame: &mut Frame) -> Result<(Vec<usize>, usize)> {
    let length = segment_length(data, position)?;
    let segment = data
        .get(position + 2..position + length)
        .ok_or(DataError::Truncated("JPEG scan header"))?;
    if segment.is_empty() {
        return Err(DataError::Truncated("JPEG scan header"));
    }
    let count = usize::from(segment[0]);
    if count == 0 || count > 4 || segment.len() < 1 + count * 2 + 3 {
        return Err(DataError::corrupt(format!(
            "JPEG scan header lists {count} components in {} bytes",
            segment.len()
        )));
    }
    let mut scan = Vec::with_capacity(count);
    for index in 0..count {
        let id = segment[1 + index * 2];
        let tables = segment[2 + index * 2];
        let found = frame
            .components
            .iter()
            .position(|component| component.id == id)
            .ok_or_else(|| {
                DataError::corrupt(format!(
                    "JPEG scan names component {id}, which the frame does not have"
                ))
            })?;
        // The scan header's table selectors are what the entropy coder uses; the frame's
        // samples are per component, so both are kept on the component.
        frame.components[found].dc_table = usize::from(tables >> 4);
        frame.components[found].ac_table = usize::from(tables & 0x0f);
        scan.push(found);
    }
    // Baseline scans cover the whole spectrum in one pass with no successive approximation.
    let base = 1 + count * 2;
    let (spectral_start, spectral_end, approximation) =
        (segment[base], segment[base + 1], segment[base + 2]);
    if spectral_start != 0 || spectral_end != 63 || approximation != 0 {
        return Err(DataError::Unsupported(format!(
            "a JPEG scan with spectral selection {spectral_start}..{spectral_end} and \
             successive approximation {approximation:#04x}; that is progressive coding, \
             which this build does not decode"
        )));
    }
    Ok((scan, position + length))
}

/// Where the next marker starts, given a scan's data beginning at `position`.
///
/// After the last MCU the stream carries padding bits, then a marker. Walking forward to the
/// first `0xFF` followed by something that is neither `0x00` (stuffed data) nor a restart
/// (`0xD0..=0xD7`) finds it; the decoder itself has already refused a marker that appeared
/// inside the scan, so this only runs past real padding.
/// A walk of the stream's markers, for the message a page that will not decode carries.
///
/// A JPEG that decodes is not interesting; one that does not is, and "the scan ran into a
/// marker" does not say what the file is. This walks the segments — frame header, restart
/// interval, each scan and the markers inside it — and states them in one line, so a device
/// document shows whether a file carries restarts without an interval, several scans, a
/// frame header that disagrees with its own scans, or a marker where the entropy data
/// should be. Every read is bounds-checked and the walk stops at the first thing it cannot
/// follow, naming the offset where it stopped.
pub fn describe(data: &[u8]) -> String {
    if !is_jpeg(data) {
        return "not a JPEG stream".to_string();
    }
    let mut frame = "no SOF".to_string();
    let mut restart = "no DRI".to_string();
    let mut scans: Vec<String> = Vec::new();
    let mut position = 2usize;
    let mut segments = 0usize;

    while segments < 32 && position + 1 < data.len() {
        segments += 1;
        if data[position] != 0xFF {
            scans.push(format!(
                "the walk stops at offset {position} on byte {:02X}, not a marker",
                data[position]
            ));
            break;
        }
        let mut at = position;
        while data.get(at + 1) == Some(&0xFF) {
            at += 1;
        }
        let Some(&marker) = data.get(at + 1) else {
            break;
        };
        position = at + 2;
        if marker == 0xD9 {
            break;
        }
        if marker == 0x01 || (0xD0..=0xD7).contains(&marker) {
            continue;
        }
        let Some(length) = segment_length(data, position).ok() else {
            scans.push(format!("marker FF{marker:02X} at {at} has no length"));
            break;
        };
        let body = position + 2;
        // Every SOF marker names its coding: SOF0 baseline, SOF1 extended sequential, SOF2
        // progressive, SOF9 arithmetic. The three that are not frame headers inside that
        // range are DHT (C4), JPG (C8) and DAC (CC).
        if (0xC0..=0xCF).contains(&marker) && !matches!(marker, 0xC4 | 0xC8 | 0xCC) {
            // precision, height, width, components, then each component's sampling byte.
            let header = data.get(body..body + 6);
            if let Some(header) = header {
                let precision = header[0];
                let height = u16::from_be_bytes([header[1], header[2]]);
                let width = u16::from_be_bytes([header[3], header[4]]);
                let components = header[5];
                let mut sampling = Vec::new();
                for index in 0..components as usize {
                    // Each component is `id, sampling, quantisation table`.
                    let at = body + 6 + index * 3 + 1;
                    if let Some(byte) = data.get(at) {
                        sampling.push(format!("{}x{}", byte >> 4, byte & 0x0f));
                    }
                }
                frame = format!(
                    "SOF{:X} {width}x{height} {precision}-bit, {components} component(s) \
                     sampled {}",
                    marker - 0xC0,
                    sampling.join(" ")
                );
            }
        } else if marker == 0xDD {
            if let Some(value) = data.get(body..body + 2) {
                restart = format!(
                    "DRI every {} MCU(s)",
                    u16::from_be_bytes([value[0], value[1]])
                );
            }
        } else if marker == 0xDA {
            // The scan: its entropy data runs until a marker that is not a restart.
            let mut cursor = position + length - 2;
            let start = cursor;
            let mut restarts = 0usize;
            let mut found = None;
            while cursor + 1 < data.len() {
                if data[cursor] == 0xFF {
                    let next = data[cursor + 1];
                    if (0xD0..=0xD7).contains(&next) {
                        restarts += 1;
                        cursor += 2;
                        continue;
                    }
                    if next != 0x00 && next != 0xFF {
                        found = Some((cursor, next));
                        break;
                    }
                }
                cursor += 1;
            }
            match found {
                Some((end, next)) => {
                    scans.push(format!(
                        "scan[{}] {} bytes, {restarts} restart(s), then FF{next:02X} at {end}",
                        scans.len(),
                        end - start
                    ));
                    position = end;
                }
                None => {
                    scans.push(format!(
                        "scan[{}] {} bytes, {restarts} restart(s), then the stream ends",
                        scans.len(),
                        data.len() - start
                    ));
                    break;
                }
            }
        }
        // Any marker that is not a scan is skipped by its own length; a scan moved the
        // position to the marker that ends it.
        if marker != 0xDA {
            position += length;
        }
    }
    if scans.is_empty() {
        scans.push("no scan".to_string());
    }
    format!("{frame}, {restart}, {}", scans.join("; "))
}

fn scan_end(data: &[u8], position: usize) -> usize {
    let mut cursor = position;
    while cursor + 1 < data.len() {
        if data[cursor] == 0xFF {
            let next = data[cursor + 1];
            if next != 0x00 && next != 0xFF && !(0xD0..=0xD7).contains(&next) {
                return cursor;
            }
        }
        cursor += 1;
    }
    data.len()
}

/// Turns decoded component samples into RGBA8.
fn assemble(mut frame: Frame) -> Result<Image> {
    let width = frame.width;
    let height = frame.height;
    frame.prepare();
    let mut rgba = vec![0u8; width * height * 4];
    let count = frame.components.len();
    // Component ids `R`, `G`, `B` mean the samples already are red, green and blue, which is
    // how a few encoders (and ImageMagick's `-define jpeg:colorspace=0`) store RGB.
    let ids_are_rgb = count == 3
        && frame.components[0].id == b'R'
        && frame.components[1].id == b'G'
        && frame.components[2].id == b'B';
    let direct = frame.direct_rgb || ids_are_rgb;
    for y in 0..height {
        for x in 0..width {
            let index = (y * width + x) * 4;
            let pixel = match count {
                1 => {
                    let grey = frame.sample(0, x, y);
                    [grey, grey, grey, 255]
                }
                3 => {
                    let first = frame.sample(0, x, y);
                    let second = frame.sample(1, x, y);
                    let third = frame.sample(2, x, y);
                    if direct {
                        [first, second, third, 255]
                    } else {
                        ycbcr_to_rgb(first, second, third)
                    }
                }
                other => {
                    return Err(DataError::Unsupported(format!(
                        "a JPEG page with {other} colour components"
                    )))
                }
            };
            rgba[index..index + 4].copy_from_slice(&pixel);
        }
    }
    Ok(Image {
        width: width as u32,
        height: height as u32,
        rgba,
    })
}

/// JFIF's YCbCr to RGB, with the standard fixed-point coefficients.
fn ycbcr_to_rgb(luma: u8, blue_difference: u8, red_difference: u8) -> [u8; 4] {
    let y = f32::from(luma);
    let cb = f32::from(blue_difference) - 128.0;
    let cr = f32::from(red_difference) - 128.0;
    let clamp = |value: f32| -> u8 {
        if value <= 0.0 {
            0
        } else if value >= 255.0 {
            255
        } else {
            (value + 0.5) as u8
        }
    };
    [
        clamp(y + 1.402 * cr),
        clamp(y - 0.344_136 * cb - 0.714_136 * cr),
        clamp(y + 1.772 * cb),
        255,
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The fixtures `scripts/make-jpeg-fixtures.sh` writes: a JPEG from ImageMagick's
    /// encoder and ImageMagick's own decode of it, which is what this decoder is measured
    /// against. Both are in the repository so the test needs no tools to run.
    const FIXTURES: &[(&str, &[u8], &[u8])] = &[
        (
            "shapes-32x24-420",
            include_bytes!("../tests/data/jpeg/shapes-32x24-420.jpg"),
            include_bytes!("../tests/data/jpeg/shapes-32x24-420.png"),
        ),
        (
            "odd-13x11-422",
            include_bytes!("../tests/data/jpeg/odd-13x11-422.jpg"),
            include_bytes!("../tests/data/jpeg/odd-13x11-422.png"),
        ),
        (
            "grey-16x16",
            include_bytes!("../tests/data/jpeg/grey-16x16.jpg"),
            include_bytes!("../tests/data/jpeg/grey-16x16.png"),
        ),
        (
            "smooth-24x24-444",
            include_bytes!("../tests/data/jpeg/smooth-24x24-444.jpg"),
            include_bytes!("../tests/data/jpeg/smooth-24x24-444.png"),
        ),
        (
            "flat-16x16-444",
            include_bytes!("../tests/data/jpeg/flat-16x16-444.jpg"),
            include_bytes!("../tests/data/jpeg/flat-16x16-444.png"),
        ),
    ];

    /// What the difference between two decodes of the same file looks like.
    struct Difference {
        largest: i32,
        average: f64,
        /// Where the largest difference is, and what the two decodes said there: a failure
        /// message that names the pixel is the difference between a five-minute fix and an
        /// afternoon of bisecting.
        worst: String,
    }

    /// Decodes a fixture pair and measures how far this decoder is from ImageMagick's.
    ///
    /// A tolerance is needed for two reasons that are both allowed by the standard: the
    /// inverse DCT is not exact in any implementation (libjpeg uses an integer one; this is
    /// a float one), and chroma upsampling filters are not specified at all. A few levels
    /// either way is normal; a wrong colour transform, a wrong zigzag or a subsampled plane
    /// read at the wrong scale is thousands.
    fn compare(name: &str, jpeg: &[u8], reference: &[u8]) -> Difference {
        let decoded = decode(jpeg).unwrap_or_else(|error| panic!("{name}: {error}"));
        let expected = crate::png::decode(reference)
            .unwrap_or_else(|error| panic!("{name}: the reference PNG: {error}"));
        assert_eq!(
            (decoded.width, decoded.height),
            (expected.width, expected.height),
            "{name}: the two decodes disagree about the size"
        );
        let mut largest = 0i32;
        let mut total = 0i64;
        let mut worst = String::from("none");
        for (index, (left, right)) in decoded
            .rgba
            .chunks_exact(4)
            .zip(expected.rgba.chunks_exact(4))
            .enumerate()
        {
            assert_eq!(left[3], 255, "{name}: pixel {index} is not opaque");
            assert_eq!(right[3], 255, "{name}: the reference pixel {index} is not opaque");
            for channel in 0..3 {
                let difference = i32::from(left[channel]) - i32::from(right[channel]);
                if difference.abs() > largest {
                    largest = difference.abs();
                    worst = format!(
                        "({}, {}) channel {channel}: {} where ImageMagick says {}",
                        index % decoded.width as usize,
                        index / decoded.width as usize,
                        left[channel],
                        right[channel]
                    );
                }
                total += i64::from(difference.abs());
            }
        }
        let count = i64::from(decoded.width) * i64::from(decoded.height) * 3;
        Difference {
            largest,
            average: total as f64 / count as f64,
            worst,
        }
    }

    #[test]
    fn every_fixture_decodes_to_what_imagemagick_decoded() {
        for (name, jpeg, reference) in FIXTURES {
            let difference = compare(name, jpeg, reference);
            assert!(
                difference.largest <= 3,
                "{name}: a channel is {} levels off at {}; the average is {:.2}",
                difference.largest,
                difference.worst,
                difference.average
            );
            assert!(
                difference.average <= 0.5,
                "{name}: the average error is {:.2} levels",
                difference.average
            );
        }
    }

    #[test]
    fn the_fixtures_cover_the_shapes_the_reader_has_to_handle() {
        // If a regenerated fixture silently changed shape, the tests above would still pass
        // while covering less. These are the properties the set is chosen for.
        let grey = decode(FIXTURES[2].1).unwrap();
        assert_eq!((grey.width, grey.height), (16, 16));
        let odd = decode(FIXTURES[1].1).unwrap();
        assert_eq!((odd.width, odd.height), (13, 11));
        // A grey page is grey: every channel of a pixel is the same value.
        for pixel in grey.rgba.chunks_exact(4) {
            assert_eq!((pixel[0], pixel[1], pixel[2]), (pixel[1], pixel[1], pixel[1]));
        }
    }

    /// A minimal baseline JPEG, written byte by byte.
    ///
    /// Every block carries coefficient zero only, so every sample is the JPEG level shift
    /// of 128 and the expected image is a flat mid grey. That is enough to exercise the
    /// container: the tables, the frame and scan headers, the entropy decoder, the level
    /// shift and the restart markers — none of which `convert` will emit here, because this
    /// ImageMagick build has no way to ask for a restart interval.
    fn hand_built_grey(width: usize, height: usize, restart_interval: usize) -> Vec<u8> {
        let mut out = vec![0xFF, 0xD8];
        // Quantisation table 0, 8-bit, all ones: quantisation is not what this checks.
        out.extend_from_slice(&[0xFF, 0xDB]);
        out.extend_from_slice(&(2 + 1 + 64u16).to_be_bytes());
        out.push(0x00);
        out.extend(std::iter::repeat(1u8).take(64));
        // Frame: baseline, 8-bit, one component at 1x1 sampling.
        out.extend_from_slice(&[0xFF, 0xC0]);
        out.extend_from_slice(&(2 + 6 + 3u16).to_be_bytes());
        out.push(8);
        out.extend_from_slice(&(height as u16).to_be_bytes());
        out.extend_from_slice(&(width as u16).to_be_bytes());
        out.push(1);
        out.extend_from_slice(&[1, 0x11, 0x00]);
        // Two one-code tables: DC category 0, and the end-of-block symbol.
        let mut counts = [0u8; 16];
        counts[0] = 1;
        for class in [0x00u8, 0x10] {
            out.extend_from_slice(&[0xFF, 0xC4]);
            out.extend_from_slice(&(2 + 1 + 16 + 1u16).to_be_bytes());
            out.push(class);
            out.extend_from_slice(&counts);
            out.push(0x00);
        }
        if restart_interval > 0 {
            out.extend_from_slice(&[0xFF, 0xDD]);
            out.extend_from_slice(&4u16.to_be_bytes());
            out.extend_from_slice(&(restart_interval as u16).to_be_bytes());
        }
        // Scan header: one component, whole spectrum, no approximation.
        out.extend_from_slice(&[0xFF, 0xDA]);
        out.extend_from_slice(&(2 + 1 + 2 + 3u16).to_be_bytes());
        out.push(1);
        out.extend_from_slice(&[1, 0x00]);
        out.extend_from_slice(&[0, 63, 0]);
        // Entropy data: two bits per block, "DC difference 0" then "end of block".
        let columns = width.div_ceil(8);
        let rows = height.div_ceil(8);
        let mut scan = Vec::new();
        let mut current = 0u8;
        let mut used = 0u8;
        let flush = |scan: &mut Vec<u8>, current: &mut u8, used: &mut u8| {
            if *used == 0 {
                return;
            }
            // Pad with ones, as a scan does before a marker.
            *current = (*current << (8 - *used)) | ((1u8 << (8 - *used)) - 1);
            scan.push(*current);
            if *current == 0xFF {
                scan.push(0x00);
            }
            *current = 0;
            *used = 0;
        };
        let mut index = 0usize;
        for _ in 0..rows {
            for _ in 0..columns {
                if restart_interval > 0 && index > 0 && index % restart_interval == 0 {
                    flush(&mut scan, &mut current, &mut used);
                    let marker = 0xD0 + ((index / restart_interval - 1) % 8) as u8;
                    scan.extend_from_slice(&[0xFF, marker]);
                }
                for bit in [false, false] {
                    current = (current << 1) | u8::from(bit);
                    used += 1;
                    if used == 8 {
                        scan.push(current);
                        if current == 0xFF {
                            scan.push(0x00);
                        }
                        current = 0;
                        used = 0;
                    }
                }
                index += 1;
            }
        }
        flush(&mut scan, &mut current, &mut used);
        out.extend_from_slice(&scan);
        out.extend_from_slice(&[0xFF, 0xD9]);
        out
    }

    #[test]
    fn a_sheet_with_restart_markers_decodes_block_by_block() {
        for interval in [0usize, 1, 2, 3] {
            let stream = hand_built_grey(16, 16, interval);
            let image = decode(&stream)
                .unwrap_or_else(|error| panic!("interval {interval}: {error}"));
            assert_eq!((image.width, image.height), (16, 16), "interval {interval}");
            // Zero coefficients, so every sample is exactly the level shift.
            for pixel in image.rgba.chunks_exact(4) {
                assert_eq!(pixel, [128, 128, 128, 255], "interval {interval}");
            }
        }
    }

    #[test]
    fn a_missing_restart_marker_is_refused() {
        // Interval 1 over four blocks puts three markers in the stream. Removing the first
        // one leaves the bits that follow a marker short by two, which a reader that skipped
        // nothing would decode as a different picture rather than report.
        let stream = hand_built_grey(16, 16, 1);
        let marker = stream
            .windows(2)
            .position(|pair| pair == [0xFF, 0xD0])
            .expect("the fixture has a restart marker");
        let mut broken = stream[..marker].to_vec();
        broken.extend_from_slice(&stream[marker + 2..]);
        match decode(&broken) {
            Err(DataError::Corrupt(message)) => {
                assert!(message.contains("restart"), "{message}")
            }
            other => panic!("expected a restart error, got {other:?}"),
        }
    }

    #[test]
    fn a_progressive_page_is_refused_by_name() {
        // The first fixture with its SOF0 marker turned into SOF2. "Refused" is not enough:
        // the message has to say progressive, because that is the one-line bug report that
        // tells an engineer a second decoder is needed rather than a bug here.
        let mut stream = FIXTURES[0].1.to_vec();
        let frame = find_marker(&stream, 0xC0);
        stream[frame + 1] = 0xC2;
        match decode(&stream) {
            Err(DataError::Unsupported(message)) => {
                assert!(message.contains("progressive"), "{message}")
            }
            other => panic!("expected a progressive refusal, got {other:?}"),
        }
    }

    #[test]
    fn a_page_with_twelve_bit_samples_is_refused_by_name() {
        let mut stream = FIXTURES[0].1.to_vec();
        let frame = find_marker(&stream, 0xC0);
        stream[frame + 4] = 12;
        match decode(&stream) {
            Err(DataError::Unsupported(message)) => assert!(message.contains("12-bit"), "{message}"),
            other => panic!("expected a precision refusal, got {other:?}"),
        }
    }

    #[test]
    fn a_page_bigger_than_the_decoder_accepts_is_refused_before_it_allocates() {
        let mut stream = FIXTURES[0].1.to_vec();
        let frame = find_marker(&stream, 0xC0);
        stream[frame + 5..frame + 7].copy_from_slice(&0x7fffu16.to_be_bytes());
        stream[frame + 7..frame + 9].copy_from_slice(&0x7fffu16.to_be_bytes());
        match decode(&stream) {
            Err(DataError::Unsupported(message)) => {
                assert!(message.contains("larger"), "{message}")
            }
            other => panic!("expected a size refusal, got {other:?}"),
        }
    }

    #[test]
    fn a_page_with_no_components_is_refused() {
        let mut stream = FIXTURES[0].1.to_vec();
        let frame = find_marker(&stream, 0xC0);
        stream[frame + 9] = 0;
        assert!(matches!(decode(&stream), Err(DataError::Unsupported(_))));
    }

    #[test]
    fn a_page_that_will_not_decode_can_be_described() {
        // The summary a device document needs: what the frame says, whether there is a
        // restart interval, and what follows the scan.
        let flat: &[u8] = include_bytes!("../tests/data/jpeg/flat-16x16-444.jpg");
        let summary = describe(flat);
        assert!(summary.contains("SOF0 16x16 8-bit, 3 component(s)"), "{summary}");
        assert!(summary.contains("no DRI"), "{summary}");
        assert!(summary.contains("scan[0]"), "{summary}");
        assert!(summary.contains("0 restart(s)"), "{summary}");
        assert!(summary.contains("then FFD9"), "{summary}");
        assert!(summary.contains("sampled 1x1 1x1 1x1"), "{summary}");
        assert!(describe(b"not a jpeg").contains("not a JPEG"));
    }

    #[test]
    fn a_stream_with_restarts_says_so_in_its_summary() {
        // The hand-built stream the restart tests use: DRI every two MCUs, with markers
        // where the interval says. The summary has to name both, or a report cannot tell a
        // miscount from a missing interval.
        let stream = hand_built_grey(32, 32, 2);
        let summary = describe(&stream);
        assert!(summary.contains("DRI every 2 MCU(s)"), "{summary}");
        assert!(summary.contains("restart(s)"), "{summary}");
        assert!(!summary.contains("0 restart(s)"), "{summary}");
    }

    #[test]
    fn bytes_that_are_not_a_jpeg_are_refused() {
        assert!(matches!(
            decode(&[0x89, b'P', b'N', b'G', 0, 0, 0, 0]),
            Err(DataError::BadMagic { .. })
        ));
        assert!(matches!(decode(&[]), Err(DataError::BadMagic { .. })));
    }

    #[test]
    fn a_scan_that_stops_halfway_decodes_the_half_it_holds_and_says_so() {
        // A page whose entropy data ends early is not a page this reader made up: the blocks
        // before the end are pixels the file holds. What must not happen is the page being
        // reported as whole, so the note says how many blocks are left flat.
        take_partial_notes();
        let stream = hand_built_grey(32, 32, 0);
        // Cut inside the entropy data, not the headers: the scan starts after the SOS marker
        // and its length field, and it holds two bits per block (sixteen blocks, four bytes),
        // so leaving two bytes of it decodes eight blocks and then runs out.
        let sos = find_marker(&stream, 0xDA);
        let scan_start = sos + 2 + usize::from(u16::from_be_bytes([stream[sos + 2], stream[sos + 3]]));
        let cut = scan_start + 2;
        let image = decode(&stream[..cut]).expect("the blocks before the cut decode");
        assert_eq!(
            image.rgba.len(),
            image.width as usize * image.height as usize * 4
        );
        let notes = take_partial_notes();
        assert_eq!(notes.len(), 1, "{notes:?}");
        assert!(notes[0].contains("blocks decoded"), "{notes:?}");
        assert!(notes[0].contains("left flat"), "{notes:?}");
    }

    #[test]
    fn a_whole_page_leaves_no_partial_note_behind() {
        take_partial_notes();
        for (name, jpeg, _) in FIXTURES {
            decode(jpeg).unwrap_or_else(|error| panic!("{name}: {error}"));
        }
        assert_eq!(take_partial_notes(), Vec::<String>::new());
    }

    #[test]
    fn a_page_cut_short_anywhere_is_refused_without_panicking() {
        // Every prefix of a real fixture: the header is intact in most of them, so the
        // reader gets into the tables and the scan, which is where an unchecked length
        // would become a panic rather than an error.
        for (name, jpeg, _) in FIXTURES {
            for length in 0..jpeg.len() {
                match decode(&jpeg[..length]) {
                    Err(_) => {}
                    Ok(image) => assert_eq!(
                        image.rgba.len(),
                        image.width as usize * image.height as usize * 4,
                        "{name}: a {length}-byte prefix decoded to the wrong buffer size"
                    ),
                }
            }
        }
    }

    /// The offset of `FF <marker>` in `stream`, or a panic naming what was missing.
    fn find_marker(stream: &[u8], marker: u8) -> usize {
        stream
            .windows(2)
            .position(|pair| pair == [0xFF, marker])
            .unwrap_or_else(|| panic!("no {marker:02X} marker in the fixture"))
    }
}

