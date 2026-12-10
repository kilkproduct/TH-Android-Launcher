#!/usr/bin/env python3
"""Publish a GitHub release, surviving transient API failures.

`gh release create` does not retry. When the releases API answered 504 while
checking whether a release for the tag already existed, the whole release job
failed - after forty minutes of building - with

    error checking for existing release: HTTP 504

and none of the already-built APKs were published. A 5xx from GitHub is not a
reason to throw away a finished build, and a publish that half-happened is not a
reason to publish twice, so this wraps the publish in two things:

* retries with backoff for transient failures (5xx, timeouts, dropped
  connections), and
* reconciliation: if the release turns out to exist already, the four files are
  compared with what is live by name and size. The same files mean the publish
  succeeded on an earlier attempt; missing files are uploaded; a *different*
  build under the same tag is an error, never a silent overwrite.

Usage:

    python3 scripts/publish_release.py --repo OWNER/REPO --tag v1.3.0 \
        --title v1.3.0 --notes-file release-notes.md \
        --asset dist/THAL.ARM64-v8a.apk ... [--prerelease] [--target SHA]
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import time
from pathlib import Path

# Words gh (and the HTTP layer under it) use for "try again in a moment".
TRANSIENT_MARKERS = (
    "http 500",
    "http 502",
    "http 503",
    "http 504",
    "bad gateway",
    "service unavailable",
    "gateway timeout",
    "timeout",
    "timed out",
    "connection reset",
    "connection refused",
    "eof",  # an upload cut short reports a bare "EOF", not "unexpected EOF"
    "i/o timeout",
    "tls handshake",
    "deadline exceeded",
)

# Words for "a release with this tag is already there".
EXISTS_MARKERS = ("already_exists", "already exists", "tag_name has already been taken")


class Failure(Exception):
    """A publish that cannot be completed."""


def looks_transient(text: str) -> bool:
    lowered = text.lower()
    return any(marker in lowered for marker in TRANSIENT_MARKERS)


def looks_like_existing_release(text: str) -> bool:
    lowered = text.lower()
    return any(marker in lowered for marker in EXISTS_MARKERS)


class Publisher:
    def __init__(
        self,
        gh: str,
        repo: str,
        tag: str,
        assets: list[Path],
        attempts: int,
        delay: float,
        log=print,
    ) -> None:
        self.gh = gh
        self.repo = repo
        self.tag = tag
        self.assets = assets
        self.attempts = max(1, attempts)
        self.delay = max(0.0, delay)
        self.log = log

    # -- plumbing -----------------------------------------------------------
    def _gh(self, args: list[str]) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [self.gh, *args], capture_output=True, text=True, check=False
        )

    def _wait(self, attempt: int) -> None:
        if attempt >= self.attempts:
            return
        pause = self.delay * (2 ** (attempt - 1))
        if pause > 0:
            time.sleep(pause)

    def _error_text(self, result: subprocess.CompletedProcess[str]) -> str:
        return f"{result.stderr.strip()}\n{result.stdout.strip()}".strip()

    # -- operations ---------------------------------------------------------
    def create(self, title: str, notes: Path, prerelease: bool, target: str) -> subprocess.CompletedProcess[str]:
        args = ["release", "create", self.tag, *[str(a) for a in self.assets]]
        args += ["--repo", self.repo, "--title", title, "--notes-file", str(notes)]
        if prerelease:
            args.append("--prerelease")
        if target:
            args += ["--target", target]
        return self._gh(args)

    def live_assets(self) -> dict[str, int]:
        """Names and sizes of the release's assets, with retries."""
        last = ""
        for attempt in range(1, self.attempts + 1):
            result = self._gh(["release", "view", self.tag, "--repo", self.repo, "--json", "assets"])
            if result.returncode == 0:
                try:
                    payload = json.loads(result.stdout or "{}")
                except json.JSONDecodeError as failure:
                    last = f"unreadable release JSON: {failure}"
                else:
                    return {
                        str(asset.get("name", "")): int(asset.get("size", -1))
                        for asset in payload.get("assets", [])
                    }
            else:
                last = self._error_text(result)
                if not looks_transient(last):
                    break
            self._wait(attempt)
        raise Failure(f"could not read the live release {self.tag}: {last}")

    def upload(self, path: Path) -> None:
        last = ""
        for attempt in range(1, self.attempts + 1):
            result = self._gh(["release", "upload", self.tag, str(path), "--repo", self.repo])
            if result.returncode == 0:
                return
            last = self._error_text(result)
            if not looks_transient(last):
                break
            self._wait(attempt)
        raise Failure(f"could not upload {path.name}: {last}")

    def reconcile(self) -> None:
        """The release exists: make sure it carries exactly the files we built."""
        live = self.live_assets()
        different: list[str] = []
        missing: list[Path] = []
        for path in self.assets:
            if path.name not in live:
                missing.append(path)
            elif live[path.name] != path.stat().st_size:
                different.append(
                    f"{path.name}: published {live[path.name]} bytes, built {path.stat().st_size} bytes"
                )
        if different:
            raise Failure(
                f"release {self.tag} already exists with a different build "
                f"({'; '.join(different)}). Refusing to overwrite it; bump the version."
            )
        for path in missing:
            self.log(f"Uploading missing asset {path.name}")
            self.upload(path)
        if missing:
            live = self.live_assets()
            still_missing = [p.name for p in missing if p.name not in live]
            if still_missing:
                raise Failure(f"release {self.tag} is still missing {', '.join(still_missing)}")
        self.log(
            f"Release {self.tag} already carried these files; nothing to publish."
            if not missing
            else f"Completed the partial release {self.tag}."
        )

    def publish(self, title: str, notes: Path, prerelease: bool, target: str) -> None:
        last = ""
        for attempt in range(1, self.attempts + 1):
            result = self.create(title, notes, prerelease, target)
            if result.returncode == 0:
                self.log(f"Published {self.tag} with {len(self.assets)} files.")
                return
            last = self._error_text(result)
            if looks_like_existing_release(last):
                self.reconcile()
                return
            if looks_transient(last):
                self.log(f"Attempt {attempt}/{self.attempts} failed transiently: {last.splitlines()[0]}")
                self._wait(attempt)
                continue
            break
        raise Failure(f"gh release create failed: {last}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", required=True)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--title", required=True)
    parser.add_argument("--notes-file", required=True, type=Path)
    parser.add_argument("--asset", action="append", default=[], type=Path)
    parser.add_argument("--prerelease", action="store_true")
    parser.add_argument("--target", default="")
    parser.add_argument("--attempts", type=int, default=6)
    parser.add_argument("--retry-delay", type=float, default=3.0)
    parser.add_argument("--gh", default="gh", help="gh executable (overridden in tests)")
    args = parser.parse_args(argv)

    assets = list(args.asset)
    if not assets:
        parser.error("at least one --asset is required")
    for path in assets:
        if not path.is_file():
            print(f"error: asset {path} does not exist", file=sys.stderr)
            return 1
    if not args.notes_file.is_file():
        print(f"error: notes file {args.notes_file} does not exist", file=sys.stderr)
        return 1

    publisher = Publisher(
        gh=args.gh,
        repo=args.repo,
        tag=args.tag,
        assets=assets,
        attempts=args.attempts,
        delay=args.retry_delay,
    )
    try:
        publisher.publish(args.title, args.notes_file, args.prerelease, args.target)
    except Failure as failure:
        print(f"error: {failure}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
