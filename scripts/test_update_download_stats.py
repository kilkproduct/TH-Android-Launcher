#!/usr/bin/env python3
"""Unit tests for scripts/update-download-stats.py."""

from __future__ import annotations

import importlib.util
import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

SCRIPT_PATH = Path(__file__).resolve().parent / "update-download-stats.py"
SPEC = importlib.util.spec_from_file_location("update_download_stats", SCRIPT_PATH)
assert SPEC and SPEC.loader
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)


class UpdateDownloadStatsTest(unittest.TestCase):
    def test_filters_only_stable_semver_releases(self) -> None:
        self.assertTrue(MOD.is_stable_release({"tag_name": "v1.1.0", "draft": False, "prerelease": False}))
        self.assertTrue(MOD.is_stable_release({"tag_name": "2.0.1", "draft": False, "prerelease": False}))
        self.assertFalse(MOD.is_stable_release({"tag_name": "v1.1.0", "draft": True, "prerelease": False}))
        self.assertFalse(MOD.is_stable_release({"tag_name": "v1.1.0", "draft": False, "prerelease": True}))
        self.assertFalse(MOD.is_stable_release({"tag_name": "v1.2.0-rc.1", "draft": False, "prerelease": False}))
        self.assertFalse(MOD.is_stable_release({"tag_name": "nightly", "draft": False, "prerelease": False}))

    def test_filters_only_official_universal_apk_assets(self) -> None:
        # Accepted official universal APK names
        self.assertTrue(MOD.is_official_universal_apk("TH Android Launcher.apk"))
        self.assertTrue(MOD.is_official_universal_apk("TH.Android.Launcher.apk"))
        self.assertTrue(MOD.is_official_universal_apk("TH-Android-Launcher.apk"))
        self.assertTrue(MOD.is_official_universal_apk("TH-Android-Launcher-v1.1.0.apk"))
        self.assertTrue(MOD.is_official_universal_apk("Touhou-Native-Android-Universal.apk"))

        # Rejected non-APK files and debug/dev/test variants
        self.assertFalse(MOD.is_official_universal_apk("SHA256SUMS.txt"))
        self.assertFalse(MOD.is_official_universal_apk("update-manifest.json"))
        self.assertFalse(MOD.is_official_universal_apk("source-code.tar.gz"))
        self.assertFalse(MOD.is_official_universal_apk("source-code.zip"))
        self.assertFalse(MOD.is_official_universal_apk("TH-Android-Launcher-debug.apk"))
        self.assertFalse(MOD.is_official_universal_apk("TH.Android.Launcher.dev.apk"))
        self.assertFalse(MOD.is_official_universal_apk("TH-Android-Launcher-unsigned.apk"))
        self.assertFalse(MOD.is_official_universal_apk("app-debug.apk"))
        # Accepted: any .apk asset without excluded debug/dev/test tokens
        self.assertTrue(MOD.is_official_universal_apk("random-tool.apk"))

    def test_parse_next_link_header(self) -> None:
        header = (
            '<https://api.github.com/repositories/1/releases?per_page=100&page=2>; rel="next", '
            '<https://api.github.com/repositories/1/releases?per_page=100&page=4>; rel="last"'
        )
        self.assertEqual(
            MOD.parse_next_link(header),
            "https://api.github.com/repositories/1/releases?per_page=100&page=2",
        )
        self.assertIsNone(
            MOD.parse_next_link(
                '<https://api.github.com/repositories/1/releases?per_page=100&page=1>; rel="prev"'
            )
        )
        self.assertIsNone(MOD.parse_next_link(None))

    def test_compute_download_stats_excludes_drafts_prereleases_and_non_apk_assets(self) -> None:
        releases = [
            {
                "tag_name": "v2.0.0-beta.1",
                "draft": False,
                "prerelease": True,
                "published_at": "2026-12-06T00:00:00Z",
                "assets": [{"name": "TH.Android.Launcher.apk", "download_count": 99}],
            },
            {
                "tag_name": "v1.9.0",
                "draft": True,
                "prerelease": False,
                "published_at": "2026-12-05T20:00:00Z",
                "assets": [{"name": "TH.Android.Launcher.apk", "download_count": 50}],
            },
            {
                "tag_name": "v1.1.0",
                "draft": False,
                "prerelease": False,
                "published_at": "2026-12-05T17:44:29Z",
                "assets": [
                    {"name": "TH.Android.Launcher.apk", "download_count": 12},
                    {"name": "TH-Android-Launcher-debug.apk", "download_count": 7},
                    {"name": "SHA256SUMS.txt", "download_count": 4},
                    {"name": "update-manifest.json", "download_count": 6},
                ],
            },
            {
                "tag_name": "v1.0.0",
                "draft": False,
                "prerelease": False,
                "published_at": "2026-11-01T12:00:00Z",
                "assets": [
                    {"name": "Touhou-Native-Android-Universal.apk", "download_count": 5},
                ],
            },
        ]

        stats = MOD.compute_download_stats(releases)
        self.assertEqual(stats["total_apk_downloads"], 17)
        self.assertEqual(stats["stable_releases_counted"], 2)
        self.assertEqual(stats["latest_stable_release"], "v1.1.0")
        self.assertEqual([r["tag"] for r in stats["releases"]], ["v1.1.0", "v1.0.0"])
        self.assertEqual(stats["releases"][0]["apk_downloads"], 12)
        self.assertEqual(stats["releases"][1]["apk_downloads"], 5)

    def test_fetch_all_releases_handles_pagination(self) -> None:
        page1 = [{"tag_name": "v1.1.0", "draft": False, "prerelease": False, "assets": []}]
        page2 = [{"tag_name": "v1.0.0", "draft": False, "prerelease": False, "assets": []}]

        class FakeResponse:
            def __init__(self, body: list[dict], link: str | None) -> None:
                self._body = json.dumps(body).encode("utf-8")
                self.headers = {"Link": link} if link else {}

            def read(self) -> bytes:
                return self._body

            def __enter__(self) -> "FakeResponse":
                return self

            def __exit__(self, *args: object) -> None:
                return None

        responses = [
            FakeResponse(
                page1,
                '<https://api.github.com/repos/kilkproduct/TH-Android-Launcher/releases?per_page=100&page=2>; rel="next"',
            ),
            FakeResponse(page2, None),
        ]

        with mock.patch.object(MOD.urllib.request, "urlopen", side_effect=responses) as mocked:
            result = MOD.fetch_all_releases("kilkproduct/TH-Android-Launcher")

        self.assertEqual(mocked.call_count, 2)
        self.assertEqual([r["tag_name"] for r in result], ["v1.1.0", "v1.0.0"])

    def test_badge_payload_and_readme_marker_update(self) -> None:
        badge = MOD.build_badge_payload(1234)
        self.assertEqual(
            badge,
            {
                "schemaVersion": 1,
                "label": "APK downloads",
                "message": "1,234",
                "color": "B51F2C",
            },
        )

        with tempfile.TemporaryDirectory() as tmp:
            readme = Path(tmp) / "README.md"
            readme.write_text(
                "Intro\n<!-- DOWNLOAD_STATS_START -->\nold\n<!-- DOWNLOAD_STATS_END -->\nOutro\n",
                encoding="utf-8",
            )
            stats = {"total_apk_downloads": 3, "stable_releases_counted": 1}
            self.assertTrue(MOD.update_readme_markers(readme, stats))
            content = readme.read_text(encoding="utf-8")
            self.assertIn("**3 APK downloads** across 1 stable release", content)
            self.assertIn("not unique users or installations", content)
            # Second run with identical stats is a no-op.
            self.assertFalse(MOD.update_readme_markers(readme, stats))


if __name__ == "__main__":
    unittest.main()
