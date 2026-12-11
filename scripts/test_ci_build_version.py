#!/usr/bin/env python3
"""The version number a CI APK installs as.

The bug this guards: CI kept the Gradle default 1.1.0 (code 10100) while the newest
release was v1.2.0 (code 10200), so the APK from a pull request was a *downgrade* and
Android refused to install it. Nothing in the repository compared the two, so a tester
found out on their phone, in the vaguest possible terms.

Run with: python3 -m unittest -v scripts/test_ci_build_version.py
"""

from __future__ import annotations

import importlib.util
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent / "ci-build-version.py"


def load_module():
    spec = importlib.util.spec_from_file_location("ci_build_version", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class BuildVersionTest(unittest.TestCase):

    def setUp(self) -> None:
        self.mod = load_module()

    def test_a_ci_build_is_one_code_above_the_newest_release(self) -> None:
        name, code = self.mod.build_version("v1.2.0")
        self.assertEqual("1.2.1-ci", name)
        self.assertEqual(10201, code)
        # The property that matters: installable over the release it was based on.
        self.assertGreater(code, self.mod.version_code(1, 2, 0))

    def test_the_code_matches_what_gradle_computes_for_the_tag(self) -> None:
        # Both sides use major*10000 + minor*100 + patch; if they drift, a CI build
        # quietly becomes a downgrade again.
        for tag, expected in (("v1.0.0", 10000), ("v1.2.0", 10200), ("v2.10.3", 21003)):
            self.assertEqual(expected + 1, self.mod.build_version(tag)[1], tag)

    def test_a_missing_or_odd_tag_falls_back_to_the_gradle_default(self) -> None:
        # A shallow checkout with no tags must still produce something installable.
        self.assertEqual(("1.1.1-ci", 10101), self.mod.build_version(None))
        self.assertEqual(("1.1.1-ci", 10101), self.mod.build_version(""))
        self.assertEqual(("1.1.1-ci", 10101), self.mod.build_version("nightly"))

    def test_the_newest_tag_is_the_highest_one_not_the_last_listed(self) -> None:
        # `git ls-remote` output is lexicographic: v1.9.0 sorts after v1.10.0 there.
        self.assertEqual("v1.10.0", self.mod.newest_tag(["v1.9.0", "v1.10.0", "v1.2.1"]))
        self.assertEqual("v1.2.0", self.mod.newest_tag(["nightly", "v1.2.0", "1.1.0-x"]))
        self.assertIsNone(self.mod.newest_tag(["nightly", "latest"]))

    def test_stdin_picks_the_highest_tag_not_the_last_one(self) -> None:
        # `git ls-remote` lists tags in lexicographic order, where v1.9.0 comes after
        # v1.10.0; taking the last line would build a downgrade.
        import io
        import tempfile
        from contextlib import redirect_stdout

        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "output"
            stdin = io.StringIO("v1.9.0\nv1.10.0\nv1.2.1\n")
            original = self.mod.sys.stdin
            self.mod.sys.stdin = stdin
            try:
                with redirect_stdout(io.StringIO()):
                    self.mod.main(["--tags-stdin", "--github-output", str(out)])
            finally:
                self.mod.sys.stdin = original
            self.assertEqual("name=1.10.1-ci\ncode=11001\n", out.read_text(encoding="utf-8"))

    def test_it_writes_the_github_output_keys(self) -> None:
        import tempfile

        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "output"
            self.mod.main(["v1.2.0", "--github-output", str(out)])
            self.assertEqual("name=1.2.1-ci\ncode=10201\n", out.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
