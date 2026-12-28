#!/usr/bin/env python3
"""Contracts for the launcher's own language repository.

The repository spans four places that must agree or translations break
silently: the packaging script's catalogue, the Android app's catalogue,
the release workflow that publishes packages, and the strings/manifest
the app reads. Each test here pins one agreement; behaviour (download,
verify, install) is covered by the Kotlin unit tests and the packaging
script's own fixture tests.
"""

from __future__ import annotations

import importlib.util
import json
import re
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPTS = ROOT / "scripts"
JAVA = ROOT / "android/app/src/main/java/org/touhou/android"
RES = ROOT / "android/app/src/main/res"
WORKFLOW = ROOT / ".github/workflows/android-release.yml"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def load_packager():
    spec = importlib.util.spec_from_file_location(
        "build_language_packages", SCRIPTS / "build_language_packages.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


class CatalogueMirrorTest(unittest.TestCase):
    """The packager and the app must name the same languages the same way."""

    def test_script_catalogue_matches_app_catalogue_and_names(self) -> None:
        kotlin = read(JAVA / "TranslationLanguages.kt")
        catalogue_block = kotlin.split("val catalogue", 1)[1].split("\n    )", 1)[0]
        kotlin_codes = re.findall(r'"(lang_[a-z]+)"', catalogue_block)
        # Names only from displayName(): description() also keys on codes
        # (lang_pt) with long sentences that must not shadow the name.
        display_block = kotlin.split("fun displayName", 1)[1].split("fun readableNameForUnknownCode", 1)[0]
        kotlin_names = dict(re.findall(r'"(lang_[a-z]+)"\s*->\s*"([^"]+)"', display_block))

        script_languages = load_packager().LANGUAGES
        self.assertEqual([code for code, _short, _name in script_languages], kotlin_codes)
        for code, _short, name in script_languages:
            self.assertEqual(kotlin_names.get(code), name, code)


class WorkflowLanguageJobTest(unittest.TestCase):
    def setUp(self) -> None:
        self.workflow = read(WORKFLOW)
        start = self.workflow.index("  languages:\n")
        self.job = self.workflow[start:self.workflow.index("  release:\n", start)]

    def test_languages_job_builds_verifies_and_commits_to_the_data_branch(self) -> None:
        self.assertIn("build_language_packages.py", self.job)
        self.assertIn("dist-languages", self.job)
        self.assertIn("verify_language_packages.py", self.job)
        self.assertIn("git push origin language-data", self.job)
        self.assertIn("needs: [verify, release]", self.job)
        # Packs live in the repo's data-branch folder only: never as CI
        # artifacts, never as release assets.
        self.assertNotIn("upload-artifact", self.job)
        self.assertNotIn("gh release upload", self.job)

    def test_publishes_are_dry_run_gated(self) -> None:
        # The data-branch commit is the only publish; an ungated publish
        # step would push packages from a dry-run tag.
        self.assertEqual(self.job.count("env.DRY_RUN != 'true'"), 1)

    def test_manifest_signing_is_provisioned_not_required(self) -> None:
        self.assertIn("LANGUAGE_MANIFEST_SIGNING_KEY_PEM", self.job)
        self.assertIn("manifest.json.sig", self.job)
        self.assertIn("openssl dgst -sha256 -sign", self.job)


class AppRepositoryTest(unittest.TestCase):
    def test_repository_client_reads_the_data_branch_and_verifies_sha256(self) -> None:
        client = read(JAVA / "LanguageRepository.kt")
        self.assertIn('DATA_BRANCH = "language-data"', client)
        self.assertIn("raw.githubusercontent.com/kilkproduct/TH-Android-Launcher", client)
        self.assertIn("/$DATA_BRANCH/languages", client)
        self.assertIn("raw.githubusercontent.com", client)  # trusted host
        self.assertNotIn("releases/download/languages", client)
        self.assertNotIn("releases/latest/download", client)
        self.assertIn("MessageDigest", client)
        self.assertIn("SHA-256", client)
        self.assertIn("manifest.json.sig", client)

    def test_installer_installs_packages_not_upstream_files(self) -> None:
        installer = read(JAVA / "TranslationInstaller.kt")
        self.assertIn("fun installPackage(", installer)
        self.assertIn(".lang-staging", installer)
        # Packages are verified by SHA-256 before extraction...
        self.assertIn("SHA-256", installer)
        # ...and the marker records which package was installed.
        self.assertIn("sha256=", installer)
        # The launcher no longer downloads patch files from thpatch.net.
        self.assertNotIn("srv.thpatch.net", installer)

    def test_failed_fetch_wording_exists(self) -> None:
        # The user-facing "(language) failed to be fetched" subtitle is
        # composed in the UI; the activity's failure announcement carries
        # the same words (the localized string itself is pinned above).
        activity = read(JAVA / "MainActivity.kt")
        self.assertIn("failed to be fetched", activity)


class StringsTest(unittest.TestCase):
    KEYS = (
        "settings_translation_failed_to_fetch",
        "settings_translation_repo_error",
        "settings_translation_repo_stale",
    )

    def test_english_strings_carry_the_required_wording(self) -> None:
        english = read(RES / "values/strings.xml")
        failed = re.search(r'name="settings_translation_failed_to_fetch">([^<]+)<', english)
        self.assertIsNotNone(failed)
        self.assertIn("%1$s failed to be fetched", failed.group(1))

    def test_every_locale_carries_the_new_keys(self) -> None:
        for folder in sorted(RES.glob("values-*/strings.xml")):
            text = read(folder)
            for key in self.KEYS:
                self.assertIn(f'name="{key}"', text, f"{folder.parent.name} missing {key}")


class Th20SwapIntervalContractTest(unittest.TestCase):
    def test_host_forces_swap_interval_zero(self) -> None:
        cmake = read(ROOT / "android/app/src/main/cpp/th20_engine.cmake")
        # The Android host paces frames itself (fixed-step accumulator);
        # vsync must not act as a second pacer inside the module.
        self.assertIn("SDL_GL_SetSwapInterval(0)", cmake)


class ManifestSkeletonTest(unittest.TestCase):
    def test_in_repo_manifest_is_the_catalogue_skeleton(self) -> None:
        manifest = json.loads(read(ROOT / "languages/manifest.json"))
        self.assertEqual(manifest["schema"], 1)
        self.assertEqual(manifest["status"], "catalogue")
        self.assertEqual(len(manifest["languages"]), 16)
        self.assertTrue(all(entry["games"] == {} for entry in manifest["languages"]))
        self.assertIn("Touhou Patch Center", manifest["source"]["name"])


if __name__ == "__main__":
    unittest.main()
