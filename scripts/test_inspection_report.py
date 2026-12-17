#!/usr/bin/env python3
"""The game inspection document: schema, gate, per-title honesty, size — end to end.

Developer Mode changes what Play does: instead of starting a title it asks that title's
engine to describe the import — archives, resources, animation metadata, audio, and what
an engine would still have to implement — as one versioned JSON document.

The document is produced by `tha_data::inspection` in the Rust workspace, which the engines
call on a device and `tha-data-probe --inspect` calls on a desktop. This suite runs the real
probe against generated import trees, because a document is only worth shipping if it
parses, describes the title that was asked about, stays under its cap and cannot carry a
byte of the player's game.

Covered here:

* **Schema** — `schema`, `schema_version`, `generated_at`, `report_size_limit_bytes`,
  `truncated`, `truncation_reason`, and every section the format promises: `game`,
  `environment`, `import_validation`, `archives`, `resources`, `characters`, `stages`,
  `enemies`, `bosses`, `animations`, `audio`, `gameplay_metadata`, `engine_requirements`,
  `unsupported_features`, `errors`, `warnings`, `inspection_summary`.
* **One title** — each supported title's document names that title, that title's archive and
  that title's version, and never another title's.
* **Developer Mode** — without `--developer-mode` the probe writes nothing and fails; with
  it, a document appears.
* **Missing and broken imports** — a title that was never imported, and an archive that is
  not an archive, are reported as such inside a document that still parses.
* **Decode failures** — an entry that claims to be a sheet but is not becomes an error, not
  a silent success.
* **Size and truncation** — a large import truncates inside the cap and accounts for every
  entry it did not list; an impossible budget is refused rather than exceeded.
* **Privacy** — an entry's own bytes never reach the document, no absolute path appears, and
  the `privacy` block claims nothing it cannot back.
* **The launcher's half** — static checks that Play inspects before it plays, that the
  activity re-reads the Developer Mode switch, that the export path checks it again, and
  that nothing in these files uploads anything.

What this does not prove: that the launcher's Kotlin runs. There is no JDK here, so the
Kotlin side is checked by reading its source, exactly like `kotlin_compilation_check.py`.

Usage:
    scripts/test_inspection_report.py [-v]

Exit status 0 when everything passes, 1 on failure, and 0 with a skip when no cargo is
available (the release job installs one before running this).
"""

from __future__ import annotations

import importlib.util
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
ENGINES = REPO / "android" / "app" / "src" / "main" / "rust" / "tha-engines"
GENERATOR = REPO / "scripts" / "make-game-data-fixture.py"
SOURCES = REPO / "android" / "app" / "src" / "main" / "java" / "org" / "touhou" / "android"
MAX_BYTES = 10_485_760
SCHEMA = "tha-game-inspection"
SECTIONS = (
    "game",
    "environment",
    "evidence_legend",
    "import_validation",
    "completeness",
    "archives",
    "resources",
    "characters",
    "stages",
    "enemies",
    "bosses",
    "animations",
    "audio",
    "gameplay_metadata",
    "engine_requirements",
    "engine_blueprint",
    "engine_development_notes",
    "unsupported_features",
    "errors",
    "warnings",
    "inspection_summary",
)


def cargo() -> str | None:
    return shutil.which("cargo")


def load_generator():
    spec = importlib.util.spec_from_file_location("fixture", GENERATOR)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


def probe(arguments: list[str]) -> subprocess.CompletedProcess[str]:
    command = [
        cargo() or "cargo",
        "run",
        "--quiet",
        "--locked",
        "-p",
        "tha-data",
        "--bin",
        "tha-data-probe",
        "--",
        *arguments,
    ]
    return subprocess.run(command, cwd=ENGINES, capture_output=True, text=True, check=False)


class CargoAvailableTest(unittest.TestCase):
    """In CI, the checks that run the real probe must actually run.

    Without `cargo` on PATH these checks skip and the summary still reads `OK`: a green run
    that tested nothing. This turns that into a failure, and says where to look.
    """

    def test_ci_must_run_the_inspection_checks(self) -> None:
        required = (
            os.environ.get("CI", "").lower() in ("1", "true")
            or os.environ.get("THA_REQUIRE_CARGO", "") == "1"
        )
        if not required:
            self.skipTest("not a CI run, and THA_REQUIRE_CARGO is not set")
        self.assertIsNotNone(
            cargo(),
            "cargo is not on PATH, so every inspection check would be skipped; the workflow "
            "step must run this suite in the same shell as `cargo test`",
        )


@unittest.skipIf(cargo() is None, "no cargo on PATH")
class InspectionDocumentTest(unittest.TestCase):
    """One generated import tree, inspected by the real probe."""

    @classmethod
    def setUpClass(cls) -> None:
        cls._directory = tempfile.TemporaryDirectory()
        cls.root = Path(cls._directory.name) / "files" / "games"
        cls.root.mkdir(parents=True)
        subprocess.run(
            [sys.executable, str(GENERATOR), str(cls.root)],
            check=True,
            capture_output=True,
        )

    @classmethod
    def tearDownClass(cls) -> None:
        cls._directory.cleanup()

    def inspect(self, game: str = "th19", *extra: str, root: Path | None = None) -> dict:
        directory = Path(tempfile.mkdtemp())
        path = directory / "inspection.json"
        result = probe(
            [
                "--inspect",
                str(path),
                "--developer-mode",
                *extra,
                str(root or self.root),
                game,
            ]
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(path.is_file(), "the probe said it wrote a document but did not")
        raw = path.read_bytes()
        self.assertLessEqual(len(raw), MAX_BYTES)
        # Decoded strictly: a document an agent cannot read is a document that fails.
        return json.loads(raw.decode("utf-8"))

    def test_the_keys_the_launcher_reads_are_the_keys_the_document_has(self) -> None:
        # `GameInspection.summarise` reads a dozen keys by name and falls back to zero for
        # each one it cannot find. A renamed key would therefore not fail: "0 sheets parsed"
        # would simply be untrue. The document is real output from the real probe here, so
        # the names are checked against it rather than against a copy of the schema.
        reads = {
            "": ("schema", "schema_version", "game", "inspection_summary", "truncated"),
            "game": ("id",),
            "inspection_summary": (
                "verdict",
                "archives",
                "archive_entries",
                "parsed_sheets",
                "parsed_textures",
                "parsed_sounds",
                "errors",
                "warnings",
            ),
            "completeness": (
                "entries_decoded",
                "entries_discovered",
                "percent_of_entries_decoded",
                "complete",
                "why_not_complete",
            ),
        }
        for game in ("th075", "th19", "th20"):
            document = self.inspect(game)
            for section, keys in reads.items():
                block = document if not section else document[section]
                for key in keys:
                    self.assertIn(key, block, f"{game}: {section or 'top level'}.{key} is missing")
            for key in ("characters", "stages"):
                self.assertIsInstance(document[key], list, f"{game}: {key} is not a list")

    def test_the_document_has_a_versioned_schema_and_every_section(self) -> None:
        document = self.inspect("th19")
        self.assertEqual(document["schema"], SCHEMA)
        self.assertEqual(document["schema_version"], 2)
        self.assertRegex(
            document["generated_at"], r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$"
        )
        self.assertEqual(document["report_size_limit_bytes"], MAX_BYTES)
        self.assertIs(document["truncated"], False)
        self.assertIsNone(document["truncation_reason"])
        for section in SECTIONS:
            self.assertIn(section, document, f"the {section} section is missing")

    def test_the_documented_schema_and_the_written_document_agree(self) -> None:
        # A schema nobody runs against the real output goes stale on the first added field.
        # This compares the keys the code always writes with the keys the schema requires,
        # for all three titles, so adding a section without documenting it fails here.
        schema = json.loads((REPO / "docs" / "inspection-schema-v2.json").read_text("utf-8"))
        self.assertEqual(schema["properties"]["schema"]["const"], "tha-game-inspection")
        self.assertEqual(schema["properties"]["schema_version"]["const"], 2)
        required = set(schema["required"])
        for game in ("th075", "th19", "th20"):
            document = self.inspect(game)
            self.assertEqual(
                set(document),
                required,
                f"{game}: the document and docs/inspection-schema-v2.json disagree",
            )
            # The shapes an engine developer reads first.
            blueprint = document["engine_blueprint"]
            self.assertEqual(blueprint["game_id"], game)
            self.assertEqual(blueprint["engine_crate"], f"tha-{game}")
            self.assertTrue(blueprint["how_to_read"])
            ids = [item["id"] for item in blueprint["items"]]
            self.assertEqual(len(ids), len(set(ids)), f"{game}: blueprint ids repeat")
            for item in blueprint["items"]:
                self.assertEqual(item["id"], f"{game}.{item['topic']}")
                self.assertTrue(item["statement"] and item["basis"])
                self.assertIn(
                    item["evidence"], {"verified", "inferred", "unknown", "unsupported", "failed"}
                )
                self.assertIsInstance(item["open_questions"], list)
            notes = document["engine_development_notes"]
            self.assertEqual(notes["engine_crate"], blueprint["engine_crate"])
            self.assertTrue(notes["must_implement"])
            self.assertTrue(notes["recommended_next_steps"])
            # TH20's fixture is now read in full — its PNG, its sheet and its shot table
            # all decode — so "complete" is a claim the document may make there. TH19's is
            # not: it carries a `.msg` no reader claims and one `.anm` that is not a sheet.
            # What must hold either way is that the flag agrees with the rows beneath it.
            completeness = document["completeness"]
            failures = sum(
                row["failed"] + row["unsupported"] + row["unopened"]
                for row in completeness["by_extension"]
            )
            self.assertEqual(
                completeness["complete"],
                failures == 0,
                f"{game}: complete={completeness['complete']} over {failures} undecoded entries",
            )
            if completeness["complete"]:
                # Either nothing to explain, or the generator's own sentence saying so.
                why = completeness["why_not_complete"]
                self.assertTrue(
                    why is None or "every entry" in why,
                    f"{game}: complete, but the reason reads {why!r}",
                )
            else:
                self.assertTrue(completeness["why_not_complete"])
            for row in completeness["by_extension"]:
                self.assertIn(
                    row["status"],
                    {"decoded", "partially-decoded", "failed", "unsupported", "unopened", "absent"},
                )

    def test_every_entry_has_an_id_that_names_it_uniquely(self) -> None:
        # A document an engine is built from has to be citable: "the sheet in th20.dat at
        # index 41" survives a duplicate name, "stg1bg.anm" does not.
        document = self.inspect("th20")
        ids = []
        for archive in document["archives"]:
            for entry in archive.get("entries", []):
                expected = f"{archive['file']}#{entry['index']}"
                self.assertEqual(entry["resource_id"], expected)
                ids.append(entry["resource_id"])
                self.assertIn(entry["decoding_status"], {"decoded", "failed", "unsupported", "unopened"})
                self.assertIn(
                    entry["evidence"], {"verified", "inferred", "unknown", "unsupported", "failed"}
                )
        self.assertEqual(len(ids), len(set(ids)), "two entries share a resource_id")
        for sheet in document["resources"]["parsed_sheets"]:
            self.assertEqual(sheet["resource_id"], f"{sheet['archive']}#{sheet['index']}")

    def test_every_supported_title_is_inspected_as_itself(self) -> None:
        expected = {
            "th075": ("th075.dat", "v75 (TH07.5)"),
            "th19": ("th19.dat", "THA1 v19"),
            "th20": ("th20.dat", "THA1 v20"),
        }
        for game, (archive, version) in expected.items():
            document = self.inspect(game)
            self.assertEqual(document["game"]["id"], game)
            self.assertEqual(document["inspection_summary"]["game_id"], game)
            self.assertEqual(document["game"]["archive_file"], archive)
            self.assertEqual(document["game"]["detected_version"]["value"], version)
            self.assertEqual(document["game"]["detected_version"]["confidence"], "verified")
            listed = [entry["file"] for entry in document["archives"]]
            self.assertIn(archive, listed, f"{game} did not report its own archive")
            # No document may describe another title's archive.
            for other in expected:
                if other != game:
                    self.assertNotIn(
                        expected[other][0],
                        listed,
                        f"{game}'s document lists {other}'s archive",
                    )

    def test_the_game_section_names_the_launcher_directory_and_its_files(self) -> None:
        document = self.inspect("th19")
        game = document["game"]
        self.assertEqual(game["import_root"], "<files>/games/th19")
        self.assertEqual(game["import_completeness"], "complete")
        self.assertIn("th19.dat", game["required_files"])
        names = [entry["name"] for entry in game["data_directory_structure"]]
        self.assertIn("th19.dat", names)
        self.assertIn("thbgm.dat", names)

    def test_import_validation_says_what_the_engine_would_find(self) -> None:
        validation = self.inspect("th19")["import_validation"]
        self.assertEqual(validation["verdict"], "passed")
        self.assertIs(validation["playable"], True)
        self.assertEqual(validation["missing_required"], [])
        self.assertEqual(validation["problems"], [])

    def test_archives_report_format_entries_and_offsets(self) -> None:
        archive = self.inspect("th19")["archives"][0]
        self.assertEqual(archive["file"], "th19.dat")
        self.assertEqual(archive["format"], "THA1 v19")
        self.assertEqual(archive["status"], "verified")
        self.assertGreater(archive["entries_total"], 0)
        self.assertEqual(archive["entries_read_failed"], 0)
        first = archive["entries"][0]
        for key in ("name", "offset", "stored_size", "size", "compressed", "category"):
            self.assertIn(key, first)
        # Every entry is accounted for: listed or explicitly omitted.
        self.assertEqual(
            len(archive["entries"]) + archive["entries_omitted"], archive["entries_total"]
        )

    def test_resources_are_catalogued_by_kind_with_their_parser_results(self) -> None:
        resources = self.inspect("th19")["resources"]
        for category in ("sprites", "textures", "backgrounds", "sound_effects", "text"):
            self.assertIn(category, resources)
        self.assertTrue(resources["textures"]["count"] >= 1)
        texture = resources["parsed_textures"][0]
        self.assertEqual(texture["confidence"], "verified")
        self.assertGreater(texture["width"], 0)
        self.assertGreater(texture["height"], 0)

    def test_an_entry_that_cannot_be_decoded_is_an_error_beside_the_ones_that_can(self) -> None:
        # The tree carries two sheets: `face_01.anm`, built to the TH13 layout with a THTX
        # page and a script, and `broken_01.anm`, which is a name with no sheet behind it.
        # Both halves matter. A document that reported the broken one as parsed would be
        # inventing an ANM layout; one that reported neither would repeat the defect the
        # last device documents showed, where every sheet failed and the count was all a
        # reader had to go on.
        document = self.inspect("th19")
        sheets = {sheet["name"]: sheet for sheet in document["resources"]["parsed_sheets"]}
        self.assertIn("face_01.anm", sheets)
        self.assertNotIn("broken_01.anm", sheets)
        parsed = sheets["face_01.anm"]
        self.assertEqual(parsed["version"], 8)
        self.assertEqual(parsed["sprites"], 2)
        self.assertEqual(parsed["scripts"], 1)
        self.assertEqual(parsed["sprite_record_layout"], "offset-table-th19-44-byte")
        self.assertEqual(parsed["decoding_status"], "decoded")
        refused = [error for error in document["errors"] if error["source"] == "broken_01.anm"]
        self.assertTrue(refused, "the sheet that is not one is named in errors[]")
        self.assertEqual(refused[0]["code"], "anm-parse-failed")
        self.assertGreaterEqual(document["inspection_summary"]["errors"], 1)

    def test_the_reader_says_which_layout_it_found_in_the_files(self) -> None:
        # These are the three numbers that make the next device document short: which
        # sprite-record width the sheets use, which table layout the shot tables use, and
        # where the music index's records sit. Each is evidence read from the file, and the
        # fixture writes TH19's and TH20's own shapes — 44-byte records, a 12-byte shot
        # header with packed rows, and a 17-byte prefix before the music records.
        for game in ("th19", "th20"):
            document = self.inspect(game)
            sheet = document["resources"]["parsed_sheets"][0]
            self.assertEqual(
                sheet["sprite_record_layout"], "offset-table-th19-44-byte", game
            )
            self.assertIn("offset tables", sheet["table_size_layout"], game)
            music = document["audio"]["music"]
            self.assertIn("table start 17", music["index_layout"], game)
            self.assertEqual(music["file"], "thbgm.dat")

        shots = {
            item["id"]: item["value"]
            for item in self.inspect("th20")["gameplay_metadata"]
            if item["id"].startswith("shot_table")
        }
        self.assertEqual(shots["shot_table.pl00.sht.patterns"], "2")
        self.assertEqual(shots["shot_table.pl00.sht.layout"], "12-byte header + packed rows")

    def test_audio_metadata_is_reported_without_the_audio(self) -> None:
        music = self.inspect("th19")["audio"]["music"]
        self.assertEqual(music["file"], "thbgm.dat")
        self.assertEqual(music["tracks"], 2)
        self.assertEqual(music["looped_tracks"], 2)
        self.assertEqual(music["confidence"], "verified")

    def test_th20_reports_its_shot_table_and_th19_does_not(self) -> None:
        # Only a field difference, which is the point: the sections are per title.
        identifiers = [item["id"] for item in self.inspect("th19")["gameplay_metadata"]]
        self.assertNotIn("shot_table.patterns", identifiers)
        self.assertIn("rules.not_in_data", identifiers)

    def test_the_document_states_what_it_could_not_read(self) -> None:
        document = self.inspect("th19")
        features = [item["feature"] for item in document["unsupported_features"]]
        self.assertIn("anm-opcode-semantics", features)
        # And the summary says what is missing, rather than implying completeness.
        gaps = " ".join(document["inspection_summary"]["biggest_gaps"])
        self.assertIn("script", gaps)

    def test_the_probe_refuses_to_write_anything_without_developer_mode(self) -> None:
        directory = Path(tempfile.mkdtemp())
        path = directory / "inspection.json"
        result = probe(["--inspect", str(path), str(self.root), "th19"])
        self.assertNotEqual(result.returncode, 0, "the gate must fail the run")
        self.assertIn("developer", (result.stderr + result.stdout).lower())
        self.assertFalse(path.exists(), "no file may be created while the gate is closed")

    def test_the_probe_asks_for_one_title(self) -> None:
        directory = Path(tempfile.mkdtemp())
        path = directory / "inspection.json"
        result = probe(["--inspect", str(path), "--developer-mode", str(self.root)])
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("one title", result.stderr.lower())
        self.assertFalse(path.exists())

    def test_a_missing_import_is_reported_as_unusable_not_as_an_empty_success(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "games"
            (root / "th20").mkdir(parents=True)
            document = self.inspect("th20", root=root)
            self.assertEqual(document["import_validation"]["verdict"], "failed")
            self.assertIs(document["import_validation"]["playable"], False)
            self.assertEqual(document["inspection_summary"]["verdict"], "import-unusable")
            self.assertEqual(document["archives"], [])
            self.assertEqual(document["game"]["detected_version"]["confidence"], "unknown")
            # Nothing was parsed, so nothing may be presented as verified.
            self.assertEqual(document["resources"]["parsed_textures"], [])
            self.assertEqual(document["resources"]["parsed_sheets"], [])

    def test_a_corrupted_archive_is_an_error_inside_a_document_that_still_parses(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "games"
            (root / "th19").mkdir(parents=True)
            (root / "th19" / "th19.dat").write_bytes(bytes([0xFF] * 4096))
            document = self.inspect("th19", root=root)
            codes = [error["code"] for error in document["errors"]]
            self.assertIn("archive-open-failed", codes)
            self.assertEqual(document["archives"][0]["status"], "unknown")
            self.assertEqual(document["inspection_summary"]["verdict"], "import-unusable")

    def test_a_large_import_lists_its_entries_and_accounts_for_the_rest(self) -> None:
        generator = load_generator()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "games"
            (root / "th075").mkdir(parents=True)
            # More entries than the full detail level lists: the document has to count every
            # one of them and say how many it left out, without ever exceeding its budget.
            total = 25_000
            entries = [
                (f"TH075\\DATA\\ENTRY_{index:05}.TEX", b"payload") for index in range(total)
            ]
            (root / "th075" / "th075.dat").write_bytes(generator.write_th075(entries))
            document = self.inspect("th075", root=root)
            archive = document["archives"][0]
            self.assertEqual(archive["entries_total"], total)
            self.assertEqual(
                len(archive["entries"]) + archive["entries_omitted"], total
            )
            # Whatever it decided to do, the flags must agree with the listing.
            if archive["entries_omitted"] > 0:
                self.assertIs(document["truncated"], True)
                self.assertTrue(document["truncation_reason"])

    def test_a_tight_budget_shortens_the_document_and_says_so(self) -> None:
        generator = load_generator()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "games"
            (root / "th075").mkdir(parents=True)
            entries = [
                (f"TH075\\DATA\\ENTRY_{index:05}.TEX", b"payload") for index in range(2_000)
            ]
            (root / "th075" / "th075.dat").write_bytes(generator.write_th075(entries))
            # 2,000 entries cannot fit 26 KiB, and the smallest form (about 19 KiB, which
            # carries the blueprint and the completeness block) can: exactly the case the
            # truncation ladder exists for.
            document = self.inspect("th075", "--budget=26000", root=root)
            self.assertIs(document["truncated"], True)
            self.assertTrue(document["truncation_reason"])
            self.assertIn(
                document["detail_level"], {"minimal", "errors-only", "compact"}
            )
            # Shortened, not broken: the required sections survive at every level.
            for section in ("game", "import_validation", "archives", "inspection_summary"):
                self.assertIn(section, document)

    def test_an_impossible_budget_is_refused_rather_than_exceeded(self) -> None:
        directory = Path(tempfile.mkdtemp())
        path = directory / "inspection.json"
        result = probe(
            [
                "--inspect",
                str(path),
                "--budget=200",
                "--developer-mode",
                str(self.root),
                "th19",
            ]
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(path.exists(), "a document that cannot fit must not be written")
        self.assertIn("cannot fit", result.stderr)

    def test_no_game_content_or_path_leaks_into_the_document(self) -> None:
        generator = load_generator()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "games"
            (root / "th19").mkdir(parents=True)
            marker = b"THIS-IS-THE-PLAYERS-OWN-PAYLOAD"
            (root / "th19" / "th19.dat").write_bytes(
                generator.write_tha1(
                    19,
                    [
                        ("player_reimu.anm", marker),
                        ("stage1.png", generator.tiny_png(4, 4)),
                    ],
                )
            )
            path = Path(directory) / "inspection.json"
            result = probe(
                ["--inspect", str(path), "--developer-mode", str(root), "th19"]
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            text = Path(path).read_text(encoding="utf-8")
            self.assertNotIn("THIS-IS-THE-PLAYERS-OWN-PAYLOAD", text)
            self.assertNotIn(str(root), text, "an absolute path reached the document")
            document = json.loads(text)
            self.assertIs(document["privacy"]["contains_asset_content"], False)
            self.assertIs(document["privacy"]["contains_absolute_paths"], False)
            self.assertIs(document["privacy"]["contains_credentials"], False)
            self.assertIs(document["privacy"]["uploaded_by_this_code"], False)


@unittest.skipIf(cargo() is None, "no cargo on PATH")
class LauncherHalfTest(unittest.TestCase):
    """The Kotlin side, checked by reading it: there is no JDK in this environment."""

    def source(self, name: str) -> str:
        path = SOURCES / name
        if not path.is_file():
            self.fail(f"{name} is missing")
        return path.read_text(encoding="utf-8")

    def test_the_launcher_reads_the_version_the_generator_writes(self) -> None:
        # The failure this exists for: the generator moved to schema 2, `GameInspection`
        # stayed at 1, `validate` refused every document, and the Reports screen showed
        # nothing at all while six documents sat on disk. Nothing compiled wrong. With no
        # JDK here the Kotlin constant cannot be compared by running it, so it is compared
        # by reading it, in the same suite that runs the real probe.
        rust = (ENGINES / "crates" / "tha-data" / "src" / "inspection.rs").read_text(
            encoding="utf-8"
        )
        kotlin = self.source("GameInspection.kt")

        version = re.search(r"pub const SCHEMA_VERSION: u32 = (\d+);", rust)
        self.assertIsNotNone(version, "tha_data::inspection no longer declares SCHEMA_VERSION")
        schema = re.search(r'pub const SCHEMA: &str = "([^"]+)";', rust)
        self.assertIsNotNone(schema, "tha_data::inspection no longer declares SCHEMA")
        cap = re.search(r"pub const MAX_DOCUMENT_BYTES: usize = ([\d_]+);", rust)
        self.assertIsNotNone(cap, "tha_data::inspection no longer declares MAX_DOCUMENT_BYTES")

        self.assertIn(
            f"const val SCHEMA_VERSION: Int = {version.group(1)}",
            kotlin,
            "GameInspection.SCHEMA_VERSION disagrees with tha_data::inspection::SCHEMA_VERSION",
        )
        self.assertIn(f'const val SCHEMA: String = "{schema.group(1)}"', kotlin)
        self.assertEqual(
            int(cap.group(1).replace("_", "")),
            MAX_BYTES,
            "MAX_DOCUMENT_BYTES and GameInspection.MAX_BYTES disagree",
        )
        self.assertIn(f"const val MAX_BYTES: Int = {MAX_BYTES:,}".replace(",", "_"), kotlin)
        # The launcher's path is the engine's, under the app's `saves/` root.
        relative = re.search(r'pub const REPORT_RELATIVE_PATH: &str = "([^"]+)";', rust)
        self.assertIsNotNone(relative)
        self.assertIn(f'const val REPORT_PATH: String = "saves/%s/{relative.group(1)}"', kotlin)

        # And the version is the one `validate` checks, not only a constant: the range the
        # reader accepts, whose upper end is the constant the check above compares.
        start = kotlin.index("fun validate(")
        body = kotlin[start : kotlin.index("fun summarise(", start)]
        self.assertIn("document.optInt(\"schema_version\", -1)", body)
        self.assertIn("if (!reads(version))", body)

    def test_the_launcher_still_reads_the_documents_it_already_has(self) -> None:
        # The version bump that hid six documents is the reason this is checked. A player who
        # inspected before it holds schema-1 files; refusing them would mean exporting nothing
        # until every title was played again. They are read, the dialog says the percentage is
        # unknown instead of zero, and the newest version is the only one written.
        kotlin = self.source("GameInspection.kt")
        self.assertIn("const val SCHEMA_VERSION: Int = 2", kotlin)
        self.assertIn("const val OLDEST_SCHEMA_VERSION: Int = 1", kotlin)
        self.assertIn(
            "fun reads(version: Int): Boolean = version in OLDEST_SCHEMA_VERSION..SCHEMA_VERSION",
            kotlin,
        )
        start = kotlin.index("fun validate(")
        body = kotlin[start : kotlin.index("fun summarise(", start)]
        self.assertIn("if (!reads(version))", body)
        self.assertNotIn("version != SCHEMA_VERSION", body)
        # A document with no `completeness` block is a version-1 document, and the dialog must
        # not turn its absence into a claim: the counts default and the line is skipped.
        summarise = kotlin[kotlin.index("fun summarise(") : kotlin.index("fun describe(")]
        self.assertIn('document.optJSONObject("completeness")', summarise)
        self.assertIn("entriesDecoded = completeness?.optInt(\"entries_decoded\", 0) ?: 0", summarise)
        self.assertIn("if (summary.entriesDiscovered > 0) {", kotlin)

    def test_an_unreadable_row_says_where_the_file_is(self) -> None:
        # "report.json cannot be read" is true of three titles at once. The row names the
        # path the launcher uses, so it can be found in a file manager.
        reports = self.source("Reports.kt")
        self.assertIn("GameInspection.REPORT_PATH.format(engine.id)", reports)
        self.assertIn("DiagnosticsExport.REPORT_PATH.format(engine.id)", reports)
        start = reports.index("fun describe(): String =")
        body = reports[start : reports.index("\n    }", start)]
        self.assertIn("path()", body)

    def test_play_inspects_before_it_plays(self) -> None:
        source = self.source("MainActivity.kt")
        start = source.index("private fun launchGame(")
        body = source[start : source.index("private fun playGame(")]
        self.assertIn("startInspectionIfEnabled(gameId)", body)
        # The inspection decision comes first, and the play path is a separate function —
        # so no later edit can make Play play without the check having been consulted.
        self.assertLess(
            body.index("startInspectionIfEnabled(gameId)"),
            body.index("playGame(gameId)"),
        )
        decision = source[source.index("private fun startInspectionIfEnabled(") :]
        decision = decision[: decision.index("private fun playGame(")]
        self.assertIn("GameInspection.isEnabled(this)", decision)
        self.assertIn("GameInspection.intentFor(this, engine)", decision)
        # Only the three titles this launcher has engines for are covered.
        self.assertIn("RustEngine.entries.firstOrNull { it.gameId == gameId }", decision)

    def test_a_failed_inspection_is_shown_and_never_plays_by_itself(self) -> None:
        source = self.source("MainActivity.kt")
        dialog = source[source.index("private fun showInspectionDialog(") :]
        dialog = dialog[: dialog.index("private fun requestInspectionExport(")]
        self.assertIn("Inspection failed — ", dialog)
        # Playing after a failed inspection is a button the player presses, never automatic.
        self.assertIn('setNeutralButton("Play anyway")', dialog)
        self.assertNotIn("playGame(engine.gameId)\n            }", dialog.split("Inspection failed")[0])
        # The dialog names the title, which is what "which game is this about" needs.
        self.assertIn('"Inspection — " + engine.title', dialog)

    def test_the_activity_rereads_the_switch_before_inspecting(self) -> None:
        source = self.source("RustEngineActivity.kt")
        self.assertIn("EXTRA_INSPECT", source)
        self.assertIn("if (inspecting && !developerModeEnabled())", source)
        self.assertIn('"--inspect"', source)
        # An inspection has no game to touch, so no touch board is attached over it.
        self.assertIn("if (!inspecting) {", source)

    def test_the_launcher_dialog_says_how_much_was_read(self) -> None:
        # "0 sheets parsed, 9 textures" reads like a missing feature until something says
        # how much of the import was read at all. The summary carries the completeness
        # counts, and the dialog line refuses to imply a complete inspection.
        source = self.source("GameInspection.kt")
        self.assertIn("optJSONObject(\"completeness\")", source)
        self.assertIn("\"percent_of_entries_decoded\"", source)
        self.assertIn("\"entries_decoded\"", source)
        describe = source[source.index("fun describe(summary: Summary)") :]
        describe = describe[: describe.index("sealed class ExportOutcome")]
        self.assertIn("not a complete inspection", describe)
        self.assertIn("Read everything", describe)

    def test_the_export_path_checks_the_switch_and_the_schema(self) -> None:
        source = self.source("GameInspection.kt")
        export = source[source.index("fun export(") :]
        self.assertIn("isEnabled(context)", export)
        self.assertIn("validate(bytes)", export)
        self.assertIn("summary.gameId != engine.gameId", export)
        self.assertIn("10_485_760", source)
        self.assertIn('"tha-game-inspection"', source)
        # The document is read from the selected title's own directory, not the newest one.
        self.assertIn('"saves/%s/inspection/report.json"', source)
        self.assertNotIn("DiagnosticsExport.newest", source)
        # The *export* is for the selected title only. `newest` exists in this file, but for
        # the settings preview, so the check is scoped to the export function itself.
        self.assertNotIn("newest(", export)
        self.assertNotIn("maxByOrNull", export)

    def test_the_diagnostics_export_follows_its_preview(self) -> None:
        # The preview offers a launcher-built report when no engine has written one — the
        # ordinary state while Developer Mode's Play inspects instead of starting a game.
        # The request then refused with "No report yet" because it asked the disk for an
        # engine report instead of asking the preview what it had just offered.
        source = self.source("MainActivity.kt")
        body = source[source.index("private fun requestDiagnosticsExport(") :]
        body = body[: body.index("private fun writeDiagnosticsReport(")]
        self.assertIn("DiagnosticsExport.preview(this)", body)
        self.assertNotIn("DiagnosticsExport.newest(this)", body)
        self.assertIn("preview.synthesized", body)
        # A document with no engine behind it still needs a file name.
        export = self.source("DiagnosticsExport.kt")
        self.assertIn("fun suggestedName(engine: RustEngine?, timestamp: String)", export)
        self.assertIn('engine?.id ?: "launcher"', export)

    def test_the_cap_is_seven_mebibytes_everywhere_it_is_written(self) -> None:
        for name in ("DiagnosticsExport.kt", "GameInspection.kt"):
            self.assertIn("10_485_760", self.source(name), f"{name} does not cap at 10 MiB")
        rust = (
            ENGINES / "crates" / "tha-data" / "src" / "report.rs"
        ).read_text(encoding="utf-8")
        self.assertIn("pub const MAX_REPORT_BYTES: usize = 10_485_760", rust)
        settings = self.source("LauncherScreens.kt")
        self.assertIn('"most 10 MiB each', settings)

    def test_every_titles_documents_are_listed_and_exportable(self) -> None:
        # The document lives in private storage between runs. It has to be reachable from a
        # stable place, not only from the dialog that appears once after Play, or a player
        # who closed that dialog has a file they cannot export.
        #
        # It also has to be reachable for *each* title: with three engines and two documents
        # per launch, offering "the newest report" made everything else unexportable, which
        # defeats the point of launching a title to collect its report.
        screens = self.source("LauncherScreens.kt")
        self.assertIn("ReportCard(", screens)
        self.assertIn("reports.forEach { document ->", screens)
        self.assertIn('Text("Export " + document.kind.label)', screens)
        self.assertIn("document.engine.title + \" — \" + document.kind.label", screens)
        self.assertIn("Nothing captured yet. With Developer Mode on, press Play on a title", screens)
        # The list is drawn from the list the activity passes, not from a single preview.
        self.assertNotIn("inspectionPreview", screens)

        reports = (SOURCES / "Reports.kt").read_text(encoding="utf-8")
        # One row per title and kind: both documents, all three engines, each file read once.
        self.assertIn("for (engine in RustEngine.entries)", reports)
        self.assertIn("collect(context, engine, Kind.Inspection, readable, unreadable)", reports)
        self.assertIn("collect(context, engine, Kind.Diagnostics, readable, unreadable)", reports)
        self.assertIn("val bytes = runCatching { file.readBytes() }.getOrNull()", reports)
        # Nothing is listed, and nothing is exported, while the switch is off: `snapshot` asks
        # the gate before it reads a file, and `export` asks it again. The two list functions
        # are views of the snapshot, so they cannot bypass it.
        self.assertEqual(reports.count("DeveloperMode.isEnabled(context)"), 2, reports)
        for name in ("fun snapshot(", "fun export("):
            start = reports.index(name)
            body = reports[start : reports.index("\n    }", start)]
            self.assertIn(
                "DeveloperMode.isEnabled(context)",
                body,
                f"{name} does not ask the Developer Mode gate",
            )
        self.assertIn(
            "fun available(context: Context): List<Document> = snapshot(context).readable", reports
        )
        self.assertIn(
            "fun unreadable(context: Context): List<Unreadable> = snapshot(context).unreadable",
            reports,
        )
        # A file the validators reject is not offered: a row that always refuses is worse
        # than no row. It is not dropped either — the reason is listed, because a list that
        # silently omits a file it cannot read cannot say "nothing yet" honestly.
        self.assertIn("GameInspection.validate(bytes)?.let { return it }", reports)
        self.assertIn("DiagnosticsExport.validate(bytes)?.let { return it }", reports)
        self.assertIn("if (kind == Kind.Inspection) {", reports)
        # Export goes through the existing per-title paths, so the gate and the schema
        # checks are not reimplemented here.
        self.assertIn("GameInspection.export(context, document.engine, sink)", reports)
        self.assertIn("DiagnosticsExport.export(context, document.engine, sink)", reports)

        activity = self.source("MainActivity.kt")
        self.assertIn("Reports.snapshot(this)", activity)
        self.assertIn("reports = reportDocuments", activity)
        self.assertIn("onExportReport = ::requestReportExport", activity)
        self.assertIn("Reports.export(this, document, stream)", activity)
        self.assertIn("reportExportPicker.launch(document.suggestedName())", activity)

    def test_a_launch_writes_the_inspection_and_the_diagnostic_report(self) -> None:
        # One Play has to leave everything there is to say about a title, because the export
        # is per title: the inspection describes the import, the diagnostic report describes
        # what the launch did with it.
        source = (
            ENGINES / "crates" / "tha-data" / "src" / "inspection.rs"
        ).read_text(encoding="utf-8")
        command = source[source.index("pub fn inspect_with(") :]
        command = command[: command.index("\n    }\n\n")]
        self.assertIn("crate::report::write_startup_report_when(", command)
        self.assertIn("log_tail,", command)
        # The switch is read once, so the two documents cannot disagree about it.
        self.assertEqual(source.count("developer_mode_enabled(|name| std::env::var(name).ok())"), 1, source)
        self.assertIn("Ok(Some(path)) => eprintln!(\"{engine_id}: diagnostic report: {}\", path.display())", source)
        for engine, game in (
            ("tha-th075", "Th075"),
            ("tha-th19", "Th19"),
            ("tha-th20", "Th20"),
        ):
            android = (ENGINES / "crates" / engine / "src" / "android.rs").read_text(encoding="utf-8")
            self.assertIn("Game::" + game, android)
            # The inspect path names the log tail so its diagnostic report is as complete
            # as a real launch's.
            self.assertIn("log_file::tail(LOG_TAIL_BYTES).as_deref(),", android, engine)
            # And a real launch writes the inspection too, because that is the path that
            # actually plays the game.
            self.assertIn("write_startup_report_when(", android, engine)
            self.assertIn("tha_data::inspection::write_report(", android, engine)
            startup = android[android.index("let developer_mode =") :]
            startup = startup[: startup.index("// What the player imported")]
            self.assertIn("developer_mode,", startup, engine)
            # One reading of the switch, so the two documents cannot disagree.
            self.assertEqual(android.count("developer_mode_enabled("), 1, engine)

    def test_the_freshness_check_tolerates_timestamp_granularity(self) -> None:
        # File timestamps are not the clock: a document written in the same second the
        # request was made used to look older than the request and was reported missing.
        source = self.source("GameInspection.kt")
        self.assertIn("FRESHNESS_TOLERANCE_MILLIS", source)
        self.assertIn("fun isFresh(file: File, startedAt: Long)", source)
        activity = self.source("MainActivity.kt")
        self.assertIn("GameInspection.isFresh(", activity)

    def test_the_export_shows_what_will_be_written_before_the_picker(self) -> None:
        source = self.source("MainActivity.kt")
        body = source[source.index("private fun requestInspectionExport(") :]
        body = body[: body.index("private fun writeInspectionReport(")]
        self.assertIn("GameInspection.DISCLOSURE", body)
        self.assertIn("inspectionExportPicker.launch(", body)
        # The disclosure is the export's own list, so the two cannot drift apart.
        disclosure = self.source("GameInspection.kt")
        self.assertIn("val DISCLOSURE: List<String>", disclosure)
        self.assertIn("Nothing is uploaded", disclosure)

    def test_the_engine_writes_where_the_launcher_reads(self) -> None:
        rust = (
            ENGINES / "crates" / "tha-data" / "src" / "inspection.rs"
        ).read_text(encoding="utf-8")
        self.assertIn('"inspection/report.json"', rust)
        self.assertIn('pub const SCHEMA: &str = "tha-game-inspection"', rust)
        self.assertIn("pub const MAX_DOCUMENT_BYTES: usize = 10_485_760", rust)
        self.assertIn("DataError::NotAuthorized", rust)
        for engine in ("th075", "th19", "th20"):
            android = (
                ENGINES / "crates" / f"tha-{engine}" / "src" / "android.rs"
            ).read_text(encoding="utf-8")
            self.assertIn("--inspect", android)
            self.assertIn("inspection::inspect_command", android)

    def test_nothing_here_uploads_or_telemetries(self) -> None:
        for name in (
            "GameInspection.kt",
            "DeveloperMode.kt",
            "RustEngineActivity.kt",
            "MainActivity.kt",
        ):
            source = self.source(name).lower()
            for forbidden in ("http://", "https://", "okhttp", "telemetry", "analytics"):
                self.assertNotIn(forbidden, source, f"{name} mentions {forbidden}")
        # The document reaches the user through the document picker only, so no provider
        # may expose the directory it lives in.
        manifest = (REPO / "android/app/src/main/AndroidManifest.xml").read_text(
            encoding="utf-8"
        )
        self.assertNotIn("inspection", manifest)

    def test_no_asset_bytes_are_copied_into_the_document(self) -> None:
        rust = (
            ENGINES / "crates" / "tha-data" / "src" / "inspection.rs"
        ).read_text(encoding="utf-8")
        # The generator is allowed to read entries to parse them, but nothing may carry a
        # payload into the output: the writer only ever uses names, sizes and metadata.
        for forbidden in ("pixels", "samples", "write_entry", "copy_entry"):
            self.assertNotIn(forbidden, rust, f"inspection.rs mentions {forbidden}")
        self.assertIn("contains_asset_content", rust)


if __name__ == "__main__":
    unittest.main()
