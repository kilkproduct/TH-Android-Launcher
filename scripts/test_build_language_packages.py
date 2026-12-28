#!/usr/bin/env python3
"""Tests for scripts/build_language_packages.py.

The script talks to Touhou Patch Center over HTTP in CI; here it runs
black-box against a fixture tree with the same ``<patch>/...`` layout
(``--upstream <dir>``), so the real CLI, closure resolution, CRC
verification, classification and zip determinism are all exercised
without network. Fixture integrity values are derived from the fixture
bytes with binascii.crc32 — the same oracle the script verifies against,
computed here independently of the script's own code.
"""

from __future__ import annotations

import binascii
import gzip
import hashlib
import importlib.util
import json
import subprocess
import sys
import tempfile
import time
import unittest
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPT = HERE / "build_language_packages.py"
GENERATED_AT = "2026-12-19T00:00:00Z"


def crc(data: bytes) -> int:
    return binascii.crc32(data) & 0xFFFF_FFFF


def load_module():
    spec = importlib.util.spec_from_file_location("build_language_packages", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module  # dataclasses look the module up by name
    spec.loader.exec_module(module)
    return module


def write_patch(root: Path, patch_id: str, files: dict[str, bytes],
                dependencies=(), listed=True, corrupt: set[str] = ()) -> None:
    """Write patch.js, files.js (when listed) and the payload files."""
    folder = root / patch_id
    folder.mkdir(parents=True, exist_ok=True)
    manifest = {"id": patch_id, "title": patch_id}
    if dependencies:
        manifest["dependencies"] = list(dependencies)
    (folder / "patch.js").write_text(json.dumps(manifest), encoding="utf-8")
    listing = {}
    for path, data in files.items():
        target = folder / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
        declared = crc(data) + (1 if path in corrupt else 0)
        listing[path] = [len(data), declared]
    if listed:
        (folder / "files.js").write_text(json.dumps(listing), encoding="utf-8")


def deleted_patch(root: Path, patch_id: str, deletions: dict[str, str],
                  files: dict[str, bytes] | None = None, dependencies=()) -> None:
    """A patch whose files.js deletes lower-priority files (null entries)."""
    folder = root / patch_id
    folder.mkdir(parents=True, exist_ok=True)
    manifest = {"id": patch_id, "title": patch_id}
    if dependencies:
        manifest["dependencies"] = list(dependencies)
    (folder / "patch.js").write_text(json.dumps(manifest), encoding="utf-8")
    listing: dict[str, object] = {}
    for path, data in (files or {}).items():
        target = folder / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
        listing[path] = [len(data), crc(data)]
    for path in deletions:
        listing[path] = None
    (folder / "files.js").write_text(json.dumps(listing), encoding="utf-8")


def fixture_upstream(root: Path, corrupt_title: bool = False,
                     corrupt_jdiff: bool = False,
                     corrupt_jdiff_garbage: bool = False) -> None:
    write_patch(root, "base_tsa", {"th06/base.png": b"BASE"})
    write_patch(root, "script_latin", {"th14/latin.png": b"LATIN"},
                dependencies=["base_tsa", "base_tasofro"])
    write_patch(root, "base_tasofro", {}, listed=False)
    write_patch(
        root, "lang_en",
        {
            "th06/title02.png": b"EN-TITLE",
            "th06/musiccmt.js": b'{"1":["@","T"]}',
            "th06/spells.js": b"EN-SPELLS",
            "KOUMAKYO_TL.dat": b"EN-ARCHIVE",
            "stringdefs.js": b"EN-STRINGDEFS",
            "th14/st01.msg": b"EN-ST01",
            "th14/st01.msg.jdiff": b"DIFF",
            "th20/spells.js": b"EN-T20",
            "th06/msg1.dat.jdiff": (
                b'{"0":{"0_0":{"lines":["hi"]}}}'
                if corrupt_jdiff
                else b"NOTJSON"
                if corrupt_jdiff_garbage
                else b"DIFF06"
            ),
        },
        dependencies=["nmlgc/base_tsa", "nmlgc/script_latin"],
        corrupt=(
            ({"th06/title02.png"} if corrupt_title else set())
            | ({"th06/msg1.dat.jdiff"} if corrupt_jdiff or corrupt_jdiff_garbage else set())
        ),
    )
    deleted_patch(
        root, "lang_fr",
        deletions={"th06/musiccmt.js": "deleted in French stacking"},
        files={"th06/title02.png": b"FR-TITLE"},
        dependencies=["lang_en"],
    )
    write_patch(
        root, "lang_pt",
        {"th15/st01.msg.jdiff": b"PTDIFF", "th06/title02.png": b"PT-TITLE"},
        dependencies=["nmlgc/base_tsa"],
    )


def run_script(upstream: Path, out: Path, *extra: str) -> subprocess.CompletedProcess:
    return subprocess.run(
        [sys.executable, str(SCRIPT), "--upstream", str(upstream),
         "--out", str(out), "--generated-at", GENERATED_AT, *extra],
        capture_output=True, text=True, timeout=120,
    )


def read_manifest(out: Path) -> dict:
    return json.loads((out / "manifest.json").read_text(encoding="utf-8"))


def language(manifest: dict, code: str) -> dict:
    return next(entry for entry in manifest["languages"] if entry["code"] == code)


def zip_entries(path: Path) -> dict[str, bytes]:
    with zipfile.ZipFile(path) as archive:
        return {name: archive.read(name) for name in archive.namelist()}


class PackagingBuildTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.upstream = self.root / "upstream"
        fixture_upstream(self.upstream)
        self.out = self.root / "out"
        result = run_script(self.upstream, self.out, "--languages", "en,fr,pt")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.manifest = read_manifest(self.out)

    def test_manifest_schema_and_catalogue(self) -> None:
        self.assertEqual(self.manifest["schema"], 1)
        self.assertEqual(self.manifest["status"], "published")
        self.assertEqual(len(self.manifest["languages"]), 16)
        self.assertEqual(self.manifest["languages"][0]["code"], "lang_en")
        self.assertIn("Touhou Patch Center", self.manifest["source"]["name"])

    def test_english_th06_package_merges_dependencies(self) -> None:
        pkg = language(self.manifest, "lang_en")["games"]["th06"]
        self.assertEqual(pkg["files"], 7)
        self.assertEqual(pkg["verbatim"], 4)
        self.assertEqual(pkg["diff"], 1)
        self.assertEqual(pkg["unsupported"], 2)
        self.assertEqual(
            pkg["patches"],
            ["nmlgc/base_tsa", "nmlgc/base_tasofro", "nmlgc/script_latin", "lang_en"],
        )
        entries = zip_entries(self.out / pkg["file"])
        self.assertEqual(entries["th06/base.png"], b"BASE")          # from base_tsa
        self.assertEqual(entries["th06/title02.png"], b"EN-TITLE")   # root patch wins
        self.assertEqual(entries["KOUMAKYO_TL.dat"], b"EN-ARCHIVE")
        self.assertEqual(entries["th06/msg1.dat.jdiff"], b"DIFF06")  # dialogue diff packaged

    def test_english_th14_package_counts(self) -> None:
        pkg = language(self.manifest, "lang_en")["games"]["th14"]
        self.assertEqual((pkg["files"], pkg["verbatim"], pkg["diff"],
                          pkg["unsupported"]), (4, 2, 1, 1))
        entries = zip_entries(self.out / pkg["file"])
        self.assertEqual(entries["th14/latin.png"], b"LATIN")        # via script_latin
        self.assertEqual(entries["th14/st01.msg"], b"EN-ST01")

    def test_scripts_only_package_is_still_listed(self) -> None:
        pkg = language(self.manifest, "lang_en")["games"]["th20"]
        self.assertEqual(pkg["verbatim"], 0)
        self.assertGreater(pkg["unsupported"], 0)
        self.assertGreater(pkg["files"], 0)

    def test_no_package_when_upstream_ships_nothing_for_a_game(self) -> None:
        notice = language(self.manifest, "lang_en")["games"]
        self.assertNotIn("th07", notice)
        self.assertNotIn("th08", notice)  # native pack, never packaged

    def test_french_overrides_and_deletion_wins(self) -> None:
        pkg = language(self.manifest, "lang_fr")["games"]["th06"]
        entries = zip_entries(self.out / pkg["file"])
        self.assertEqual(entries["th06/title02.png"], b"FR-TITLE")   # fr overrides en
        self.assertNotIn("th06/musiccmt.js", entries)                # fr files.js deletes it
        self.assertEqual(entries["th06/base.png"], b"BASE")          # transitive base stays
        self.assertEqual(pkg["patches"][-1], "lang_fr")
        self.assertIn("lang_en", pkg["patches"])

    def test_jdiff_only_package_holds_only_the_diff(self) -> None:
        pkg = language(self.manifest, "lang_pt")["games"]["th15"]
        self.assertEqual((pkg["files"], pkg["verbatim"], pkg["diff"]), (1, 0, 1))
        self.assertEqual(zip_entries(self.out / pkg["file"]),
                         {"th15/st01.msg.jdiff": b"PTDIFF"})
        self.assertEqual(pkg["patches"], ["nmlgc/base_tsa", "lang_pt"])

    def test_every_package_hash_and_size_matches_disk(self) -> None:
        for entry in self.manifest["languages"]:
            for game, pkg in entry["games"].items():
                data = (self.out / pkg["file"]).read_bytes()
                self.assertEqual(pkg["sha256"], hashlib.sha256(data).hexdigest(),
                                 f"{entry['code']}/{game}")
                self.assertEqual(pkg["sizeBytes"], len(data), f"{entry['code']}/{game}")
                self.assertEqual(pkg["file"], f"{entry['code']}-{game}.zip")

    def test_build_is_deterministic(self) -> None:
        out2 = self.root / "out2"
        result = run_script(self.upstream, out2, "--languages", "en,fr,pt")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.out / "manifest.json").read_bytes(),
                         (out2 / "manifest.json").read_bytes())
        for entry in self.manifest["languages"]:
            for pkg in entry["games"].values():
                self.assertEqual((self.out / pkg["file"]).read_bytes(),
                                 (out2 / pkg["file"]).read_bytes(), pkg["file"])


class CorruptionTest(unittest.TestCase):
    def test_jdiff_crc_drift_is_accepted_with_warning(self) -> None:
        # Upstream files.js CRCs for dialogue diffs can drift from the
        # served bytes (observed on lang_en/th07/msg7.dat.jdiff); a
        # well-formed JSON diff still ships, with a warning.
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            upstream = root / "upstream"
            fixture_upstream(upstream, corrupt_jdiff=True)
            result = run_script(upstream, root / "out", "--languages", "en")
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("warning", result.stdout)
            self.assertIn("th06/msg1.dat.jdiff", result.stdout)
            entries = zip_entries(root / "out" / "lang_en-th06.zip")
            self.assertEqual(
                entries["th06/msg1.dat.jdiff"],
                b'{"0":{"0_0":{"lines":["hi"]}}}',
            )

    def test_malformed_jdiff_crc_drift_still_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            upstream = root / "upstream"
            fixture_upstream(upstream, corrupt_jdiff_garbage=True)
            result = run_script(upstream, root / "out", "--languages", "en")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("Checksum mismatch", result.stderr)
            self.assertIn("th06/msg1.dat.jdiff", result.stderr)

    def test_crc_mismatch_fails_the_build_loudly(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            upstream = root / "upstream"
            fixture_upstream(upstream, corrupt_title=True)
            result = run_script(upstream, root / "out", "--languages", "en")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("Checksum mismatch", result.stderr)
            self.assertIn("th06/title02.png", result.stderr)


class CatalogueOnlyTest(unittest.TestCase):
    def test_catalogue_only_downloads_nothing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            empty = root / "empty"
            empty.mkdir()
            out = root / "out"
            result = run_script(empty, out, "--catalogue-only")
            self.assertEqual(result.returncode, 0, result.stderr)
            manifest = read_manifest(out)
            self.assertEqual(manifest["status"], "catalogue")
            self.assertEqual(len(manifest["languages"]), 16)
            self.assertTrue(all(e["games"] == {} for e in manifest["languages"]))
            self.assertEqual(list(out.glob("*.zip")), [])


class ClassifierTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.module = load_module()

    def test_musiccmt_convertible_only_on_th06_th07(self) -> None:
        classify = self.module.classify
        self.assertEqual(classify("th06", "th06/musiccmt.js"), "verbatim")
        self.assertEqual(classify("th07", "th07/musiccmt.js"), "verbatim")
        self.assertEqual(classify("th14", "th14/musiccmt.js"), "unsupported")
        self.assertEqual(classify("th20", "th20/musiccmt.js"), "unsupported")

    def test_archive_roles_only_for_th06(self) -> None:
        classify = self.module.classify
        self.assertEqual(classify("th06", "KOUMAKYO_TL.dat"), "verbatim")
        self.assertIsNone(classify("th14", "KOUMAKYO_TL.dat"))

    def test_shared_stringdefs_is_unsupported_everywhere(self) -> None:
        self.assertEqual(self.module.classify("th06", "stringdefs.js"), "unsupported")
        self.assertEqual(self.module.classify("th20", "stringdefs.js"), "unsupported")

    def test_other_games_and_unsafe_paths_are_ignored(self) -> None:
        classify = self.module.classify
        self.assertIsNone(classify("th06", "th14/st01.msg"))
        self.assertIsNone(classify("th06", "../evil.png"))
        self.assertIsNone(classify("th06", "th06/../evil.png"))
        self.assertIsNone(classify("th06", "th06\\title.png"))
        self.assertIsNone(classify("th06", "patch.js"))

    def test_jdiff_and_verbatim_kinds(self) -> None:
        classify = self.module.classify
        self.assertEqual(classify("th06", "th06/msg1.dat.jdiff"), "diff")
        self.assertEqual(classify("th10", "th10/st01.msg.jdiff"), "diff")
        self.assertEqual(classify("th10", "th10/e01.msg.jdiff"), "diff")
        self.assertEqual(classify("th06", "th06/end1.end.jdiff"), "diff")
        self.assertEqual(classify("th10", "th10/text.anm.jdiff"), "unsupported")
        self.assertEqual(classify("th10", "th10/ecl1.ecl.jdiff"), "unsupported")
        self.assertEqual(classify("th06", "th06/notes.txt"), "verbatim")
        self.assertEqual(classify("th10", "th10/img.png"), "verbatim")

    def test_empty_zip_is_a_valid_empty_archive(self) -> None:
        data = self.module.deterministic_zip({})
        self.assertEqual(len(data), 22)
        self.assertTrue(data.startswith(b"PK\x05\x06"))


class HttpSourceLocationsTest(unittest.TestCase):
    """Mirror URLs are <mirror-root>/<repo>/<patch>/ - regression guard
    for the doubled-segment bug (nmlgc/nmlgc) that made the mirror 404."""

    def test_foreign_repos_resolve_on_the_mirror_first(self) -> None:
        module = load_module()
        source = module.HttpSource("https://srv.example", "https://mirrors.example")
        self.assertEqual(
            source.locations("nmlgc", "base_tsa")[0],
            "https://mirrors.example/nmlgc/base_tsa/")
        self.assertEqual(
            source.locations("TRDario", "unvertical")[0],
            "https://mirrors.example/TRDario/unvertical/")

    def test_thpatch_packs_stay_canonical_on_the_patch_server(self) -> None:
        module = load_module()
        source = module.HttpSource("https://srv.example", "https://mirrors.example")
        self.assertEqual(source.locations("", "lang_en")[0], "https://srv.example/lang_en/")
        self.assertEqual(source.locations("thpatch", "lang_en")[0],
                         "https://srv.example/lang_en/")


class DiskCacheTest(unittest.TestCase):
    """CI persists verified payloads between runs; hits are re-verified."""

    def test_second_build_reads_no_payloads(self) -> None:
        module = load_module()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            upstream = root / "upstream"
            fixture_upstream(upstream)
            cache_dir = root / "cache"
            first = module.build(module.LocalSource(upstream), root / "out1",
                                 [("lang_en", "en", "English")], ["th06"], GENERATED_AT,
                                 disk_cache_dir=cache_dir)
            self.assertTrue(any(cache_dir.iterdir()))

            class PayloadRefusingSource(module.LocalSource):
                def read(self, locator):
                    if not (locator.endswith("patch.js") or locator.endswith("files.js")):
                        raise module.FetchError("payload reads disabled", status=404)
                    return super().read(locator)

            second = module.build(PayloadRefusingSource(upstream), root / "out2",
                                  [("lang_en", "en", "English")], ["th06"], GENERATED_AT,
                                  disk_cache_dir=cache_dir)
            self.assertEqual(first, second)

    def test_tampered_cache_entry_is_refetched(self) -> None:
        module = load_module()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            upstream = root / "upstream"
            fixture_upstream(upstream)
            cache_dir = root / "cache"
            first = module.build(module.LocalSource(upstream), root / "out1",
                                 [("lang_en", "en", "English")], ["th06"], GENERATED_AT,
                                 disk_cache_dir=cache_dir)
            for entry in cache_dir.iterdir():
                entry.write_bytes(b"tampered")
            second = module.build(module.LocalSource(upstream), root / "out2",
                                  [("lang_en", "en", "English")], ["th06"], GENERATED_AT,
                                  disk_cache_dir=cache_dir)
            self.assertEqual(first, second)


class ByteCacheTest(unittest.TestCase):
    """Shared dependency files are downloaded once across languages (via the verified disk cache)."""

    def test_shared_files_read_once_and_mismatch_retried_thrice(self) -> None:
        module = load_module()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            upstream = root / "upstream"
            fixture_upstream(upstream)
            source = module.LocalSource(upstream)
            module.build(source, root / "out",
                         [("lang_en", "en", "English"), ("lang_fr", "fr", "French")],
                         ["th06"], GENERATED_AT,
                         disk_cache_dir=root / "cache")
            title_reads = [r for r in source.reads if r.endswith("lang_en/th06/title02.png")]
            self.assertEqual(len(title_reads), 1)  # fr reuses the en download

            corrupt = root / "corrupt"
            fixture_upstream(corrupt, corrupt_title=True)
            bad_source = module.LocalSource(corrupt)
            with self.assertRaises(module.BuildError):
                module.build(bad_source, root / "out2",
                             [("lang_en", "en", "English")], ["th06"], GENERATED_AT)
            attempts = [r for r in bad_source.reads if r.endswith("title02.png")]
            self.assertEqual(len(attempts), 3)  # MAX_ATTEMPTS, then the build fails


class GzipUnwrapTest(unittest.TestCase):
    """A proxy that gzips unasked must not feed binary garbage downstream."""

    def test_gzipped_body_is_unwrapped(self) -> None:
        module = load_module()
        payload = gzip.compress(b'{"id": "patch"}')

        class FakeResponse:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self, _n=-1):
                if getattr(self, "_done", False):
                    return b""
                self._done = True
                return payload

        original = module.urllib.request.urlopen
        module.urllib.request.urlopen = lambda req, timeout=None: FakeResponse()
        try:
            body = module.HttpSource(
                "https://srv.example", "https://mirror.example"
            ).read("https://mirror.example/x/patch.js")
        finally:
            module.urllib.request.urlopen = original
        self.assertEqual(body, b'{"id": "patch"}')


class PacerTest(unittest.TestCase):
    """Request starts are spaced out (upstream refuses bursts)."""

    def test_waits_are_spaced_by_the_interval(self) -> None:
        module = load_module()
        pacer = module._Pacer(0.05)
        start = time.monotonic()
        for _ in range(4):
            pacer.wait()
        elapsed = time.monotonic() - start
        # 4 waits at 0.05 spacing: the last starts >= 0.15s after the first.
        self.assertGreaterEqual(elapsed, 0.12)


class UrlQuotingTest(unittest.TestCase):
    """Upstream filenames contain spaces/non-ASCII; http.client rejects
    raw ones (this took down lang_ko in live CI)."""

    def test_request_url_is_percent_encoded(self) -> None:
        module = load_module()
        captured = {}

        class FakeResponse:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self, _n=-1):
                if getattr(self, "_done", False):
                    return b""
                self._done = True
                return b"ok"

        def fake_urlopen(request, timeout=None):
            captured["url"] = request.full_url
            return FakeResponse()

        original = module.urllib.request.urlopen
        module.urllib.request.urlopen = fake_urlopen
        try:
            body = module.HttpSource(
                "https://srv.example", "https://mirror.example"
            ).read("https://srv.example/lang_ko/th07/omake (체험판).txt")
        finally:
            module.urllib.request.urlopen = original
        self.assertEqual(body, b"ok")
        self.assertIn("%20", captured["url"])
        self.assertNotIn(" ", captured["url"])
        self.assertIn("%EC%B2%B4", captured["url"])  # 체, UTF-8 encoded


class LoadPatchResilienceTest(unittest.TestCase):
    """Transient upstream refusals must not masquerade as missing patches."""

    def test_retryable_statuses(self) -> None:
        module = load_module()
        for status, expected in [(None, True), (403, True), (408, True),
                                 (429, True), (500, True), (503, True),
                                 (400, False), (404, False)]:
            self.assertEqual(module.FetchError("x", status=status).retryable,
                             expected, f"status={status}")

    def test_second_sweep_finds_patch_after_transient_refusals(self) -> None:
        module = load_module()
        import unittest.mock as mock

        class RefusingThenServing:
            """403s the first sweep, then serves patch.js + files.js."""

            def __init__(self):
                self.patch_reads = 0

            def locations(self, repo, patch_id):
                return ["https://mirror.example/repo/patch/"]

            def read(self, locator):
                if locator.endswith("patch.js"):
                    self.patch_reads += 1
                    if self.patch_reads == 1:
                        raise module.FetchError("HTTP 403 (simulated)", status=403)
                    return b'{"id": "patch", "title": "Patch"}'
                if locator.endswith("files.js"):
                    return b'{"th06/a.png": 305419896}'
                raise module.FetchError("unexpected locator", status=404)

        source = RefusingThenServing()
        with mock.patch.object(module.time, "sleep", lambda *_a: None):
            patch = module.load_patch(source, "repo", "patch", {})
        self.assertIsNotNone(patch)
        self.assertEqual(patch.files["th06/a.png"].crc32, 305419896)
        self.assertEqual(source.patch_reads, 2)  # refused once, served on sweep 2


class LoadPatchErrorReportingTest(unittest.TestCase):
    """The canonical location's failure must headline the error."""

    def test_first_location_error_leads_the_message(self) -> None:
        module = load_module()
        import unittest.mock as mock

        class RefusingSource:
            def locations(self, repo, patch_id):
                return ["https://mirror.example/r/p/", "https://srv.example/p/"]

            def read(self, locator):
                if locator.startswith("https://mirror.example"):
                    raise module.FetchError("HTTP 403 (rate limited)", status=403)
                raise module.FetchError("HTTP 404", status=404)

        with mock.patch.object(module.time, "sleep", lambda *_a: None):
            with self.assertRaises(module.BuildError) as ctx:
                module.load_patch(RefusingSource(), "r", "p", {})
        message = str(ctx.exception)
        self.assertIn("403", message)
        self.assertLess(message.index("403"), message.index("404"))
        self.assertIn("not found on any upstream location", message)


class GarbageResponseTest(unittest.TestCase):
    """An HTTP 200 with a non-JSON body (rate-limit page, spliced reply)
    must not kill the build: retry the location, then fall through."""

    def test_garbage_files_js_is_retried_then_build_succeeds(self) -> None:
        module = load_module()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            upstream = root / "upstream"
            fixture_upstream(upstream)

            class FlakySource(module.LocalSource):
                def __init__(self, *a, **kw):
                    super().__init__(*a, **kw)
                    self.garbaged = False

                def read(self, locator):
                    if locator.endswith("lang_en/files.js") and not self.garbaged:
                        self.garbaged = True
                        return b"<html>rate limited</html>"
                    return super().read(locator)

            source = FlakySource(upstream)
            manifest = module.build(source, root / "out",
                                    [("lang_en", "en", "English")],
                                    ["th06"], GENERATED_AT)
            self.assertTrue(source.garbaged)  # the flake really fired
            self.assertIn("th06", language(manifest, "lang_en")["games"])

    def test_garbage_patch_js_falls_through_to_next_location(self) -> None:
        module = load_module()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            upstream = root / "upstream"
            mirror = root / "mirror"
            write_patch(upstream, "lang_pl", {"th06/title02.png": b"PL-TITLE"},
                        dependencies=["nmlgc/base_tsa"])
            write_patch(upstream, "base_tsa", {"th06/base.png": b"BASE"})
            # Mirror-first location serves garbage patch.js; the flat
            # patch-server copy is good and must be used instead.
            garbage_dir = mirror / "nmlgc" / "base_tsa"
            garbage_dir.mkdir(parents=True)
            (garbage_dir / "patch.js").write_bytes(b"not json at all")
            source = module.make_source(str(upstream), str(mirror))
            manifest = module.build(source, root / "out",
                                    [("lang_pl", "pl", "Polish")],
                                    ["th06"], GENERATED_AT)
            entries = zip_entries(root / "out" / "lang_pl-th06.zip")
            self.assertEqual(entries["th06/base.png"], b"BASE")
            self.assertEqual(entries["th06/title02.png"], b"PL-TITLE")


class ForeignRepoDepTest(unittest.TestCase):
    """Deps from third-party repos (lang_pl -> TRDario/unvertical) live on
    the mirror under <repo>/<patch>/, not on the patch server."""

    def test_foreign_repo_dependency_resolves_from_mirror(self) -> None:
        module = load_module()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            upstream = root / "upstream"
            mirror = root / "mirror"
            write_patch(upstream, "lang_pl",
                        {"th06/title02.png": b"XX-TITLE"},
                        dependencies=["TRDario/unvertical"])
            # The dep exists ONLY at mirror/TRDario/unvertical/.
            write_patch(mirror / "TRDario", "unvertical",
                        {"th06/fix.png": b"MIRROR-FIX"})
            source = module.make_source(str(upstream), str(mirror))
            manifest = module.build(source, root / "out",
                                    [("lang_pl", "pl", "Polish")],
                                    ["th06"], GENERATED_AT)
            entries = zip_entries(root / "out" / "lang_pl-th06.zip")
            self.assertEqual(entries["th06/title02.png"], b"XX-TITLE")
            self.assertEqual(entries["th06/fix.png"], b"MIRROR-FIX")
            patches = language(manifest, "lang_pl")["games"]["th06"]["patches"]
            self.assertIn("TRDario/unvertical", patches)


class DownloadEconomyTest(unittest.TestCase):
    """Only paths no packaging game claims are skipped before fetch."""

    def test_jdiff_payloads_are_downloaded_and_counted_as_diff(self) -> None:
        module = load_module()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            upstream = root / "upstream"
            fixture_upstream(upstream)
            source = module.LocalSource(upstream)
            manifest = module.build(source, root / "out",
                         [("lang_en", "en", "English")],
                         ["th06", "th14"], GENERATED_AT)
            jdiff_reads = sorted(r for r in source.reads if r.endswith(".jdiff"))
            self.assertEqual(len(jdiff_reads), 2)
            self.assertTrue(any(r.endswith("lang_en/th06/msg1.dat.jdiff") for r in jdiff_reads))
            self.assertTrue(any(r.endswith("lang_en/th14/st01.msg.jdiff") for r in jdiff_reads))
            # ...and the manifest counts them as packaged dialogue diffs.
            en = language(manifest, "lang_en")
            self.assertEqual(en["games"]["th14"]["diff"], 1)
            self.assertEqual(en["games"]["th06"]["diff"], 1)


if __name__ == "__main__":
    unittest.main()
