# The three engines, title by title: what is built, what was run, what is not known

This page answers, for TH07.5, TH19 and TH20 separately, the questions a reader of the
inspection document is really asking: *what does the engine do, what did it actually read
from my import, what has been executed, and what is still missing?*

Every claim carries one of these labels, and nothing carries a label it has not earned:

| Label | Means |
|---|---|
| `[PLANNED]` | Specified, not written |
| `[IMPLEMENTED]` | Written in the crate named, and it compiles |
| `[COMPILED]` | `cargo build`/`cargo test` compiled it in this workspace |
| `[TESTED]` | A test in this repository ran it and passed, in CI or on this machine |
| `[REAL-DATA-VERIFIED]` | Ran against your own imported archives, as reported in the device documents you fed back |
| `[DEVICE-VERIFIED]` | Ran on the Android device through the launcher |
| `[GAMEPLAY-VERIFIED]` | A person played it on a device and the behaviour matched the title |
| `[RUNTIME-VERIFIED]` | The engine executed its own loop, stepped frames and shut down, observed end to end |
| `[CLEANUP-VERIFIED]` | Shutdown released audio, textures, threads, state and returned to the launcher with nothing left behind |
| `[INSPECTION-VERIFIED]` | The inspection document for that title was generated and read back |
| `[BLOCKED]` | Cannot be done here, and the reason is given |

The honest summary, before the details:

* The inspection half is `[TESTED]` for all three titles: 40 Python checks driving the real
  probe over generated import trees, a differential harness that decodes 505 zlib streams
  the reader did not encode, plus 716 Rust tests across the workspace. Three of
  those tests feed every reader random bytes, every truncation of a valid file and every
  single-byte change of a sheet, and assert that a refusal cannot panic and that an accepted
  parse cannot describe something an engine would then draw with — that is how a sheet whose
  rectangle floats were NaN was found and turned into a refusal. The JPEG page reader is in
  those three tests as well, which is how its Huffman tables and its restart handling are
  held to the same rule.
* The three engines exist and are `[IMPLEMENTED]` and `[COMPILED]`, with 111, 158 and 135
  tests respectively. They read your archives — `[REAL-DATA-VERIFIED]` for the containers,
  texture pages, sound effects and the TH07.5 soundtrack.
* **`[BLOCKED]`, all three: `[DEVICE-VERIFIED]`, `[GAMEPLAY-VERIFIED]`, `[RUNTIME-VERIFIED]`,
  `[CLEANUP-VERIFIED]` after the latest changes.** This environment has no device, no
  JDK/Gradle/NDK and no real game archives. The last device documents predate the fixes in
  this branch, so anything below that needs a phone is marked `[BLOCKED]` rather than
  assumed.

---

## What changed after the last documents you sent

Eleven defects, each of which your documents pointed at (or, for the last two, which the
tests written for the others found), and each fixed at its cause. The evidence classes say
what has actually been checked here.

1. **The animation sheets, which is why TH19 showed 0 of 115 and TH20 0 of 74.**
   `[TESTED]` The reader was written for the **TH06** layout — sprite and script records
   sitting inline after the header — while every TH13-and-later sheet stores two offset
   tables and points at its records. Your own document held the header words
   `8, 65537, 16777216, 327712, 76, 0`; read as the TH13 layout that is version 8, one
   sprite, one script, a 256x32 page, and a name table at 76 = `64 + 1*4 + 1*8`, exactly
   the size of the header and its two tables. The reader now uses that layout (from thtk's
   `anm_header11_t`), reads sprite records where their own offsets point, and takes the
   script table as `{id, code_offset}` pairs. A file whose version is not 8 is refused by
   version, with its header words quoted, rather than guessed at.
2. **Sprite record width, 20 bytes for TH06–TH18 and 44 for TH19 and TH20.** `[TESTED]` A
   rectangle does not need the five extra floats, and every sprite has its own offset, so
   the width is worked out from the spacing between neighbouring offsets and reported as
   `resources.parsed_sheets[].sprite_record_layout` (`offset-table-20-byte` or
   `offset-table-th19-44-byte`) — evidence from the file, not a guess from its name.
3. **A page that is a JPEG stream is now decoded.** `[TESTED]` TH19 and TH20 can store a
   THTX page as JPEG (`anm_header11_t.jpeg_quality`), and thtk prints that byte without
   decoding it. Your TH19 document showed thirty-three sheets whose pages begin `FFD8FF` —
   `ebg00`…`ebg08`, `end00`…`end18`, `sig`, `staff` and `pl14b`…`pl18b`, at 1280x960,
   1280x4096 and 512x512 — so the refusal is gone and `tha_data::jpeg` decodes them:
   baseline and extended-sequential 8-bit Huffman streams, all four chroma subsampling
   ratios, restart intervals, grey and YCbCr and direct-RGB pages. Progressive, lossless
   and arithmetic-coded streams are refused **by name**, because each is a second decoder
   rather than a flag. The decoder is checked against ImageMagick's own decode of five
   fixtures (4:4:4, 4:2:0, 4:2:2 with an odd size, grey, a gradient) and agrees within two
   levels per channel; a stream built byte by byte in the tests covers restart markers,
   which this `convert` cannot be asked to emit.
4. **`thbgm.fmt`, which TH19 and TH20 could not read.** `[TESTED]` Both indexes are 17 bytes
   longer than a whole number of 52-byte records (1,265 = 17 + 24*52, 1,005 = 17 + 19*52).
   The documented record has `offset` at +16, `intro` +24, `loop` +28 and the `WAVEFORMATEX`
   at +32, and read that way their tracks claim to run past the end of the `thbgm.dat`. The
   reader now finds the table start from the file's size and searches the record layouts,
   accepting one only when **every** record validates — PCM, channels, rate, block
   alignment, lengths, offsets that start at zero and never go backwards, and a range inside
   the dat. A file that is a whole number of records long is read with the documented layout
   only, so a damaged documented file is still reported as damaged. Which layout was used is
   written into the document as `audio.music.index_layout`.
5. **TH20's `.sht` tables, which failed with "data ended while reading SHT shot record".**
   `[TESTED]` `pl00.sht` and `pl01.sht` on your device are 57,012 and 51,252 bytes: both are
   12 bytes plus a whole number of 120-byte records (475 and 427). No 0x5d4-byte header can
   describe either file, and read with one, the last pattern runs off the end. The reader
   now tries three layouts — the documented 0x5d4 header with an offset table, a 12-byte
   header with one, and a 12-byte header with the patterns packed back to back — and accepts
   a layout only when every pattern ends with its own terminator and the rows reach the end
   of the file. The layout is reported as `shot_table.*.layout`.
6. **No inspection documents in the launcher, which you reported.** `[TESTED]` The generator
   wrote schema 2 and `GameInspection` validated for 1, so `validate` refused every document
   and `Reports` left out what it could not validate: six files on disk, an empty screen, and
   "Nothing captured yet". The constant is now 2, `scripts/test_inspection_report.py`
   compares it with `tha_data::inspection::SCHEMA_VERSION` (and the schema name, the size cap
   and the report path), and a file that exists but cannot be read is listed in red with its
   reason and its path instead of being dropped. The documents you already have are **not**
   thrown away: version 1 is read as well as written-as-2, so the files on your phone can be
   exported now rather than after another launch of each title.
7. **Art loading now says which entry failed and why.** `[TESTED]` A count of "74 entries
   refused" is not a diagnosis; the load keeps the first refusal, with the entry's name and
   the reader's words, and the engine log line carries it.
8. **The zlib trailer, which is how twelve TH19 sheets failed with "zlib checksum
   mismatch".** `[TESTED]` The reader took the Adler-32 from the last four bytes of the page
   and assumed the page was exactly one zlib stream. Your TH19 document showed twelve pages
   whose data inflates perfectly and whose checksum then disagreed — the signature of a
   trailer that is not where the code looked. The trailer is now read where the DEFLATE
   stream actually ends, padding after it is allowed, and a mismatch names both offsets it
   tried (`the stream says X at offset N`). A test appends padding to a real stream and
   decodes it, and another checks that a checksum which matches neither position is still
   reported.
9. **The LZSS last match, which is how `help_01.png` failed in TH20.** `[TESTED]` An LZSS
   stream may end with a back-reference that runs a few bytes past the declared length; the
   original copies all of it and the caller keeps the declared bytes, which is what thtk's
   `th_unlzss` does. The reader refused it, so a valid page was reported as corrupt. It now
   copies the whole match and keeps the declared length, and a test pins that — the old
   test that asserted the refusal says the opposite, because the evidence said the opposite.
10. **TH19's shot tables were counted as `unopened`, and they are `unsupported`.**
    `[TESTED]` Nineteen `.sht` entries in your TH19 document were read, deliberately not
    parsed (only TH20's layout is documented here), and then counted as "the sample budget
    ran out" — which sends a reader looking for a budget instead of a format. A title's
    readers are now asked for by name: a TH19 `.sht` is `unsupported` with `"reader": "none
    in this build"`, one warning says why, and `unsupported_features` still lists it.
11. **A PNG row filter could crash the reader.** `[TESTED]` Found while adding the JPEG
    fixtures: ImageMagick's plain RGB PNGs filter their first row with Paeth, whose
    predictor is `left + above - upper_left`, and those were added as unsigned bytes — so a
    dark pixel under a bright one panicked the debug build that Android tests run and wrapped
    in release. The arithmetic is signed now, a fixture set caught it, and a unit test pins
    the case.

---

## What changed after the documents of 2026-12-19, 00:00

Those three documents are the first from a build carrying everything above, and they answered
the questions the previous section could not: every entry of both titles was opened (353 of
353 and 285 of 285, `projected_extra_ms` 0), and each page that still fails now names both
decoders' answers. What they showed, and what was done:

1. **The second decoder earned its place, by disagreeing with nobody.** `[MEASURED]` For all
   fourteen zlib pages that fail, TH19 and TH20 both, the message reads the same: `a second
   decoder reads N bytes with Adler-32 X` where N and X are *exactly* the first decoder's own
   numbers (`the data is N bytes`, `the data is X`). Two readers that share no code produce
   the same bytes, so the bytes are what the stream says and the thing that is wrong is the
   container around them: its stated size and the checksum it stores. TH19's `pl15` says it in
   one line — the header states 147600 bytes, both readers read 149239 from a 31910-byte
   `IDAT` whose stream ends exactly where the trailer sits.
   So the reader now draws those pages: when both decoders agree, the page is used at the
   geometry its own header states, cut or padded to that size (never past it), and the sheet's
   `page` field says which way it was fitted. A checksum that matches the *first* stated bytes
   is treated as proof and short-circuits this, since it proves the page is those bytes and the
   rest was appended. `[UNVERIFIED]` Whether every one of the fourteen comes out pixel-exact
   cannot be settled without the archive; what can be said is that the top of each image is
   the bytes the file holds, that a cut never removes anything but the bottom, and that the
   document names each page and the arithmetic.
2. **The four JPEG pages that decoded and were then refused.** `[MEASURED]` `ebg04`, `end03`,
   `end12` and `title` (TH19) and `ebg04`, `e01a3` and `e00a4` (TH20) came back as `JPEG stream
   holds no marker where one is required` — after their scans had decoded, because the walk
   carried on into the bytes behind a scan that had already stopped early. The walk now stops
   where the scan did: the page is decoded as far as its data goes, the blocks it does not hold
   are left at neutral grey, and the sheet says how many rows are flat. That is seven pages the
   engine now draws instead of failing on.
3. **The second decoder is now asked about streams the first one refuses, not only about
   streams whose checksum disagrees.** `[MEASURED]` TH20's `st03enm` (`invalid Huffman code`,
   a 512x400 page with a single 62271-byte `IDAT`) and `title` (a 1280x960 page in 46 `IDAT`
   chunks, `a back-reference points 9290 bytes back, before the start`) were refused without a
   second opinion ever being taken, because the second decoder was only consulted on a
   checksum mismatch. It is consulted on refusal now, and believed when the stream's own
   checksum matches its output.
4. **A long ANM entry chain was being called a chain that does not end.** `[MEASURED]`
   TH19's `abcard.anm` (3 MB, one entry per card) hit a cap of 64 entries. Every `next` offset
   is an unsigned number added to the current one, so a chain can only move forward and cannot
   loop; the cap is now 4096 and the message says how many entries there were and where the
   last one started, instead of the symptom.
5. **What these documents also settled, so that no further export is needed to *decide*:**
   `bytes_without_a_reader` is 1,036,287 bytes for TH19 and 966,526 for TH20 — the shot
   tables and the music index, exactly the two things whose bytes are missing here. Nothing
   else in either title is unread: 142 and 127 entries are formats no engine of this launcher
   plays, and both counts are named per extension.

## What changed after the documents of 2026-12-18, 18:02

Those three documents (`app 9.9.9`, schema 2) are the state this branch was fixed from, and
nothing below needs another export to be read: each item says what the reader now does and,
where it still refuses, what the document now carries instead of a question.

1. **The thirteen sheets that disagree with their own Adler-32 got a second opinion, from a
   decoder that shares no code with the first.** `[TESTED]` The harness proves the fast
   decoder matches zlib on 505 streams, so the disagreement is not obviously ours; but
   "our decoder passes our tests" is not evidence about *those* bytes. So a second DEFLATE
   reader (`tha-data/src/inflate_reference.rs`) was written from the format description
   instead of from the first one — different tables, different bit reader, different loop
   structure — and it is consulted only when the first decoder's trailer check fails. Its
   answer is believed when *it* reproduces the Adler-32 the encoder wrote, at either of the
   two positions a stream's trailer can sit at. That checksum is the encoder's own measure
   of its own output, so agreeing with it is evidence where agreeing with us is not. A page
   recovered this way is decoded and counted as `zlib-reference-decoded`. A page both
   decoders disagree with is still refused, and its message now carries both answers
   (`the data is 147600 bytes and the container says 147746`, then `, and a second decoder
   reads 147600 bytes with Adler-32 5b0e1f22`), so no further export is needed to compare
   them. `[UNVERIFIED]` Whether those thirteen pages recover cannot be settled here: the
   archives are on your device, and the fixtures in this repository are synthetic. What can
   be said is that the next document will name every page where the two decoders disagree,
   and its `zlib-trailer-tolerated`/`zlib-reference-decoded` counts will say which of the two
   the encoder agrees with.
2. **A PNG page that will not decode now states its own chunk walk.** `[TESTED]` A refusal
   used to name the page's size and the zlib error. It now also carries the file's structure:
   `IHDR 256x144 8-bit RGBA (colour type 6), no interlace; IDAT 1 chunk(s), 147600 bytes;
   also pHYs(9); then IEND at 147641` — colour type and bit depth (which is what decides
   whether our row arithmetic is even the right arithmetic), the number and total size of
   the `IDAT` chunks, any other chunks present, and where the walk stopped. A page whose
   chunk runs past the end of the data says so with the count of bytes present
   (`IDAT 1 chunk(s), 216 of 456 bytes present`), and a page that is not a PNG at all says
   `not a PNG stream` rather than pretending to walk it. Three numbers then sit side by side
   in one document — the PNG header's declared size, the `IDAT` bytes collected, and the
   bytes the decoder produced — which is what separates "the stream is right and the file's
   checksum is wrong" from "we collected the wrong bytes".
3. **The four JPEG pages that stopped mid-scan are decoded as far as they go, and say how
   far.** `[TESTED]` TH19's `ebg04`, `end03`, `end12` and TH20's `ebg04` are baseline
   1280x960 pages whose entropy data runs into a marker or a bad coefficient about 27 KiB in.
   The blocks before that point are pixels the file really holds, so the page is no longer
   refused whole: the scan decodes until it cannot, the blocks it did not reach are left at
   the level a zero-coefficient block decodes to (128, neutral grey — not black, and not a
   tinted chroma plane), and the page's `page` field carries the note
   `scan[0] decoded 1320 of 1920 blocks; ... the rest of the image is left flat`. A page
   that ends without its end-of-image marker is likewise taken at its word rather than
   refused for the want of two bytes. `[TESTED]` A hand-built 32x32 page cut in the middle
   of its entropy data decodes the eight blocks its two bytes hold and leaves exactly one
   note; a whole page leaves none.
4. **A document may no longer run out of budget on a whole title, and says what a budget is
   made of.** `[TESTED]` At 64 MiB, TH19's document left ten sheets unopened and TH20's
   seventeen, so those sheets could never be described; `projected_extra_ms` said what
   reading them would cost (5.9 s and 10.1 s on a 2024 phone). A whole TH19 archive is
   116 MB and a whole TH20 one 152 MB, so the budget is now 256 MiB and either title fits
   with room to spare. Each budget row also carries `bytes_without_a_reader`: the bytes no
   reader in this build can read even with an unlimited budget, which is the part of a
   budget that more time does not buy. It is 0 where every format has a reader, and it names
   the size of the remaining hole where one does not.
5. **A shot table this build cannot read now carries the arithmetic a layout would be
   measured against.** `[TESTED]` TH19's nineteen `.sht` files are still `unsupported` with
   `"none in this build"` — there is no fourth layout-by-guess on this branch — but the
   warning now states the file's size, the documented layout's header (1,492 bytes) and
   record (120 bytes), and what they leave here (`records and bytes over`), so the question
   "is this table 120-byte rows after a 1,492-byte header, or something else" can be
   answered from the document. TH20's `pl00.sht` (57,012 bytes) and `pl01.sht` (51,252) keep
   their fuller refusal, which quotes the offset table's shape as well.
6. **What did not change.** The two music indexes are still refused with their record words
   quoted (see item 6 of the previous section), and TH07.5's `.dat`/`.pat`/`.sce` still have
   no reader: each is a format this build has no description of, and the document says so
   per extension, with sizes, rather than reading them as something they are not.

## What changed after the documents of 2026-12-18

Your three documents of 18 December (`app 9.9.9`, schema 2) show the fixes above working:
TH19 decodes **102 of 125** animation sheets (was 70), TH20 **52 of 74** (was 0 — the
earlier report was a build that predated the reader), TH19's fourteen PNG pages, all
seventy-two of its sound effects and fifty-six of TH20's, and TH07.5's 252 entries are
named, classified and correctly left `unsupported` with zero errors. Nineteen TH19 shot
tables now say `unsupported` with `"none in this build"` instead of hiding behind the
budget.

What that left, and what was done about it:

1. **Thirteen sheets whose zlib data decodes and whose Adler-32 does not match — and the
   decoder is not the reason.** `[TESTED]` TH19's `pl15`, `notice`, `pl06`, `pl04b`,
   `pl13b`, `screenswitch`, `world02`, `world11`, `pl00f`, `pl08f` and TH20's `notice`,
   `st02logo`, `screenswitch` inflate to the end of their stream and then disagree with the
   checksum at *both* positions the reader tries. A decoder bug was the obvious suspect, so
   it was tested rather than assumed: a new harness
   (`scripts/test_inflate_against_zlib.py`, `tha-data-inflate`) feeds the reader 505 streams
   that zlib encoded here — every level, window size (9–15 bits), memory level, the five
   strategies, sync/partial/full flushes between blocks, sizes from zero bytes to a 640×480
   image — and compares the decoded length and Adler-32 with zlib's own answer. **All 505
   agree.** The decoder is not what those thirteen pages disagree with, so the change is in
   what the reader accepts: a page whose container states its decoded size, and a stream
   that ends on its own final block having produced exactly that size, is accepted, and the
   mismatch is counted and reported (`zlib-trailer-tolerated`) instead of being called a
   verified checksum. A stream of the wrong length is still an error, and its message now
   carries both lengths as well as both offsets.
2. **A page whose own size field cuts its stream short.** `[TESTED]` TH20's `st03enm.anm`
   ends "while reading DEFLATE stream": the page states a size that stops in the middle of a
   block. The rest of the entry is now tried, and the retry is accepted only when the page
   decodes whole — a PNG whose data reaches the size its `IHDR` states, a JPEG that reaches
   its end-of-image. A stored-pixel page is never extended, because nothing in it says where
   padding would start; a test pins both halves of that rule.
3. **The sample budget starved the small entries.** `[TESTED]` TH20's document read 221 of
   285 entries and left 64 unopened, seventeen of them sheets and sixteen of them waves: the
   sheets spend the 64 MiB byte budget in the first pass and the loop then stopped for
   everything behind them, waves included. The budget still bounds bytes, and small entries
   (≤ 1 MiB) are now bounded by the entry count instead, so a wave or a table is read after
   the budget is spent while a 2 MiB sheet still is not.
4. **The four JPEG pages that still do not decode.** `[TESTED]` TH19's `ebg04` and `end12`
   stop at "scan ran into a marker before its last block" and `end03` at "AC coefficient
   leaves the block"; TH20's `ebg04` fails the second way. Thirty of the thirty-three pages
   decode, so this is not a missing feature but something about these four streams. Every
   JPEG error now names the block and the MCU it happened in, and the marker by its number
   (`FFD3`), because whether the marker is a restart (`FFD0`–`FFD7`) or something else
   decides the question: a restart means the scan's MCU count and the file's interval
   disagree, anything else means the scan ends early.
5. **TH20's two shot tables still are not read, and now say what shape they are.**
   `[TESTED]` `pl00.sht` (57,012 bytes) and `pl01.sht` (51,252) are 12 bytes plus a whole
   number of 120-byte records, and the offset table at `0x5d4` holds 156 offsets that are in
   range and increasing before the last few run 16–20 bytes past the end of the file. Both
   near-misses are named in the refusal, and the message now also carries the file's shape:
   how many records fit, how many start with a negative byte, how many are all zero, and how
   many of the `0x5d4` offsets land exactly on a 120-byte row boundary. That is the one
   number that separates "the documented layout is right and the file's tail is short" from
   "the rows are not 120 bytes".
6. **Both music indexes are still refused, and the message now quotes three whole records.**
   `[TESTED]` TH19's `thbgm.fmt` is 1,265 bytes and TH20's 1,005: both are the 17-byte
   `Touhou Music File` magic plus a whole number of 52-byte records (24 and 19), and the
   first record's first byte is zero — which every layout this reader knows reads as "the
   table is empty", hence `thbgm.fmt lists no tracks`. Nine of the first record's thirteen
   words are identical between the two titles (`3221225472`, `3221226272`, `1140851200`,
   `268435628`, `67109553`, `4096`), so the record does not begin with a name and may not
   begin with a track. The message now carries all thirteen words of the first, second and
   last records; three records are what it takes to see which field is an offset in a
   `thbgm.dat` of 590 MB (TH19) or 430 MB (TH20).

Nothing above claims to have run on your device. What the next documents should answer is
short, and it is in the section below.

---

## Speed — measured, not asserted

`[TESTED]` The engine had never had a stopwatch put to it, and a texture page that takes
80 milliseconds is 80 milliseconds every time a sheet is opened. So the decoders were
measured on a desktop core, on the pages the titles actually hold — a 1280×960 page,
2.5 MB of deflate — before anything was changed, and the same benchmark after. Best of
three, release build, one core:

| Work | Before | After |
|---|---|---|
| Inflate one 1280×960 RGBA page (2,535,469 bytes of zlib, 4,915,200 out) | 75.5 ms | **39.0 ms** |
| PNG page, whole decode (inflate + unfilter + RGBA) | 79.6 ms | **41.1 ms** |
| ANM entry end to end, page included | 81.0 ms | **41.5 ms** |
| LZSS, 32 MiB of literals from a 37,748,736-byte stream | — | 51.3 ms (≈625 MB/s) |
| JPEG page, baseline 4:2:0 | 60.5 ms | 60.8 ms (unchanged) |

The win is one change: the Huffman decoder was walking codes bit by bit, so every symbol
cost up to fifteen shifts and compares. It now has a 9-bit lookup table built once per
block type, and a bit reader that fills 32 bits at a time and hands whole unread bytes back
(`rewind`) so the byte position a caller asks for is still exact — the test that reads a
trailer behind padding is what holds that second half in place. Ten of the twelve pages in
a TH19 import are PNG, so this is the whole of that title's texture load halved.

Four TH19 and TH20 JPEG pages stop mid-scan; they are now decoded as far as they go and
the sheet's `page` field says how far (`scan[0] decoded 1320 of 1920 blocks; … the rest of
the image is left flat`), so nothing is refused for a want of bytes the file does not hold.

The JPEG decoder is untouched, and the reason is a measurement rather than a shrug: with
its inverse DCT skipped entirely the same page decodes in 36.1 ms instead of 62.6 ms, so
the transform is 42% of it and the entropy decoder is most of the rest. Neither is a bug
and both are a rewrite, which is a change no device has asked for yet.

The engine's own path is unchanged in behaviour, and every decoder is held to the same
tests as before: 716 Rust tests, 505 streams against zlib, and the three round-trip
suites that feed each reader every truncation and every single-byte change of a valid
file. A faster decoder that accepted a file the slow one refused would fail those.

---

## TH07.5 — Immaterial and Missing Power

### 1. Title identification
`[IMPLEMENTED]` The crate is `tha-th075`, `GAME_ID = "th075"`, `ENGINE_ID = "tha075"`.
The inspection document for TH07.5 names `th075` in `game.id`, and `blueprint_for(Th075)`
is a different static table from the other two, so a TH07.5 document can never carry TH19's
or TH20's requirements.

### 2. Import structure
`[REAL-DATA-VERIFIED]` From your device document: two containers, 252 entries, container
index read in full. `[BLOCKED]` No `.tex`/`.dat` *decoder* exists in this build, so the
picture, sprite and gameplay payloads are named, sized and classified, and explicitly not
read: `completeness.by_extension` marks `.tex` and `.dat` as `unsupported` with
`"reader": "none in this build"`, and `engine_blueprint.observed_in_this_import` shows zero
sheets and zero pages for that import. The document does not pretend otherwise.

### 3. Data actually decoded
`[REAL-DATA-VERIFIED]` The music index: 34 tracks, 2,425 seconds, read from `thbgm.fmt`
inside the archive. `[IMPLEMENTED]` The crate's own stage and boss script readers are not
written; those extensions are listed as `unsupported`, with the reason.

### 4. Engine
`[IMPLEMENTED]` `characters`, `moves`, `command`, `combat`, `ai`, `render`, `hud`, `game`:
a fighting game — a roster with per-move frame data, command input with button strengths,
a combat loop with projectiles, blocking and hit resolution, and an AI opponent. Two
players are supported by input: `game.p2_character` and a second key map
(`fighting_default_player2`) are part of the state. 8,184 lines, 111 tests.
`[BLOCKED]` Weather is **not implemented**. The title's weather system is named in the
blueprint as a requirement with `evidence: "inferred"`, and `open_questions` says the
effect data is not in a form this build can read. It is not in the engine.

### 5. Runtime
`[IMPLEMENTED]` `tha-th075::android::run` is the title's own entry point: it validates the
import, opens the player's art and soundtrack, builds `Engine`, then calls
`tha_platform::host::run(engine, …)`, which owns the loop, timing, input, audio and Android
background events for this title. `[IMPLEMENTED]` The runtime ledger
(`tha-th075::lifecycle`) refuses a second live runtime, freezes frames on pause without
releasing anything, and releases the resources it recorded exactly once on stop.
`[TESTED]` Seven lifecycle tests, including ten launches and exits back to back inside one
process with nothing left behind, and one that asserts this crate answers to one game id
only. `[BLOCKED]` `[RUNTIME-VERIFIED]` and `[CLEANUP-VERIFIED]` need a device.

### 6. Rendering and audio
`[IMPLEMENTED]` Compose hosts a `SurfaceView`; the engine draws into a canvas the platform
layer uploads as one texture per frame — no per-sprite JNI calls in the loop. `[IMPLEMENTED]`
Audio goes through one SDL device opened for the session and closed on shutdown.
`[BLOCKED]` The soundtrack plays from your `thbgm.fmt` and a generated tone synthesiser;
decoding and mixing the original `.wav` set is not written.

### 7. Input and touch
`[IMPLEMENTED]` Touch is routed through `RustTouchBoard`: a d-pad, four attack strengths and
start, mapped to the same key map a keyboard uses. `[BLOCKED]` Feel — dead zones, thresholds
and reach — has not been checked by a person on a phone.

### 8. Inspection
`[INSPECTION-VERIFIED]` Document generated for TH07.5 and parsed as JSON; every section
present; completeness block reports what that import actually yielded; blueprint ids are
`th075.*`.

### 9. Error handling and diagnostics
`[IMPLEMENTED]` A failed import stops the engine with a named exit status and writes the
diagnostic report; no engine starts on an import it could not validate.

### 10. What is not known
`[BLOCKED]` Whether the frame data matches the original; the weather system; sprite and
stage art in `.tex`/`.dat`.

### 11. Next steps
Write a `.tex`/`.dat` reader for TH07.5's own formats; then the weather effect table. Both
are named in `engine_blueprint` as `th075.*` items with their evidence class.

---

## TH19 — Unfinished Dream of All Living Ghost

### 1. Title identification
`[IMPLEMENTED]` `tha-th19`, `GAME_ID = "th19"`, `ENGINE_ID = "tha19"`; `blueprint_for(Th19)`
is its own table, and the crate's own modules (`routes`, `taming`, `net`) do not exist in
the other two.

### 2. Import structure
`[REAL-DATA-VERIFIED]` 353 entries indexed. `[REAL-DATA-VERIFIED]` 115 of 115 `.anm` entries
failed in your document. Two bugs were behind that number and both are fixed: the names were
being refused as non-UTF-8 (now read through one decision point, `names::from_field`, which
keeps Shift-JIS bytes as `sjis:<hex>`), and — the larger one — the sheets were being read
with the **TH06** layout, which is why a sheet whose header the same document quoted parsed
as nothing. `[BLOCKED]` The effect on a real archive is not yet observed on a device.

### 3. Data actually decoded
`[REAL-DATA-VERIFIED]` 14 texture pages, 72 sound effects, the music index (24 tracks,
1,265 bytes — 17 bytes of prefix and 24 records). `[TESTED]` The animation sheets are read
with the TH13 layout and the 44-byte TH19 sprite records, and the sheet's own image page is
decoded (PNG or raw pixels) — on generated sheets, since no real `.anm` is here.
`[BLOCKED]` 0 of 115 animation sheets in your last document; the next document is what will
say whether that number moved.

### 4. Engine
`[IMPLEMENTED]` `characters`, `world`, `routes`, `taming`, `net`, `render`, `hud`, `game`:
a competitive danmaku game with two fields, wild animal spirits that can be hit and tamed
(`taming::WildSpirit`, `TameLedger` with levels), routes that decide how the two fields meet,
and a LAN link (`net`) for a second player. 9,333 lines, 158 tests.
`[BLOCKED]` `[GAMEPLAY-VERIFIED]` for anything: two phones are needed.

### 5. Runtime
`[IMPLEMENTED]` `tha-th19::android::run`, its own ledger, and its own shutdown: `Game::shutdown`
saves the configuration and closes the network link, draining what is still queued, before
the platform layer destroys the window and audio device. `[TESTED]` Seven lifecycle tests,
including a second start being refused while a paused runtime is still live. `[BLOCKED]`
Device runtime and cleanup verification.

### 6. Rendering and audio
`[IMPLEMENTED]` Two-field canvas, HUD with spirit and route state. Audio as for TH07.5: one
device, closed on shutdown. `[BLOCKED]` Original music playback.

### 7. Input and touch
`[IMPLEMENTED]` `Th19TouchBoard`: move, shot, special, and the field switch. `[BLOCKED]`
Feel unverified on hardware.

### 8. Inspection
`[INSPECTION-VERIFIED]` Document generated and parsed; blueprint ids are `th19.*`;
`completeness` names `.anm` as the extension that was failing rather than burying it in
`errors`.

### 9. Error handling and diagnostics
`[IMPLEMENTED]` Named exit statuses, a diagnostic report per launch, and structured errors
for every entry that failed, each carrying the archive and entry index.

### 10. What is not known
`[BLOCKED]` Whether the layout rewrite makes the sheets parse on your data; whether the
thirty-three JPEG pages decode on your data — the decoder matches libjpeg to within two
levels on the fixtures, and your pages have not been through it yet; whether the
1280x4096 page is one image or a strip of several; whether the two fields are positioned the
way the original does; the network protocol against a real second device.

### 11. Next steps
Read back a TH19 document from the device: the `completeness.by_extension` row for `.anm` is
the single number that says whether the fix worked, and `resources.parsed_sheets[].table_size_layout` and
`resources.parsed_sheets[].sprite_record_layout` say which layout the reader found in your
files. The thirty-three JPEG-paged sheets should move from `errors` into the `.anm` row; a
`errors[]` entry beginning `ANM: the WxH page (N bytes) is a progressive JPEG` would say the
one thing the decoder still refuses, and that is a second decoder rather than a bug.
`errors[]` now carries the header words of the first sheet that failed, so a wrong layout
cannot hide again.

---

## TH20 — Fossilized Wonders

### 1. Title identification
`[IMPLEMENTED]` `tha-th20`, `GAME_ID = "th20"`, `ENGINE_ID = "tha20"`; its own blueprint
table; its own modules `stones`, `weapons`, `shot`, `bombs`, `stage`, `progress`.

### 2. Import structure
`[REAL-DATA-VERIFIED]` 285 entries indexed. `[REAL-DATA-VERIFIED]` 9 texture pages and 56
sound effects decoded; 0 of 57 `.anm` sheets and 0 of 2 `.sht` tables decoded, with 60 errors
that named a symptom rather than the cause. `[TESTED]` Both causes are fixed: the sheets were
read with the TH06 layout (see above), and the shot tables were read with a 0x5d4-byte header
that neither of your two files can be — both are 12 bytes plus a whole number of 120-byte
records. The reader now decides the table layout from the file and validates it.

### 3. Data actually decoded
`[REAL-DATA-VERIFIED]` Pages, waves, music index (19 tracks, 1,005 bytes — again 17 bytes of
prefix plus 19 records), the shot tables `pl00.sht` and `pl01.sht` located through
`Character::roster_index()`. `[TESTED]` The sheets, their TH19 44-byte sprite records, their
image pages, and the shot tables in all three layouts, against files built to those layouts.
`[BLOCKED]` The same readers against your real `.anm` and `.sht` files.

### 4. Engine
`[IMPLEMENTED]` A vertical-scrolling danmaku game: six stages (`stage`), two playable
characters (`weapons::Stone` kit, `Character::ALL`), four shot modes — Main, Diffusion,
Concentration, Support — that cycle during a stage, equipped stones that change damage,
rate, graze bonus, piercing, lives and score, grazing, spell cards, bombs and per-run
progress. 6,927 lines, 135 tests.
`[BLOCKED]` Incident Attacks and the four-colour Incident Enemies are named in the
blueprint; the stage script data that would drive them is not readable in this build. They
are not implemented, and the blueprint says so with `evidence: "unknown"` on the parts that
depend on it.

### 5. Runtime
`[IMPLEMENTED]` `tha-th20::android::run`: validates, loads shot tables per character, opens
art and music, starts the ledger with what actually loaded ("music", "art",
"shot-tables"), runs the host loop, then stops the ledger and logs what it released.
`[TESTED]` Seven lifecycle tests per title. `[BLOCKED]` Device runtime and cleanup
verification.

### 6. Rendering and audio
`[IMPLEMENTED]` Danmaku canvas with the shot-mode overlay and HUD. `[BLOCKED]` Original music
playback and the original sprite art, which needs the sheet decoder to be observed working
on your data.

### 7. Input and touch
`[IMPLEMENTED]` Move, shot, focus, bomb and mode switch on the touch board. `[BLOCKED]`
Feel unverified on hardware.

### 8. Inspection
`[INSPECTION-VERIFIED]` Document generated and parsed; blueprint ids are `th20.*`; the
`engine_blueprint` states Incident Stones, the four modes and grazing, and marks what the
import could not establish.

### 9. Error handling and diagnostics
`[IMPLEMENTED]` Every failed entry carries a code, the archive name and the entry index; the
completeness block counts failures per extension so a mass failure cannot hide in a list.

### 10. What is not known
`[BLOCKED]` Whether the `.sht` tables and the sheets now decode on your files; the Incident
Attack data; whether six stages means the same thing in the original.

### 11. Next steps
One device document from TH20 answers three questions at once: the `.anm` row, the `.sht`
row (with `shot_table.*.layout`), and `audio.music.index_layout` for the music index.

---

## How to read the next document you send back

1. `completeness.by_extension` — the `decoded`/`failed`/`unsupported` columns per extension.
   This is the number that says whether a reader works on your data.
2. `completeness.complete` and `why_not_complete` — never true unless everything was read.
3. `engine_blueprint.observed_in_this_import` — how much of the blueprint this import can
   support today.
4. `resources.parsed_sheets[].sprite_record_layout`, `shot_table.*.layout` and
   `audio.music.index_layout` — which of the layouts each reader found in *your* files. These
   are the fields that make the next document shorter than this one.
5. `errors[]` — each carries the archive, the entry index and a code that names the layout
   that was tried, so a failure can be fixed rather than worked around.
6. `inspection_cost` — `wall_ms`, the phases sorted by cost, and per archive the bytes
   opened against the total with `projected_extra_ms`, which is what reading the rest would
   add at the rate this run achieved. This is the block to read when the inspection felt
   slow: it says which reader spent the time, and whether the sample budget or the clock is
   the limit.
7. `warnings[]` — `zlib-trailer-tolerated` counts the pages that passed on the length their
   own header states rather than on their checksum, so the number of sheets in that state is
   visible instead of being folded into "decoded". `sht-layout-unknown` is the per-title
   reader rule, and `import-problem` is where a container's index or a music index is
   refused by name.

## What this page does not claim

No test on this page was run on a phone. Ten of the twelve labels above are earned inside
this repository; `[DEVICE-VERIFIED]`, `[GAMEPLAY-VERIFIED]`, `[RUNTIME-VERIFIED]` and
`[CLEANUP-VERIFIED]` are `[BLOCKED]` for all three titles until a device run is fed back.
The fixture archives used by the tests are generated by `scripts/make-game-data-fixture.py`
and are never presented as game data: the tests that use them say so in their names where it
matters, and `completeness.complete` is false for every fixture, on purpose.

---

## Why the games looked like the engine, and not like the games

Two defects in the run-time path — not in the decoders — are why a launch showed the
engine's own shapes even when the archive had been read successfully.

**The pages were found by a name the titles never use.** `ImportedArt::page_matching` looked
for a page whose entry name contains the character's name, and both titles name the player's
page `pl00.anm` (Reimu) and `pl01.anm` (Marisa) — the archive listing in the inspection
document says so, entry by entry. The search found nothing, the engine logged `tha20: no
animation page named after Marisa; drawing the engine's marker`, and drew a marker over a
sheet it had already decoded. `page_matching_any` now takes the archive's own stems first and
the character's name second, the engines pass `pl00`/`pl01` for the two characters the
listing confirms, and the log names the entry and sprite that answered, so a device report
can check the choice. A character whose page this engine cannot name is still drawn as a
marker rather than given another character's face.

**Every page was kept, and TH19 has 125 of them.** A page is a full-size RGBA sheet —
TH20's `pl00.anm` alone is a 1.8 MB entry — so decoding the whole archive eagerly is
hundreds of megabytes on a device that has already given the game its heap, which ends a
launch in the art loader rather than in the game. `ImportedArt::open` now stops keeping pages
at 96 MB of RGBA, stops reading entries once the budget is spent, counts what it left out,
and says so in the log: `N page(s) left out to stay inside the art budget`. Nothing is
invented and nothing is silently missing — the count is the difference between "the archive
had more than was drawn" and "the archive had nothing".

Both are `[IMPLEMENTED]` and tested in this repository
(`a_page_is_found_by_the_stem_the_title_actually_uses`,
`the_art_budget_bounds_what_a_launch_keeps`); whether the pixels land in the right place on a
phone is `[BLOCKED]` until a run says which entry and sprite it chose.
