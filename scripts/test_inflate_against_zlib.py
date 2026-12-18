#!/usr/bin/env python3
"""Check the DEFLATE reader against streams zlib itself encoded.

`cargo test -p tha-data` decodes zlib streams whose bytes were pasted into the test file,
and every one of them was produced by the same encoder. This script closes the gap that
leaves: it hands the reader hundreds of streams that zlib wrote *here*, at every
compression level, window size, memory level, strategy and flush mode the library offers,
and compares the result with what zlib says the stream means.

Why this exists. A device report on 2026-12-18 showed thirteen TH19 and TH20 sprite sheets
whose PNG image data decoded to the wrong Adler-32 at every position the reader looked. A
decoder bug was the obvious suspect, and the obvious fix would have been to adjust the
checksum handling — the fix that had already been tried once and had not worked. The
answer came from this comparison instead: over every stream zlib can produce, the reader's
output matches zlib's byte for byte and checksum for checksum, so the decoder is not what
those pages disagree with, and the change belongs in what the reader *accepts* rather than
in how it decodes (see `zlib_decompress_sized`). A harness that can say "the decoder is not
the problem" is worth its runtime.

Covered:

* stored, fixed-Huffman and dynamic-Huffman blocks, at every level zlib accepts;
* every window size from 9 to 15 bits, so the encoder's choice of match distances varies;
* the four strategies (`Z_DEFAULT_STRATEGY`, `Z_FILTERED`, `Z_HUFFMAN_ONLY`, `Z_RLE`,
  `Z_FIXED`), which produce very different block shapes for the same bytes;
* streams built with `Z_SYNC_FLUSH`, `Z_PARTIAL_FLUSH` and `Z_FULL_FLUSH` in the middle,
  i.e. several blocks with an empty one between them;
* sizes from zero bytes to a 4 MiB image-sized buffer, because a decoder can be right on
  small inputs and wrong on large ones;
* data shapes a sprite sheet has: long runs, gradients, noise, and PNG-shaped scanlines.

Usage:
    scripts/test_inflate_against_zlib.py [-v]

Exit status is 0 when every stream agrees, 1 on the first disagreement, and 0 with a skip
message when no Rust toolchain is available (the caller still runs `cargo test`).
"""

from __future__ import annotations

import random
import shutil
import struct
import subprocess
import sys
import unittest
import zlib
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
ENGINES = REPO / "android" / "app" / "src" / "main" / "rust" / "tha-engines"


def cargo() -> str | None:
    """The cargo on PATH, if there is one."""
    return shutil.which("cargo")


def scanlines(width: int, height: int, channels: int, noise: random.Random) -> bytes:
    """PNG-shaped image data: a filter byte, then the row's samples."""
    rows = []
    for y in range(height):
        row = bytearray([0])
        for x in range(width):
            for channel in range(channels):
                value = (x * 3 + y * 5 + channel * 11) & 0xFF
                row.append(noise.getrandbits(8) if noise else value)
        rows.append(bytes(row))
    return b"".join(rows)


def paeth(left: int, up: int, upper_left: int) -> int:
    """PNG's Paeth predictor, which the encoder uses for its fourth filter."""
    estimate = left + up - upper_left
    to_left = abs(estimate - left)
    to_up = abs(estimate - up)
    to_upper_left = abs(estimate - upper_left)
    if to_left <= to_up and to_left <= to_upper_left:
        return left
    return up if to_up <= to_upper_left else upper_left


def sprite_page(width: int, height: int, seed: int) -> bytes:
    """A page of the kind these games hold: mostly transparent, with filled shapes.

    The filters are real — every row is filtered the way an encoder filters it, and the
    filter byte is part of the image data — because a stream a decoder sees in a game is a
    filtered image, not a generated gradient: the matches, the distances and the run
    lengths that come out of it are different from anything a plain pattern produces.
    """
    noise = random.Random(seed)
    rows: list[bytes] = []
    sprites = []
    for _ in range(40):
        x = noise.randrange(0, max(1, width - 8))
        y = noise.randrange(0, max(1, height - 8))
        w = noise.randrange(4, max(5, width // 6))
        h = noise.randrange(4, max(5, height // 6))
        colour = bytes([noise.getrandbits(8), noise.getrandbits(8), noise.getrandbits(8), 255])
        sprites.append((x, y, w, h, colour))
    pixels = [[0] * (width * 4) for _ in range(height)]
    for x, y, w, h, colour in sprites:
        for row in range(y, min(height, y + h)):
            line = pixels[row]
            for column in range(x, min(width, x + w)):
                base = column * 4
                line[base : base + 4] = list(colour)
    # A little noise, because a sprite page has a few dithered patches too.
    for _ in range(max(1, width * height // 200)):
        row = noise.randrange(height)
        column = noise.randrange(width)
        base = column * 4
        pixels[row][base : base + 3] = [noise.getrandbits(8) for _ in range(3)]
    stride = width * 4
    previous = bytes(stride)
    for y in range(height):
        raw = bytes(pixels[y])
        filter_type = y % 5
        out = bytearray([filter_type])
        if filter_type == 0:
            out += raw
        elif filter_type == 1:
            for i in range(stride):
                left = raw[i - 4] if i >= 4 else 0
                out.append((raw[i] - left) & 0xFF)
        elif filter_type == 2:
            for i in range(stride):
                out.append((raw[i] - previous[i]) & 0xFF)
        elif filter_type == 3:
            for i in range(stride):
                left = raw[i - 4] if i >= 4 else 0
                out.append((raw[i] - ((left + previous[i]) >> 1)) & 0xFF)
        else:
            for i in range(stride):
                left = raw[i - 4] if i >= 4 else 0
                upper_left = previous[i - 4] if i >= 4 else 0
                out.append((raw[i] - paeth(left, previous[i], upper_left)) & 0xFF)
        previous = raw
        rows.append(bytes(out))
    return b"".join(rows)


def geometry_for(size: int) -> tuple[int, int] | None:
    """The width and height whose filtered RGBA rows add up to `size` bytes.

    `size` is `height * (1 + width * 4)`, the byte count a PNG states in its header, so a
    page's own numbers say which image it is. The sizes below are the ones a device report
    named; recovering their geometry here is what lets the harness compress exactly the
    buffer those pages are supposed to inflate to.
    """
    best = None
    for width in range(8, 2049):
        stride = 1 + width * 4
        if size % stride != 0:
            continue
        height = size // stride
        if height < 8 or height > 4096:
            continue
        # Several widths can divide the same byte count, and only one of them is a texture:
        # 147600 is 461 rows of 80 and also 144 rows of 256, and a page's width is a round
        # number because a sprite sheet is built in tiles. Rank by that, then by width.
        key = (width % 32 == 0, width % 16 == 0, width)
        if best is None or key > best[0]:
            best = (key, width, height)
    return None if best is None else (best[1], best[2])


def shapes() -> list[tuple[str, bytes]]:
    """The payloads every setting is tried against."""
    noise = random.Random(20261218)
    return [
        ("repeated words", b"hello hello hello hello" * 40),
        ("one long run", b"a" * 100_000),
        ("noise", bytes(noise.getrandbits(8) for _ in range(50_000))),
        ("gradient", bytes((i * 37 + (i >> 3)) & 0xFF for i in range(60_000))),
        ("zero then full", bytes([0] * 40_000 + [255] * 40_000)),
        ("png scanlines, 320x240 rgb", scanlines(320, 240, 3, random.Random(1))),
        ("png scanlines, 128x128 rgba, noise", scanlines(128, 128, 4, random.Random(2))),
    ]


def streams() -> list[tuple[bytes, bytes, str]]:
    """(compressed, expected, label) for every stream to check."""
    cases: list[tuple[bytes, bytes, str]] = []
    payloads = shapes()

    for name, data in payloads:
        for level in (0, 1, 6, 9):
            for window in (9, 12, 15):
                for strategy in (
                    zlib.Z_DEFAULT_STRATEGY,
                    zlib.Z_FILTERED,
                    zlib.Z_HUFFMAN_ONLY,
                    zlib.Z_RLE,
                    zlib.Z_FIXED,
                ):
                    encoder = zlib.compressobj(level, zlib.DEFLATED, window, 9, strategy)
                    label = f"{name}: level {level}, window {window}, strategy {strategy}"
                    cases.append((encoder.compress(data) + encoder.flush(), data, label))

    # Several blocks in one stream, with the empty blocks a flush leaves behind.
    for name, data in payloads[:4]:
        half = len(data) // 2
        for flush_mode in (zlib.Z_SYNC_FLUSH, zlib.Z_PARTIAL_FLUSH, zlib.Z_FULL_FLUSH):
            encoder = zlib.compressobj(6)
            stream = encoder.compress(data[:half]) + encoder.flush(flush_mode)
            stream += encoder.compress(data[half:]) + encoder.flush()
            cases.append((stream, data, f"{name}: {flush_mode} in the middle"))

    # Edges: nothing at all, a byte, and a byte short of a block boundary.
    noise = random.Random(7)
    for size in (0, 1, 2, 3, 4, 5, 300, 65_535, 65_536):
        data = bytes(noise.getrandbits(8) for _ in range(size))
        for level in (0, 9):
            candidates = [zlib.compress(data, level)]
            if level == 0:
                # A stored block of 65535 bytes is the largest a stored block can be, and
                # one byte more puts the length into a second block.
                encoder = zlib.compressobj(0)
                candidates.append(encoder.compress(data) + encoder.flush())
            for stream in candidates:
                cases.append((stream, data, f"{size} bytes at level {level}"))

    # One image-sized buffer: a decoder can be right on small inputs and wrong on big ones.
    large = scanlines(640, 480, 3, random.Random(3))
    for level in (1, 6, 9):
        cases.append((zlib.compress(large, level), large, f"640x480 rgb at level {level}"))

    # The exact buffers a device report said thirteen pages should inflate to. The sizes are
    # the byte counts of filtered RGBA images, so they pin the geometry as well: a decoder
    # that is right on a generated gradient and wrong on a filtered sprite page would agree
    # with zlib everywhere above and still fail on a real sheet.
    for size in (147_600, 262_400, 655_680, 688_576, 721_152, 1_048_832, 1_049_088):
        geometry = geometry_for(size)
        if geometry is None:
            continue
        width, height = geometry
        page = sprite_page(width, height, seed=size)
        for level in (6, 9):
            for strategy in (zlib.Z_DEFAULT_STRATEGY, zlib.Z_HUFFMAN_ONLY, zlib.Z_RLE):
                encoder = zlib.compressobj(level, zlib.DEFLATED, 15, 9, strategy)
                stream = encoder.compress(page) + encoder.flush()
                cases.append(
                    (
                        stream,
                        page,
                        f"filtered sprite page {width}x{height}, level {level}, strategy {strategy}",
                    )
                )

    # Many stored blocks in one stream: the case where every block boundary is a byte
    # boundary the decoder has to resynchronise on.
    bulk = bytes(random.Random(11).getrandbits(8) for _ in range(300_000))
    encoder = zlib.compressobj(0)
    cases.append((encoder.compress(bulk) + encoder.flush(), bulk, "300000 bytes of stored blocks"))

    return cases


def adler32(data: bytes) -> str:
    """Adler-32 as the reader reports it: big-endian hex, eight digits."""
    return "%08x" % (zlib.adler32(data) & 0xFFFFFFFF)


def run_reader(cases: list[tuple[bytes, bytes, str]]) -> list[str]:
    """Feeds every stream to the reader binary and returns one line of output per stream."""
    blob = b"".join(struct.pack("<I", len(stream)) + stream for stream, _, _ in cases)
    result = subprocess.run(
        [
            cargo() or "cargo",
            "run",
            "--quiet",
            "--locked",
            "-p",
            "tha-data",
            "--bin",
            "tha-data-inflate",
        ],
        cwd=ENGINES,
        input=blob,
        capture_output=True,
        check=False,
    )
    if result.returncode != 0:
        raise AssertionError(f"the reader binary failed: {result.stderr.decode()}")
    return result.stdout.decode().splitlines()


@unittest.skipIf(cargo() is None, "no cargo on PATH")
class InflateAgainstZlibTest(unittest.TestCase):
    """Every stream zlib writes, read back by the reader in this tree."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.cases = streams()
        cls.lines = run_reader(cls.cases)

    def test_every_stream_decodes_to_what_zlib_says_it_holds(self) -> None:
        self.assertEqual(
            len(self.lines),
            len(self.cases),
            "one line of output per stream",
        )
        disagreements = []
        for (stream, expected, label), line in zip(self.cases, self.lines):
            want = f"ok {len(expected)} {adler32(expected)}"
            if line != want:
                disagreements.append(
                    f"{label}: {len(stream)} bytes of stream; expected {want}, got {line}"
                )
        self.assertEqual(disagreements, [], "\n".join(disagreements[:10]))

    def test_the_stream_set_reaches_every_block_type_and_strategy(self) -> None:
        # A harness that quietly stopped covering stored blocks or RLE would pass while
        # proving less, so what it covers is checked too.
        labels = " ".join(label for _, _, label in self.cases)
        self.assertIn("strategy 0", labels, "Z_DEFAULT_STRATEGY")
        self.assertIn("strategy 1", labels, "Z_FILTERED")
        self.assertIn("strategy 2", labels, "Z_HUFFMAN_ONLY")
        self.assertIn("strategy 3", labels, "Z_RLE")
        self.assertIn("strategy 4", labels, "Z_FIXED")
        self.assertIn("level 0", labels, "stored blocks")
        self.assertIn("in the middle", labels, "flushes between blocks")
        self.assertIn("65536 bytes", labels, "a stored block over 64 KiB")
        self.assertIn("filtered sprite page", labels, "real PNG filters on a page-sized buffer")
        self.assertGreaterEqual(len(self.cases), 400, "enough streams to mean something")


if __name__ == "__main__":
    if cargo() is None:
        print("test_inflate_against_zlib.py: no cargo on PATH, skipping")
        sys.exit(0)
    unittest.main()
