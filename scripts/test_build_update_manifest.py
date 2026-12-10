#!/usr/bin/env python3
"""Tests for scripts/build_update_manifest.py.

The step this replaces died with `KeyError: 'browser_download_url'` after
publishing v1.3.0, because `gh release view --json assets` uses gh's own field
names (`url`, `apiUrl`) while only the REST release JSON carries
`browser_download_url`. The fixtures below are the two real shapes, trimmed:
the same asset as `gh api repos/{repo}/releases/tags/{tag}` returns it, and as
`gh release view --json assets` returns it.
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPT = HERE / "build_update_manifest.py"
REPO_ROOT = HERE.parent
UPDATER = REPO_ROOT / "android/app/src/main/java/org/touhou/android/AppUpdater.kt"

sys.path.insert(0, str(HERE))
import build_update_manifest  # noqa: E402  (sibling script under test)

REPO = "kilkproduct/TH-Android-Launcher"
TAG = "v1.3.0"

APKS = {
    "arm64-v8a": ("THAL.ARM64-v8a.apk", b"arm64-bytes"),
    "armeabi-v7a": ("THAL.ARMv7.apk", b"v7-bytes"),
    "universal": ("THAL.Universal.apk", b"universal-bytes"),
}
ENV_VARS = {
    "arm64-v8a": "ARM64_ASSET_NAME",
    "armeabi-v7a": "ARM7_ASSET_NAME",
    "universal": "UNIVERSAL_ASSET_NAME",
}

# A `gh` that only serves asset bytes, for the no-digest path.
FAKE_GH = '''
import sys
arg = next(a for a in sys.argv[1:] if "releases/assets/" in a)
asset_id = arg.rsplit("/", 1)[1]
sys.stdout.buffer.write(BYTES[asset_id].encode())
'''


def asset_id(name: str) -> str:
    """A stable numeric asset id, unique per name (length alone collides)."""
    return str(int(hashlib.sha256(name.encode()).hexdigest()[:8], 16))


def api_asset(name: str, payload: bytes, digest: bool = True) -> dict:
    """One asset as the REST API returns it (the shape the app reads)."""
    asset = {
        "url": f"https://api.github.com/repos/{REPO}/releases/assets/{asset_id(name)}",
        "id": asset_id(name),
        "name": name,
        "size": len(payload),
        "state": "uploaded",
        "browser_download_url": f"https://github.com/{REPO}/releases/download/{TAG}/{name}",
        "content_type": "application/vnd.android.package-archive",
    }
    if digest:
        asset["digest"] = "sha256:" + hashlib.sha256(payload).hexdigest()
    return asset


def gh_release_view_asset(name: str, payload: bytes) -> dict:
    """The same asset as `gh release view --json assets` returns it: no digest,
    no `browser_download_url`, `url` is the download link."""
    return {
        "apiUrl": f"https://api.github.com/repos/{REPO}/releases/assets/{asset_id(name)}",
        "name": name,
        "size": len(payload),
        "state": "uploaded",
        "url": f"https://github.com/{REPO}/releases/download/{TAG}/{name}",
    }


class BuildUpdateManifestTest(unittest.TestCase):
    def setUp(self) -> None:
        self.root = Path(tempfile.mkdtemp())
        self.dist = self.root / "dist"
        self.dist.mkdir()
        self.env = {
            **{key: value for key, value in os.environ.items() if not key.endswith("_ASSET_NAME")},
            "PATH": "/usr/bin:/bin",
        }
        for abi, (name, payload) in APKS.items():
            self.env[ENV_VARS[abi]] = name
            (self.dist / name).write_bytes(payload)
        self.notes = self.root / "release-notes.md"
        self.notes.write_text("## What's New?\n\nFixed things.\n", encoding="utf-8")
        self.payloads = {asset_id(name): payload.decode() for name, payload in APKS.values()}
        self.gh = self.root / "gh"
        self.gh.write_text(
            f"#!{sys.executable}\nBYTES = {self.payloads!r}\n{FAKE_GH}", encoding="utf-8"
        )
        self.gh.chmod(0o755)

    # -- helpers -----------------------------------------------------------
    def release_json(self, mutate=None, digest: bool = True) -> Path:
        assets = [api_asset(name, payload, digest) for name, payload in APKS.values()]
        if mutate:
            mutate(assets)
        path = self.root / "release.json"
        path.write_text(json.dumps({"tag_name": TAG, "assets": assets}), encoding="utf-8")
        return path

    def run_script(self, *args: str) -> subprocess.CompletedProcess[str]:
        argv = [
            sys.executable,
            str(SCRIPT),
            "--repo", REPO,
            "--tag", TAG,
            "--version-name", "1.3.0",
            "--version-code", "10300",
            "--notes-file", str(self.notes),
            "--dist", str(self.dist),
            "--out-dir", str(self.dist),
            "--gh", str(self.gh),
            *args,
        ]
        return subprocess.run(argv, capture_output=True, text=True, env=self.env)

    def manifest(self) -> dict:
        return json.loads((self.dist / "update-manifest.json").read_text(encoding="utf-8"))

    # -- building ----------------------------------------------------------
    def test_builds_every_variant_from_the_live_asset_digests(self) -> None:
        result = self.run_script("--release-json", str(self.release_json()))
        self.assertEqual(result.returncode, 0, result.stderr)
        manifest = self.manifest()
        self.assertEqual(manifest["schemaVersion"], 1)
        self.assertEqual(manifest["versionName"], "1.3.0")
        self.assertEqual(manifest["versionCode"], 10300)
        self.assertEqual(manifest["htmlUrl"], f"https://github.com/{REPO}/releases/tag/{TAG}")
        self.assertEqual(manifest["releaseNotes"], "## What's New?\n\nFixed things.")
        self.assertEqual(sorted(manifest["apks"]), ["arm64-v8a", "armeabi-v7a", "universal"])
        for abi, (name, payload) in APKS.items():
            entry = manifest["apks"][abi]
            self.assertEqual(entry["name"], name)
            self.assertEqual(
                entry["url"], f"https://github.com/{REPO}/releases/download/{TAG}/{name}"
            )
            self.assertEqual(entry["sha256"], hashlib.sha256(payload).hexdigest())
            self.assertEqual(entry["sizeBytes"], len(payload))

    def test_sha256sums_lists_every_published_apk(self) -> None:
        result = self.run_script("--release-json", str(self.release_json()))
        self.assertEqual(result.returncode, 0, result.stderr)
        lines = (self.dist / "SHA256SUMS.txt").read_text(encoding="utf-8").splitlines()
        self.assertEqual(len(lines), 3)
        for line, (name, payload) in zip(lines, APKS.values()):
            self.assertEqual(line, f"{hashlib.sha256(payload).hexdigest()}  {name}")

    def test_the_gh_release_view_shape_is_reported_not_raised(self) -> None:
        # The regression: same release, `gh release view` shape, no manifest key.
        assets = [gh_release_view_asset(name, payload) for name, payload in APKS.values()]
        path = self.root / "release-view.json"
        path.write_text(json.dumps({"assets": assets}), encoding="utf-8")
        result = self.run_script("--release-json", str(path))
        self.assertEqual(result.returncode, 1)
        self.assertNotIn("Traceback", result.stderr)
        self.assertNotIn("KeyError", result.stderr)
        self.assertIn("browser_download_url", result.stderr)
        self.assertIn("gh api", result.stderr)
        self.assertFalse((self.dist / "update-manifest.json").exists())

    def test_hashes_the_published_bytes_when_github_reports_no_digest(self) -> None:
        result = self.run_script("--release-json", str(self.release_json(digest=False)))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("No digest reported", result.stdout)
        manifest = self.manifest()
        for abi, (_, payload) in APKS.items():
            self.assertEqual(manifest["apks"][abi]["sha256"], hashlib.sha256(payload).hexdigest())

    def test_a_missing_variant_names_what_is_live(self) -> None:
        def drop_arm7(assets):
            assets[:] = [a for a in assets if a["name"] != "THAL.ARMv7.apk"]

        result = self.run_script("--release-json", str(self.release_json(drop_arm7)))
        self.assertEqual(result.returncode, 1)
        self.assertIn("THAL.ARMv7.apk", result.stderr)
        self.assertIn("THAL.ARM64-v8a.apk", result.stderr)  # lists the live names

    def test_a_release_with_no_apk_is_an_error(self) -> None:
        def only_sums(assets):
            assets[:] = [api_asset("SHA256SUMS.txt", b"sums\n")]

        result = self.run_script("--release-json", str(self.release_json(only_sums)))
        self.assertEqual(result.returncode, 1)
        self.assertIn("no published .apk asset", result.stderr)

    def test_an_untrusted_download_host_is_refused(self) -> None:
        def insecure(assets):
            assets[0]["browser_download_url"] = "http://example.com/THAL.ARM64-v8a.apk"

        result = self.run_script("--release-json", str(self.release_json(insecure)))
        self.assertEqual(result.returncode, 1)
        self.assertIn("trusted hosts", result.stderr)

    def test_a_local_rebuild_that_differs_is_a_warning_not_a_failure(self) -> None:
        live = api_asset("THAL.ARM64-v8a.apk", b"x" * 5000)
        (self.dist / "THAL.ARM64-v8a.apk").write_bytes(b"y" * 4)

        def shrink(assets):
            assets[:] = [live] + [a for a in assets if a["name"] != "THAL.ARM64-v8a.apk"]

        result = self.run_script("--release-json", str(self.release_json(shrink)))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("warning:", result.stdout)
        self.assertEqual(self.manifest()["apks"]["arm64-v8a"]["sizeBytes"], 5000)

    # -- verifying ---------------------------------------------------------
    def test_verifies_a_manifest_that_matches_the_live_release(self) -> None:
        release = self.release_json()
        built = self.run_script("--release-json", str(release))
        self.assertEqual(built.returncode, 0, built.stderr)
        result = self.run_script(
            "--verify", "--release-json", str(release),
            "--manifest", str(self.dist / "update-manifest.json"),
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("Manifest verified", result.stdout)

    def test_verification_catches_a_stale_checksum(self) -> None:
        release = self.release_json()
        built = self.run_script("--release-json", str(release))
        self.assertEqual(built.returncode, 0, built.stderr)
        manifest = self.manifest()
        manifest["apks"]["universal"]["sha256"] = "0" * 64
        path = self.root / "stale-manifest.json"
        path.write_text(json.dumps(manifest), encoding="utf-8")
        result = self.run_script("--verify", "--release-json", str(release), "--manifest", str(path))
        self.assertEqual(result.returncode, 1)
        self.assertIn("live asset is", result.stderr)

    def test_verification_catches_a_manifest_for_the_wrong_version(self) -> None:
        release = self.release_json()
        built = self.run_script("--release-json", str(release))
        self.assertEqual(built.returncode, 0, built.stderr)
        manifest = self.manifest()
        manifest["versionName"] = "1.2.0"
        path = self.root / "wrong-version.json"
        path.write_text(json.dumps(manifest), encoding="utf-8")
        result = self.run_script("--verify", "--release-json", str(release), "--manifest", str(path))
        self.assertEqual(result.returncode, 1)
        self.assertIn("does not match tag", result.stderr)

class TrustedHostParityTest(unittest.TestCase):
    """The builder must not accept a host the app would refuse to download from."""

    def test_every_host_the_builder_accepts_is_trusted_by_the_app(self) -> None:
        source = UPDATER.read_text(encoding="utf-8")
        block = source[source.index("TRUSTED_DOWNLOAD_HOSTS") :]
        block = block[block.index("setOf(") : block.index(")")]
        app_hosts = set(re.findall(r'"([^"]+)"', block))
        self.assertIn("github.com", app_hosts)
        self.assertTrue(
            set(build_update_manifest.TRUSTED_HOSTS) <= app_hosts,
            f"builder trusts {set(build_update_manifest.TRUSTED_HOSTS) - app_hosts}, "
            f"which the updater refuses",
        )


if __name__ == "__main__":
    unittest.main()
