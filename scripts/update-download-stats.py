#!/usr/bin/env python3
"""Fetch and cache official universal APK download counts from GitHub Releases.

Uses GitHub's public Releases API with full RFC 5988 pagination, counts only
official universal APK assets from published non-draft, non-prerelease SemVer
releases, and updates:
  - stats/downloads.json        (detailed cached statistics)
  - stats/downloads-badge.json  (Shields.io endpoint badge payload)
  - README.md                   (inline count between marker comments)

Never writes or logs authentication tokens.
"""

from __future__ import annotations

import argparse
import datetime
import json
import os
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any

DEFAULT_REPO = "kilkproduct/TH-Android-Launcher"
API_BASE = "https://api.github.com"
USER_AGENT = "TH-Android-Launcher-Stats-Updater"
MAX_PAGES = 50

STABLE_SEMVER_RE = re.compile(r"^v?(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$")

EXCLUDED_APK_TOKENS_RE = re.compile(
    r"(^|[._-])(debug|dev|devel|development|test|nightly|alpha|beta|rc\d*|unsigned|unaligned|snapshot)([._-]|$)",
    re.IGNORECASE,
)

OFFICIAL_APK_RE = re.compile(
    r"^("
    r"TH[ ._-]?Android[ ._-]?Launcher(?:[ ._-]?v?\d+\.\d+\.\d+)?"
    r"|Touhou-Native-Android-Universal"
    r")\.apk$",
    re.IGNORECASE,
)

README_START_MARKER = "<!-- DOWNLOAD_STATS_START -->"
README_END_MARKER = "<!-- DOWNLOAD_STATS_END -->"

STAT_NOTE = (
    "Total downloads of official universal APK assets across stable GitHub releases. "
    "Measures APK asset downloads, not unique users or active installations."
)


def is_stable_release(release: dict[str, Any]) -> bool:
    """Return True only for published, non-draft, non-prerelease SemVer releases."""
    if not isinstance(release, dict):
        return False
    if release.get("draft", False) or release.get("prerelease", False):
        return False
    tag = str(release.get("tag_name") or "").strip()
    return bool(STABLE_SEMVER_RE.match(tag))


def is_official_universal_apk(asset_name: str) -> bool:
    """Return True only for official universal release APK filenames."""
    name = (asset_name or "").strip()
    if not name.lower().endswith(".apk"):
        return False
    stem = name[:-4]
    if EXCLUDED_APK_TOKENS_RE.search(stem):
        return False
    return bool(OFFICIAL_APK_RE.match(name))


def parse_next_link(link_header: str | None) -> str | None:
    """Extract the RFC 5988 rel=\"next\" URL from a GitHub API Link header."""
    if not link_header:
        return None
    for part in link_header.split(","):
        sections = [s.strip() for s in part.split(";")]
        if len(sections) < 2:
            continue
        url_part = sections[0]
        if not (url_part.startswith("<") and url_part.endswith(">")):
            continue
        for param in sections[1:]:
            if param.lower() == 'rel="next"':
                return url_part[1:-1]
    return None


def fetch_all_releases(
    repo: str,
    token: str | None = None,
    timeout: int = 20,
) -> list[dict[str, Any]]:
    """Fetch all releases for repo using GitHub's public Releases API with pagination."""
    url: str | None = f"{API_BASE}/repos/{repo}/releases?per_page=100&page=1"
    releases: list[dict[str, Any]] = []
    pages = 0

    while url and pages < MAX_PAGES:
        pages += 1
        headers = {
            "Accept": "application/vnd.github+json",
            "User-Agent": USER_AGENT,
            "X-GitHub-Api-Version": "2022-11-28",
        }
        if token:
            headers["Authorization"] = f"Bearer {token}"

        req = urllib.request.Request(url, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                payload = json.loads(resp.read().decode("utf-8"))
                link_header = resp.headers.get("Link")
        except urllib.error.HTTPError as exc:
            raise RuntimeError(f"GitHub Releases API returned HTTP {exc.code}") from exc
        except urllib.error.URLError as exc:
            raise RuntimeError(f"GitHub Releases API request failed: {exc.reason}") from exc

        if not isinstance(payload, list):
            raise RuntimeError("Unexpected non-list response from GitHub Releases API")
        if not payload:
            break

        releases.extend(payload)
        url = parse_next_link(link_header)

    return releases


def compute_download_stats(
    releases: list[dict[str, Any]],
    repo: str = DEFAULT_REPO,
) -> dict[str, Any]:
    """Aggregate official universal APK downloads across stable releases only."""
    counted_releases: list[dict[str, Any]] = []
    total_downloads = 0

    for release in releases:
        if not is_stable_release(release):
            continue

        tag = str(release.get("tag_name") or "").strip()
        published_at = str(release.get("published_at") or "").strip()
        assets_raw = release.get("assets") or []
        if not isinstance(assets_raw, list):
            continue

        matched_assets: list[dict[str, Any]] = []
        release_total = 0
        for asset in assets_raw:
            if not isinstance(asset, dict):
                continue
            name = str(asset.get("name") or "").strip()
            if not is_official_universal_apk(name):
                continue
            raw_count = asset.get("download_count", 0)
            count = int(raw_count) if isinstance(raw_count, int) and raw_count >= 0 else 0
            matched_assets.append({"name": name, "downloads": count})
            release_total += count

        if not matched_assets:
            continue

        matched_assets.sort(key=lambda a: a["name"])
        counted_releases.append(
            {
                "tag": tag,
                "published_at": published_at,
                "assets": matched_assets,
                "apk_downloads": release_total,
            }
        )
        total_downloads += release_total

    latest_tag = counted_releases[0]["tag"] if counted_releases else None

    return {
        "repository": repo,
        "metric": "apk_downloads",
        "note": STAT_NOTE,
        "total_apk_downloads": total_downloads,
        "stable_releases_counted": len(counted_releases),
        "latest_stable_release": latest_tag,
        "releases": counted_releases,
    }


def build_badge_payload(total_apk_downloads: int) -> dict[str, Any]:
    """Build a strict Shields.io endpoint JSON payload."""
    return {
        "schemaVersion": 1,
        "label": "APK downloads",
        "message": f"{total_apk_downloads:,}",
        "color": "B51F2C",
    }


def format_readme_stats_line(stats: dict[str, Any]) -> str:
    """Format the concise inline README download summary."""
    total = int(stats["total_apk_downloads"])
    releases = int(stats["stable_releases_counted"])
    release_word = "stable release" if releases == 1 else "stable releases"
    return (
        f"Cached release counter: **{total:,} APK downloads** across {releases} {release_word} "
        f"([breakdown](stats/downloads.json)). Counts official universal APK asset downloads only, "
        f"not unique users or installations."
    )


def update_readme_markers(readme_path: Path, stats: dict[str, Any]) -> bool:
    """Update the bounded marker block in README.md if markers are present."""
    if not readme_path.is_file():
        return False
    original = readme_path.read_text(encoding="utf-8")
    start_idx = original.find(README_START_MARKER)
    end_idx = original.find(README_END_MARKER)
    if start_idx == -1 or end_idx == -1 or end_idx < start_idx:
        return False

    replacement = f"{README_START_MARKER}\n{format_readme_stats_line(stats)}\n{README_END_MARKER}"
    updated = original[:start_idx] + replacement + original[end_idx + len(README_END_MARKER) :]
    if updated == original:
        return False
    readme_path.write_text(updated, encoding="utf-8")
    return True


def stats_data_changed(existing_path: Path, new_data: dict[str, Any]) -> bool:
    """Compare stats ignoring updated_at so unchanged runs do not churn commits."""
    if not existing_path.is_file():
        return True
    try:
        existing = json.loads(existing_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return True
    if not isinstance(existing, dict):
        return True
    comparable_existing = {k: v for k, v in existing.items() if k != "updated_at"}
    comparable_new = {k: v for k, v in new_data.items() if k != "updated_at"}
    return comparable_existing != comparable_new


def write_json(path: Path, payload: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", default=DEFAULT_REPO, help="GitHub owner/repo")
    parser.add_argument("--stats-file", default="stats/downloads.json", help="Detailed stats JSON path")
    parser.add_argument("--badge-file", default="stats/downloads-badge.json", help="Shields.io endpoint JSON path")
    parser.add_argument("--readme", default="README.md", help="README path for inline marker updates")
    parser.add_argument("--force-timestamp", action="store_true", help="Always refresh updated_at even when unchanged")
    args = parser.parse_args(argv)

    token = os.environ.get("GITHUB_TOKEN") or None
    releases = fetch_all_releases(args.repo, token=token)
    stats = compute_download_stats(releases, repo=args.repo)

    stats_path = Path(args.stats_file)
    badge_path = Path(args.badge_file)
    readme_path = Path(args.readme)

    changed = stats_data_changed(stats_path, stats)
    if changed or args.force_timestamp:
        stats["updated_at"] = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        write_json(stats_path, stats)
    else:
        existing = json.loads(stats_path.read_text(encoding="utf-8"))
        stats["updated_at"] = existing.get("updated_at")

    badge_payload = build_badge_payload(stats["total_apk_downloads"])
    badge_text = json.dumps(badge_payload, indent=2) + "\n"
    if not badge_path.is_file() or badge_path.read_text(encoding="utf-8") != badge_text:
        write_json(badge_path, badge_payload)

    update_readme_markers(readme_path, stats)

    print(
        f"Verified {stats['total_apk_downloads']} APK downloads across "
        f"{stats['stable_releases_counted']} stable release(s) for {args.repo}."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
