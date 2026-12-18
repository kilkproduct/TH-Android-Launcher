# The data census: read a whole import, and write it out

`tha-data-census` reads **every entry** of a title's archives — names, sizes, offsets and
contents — up to a byte budget you set, and can write the entries out to a directory. It
exists for one reason: a reader for a format nobody has decoded yet (the `.ecl` stage
scripts, the `.msg` text, the `.std` definitions, the TH07.5 formats) has to be written
against real bytes, not against a description of them.

It is part of `tha-data`, the same crate the launcher's engines use, so what it reads is what
the engines read. It never invents: an entry it cannot read is a record with a note.

## Running it

From `android/app/src/main/rust/tha-engines`:

```text
# A whole import tree: every .dat in this directory and one level below it.
cargo run --release -p tha-data --bin census -- games --out=census.json

# One title.
cargo run --release -p tha-data --bin census -- games/th20 --out=th20-census.json

# One archive, written out entry by entry.
cargo run --release -p tha-data --bin census -- games/th19/th19.dat --extract=th19-files
```

The release profile matters: a census of `th19.dat` decodes 125 animation pages and 19 shot
tables, and the debug profile makes that several times slower.

## What the budget means

The default is **800 MiB of entry data per run**, which is the size of a real import: TH20
ships a 151 MB `th20.dat` beside a 430 MB `thbgm.dat`, TH19 a 190 MB `th19.dat` beside a
590 MB `thbgm.dat`. `--budget` raises or lowers it; `--per-entry` caps how much of any single
entry is read (useful for `thbgm.dat`, where the interesting part is the first few tracks).

When the budget runs out the remaining entries are still **listed** — the names come from the
archive index, which costs nothing — and each says `not read: the run's N byte budget was
spent`. Nothing disappears quietly.

## What it writes

One JSON document:

| field | meaning |
|---|---|
| `archives[].kind` | which archive family the reader recognised, e.g. `THA1 v20` |
| `entries[].resource_id` | `th20#9` — the same id the inspection document uses |
| `entries[].name`, `size`, `stored_size`, `offset`, `compressed` | the index, verbatim |
| `entries[].complete` | whether the whole entry was read |
| `entries[].facts` | what the reader learned: `png` geometry, `anm` entry/sprite/instruction/page counts, `sht` patterns and layout, `wav` format and loop count |
| `entries[].facts.strings` | printable runs of four characters or more **inside the entry** |
| `entries[].extracted` | where the entry was written, when `--extract` was given |

For a format without a reader, `facts` carries the first sixteen bytes as hex and the strings
inside it. That is deliberate: the names in a `.ecl` are the identifiers a reader has to be
written against — enemy, sprite and stage names — and they survive with no assumption about
the structure around them.

## What to send back

`census.json` alone is the useful artifact, and it is small (hundreds of kilobytes, not
gigabytes). If a specific format needs more than a census, the entries worth extracting are
the small ones:

```text
cargo run --release -p tha-data --bin census -- games/th19 --extract=th19-files --per-entry=262144
```

That gives every entry's first 256 KiB on disk, which covers whole `.ecl`, `.msg`, `.std`,
`.fmt`, `.sht`, `.ver` and `.txt` entries and the headers of everything else, without
copying the 590 MB soundtrack.

## What it does not do

It does not interpret a format it has no reader for, and it does not guess at one. A census
of an `.ecl` says how big it is and what strings are in it; the instruction stream stays
unread until a reader is written against those bytes. It also does not modify anything: the
archives are opened read-only and the entries are written to a directory you name.
