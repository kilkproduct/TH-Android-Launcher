#!/usr/bin/env python3
"""Write a synthetic Touhou import tree, for testing the data readers end to end.

The launcher's Rust engines read a player's own game archives. Those files cannot be
committed, and a test that only ever reads bytes its own code wrote proves very little.
So this script re-implements the two container formats **independently**, in Python, from
the same specification the Rust readers follow (thtk's `thdat95.c` and `thdat105.c`):

* `th19.dat` / `th20.dat` — `THA1`: an obfuscated 16-byte header, entries obfuscated with
  one of eight parameter sets, and an LZSS-compressed entry table at the end of the file;
* `th075.dat` / `th075bgm.dat` — the TH07.5 container: a `u16` count and a table of
  108-byte records (100-byte name, size, offset) obfuscated with `0x64, 0x64, 0x4d`.

If the Rust reader and this writer agree on a file neither of them has seen before, the
format work is right to the extent the specification is. If they disagree, one of them is
wrong and the test fails — which is the point.

The archives it writes contain synthetic payloads: a 2×2 PNG, a short WAV, a text file, one
`.anm` sheet built to the TH13-and-later layout (a THTX page, sprite records and a script
with a real instruction and its end marker), one `.sht` shot table in the packed shape
TH20's own files have, and — kept on purpose — one `.anm` that is not a sheet, so the
document's error path is exercised beside its success path. The `thbgm.fmt` files carry the
17-byte prefix TH19's and TH20's indexes have. Nothing here is, or is derived from, any part
of a Touhou game.

Usage:
    make-game-data-fixture.py <directory> [--skip th19]...

Exit status is 0 on success, 2 on a usage error.
"""

from __future__ import annotations

import argparse
import struct
import sys
import zlib
from pathlib import Path

# ── the TH10+ per-entry transform ──────────────────────────────────────────────

TH13_PARAMS = [  # key, step, block, limit
    (0x1B, 0x73, 0x100, 0x3800),
    (0x12, 0x43, 0x200, 0x3E00),
    (0x35, 0x79, 0x400, 0x3C00),
    (0x03, 0x91, 0x80, 0x6400),
    (0xAB, 0xDC, 0x80, 0x6E00),
    (0x51, 0x9E, 0x100, 0x4000),
    (0xC1, 0x15, 0x400, 0x2C00),
    (0x99, 0x7D, 0x80, 0x4400),
]


def transform95(data: bytearray, key: int, step: int, block: int, limit: int, encrypt: bool) -> None:
    """The TH10+ transform, in either direction (thtk's th_encrypt / th_decrypt)."""
    if block == 0:
        return
    increment = (block >> 1) + (block & 1)
    size = len(data)
    if size < block >> 2:
        size = 0
    else:
        remainder = size % block
        size -= (remainder if remainder < (block >> 2) else 0) + size % 2
    if limit % block != 0:
        limit += block - (limit % block)
    end = min(size, limit)

    position = 0
    while position < end:
        remaining = end - position
        if remaining < block:
            block = remaining
            increment = (block >> 1) + (block & 1)
        scratch = bytearray(block)
        if encrypt:
            out = 0
            source = block - 1
            while source > 0:
                scratch[out] = data[position + source] ^ key
                source -= 1
                scratch[out + increment] = data[position + source] ^ ((key + step * increment) & 0xFF)
                source -= 1
                out += 1
                key = (key + step) & 0xFF
            if block & 1:
                scratch[out] = data[position + max(source, 0)] ^ key
                key = (key + step) & 0xFF
        else:
            out = block - 1
            source = position
            while out > 0:
                scratch[out] = data[source] ^ key
                out -= 1
                scratch[out] = data[source + increment] ^ ((key + step * increment) & 0xFF)
                out -= 1
                source += 1
                key = (key + step) & 0xFF
            if block & 1:
                scratch[max(out, 0)] = data[source] ^ key
                key = (key + step) & 0xFF
        key = (key + step * increment) & 0xFF
        data[position:position + block] = scratch
        position += block


def params_for(version: int, name: str) -> tuple[int, int, int, int]:
    index = sum(name.encode("ascii")) & 7
    return TH13_PARAMS[index]


# ── the TH07.5 transform ───────────────────────────────────────────────────────


def crypt75(data: bytearray, key: int = 0x64, step1: int = 0x64, step2: int = 0x4D) -> None:
    for index in range(len(data)):
        data[index] ^= key
        key = (key + step1) & 0xFF
        step1 = (step1 + step2) & 0xFF


# ── LZSS, as the TH10+ table is compressed ─────────────────────────────────────


def lzss_literals(data: bytes) -> bytes:
    """An LZSS stream that encodes `data` as literal tokens only.

    Bit order is most-significant first within each byte; `1` introduces a 8-bit literal.
    A literal-only stream is larger than its input, which is legal and which the reader
    must accept — a compressor that never found a match would produce exactly this.
    """
    bits = []
    for byte in data:
        bits.append(1)
        for shift in range(7, -1, -1):
            bits.append((byte >> shift) & 1)
    out = bytearray((len(bits) + 7) // 8)
    for index, bit in enumerate(bits):
        if bit:
            out[index // 8] |= 1 << (7 - index % 8)
    return bytes(out)


# ── containers ────────────────────────────────────────────────────────────────


def write_tha1(version: int, entries: list[tuple[str, bytes]]) -> bytes:
    """A `THA1` archive: entries stored raw, the table LZSS'd and obfuscated."""
    header_len = 16
    payload = bytearray()
    records = []
    for name, data in entries:
        records.append((name, header_len + len(payload), len(data)))
        payload.extend(data)
    for name, offset, size in records:
        # `offset` is a position in the finished file; the payload starts after the
        # 16-byte header, so the slice into `payload` is shifted by exactly that much.
        start = offset - header_len
        encrypted = bytearray(payload[start:start + size])
        key, step, block, limit = params_for(version, name)
        transform95(encrypted, key, step, block, limit, encrypt=True)
        payload[start:start + size] = encrypted

    table = bytearray()
    for name, offset, size in records:
        encoded = name.encode("ascii") + b"\0"
        table.extend(encoded)
        while len(table) % 4:
            table.append(0)
        table.extend(struct.pack("<III", offset, size, 0))

    stream = bytearray(lzss_literals(bytes(table)))
    transform95(stream, 0x3E, 0x9B, 0x80, len(stream), encrypt=True)

    header = bytearray(b"THA1")
    header.extend(struct.pack("<III", len(table) + 123456789, len(stream) + 987654321, len(records) + 135792468))
    transform95(header, 0x1B, 0x37, 16, 16, encrypt=True)
    return bytes(header + payload + stream)


def write_th075(entries: list[tuple[str, bytes]]) -> bytes:
    """A TH07.5 archive: `u16` count, 108-byte records, data stored raw and in order."""
    count = len(entries)
    table_size = 2 + count * 108
    table = bytearray()
    payload = bytearray()
    for name, data in entries:
        field = name.encode("ascii").ljust(100, b"\0")
        if len(field) > 100:
            raise ValueError(f"name too long for a v75 record: {name}")
        table.extend(field)
        table.extend(struct.pack("<II", len(data), table_size + len(payload)))
        payload.extend(data)
    crypt75(table)
    return struct.pack("<H", count) + bytes(table) + bytes(payload)


# ── payloads ──────────────────────────────────────────────────────────────────


def tiny_png(width: int, height: int) -> bytes:
    """A valid PNG: `width`×`height` opaque red pixels, one stored DEFLATE block."""
    raw = b"".join(b"\0" + bytes([255, 0, 0, 255]) * width for _ in range(height))

    def chunk(kind: bytes, body: bytes) -> bytes:
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", ihdr)
        + chunk(b"IDAT", zlib.compress(raw, 0))
        + chunk(b"IEND", b"")
    )


def tiny_wav(samples: list[int], loop: tuple[int, int] | None) -> bytes:
    """A 16-bit stereo RIFF WAV with an optional `smpl` loop chunk."""
    data = b"".join(struct.pack("<h", sample) for sample in samples)

    def chunk(kind: bytes, body: bytes) -> bytes:
        return kind + struct.pack("<I", len(body)) + body + (b"\0" if len(body) % 2 else b"")

    fmt = struct.pack("<HHIIHH", 1, 2, 44100, 44100 * 4, 4, 16)
    body = b"WAVE" + chunk(b"fmt ", fmt) + chunk(b"data", data)
    if loop is not None:
        start, end = loop
        # Nine DWORDs of preamble (manufacturer … sampler data), as the `smpl` chunk
        # specifies, then one loop record.
        smpl = struct.pack("<IIIIIIIII", 0, 0, 0, 0, 0, 0, 0, 1, 0)
        smpl += struct.pack("<IIIIII", 0, 0, start, end, 0, 0)
        body += chunk(b"smpl", smpl)
    return b"RIFF" + struct.pack("<I", len(body)) + body


#: What TH19's and TH20's `thbgm.fmt` carries before its first record.
#:
#: Their indexes on a device are 1,265 and 1,005 bytes: 24 and 19 records of 52 bytes plus
#: 17 either way. The fixture writes the same prefix, so the probe's documents exercise the
#: path those two titles actually take rather than the documented one they do not.
BGM_PREFIX = b"Touhou Music File"


def bgm_pair(
    tracks: list[tuple[str, list[int], int, int]], *, prefix: bytes = b""
) -> tuple[bytes, bytes]:
    """`thbgm.fmt` records plus the `thbgm.dat` they index.

    Each track is `(name, samples, intro_frames, loop_frames)`; samples are stereo at
    44100 Hz, so four bytes per frame. `prefix` is written before the first record, as
    TH19's and TH20's own indexes do.
    """
    dat = bytearray()
    fmt = bytearray(prefix)
    for name, samples, intro, looped in tracks:
        offset = len(dat)
        dat.extend(b"".join(struct.pack("<h", sample) for sample in samples))
        record = bytearray(52)
        record[:len(name.encode("ascii"))] = name.encode("ascii")
        struct.pack_into("<I", record, 16, offset)
        struct.pack_into("<I", record, 20, looped * 4)
        struct.pack_into("<i", record, 24, intro * 4)
        struct.pack_into("<i", record, 28, looped * 4)
        struct.pack_into("<H", record, 32, 1)  # PCM
        struct.pack_into("<H", record, 34, 2)  # stereo
        struct.pack_into("<I", record, 36, 44100)
        struct.pack_into("<I", record, 40, 44100 * 4)
        struct.pack_into("<H", record, 44, 4)
        struct.pack_into("<H", record, 46, 16)
        fmt.extend(record)
    fmt.extend(bytes(52))  # terminator record
    return bytes(dat), bytes(fmt)


def anm_sheet(
    *,
    sprites: list[tuple[int, float, float, float, float]],
    wide_sprites: bool,
    page: tuple[int, int, int, bytes] | None = None,
    scripts: int = 1,
    name: bytes = b"@!fixture",
) -> bytes:
    """A TH13-and-later `.anm` entry, written independently of the Rust reader.

    Layout (thtk's `anm_header11_t`): a 64-byte header, one `u32` offset per sprite, one
    `{i32 id, u32 code_offset}` per script, the name padded to 16 bytes, the sprite records
    (20 bytes, or 44 when `wide_sprites` — TH19 and TH20), the script code, then the THTX
    page. Every offset is relative to the entry, which is what the reader checks.

    `scripts` scripts each hold one real instruction and the `0xffff` end marker, so a
    reader that walks code to the marker has something to walk.
    """
    stride = 44 if wide_sprites else 20
    header_len = 64
    script_entry_len = 8
    name_padded = (len(name) + 15) // 16 * 16
    name_offset = header_len + len(sprites) * 4 + scripts * script_entry_len
    sprites_at = name_offset + name_padded
    code_at = sprites_at + len(sprites) * stride
    per_script = 12 + 8  # one instruction with a single argument, then the marker

    out = bytearray(header_len)
    struct.pack_into("<I", out, 0, 8)  # version: TH13 and later
    struct.pack_into("<H", out, 4, len(sprites))
    struct.pack_into("<H", out, 6, scripts)
    if page is not None:
        struct.pack_into("<H", out, 10, page[1])
        struct.pack_into("<H", out, 12, page[2])
        struct.pack_into("<H", out, 14, page[0])
    struct.pack_into("<I", out, 16, name_offset)
    if page is not None:
        struct.pack_into("<I", out, 28, code_at + per_script * scripts)
        struct.pack_into("<H", out, 32, 1)  # has_data
    for index in range(len(sprites)):
        out += struct.pack("<I", sprites_at + index * stride)
    for index in range(scripts):
        out += struct.pack("<iI", index, code_at + index * per_script)
    out += name + bytes(name_padded - len(name))
    for identifier, x, y, width, height in sprites:
        record = bytearray(stride)
        struct.pack_into("<I", record, 0, identifier & 0xFFFFFFFF)
        struct.pack_into("<ffff", record, 4, x, y, width, height)
        out += record
    for index in range(scripts):
        out += struct.pack("<HHhH", 6, 12, 0, 0)  # opcode, length, time, mask
        out += struct.pack("<I", index)  # one argument
        out += struct.pack("<HHhH", 0xFFFF, 0, 0, 0)  # end marker
    if page is not None:
        out += b"THTX"
        out += struct.pack("<HHHHI", 0, page[0], page[1], page[2], len(page[3]))
        out += page[3]
    return bytes(out)


def shot_table(patterns: list[list[dict]]) -> bytes:
    """A TH20 `.sht` in the shape its own files have: 12 bytes, then packed patterns.

    `pl00.sht` and `pl01.sht` on a device are 57,012 and 51,252 bytes — 12 bytes plus a
    whole number of 120-byte records, 475 and 427 of them — so the header is 12 bytes and
    the patterns follow each other, every one ended by its own terminator (`period < 0`).
    A reader that wants a 0x5d4-byte header cannot describe a file of this shape.
    """
    out = bytearray(12)
    struct.pack_into("<H", out, 2, len(patterns))
    for rows in patterns:
        for row in rows:
            record = bytearray(120)
            struct.pack_into("<bB", record, 0, row["period"], row.get("phase", 0))
            struct.pack_into("<H", record, 2, row.get("damage", 1))
            struct.pack_into("<ffff", record, 4, row.get("x", 0.0), row.get("y", 0.0), 8.0, 8.0)
            struct.pack_into("<f", record, 20, row.get("angle", 0.0))
            struct.pack_into("<f", record, 28, row.get("speed", 2.0))
            record[40] = row.get("source", 0)
            out += record
        terminator = bytearray(120)
        struct.pack_into("<b", terminator, 0, -1)
        out += terminator
    return bytes(out)


def sample_sheet(*, wide_sprites: bool) -> bytes:
    """One 2x1 BGRA page with two sprites: red on the left, blue on the right."""
    page = (1, 2, 1, bytes([0, 0, 255, 255, 255, 0, 0, 255]))
    return anm_sheet(
        sprites=[(0, 0.0, 0.0, 1.0, 1.0), (1, 1.0, 0.0, 1.0, 1.0)],
        wide_sprites=wide_sprites,
        page=page,
        scripts=1,
    )


# ── the trees ────────────────────────────────────────────────────────────────


def write_tree(root: Path, games: set[str]) -> None:
    if "th19" in games:
        directory = root / "th19"
        directory.mkdir(parents=True, exist_ok=True)
        archive = write_tha1(
            19,
            [
                ("th19_01.png", tiny_png(4, 2)),
                ("face_01.anm", sample_sheet(wide_sprites=True)),
                ("broken_01.anm", b"synthetic animation payload"),
                ("ecldata.msg", b"synthetic dialogue payload"),
            ],
        )
        (directory / "th19.dat").write_bytes(archive)
        dat, fmt = bgm_pair(
            [
                ("th19_01", [100] * 40, 4, 8),
                ("th19_02", [200] * 40, 8, 4),
            ],
            prefix=BGM_PREFIX,
        )
        (directory / "thbgm.dat").write_bytes(dat)
        (directory / "thbgm.fmt").write_bytes(fmt)

    if "th20" in games:
        directory = root / "th20"
        directory.mkdir(parents=True, exist_ok=True)
        archive = write_tha1(
            20,
            [
                ("th20_stage1.png", tiny_png(8, 8)),
                ("th20_01.anm", sample_sheet(wide_sprites=True)),
                (
                    "pl00.sht",
                    shot_table(
                        [
                            [{"period": 4, "damage": 30, "speed": 6.0}],
                            [{"period": 0, "damage": 12, "speed": 3.0, "source": 2}],
                        ]
                    ),
                ),
            ],
        )
        (directory / "th20.dat").write_bytes(archive)
        dat, fmt = bgm_pair([("th20_01", [300] * 40, 4, 8)], prefix=BGM_PREFIX)
        (directory / "thbgm.dat").write_bytes(dat)
        (directory / "thbgm.fmt").write_bytes(fmt)

    if "th075" in games:
        directory = root / "th075"
        directory.mkdir(parents=True, exist_ok=True)
        game = write_th075(
            [
                ("TH075\\DATA\\FACE_01.TEX", b"synthetic texture payload"),
                ("TH075\\DATA\\MOVE.DAT", b"synthetic move table"),
            ]
        )
        (directory / "th075.dat").write_bytes(game)
        music = write_th075(
            [
                ("TH075\\BGM\\BGM01.WAV", tiny_wav([0, 1000, 2000, 3000] * 8, (8, 15))),
                ("TH075\\BGM\\BGM02.WAV", tiny_wav([0, -1000] * 16, None)),
            ]
        )
        (directory / "th075bgm.dat").write_bytes(music)


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("directory", type=Path, help="root to write games/th19, games/th20, ... into")
    parser.add_argument(
        "--games",
        default="th075,th19,th20",
        help="comma-separated titles to write (default: all three)",
    )
    arguments = parser.parse_args(argv)
    games = {name.strip() for name in arguments.games.split(",") if name.strip()}
    unknown = games - {"th075", "th19", "th20"}
    if unknown:
        parser.error(f"unknown game id(s): {', '.join(sorted(unknown))}")
    write_tree(arguments.directory, games)
    print(f"wrote {', '.join(sorted(games))} under {arguments.directory}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
