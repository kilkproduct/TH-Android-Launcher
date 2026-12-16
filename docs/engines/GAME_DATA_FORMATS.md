# Game data formats

The three Rust engines in this repository run on the player's **own** copy of the game.
This document is about the files they read, the exact bytes involved, and — just as
importantly — what has and has not been verified.

Two rules shape everything below:

1. **Nothing here is shipped or derived.** No archive, image, sound, script or table from
   any Touhou game is in this repository or in the APK. The player imports their own copy;
   the launcher reads it where the importer put it.
2. **No guessing.** Where a format is unknown, this document says so and the reader
   returns an error. A parser that returns plausible values for a file it does not
   understand is worse than no parser: it turns "we cannot read this yet" into a silent
   fiction. The same applies to a file that is the *wrong* game's: `tha-data` checks the
   container against the title, not only against the format.

## Files, and where they come from

| title | file | what it is | read by |
|---|---|---|---|
| TH07.5 | `th075.dat` | the game's assets, v75 container | `archive::th075`, `manifest` |
| TH07.5 | `th075b.dat` | the rest of the assets, same container (optional) | `archive::th075` |
| TH07.5 | `th075bgm.dat` | the soundtrack: RIFF WAVs in a v75 container | `archive::th075`, `wav` |
| TH07.5 | `msgothic.ttc` | the font the game draws with (optional) | presence only — see *Fonts* |
| TH19 | `th19.dat` | the game's assets, `THA1` v19 | `archive::th95` |
| TH19 | `thbgm.dat`, `thbgm.fmt` | the soundtrack and its index | `bgm` |
| TH19 | `msgothic.ttc` | the font (optional) | presence only |
| TH20 | `th20.dat` | the game's assets, `THA1` v20 | `archive::th95` |
| TH20 | `thbgm.dat`, `thbgm.fmt` | the soundtrack and its index | `bgm` |
| TH20 | `msgothic.ttc` | the font (optional) | presence only |

The importer writes these to `<filesDir>/games/<game id>/`, i.e. `games/th075`,
`games/th19`, `games/th20`. The engines' own files (config, saves, `engine.log`,
`last_error.txt`) live in `games/../saves/thaXXX/`, keyed by the *engine's* id, so an
engine update never touches the player's imported data.

The player imports the contents of the game's own install directory. For TH07.5 that is
the directory holding `th075.dat` and `th075bgm.dat`; for TH19 and TH20, the one holding
`thNN.dat`, `thbgm.dat` and `thbgm.fmt`. Nothing else is required; nothing else is read.

## TH07.5 — the v75 container

TH07.5 predates the `THA1` container by six releases. Its archive is a flat table:

```text
u16  count
count × 108-byte record:
    char name[100]   NUL-padded; '\' separators; upper case in the shipped files
    u32  size        uncompressed size
    u32  offset      where the bytes are
byte[count*108 + 2 …]  the entry payloads, in table order
```

Two details cost time if they are wrong:

* **the record is `size` then `offset`** — the opposite order of `THA1`'s records, which
  are `offset` then `size`;
* the whole table (header included) is obfuscated by `th_crypt75_list` with the constants
  `0x64, 0x64, 0x4d`, which is a *quadratic* keystream:

  ```text
  for each byte: xor key; key += step1; step1 += step2   (all mod 256)
  ```

  It is not its own inverse — encrypting and decrypting are the same function applied to
  a different starting key state, and this crate's `crypt::crypt75` is the decrypt form
  used by every reader here.

**Entries are stored raw** for version 75. Versions `7575` (the expansion), `105` and
`123` encrypt each file with a different transform (`th_crypt105_file`); those versions
are *not* what TH07.5 ships and this launcher does not read them. A `7575` file will be
rejected as a wrong container rather than decoded with the wrong transform.

Because the format has no magic, `archive::detect` decides structurally: the count must
fit, and the unlocked table must be a run of printable names whose size and offset lie
inside the file. `scan` then additionally requires that a *title's* archive be the
container that title uses.

## TH19 and TH20 — the `THA1` container

Also used by every game from TH10 to TH20, so one reader (`archive::th95`) serves both
titles. Structure:

```text
u8 header[16]                      obfuscated; contains "THA1" and three sizes
u8 entry data[…]                   each entry, transform + optional LZSS
u8 entry table[…, to EOF]          obfuscated, LZSS-compressed
```

1. Unlock the header with `th_decrypt(key=0x1b, step=0x37, block=16, limit=16)`. The first
   four bytes read `THA1`, then three `u32`s: the table's uncompressed size, its stored
   size, and the entry count — each offset by a constant:
   `size -= 123456789`, `zsize -= 987654321`, `count -= 135792468`.
2. The table begins at `file_len - zsize`. Decrypt it with `0x3e, 0x9b, 0x80` and a block
   of `0x80` over exactly its stored length, then LZSS-inflate to the uncompressed size.
3. Each record is a NUL-terminated name padded up to the next multiple of four, then
   `u32 offset`, `u32 size`, `u32 zero` (the third field is TH06's checksum, unused here).
   The stored length of an entry is `next.offset - offset`; for the last entry it is the
   table's start minus its offset.
4. An entry whose stored length differs from its declared size is LZSS-compressed; equal
   means stored raw.

Each entry's transform is chosen by `(sum of the name's bytes) mod 8` from a table of
`(key, step, block, limit)` quadruples. TH14 through TH20 share one table:

| index | key | step | block | limit |
|---|---|---|---|---|
| 0 | `0x1b` | `0x73` | `0x100` | `0x3800` |
| 1 | `0x12` | `0x43` | `0x200` | `0x3e00` |
| 2 | `0x35` | `0x79` | `0x400` | `0x3c00` |
| 3 | `0x03` | `0x91` | `0x80` | `0x6400` |
| 4 | `0xab` | `0xdc` | `0x80` | `0x7000` |
| 5 | `0x51` | `0x9e` | `0x100` | `0x4000` |
| 6 | `0xc1` | `0x15` | `0x400` | `0x2c00` |
| 7 | `0x99` | `0x7d` | `0x80` | `0x4400` |

(TH13's table is identical except the limit at index 4, which is `0x6e00`. Earlier games
use different constants; the values are not interchangeable and are not used here.)

The transform itself reverse-scans each block and XORs with a rolling key pair:

```text
increment = (block >> 1) + (block & 1)
trailing bytes shorter than block/4 are left untouched; the limit rounds up to a block
for each block: write backwards from the end of the block, key and key+step*increment
key += step * increment after each block
```

`crypt::transform95` implements both directions, and
`crypt.rs::the_transform_matches_an_independent_implementation` pins a ciphertext vector
produced by a separate Python implementation.

### What this container cannot tell you

`THA1` stores **no version field**. The version is inferred from the *filename*
(`th19.dat` → 19, `th20.dat` → 20), exactly as thtk does. Consequences, stated rather than
wished away:

* a `th19.dat` renamed to `th20.dat` is indistinguishable from a real one at the container
  level;
* whether TH20's per-entry table differs from TH19's **has not been verified against real
  files** — the reader uses the TH14–TH20 table for both. If a real TH20 entry fails its
  decode, this table is the first thing to re-check;
* entries whose declared size matches their stored length are read raw with no integrity
  check, so a wrong transform can still yield "some bytes". The manifest therefore
  *decodes* what it reads (PNG, WAV) instead of trusting the table: a decode failure is
  reported as a problem, not hidden.

## TH07.5 music

TH07.5's soundtrack is not the `thbgm.dat`/`thbgm.fmt` pair the later games use. It is a
v75 archive of **RIFF WAV files**, one per track, each with its own `smpl` chunk:

* `smpl` carries nine `u32` of preamble and then one or more 24-byte loop records;
  `loop_start` and `loop_end` are in **sample frames**;
* the reader (`wav.rs`) parses `fmt `, `data` and `smpl`, keeps the loop points, and
  refuses rather than guesses when a chunk is truncated;
* playback loops `loop_start … loop_end` on the frames in `data`, and the intro before
  `loop_start` plays once — that is the intro/loop split the game's own tracks use;
* `soundtrack::open_track` decrypts the archive, picks the entry, parses it and hands the
  samples to the engine's mixer (`Soundtrack::Wave`), keeping only that one track's bytes
  in memory. TH07.5 has one soundtrack for the whole game, so the engines ask for the
  first `.WAV` entry in the archive's own table.

## TH19 and TH20 music — `thbgm.fmt` + `thbgm.dat`

`thbgm.fmt` is a flat array of 52-byte records, terminated by an all-zero record:

```text
char  file[16]        track file name, NUL-padded
u32   track_offset    where this track's WAV data starts in thbgm.dat
u32   preload_size
i32   intro_size      bytes before the loop point
i32   track_size      bytes after it
u16   format          WAVEFORMATEX: format tag
u16   channels
u32   samples_per_sec
u32   avg_bytes_per_sec
u16   block_align
u16   bits_per_sample
u16   padding
```

Two record shapes exist: TH06 (and Kioh Gyoku) use `bgm_pos_t { u32 loop_start; u32
loop_end; }` in samples and no WAVEFORMATEX; TH07 onward use the 52-byte record above.
`bgm.rs` reads the 52-byte form, because TH19 and TH20 are TH07-onward titles.

`Player::read_stereo` reads from `thbgm.dat`: it reads `intro_size` bytes once, then wraps
within the following `track_size` bytes, honouring the record's channel count and sample
format. Nothing is extracted to disk; the `dat` is seeked in place, so a 400 MB soundtrack
costs one track's bytes in memory.

The engines reach it through `tha_data::soundtrack`, which is the only place that knows
the two titles keep their music differently:

```text
thbgm.dat + thbgm.fmt ──▶ bgm::Bgm ──▶ bgm::Player ──┐
th075bgm.dat ──▶ archive::Archive ──▶ wav::Wav ──────┴──▶ soundtrack::Soundtrack
                                                          │  intro once, then loop
                                                          ▼
                                       tha_core::audio::ImportedMusic  (resampled to 44.1 kHz)
                                                          ▼
                                       Mixer::render_interleaved  (with the sound effects,
                                                                   before master gain)
```

`soundtrack::Soundtrack` is the intro/loop policy in one place: the intro plays once, the
looped section repeats for as long as the engine runs, and a track that ends without a
loop reports `0` frames, which the mixer reads as "stop". `tha-platform::music` wraps that
in `ImportedSoundtrack`, which remembers *where* a track came from so an engine can restart
it at a scene change by re-reading it instead of holding every track decoded.

The engine plays the **first track in the game's own table** for the whole session and
restarts it at scene changes; it does not yet follow the game's per-stage track
assignment, which lives in data this project has not decoded.

**Unverified:** the exact placement of the data chunk header inside a track (this reader
treats `track_offset` as the first audio byte) and the `preload_size` meaning have not
been checked against a real `thbgm.fmt`. If a real soundtrack starts with a click or is
shifted by 44 bytes, that is where to look. Music is therefore reported as *decoded, not
audibly verified* — see `TESTING.md` for the same distinction.

## ANM animation files

An `.anm` entry inside a title's archive holds one texture page, a sprite table cutting
rectangles out of it, and a script table whose scripts animate those rectangles. `anm.rs`
reads the structure: the 64-byte entry header (including `nextoffset`, which chains further
entries in one file), the sprite table, the script table, and every instruction of every
script.

Font sizes and record widths are taken from `thtypes/anm_types.h`, and the instruction
stream (`u16 opcode, u16 length, i16 time, u16 param_mask`, then `(length - 8) / 4` raw
arguments) from `thtk/thanm/thanm.c`. The argument count comes from `length` itself, so no
table of guessed opcode semantics sits between a file and its contents; `Instruction` exposes
the raw words plus integer/float accessors and the `param_mask` bit that marks an argument as
a variable reference.

TH19 and TH20 widened the sprite record from 20 to 44 bytes, and the header's version field
does not distinguish them, so both widths are tried and the one whose script names read as
text wins. A file that reads under neither width is refused with the narrower layout's
error, which names the part that was wrong.

The image page is a **THTX** block at the entry's `thtxoffset` (`hasdata` says whether it is
there): `char magic[4] = "THTX"; u16 zero; u16 format; u16 w; u16 h; u32 size;` and then the
data — read from the same place `thanm.c` reads it. Raw BGRA8888, RGB565, ARGB4444, RGBA8888
and GRAY8 pages are converted to RGBA8; a payload beginning with the PNG signature is handed
to the PNG reader, which is what TH19 uses (which is also why `thanm.c` checks
`w * h * bytes_per_pixel <= size` only for pre-TH19 files). A page in any other format is
refused by number rather than guessed at.

`tha-platform::art` joins this to the renderer the way `music` joins the audio: it opens the
title's archive, decodes every `.anm` entry, counts the ones it had to refuse, and hands the
engine sprite sheets with `Canvas::draw_sprite` (nearest-neighbour scaling, sheet alpha
multiplied by the ANM alpha, negative scale as a flip). Each engine loads that at startup and
logs the page, sprite and texture counts.

**Not used in gameplay yet:** the scripts are decoded but no ANM VM runs them, so the engines
draw their own shapes and only *load* the player's sprites. That is the next step, and the
resource table below says exactly that.

## TH20 player shot tables — `.sht`

A `.sht` entry in the TH20 archive is the player's shot table: which shots a weapon fires,
when, at what angle, and how hard they hit. `sht.rs` reads it.

```
0x000  magic/header (0x5d4 bytes; nothing in it is needed to read the table)
0x002  u16 pattern_count
0x5d4  pattern_count x i32   offset of each pattern from the start of the file (-1 = none)
       per pattern: ShotRecord rows, 0x78 bytes each, ending at a row whose `period` is negative
```

A record, by offset:

| offset | type | meaning |
|---|---|---|
| 0 | i8 | `period` — fire every `period` frames; `0` fires every frame; negative ends the pattern |
| 1 | i8 | `phase` — frame within the period |
| 2 | i16 | damage |
| 4, 8 | f32 x2 | offset from the shooter (x, y) |
| 12, 16 | f32 x2 | hit size (x, y) |
| 20 | f32 | angle, radians |
| 28 | f32 | speed |
| 40 | i8 | `source` — which option fires the row |
| 41 | i8 | `kind` — `2` is a laser, which reuses one instance per `group` |
| 42 | i16 | animation script index |
| 44 | i16 | sound index |
| 50, 51 | i8 | secondary period and phase (the timer-driven rows) |
| 56 | i32 | `group` — rows sharing a group share one live laser |

The firing rule, which is what `ShotRecord::fires` encodes:

* with a secondary period, `secondary % secondary_period == secondary_phase`;
* otherwise, `period == 0` or `frame % period == phase`.

The reader is total: a truncated header, a truncated pattern, a count that overruns the
file and a pattern that never terminates are all refused with a named error rather than
read past the end. Fields the engine does not use (the callbacks at offset 72 are runtime
pointers in the original) are skipped, not interpreted.

`tha-th20::shot` picks the table for the character being played — an entry whose name
carries the character's name wins, a lone `.sht` is taken, and two unrelated tables are
reported as ambiguous instead of guessed. `Run::with_shot_table` then fires from the rows:
pattern 0 unfocused, pattern 1 focused. Laser rows are counted in `unsupported_rows` and
not drawn, because the engine has no beam shape yet.

## Fonts

`msgothic.ttc` is a TrueType **collection**: a `ttcf` header listing offsets to several
`OTTO`/`0x00010000` faces. The engines currently check that the file is present and
non-empty and then draw their text with the launcher's own font path (SDL_ttf through the
Kotlin side, and a built-in bitmap font inside the engines). They do **not** parse the
`ttc`, so the game's own lettering is not used yet.

Blocker, recorded rather than worked around: rendering with the game's font needs a TrueType
outline rasteriser and a glyph cache in `tha-core`; SRP for the collection's face index and
cmap→glyph→outline decoding. Until that exists, the file's role is "present, unused", and
this document says so instead of implying the game's typography is reproduced.

## Archive access

`archive::Archive` keeps only the entry table in memory and reads entries on demand
through a `Source` (a file, seek+read). A `th20.dat` is hundreds of megabytes; none of it
is loaded to draw one sprite. Decoding an entry allocates its uncompressed size and drops
it when the caller is done: the engines' rule is that anything written to disk lands in the
app's own storage and only as a copy, never as the only copy of a player's file.

## What the engines still do *not* read

Stated plainly, because the directive for these engines is original data and nothing else:

| data in the archives | status |
|---|---|
| images (`.png`, `.jpg`) | **decoded** — `png.rs` handles colour types 0/2/3/4/6, 8 and 16 bit, all five row filters; used by the manifest |
| `.anm` sprites and animations | **decoded, loaded, not played** — `anm.rs` reads the header, tables, instructions and THTX page; `tha-platform::art` loads every entry at startup and can draw any sprite; no ANM VM runs yet, so gameplay still draws the engines' own shapes |
| TH20 `.sht` player shot tables | **decoded and used** — `sht.rs` reads the patterns; `tha-th20::shot` finds the character's table and the run fires from its rows. Laser rows are counted, not modelled |
| `.ecl` enemy/stage scripts | **not decoded** |
| `.msg` dialogue, `.std` stage definitions | **not decoded** |
| spell-card declarations, difficulty tables | **not decoded** |
| sound effects (`.wav` in the asset archive) | **not decoded** by the engines; `wav.rs` parses the format and the manifest reads it |
| the `.dat`/`.fmt` music pairs, and `th075bgm.dat` | **decoded and played** — the engines' music source; one track, restarted at scene changes, no longer synthesised |
| `msgothic.ttc` | presence only |

The consequence is the one that matters for an honest report: **the games are not yet
data-driven.** They read the player's files, they decode the images and music, and they
refuse to start without them — but the stages, animations, spell cards and dialogue the
player sees are still the engines' own, tuned to the documented rules. `ANM`, `ECL`, `MSG`
and `STD` are the next formats to implement, and none of them is stubbed with a fake
parser in the meantime.

## Refusing, and saying why

`Engine::new` is not reached unless the **game archive** can be read. Each engine, in
`android.rs::run_engine`:

1. builds one import root with `tha_data::manifest::games_dir(files_dir)` — `<filesDir>/games`
   — and points both `EnginePaths::data` (`games_dir/<game id>`) and the scan at it. The
   layout is written down in exactly one place because writing it down in each engine is
   what broke: all three passed the *files* directory to `manifest::scan`, which appends
   the game id itself, so every launch looked in `<files>/th075` instead of
   `<files>/games/th075`. The archives were there, the gate reported them missing, and the
   engines exited with code 3 before drawing a frame — on the device this reads as the
   game crashing instantly. `Manifest::root` and the report's `import_root` field now name
   the directory that was actually read, so the same mistake cannot hide again;
2. writes the diagnostic report first, when Developer Mode is on, so a launch that stops
   here still leaves something to export;
3. scans the import with `manifest::scan` and writes the manifest to `engine.log`;
4. if the archive is missing or unreadable, writes `last_error.txt` with the report — which
   the launcher shows — and returns exit code **3** without drawing a frame.

Music is **reported, not required**. The launcher's Play button appears as soon as a
title's archive is imported (`GameRegistry` asks the import rules, not the soundtrack), so
a gate that also demanded `thbgm.dat` turned a working import into a title that would not
start. `Manifest::is_playable` is the archive-only answer the engine gates on;
`Manifest::is_complete` is the stricter one the diagnostics and the probe report, so a
missing soundtrack is visible as `music_validation: failed` instead of silently absent.

Note the argument: the **games** directory, not the files directory. That distinction is
the one this section exists to keep straight — `tha-data-probe -- <filesDir>` finds nothing
for the same reason the engines found nothing.

`tha-data-probe` does the same on a desktop:

```sh
cargo run -p tha-data --bin tha-data-probe -- <filesDir>/games [th075|th19|th20]
```

It prints the manifest as text and exits 0 when the import is complete, 1 when it is not,
and 2 on a usage error. `scripts/test_game_data_formats.py` builds import trees with an
independent Python writer and checks this output, so the readers are compared against a
second implementation rather than only against themselves.

## Verification status

| claim | evidence |
|---|---|
| v75 table layout, `size`-then-`offset`, `crypt75` keystream | read from thtk's `thdat105.c`/`thcrypt.c`; synthetic fixtures in `archive::th075`; cross-checked by the Python writer |
| `THA1` header/table/records, per-entry transform, LZSS | read from thtk's `thdat95.c`; fixtures in `archive::th95`; Python writer round-trip |
| the ciphertext vector | `crypt.rs` test, produced by an independent implementation |
| PNG decoding | generated PNGs with all filter types; **not** checked against a real sprite |
| WAV + `smpl` loops | generated WAVs; **not** checked against a real `th075bgm.dat` |
| `thbgm.fmt` 52-byte records | generated fmt/dat; **not** checked against a real `thbgm.fmt` |
| ANM structure and pages | hand-built fixtures covering both sprite record widths, entry chains, a chain that never ends, truncated tables and instruction arguments, plus BGRA/RGB565/ARGB4444/PNG pages; loading and drawing proven through `ImportedArt` + `Canvas::draw_sprite`; **not** checked against a real `.anm` |
| music reaching the mixer | `tha-data` tests read synthetic fmt/dat and WAV archives; `tha-platform` tests assert the track's own samples come out of `Mixer::render_interleaved` and that a missing soundtrack leaves the engine silent — **never heard in a running game** |
| any of this against a real game file | **no — no game data exists in this environment** |

Everything in the last row is a blocker this document cannot clear on its own: it needs one
player's import of the three titles. The files to import are named in the first table.
