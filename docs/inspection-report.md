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
| Schema | `"schema": "tha-game-inspection"`, `"schema_version": 2` (see `docs/inspection-schema-v2.json`). The launcher reads versions 1 and 2 and writes 2: a version-1 document is the same schema without the `completeness` block, so it can still be exported, and its dialog says the percentage is unknown rather than zero |
| Ceiling | 10,485,760 bytes (10 MiB, `MAX_DOCUMENT_BYTES`) |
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

## The five evidence classes

Every statement that is not a plain count carries a `confidence`:

* `verified` — a parser in `tha-data` read it from the file. The container index, a PNG's
  `IHDR`, an ANM's script list, a music table, a WAV's `fmt`/`smpl`.
* `inferred` — a name in an entry table suggests it. `player_reimu.anm` is evidence that
  something calls a resource "reimu"; it is not a playable character, and the document says
  so in the same object.
* `unknown` — the data is there but no parser here can read it (stage and boss bytecode), or
  it is not in the containers at all (score rules). Unknowns are listed with their reason.
* `unsupported` — a part of the format this build deliberately does not implement. Different
  from `unknown`: the reader knows what the bytes mean and knows it chose not to read them,
  and `unsupported_features` names the feature.
* `failed` — a reader was applied and refused the bytes. The document carries the error code,
  the archive and the entry, so a failure is a starting point for a fix rather than a gap.

The same five words are used for every entry's `decoding_status` and for the completeness
block, so "the sheet failed to parse" and "no reader exists for `.bgm`" can never be read as
the same result. `evidence_legend` restates all five in the document itself, with the meaning
each one has here.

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
| `evidence_legend` | The five evidence classes with the meaning each one has in this document: `verified`, `inferred`, `unknown`, `unsupported`, `failed` |
| `completeness` | Files and entries `discovered` / `decoded` / `failed` / `unsupported` / `unopened`, `decoded_by_kind` (sheets, pages, waves, shot tables, music), `percent_of_entries_decoded`, `complete` and `why_not_complete`, `references_resolved` / `references_unresolved`, and `by_extension[]` — one row per extension with `reader` (the module that reads it, `tha_data::anm`, or `none in this build`), `establishes` (what `decoded` means for that kind: an `.anm` has had its page turned into an image buffer and its instructions listed, a `.ver` has had three bytes compared), `status` and the five counts. `complete` is only true when every discovered entry was decoded and every reference resolved |
| `inspection_cost` | What the run cost and what the rest would add: `wall_ms`, `phases[]` (`phase`, `micros`, `percent_of_wall`, sorted by cost so the first row is where the time goes), `budgets[]` per archive (`entries_opened`/`entries_total`, `bytes_read`/`bytes_total`, `bytes_without_a_reader` — bytes this build cannot read even with an unlimited budget, so it is the part of a budget that buying more time does not remove — `reason` for stopping, `projected_extra_ms` from this run's own rate), and a `note` saying which numbers are measured and which are the projection. A slow document is then answered by arithmetic instead of another export |
| `import_validation` | `verdict` (`passed`/`failed`), `playable`, `missing_required`, `files`, `problems`, `problems_omitted` |
| `archives` | Per container: `file`, `format`, `status`, `entries_total`, `total_uncompressed_bytes`, `entries_by_extension`, `entries_read`, `entries_read_failed`, `entries_not_opened`, `entries_not_opened_reason`, `compression`, `entries[]` (`index`, `resource_id`, `name`, `offset`, `stored_size`, `size`, `compressed`, `format`, `category`, `decoding_status`, `evidence`), `entries_omitted`, `problems`. `index` is the entry's own position in the container, so a resource can be cited as (archive, index) rather than by a name that may repeat |
| `resources` | One bucket per category, always present: `sprites`, `textures`, `backgrounds`, `character_graphics`, `enemy_graphics`,
`boss_graphics`, `stage_graphics`, `effects`, `fonts`, `music`, `sound_effects`, `text`,
`stage_scripts`, `shot_tables`, `configuration`, `other`. Each has `count`, `classification`, `items[]` (`resource_id`, `archive`, `index`, `name`, `size`, `format`, `decoding_status`, `usage`, `confidence`), `items_omitted`. `usage` says what is known about how the game uses the entry — for most entries, that nothing is established beyond its name and kind. Plus `parsed_sheets[]` (version, page size, texture format, `page` — `decoded: 1280x960 RGBA`, `none: the entry declares no page`, `declared but not decoded`, or a decoded page followed by `; ` and what it did not hold. Two notes appear there: a scan that stops before its last block (`scan[0] decoded 1320 of 1920 blocks … the rest of the image is left flat`) and a stream whose container disagrees with it — `two independent decoders read 149239 bytes where the page's header states 147600, and the stream's checksum matches neither; the page is drawn from those bytes, cut to its stated size`. A page is decoded as far as it goes and the document says how far, instead of the page being refused whole — `sprite_record_layout` — `offset-table-20-byte` or `offset-table-th19-44-byte` — `table_size_layout`, sprite and script counts), `parsed_textures[]` (width, height, bit depth, colour type), `parsed_sounds[]` (sample rate, channels, frames, looped). Every parsed object carries `resource_id` (`<archive>#<entry index>`), `archive`, `index`, `format` and `decoding_status`, so it can be traced back to one entry — and cited by an id that stays unique where two entries share a name |
| `characters`, `stages`, `enemies`, `bosses` | Resource stems and names that the entry tables carry, each with its `evidence` and `confidence: inferred`. Empty when no entry name identifies one |
| `animations` | Per parsed sheet: `sprite_record_layout`, `table_size_layout`, sprite and script counts, `script_list[]` (`name`, `instructions`), an `opcodes` histogram, `duration_frames` (the last instruction time plus one), the page's `page_width`/`page_height`/`texture_format`, `sprite_rects[]` (up to sixteen `{id, x, y, width, height}`) with `sprite_rects_omitted`, and a note that instruction *semantics* are not implemented. `sprite_record_layout` is `offset-table-th19-44-byte` when neighbouring sprite records sit 44 bytes apart (TH19 and TH20, `sprite19_t`) and `offset-table-20-byte` when they sit 20 apart (TH06–TH18, `sprite_t`); a sheet with one sprite says nothing about its spacing and is reported as the classic width. `table_size_layout` names how the header holds its counts — a version word and two 16-bit counts, then the two offset tables — which is the TH13-and-later layout every TH19 and TH20 sheet uses |
| `audio` | `music` (file, tracks, looped tracks, seconds, `index_layout` — where the record fields sit and where the table starts, for the indexes whose fields are not where the documented format puts them — track names, confidence) or `absent` — the index is read from a loose `thbgm.fmt` or from the copy inside the title's archive; `sound_effects` (parsed count, formats by rate and channel count, playback requirement) |
| `gameplay_metadata` | `{id, value, source, confidence}` rows. Only what the data proves: one row pair per shot table read from the archive (`shot_table.<entry>.patterns`, `.rows`, `.layout`, `.first_record` — TH20's tables are `pl00.sht` and `pl01.sht`, inside `th20.dat`), the engine family. Rules that are not in the containers are an explicit `unknown` row |
| `engine_requirements` | `{area, requirement, confidence}` — what an engine has to implement, derived from what was detected. `unknown` where the launcher's own mapping is all there is |
| `engine_blueprint` | That title's own engine, as a specification: `title`, `game_id`, `engine_crate`, `how_to_read`, `items[]` (`id`, `topic`, `statement`, `evidence`, `basis`, `resources`, `open_questions`), and `observed_in_this_import` (counts, so a statement can be read against what this import actually holds). Ids are `<game_id>.<topic>` — `th20.incident_stones` — unique within the title and stable across versions, so a section can be cited. The three blueprints differ completely: TH07.5 is a fighting game with weather, a roster and two-player rounds; TH19 is a versus danmaku game with two fields and animal spirits; TH20 is a vertical danmaku game with Incident Stones, four equipment modes, Incident Attacks and grazing |
| `engine_development_notes` | `engine_crate`, `runtime_modules[]`, `must_implement[]`, `open_questions[]`, `recommended_next_steps[]`, `blocked_by_evidence[]` — what a developer has to write, what cannot be settled from the data, and what to investigate next. This is the section meant to be read by an assistant as the starting brief for that title |
| `unsupported_features` | `{feature, evidence, reason}` for everything present but not decodable here: `stage-and-boss-scripts`, `anm-opcode-semantics`, `shot-table-lasers` (TH20), `th19-shot-tables` (TH19's tables are not the layout this crate documents, so they are named and counted, not decoded), `th075-gameplay-data` (TH07.5's own `.dat`, `.pat` and `.sce`) |
| `errors`, `warnings` | `{code, source, message}`. Codes include `archive-open-failed`, `entry-read-failed`, `anm-parse-failed`, `png-header-failed`, `wav-parse-failed`, `sht-parse-failed`, `sht-layout-unknown`, `zlib-trailer-tolerated`, `zlib-reference-decoded`, `import-problem`. A refused JPEG page's message carries the stream's own marker walk — `SOF0 16x16 8-bit, 3 component(s) sampled 1x1 1x1 1x1, DRI 4, scan[0] 163 bytes, 0 restart(s)` — so a page that will not decode states its structure rather than only its symptom |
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
instead of writing an oversized file. The smallest form is about 19 KiB, because the evidence
legend, the completeness block and the title's blueprint are carried at every level: a
shortened document still says what the import holds, what was read of it, and what its engine
has to implement. What truncation shortens is the per-entry and per-resource listings.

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
the document. It also compares the keys the code writes with the keys
`docs/inspection-schema-v2.json` requires, for all three titles, so a section added in Rust
without a matching line in the schema — and in this page — fails a test rather than drifting
quietly.

The completeness block has its own Rust tests, because it is the section most able to lie:
an entry a parser read counts as `decoded`, a sheet a parser refused counts as `failed`, an
extension with no reader counts as `unsupported`, and `complete` stays false while any of
those remain. Which readers exist is a question about the **title**, not only the extension:
`.sht` is TH20's shot table, so a TH19 `.sht` is `unsupported` — "no reader here" — while an
entry the sampler never reached is `unopened`, "the budget ran out". A device report showed
those two being confused, with nineteen TH19 shot tables that had been read in full counted
as a budget problem. The budget itself bounds *bytes*, not entries, and it used to stop the
sampler outright: TH20's document read 221 of 285 entries and left sixteen waves and
seventeen sheets behind because the sheets had spent the 64 MiB first. Entries of a
megabyte or less are now opened after the budget is spent (they are bounded by the entry
count instead), so a wave is not held hostage by a sheet.

Two warnings are not refusals. `zlib-trailer-tolerated` counts the pages whose zlib stream
ends on its own final block, produces exactly the number of bytes the page's own header
states, and nonetheless disagrees with its Adler-32 trailer. Those pages are decoded and
used — the length is their check — but the document says how many there were, so nobody
reads "decoded" as "checksum verified".

`zlib-reference-decoded` counts the pages the fast decoder got wrong — or refused — and a
second decoder, which shares no code with it, got right. An independent Huffman and LZ77 reader is run on
the same bytes, and its answer is believed only when it reproduces the Adler-32 the encoder
wrote: that checksum is the encoder's own measure of its stream, so agreeing with it is
evidence, where agreeing with our own tables is not. The page is then decoded with the
right bytes rather than refused because two of our tables disagreed. A page both decoders
fail is still refused, and its message carries *both* answers — `the data is 147600 bytes
and the container says 147746`, then `, and a second decoder reads 147600 bytes with
Adler-32 5b0e1f22` — so the two decoders can be compared without another export. Its Kotlin half is checked by reading the sources, because there is no JDK in
the CI image that runs it.
