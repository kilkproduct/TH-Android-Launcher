# The game inspection document

Developer Mode can answer the question a caller usually has to guess at: *what is actually
in this import, and what would an engine have to implement to play it?*

With Developer Mode on, pressing **Play** on TH07.5, TH19 or TH20 does not start a game. It
starts that title's engine with `--inspect`, which writes one JSON document describing the
import and returns. The launcher then shows what was found, names the title, and offers to
export the document. With Developer Mode off, nothing in this page exists: Play starts the
game exactly as it always did.

The generator is `tha_data::inspection` (Rust, `android/app/src/main/rust/tha-engines/crates/tha-data/src/inspection.rs`).
The launcher's half is `GameInspection.kt`. On a desktop the same document is produced by:

```text
cd android/app/src/main/rust/tha-engines
cargo run -p tha-data --bin tha-data-probe -- \
    --inspect /tmp/inspection.json --developer-mode <files>/games th20
```

## Where it lives, and what gates it

| | |
|---|---|
| Path | `saves/<engine id>/inspection/report.json` in the app's private files directory |
| Schema | `"schema": "tha-game-inspection"`, `"schema_version": 1` |
| Ceiling | 7,340,032 bytes (7 MiB, `MAX_DOCUMENT_BYTES`) |
| Written by | the engine, at startup and at `--inspect`, only while `THA_DEVELOPER_MODE=1` |
| Gated again | by `GameInspection.export` when a destination is chosen |
| Moved anywhere | only by the player, through the system file picker |
| Exportable from | the dialog that appears after Play, and **Settings → Developer → Reports**, which lists one row per title |

One launch leaves two documents for the title it launched: this one, which describes the
import, and `saves/<engine id>/diagnostics/report.json`, which describes what the launch did.
Both are written from the same reading of the switch, by `write_startup_report_when`, so they
cannot disagree about whether the mode was on. The `--inspect` path writes both as well and
then exits without playing; a real launch writes both and plays.

**Settings → Developer → Reports** lists every document on disk — TH07.5, TH19 and TH20, each
with its inspection document and its diagnostic report — with its own export button and its
own file name (`tha-inspection-tha20-20261214-1631.json`). It used to offer only the newest
document, which made the rest unreachable as soon as another title was launched, and that is
what "give me a report for every title I launch" needs.

The gate lives in the generator, not in the screen that calls it: `build` returns
`DataError::NotAuthorized` without Developer Mode, `RustEngineActivity` re-reads the switch
at launch, and the export path re-reads it again. A stale dialog or a recreated activity
cannot produce or export a document while the mode is off.

## The three confidences

Every statement that is not a plain count carries a `confidence`:

* `verified` — a parser in `tha-data` read it from the file. The container index, a PNG's
  `IHDR`, an ANM's script list, a music table, a WAV's `fmt`/`smpl`.
* `inferred` — a name in an entry table suggests it. `player_reimu.anm` is evidence that
  something calls a resource "reimu"; it is not a playable character, and the document says
  so in the same object.
* `unknown` — the data is there but no parser here can read it (stage and boss bytecode), or
  it is not in the containers at all (score rules). Unknowns are listed with their reason.

Nothing in the document is copied from the game. Entry *names*, sizes, offsets and decoded
*metadata* are facts about the containers; not one pixel, sample, glyph or script body is
included, and `privacy.contains_asset_content` is always `false` with no exceptions in the
code path.

## Sections

Top level: `schema`, `schema_version`, `generated_at`, `generated_at_unix`,
`report_size_limit_bytes`, `truncated`, `truncation_reason`, `detail_level`.

| Section | What it holds |
|---|---|
| `game` | `id`, `title`, `import_root` (`<files>/games/<id>`), `archive_file`, `detected_version` (`value`, `source`, `confidence`), `data_directory_structure` (every expected file with `role`, `location`, `size_bytes`, `present`, `problem`), `required_files`, `optional_files` (music included), `import_completeness` (`complete`, `playable-without-music`, `incomplete`), `file_signatures` |
| `environment` | Platform, engine id and version, app version, Android release/SDK, device model, ABIs, selected game, `developer_mode` |
| `import_validation` | `verdict` (`passed`/`failed`), `playable`, `missing_required`, `files`, `problems`, `problems_omitted` |
| `archives` | Per container: `file`, `format`, `status`, `entries_total`, `total_uncompressed_bytes`, `entries_by_extension`, `entries_read`, `entries_read_failed`, `entries_not_opened`, `entries_not_opened_reason`, `compression`, `entries[]` (`name`, `offset`, `stored_size`, `size`, `compressed`, `category`), `entries_omitted`, `problems` |
| `resources` | One bucket per category, always present: `sprites`, `textures`, `backgrounds`, `character_graphics`, `enemy_graphics`,
`boss_graphics`, `stage_graphics`, `effects`, `fonts`, `music`, `sound_effects`, `text`,
`stage_scripts`, `shot_tables`, `configuration`, `other`. Each has `count`, `classification`, `items[]` (`name`, `size`, `confidence`), `items_omitted`. Plus `parsed_sheets[]` (version, page size, texture format, sprite-record layout, table-size layout, sprite and script counts), `parsed_textures[]` (width, height, bit depth, colour type), `parsed_sounds[]` (sample rate, channels, frames, looped) |
| `characters`, `stages`, `enemies`, `bosses` | Resource stems and names that the entry tables carry, each with its `evidence` and `confidence: inferred`. Empty when no entry name identifies one |
| `animations` | Per parsed sheet: `sprite_record_layout`, `table_size_layout`, sprite and script counts, `script_list[]` (`name`, `instructions`), an `opcodes` histogram, and a note that instruction *semantics* are not implemented. `table_size_layout` is `u32-at-0` when the header holds two 32-bit counts, as the format reference describes, and `u16-at-4` when it holds a version word followed by two 16-bit counts, which is what TH20's own sheets do: read the other way their first word is 8 and their second claims millions of scripts |
| `audio` | `music` (file, tracks, looped tracks, seconds, track names, confidence) or `absent` — the index is read from a loose `thbgm.fmt` or from the copy inside the title's archive; `sound_effects` (parsed count, formats by rate and channel count, playback requirement) |
| `gameplay_metadata` | `{id, value, source, confidence}` rows. Only what the data proves: one row pair per shot table read from the archive (`shot_table.<entry>.patterns`, `.rows`, `.first_record` — TH20's tables are `pl00.sht` and `pl01.sht`, inside `th20.dat`), the engine family. Rules that are not in the containers are an explicit `unknown` row |
| `engine_requirements` | `{area, requirement, confidence}` — what an engine has to implement, derived from what was detected. `unknown` where the launcher's own mapping is all there is |
| `unsupported_features` | `{feature, evidence, reason}` for everything present but not decodable here: `stage-and-boss-scripts`, `anm-opcode-semantics`, `shot-table-lasers` (TH20), `th19-shot-tables` (TH19's tables are not the layout this crate documents, so they are named and counted, not decoded), `th075-gameplay-data` (TH07.5's own `.dat`, `.pat` and `.sce`) |
| `errors`, `warnings` | `{code, source, message}`. Codes include `archive-open-failed`, `entry-read-failed`, `anm-parse-failed`, `png-header-failed`, `wav-parse-failed`, `sht-parse-failed`, `import-problem` |
| `inspection_summary` | `game_id`, `verdict` (`import-usable`/`import-unusable`), counts (archives, archive entries, parsed sheets/textures/sounds, errors, warnings), `biggest_gaps[]`, and a note that this describes an import rather than a running game |
| `privacy` | `contains_asset_content`, `contains_absolute_paths`, `contains_credentials`, `uploaded_by_this_code` (all `false`), and `what_is_kept` |

### What is listed, and what is only counted

The listing caps are set above what a real title holds, so a full inspection lists the whole
archive: up to 20,000 entries per archive and per resource category, 1,000 sheets with their
script lists, 200 problems. Separately from listing, the generator *opens* up to 1,000 entries
(64 MiB of entry data, entries over 16 MiB skipped) so a sheet, page or sound can be reported
with its real metadata; `entries_read` says how many were opened, `entries_not_opened` how many
were not and why, and an entry that is only listed is still `inferred`, never `verified`.

The sample is spread across kinds — one sheet, one page, one wave, one table, then the next of
each — rather than following archive order. Archive order is useless for this: a TH20 `th20.dat`
holds 74 sheets and 142 MiB of them before its first PNG, so a sample that walked the archive
spent its whole budget on sheets and then reported no textures. Spreading the sample is what
lets `parsed_textures` and `parsed_sounds` be empty only when those files were actually opened
and failed, not when they were never reached.

## Truncation

The document never exceeds the ceiling. It is rendered at four detail levels — `full`,
`compact`, `minimal`, `errors-only` — and the most detailed level that fits is the one
written. If the smallest level does not fit, the build fails with `DataError::Unsupported`
instead of writing an oversized file.

When anything is left out, `truncated` is `true` and `truncation_reason` names each shortened
list with its count, e.g.

```json
"truncated": true,
"truncation_reason": "th19.dat: 60 of 3120 entries listed (detail level compact, budget 2097152 bytes)",
"detail_level": "compact"
```

Every shortened list also carries its own `*_omitted` count, so `listed + omitted` always
equals the total. A reader can therefore tell a title with 60 resources from one with 3120.

## What it will not tell you

* It does not claim a mechanic from a file name. `characters` and `stages` are resource
  names, marked `inferred`, with the entry they came from.
* It does not translate names. TH19 and TH20 name their animation scripts and music tracks
  in Shift-JIS, and this crate has no Shift-JIS table, so such a name is reported as `sjis:`
  followed by its bytes in hex (`sjis:92ca92ca8d558c82`) rather than as a guess or as a
  replacement character. Names that are already text are reported as themselves.
* It does not invent spell cards, boss patterns, damage values or scoring: none of those are
  in a container this crate parses, and `gameplay_metadata` says so.
* It does not describe a game it did not inspect. A document is written for the selected
  title only, exports refuse a document whose `game.id` does not match the selected engine,
  and the export refuses a document whose title is not the one its row names.

## Tests

```text
scripts/test_inspection_report.py     # the real probe over generated import trees
cargo test -p tha-data inspection     # the generator's own unit tests
```

The Python suite covers the schema and every section, one document per supported title,
title identification, the closed gate, a missing import, a corrupted archive, a decode
failure, the size cap, both truncation paths, and that no payload or absolute path reaches
the document. Its Kotlin half is checked by reading the sources, because there is no JDK in
the CI image that runs it.
