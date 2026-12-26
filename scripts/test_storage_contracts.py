#!/usr/bin/env python3
"""Shared-storage wiring contracts (Global Game Storage Migration).

Bug class this guards: saves and downloaded language files must live under
one centrally resolved root (`Android/media/org.touhou.android/` on modern
Android: `saves/<game-id>/` and `languages/<game-id>/`), resolved by
GameStorage, migrated once from the legacy internal locations, and passed
to every engine the same way. The failure shapes being pinned out:

1. **Bypass** — a screen or activity assembling `filesDir/saves/<id>` itself
   (via a LaunchConfig relative dir) instead of asking GameStorage. One
   bypassed call site silently writes saves where the migration, the
   diagnostics, and the user-facing folder never look.
2. **Split brains** — the installer writing the language marker/overlay
   under the imported game folder while engines probe the media languages
   dir (or vice versa): the patch is installed where nothing reads it.
3. **Destructive migration** — copying legacy saves/languages with any
   delete of the source: a failed copy must never take the only copy of a
   player's saves with it.
4. **Two-arg native setters** — an engine activity still calling
   `nativeSetPaths(data, save)` leaves that engine probing the legacy
   `thpatch/` folder while installs land in `languages/`.

These are source-contract checks; runtime proof (files actually appearing
under the media dir on a device) still needs hardware. Run with:
python3 -m unittest -v scripts/test_storage_contracts.py
"""

from __future__ import annotations

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JAVA = ROOT / "android/app/src/main/java/org/touhou/android"
CPP = ROOT / "android/app/src/main/cpp"

GAME_ACTIVITIES = [
    "Th07GameActivity.java",
    "Th09GameActivity.java",
    "Th10GameActivity.java",
    "Th11GameActivity.java",
    "Th12GameActivity.java",
    "Th13GameActivity.java",
    "Th14GameActivity.java",
    "Th15GameActivity.java",
    "Th16GameActivity.java",
    "Th17GameActivity.java",
    "Th19GameActivity.java",
    "Th20GameActivity.java",
]
KOTLIN_ACTIVITIES = [
    "Th06GameActivity.kt",
    "Th075GameActivity.kt",
    "Th08GameActivity.kt",
]


def _read(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


class StorageManagerContractTest(unittest.TestCase):
    """One manager owns root resolution, layout, and migration."""

    @classmethod
    def setUpClass(cls):
        cls.text = _read(JAVA / "GameStorage.kt")

    def test_media_root_resolved_through_android_media_api(self):
        # Direct file-path access to the app's own Android/media directory
        # exists from API 29 (getExternalMediaDirs); older releases fall
        # back instead of crashing or hardcoding one version's layout.
        self.assertIn("getExternalMediaDirs", self.text)
        self.assertIn("SDK_INT", self.text)

    def test_saves_and_languages_roots_exist(self):
        self.assertIn('"saves"', self.text)
        self.assertIn('"languages"', self.text)

    def test_migration_never_deletes_legacy_copies(self):
        # Migration copies and verifies; the legacy files stay until a human
        # (or a future, separately-reviewed cleanup) removes them. A
        # recursive delete anywhere in the manager breaks that promise.
        self.assertNotIn("deleteRecursively", self.text)
        self.assertIn("migrateGame", self.text)
        self.assertIn("migrateInBackground", self.text)


class NoFilesDirSaveBypassTest(unittest.TestCase):
    """No launch/UI code may assemble a save dir from filesDir itself."""

    BYPASS = re.compile(
        r"File\(filesDir,\s*\w*\.SAVE_RELATIVE_DIR\)"
        r"|new File\(getFilesDir\(\),\s*\w*\.SAVE_RELATIVE_DIR\)"
    )

    def test_main_activity_uses_game_storage(self):
        self.assertIsNone(self.BYPASS.search(_read(JAVA / "MainActivity.kt")))

    def test_game_activities_use_game_storage(self):
        for name in GAME_ACTIVITIES + KOTLIN_ACTIVITIES:
            with self.subTest(activity=name):
                self.assertIsNone(self.BYPASS.search(_read(JAVA / name)))

    def test_registry_consults_languages_marker(self):
        text = _read(JAVA / "GameRegistry.kt")
        # Current home first, legacy marker as the pre-migration fallback.
        self.assertIn("GameStorage.languagesDir", text)
        self.assertIn("OVERLAY_DIR_NAME", text)


class InstallerLanguageHomeTest(unittest.TestCase):
    """The installer writes packs where the engines now probe."""

    @classmethod
    def setUpClass(cls):
        cls.text = _read(JAVA / "TranslationInstaller.kt")

    def test_installer_takes_a_languages_root(self):
        self.assertIn("languagesRoot", self.text)
        self.assertIn("File(languagesRoot, gameId)", self.text)


class NativeOverlayArgumentTest(unittest.TestCase):
    """Every Java engine activity passes data, save, AND overlay roots."""

    def test_java_activities_declare_three_arg_setter(self):
        for name in GAME_ACTIVITIES:
            with self.subTest(activity=name):
                text = _read(JAVA / name)
                match = re.search(r"native void nativeSetPaths\(([^)]*)\)", text)
                self.assertIsNotNone(match, f"{name} declares no nativeSetPaths")
                self.assertEqual(match.group(1).count("String"), 3)


class MigrationTriggerTest(unittest.TestCase):
    def test_main_activity_starts_migration(self):
        self.assertIn("migrateInBackground", _read(JAVA / "MainActivity.kt"))


class SaveManagerContractTest(unittest.TestCase):
    """Save Manager wiring: exports land in the media backups folder,
    imports restore validated, and nothing reads the legacy save root."""

    def test_backups_root_is_part_of_the_shared_layout(self):
        storage = _read(JAVA / "GameStorage.kt")
        self.assertIn('const val BACKUPS_DIR_NAME = "backups"', storage)
        self.assertIn("val backupsRoot: File get() = File(sharedRoot, BACKUPS_DIR_NAME)", storage)

    def test_main_activity_exports_and_restores_via_game_storage(self):
        main = _read(JAVA / "MainActivity.kt")
        # The legacy internal root must never be the export/import source:
        # engines write through the shared root since the migration.
        self.assertNotIn("SaveArchive.savesRoot(filesDir)", main)
        self.assertIn("GameStorage.savesRoot(this)", main)
        self.assertIn("GameStorage.backupsRoot(this)", main)
        # Every restore path goes through the validated restore (manifest +
        # CRC32 verification + pre-restore backup), never a blind write.
        self.assertIn("SaveArchive.restoreValidated(", main)
        self.assertNotIn("SaveArchive.restore(savesRoot()", main)

    def test_export_writes_the_media_backups_folder(self):
        main = _read(JAVA / "MainActivity.kt")
        self.assertIn("SaveArchive.archiveName(", main)
        archive = _read(JAVA / "SaveArchive.kt")
        self.assertIn('const val MANIFEST_FILE = "manifest.json"', archive)
        self.assertIn("restoreValidated(", archive)
        self.assertIn("pre-restore-$stamp.zip", archive)


if __name__ == "__main__":
    unittest.main()
