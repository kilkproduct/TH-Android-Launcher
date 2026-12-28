#!/usr/bin/env python3
"""Verify a built language-package directory before it is published.

CI runs this after ``build_language_packages.py`` and before committing
the result to the ``language-data`` branch: every manifest entry must
resolve to a real zip whose size and SHA-256 match the manifest, whose
entry count matches the declared verbatim+diff+unsupported split, which
opens cleanly — and the directory must not contain unlisted zips.
Any mismatch exits non-zero and the publish step must not run, so an
incomplete or corrupted set can never reach the data branch.
"""

from __future__ import annotations

import hashlib
import json
import sys
import zipfile
from pathlib import Path


def verify(dist: Path) -> list[str]:
    problems: list[str] = []
    manifest_path = dist / "manifest.json"
    if not manifest_path.is_file():
        return [f"{manifest_path} is missing"]
    try:
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, UnicodeDecodeError, json.JSONDecodeError) as error:
        return [f"manifest.json is not readable JSON: {error}"]
    if not isinstance(manifest, dict):
        return ["manifest.json is not a JSON object"]
    if manifest.get("schema") != 1:
        problems.append(f"unsupported manifest schema: {manifest.get('schema')!r}")
    if manifest.get("status") != "published":
        problems.append(f"manifest status is not 'published': {manifest.get('status')!r}")

    listed: set[str] = set()
    for entry in manifest.get("languages", []):
        if not isinstance(entry, dict):
            problems.append("a language entry is not an object")
            continue
        games = entry.get("games", {})
        if not isinstance(games, dict):
            problems.append(f"{entry.get('code')}: games is not an object")
            continue
        for game_id, pkg in sorted(games.items()):
            if not isinstance(pkg, dict):
                problems.append(f"{entry.get('code')}/{game_id}: package is not an object")
                continue
            label = f"{entry.get('code')}/{game_id}"
            filename = pkg.get("file")
            if not isinstance(filename, str) or not filename or "/" in filename:
                problems.append(f"{label}: bad package file name {filename!r}")
                continue
            listed.add(filename)
            path = dist / filename
            if not path.is_file():
                problems.append(f"{label}: missing package file {filename}")
                continue
            data = path.read_bytes()
            if len(data) != pkg.get("sizeBytes"):
                problems.append(
                    f"{label}: size mismatch for {filename} "
                    f"(manifest {pkg.get('sizeBytes')}, disk {len(data)})")
            digest = hashlib.sha256(data).hexdigest()
            if digest != pkg.get("sha256"):
                problems.append(f"{label}: SHA-256 mismatch for {filename}")
            files = pkg.get("files")
            split = (pkg.get("verbatim") or 0) + (pkg.get("diff") or 0) + (pkg.get("unsupported") or 0)
            if files != split:
                problems.append(f"{label}: files ({files}) != verbatim+diff+unsupported ({split})")
            try:
                with zipfile.ZipFile(path) as archive:
                    bad = archive.testzip()
                    names = archive.namelist()
            except (OSError, zipfile.BadZipFile) as error:
                problems.append(f"{label}: {filename} is not a readable zip: {error}")
                continue
            if bad is not None:
                problems.append(f"{label}: corrupt zip entry {bad} in {filename}")
            if len(names) != files:
                problems.append(
                    f"{label}: zip holds {len(names)} entries, manifest says {files}")

    for extra in sorted(dist.glob("*.zip")):
        if extra.name not in listed:
            problems.append(f"unlisted package file in directory: {extra.name}")
    return problems


def main(argv: list[str] | None = None) -> int:
    args = sys.argv[1:] if argv is None else argv
    dist = Path(args[0]) if args else Path("dist-languages")
    problems = verify(dist)
    if problems:
        for problem in problems:
            print(f"error: {problem}", file=sys.stderr)
        return 1
    manifest = json.loads((dist / "manifest.json").read_text(encoding="utf-8"))
    count = sum(len(entry.get("games", {})) for entry in manifest.get("languages", []))
    print(f"verified {count} package(s) in {dist}: manifest, sizes, SHA-256 and counts all match")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
