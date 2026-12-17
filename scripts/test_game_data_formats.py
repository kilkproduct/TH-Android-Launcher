#!/usr/bin/env python3
"""Check the archive readers against archives they did not write.

`cargo test -p tha-data` exercises the Rust readers with fixtures written *in Rust*, so a
mistaken interpretation shared by reader and fixture would agree with itself and pass. This
script closes that gap: it has `scripts/make-game-data-fixture.py`, an independent Python
implementation of the same formats, write a complete import tree for each title, then runs
the `tha-data-probe` binary over it and checks what the probe says it found.

Covered:

* TH07.5 (`th075.dat`, `th075bgm.dat`) — the v75 container and its WAV tracks, including a
  `smpl` loop;
* TH19 and TH20 (`th19.dat`/`th20.dat`, `thbgm.fmt` + `thbgm.dat`) — `THA1` archives with
  per-entry obfuscation, a LZSS-compressed table, a PNG that must decode, and tracks found
  through the `thbgm.fmt` index;
* the refusal path: a file whose magic belongs to a different game must be reported, not
  guessed at, and missing required files must be named.

None of the archives here comes from a Touhou game: the payloads are a generated PNG, a
generated WAV and text. What this proves is that the readers agree with the specification
as implemented independently, not that they have been run against a real game.

Usage:
    scripts/test_game_data_formats.py [-v]

Exit status is 0 when every check passes, 1 on the first failure, and 0 with a skip
message when no Rust toolchain is available (the caller still runs `cargo test`).
"""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
ENGINES = REPO / "android" / "app" / "src" / "main" / "rust" / "tha-engines"
GENERATOR = REPO / "scripts" / "make-game-data-fixture.py"


def cargo() -> str | None:
    """The cargo on PATH, if there is one."""
    return shutil.which("cargo")


def probe(root: Path, game: str | None = None) -> subprocess.CompletedProcess[str]:
    """Runs the probe over `root`, optionally for one game only."""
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
        str(root),
    ]
    if game is not None:
        command.append(game)
    return subprocess.run(command, cwd=ENGINES, capture_output=True, text=True, check=False)


def generate(root: Path, games: str = "th075,th19,th20") -> None:
    result = subprocess.run(
        [sys.executable, str(GENERATOR), str(root), "--games", games],
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode != 0:
        raise AssertionError(f"fixture generator failed: {result.stderr}{result.stdout}")


@unittest.skipIf(cargo() is None, "no cargo on PATH")
class GameDataFormatsTest(unittest.TestCase):
    """One generated import tree, read by the real probe binary."""

    @classmethod
    def setUpClass(cls) -> None:
        cls._directory = tempfile.TemporaryDirectory()
        cls.root = Path(cls._directory.name) / "files" / "games"
        cls.root.mkdir(parents=True)
        generate(cls.root)

    @classmethod
    def tearDownClass(cls) -> None:
        cls._directory.cleanup()

    def test_th075_archive_and_music_are_read(self) -> None:
        result = probe(self.root, "th075")
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        report = result.stdout
        self.assertIn("th075.dat — v75 (TH07.5), 2 entries", report)
        self.assertIn("dat x1, tex x1", report)
        # The `smpl` chunk names the loop; a reader that ignored it would say 0.
        self.assertIn("2 tracks, 1 with loop points", report)
        self.assertIn("no problems found", report)

    def test_th19_archive_png_and_tracks_are_read(self) -> None:
        result = probe(self.root, "th19")
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        report = result.stdout
        self.assertIn("th19.dat — THA1 v19, 4 entries", report)
        # Two sheets: one built to the TH13 layout, and one that is not a sheet at all, so
        # the report distinguishes "read" from "present" instead of counting names.
        self.assertIn("anm x2, msg x1, png x1", report)
        # Eight pixels is a 4×2 PNG; a failed decode reports zero and a problem.
        self.assertIn("1 sheets, 1 decoded, 8 pixels", report)
        self.assertIn("2 tracks, 2 with loop points", report)
        self.assertIn("th19_01", report)
        self.assertIn("no problems found", report)

    def test_th20_reports_its_missing_music_instead_of_pretending(self) -> None:
        # TH20's fixture now carries its soundtrack, as the title does. The path this test
        # is about is the one where it is *missing*, so the tree is copied and the two music
        # files are removed: an import with the archive and no soundtrack must not pass.
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "files" / "games"
            root.mkdir(parents=True)
            generate(root, "th20")
            for name in ("thbgm.dat", "thbgm.fmt"):
                (root / "th20" / name).unlink()
            result = probe(root, "th20")
            report = result.stdout
            self.assertEqual(result.returncode, 1, "an incomplete import must not report success")
            self.assertIn("th20.dat — THA1 v20, 3 entries", report)
            self.assertIn("1 sheets, 1 decoded, 64 pixels", report)
            self.assertIn("music: none imported", report)
            self.assertIn("thbgm.dat", report)
            self.assertIn("thbgm.fmt", report)

    def test_a_file_from_another_game_is_refused_rather_than_guessed(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            generate(root, "th075")
            # A TH07.5 container where TH20's archive belongs: the readers must say so.
            (root / "th20").mkdir()
            shutil.copyfile(root / "th075" / "th075.dat", root / "th20" / "th20.dat")
            result = probe(root, "th20")
            report = result.stdout
            self.assertEqual(result.returncode, 1)
            self.assertIn("th20.dat", report)
            self.assertNotIn("entries, ", report, "a foreign container must not be parsed")
            self.assertIn("problems:", report)

    def test_the_generator_writes_what_it_claims(self) -> None:
        # Guards the guard: if the generator silently wrote nothing, every check above
        # would fail on a missing file rather than on the reader, and the skip would look
        # like a pass. These are the files each title needs.
        for game, names in (
            ("th075", ["th075.dat", "th075bgm.dat"]),
            ("th19", ["th19.dat", "thbgm.dat", "thbgm.fmt"]),
            ("th20", ["th20.dat"]),
        ):
            for name in names:
                path = self.root / game / name
                self.assertTrue(path.is_file(), f"{game}/{name} was not generated")
                self.assertGreater(path.stat().st_size, 0, f"{game}/{name} is empty")
        self.assertGreater(os.cpu_count() or 1, 0)


if __name__ == "__main__":
    unittest.main()
