#!/usr/bin/env python3
"""Tests for scripts/verify_language_packages.py.

Fixtures are built independently of the packager (zipfile + hashlib as
the oracle), so the verifier is checked against first principles:
whatever matches the manifest's SHA-256/size/counts passes, anything
else must be reported.
"""

from __future__ import annotations

import hashlib
import importlib.util
import io
import json
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPT = HERE / "verify_language_packages.py"


def load_module():
    spec = importlib.util.spec_from_file_location("verify_language_packages", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


def zip_bytes(entries: dict[str, bytes]) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, data in sorted(entries.items()):
            archive.writestr(name, data)
    return buffer.getvalue()


class VerifyTest(unittest.TestCase):
    def setUp(self) -> None:
        self.module = load_module()
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dist = Path(self.tmp.name) / "dist"
        self.dist.mkdir()
        self.pkg_bytes = zip_bytes({"th06/a.png": b"A", "th06/b.js": b"B"})
        self.write_manifest()

    def write_manifest(self, **pkg_overrides) -> None:
        pkg = {
            "file": "lang_en-th06.zip",
            "sha256": hashlib.sha256(self.pkg_bytes).hexdigest(),
            "sizeBytes": len(self.pkg_bytes),
            "patches": ["lang_en"],
            "files": 2,
            "verbatim": 1,
            "unsupported": 1,
            "jdiffExcluded": 0,
        }
        pkg.update(pkg_overrides)
        manifest = {
            "schema": 1,
            "status": "published",
            "generatedAt": "2026-12-19T00:00:00Z",
            "languages": [
                {"code": "lang_en", "shortCode": "en", "name": "English",
                 "patch": "lang_en", "games": {"th06": pkg}},
            ],
        }
        (self.dist / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
        (self.dist / "lang_en-th06.zip").write_bytes(self.pkg_bytes)

    def problems(self) -> list[str]:
        return self.module.verify(self.dist)

    def test_clean_directory_verifies(self) -> None:
        self.assertEqual(self.problems(), [])
        result = subprocess.run(
            [sys.executable, str(SCRIPT), str(self.dist)],
            capture_output=True, text=True, timeout=60)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_tampered_zip_is_caught(self) -> None:
        data = bytearray(self.pkg_bytes)
        data[len(data) // 2] ^= 0xFF
        (self.dist / "lang_en-th06.zip").write_bytes(bytes(data))
        problems = self.problems()
        self.assertTrue(any("SHA-256 mismatch" in p for p in problems), problems)

    def test_missing_package_is_caught(self) -> None:
        (self.dist / "lang_en-th06.zip").unlink()
        self.assertTrue(any("missing package file" in p for p in self.problems()))

    def test_unlisted_zip_is_caught(self) -> None:
        (self.dist / "lang_fr-th06.zip").write_bytes(self.pkg_bytes)
        self.assertTrue(any("unlisted" in p for p in self.problems()))

    def test_count_mismatch_is_caught(self) -> None:
        self.write_manifest(files=3)
        self.assertTrue(any("files (3)" in p for p in self.problems()))

    def test_unpublished_status_is_caught(self) -> None:
        manifest = json.loads((self.dist / "manifest.json").read_text(encoding="utf-8"))
        manifest["status"] = "catalogue"
        (self.dist / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
        self.assertTrue(any("published" in p for p in self.problems()))

    def test_missing_manifest_is_caught(self) -> None:
        (self.dist / "manifest.json").unlink()
        self.assertTrue(self.problems())


if __name__ == "__main__":
    unittest.main()
