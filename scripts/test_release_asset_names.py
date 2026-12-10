#!/usr/bin/env python3
"""Release-asset name contract checks.

The in-app updater matches a release by the *asset name* GitHub reports. GitHub
rewrites spaces in an uploaded filename to dots, so `THAL ARM64-v8a.apk` goes
live as `THAL.ARM64-v8a.apk`. When the release job, the checksum file, the update
manifest and the app each used a different spelling, every published release was
invisible to the updater: v1.2.0 shipped no `update-manifest.json` because the
job could not find its own asset, and the app looked for a name the API never
returns.

These tests pin the four spellings to one source of truth. They read the real
files rather than importing the Kotlin, so they run on any machine with python3.

Run with: python3 -m unittest -v scripts/test_release_asset_names.py
"""

from __future__ import annotations

import re
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
WORKFLOW = REPO_ROOT / ".github" / "workflows" / "android-release.yml"
UPDATER = REPO_ROOT / "android" / "app" / "src" / "main" / "java" / "org" / "touhou" / "android" / "AppUpdater.kt"
PUBLISHER = REPO_ROOT / "scripts" / "publish_release.py"
MANIFEST = REPO_ROOT / "scripts" / "build_update_manifest.py"
README = REPO_ROOT / "README.md"

ASSET_ENV_VARS = ("ARM64_ASSET_NAME", "ARM7_ASSET_NAME", "UNIVERSAL_ASSET_NAME")


def workflow_text() -> str:
    return WORKFLOW.read_text(encoding="utf-8")


def declared_asset_names(text: str) -> dict[str, str]:
    """The published asset names the release job declares, keyed by env var."""
    names: dict[str, str] = {}
    for env_var in ASSET_ENV_VARS:
        match = re.search(rf"^\s*{env_var}:\s*'([^']+)'\s*$", text, re.MULTILINE)
        if match:
            names[env_var] = match.group(1)
    return names


class ReleaseAssetNamesTest(unittest.TestCase):

    def test_workflow_declares_all_three_published_names(self) -> None:
        declared = declared_asset_names(workflow_text())
        self.assertEqual(set(declared), set(ASSET_ENV_VARS))

    def test_published_names_contain_no_whitespace(self) -> None:
        # A space here is the original defect: GitHub sanitises it on upload, so
        # the name the job verifies against is not the name the API reports.
        for env_var, name in declared_asset_names(workflow_text()).items():
            self.assertFalse(re.search(r"\s", name), f"{env_var} must not contain whitespace: {name!r}")
            self.assertTrue(name.lower().endswith(".apk"), f"{env_var} must name an APK: {name!r}")

    def test_published_names_are_the_ones_the_updater_expects(self) -> None:
        declared = declared_asset_names(workflow_text())
        updater = UPDATER.read_text(encoding="utf-8")
        for constant, env_var in (
            ("ARM64_APK_NAME", "ARM64_ASSET_NAME"),
            ("ARM7_APK_NAME", "ARM7_ASSET_NAME"),
            ("UNIVERSAL_APK_NAME", "UNIVERSAL_ASSET_NAME"),
        ):
            pattern = re.compile(rf'const val {constant} = "([^"]+)"')
            match = pattern.search(updater)
            self.assertIsNotNone(match, f"{constant} is missing from AppUpdater.kt")
            self.assertEqual(
                match.group(1),
                declared[env_var],
                f"{constant} must equal the asset name the release job publishes",
            )

    def test_no_published_path_uses_a_spaced_asset_name(self) -> None:
        # `dist/` is what gets uploaded; a spaced path there is the bug returning.
        text = workflow_text()
        self.assertNotIn("dist/THAL ", text)
        for env_var in ASSET_ENV_VARS:
            self.assertIn(f'../dist/${env_var}"', text, f"APK staging must publish ${env_var}")
            self.assertIn(f'"dist/${env_var}"', text, f"verification must check ${env_var}")

    def test_manifest_uses_the_declared_names_and_their_abi_keys(self) -> None:
        builder = MANIFEST.read_text(encoding="utf-8")
        for env_var in ASSET_ENV_VARS:
            self.assertIn(f'"{env_var}"', builder, f"update-manifest.json must use ${env_var}")
        updater = UPDATER.read_text(encoding="utf-8")
        for abi_key in ('"arm64-v8a"', '"armeabi-v7a"', '"universal"'):
            self.assertIn(abi_key, builder, f"manifest must key {abi_key}")
            self.assertIn(abi_key, updater, f"the updater must read the {abi_key} manifest entry")

    def test_manifest_step_reads_the_rest_release_not_gh_release_view(self) -> None:
        # `gh release view --json assets` reports `url`/`apiUrl` and no
        # `browser_download_url`, which is what shipped v1.3.0 with three APKs
        # and no manifest. The manifest has to come from the REST release JSON.
        text = workflow_text()
        start = text.index("- name: Verify live APK asset and publish update-manifest.json")
        step = text[start:]
        next_step = step.find("\n      - name:", 1)
        if next_step != -1:
            step = step[:next_step]
        self.assertIn("scripts/build_update_manifest.py", step)
        self.assertIn("gh api", step)
        self.assertNotIn("gh release view", step, "gh's release JSON has no browser_download_url")
        self.assertIn("--verify", step, "the uploaded manifest must be re-read and checked")

    def test_release_upload_does_not_relabel_assets(self) -> None:
        # A `file#label` label shows a name GitHub will not serve; the asset name
        # must be the only name a player and the updater can see.
        text = workflow_text()
        # Anchor on the step, not on loose words: those also appear in comments,
        # and matching one of those would slice the whole file and make this
        # assertion fail for the wrong reason.
        step = text[text.index("- name: Publish signed APK and SHA256SUMS.txt first"):]
        next_step = step.find("\n      - name:", 1)
        if next_step != -1:
            step = step[:next_step]
        self.assertIn("scripts/publish_release.py", step)
        asset_args = [line.strip() for line in step.splitlines() if line.strip().startswith("--asset")]
        self.assertEqual(len(asset_args), 4, "the publish step must hand over all four assets")
        for line in asset_args:
            self.assertNotIn("#", line, "an asset argument must never be a path#label")
        for env_var in ASSET_ENV_VARS:
            self.assertIn(f'--asset "dist/${env_var}"', step, f"the publish step must upload ${env_var}")
        self.assertIn("--asset dist/SHA256SUMS.txt", step)

    def test_the_publisher_never_renames_an_asset(self) -> None:
        # The publisher is the only thing that talks to `gh release`, so it must
        # never build a `path#label` argument either.
        publisher = PUBLISHER.read_text(encoding="utf-8")
        self.assertIn('"release", "upload"', publisher)
        self.assertNotIn('"#"', publisher)
        self.assertNotIn("'#'", publisher)
        self.assertNotRegex(publisher, r"\bpath\s*\+\s*['\"]?#")

    def test_readme_download_names_match_the_published_assets(self) -> None:
        declared = declared_asset_names(workflow_text())
        readme = README.read_text(encoding="utf-8")
        for env_var in ASSET_ENV_VARS:
            self.assertIn(declared[env_var], readme, f"README must name {declared[env_var]}")


if __name__ == "__main__":
    unittest.main()
