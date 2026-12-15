# Diagnostics

The launcher can say *that* a title did not start. This is the part that makes the message
actionable: a versioned JSON document describing the app, the device, the imported files,
what every parser accepted, and what went wrong — produced locally, under a size cap, and
only while Developer Mode is on.

## The gate

Reporting is developer-only, and the restriction lives in three places rather than one:

| layer | enforcement |
|---|---|
| generator | `tha_data::report::build` returns `DataError::NotAuthorized` unless the request says Developer Mode is on; `write_startup_report` re-reads `THA_DEVELOPER_MODE` from the engine's environment before doing anything |
| launcher | `DiagnosticsExport.export` calls `DeveloperMode.isEnabled` **before** it stats, opens or reads a report, and returns `Outcome.Refused` when the switch is off |
| UI | the whole developer section — switch, disclosure, export button — is composed inside `if (developerMode)` and disappears when it is off |

The switch is one preference (`TouchPreferences.DEVELOPER_MODE`), read fresh on every
request; there is no cached copy, so turning it off takes effect on the next call rather
than at the next launch. `DeveloperMode.setEnabled(false)` also clears the tap count and
hides the floating monitor, so nothing that needed the mode outlives it.

The engines learn the setting from `THA_DEVELOPER_MODE`, which `RustEngineActivity` sets
from the preference at the moment of launch. A stale activity cannot enable reports: it
re-reads the preference as it sets the variable.

## What the report contains

Top level: `schema` (`"tha-diagnostics"`), `schema_version` (1), `generated_at` (ISO-8601
UTC), `generated_at_unix`, `report_size_limit_bytes`, `truncated`, `truncation_reason`,
`detail_level`, `sections`, `privacy`.

| section | contents |
|---|---|
| `environment` | platform, app version, Android release and SDK, device model, ABIs, engine id and version; a field the caller does not know is `null` and is listed under `unverified` |
| `game` | title id and name, selected game, detected containers, import present, missing files, `validation` (`passed`/`failed`), and per-file name/role/size/problem |
| `archives` | per archive: file, format (`v75 (TH07.5)`, `THA1 v19`, …), status, entry totals, uncompressed bytes, entries validated and failed, the entry list (name, offset, stored size, size, compressed, read) with an `entries_omitted` count, and its problems |
| `parsers` | one row per parser — `archive-container`, `entry-transform+lzss`, `png`, `wav+smpl`/`thbgm`, `font` — each with `status` of `passed`, `failed` or `unverified`, how many were checked and how many failed |
| `errors` | every problem the scan found, with a stable code (`THA-IMPORT-001`, `THA-DATA-002`, …), a source and the reader's own message; `last_error.txt` appears here as `THA-ENGINE-001` |
| `engine` | the engine id and version, the tail of `engine.log`, and how many lines were left out |
| `music` | when present: file, track count, tracks with loop points, seconds, the track names, and `audio_decoded: false` (decoding is not what the report does) |

Everything a reader needs to tell the three outcomes apart is explicit: a check that ran
and passed is `"passed"`, one that ran and failed is `"failed"`, and one that could not run —
a game with no archive, a font this build does not parse — is `"unverified"` rather than
silently omitted. The font row is always `unverified` because no TrueType parser exists
yet; see `GAME_DATA_FORMATS.md`.

## Size

The cap is **2 MiB (2,097,152 bytes)** and it is enforced three times: the generator builds
the most detailed variant (`full` → `compact` → `minimal` → `errors-only`) that fits, the
probe records the size it wrote, and `DiagnosticsExport` re-checks the file before writing
a byte to the player's chosen destination.

When anything is dropped:

* `truncated` is `true` — including for a "full" report whose archive simply has more
  entries than the detail level lists, because that is still an omission;
* `truncation_reason` names what was cut and at which level;
* each shortened list carries its own count (`entries_omitted`, `problems_omitted`,
  `log_lines_omitted`), so a reader can reconstruct the totals.

A report that cannot be made to fit even at `errors-only` is an error
(`DataError::Unsupported`), never an oversized file. Tests cover below the cap, at the cap's
behaviour with a 24 KiB budget, and above it with 4,000 archive entries.

The format is plain UTF-8 JSON with two-space indentation: readable by a person, by
`jq`, and by any coding agent, with no proprietary container.

## Privacy

* No game content. Entry *names*, sizes and offsets only; payloads are never read into the
  document. A test plants a marker string in an entry's bytes and asserts it is absent.
* No absolute paths. The import root is reported as `<files>/games/<id>` — the conventional
  location — and messages from the readers have their paths replaced with `<files>` and
  `<import>`.
* No credentials or device identifiers: no serial numbers, advertising IDs, accounts,
  phone numbers or file system paths. The device model and Android version are included
  because a bug report without them is not actionable, and they identify a model, not the
  person holding it.
* The report is written to the app's private storage and leaves it only through a document
  picker the player completes. Nothing is uploaded, and there is no telemetry, analytics or
  background transmission. The manifest registers no provider for the diagnostics path.
* The `privacy` block states these claims in machine-readable form so a reader can check
  them, and the settings screen lists the same points before the picker opens.

## Using it

On a phone: **Settings → developer section** (seven taps on the version text to unlock) →
**Export diagnostic report**. The report describes the newest launch; if none has happened
since the mode was enabled, the switch reports that instead of exporting nothing.

On a desktop, against a pulled import tree:

```sh
cargo run -p tha-data --bin tha-data-probe -- \
    --json /tmp/report.json --developer-mode <filesDir>/games th20
```

Without `--developer-mode` the probe refuses and writes nothing — the same gate, in a tool
an agent can drive.

## Tests

| what | where |
|---|---|
| schema, gate, truncation, timestamps, escaping, privacy, budget at/below/above | `crates/tha-data/src/report.rs` (Rust, 14 tests) |
| the document a real run produces, end to end | `scripts/test_diagnostics_report.py` (17 checks: schema and sections, archive entries and offsets, parser statuses, TH07.5 loop metadata, gate refusal, malformed archive, empty tree, 4,000-entry truncation, no content or path leaks) |
| the launcher's half, by reading its source | `LauncherContractTest` in the same suite: gate before read, switch re-read, controls only inside the developer branch, immediate disable, no network use, no provider for the report |

Not covered here, because this environment has no JDK or device: that the Kotlin compiles
beyond `scripts/kotlin_compilation_check.py`, that the picker writes where the player
pointed, and that the settings screen renders as intended. Those are stated as unverified
in the pull request as well.
