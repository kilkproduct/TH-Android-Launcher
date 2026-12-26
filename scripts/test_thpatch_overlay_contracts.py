#!/usr/bin/env python3
"""thpatch overlay wiring contracts for every engine that loads game files.

Bug class this guards (v1.4.1 language-download work): the installer writes
loose patches under `<game>/thpatch/<inner>` where `<inner>` is the files.js
path minus its `<gameId>/` prefix (e.g. `th19/title/title_logo.png` ->
`thpatch/title/title_logo.png`). An engine only uses the patch when its
reader probes that exact layout. Audit found three failure shapes:

1. **Basename-only probes** (TH09/TH10/TH11/TH12): the reader stripped the
   engine's path to its file name before probing `thpatch/`, so nested
   installs (`thpatch/data/...`) were invisible and English silently never
   loaded. Full-path probing must come first; basename stays as a fallback
   for older installs.
2. **No probe at all** (TH15/TH17/TH20): patches installed into `thpatch/`
   were never read. Each engine's asset choke point (TH15
   `ApplicationState::read`, TH17 web `read`, TH20 WASI `path_open`) must try
   the overlay for read-only opens before the game archive.
3. **Dead formats installed as if live** (Kotlin): `.jdiff` dialogue diffs
   and thcrap `.js` scripts need thcrap's hook engine, which no launcher
   engine has. The installer must classify them unsupported, skip them, and
   count them for reporting instead of writing inert files and calling the
   patch installed. `musiccmt.js` stays installable because the launcher
   converts it to the `musiccmt.txt` the engines actually read.

Already-correct engines are pinned as regression anchors: TH07 (full +
basename candidates), TH16 (`thpatch/<name>` + lowercase), TH19
(`read_asset` tries `thpatch/<rel>` before the archive).

These are source-contract checks, not an on-device language run; the
end-to-end proof still needs a device with real game data. Run with:
python3 -m unittest -v scripts/test_thpatch_overlay_contracts.py
"""

from __future__ import annotations

import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CPP = ROOT / "android/app/src/main/cpp"
JAVA = ROOT / "android/app/src/main/java/org/touhou/android"


def _read(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


class BasenameAlignmentTest(unittest.TestCase):
    """TH09/TH10/TH11/TH12 must probe the full engine path before basename."""

    def test_th09_probes_full_name_before_short_name(self):
        text = _read(CPP / "th09_android_assets.cpp")
        full_at = text.index('std::string("thpatch/") + name')
        base_at = text.index('std::string("thpatch/") + short_name')
        self.assertLess(full_at, base_at)

    def test_th10_cmake_passes_the_full_name(self):
        cmake = _read(CPP / "th10_engine.cmake")
        self.assertIn("th10_android_thpatch_size(name)", cmake)
        self.assertIn("th10_android_thpatch_read(name,", cmake)
        self.assertNotIn("th10_android_thpatch_size(base)", cmake)

    def test_th10_platform_probes_full_before_basename(self):
        text = _read(CPP / "th10_android_platform.cpp")
        full_at = text.index('"/thpatch/" + name')
        base_at = text.index('"/thpatch/" + base')
        self.assertLess(full_at, base_at)

    def test_th11_platform_probes_full_before_basename(self):
        text = _read(CPP / "th11_android_platform.cpp")
        full_at = text.index('"/thpatch/" + name')
        base_at = text.index('"/thpatch/" + base')
        self.assertLess(full_at, base_at)

    def test_th12_cmake_probes_full_name_first(self):
        cmake = _read(CPP / "th12_engine.cmake")
        self.assertIn('"thpatch/"+name', cmake)


class MissingOverlayWiringTest(unittest.TestCase):
    """TH15/TH17/TH20 must gain an overlay probe at their choke points."""

    def test_th15_cmake_patches_application_read(self):
        cmake = _read(CPP / "th15_engine.cmake")
        self.assertIn("thpatch/", cmake)
        self.assertIn("src/Application.cpp", cmake)
        self.assertIn("TH15_APP_CPP", cmake)

    def test_th17_cmake_patches_web_application_read(self):
        cmake = _read(CPP / "th17_engine.cmake")
        self.assertIn("thpatch/", cmake)
        self.assertIn("web/cpp/sdl/Application.cpp", cmake)
        self.assertIn("TH17_APP_CPP", cmake)

    def test_th20_cmake_patches_wasi_path_open(self):
        cmake = _read(CPP / "th20_engine.cmake")
        self.assertIn("thpatch/", cmake)
        self.assertIn("native/Wasi.cpp", cmake)
        self.assertIn("overlay_candidate", cmake)


class AnchorExistenceTest(unittest.TestCase):
    """The cmake anchors must exist in the fetched upstreams.

    Upstream trees are fetched (gitignored), so these skip when the tree is
    absent instead of failing a suite run that legitimately has no fetch.
    """

    def _require(self, path: Path) -> str:
        if not path.is_file():
            self.skipTest(f"upstream not fetched: {path.relative_to(ROOT)}")
        return _read(path)

    def test_th15_anchor(self):
        text = self._require(CPP / "th15-upstream/src/Application.cpp")
        self.assertIn("if(!archive_bytes.empty()){const auto entry=", text)

    def test_th17_anchor(self):
        text = self._require(
            CPP / "th17-upstream/upstream/ports/th17/web/cpp/sdl/Application.cpp"
        )
        self.assertIn("host::archive_prefetch().take(name,bytes)", text)

    def test_th20_anchor(self):
        text = self._require(CPP / "th20-upstream/native/Wasi.cpp")
        self.assertIn("const std::string host = host_path(relative);", text)


class WiredEnginesRegressionTest(unittest.TestCase):
    """Engines that already probe correctly must stay that way."""

    def test_th19_read_asset_probe(self):
        cmake = _read(CPP / "th19_engine.cmake")
        self.assertIn('"/thpatch/" + rel', cmake)

    def test_th16_archive_probe(self):
        cmake = _read(CPP / "th16_engine.cmake")
        self.assertIn('"/thpatch/" + name', cmake)

    def test_th07_dual_candidates(self):
        text = _read(CPP / "th07_android_filesystem.cpp")
        # Injected shared languages root is probed (full name, then basename)
        # ahead of the legacy <data>/thpatch/ root, same order per root.
        self.assertIn("g_overlayRoot", text)
        self.assertIn("candidates[count++] = (roots[r] / rel).lexically_normal();", text)
        self.assertIn("(roots[r] / base).lexically_normal()", text)
        self.assertIn('"games" / "th07" / "thpatch"', text)


class InstallerHonestyContractTest(unittest.TestCase):
    """Kotlin side: unsupported formats are classified, not installed."""

    def test_jdiff_and_scripts_are_classified_unsupported(self):
        plan = _read(JAVA / "ThcrapPatch.kt")
        self.assertIn("UNSUPPORTED", plan)
        self.assertIn('.endsWith(".jdiff")', plan)
        self.assertIn("musiccmt.js", plan)

    def test_installer_installs_verified_packages_into_staging(self):
        installer = _read(JAVA / "TranslationInstaller.kt")
        repository = _read(JAVA / "LanguageRepository.kt")
        self.assertIn(".lang-staging", installer)
        self.assertIn("fun installPackage(", installer)
        self.assertIn("SHA-256", installer)
        self.assertIn("truncated", installer + repository)
        self.assertIn("contentLength", installer)


if __name__ == "__main__":
    unittest.main()
