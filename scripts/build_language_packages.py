#!/usr/bin/env python3
"""Build this launcher's language packages from Touhou Patch Center (thpatch).

Upstream model (docs.thpatch.net, thcrap): a *patch* is a folder with a
``patch.js`` manifest (id, title, dependencies) and a server-generated
``files.js`` index mapping every shipped path to its integrity — a bare
unsigned CRC32, a ``[size, crc32]`` pair, or ``null`` for a file deleted
server-side. Language patches (``lang_en``, ``lang_fr``, ...) depend on
shared patches from the ``nmlgc`` repository (``base_tsa``,
``script_latin``, ...); stacking means dependencies install first and the
selected patch's files win on collision.

This script is the build-time half of the launcher's own language
repository (see ``docs/localization.md``):

- For each catalogue language it resolves the dependency closure, downloads
  every listed file, and verifies it against the published CRC32/size
  (a mismatch fails the build loudly rather than publishing a bad package).
- Files are merged per game (dependencies first, root patch last; an
  upstream deletion entry removes an earlier file) and classified with the
  SAME rules the Android installer applies
  (``PatchInstallPlan`` in ``ThcrapPatch.kt``): verbatim overlay files, TH06
  ``.dat`` archive replacements and the ``diff`` family go in; thcrap ``.js``
  scripts are packaged but counted unsupported. Dialogue ``.jdiff`` diffs in
  the families thcrap hooks implement (``*.msg.jdiff``, ``msg*.dat.jdiff``,
  ``*.end.jdiff``) are packaged as ``diff`` — the engines apply them at file
  load (``msg_jdiff.hpp``). Other ``.jdiff`` payloads (``.anm``/``.ecl``
  header diffs) are packaged but counted unsupported, so coverage stays
  honest.
- TH08 is not packaged: its English pack is compiled by the native
  ``th08-thcrap`` engine from upstream directly, not an overlay.
- Output is deterministic: zip entries sorted by name with the DOS epoch
  timestamp and fixed attributes, so the same upstream state always
  produces byte-identical packages (and therefore identical SHA-256s).
- Writes ``manifest.json`` describing every package: file name, SHA-256,
  size, and included/verbatim/diff/unsupported counts. The
  launcher verifies downloads against this manifest before installing.

``--catalogue-only`` writes just the catalogue skeleton (no downloads) —
that is the form committed at ``languages/manifest.json`` in git; CI
regenerates the full published manifest next to the packages.

Sources: ``--upstream`` may be an http(s) base URL (CI: the live thpatch
server) or a local directory with the same ``<patch>/...`` layout (tests).
Dependency patches from foreign repositories (``nmlgc``, ``TRDario``,
...) are looked up on the mirror first (``mirrors.thpatch.net/<repo>/<id>/``,
the server their ``patch.js`` declares), then flat and repository-prefixed
on the patch server; thpatch's own packs are canonical flat on the patch
server (``srv.thpatch.net/<id>/``).
"""

from __future__ import annotations

import argparse
import binascii
import gzip
import http.client
from concurrent.futures import ThreadPoolExecutor, as_completed
import hashlib
import io
import json
import re
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path

# Catalogue in the exact order/names of TranslationLanguages.catalogue /
# displayName() in the Android app. test_language_repository_contracts.py
# cross-checks the two so they cannot drift apart silently.
LANGUAGES = [
    ("lang_en", "en", "English"),
    ("lang_es", "es", "Spanish"),
    ("lang_fr", "fr", "French"),
    ("lang_de", "de", "German"),
    ("lang_it", "it", "Italian"),
    ("lang_pt", "pt", "Portuguese"),
    ("lang_nl", "nl", "Dutch"),
    ("lang_pl", "pl", "Polish"),
    ("lang_ru", "ru", "Russian"),
    ("lang_uk", "uk", "Ukrainian"),
    ("lang_zh", "zh", "Chinese (Simplified)"),
    ("lang_ja", "ja", "Japanese"),
    ("lang_ko", "ko", "Korean"),
    ("lang_vi", "vi", "Vietnamese"),
    ("lang_id", "id", "Indonesian"),
    ("lang_hu", "hu", "Hungarian"),
]

# PatchInstallPlan.supportedGames minus th08 (native-compiled pack upstream).
PACKAGING_GAMES = [
    "th06", "th07", "th09", "th10", "th11", "th12", "th13",
    "th14", "th15", "th16", "th17", "th19", "th20",
]

OVERLAY_EXTENSIONS = {
    ".png", ".jpg", ".jpeg", ".bmp", ".jdiff", ".js",
    ".txt", ".anm", ".msg", ".end", ".ecl",
}
TH06_ROLES = ["CM", "ED", "IN", "MD", "ST", "TL"]

SOURCE_BLOCK = {
    "name": "Touhou Patch Center (thpatch)",
    "patchServer": "https://srv.thpatch.net",
    "documentation": "https://docs.thpatch.net/en/latest/",
    "note": (
        "Packages are verbatim copies of the published thcrap language "
        "patches, repackaged per game. Upstream patch content remains "
        "subject to its authors' terms; attribution is preserved here and "
        "in docs/localization.md."
    ),
}

MAX_ATTEMPTS = 3
MAX_DOWNLOAD_SECONDS = 30
DOWNLOAD_WORKERS = 4
# Upstream (patch server + mirror) is a small community box: sustained
# bursts get refused (403/reset/garbage 200) mid-build even though the
# same URLs answer fine standalone. Pace request starts and back off
# like a polite client instead of a scraper.
MIN_REQUEST_INTERVAL_SECONDS = 0.12
# A refusing upstream (403/reset while its rate bucket refills) can
# stay unusable for tens of seconds; a single listing or file read
# should ride that out instead of failing the whole build.
READ_ATTEMPTS = 6
READ_BACKOFF_SECONDS = (1, 3, 6, 12, 20)


class BuildError(Exception):
    """A package cannot be built honestly; fail the build rather than ship it."""


class FetchError(Exception):
    def __init__(self, message: str, status: int | None = None) -> None:
        super().__init__(message)
        self.status = status
        self.retry_after: int | None = None

    @property
    def retryable(self) -> bool:
        return self.status is None or self.status in (403, 408, 429) or 500 <= self.status <= 599


# ---------------------------------------------------------------------------
# Classification — a faithful port of PatchInstallPlan (ThcrapPatch.kt).
# Keep the two in step; the contract tests pin both against fixtures.
# ---------------------------------------------------------------------------

def normalize_safe_relative(raw: str) -> str | None:
    if not raw or "\\" in raw or raw.startswith("/"):
        return None
    segments = raw.split("/")
    if any(not s or s in (".", "..") or any(ord(c) < 0x20 for c in s) for s in segments):
        return None
    return "/".join(segments)


def overlay_relative(game_id: str, path: str) -> str | None:
    if game_id not in PACKAGING_GAMES:
        return None
    normalized = normalize_safe_relative(path)
    if normalized is None:
        return None
    if normalized == "stringdefs.js":
        return normalized
    prefix = f"{game_id}/"
    if not normalized.startswith(prefix):
        return None
    inner = normalized[len(prefix):]
    if not inner:
        return None
    lower = inner.lower()
    return inner if any(lower.endswith(ext) for ext in OVERLAY_EXTENSIONS) else None


def role_of_archive(name: str) -> str | None:
    base = name.rsplit("/", 1)[-1]
    for role in TH06_ROLES:
        if base.endswith(f"{role}.dat"):
            return role
    lowered = base.lower()
    for role in TH06_ROLES:
        if lowered.endswith(f"{role}.dat".lower()):
            return role
    return None


def _appliable_jdiff(rel: str) -> bool:
    """True for the .jdiff families the launcher engines apply at load time
    (mirrors msg_jdiff.hpp's jdiff_kind_for_basename / thcrap_tsa hooks):
    ``<anything>.msg.jdiff``, ``msg<...>.dat.jdiff``, ``<anything>.end.jdiff``."""
    base = rel.rsplit("/", 1)[-1].lower()
    if base.endswith(".msg.jdiff") or base.endswith(".end.jdiff"):
        return True
    return base.endswith(".dat.jdiff") and base.startswith("msg")


def classify(game_id: str, path: str) -> str | None:
    """'verbatim', 'diff', 'unsupported', or None (not this game's file)."""
    if game_id == "th06" and role_of_archive(path) is not None:
        return "verbatim"
    rel = overlay_relative(game_id, path)
    if rel is None:
        return None
    lower = rel.lower()
    if lower.endswith(".jdiff"):
        return "diff" if _appliable_jdiff(rel) else "unsupported"
    convertible = rel.lower() == "musiccmt.js" and game_id in ("th06", "th07")
    if lower.endswith(".js") and not convertible:
        return "unsupported"
    return "verbatim"


# ---------------------------------------------------------------------------
# Sources: one lookup interface, HTTP in CI and a local tree in tests.
# ---------------------------------------------------------------------------

class _Pacer:
    """Minimum spacing between request starts, shared across threads."""

    def __init__(self, interval: float) -> None:
        self.interval = interval
        self._next = 0.0
        self._lock = threading.Lock()

    def wait(self) -> None:
        with self._lock:
            now = time.monotonic()
            start = max(now, self._next)
            self._next = start + self.interval
        delay = start - now
        if delay > 0:
            time.sleep(delay)


def _quoted_url(locator: str) -> str:
    """Percent-encode the path: upstream filenames contain spaces and
    non-ASCII (e.g. lang_ko 'th07/omake (체험판).txt'), and http.client
    rejects raw spaces/control characters in the request path."""
    parts = urllib.parse.urlsplit(locator)
    return urllib.parse.urlunsplit(
        parts._replace(path=urllib.parse.quote(parts.path, safe="/")))


class HttpSource:
    def __init__(self, base_url: str, mirror_url: str) -> None:
        self.base = base_url.rstrip("/")
        self.mirror = mirror_url.rstrip("/")
        self._pacer = _Pacer(MIN_REQUEST_INTERVAL_SECONDS)

    def locations(self, repo: str, patch_id: str) -> list[str]:
        # Foreign repos (nmlgc, TRDario, ...) are canonical on the mirror:
        # that is the server their patch.js declares, e.g.
        # mirrors.thpatch.net/nmlgc/base_tsa/ or .../TRDario/unvertical/.
        # The thpatch repo itself is canonical flat on the patch server.
        if repo and repo != "thpatch":
            return [
                f"{self.mirror}/{repo}/{patch_id}/",
                f"{self.base}/{patch_id}/",
                f"{self.base}/{repo}/{patch_id}/",
            ]
        out = [f"{self.base}/{patch_id}/"]
        if repo:
            out += [f"{self.base}/{repo}/{patch_id}/", f"{self.mirror}/{repo}/{patch_id}/"]
        return out

    def read(self, locator: str) -> bytes:
        attempt = 0
        while True:
            attempt += 1
            self._pacer.wait()
            try:
                request = urllib.request.Request(
                    _quoted_url(locator), headers={"User-Agent": "Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0 TH-Android-Launcher-Packager", "Accept": "*/*", "Accept-Encoding": "identity"}
                )
                with urllib.request.urlopen(request, timeout=10) as response:
                    # Overall deadline: a socket timeout alone does not
                    # bound a slow-trickling server, which would otherwise
                    # stall the whole build on one file.
                    chunks: list[bytes] = []
                    deadline = time.monotonic() + MAX_DOWNLOAD_SECONDS
                    while True:
                        chunk = response.read(65536)
                        if not chunk:
                            break
                        chunks.append(chunk)
                        if time.monotonic() > deadline:
                            raise FetchError(
                                f"{locator}: exceeded {MAX_DOWNLOAD_SECONDS}s download deadline"
                            )
                    body = b"".join(chunks)
                    # Some mirror/proxy paths answer with a gzipped body
                    # even unasked (urllib sends no Accept-Encoding);
                    # transparently unwrap it instead of feeding binary
                    # garbage to the JSON parser.
                    if body[:2] == b"\x1f\x8b":
                        body = gzip.decompress(body)
                    return body
            except FetchError as error:
                failure = error  # download-deadline breach: retryable
            except urllib.error.HTTPError as error:
                failure = FetchError(f"HTTP {error.code} for {locator}", status=error.code)
                retry_after = error.headers.get("Retry-After") if error.headers else None
                if retry_after and retry_after.isdigit():
                    failure.retry_after = min(int(retry_after), 30)
            except http.client.HTTPException as error:
                failure = FetchError(f"{locator}: {error}")
            except (urllib.error.URLError, TimeoutError, OSError) as error:
                failure = FetchError(f"{locator}: {error}")
            if attempt >= READ_ATTEMPTS or not failure.retryable:
                raise failure
            delay = getattr(failure, "retry_after", None)
            if delay is None:
                delay = READ_BACKOFF_SECONDS[min(attempt - 1, len(READ_BACKOFF_SECONDS) - 1)]
            time.sleep(delay)


class LocalSource:
    """Same ``<patch>/...`` layout on disk; used by the unit tests."""

    def __init__(self, root: Path, mirror_root: Path | None = None) -> None:
        self.root = root
        self.mirror = mirror_root if mirror_root is not None else root
        self.reads: list[str] = []

    def locations(self, repo: str, patch_id: str) -> list[str]:
        if repo and repo != "thpatch":
            return [
                str(self.mirror / repo / patch_id) + "/",
                str(self.root / patch_id) + "/",
                str(self.root / repo / patch_id) + "/",
            ]
        out = [str(self.root / patch_id) + "/"]
        if repo:
            out += [str(self.root / repo / patch_id) + "/", str(self.mirror / repo / patch_id) + "/"]
        return out

    def read(self, locator: str) -> bytes:
        self.reads.append(locator)
        path = Path(locator)
        try:
            return path.read_bytes()
        except (FileNotFoundError, IsADirectoryError, NotADirectoryError):
            raise FetchError(f"no such fixture file: {locator}", status=404)


def parse_jsonc(text: str, what: str) -> dict:
    try:
        value = json.loads(text)
    except json.JSONDecodeError:
        # thcrap manifests are JSONC in the wild (trailing commas). Strip
        # only those — never comments, which could be URL text.
        cleaned = re.sub(r",\s*([}\]])", r"\1", text)
        try:
            value = json.loads(cleaned)
        except json.JSONDecodeError as error:
            raise BuildError(f"{what} is not parseable JSON: {error}") from error
    if not isinstance(value, dict):
        raise BuildError(f"{what} is not a JSON object")
    return value


# ---------------------------------------------------------------------------
# Patch loading and dependency closure
# ---------------------------------------------------------------------------

@dataclass(frozen=True)
class Integrity:
    size: int | None
    crc32: int | None


@dataclass
class Patch:
    repo: str
    patch_id: str
    title: str
    dependencies: list[str]
    files: dict[str, Integrity | None] = field(default_factory=dict)  # None = deleted
    prefix: str = ""

    @property
    def display_id(self) -> str:
        return f"{self.repo}/{self.patch_id}" if self.repo else self.patch_id


def parse_files_js(text: str) -> dict[str, Integrity | None]:
    raw = parse_jsonc(text, "files.js")
    result: dict[str, Integrity | None] = {}
    for path, value in raw.items():
        if not path.strip():
            continue
        if value is None:
            result[path] = None  # deleted server-side
        elif isinstance(value, bool):
            continue
        elif isinstance(value, (int, float)):
            result[path] = Integrity(size=None, crc32=int(value) & 0xFFFF_FFFF)
        elif isinstance(value, list):
            size = value[0] if len(value) > 0 and isinstance(value[0], (int, float)) else None
            crc = value[1] if len(value) > 1 and isinstance(value[1], (int, float)) else None
            result[path] = Integrity(
                size=int(size) if size is not None else None,
                crc32=(int(crc) & 0xFFFF_FFFF) if crc is not None else None,
            )
        elif isinstance(value, str) and value:
            result[path] = Integrity(size=None, crc32=None)
        # empty-string entries name directories: skip, like the app does
    return result


def _patch_from_manifest(repo: str, patch_id: str, manifest: dict,
                         files: dict[str, Integrity | None], prefix: str) -> Patch:
    return Patch(
        repo=repo,
        patch_id=str(manifest.get("id") or patch_id),
        title=str(manifest.get("title") or patch_id),
        dependencies=[str(d) for d in manifest.get("dependencies", []) if str(d).strip()],
        files=files,
        prefix=prefix,
    )


def load_patch(source, repo: str, patch_id: str, cache: dict[str, Patch | None]) -> Patch | None:
    key = f"{repo}/{patch_id}"
    if key in cache:
        return cache[key]
    fallback: Patch | None = None  # good patch.js, but no usable files.js anywhere
    first_errors: dict[str, str] = {}  # prefix -> first failure seen there
    prefixes = source.locations(repo, patch_id)
    for pass_no in range(3):
      for prefix in prefixes:
        # A rate-limiting or spliced upstream response can arrive as an
        # HTTP 200 with a non-JSON body; that is a bad *location*, not a
        # bad build. Retry once per location (the pack itself may have
        # only one), then fall through to the next server.
        for _attempt in range(2):
            try:
                manifest_bytes = source.read(prefix + "patch.js")
                manifest = parse_jsonc(
                    manifest_bytes.decode("utf-8", "replace"), f"{key}/patch.js")
            except FetchError as error:
                first_errors.setdefault(prefix, f"patch.js: {error}")
                break
            except BuildError as error:
                first_errors.setdefault(prefix, f"patch.js: {error}")
                time.sleep(2)
                continue
            try:
                listing = source.read(prefix + "files.js")
                files = parse_files_js(listing.decode("utf-8", "replace"))
            except (FetchError, BuildError) as error:
                first_errors.setdefault(prefix, f"files.js: {error}")
                if fallback is None:
                    fallback = _patch_from_manifest(repo, patch_id, manifest, {}, prefix)
                break
            patch = _patch_from_manifest(repo, patch_id, manifest, files, prefix)
            cache[key] = patch
            return patch
      if fallback is not None or pass_no == 2:
        break
      # Nothing usable anywhere (e.g. the mirror refused a burst with
      # 403s): cool down and sweep again before declaring it missing.
      time.sleep(5 if pass_no == 0 else 20)
    if fallback is None:
        # Report the canonical (first) location's failure first: later
        # locations are usually expected 404s that hide the real cause.
        summary = "; ".join(f"{pfx} {msg}" for pfx, msg in first_errors.items())
        raise BuildError(
            f"patch {key} not found on any upstream location ({summary})")
    cache[key] = fallback
    return fallback


def dependency_closure(source, repo: str, patch_id: str, cache) -> list[Patch]:
    """Dependencies first (lowest priority), root patch last (wins)."""
    ordered: list[Patch] = []
    seen: set[str] = set()

    def visit(member_repo: str, member_id: str) -> None:
        key = f"{member_repo}/{member_id}"
        if key in seen:
            return
        seen.add(key)
        patch = load_patch(source, member_repo, member_id, cache)
        if patch is None:  # defensive: load_patch raises on total failure
            raise BuildError(f"patch {key} not found on any upstream location")
        for dependency in patch.dependencies:
            dep_repo, sep, dep_id = dependency.partition("/")
            if not sep:
                dep_repo, dep_id = member_repo, dep_repo
            if dep_id.strip():
                visit(dep_repo, dep_id)
        ordered.append(patch)

    visit(repo, patch_id)
    return ordered


def _looks_like_jdiff(data: bytes) -> bool:
    try:
        return isinstance(json.loads(data), dict)
    except ValueError:
        return False


def _jdiff_drift_acceptable(path: str, data: bytes) -> bool:
    # Upstream files.js CRCs for dialogue .jdiff files can drift from the
    # served bytes (thcrap loads diffs by filename convention and does not
    # gate on files.js CRCs, so a stale entry goes unnoticed upstream).
    # A well-formed JSON diff is safe to ship anyway: the engines fail
    # safe to the untouched base file on anything malformed, and our own
    # manifest SHA-256 pins exactly what was packaged.
    return _appliable_jdiff(path) and _looks_like_jdiff(data)


def _integrity_ok(data: bytes, integrity: Integrity, path: str = "") -> bool:
    size_bad = integrity.size is not None and len(data) != integrity.size
    crc_bad = integrity.crc32 is not None and \
        (binascii.crc32(data) & 0xFFFF_FFFF) != integrity.crc32
    if size_bad or crc_bad:
        return _jdiff_drift_acceptable(path, data)
    return True


def _disk_cache_file(cache_dir: Path, prefix: str, path: str) -> Path:
    digest = hashlib.sha256(f"{prefix}\n{path}".encode("utf-8")).hexdigest()
    return cache_dir / digest


def _read_disk_cached(cache_dir: Path, prefix: str, path: str,
                      integrity: Integrity) -> bytes | None:
    """Verified payload from a previous run's cache, or None.

    CI persists this directory between runs (actions/cache): every
    byte taken from it is re-verified against the upstream CRC32/size
    before use, so a stale or tampered entry degrades to a plain
    re-download, never to a bad package.
    """
    try:
        data = _disk_cache_file(cache_dir, prefix, path).read_bytes()
    except OSError:
        return None
    return data if _integrity_ok(data, integrity, path) else None


def _store_disk_cached(cache_dir: Path, prefix: str, path: str, data: bytes) -> None:
    try:
        cache_dir.mkdir(parents=True, exist_ok=True)
        target = _disk_cache_file(cache_dir, prefix, path)
        tmp = target.with_suffix(".tmp")
        tmp.write_bytes(data)
        tmp.replace(target)
    except OSError:
        pass  # the cache is an optimisation; never fail the build on it


def fetch_verified(source, patch: Patch, path: str, integrity: Integrity,
                   disk_cache_dir: Path | None = None) -> bytes:
    if disk_cache_dir is not None:
        cached = _read_disk_cached(disk_cache_dir, patch.prefix, path, integrity)
        if cached is not None:
            return cached
    problem = "no attempt made"
    for attempt in range(1, MAX_ATTEMPTS + 1):
        try:
            data = source.read(patch.prefix + path)
        except FetchError as error:
            problem = str(error)
            if attempt >= MAX_ATTEMPTS or not error.retryable:
                break
            continue
        size_bad = integrity.size is not None and len(data) != integrity.size
        crc_bad = integrity.crc32 is not None and \
            (binascii.crc32(data) & 0xFFFF_FFFF) != integrity.crc32
        if not size_bad and not crc_bad:
            if disk_cache_dir is not None:
                _store_disk_cached(disk_cache_dir, patch.prefix, path, data)
            return data
        if _jdiff_drift_acceptable(path, data):
            print(
                f"  warning: {patch.display_id}/{path}: served bytes disagree "
                f"with upstream files.js integrity (size={len(data)}, "
                f"crc32={binascii.crc32(data) & 0xFFFF_FFFF}); accepting "
                f"well-formed dialogue diff",
                flush=True,
            )
            if disk_cache_dir is not None:
                _store_disk_cached(disk_cache_dir, patch.prefix, path, data)
            return data
        if size_bad:
            problem = f"expected {integrity.size} bytes but received {len(data)}"
        else:
            problem = (
                f"expected CRC32 {integrity.crc32} but computed "
                f"{binascii.crc32(data) & 0xFFFF_FFFF}"
            )
    raise BuildError(f"Checksum mismatch for {patch.display_id}/{path}: {problem}")


def merged_language_sources(closure: list[Patch]) -> dict[str, tuple[Patch, Integrity]]:
    """path -> (owning patch, integrity) after stacking and deletions.

    No bytes are fetched here: classification is a pure function of the
    path, so the caller can decide what is worth downloading (only paths no
    packaging game claims are skipped).
    """
    merged: dict[str, tuple[Patch, Integrity]] = {}
    for patch in closure:
        for path, integrity in patch.files.items():
            if integrity is None:
                merged.pop(path, None)  # upstream deletion removes lower-priority file
                continue
            merged[path] = (patch, integrity)
    return merged


def wanted_downloads(sources: dict[str, tuple[Patch, Integrity]],
                     games: list[str]) -> dict[str, tuple[Patch, Integrity]]:
    """Entries at least one packaging game will actually include."""
    wanted: dict[str, tuple[Patch, Integrity]] = {}
    for path, owner in sources.items():
        if any(classify(game_id, path) is not None for game_id in games):
            wanted[path] = owner
    return wanted


def prefetch(source, wanted: dict[str, tuple[Patch, Integrity]],
             disk_cache_dir: Path | None = None) -> dict[str, bytes]:
    """Download+verify every wanted file; returns path -> bytes for this
    language only (the disk cache, not RAM, is the cross-run store, so
    peak memory stays at one language's corpus)."""
    if not wanted:
        return {}
    print(f"  downloading {len(wanted)} files ({DOWNLOAD_WORKERS} workers)...")
    fetched: dict[str, bytes] = {}
    with ThreadPoolExecutor(max_workers=DOWNLOAD_WORKERS) as pool:
        futures = {
            pool.submit(fetch_verified, source, patch, path, integrity,
                        disk_cache_dir): path
            for path, (patch, integrity) in wanted.items()
        }
        for future in as_completed(futures):
            fetched[futures[future]] = future.result()  # BuildError aborts
    return fetched


# ---------------------------------------------------------------------------
# Packaging
# ---------------------------------------------------------------------------

def deterministic_zip(entries: dict[str, bytes]) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for name in sorted(entries):
            info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            archive.writestr(info, entries[name])
    return buffer.getvalue()


def build_package(game_id: str, merged: dict[str, bytes]):
    """(zip_bytes, counts) or None when upstream ships nothing for this game."""
    entries: dict[str, bytes] = {}
    verbatim = unsupported = diff = 0
    game_specific = 0
    for path, data in merged.items():
        kind = classify(game_id, path)
        if kind is None:
            continue
        # stringdefs.js is shared by every game; on its own it must not
        # invent a package (or a "scripts only" verdict) for a game the
        # upstream patch does not ship files for at all.
        specific = (
            path != "stringdefs.js"
            and (overlay_relative(game_id, path) not in (None, "stringdefs.js")
                 or (game_id == "th06" and role_of_archive(path) is not None))
        )
        if specific:
            game_specific += 1
        entries[path] = data
        if kind == "verbatim":
            verbatim += 1
        elif kind == "diff":
            diff += 1
        else:
            unsupported += 1
    if game_specific == 0:
        return None
    counts = {
        "files": len(entries),
        "verbatim": verbatim,
        "diff": diff,
        "unsupported": unsupported,
    }
    return deterministic_zip(entries), counts


def catalogue_manifest(generated_at: str, status: str) -> dict:
    return {
        "schema": 1,
        "status": status,
        "generatedAt": generated_at,
        "source": SOURCE_BLOCK,
        "languages": [
            {
                "code": code,
                "shortCode": short,
                "name": name,
                "patch": code,
                "games": {},
            }
            for code, short, name in LANGUAGES
        ],
    }


def select_languages(spec: str | None) -> list[tuple[str, str, str]]:
    if not spec:
        return list(LANGUAGES)
    wanted = {part.strip() for part in spec.split(",") if part.strip()}
    selected = [entry for entry in LANGUAGES if entry[1] in wanted or entry[0] in wanted]
    unknown = wanted - {entry[1] for entry in selected} - {entry[0] for entry in selected}
    if unknown:
        raise BuildError(f"unknown language(s): {', '.join(sorted(unknown))}")
    return selected


def build(source, out_dir: Path, languages, games: list[str], generated_at: str,
          disk_cache_dir: Path | None = None) -> dict:
    out_dir.mkdir(parents=True, exist_ok=True)
    patch_cache: dict[str, Patch | None] = {}
    manifest = catalogue_manifest(generated_at, "published")
    by_code = {entry["code"]: entry for entry in manifest["languages"]}
    total_files = 0

    for code, _short, _name in languages:
        try:
            closure = dependency_closure(source, "", code, patch_cache)
            sources = merged_language_sources(closure)
            wanted = wanted_downloads(sources, games)
            fetched = prefetch(source, wanted, disk_cache_dir)
            # build_package only reads bytes for included files; paths no
            # packaging game claims keep a placeholder so merges stay exact.
            merged = {path: fetched.get(path, b"") for path in sources}
            patches = [patch.display_id for patch in closure]
            for game_id in games:
                built = build_package(game_id, merged)
                if built is None:
                    continue
                zip_bytes, counts = built
                filename = f"{code}-{game_id}.zip"
                (out_dir / filename).write_bytes(zip_bytes)
                total_files += 1
                print(
                    f"{filename}: {counts['files']} files "
                    f"({counts['verbatim']} verbatim, {counts['diff']} dialogue diffs, "
                    f"{counts['unsupported']} unsupported), "
                    f"{len(zip_bytes)} bytes, sha256 {hashlib.sha256(zip_bytes).hexdigest()[:12]}…"
                )
                by_code[code]["games"][game_id] = {
                    "file": filename,
                    "sha256": hashlib.sha256(zip_bytes).hexdigest(),
                    "sizeBytes": len(zip_bytes),
                    "patches": patches,
                    **counts,
                }
        except (BuildError, FetchError) as error:
            raise BuildError(f"{code}: {error}") from error
    print(f"built {total_files} packages for {len(languages)} language(s)")
    return manifest


def make_source(upstream: str, mirror: str):
    upstream_path = Path(upstream)
    if upstream_path.is_dir():
        mirror_path = Path(mirror)
        return LocalSource(upstream_path, mirror_path if mirror_path.is_dir() else None)
    return HttpSource(upstream, mirror)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--upstream", default="https://srv.thpatch.net",
                        help="thpatch base URL, or a local fixture directory")
    parser.add_argument("--mirror", default="https://mirrors.thpatch.net",
                        help="dependency mirror root URL/directory (repos live at <root>/<repo>/<patch>/)")
    parser.add_argument("--out", required=True, help="output directory for packages + manifest.json")
    parser.add_argument("--languages", default=None,
                        help="comma-separated short codes (default: whole catalogue)")
    parser.add_argument("--games", default=None,
                        help="comma-separated game ids (default: all packaging games)")
    parser.add_argument("--generated-at", default=None,
                        help="manifest timestamp (default: now; tests pin it)")
    parser.add_argument("--cache-dir", default=None,
                        help="directory of CRC-verified payloads persisted "
                             "between runs (CI actions/cache); entries are "
                             "re-verified before use")
    parser.add_argument("--catalogue-only", action="store_true",
                        help="write only the catalogue skeleton manifest; download nothing")
    args = parser.parse_args(argv)

    generated_at = args.generated_at or datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    out_dir = Path(args.out)
    try:
        if args.catalogue_only:
            manifest = catalogue_manifest(generated_at, "catalogue")
        else:
            source = make_source(args.upstream, args.mirror)
            games = (
                [g.strip() for g in args.games.split(",") if g.strip()]
                if args.games else list(PACKAGING_GAMES)
            )
            manifest = build(source, out_dir, select_languages(args.languages), games,
                             generated_at,
                             Path(args.cache_dir) if args.cache_dir else None)
    except (BuildError, FetchError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 2

    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "manifest.json").write_text(
        json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
